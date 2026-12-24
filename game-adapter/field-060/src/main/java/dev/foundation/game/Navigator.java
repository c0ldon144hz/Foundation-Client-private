package dev.foundation.game;

import java.util.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.input.Input;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.block.*;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Hand;
import net.minecraft.util.PlayerInput;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.*;
import static dev.foundation.game.RouteSearch.*;

/**
 * The Path Finder: walks the player to a chosen place with normal movement keys. It serves the module of that name, and
 * AutoBuild through a {@link Host}, which decides what may be placed or mined and where to go.
 * <p>It can't get stuck in a loop. Every move that fails in practice is ruled out before planning again, so each new
 * route differs from the last, and after enough failures without progress it stops and says so.
 */
final class Navigator {
    private static final int NODES_PER_TICK=4000, FIRST_BUDGET=40_000, MAX_BUDGET=400_000, MAX_FAILS=14;
    enum Outcome { NONE, ARRIVED, NO_WAY, BLOCKED, TOOK_OVER, STOPPED }
    /** What another module allows the walker to do on its behalf. */
    interface Host {
        Options options();
        /** May this item be used up for bridges and pillars? */
        boolean building(ItemStack stack);
        /** Inventory slots that may be used: 9 for the hotbar only, or 36. */
        int slots();
        void placed(BlockPos pos);
    }
    final Rotator rotator;
    private final Host host;
    private Outcome outcome=Outcome.NONE;
    Navigator() { this(new Rotator(),null); }
    Navigator(Rotator rotator,Host host) { this.rotator=rotator; this.host=host; }
    /** How the last trip ended. */
    Outcome outcome() { return outcome; }
    private ClientPlayerEntity owner;
    private ClientWorld world;
    private Input original, keys;
    private BlockPos place;
    private Goal goal;
    private RouteSearch search, ahead;
    private List<Step> route=List.of();
    private boolean routeComplete;
    private int at, budget, fails, still, doorWait, checks, placeWait, homeSlot=-1, blocks, placed;
    private double closest;
    private final Set<Edge> banned=new HashSet<>();
    /** Breaking a block right now. The game would drop the progress each tick, as the attack key isn't held. */
    private boolean mining, pickaxe;
    private int mineTicks, mined;
    private final Map<BlockState,Double> toughness=new IdentityHashMap<>();
    boolean mining() { return active() && mining; }
    int mined() { return mined; }
    /** Simply walking along, so hands and view are free. */
    boolean strolling() { return active() && search==null && at<route.size() && (route.get(at).kind()==Kind.WALK || route.get(at).kind()==Kind.FLY); }
    private int forward, left;
    private boolean jump, sneak, sprint;
    private String status="Choose a destination";
    private long startedAt;
    /** A long trip flown by elytra, before walking the rest. Tried once per trip. */
    private Elytra flight;
    /** A flight that has landed but still has the chestplate to put back. */
    private Elytra parked;
    private boolean flightTried;

    boolean active() { return owner!=null; }
    String status() { return flight!=null ? flight.status() : status; }
    /** Where the flight means to set down, or null when not flying. */
    Vec3d touchdown() { return flying() ? flight.touchdown() : null; }
    private int paceTicks;
    private double paceLeft=-1, pace;
    /** Blocks nearer per second, smoothed, measured once a second. */
    private void pace() {
        if (place==null || ++paceTicks%20!=0) return;
        double now=Math.hypot(place.getX()+.5-owner.getX(),place.getZ()+.5-owner.getZ());
        if (paceLeft>=0) { double step=Math.max(0,paceLeft-now); pace=pace==0 ? step : pace*.7+step*.3; }
        paceLeft=now;
    }
    /** Time left at the present pace, for after the status. Empty while there is none to tell. */
    String eta() { return active() ? eta(paceLeft,pace) : ""; }
    static String eta(double left,double pace) { return left<4 || pace<.5 ? "" : " · "+AutoBuild.clock((int)Math.min(359_999,Math.ceil(left/pace))); }
    /** In the air on an elytra, steering with the view: nothing else may take the hands or the view now. */
    boolean flying() { return active() && flight!=null && flight.airborne(); }
    /** The movement keys during a flight. */
    void flightKeys(int forward,boolean jump) { hold(); this.forward=forward; this.jump=jump; }
    /** What is left of the route, for the line in the world. */
    List<Step> remaining() { return active() && !route.isEmpty() ? route.subList(Math.min(Math.max(0,at-1),route.size()),route.size()) : List.of(); }
    int placed() { return placed; }
    private Options options() {
        if (host!=null) return host.options();
        var s=FieldTools.settings;
        return new Options(s.navDoors,s.navSwim,s.navLeap,s.navDrop,s.navBridge ? blocks : 0,s.navMine && pickaxe ? this::toughness : null,null,false);
    }

