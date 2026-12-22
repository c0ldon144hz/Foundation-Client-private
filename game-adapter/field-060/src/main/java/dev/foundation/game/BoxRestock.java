package dev.foundation.game;

import java.util.*;
import net.minecraft.block.ShulkerBoxBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ingame.ShulkerBoxScreen;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.entity.ItemEntity;
import net.minecraft.item.*;
import net.minecraft.screen.ShulkerBoxScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.*;
import net.minecraft.util.math.*;
import net.minecraft.world.RaycastContext;

/**
 * Fetches build materials out of shulker boxes carried in the inventory: puts the box down next to the build, opens it,
 * takes what the build still needs, breaks the box and picks it up again. One inventory slot is always kept free for
 * the box, and a box that is standing is dealt with before anything else, also after a pause.
 */
final class BoxRestock {
    private enum Stage { IDLE, GO, PLACE, OPEN, TAKE, BREAK, COLLECT }
    private final AutoBuild build;
    private Stage stage=Stage.IDLE;
    private Item wanted;
    private BlockPos spot;
    private int ticks, tries, boxes, wait, taken;
    private final Map<Item,Boolean> inside=new HashMap<>();
    private long insideAt=-1;
    private int fetched;

    BoxRestock(AutoBuild build) { this.build=build; }
    boolean active() { return stage!=Stage.IDLE; }
    /** Boxes emptied into the inventory so far, for tests and the summary. */
    int fetched() { return fetched; }
    /** Where a box is standing in the world right now, or null. */
    BlockPos standing() { return stage.ordinal()>=Stage.OPEN.ordinal() && stage!=Stage.COLLECT ? spot : null; }
    boolean owns(net.minecraft.client.gui.screen.Screen s) { return active() && s instanceof ShulkerBoxScreen; }

    static boolean isBox(ItemStack s) { return s.getItem() instanceof BlockItem b && b.getBlock() instanceof ShulkerBoxBlock; }
    static boolean filled(ItemStack s) {
        var c=isBox(s) ? s.get(DataComponentTypes.CONTAINER) : null;
        return c!=null && c.iterateNonEmpty().iterator().hasNext();
    }
    /** How many of an item a carried box holds. */
    static int holds(ItemStack box,Item item) {
        var c=isBox(box) ? box.get(DataComponentTypes.CONTAINER) : null;
        int n=0;
        if (c!=null) for (var s:c.iterateNonEmpty()) if (s.isOf(item)) n+=s.getCount();
        return n;
    }
    /** A carried box has some of this item. */
    boolean has(Item item) {
        if (!allowed()) return false;
        if (insideAt!=build.time()) { insideAt=build.time(); inside.clear(); }
        return inside.computeIfAbsent(item,i->{
            for (int s=0;s<36;s++) if (holds(build.owner().getInventory().getStack(s),i)>0) return true;
            return false;
        });
    }
    /** The first climbable block found in a carried box, or null. */
    Item spareBlock() {
        if (!allowed()) return null;
        for (int s=0;s<36;s++) {
            var box=build.owner().getInventory().getStack(s);
            var c=isBox(box) ? box.get(DataComponentTypes.CONTAINER) : null;
            if (c!=null) for (var stack:c.iterateNonEmpty()) if (build.climbable(stack)) return stack.getItem();
        }
        return null;
    }
    private boolean allowed() { return FieldTools.settings.buildBoxes && !build.plan().creative() && !AutoBuild.hotbarOnly(); }
    private int free() {
        int n=0;
        for (int s=0;s<36;s++) if (build.owner().getInventory().getStack(s).isEmpty()) n++;
        return n;
    }
    private int carriedBoxes() {
        int n=0;
        for (int s=0;s<36;s++) if (isBox(build.owner().getInventory().getStack(s))) n+=build.owner().getInventory().getStack(s).getCount();
        return n;
    }
    /** Start fetching an item. False when there is no slot to put anything in. */
    boolean begin(Item item) {
        if (active()) return true;
        if (free()<1) return false;
        wanted=item;
        boxes=carriedBoxes();
        taken=0;
        to(Stage.GO);
        tries=0;
        return true;
    }
    private void to(Stage next) { stage=next; ticks=0; wait=0; }
    /** Forget about it. A standing box stays where it is; the caller reports its place. */
    void reset() { stage=Stage.IDLE; spot=null; }
    /** A pause closes the box screen. On resume a standing box is broken and collected first. */
    void paused(MinecraftClient c) {
        if (owns(c.currentScreen) && c.player!=null) c.player.closeHandledScreen();
        if (stage==Stage.OPEN || stage==Stage.TAKE) to(Stage.BREAK);
        else if (stage==Stage.GO || stage==Stage.PLACE) to(Stage.GO);
    }

