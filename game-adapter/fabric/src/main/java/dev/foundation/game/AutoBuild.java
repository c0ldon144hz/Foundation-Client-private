package dev.foundation.game;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import net.minecraft.block.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.input.Input;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.item.*;
import net.minecraft.state.property.Properties;
import net.minecraft.util.*;
import net.minecraft.util.hit.*;
import net.minecraft.util.math.*;
import net.minecraft.world.RaycastContext;
import static dev.foundation.game.Schematic.Cell;

/** All input and plan mutations are confined to the client thread. */
final class AutoBuild {
    enum Phase { IDLE, RUNNING, PAUSED, COMPLETE }
    private Phase phase=Phase.IDLE;
    private Plan plan;
    private ClientWorld world;
    private ClientPlayerEntity owner;
    private final Deque<Cell> queue=new ArrayDeque<>();
    private final Map<BlockPos,BlockState> unverified=new HashMap<>();
    private int skipped, walkTicks, wait, previousSlot=-1, temporary=-1;
    private Input original, walk;
    private Cell awaiting;
    private BlockState desired, received;
    private CompletableFuture<BlockState> query;
    private BlockHitResult aimed;
    private Item using;
    private String status="Import a schematic to begin";
    private boolean creativeSlot;
    private long runTicks;
    Phase phase() { return phase; }
    Plan plan() { return plan; }
    boolean running() { return phase==Phase.RUNNING; }
    boolean busy() { return running() || phase==Phase.PAUSED; }
    int confirmed() { return phase==Phase.IDLE ? 0 : plan.cells().size()-queue.size(); }
    String status() { return status; }
    /** Percent of the plan confirmed. */
    int percent() { return plan==null || plan.cells().isEmpty() ? 0 : (int)(100L*confirmed()/plan.cells().size()); }
    /** Estimated seconds left from the pace so far, or -1 until enough time has passed to tell. */
    int etaSeconds() {
        int done=confirmed(), left=queue.size();
        if (runTicks<100 || done<=0 || left<=0) return -1;
        return (int)Math.min(Integer.MAX_VALUE,Math.ceil(left*(runTicks/20.0)/done));
    }
    static String clock(int seconds) {
        return seconds>=3600 ? "%d:%02d:%02d".formatted(seconds/3600,seconds/60%60,seconds%60) : "%d:%02d".formatted(seconds/60,seconds%60);
    }
    /** Short progress text such as "120 / 400 (30%) • ETA 1:05". */
    String progressText() {
        if (plan==null) return "";
        int eta=etaSeconds();
        return confirmed()+" / "+plan.cells().size()+" ("+percent()+"%)"+(eta>=0 && running() ? " • ETA "+clock(eta) : "");
    }
    Cell current() { return queue.peek(); }
    void replace(Plan next) {
        cancel();
        plan=next;
        status="Preview only • press Start to build";
    }
    void disconnect() {
        cancel();
        unverified.clear();
        status="Disconnected • review anchor before starting";
    }
    void cancel() {
        release();
        phase=Phase.IDLE;
        queue.clear();
        owner=null;
        world=null;
        runTicks=0;
        status="Cancelled";
    }
    void pause(String why) {
        if (!running()) return;
        release();
        phase=Phase.PAUSED;
        status=why;
    }
    void openMenu() {
        if (!running()) return;
        stopWalk();
        status="Suspended while open • Pause to stay stopped";
    }
    private void stopWalk() {
        if (owner!=null && walk!=null && owner.input==walk) owner.input=original;
        walk=null;
        original=null;
    }
    private void release() {
        stopWalk();
        var c=MinecraftClient.getInstance();
        if (owner!=null && owner==c.player && world==c.world) {
            var inv=owner.getInventory();
            if (creativeSlot && temporary>=0 && solo(c) && c.interactionManager!=null &&
                (inv.getStack(temporary).isOf(using) || inv.getStack(temporary).isOf(Items.BUCKET))) {
                inv.setStack(temporary,ItemStack.EMPTY);
                c.interactionManager.clickCreativeStack(ItemStack.EMPTY,36+temporary);
            }
            if (previousSlot>=0 && inv.getSelectedSlot()==temporary) inv.setSelectedSlot(previousSlot);
        }
        previousSlot=temporary=-1;
        creativeSlot=false;
        aimed=null;
        awaiting=null;
        received=null;
        query=null;
        using=null;
        wait=walkTicks=0;
    }
    private static boolean solo(MinecraftClient c) {
        return c.player!=null && c.player.isCreative() && c.isInSingleplayer() && c.getServer()!=null && !c.getServer().isRemote();
    }
    void start(MinecraftClient c,boolean resume) {
        if (plan==null || running() || resume!=(phase==Phase.PAUSED)) return;
        if (c.world==null || c.player==null || c.interactionManager==null || !c.player.isAlive() ||
            FieldTools.camera.active() || c.player.hasVehicle()) { status="Return to your player first"; return; }
        if (plan.creative() && !solo(c)) { status="Creative requires a private Creative world"; return; }
        if (resume && (world!=c.world || owner!=c.player)) { cancel(); return; }
        if (!resume) {
            owner=c.player;
            world=c.world;
            queue.clear();
            queue.addAll(plan.cells());
            runTicks=0;
        }
        skipped=0;
        phase=Phase.RUNNING;
        status="Checking target";
    }
    void received(ClientWorld level,BlockPos pos,BlockState state) {
        if (level!=MinecraftClient.getInstance().world) return;
        unverified.remove(pos);
        if (level==world && awaiting!=null && pos.equals(awaiting.pos())) received=state;
    }
    private void progress() {
        release();
        queue.remove();
        skipped=0;
        status="Confirmed";
        if (queue.isEmpty()) {
            phase=Phase.COMPLETE;
            status="Build complete in "+clock((int)(runTicks/20));
            var c=MinecraftClient.getInstance();
            if (c.getSoundManager()!=null) c.getSoundManager().play(net.minecraft.client.sound.PositionedSoundInstance.ui(net.minecraft.sound.SoundEvents.ENTITY_PLAYER_LEVELUP,1f,.6f));
        }
    }
    private void defer(String why) {
        release();
        queue.addLast(queue.removeFirst());
        if (++skipped>=queue.size()) pause(why);
    }
    private void confirm(MinecraftClient c) {
        wait++;
        // Integrated server reads run on the server thread. Never accept client prediction.
        var server=c.getServer();
        if (server!=null && query==null && wait%4==0) {
            var dimension=world.getRegistryKey();
            var pos=awaiting.pos();
            query=server.submit(() -> {
                var level=server.getWorld(dimension);
                return level!=null && level.isChunkLoaded(pos) ? level.getBlockState(pos) : null;
            });
        }
        if (query!=null && query.isDone()) {
            if (query.isCompletedExceptionally()) { pause("Server check failed"); return; }
            received=query.getNow(null);
            query=null;
        }
        if (received==desired && world.getBlockState(awaiting.pos())==desired) {
            unverified.remove(awaiting.pos());
            if (desired==awaiting.state()) progress();
            else { release(); status="Base confirmed • adding water"; }
        } else if (wait>60) pause("No matching server update • check block and orientation");
    }
    private void face(Vec3d point) {
        var delta=point.subtract(owner.getEyePos());
        owner.setYaw((float)Math.toDegrees(Math.atan2(-delta.x,delta.z)));
        owner.setPitch((float)-Math.toDegrees(Math.atan2(delta.y,delta.horizontalLength())));
    }
    private void approach(Vec3d point) {
        if (!plan.creative()) { pause("Walk within reach and resume"); return; }
        if (++walkTicks>160 || !owner.isOnGround() || owner.getAbilities().flying) {
            pause("Stand on a clear path within reach"); return;
        }
        var step=point.subtract(owner.getEntityPos()).multiply(1,0,1).normalize();
        var ahead=BlockPos.ofFloored(owner.getEntityPos().add(step.multiply(.85)));
        var floor=world.getBlockState(ahead.down());
        if (step.lengthSquared()<.1 || !floor.isSideSolidFullSquare(world,ahead.down(),Direction.UP) ||
            !world.isSpaceEmpty(owner,owner.getBoundingBox().offset(step.multiply(.6))) ||
            !world.getFluidState(ahead).isEmpty() || floor.isOf(Blocks.MAGMA_BLOCK) || world.getBlockState(ahead).isOf(Blocks.FIRE)) {
            pause("Path obstructed • reposition and resume"); return;
        }
        face(point);
        if (walk==null) {
            original=owner.input;
            walk=new Input() {
                @Override public void tick() {
                    movementVector=new Vec2f(0,.65f);
                    playerInput=new PlayerInput(true,false,false,false,false,false,false);
                }
            };
            owner.input=walk;
        }
        status="Walking to target";
    }
    private boolean select(MinecraftClient c,Item material) {
        if (material==Items.AIR) { pause("No placeable item for this block"); return false; }
        var inv=owner.getInventory();
        int slot=-1, free=-1;
        for (int i=0;i<9;i++) {
            if (inv.getStack(i).isOf(material)) { slot=i; break; }
            if (free<0 && inv.getStack(i).isEmpty()) free=i;
        }
        if (slot<0 && (!plan.creative() || free<0)) {
            pause(plan.creative() ? "Leave one hotbar slot empty" : "Put "+material.getName().getString()+" in hotbar");
            return false;
        }
        previousSlot=inv.getSelectedSlot();
        temporary=slot<0 ? free : slot;
        using=material;
        creativeSlot=slot<0;
        if (creativeSlot) {
            var stack=new ItemStack(material);
            inv.setStack(temporary,stack);
            c.interactionManager.clickCreativeStack(stack,36+temporary);
        }
        inv.setSelectedSlot(temporary);
        return true;
    }
    private BlockHitResult hit(Cell cell,boolean waterlog) {
        for (var side:Direction.values()) {
            var support=waterlog ? cell.pos() : cell.pos().offset(side);
            var face=side.getOpposite();
            var center=Vec3d.ofCenter(support).add(Vec3d.of(face.getVector()).multiply(.5));
            var eye=owner.getEyePos();
            if (eye.distanceTo(center)>owner.getBlockInteractionRange()-.03) continue;
            var ray=world.raycast(new RaycastContext(eye,center.lerp(Vec3d.ofCenter(support),.04),
                RaycastContext.ShapeType.OUTLINE,RaycastContext.FluidHandling.NONE,owner));
            if (ray.getType()==HitResult.Type.BLOCK && ray.getBlockPos().equals(support) &&
                (waterlog || ray.getSide()==face)) return ray;
        }
        return null;
    }
    void tick(MinecraftClient c) {
        if (!busy()) return;
        if (c.world!=world || c.player!=owner || !owner.isAlive() || owner.isRemoved()) { disconnect(); return; }
        if (!running()) return;
        if (c.currentScreen instanceof ToolScreen) return;
        if (FieldTools.camera.active() || c.currentScreen!=null || c.isPaused() || !c.isWindowFocused() ||
            owner.hasVehicle() || owner.hurtTime>0 || (plan.creative() && !solo(c)) ||
            c.interactionManager==null || (walk!=null && owner.input!=walk)) { pause("Paused • check player and world"); return; }
        runTicks++;
        if (awaiting!=null) { confirm(c); return; }
        Cell cell=queue.getFirst();
        var pos=cell.pos();
        if (world.isOutOfHeightLimit(pos) || !world.getWorldBorder().contains(pos)) { pause("Target outside world"); return; }
        if (!world.isChunkLoaded(pos)) { pause("Move closer to load target"); return; }
        var actual=world.getBlockState(pos);
        if (actual==cell.state()) {
            if (unverified.containsKey(pos)) {
                awaiting=cell; desired=actual; status="Verifying prior placement";
            } else progress();
            return;
        }
        var dry=cell.wet() ? cell.state().with(Properties.WATERLOGGED,false) : cell.state();
        boolean waterlog=cell.wet() && actual==dry;
        if (!waterlog && !actual.isReplaceable()) { defer("Occupied target or incorrect orientation"); return; }
        var center=Vec3d.ofCenter(pos);
        if (owner.getEyePos().distanceTo(center)>owner.getBlockInteractionRange()-.55) { approach(center); return; }
        stopWalk();
        if (aimed==null) {
            var target=hit(cell,waterlog);
            if (target==null) { defer("No visible support • reposition and resume"); return; }
            if (!select(c,waterlog ? Items.WATER_BUCKET : cell.item())) return;
            aimed=target;
            desired=waterlog ? cell.state() : dry;
            face(aimed.getPos());
            status="Aiming";
            return;
        }
        boolean bucket=using==Items.WATER_BUCKET || using==Items.LAVA_BUCKET;
        if (!owner.getMainHandStack().isOf(using) ||
            !(owner.raycast(owner.getBlockInteractionRange(),1,false) instanceof BlockHitResult view) ||
            view.getType()!=HitResult.Type.BLOCK || !view.getBlockPos().equals(aimed.getBlockPos()) ||
            view.getSide()!=aimed.getSide()) { pause("Aim changed • resume to retry"); return; }
        if (!bucket) {
            var context=new ItemPlacementContext(owner,Hand.MAIN_HAND,owner.getMainHandStack(),view);
            var predicted=desired.getBlock().getPlacementState(context);
            if (!context.getBlockPos().equals(pos) || predicted==null || predicted!=desired) {
                defer("Reposition for the requested block state"); return;
            }
        }
        awaiting=cell;
        unverified.put(pos,desired);
        var result=bucket ? c.interactionManager.interactItem(owner,Hand.MAIN_HAND)
                          : c.interactionManager.interactBlock(owner,Hand.MAIN_HAND,view);
        if (result.isAccepted()) owner.swingHand(Hand.MAIN_HAND);
        else { pause("Placement refused"); return; }
        status="Waiting for server";
    }
}