    void toggle(MinecraftClient c) { if (active()) stop("Stopped"); else start(c); }
    void start(MinecraftClient c) {
        var s=FieldTools.settings;
        if (!s.navSet) { status="Choose a destination first"; return; }
        if (c.player==null || c.world==null || !c.player.isAlive()) return;
        FieldTools.digger.pause("Paused for the Path Finder");
        if (FieldTools.builder.running() || c.player.hasVehicle() || c.player.isSpectator()) {
            status="Finish building, FreeCam or riding first";
            return;
        }
        stop("");
        place=new BlockPos(s.navX,s.navY,s.navZ);
        // On the Nether roof, a destination under it can't be walked to: go to the spot right above it on the roof.
        double roof=Elytra.roofOf(c.world);
        if (c.player.getY()>=roof && s.navY!=RouteSearch.ANY_Y && s.navY<roof) {
            place=new BlockPos(s.navX,RouteSearch.ANY_Y,s.navZ);
            Notifications.post(Notifications.Kind.INFO,"Path Finder","Destination is under the roof · going to the spot above it");
        }
        begin(c,null);
    }
    /** Set off. A null goal means the destination from the settings. */
    void begin(MinecraftClient c,Goal to) {
        if (active()) stop("");
        owner=c.player;
        world=c.world;
        goal=to;
        outcome=Outcome.NONE;
        mined=mineTicks=0;
        banned.clear();
        fails=placed=paceTicks=0;
        paceLeft=-1;
        pace=0;
        homeSlot=owner.getInventory().getSelectedSlot();
        budget=host!=null ? 15_000 : FIRST_BUDGET;
        flight=null;
        flightTried=false;
        startedAt=System.nanoTime();
        status="Finding a way";
    }
    void stop(String why) {
        if (active() && outcome==Outcome.NONE) outcome=Outcome.STOPPED;
        mining=false;
        // Stopped on the ground after a flight: the chestplate goes back on. In the air the elytra stays, of course.
        for (var f:new Elytra[]{flight,parked}) if (f!=null) f.restore(MinecraftClient.getInstance());
        flight=parked=null;
        if (owner!=null && keys!=null && owner.input==keys) owner.input=FieldTools.camera.give(original);
        if (owner!=null && sprint) owner.setSprinting(false);
        if (owner!=null && homeSlot>=0) owner.getInventory().setSelectedSlot(homeSlot);
        homeSlot=-1;
        rotator.stop();
        owner=null;
        world=null;
        keys=original=null;
        search=ahead=null;
        route=List.of();
        hold();
        status=why;
    }
    private void hold() { forward=left=0; jump=sneak=sprint=false; }
    /** Stand still, crouched when hanging over an edge, so waiting there can't end in a fall. */
    private void rest() {
        hold();
        if (owner.getAbilities().flying && options().fly()) { owner.setVelocity(Vec3d.ZERO); return; }
        var under=owner.getBlockPos();
        sneak=owner.isOnGround() && world.getBlockState(under).getCollisionShape(world,under).isEmpty() &&
            world.getBlockState(under.down()).getCollisionShape(world,under.down()).isEmpty();
    }
    /** Stand still for a moment, for example to eat, and go on afterwards. */
    void idle() { mining=false; if (active() && keys!=null) rest(); }
    private void finish(Outcome how,String why) {
        outcome=how;
        if (host!=null && owner.getAbilities().flying && options().fly()) owner.setVelocity(Vec3d.ZERO);
        stop(why);
        if (host!=null) return;
        var c=MinecraftClient.getInstance();
        if (c.player!=null) Notifications.post(Notifications.Kind.WARNING,"Path Finder",why);
    }