    /** One tick of fetching. The builder does nothing else meanwhile. */
    void tick(MinecraftClient c) {
        ticks++;
        if (wait>0) wait--;
        var p=build.owner();
        var world=build.world();
        switch (stage) {
            case GO -> {
                build.say("Finding room for a shulker box");
                if (build.walker.active()) {
                    build.walker.tick(c);
                    if (!build.walker.active() && build.walker.outcome()!=Navigator.Outcome.ARRIVED) giveUp(c,"No room nearby to put a shulker box down");
                    return;
                }
                if (p.getVelocity().horizontalLength()>.02 && ticks<30) return;
                spot=place(p.getEyePos(),feet());
                if (spot!=null) { to(Stage.PLACE); return; }
                if (++tries>4) { giveUp(c,"No room nearby to put a shulker box down"); return; }
                var here=feet();
                double height=p.getStandingEyeHeight();
                build.walker.begin(c,new RouteSearch.Goal() {
                    @Override public double distance(BlockPos q) { return 0; }
                    @Override public double finish(RouteSearch.Step s) {
                        if (s.pos().equals(here)) return Double.NaN;
                        return place(new Vec3d(s.pos().getX()+.5,s.y()+height,s.pos().getZ()+.5),s.pos())!=null ? 0 : Double.NaN;
                    }
                });
            }
            case PLACE -> {
                build.say("Putting a shulker box down");
                if (world.getBlockState(spot).getBlock() instanceof ShulkerBoxBlock) { to(Stage.OPEN); return; }
                if (ticks>80) { if (++tries>4) giveUp(c,"Could not put the shulker box down"); else to(Stage.GO); return; }
                if (!holdBox(c)) { reset(); return; }
                var floor=spot.down();
                var hit=aim(new Vec3d(spot.getX()+.5,spot.getY(),spot.getZ()+.5));
                if (wait>0 || hit==null || !hit.getBlockPos().equals(floor) || hit.getSide()!=Direction.UP) return;
                if (c.interactionManager.interactBlock(p,Hand.MAIN_HAND,hit).isAccepted()) p.swingHand(Hand.MAIN_HAND);
                wait=20;
            }
            case OPEN -> {
                build.say("Opening the shulker box");
                if (!standing(c)) return;
                if (p.currentScreenHandler instanceof ShulkerBoxScreenHandler) { to(Stage.TAKE); wait=5; return; }
                if (ticks>100) { to(Stage.BREAK); return; }
                var hit=aim(Vec3d.ofCenter(spot));
                if (wait>0 || hit==null || !hit.getBlockPos().equals(spot)) return;
                c.interactionManager.interactBlock(p,Hand.MAIN_HAND,hit);
                p.swingHand(Hand.MAIN_HAND);
                wait=20;
            }
            case TAKE -> {
                build.say("Taking blocks from the shulker box");
                if (!(p.currentScreenHandler instanceof ShulkerBoxScreenHandler box)) { to(Stage.BREAK); return; }
                if (wait>0) return;
                int slot=next(box);
                if (slot<0 || ticks>200) {
                    p.closeHandledScreen();
                    to(Stage.BREAK);
                    wait=6;
                    return;
                }
                c.interactionManager.clickSlot(box.syncId,slot,0,SlotActionType.QUICK_MOVE,p);
                taken++;
                build.restocked();
                wait=AutoBuild.natural() ? 3 : 1;
            }
            case BREAK -> {
                build.say("Breaking the shulker box");
                if (world.getBlockState(spot).isAir()) { if (ticks>2) to(Stage.COLLECT); return; }
                if (!(world.getBlockState(spot).getBlock() instanceof ShulkerBoxBlock)) { to(Stage.COLLECT); return; }
                if (wait>0) return;
                if (ticks>600) { build.pause("Could not break the shulker box at "+spot.toShortString()); ticks=0; return; }
                if (build.walker.active()) { build.walker.tick(c); return; }
                var hit=aim(Vec3d.ofCenter(spot));
                if (hit==null || !hit.getBlockPos().equals(spot)) {
                    // Moved away meanwhile, for example during a pause.
                    if (p.getEyePos().distanceTo(Vec3d.ofCenter(spot))>build.reach()-.2) build.walker.begin(c,near(Vec3d.ofCenter(spot),2.5));
                    return;
                }
                Navigator.holdTool(c,p,world,world.getBlockState(spot),36);
                build.mine();
                if (c.interactionManager.updateBlockBreakingProgress(spot,hit.getSide())) p.swingHand(Hand.MAIN_HAND);
            }
            case COLLECT -> {
                build.say("Picking the shulker box up");
                if (carriedBoxes()>=boxes) {
                    build.walker.stop("");
                    fetched++;
                    stage=Stage.IDLE;
                    build.restocked();
                    return;
                }
                if (ticks>400) { build.pause("Pick the shulker box up near "+spot.toShortString()+", then resume"); ticks=0; return; }
                var drop=drop();
                if (build.walker.active()) { build.walker.tick(c); return; }
                if (drop==null || ticks<8 || ticks%10!=0) return;
                if (drop.squaredDistanceTo(p)>.8) build.walker.begin(c,near(drop.getEntityPos(),.9));
            }
            default -> { }
        }
    }
    private void giveUp(MinecraftClient c,String why) {
        reset();
        build.pause(why);
    }
    /** The box is there as expected. When someone else took it, go on without it. */
    private boolean standing(MinecraftClient c) {
        if (build.world().getBlockState(spot).getBlock() instanceof ShulkerBoxBlock) return true;
        to(Stage.COLLECT);
        return false;
    }
    private ItemEntity drop() {
        ItemEntity best=null;
        double nearest=100;
        for (var e:build.world().getEntitiesByClass(ItemEntity.class,new Box(spot).expand(6),i->isBox(i.getStack()))) {
            double d=e.squaredDistanceTo(Vec3d.ofCenter(spot));
            if (d<nearest) { nearest=d; best=e; }
        }
        return best;
    }
    private static RouteSearch.Goal near(Vec3d to,double close) {
        return new RouteSearch.Goal() {
            @Override public double distance(BlockPos q) { return Math.max(0,q.toBottomCenterPos().distanceTo(to)-close); }
            @Override public double finish(RouteSearch.Step s) {
                return new Vec3d(s.pos().getX()+.5,s.y(),s.pos().getZ()+.5).distanceTo(to)<=Math.max(close,.9) ? 0 : Double.NaN;
            }
        };
    }
    private BlockPos feet() { return BlockPos.ofFloored(build.owner().getX(),build.owner().getY()+.1,build.owner().getZ()); }