    /** The place the player is in now. At the rim of a block that may be a neighbouring cell. Null in mid air. */
    static Step locate(net.minecraft.world.BlockView w,Vec3d at,Options o) {
        Step best=null;
        double nearest=Double.MAX_VALUE;
        var cell=BlockPos.ofFloored(at.x,at.y+1e-3,at.z);
        if (o.fly()) {
            for (var p:BlockPos.iterate(cell.add(-1,-1,-1),cell.add(1,1,1))) {
                double far=new Vec3d(p.getX()+.5,p.getY()+HOVER,p.getZ()+.5).squaredDistanceTo(at);
                if (far<nearest && airy(w,p,o)) { nearest=far; best=new Step(p.toImmutable(),p.getY()+HOVER,Kind.FLY); }
            }
            return best;
        }
        for (int dy=1;dy>=-1;dy--) for (int dx=-1;dx<=1;dx++) for (int dz=-1;dz<=1;dz++) {
            var p=cell.add(dx,dy,dz);
            double off=Math.max(Math.abs(p.getX()+.5-at.x),Math.abs(p.getZ()+.5-at.z));
            if (off>.81) continue;
            double s=stand(w,p,o);
            double tall=Math.abs(s-at.y);
            // On the low half of a stair the floor of the place is half a block up: one step away.
            boolean half=s>at.y && tall<=.6;
            if (Double.isNaN(s) || tall>(water(w,p) || climbable(w,p) ? 1.01 : .3) && !half) continue;
            double score=off+tall*.5+(half && tall>.3 ? 1 : 0);
            if (score<nearest) { nearest=score; best=new Step(p,s,Kind.WALK); }
        }
        return best;
    }
    /** A plain, soft, full block, the kind worth leaving behind. */
    static boolean plain(net.minecraft.world.BlockView world,ItemStack stack) {
        if (!(stack.getItem() instanceof BlockItem b) || b.getBlock() instanceof FallingBlock || b.getBlock() instanceof BlockWithEntity) return false;
        var s=b.getBlock().getDefaultState();
        float hard=s.getHardness(world,BlockPos.ORIGIN);
        return !AutoBuild.interactive(s) && s.isFullCube(world,BlockPos.ORIGIN) && hard>=0 && hard<=2.5f;
    }
    private boolean building(ItemStack stack) { return host!=null ? host.building(stack) : plain(world,stack); }
    private int slots() { return host!=null ? host.slots() : 36; }
    private int carried() {
        int n=0;
        for (int s=0;s<slots();s++) if (building(owner.getInventory().getStack(s))) n+=owner.getInventory().getStack(s).getCount();
        return n;
    }
    /** Ticks to take a block of this kind away again with the best tool carried. */
    static double removal(ClientPlayerEntity owner,ClientWorld world,ItemStack stack,int slots) {
        if (!(stack.getItem() instanceof BlockItem b)) return Double.POSITIVE_INFINITY;
        var s=b.getBlock().getDefaultState();
        return breakTicks(owner,world,s,bestTool(owner,world,s,slots));
    }
    /** Hold the building block that is quickest to remove again, taking it from the inventory if need be. */
    private boolean holdBlock(MinecraftClient c) {
        var inv=owner.getInventory();
        int best=-1;
        double quickest=Double.POSITIVE_INFINITY;
        for (int s=0;s<slots();s++) {
            if (!building(inv.getStack(s))) continue;
            double time=removal(owner,world,inv.getStack(s),slots())+(s==inv.getSelectedSlot() ? 0 : s<9 ? .5 : 1);
            if (time<quickest) { quickest=time; best=s; }
        }
        if (best<0) return false;
        if (best<9) { if (best!=inv.getSelectedSlot()) inv.setSelectedSlot(best); return true; }
        int into=freeSlot(owner);
        c.interactionManager.clickSlot(owner.playerScreenHandler.syncId,best,into,SlotActionType.SWAP,owner);
        inv.setSelectedSlot(into);
        return building(inv.getStack(into));
    }
    /** Put down the block a bridge or pillar step needs. True while that is still going on. */
    private boolean place(MinecraftClient c,Step from,Step to,Vec3d pos) {
        boolean lower=to.kind()==Kind.LOWER, bridge=to.kind()==Kind.BRIDGE || lower;
        if (!to.kind().places()) return false;
        var spot=to.pos().down();
        if (!world.getBlockState(spot).isReplaceable()) return false;
        hold();
        status=lower ? "Building a way down" : bridge ? "Bridging" : "Pillaring up";
        if (placeWait>0) placeWait--;
        if (!holdBlock(c)) { blocks=0; plan(); return true; }
        var support=from.pos().down();
        var middle=center(from);
        var eye=owner.getEyePos();
        Direction face;
        if (bridge) {
            int dx=to.pos().getX()-from.pos().getX(), dz=to.pos().getZ()-from.pos().getZ();
            face=dx>0 ? Direction.EAST : dx<0 ? Direction.WEST : dz>0 ? Direction.SOUTH : Direction.NORTH;
            // Crouch out over the edge, which can't fall, until the front of the block underfoot comes into view.
            sneak=true;
            var lean=new Vec3d(middle.x+dx*.76,pos.y,middle.z+dz*.76);
            press(pos,lean,.04);
            var point=new Vec3d(middle.x+dx*.5,from.y()-.4,middle.z+dz*.5);
            if (lower) {
                var side=RouteSearch.hold(world,spot,face);
                if (side==null) { plan(); return true; }
                support=spot.offset(side);
                face=side.getOpposite();
                point=Vec3d.ofCenter(spot).add(Vec3d.of(side.getVector()).multiply(.5));
            }
            // Aimed from where the eyes will be, so the view stays put while edging out.
            var out=new Vec3d(lean.x,eye.y,lean.z);
            look(yaw(out,point),pitch(out,point));
        } else {
            face=Direction.UP;
            press(pos,middle,.12);
            sneak=owner.isOnGround() && Math.hypot(middle.x-pos.x,middle.z-pos.z)>.2;
            look(owner.getYaw(),90);
            if (owner.isOnGround()) { jump=owner.getPitch()>80 && placeWait==0 && Math.hypot(middle.x-pos.x,middle.z-pos.z)<.25; return true; }
            if (pos.y<from.y()+1.02) return true;
        }
        if (placeWait>0 || !(owner.raycast(owner.getBlockInteractionRange(),1f,false) instanceof BlockHitResult hit) ||
            hit.getType()!=HitResult.Type.BLOCK || !hit.getBlockPos().equals(support) || hit.getSide()!=face) return true;
        if (c.interactionManager.interactBlock(owner,Hand.MAIN_HAND,hit).isAccepted()) {
            owner.swingHand(Hand.MAIN_HAND);
            placed++;
            if (host!=null) host.placed(spot);
        }
        placeWait=4;
        return true;
    }
    /** Press the movement keys that lead to a point, or none when within {@code close} of it. */
    private void press(Vec3d pos,Vec3d to,double close) {
        int held=Math.hypot(to.x-pos.x,to.z-pos.z)<close ? 5 : AutoBuild.keys(yaw(pos,to)-owner.getYaw());
        forward=(held>>2)-1;
        left=(held&3)-1;
    }
    /** Cost of breaking this kind of block with the best tool carried. Containers and the like are left alone. */
    private double toughness(BlockPos pos,BlockState s) {
        return toughness.computeIfAbsent(s,k->{
            if (k.getBlock() instanceof BlockWithEntity || AutoBuild.interactive(k)) return Double.POSITIVE_INFINITY;
            double ticks=breakTicks(owner,world,k,bestTool(owner,world,k,slots()));
            return ticks>160 ? Double.POSITIVE_INFINITY : 2+ticks/4.6;
        });
    }
    static double breakTicks(ClientPlayerEntity owner,ClientWorld world,BlockState s,int slot) {
        float hard=s.getHardness(world,BlockPos.ORIGIN);
        if (hard<0) return Double.POSITIVE_INFINITY;
        var tool=owner.getInventory().getStack(slot);
        double speed=speed(tool.getMiningSpeedMultiplier(s),ToolCare.level(tool,net.minecraft.enchantment.Enchantments.EFFICIENCY));
        if (net.minecraft.entity.effect.StatusEffectUtil.hasHaste(owner)) speed*=1+.2*(net.minecraft.entity.effect.StatusEffectUtil.getHasteAmplifier(owner)+1);
        return Math.ceil(hard*(!s.isToolRequired() || tool.isSuitableFor(s) ? 30 : 100)/speed);
    }
    /** Efficiency only helps a tool that is made for the block. */
    static double speed(double base,int efficiency) { return base>1 && efficiency>0 ? base+efficiency*efficiency+1 : base; }
    /** Nearly broken tools are spared. */
    private static boolean usable(ItemStack s) { return usable(s,ToolCare.least()); }
    static boolean usable(ItemStack s,int least) { return ToolCare.left(s)>least; }
    static int bestTool(ClientPlayerEntity owner,ClientWorld world,BlockState s,int slots) { return bestTool(owner,world,s,slots,ToolCare.least()); }
    /** The slot with the quickest tool that has more than {@code least} uses left. The held one wins a tie. */
    static int bestTool(ClientPlayerEntity owner,ClientWorld world,BlockState s,int slots,int least) {
        var inv=owner.getInventory();
        int best=inv.getSelectedSlot();
        double time=usable(inv.getStack(best),least) ? breakTicks(owner,world,s,best) : Double.POSITIVE_INFINITY;
        for (int i=0;i<slots;i++) {
            if (!usable(inv.getStack(i),least)) continue;
            double t=breakTicks(owner,world,s,i);
            // Prefer the hotbar unless the inventory holds something clearly better.
            if (t+(i<9 ? 0 : 4)<time) { time=t+(i<9 ? 0 : 4); best=i; }
        }
        return best;
    }
    /** Hotbar slot to swap something into: a free one, else one with blocks rather than with a weapon or food. */
    static int freeSlot(ClientPlayerEntity owner) {
        var inv=owner.getInventory();
        for (int k=0;k<9;k++) if (inv.getStack(k).isEmpty()) return k;
        for (int k=8;k>=0;k--) if (inv.getStack(k).getItem() instanceof BlockItem) return k;
        return 8;
    }
    static void holdTool(MinecraftClient c,ClientPlayerEntity owner,ClientWorld world,BlockState s,int slots) {
        hold(c,owner,bestTool(owner,world,s,slots));
    }
    /** Take the item in this inventory slot in hand. */
    static void hold(MinecraftClient c,ClientPlayerEntity owner,int tool) {
        var inv=owner.getInventory();
        if (tool<9) { if (inv.getSelectedSlot()!=tool) inv.setSelectedSlot(tool); return; }
        int into=freeSlot(owner);
        c.interactionManager.clickSlot(owner.playerScreenHandler.syncId,tool,into,SlotActionType.SWAP,owner);
        inv.setSelectedSlot(into);
    }
    /** Break what is in the way of a mining step. True while that is still going on. */
    private boolean mine(MinecraftClient c,Step from,Step to,Vec3d pos,Options o) {
        if (to.kind()!=Kind.MINE && to.kind()!=Kind.DIG) return false;
        var cells=obstacles(world,from,to,o);
        if (cells.isEmpty()) { mineTicks=0; return false; }
        if (++mineTicks>260) return false;
        hold();
        still=0;
        status="Mining";
        var middle=center(from);
        double off=Math.hypot(middle.x-pos.x,middle.z-pos.z);
        press(pos,middle,to.kind()==Kind.DIG ? .12 : .2);
        // The way changed since the search, and this must not be broken any more.
        var cell=cells.getFirst();
        if (o.miner()==null || o.miner().cost(cell,world.getBlockState(cell))>1e6) { plan(); return true; }
        var eye=owner.getEyePos();
        var block=Vec3d.ofCenter(cell);
        boolean upright=Math.hypot(block.x-eye.x,block.z-eye.z)<.35;
        look(upright ? owner.getYaw() : yaw(eye,block),upright ? (block.y>eye.y ? -90 : 90) : pitch(eye,block));
        if (!owner.isOnGround() || off>.45) return true;
        if (!(owner.raycast(owner.getBlockInteractionRange(),1f,false) instanceof BlockHitResult hit) || hit.getType()!=HitResult.Type.BLOCK) return true;
        var state=world.getBlockState(hit.getBlockPos());
        // Grass and the like in front of it goes too.
        if (!cells.contains(hit.getBlockPos()) && !((host==null || o.miner().cost(hit.getBlockPos(),state)<1e6) && state.getHardness(world,hit.getBlockPos())==0 && state.isReplaceable())) return true;
        holdTool(c,owner,world,state,slots());
        mining=true;
        if (c.interactionManager.updateBlockBreakingProgress(hit.getBlockPos(),hit.getSide())) owner.swingHand(Hand.MAIN_HAND);
        if (world.getBlockState(hit.getBlockPos()).isAir()) { mined++; mineTicks=0; }
        return true;
    }
    private void plan() {
        mining=false;
        mineTicks=0;
        blocks=carried();
        toughness.clear();
        pickaxe=false;
        for (int s=0;s<36;s++) pickaxe|=owner.getInventory().getStack(s).isIn(net.minecraft.registry.tag.ItemTags.PICKAXES) && usable(owner.getInventory().getStack(s));
        var here=locate(world,owner.getEntityPos(),options());
        route=List.of();
        ahead=null;
        rest();
        // On firm ground of an odd shape: start from there as it is. In the air: try again next tick.
        if (here==null && owner.isOnGround()) here=new Step(BlockPos.ofFloored(owner.getX(),owner.getY()+1e-3,owner.getZ()),owner.getY(),Kind.WALK);
        if (here==null) { search=null; return; }
        if (place!=null && host==null) goal=RouteSearch.at(world,place,options());
        search=new RouteSearch(world,here,goal,options(),banned,budget);
    }
    private void use(RouteSearch done) {
        route=done.route();
        routeComplete=done.complete();
        at=Math.min(1,route.size()-1);
        still=0;
        closest=Double.MAX_VALUE;
    }

    void tick(MinecraftClient c) {
        if (!active()) return;
        mining=false;
        if (c.player!=owner || c.world!=world || !owner.isAlive()) { stop("Stopped"); return; }
        if (host==null && FieldTools.builder.running() || owner.hasVehicle()) { stop("Stopped"); return; }
        if (keys!=null && owner.input!=keys) { stop("Stopped"); return; }
        var k=c.options;
        if (c.currentScreen==null && !FieldTools.camera.active() && (k.forwardKey.isPressed() || k.backKey.isPressed() || k.leftKey.isPressed() || k.rightKey.isPressed())) {
            finish(Outcome.TOOK_OVER,"You took over");
            return;
        }
        if (host==null) pace();
        if (keys==null) {
            original=FieldTools.camera.own(owner.input);
            keys=new Input() {
                @Override public void tick() {
                    float scale=forward!=0 && left!=0 ? .70710677f : 1;
                    movementVector=new Vec2f(left*scale,forward*scale);
                    playerInput=new PlayerInput(forward>0,forward<0,left>0,left<0,jump,sneak,sprint);
                }
            };
            owner.input=keys;
        }
        if (parked!=null && parked.restore(c)) parked=null;
        if (host==null && flight==null && !flightTried && search==null && route.isEmpty()) {
            flightTried=true;
            String[] why={""};
            flight=Elytra.plan(this,owner,world,place,why);
            if (flight==null && !why[0].isEmpty()) Notifications.post(Notifications.Kind.INFO,"Path Finder",why[0]);
        }
        // A flight carries on with a screen open: there is no standing still in the air.
        if (flight!=null) {
            if (flight.tick(c)) return;
            var done=flight;
            flight=null;
            if (!done.restore(c)) parked=done;
            status=done.ended();
            if (!done.ended().isEmpty()) Notifications.post(done.ended().startsWith("Landed") ? Notifications.Kind.SUCCESS : Notifications.Kind.WARNING,"Path Finder",done.ended());
            route=List.of();
            search=ahead=null;
            hold();
        }
        if (c.currentScreen!=null) { rest(); return; }
        if (search==null && route.isEmpty()) {
            plan();
            if (search==null) { jump=owner.isTouchingWater(); return; }
        }
        if (search!=null) {
            rest();
            jump=owner.isTouchingWater();
            if (!search.advance(NODES_PER_TICK)) { status="Finding a way"; return; }
            var done=search;
            search=null;
            // For another module only a long way there is worth walking in parts.
            if (!done.complete() && done.gain()<(host!=null ? 12 : 3)) {
                if (host!=null && (budget>=60_000 || done.span()<24 || done.exhausted() && banned.isEmpty())) { finish(Outcome.NO_WAY,"No way there"); return; }
                if (done.exhausted() && !banned.isEmpty()) { banned.clear(); if (++fails<=MAX_FAILS) { plan(); return; } }
                if (done.exhausted() || budget>=MAX_BUDGET) { finish(Outcome.NO_WAY,"No way there"+(FieldTools.settings.navBridge && blocks==0 ? " · carry blocks to bridge" : "")); return; }
                // A dead end nearby, such as a long wall: look much further before giving up.
                budget=Math.min(MAX_BUDGET,budget*4);
                plan();
                return;
            }
            use(done);
        }
        walk(c);
    }