    /** The next container slot worth taking, or -1 when done. Keeps one slot free for the box itself. */
    private int next(ShulkerBoxScreenHandler box) {
        int extra=-1;
        for (int i=0;i<27;i++) {
            var stack=box.getSlot(i).getStack();
            if (stack.isEmpty() || !fits(stack)) continue;
            if (build.surplus(stack.getItem())<0) return i;
            if (extra<0 && build.spares()<32 && build.climbable(stack)) extra=i;
        }
        return extra;
    }
    private boolean fits(ItemStack stack) {
        int room=0;
        var inv=build.owner().getInventory();
        for (int s=0;s<36;s++) if (ItemStack.areItemsAndComponentsEqual(inv.getStack(s),stack)) room+=stack.getMaxCount()-inv.getStack(s).getCount();
        return room>=stack.getCount() || free()>1;
    }
    /** Hold the box with the most of what is needed. */
    private boolean holdBox(MinecraftClient c) {
        var inv=build.owner().getInventory();
        int best=-1, most=0;
        for (int s=0;s<36;s++) {
            int n=Math.min(1024,holds(inv.getStack(s),wanted));
            if (n>most || n==most && n>0 && s==inv.getSelectedSlot()) { most=n; best=s; }
        }
        if (best<0) return false;
        if (best<9) { if (inv.getSelectedSlot()!=best) inv.setSelectedSlot(best); return true; }
        int into=build.swapSlot();
        c.interactionManager.clickSlot(build.owner().playerScreenHandler.syncId,best,into,SlotActionType.SWAP,build.owner());
        inv.setSelectedSlot(into);
        return isBox(inv.getSelectedStack());
    }
    /** Turn the view to a point. Once it rests there: what the crosshair is on. */
    private BlockHitResult aim(Vec3d to) {
        var p=build.owner();
        var eye=p.getEyePos();
        var d=to.subtract(eye);
        float yaw=(float)Math.toDegrees(Math.atan2(-d.x,d.z)), pitch=(float)-Math.toDegrees(Math.atan2(d.y,d.horizontalLength()));
        build.rotator.look(yaw,pitch);
        if (!build.rotator.settled()) return null;
        return p.raycast(build.reach(),1f,false) instanceof BlockHitResult hit && hit.getType()==HitResult.Type.BLOCK ? hit : null;
    }
    /**
     * A free cell within reach for the box: on a whole floor that doesn't react to clicks, with room for the lid, off the
     * plan, away from liquids and fire, and not where the player stands.
     */
    private BlockPos place(Vec3d eye,BlockPos feet) {
        var w=build.world();
        BlockPos best=null;
        double cost=Double.MAX_VALUE;
        for (var q:BlockPos.iterate(feet.add(-3,-1,-3),feet.add(3,1,3))) {
            double flat=Math.hypot(q.getX()+.5-eye.x,q.getZ()+.5-eye.z);
            if (flat<1.1 || flat>3.4) continue;
            var p=q.toImmutable();
            var floor=w.getBlockState(p.down());
            if (!w.getBlockState(p).isAir() || !w.getBlockState(p.up()).isAir() || build.planned(p) || build.planned(p.up()) || build.planned(p.down())) continue;
            if (!floor.isFullCube(w,p.down()) || AutoBuild.interactive(floor) || RouteSearch.risky(w,p)) continue;
            boolean wet=false;
            for (var d:Direction.values()) wet|=!w.getFluidState(p.offset(d)).isEmpty();
            if (wet) continue;
            var top=new Vec3d(p.getX()+.5,p.getY(),p.getZ()+.5);
            if (eye.distanceTo(top)>build.reach()-.3) continue;
            var ray=w.raycast(new RaycastContext(eye,top.add(0,-.05,0),RaycastContext.ShapeType.OUTLINE,RaycastContext.FluidHandling.NONE,build.owner()));
            if (ray.getType()!=HitResult.Type.BLOCK || !ray.getBlockPos().equals(p.down()) || ray.getSide()!=Direction.UP) continue;
            // Level with the player and close by, so the drop is easy to collect.
            double c=Math.abs(flat-1.6)+Math.abs(p.getY()-feet.getY())*2;
            if (c<cost) { cost=c; best=p; }
        }
        return best;
    }
}