    private void walk(MinecraftClient c) {
        var pos=owner.getEntityPos();
        // Plan the next stretch of a long trip while still walking this one.
        if (!routeComplete && route.size()-at<20 && ahead==null && route.size()>1)
            ahead=new RouteSearch(world,route.getLast(),goal,options(),banned,budget);
        if (ahead!=null) ahead.advance(NODES_PER_TICK/2);
        while (at<route.size() && reached(pos)) { at++; still=0; closest=Double.MAX_VALUE; if (at%4==0) fails=0; }
        if (at>=route.size()) {
            if (routeComplete) {
                finish(Outcome.ARRIVED,String.format(Locale.ROOT,"Arrived in %.0f s",(System.nanoTime()-startedAt)/1e9));
                return;
            }
            if (ahead!=null && ahead.finished() && (ahead.complete() || ahead.gain()>=3)) { var next=ahead; ahead=null; use(next); }
            else if (ahead!=null && !ahead.finished()) { rest(); return; }
            else { plan(); return; }
        }
        var to=route.get(at);
        var from=at>0 ? route.get(at-1) : to;
        var o=options();
        if (o.fly()) { fly(pos,to); return; }
        // The world changed on the way: go round instead of into it.
        if (++checks%3==0) for (int i=Math.max(1,at);i<Math.min(route.size(),at+8);i++)
            // Pillaring and digging down change the very place they start from, so that step can't be judged half way.
            if (!(i==at && (route.get(i).kind()==Kind.PILLAR || route.get(i).kind()==Kind.DIG)) && !valid(world,route.get(i-1),route.get(i),o)) { status="Something changed · new route"; plan(); return; }
        var target=center(to);
        double side=across(pos,center(from),target);
        boolean settled=owner.isOnGround() || owner.isTouchingWater() || owner.isClimbing();
        if (settled && (side>1.1 || pos.y<Math.min(from.y(),to.y())-1.3)) { plan(); return; }

        double gap=Math.hypot(target.x-pos.x,target.z-pos.z)+Math.abs(to.y()-pos.y)*.5;
        if (gap<closest-.03) { closest=gap; still=0; } else still++;
        if (still>(to.kind().places() ? 80 : 34)) {
            banned.add(new Edge(from.pos().asLong(),to.pos().asLong()));
            if (++fails>MAX_FAILS) { finish(Outcome.BLOCKED,"Blocked · could not get past here"); return; }
            status="Blocked here · trying another way";
            plan();
            return;
        }
        if (door(c,from,to) || place(c,from,to,pos) || mine(c,from,to,pos,o)) return;
        steer(pos,from,to,target,o);
    }
    private static Vec3d center(Step s) { return new Vec3d(s.pos().getX()+.5,s.y(),s.pos().getZ()+.5); }
    /** Distance from the line between two places, looking from above. */
    static double across(Vec3d p,Vec3d a,Vec3d b) {
        double dx=b.x-a.x, dz=b.z-a.z, len=dx*dx+dz*dz;
        double t=len<1e-6 ? 0 : Math.clamp(((p.x-a.x)*dx+(p.z-a.z)*dz)/len,0,1);
        return Math.hypot(p.x-a.x-dx*t,p.z-a.z-dz*t);
    }
    private boolean reached(Vec3d pos) {
        var to=route.get(at);
        if (to.kind()==Kind.FLY || route.getFirst().kind()==Kind.FLY) return center(to).squaredDistanceTo(pos)<.01;
        if (to.kind()==Kind.DIG && pos.y>to.y()+.3) return false;
        // Leaning out over a place that has no block yet isn't being there.
        if (to.kind().places() && world.getBlockState(to.pos().down()).isReplaceable()) return false;
        var target=center(to);
        double flat=Math.hypot(target.x-pos.x,target.z-pos.z), tall=Math.abs(pos.y-to.y());
        boolean water=water(world,to.pos());
        if (at==route.size()-1) return flat<(host!=null && !water && to.kind()!=Kind.CLIMB ? .14 : .25) && tall<(water ? 1 : .55) && (owner.isOnGround() || water || owner.isClimbing());
        var next=route.get(at+1);
        if (to.kind()==Kind.CLIMB || next.kind()==Kind.CLIMB) return flat<.4 && tall<.35;
        if (tall>(water ? 1 : .55)) return false;
        // Line up before a jump over a gap; elsewhere cutting in a little is fine.
        if (next.kind()==Kind.LEAP) return flat<.2 && owner.isOnGround();
        if (!owner.isOnGround() && !water) return false;
        // Beside lava, magma and the like, no corner is cut.
        if (risky(world,to.pos()) || risky(world,next.pos())) return flat<.2;
        if (flat<.3) return true;
        // Already past it on the way to the next one: never turn back for a missed point.
        var after=center(next);
        double dx=after.x-target.x, dz=after.z-target.z;
        return flat<.8 && (pos.x-target.x)*dx+(pos.z-target.z)*dz>0 && across(pos,target,after)<.3;
    }
    /** Open a closed door or gate in the way. True while waiting for it. */
    private boolean door(MinecraftClient c,Step from,Step to) {
        for (var p:List.of(to.pos(),from.pos())) {
            var s=world.getBlockState(p);
            if (!RouteSearch.door(s) || isOpen(s) || p.equals(from.pos()) && !from.pos().equals(owner.getBlockPos())) continue;
            var eye=owner.getEyePos();
            var shape=s.getCollisionShape(world,p);
            if (shape.isEmpty()) continue;
            // Only a panel that this step goes through matters, not one on the far side of the same place.
            var panel=shape.getBoundingBox().offset(p);
            var way=panel.expand(.25,1,.25);
            var a=center(from).add(0,.5,0);
            var b=center(to).add(0,.5,0);
            if (!way.contains(a) && !way.contains(b) && way.raycast(a,b).isEmpty()) continue;
            // Aim at the panel itself: from inside the doorway the middle of the block is thin air.
            var middle=panel.getCenter();
            if (eye.distanceTo(middle)>3) return false;
            hold();
            status="Opening a door";
            look(yaw(eye,middle),pitch(eye,middle));
            if (doorWait>0) { doorWait--; return true; }
            if (owner.raycast(owner.getBlockInteractionRange(),1f,false) instanceof BlockHitResult hit && hit.getType()==HitResult.Type.BLOCK &&
                (hit.getBlockPos().equals(p) || hit.getBlockPos().equals(p.up())) && RouteSearch.door(world.getBlockState(hit.getBlockPos()))) {
                c.interactionManager.interactBlock(owner,Hand.MAIN_HAND,hit);
                owner.swingHand(Hand.MAIN_HAND);
                doorWait=8;
            }
            return true;
        }
        return false;
    }
    /** Creative flight: straight from cell to cell of the route, which are all open, stopping dead at the end. */
    private void fly(Vec3d pos,Step to) {
        hold();
        status="Flying · "+left()+" to go";
        for (int i=at;i<Math.min(route.size(),at+3);i++) if (!airy(world,route.get(i).pos(),options())) { plan(); return; }
        if (!owner.getAbilities().flying) { owner.getAbilities().flying=true; owner.sendAbilitiesUpdate(); }
        var way=center(to).subtract(pos);
        double far=way.length();
        owner.setVelocity(far<.5 ? way : way.multiply(.5/far));
        var view=center(route.getLast());
        if (Math.hypot(view.x-pos.x,view.z-pos.z)>1.5) glance(yaw(pos,view),15);
    }
    private void steer(Vec3d pos,Step from,Step to,Vec3d target,Options o) {
        status=switch (to.kind()) { case SWIM -> "Swimming"; case CLIMB -> "Climbing"; default -> "Walking"; }+" · "+left()+" to go";
        var start=center(from);
        // Aim a little ahead along the line between two places. That pulls the walk back onto the line.
        double dx=target.x-start.x, dz=target.z-start.z, len=Math.hypot(dx,dz);
        var aim=target;
        if (len>.01 && to.kind()!=Kind.LEAP) {
            double t=Math.clamp(((pos.x-start.x)*dx+(pos.z-start.z)*dz)/(len*len)+.7/len,0,1);
            aim=new Vec3d(start.x+dx*t,target.y,start.z+dz*t);
        }
        double flat=Math.hypot(aim.x-pos.x,aim.z-pos.z);
        float heading=flat<.02 ? owner.getYaw() : yaw(pos,aim);
        boolean air=!owner.isOnGround() && !owner.isTouchingWater() && !owner.isClimbing();
        boolean careful=careful(o);
        // Look where the route leads, a few places on, with a soft turn, so the view sweeps along the way instead of
        // twitching at every block. The keys are pressed relative to the view, so it doesn't have to keep up exactly.
        // Beside a drop or lava, the view lines up exactly with the next step instead, so every key press is straight.
        var view=center(route.get(Math.min(route.size()-1,at+(careful ? 0 : 3))));
        if (Math.hypot(view.x-pos.x,view.z-pos.z)>.5) { if (careful) look(yaw(pos,view),12); else glance(yaw(pos,view),12); }
        int held=flat<.06 ? 5 : AutoBuild.keys(heading-owner.getYaw());
        forward=(held>>2)-1;
        left=(held&3)-1;
        jump=sneak=false;
        double rise=to.y()-pos.y;
        switch (to.kind()) {
            case JUMP, MINE -> jump=owner.isOnGround() && rise>.55;
            case LEAP -> {
                double along=len<.01 ? 0 : ((pos.x-start.x)*dx+(pos.z-start.z)*dz)/len;
                jump=owner.isOnGround() && along>.35;
            }
            case SWIM -> { jump=rise>-.2; sneak=rise<-.7; }
            case CLIMB -> { jump=rise>.05; if (rise<-.05 && owner.isClimbing() && flat<.25) forward=left=0; }
            default -> jump=owner.isTouchingWater() && rise>-.3;
        }
        // Wedged on a corner: a hop frees most of those before the move is ruled out.
        if (still>14 && still%10<2 && owner.isOnGround() && !careful) jump=true;
        boolean straight=forward==1 && left==0 && Math.abs(MathHelper.wrapDegrees(heading-owner.getYaw()))<15;
        sprint=FieldTools.settings.navSprint && straight && !careful && !owner.isTouchingWater() && (air ? owner.isSprinting() : run());
        if (!sprint && owner.isSprinting()) owner.setSprinting(false);
        // AutoBuild checked its clicks from the middle of the last place, so creep up to exactly there.
        if (host!=null && at==route.size()-1 && flat<.6 && owner.isOnGround() && Math.abs(rise)<.3) sneak=true;
        // Stay crouched while a bridge goes on, so stopping at its end is safe.
        if (to.kind()==Kind.BRIDGE && at+1<route.size() && route.get(at+1).kind()==Kind.BRIDGE) sneak=true;
        // Magma burns whoever touches its top, unless crouching.
        if (careful && owner.isOnGround() && magma(owner.getBlockPos().down())) sneak=true;
        // Edge of a drop or lava alongside: crouch if drifting off the line, since crouching can't fall off.
        if (careful && owner.isOnGround() && (to.kind()==Kind.WALK || to.kind()==Kind.BRIDGE) && across(pos,start,target)>.22) sneak=true;
    }
    private int left() {
        return (int)Math.round(goal.distance(owner.getBlockPos()));
    }
    /** Nothing but level walking for the next few places. */
    private boolean run() {
        if (route.size()-at<4) return false;
        for (int i=at;i<at+4;i++) if (route.get(i).kind()!=Kind.WALK) return false;
        return true;
    }
    private boolean magma(BlockPos floor) {
        for (var p:BlockPos.iterate(floor.add(-1,0,-1),floor.add(1,0,1))) if (world.getBlockState(p).isOf(Blocks.MAGMA_BLOCK)) return true;
        return false;
    }
    private boolean careful(Options o) {
        for (int i=Math.max(0,at-1);i<Math.min(route.size(),at+2);i++)
            if (risky(world,route.get(i).pos()) || ledge(world,route.get(i).pos(),o)) return true;
        return false;
    }
    void look(float yaw,float pitch) { rotator.look(yaw,pitch); }
    /** A soft, slow turn of the view while travelling, where it only shows the way. */
    void glance(float yaw,float pitch) { rotator.glance(yaw,pitch); }
    private static float yaw(Vec3d from,Vec3d to) { return (float)Math.toDegrees(Math.atan2(from.x-to.x,to.z-from.z)); }
    private static float pitch(Vec3d from,Vec3d to) {
        return (float)-Math.toDegrees(Math.atan2(to.y-from.y,Math.hypot(to.x-from.x,to.z-from.z)));
    }

    /** "x y z" or "x z", separated by spaces or commas, as copied from F3 or a chat message. Null when it is neither. */
    static BlockPos parse(String text) {
        if (text==null) return null;
        var m=java.util.regex.Pattern.compile("-?\\d+(?:\\.\\d+)?").matcher(text.length()>200 ? "" : text);
        var n=new ArrayList<Integer>();
        while (m.find()) {
            double v=Double.parseDouble(m.group());
            if (Math.abs(v)>30_000_000) return null;
            n.add(MathHelper.floor(v));
        }
        if (n.size()==2) return new BlockPos(n.get(0),ANY_Y,n.get(1));
        return n.size()==3 && Math.abs(n.get(1))<=2048 ? new BlockPos(n.get(0),n.get(1),n.get(2)) : null;
    }
}
