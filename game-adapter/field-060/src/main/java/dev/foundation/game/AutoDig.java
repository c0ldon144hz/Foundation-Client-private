package dev.foundation.game;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.*;
import net.minecraft.block.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.*;
import net.minecraft.util.math.*;
import net.minecraft.world.RaycastContext;

/**
 * Digs out everything between two corner blocks, from the top layer down, with the camera, crosshair and mining speed of
 * the player. Uses the Path Finder to get around, which may dig and place blocks inside the area only. Containers,
 * workstations and whatever holds back water or lava are left standing.
 */
final class AutoDig {
    enum Phase { IDLE, COUNTING, RUNNING, PAUSED, DONE }
    static final int MAX_SIDE=256, MAX_VOLUME=1_000_000;
    private static final int READS=60_000, MAX_PASSES=3;
    final Rotator rotator=new Rotator();
    final Navigator walker=new Navigator(rotator,new Navigator.Host() {
        @Override public RouteSearch.Options options() {
            return new RouteSearch.Options(true,true,false,3,spare(),(p,s)->inside(p) && diggable(p,s) ? 1+ticksFor(s)/15 : Double.POSITIVE_INFINITY,
                p->inside(BlockPos.fromLong(p)),false);
        }
        @Override public boolean building(ItemStack stack) { return Navigator.plain(world,stack); }
        @Override public int slots() { return 36; }
        @Override public void placed(BlockPos pos) { }
    });
    private Phase phase=Phase.IDLE;
    private ClientPlayerEntity owner;
    private ClientWorld world;
    private BlockPos min, max;
    private int layer, passes, total, mined, minedAtPass, homeSlot=-1, aimTicks, failures, cursor;
    private long ticks, worked;
    private BlockPos target;
    private Vec3d point;
    private boolean mining;
    /** Blocks that could not be reached or hit in this pass. */
    private final LongOpenHashSet given=new LongOpenHashSet();
    private final Map<BlockState,Double> times=new IdentityHashMap<>();
    private String status="Set two corners";

    Phase phase() { return phase; }
    String status() { return status; }
    boolean running() { return phase==Phase.RUNNING || phase==Phase.COUNTING; }
    boolean busy() { return running() || phase==Phase.PAUSED; }
    boolean mining() { return running() && (mining || walker.mining()); }
    /** Stand still for a moment, for example to eat, and go on afterwards. */
    void idle() { mining=false; walker.idle(); }
    int mined() { return mined; }
    int percent() { return total==0 ? 0 : Math.min(phase==Phase.DONE ? 100 : 99,(int)(100L*mined/total)); }
    String progressText() {
        int eta=running() ? eta(total-mined,mined,worked) : -1;
        return mined+" / "+Math.max(total,mined)+"  ·  "+percent()+"%"+(eta>=0 ? "  ·  ETA "+AutoBuild.clock(eta) : "");
    }
    /** Seconds left at the pace so far, or -1 until that says something. */
    static int eta(int left,int mined,long ticks) {
        return mined<10 || ticks<100 || left<=0 ? -1 : (int)Math.min(359_999,Math.ceil(left*(ticks/20.0)/mined));
    }
    BlockPos focus() { return running() ? target : null; }
    /** Both corners as a box, or null until both are set. */
    static Box area(Settings s) {
        if (!s.digASet || !s.digBSet) return null;
        return new Box(Math.min(s.digAX,s.digBX),Math.min(s.digAY,s.digBY),Math.min(s.digAZ,s.digBZ),
            Math.max(s.digAX,s.digBX)+1,Math.max(s.digAY,s.digBY)+1,Math.max(s.digAZ,s.digBZ)+1);
    }
    /** What is wrong with the chosen area, or null when it can be dug. */
    static String problem(Settings s) {
        var b=area(s);
        if (b==null) return "Set both corners first";
        if (b.getLengthX()>MAX_SIDE || b.getLengthY()>MAX_SIDE || b.getLengthZ()>MAX_SIDE) return "Too big · up to "+MAX_SIDE+" blocks a side";
        if (b.getLengthX()*b.getLengthY()*b.getLengthZ()>MAX_VOLUME) return "Too big · up to 1,000,000 blocks";
        return null;
    }
    static String size(Settings s) {
        var b=area(s);
        return b==null ? "" : (int)b.getLengthX()+" × "+(int)b.getLengthY()+" × "+(int)b.getLengthZ();
    }

    void toggle(MinecraftClient c) { if (running()) pause("Paused"); else start(c); }
    void start(MinecraftClient c) {
        if (running()) return;
        var s=FieldTools.settings;
        String wrong=problem(s);
        if (wrong!=null) { status=wrong; return; }
        if (c.player==null || c.world==null || !c.player.isAlive() || c.player.isSpectator() || c.player.hasVehicle()) {
            status="Return to your player first";
            return;
        }
        if (FieldTools.builder.running()) { status="Pause AutoBuild first"; return; }
        FieldTools.navigator.stop("Stopped");
        var a=area(s);
        var low=BlockPos.ofFloored(a.minX,a.minY,a.minZ);
        var high=BlockPos.ofFloored(a.maxX-1,a.maxY-1,a.maxZ-1);
        boolean resume=phase==Phase.PAUSED && owner==c.player && world==c.world && low.equals(min) && high.equals(max);
        owner=c.player;
        world=c.world;
        homeSlot=owner.getInventory().getSelectedSlot();
        target=null;
        times.clear();
        failures=0;
        if (resume) { phase=Phase.RUNNING; given.clear(); status="Digging"; return; }
        min=low;
        max=high;
        total=mined=minedAtPass=passes=cursor=0;
        worked=0;
        given.clear();
        layer=max.getY();
        phase=Phase.COUNTING;
        status="Looking at the area";
    }
    void pause(String why) {
        if (!running()) return;
        // Counting starts over, since it was not finished.
        boolean counted=phase==Phase.RUNNING;
        release();
        phase=counted ? Phase.PAUSED : Phase.IDLE;
        status=why;
    }
    /** Pause for a reason the player should hear about. */
    private void halt(String why) { pause(why); Notifications.post(Notifications.Kind.WARNING,"Auto Dig",why); }
    void cancel(String why) {
        release();
        phase=Phase.IDLE;
        owner=null;
        world=null;
        status=why;
    }
    private void release() {
        walker.stop("");
        rotator.stop();
        mining=false;
        target=null;
        var c=MinecraftClient.getInstance();
        if (owner!=null && owner==c.player && homeSlot>=0) owner.getInventory().setSelectedSlot(homeSlot);
        homeSlot=-1;
    }
    private void finish() {
        int kept=left();
        release();
        phase=Phase.DONE;
        status="Dug "+mined+" blocks in "+AutoBuild.clock((int)(worked/20))+(kept>0 ? " · "+kept+" left standing" : "");
        var c=MinecraftClient.getInstance();
        if (c.player!=null) Notifications.post(Notifications.Kind.SUCCESS,"Auto Dig",status);
    }
    /** Solid blocks still in the area. Only counted at the end. */
    private int left() {
        int n=0;
        for (var p:BlockPos.iterate(min,max)) if (solid(world.getBlockState(p))) n++;
        return n;
    }

    // ---------------------------------------------------------------- what to dig

    private boolean inside(BlockPos p) {
        return p.getX()>=min.getX() && p.getX()<=max.getX() && p.getY()>=min.getY() && p.getY()<=max.getY() && p.getZ()>=min.getZ() && p.getZ()<=max.getZ();
    }
    private static boolean solid(BlockState s) { return !s.isAir() && !(s.getBlock() instanceof FluidBlock); }
    private double ticksFor(BlockState s) {
        return times.computeIfAbsent(s,k->Navigator.breakTicks(owner,world,k,Navigator.bestTool(owner,world,k,36)));
    }
    private boolean diggable(BlockPos p,BlockState s) {
        if (!solid(s) || s.getHardness(world,p)<0) return false;
        if (FieldTools.settings.digKeep && (s.getBlock() instanceof BlockWithEntity || AutoBuild.interactive(s))) return false;
        for (var d:Direction.values()) {
            var f=world.getFluidState(p.offset(d));
            if (!f.isEmpty() && (d!=Direction.DOWN || f.isIn(FluidTags.LAVA))) return false;
        }
        return true;
    }
    private boolean wanted(BlockPos p) { return !given.contains(p.asLong()) && diggable(p,world.getBlockState(p)); }
    private boolean loaded(BlockPos p) { return world.isChunkLoaded(p.getX()>>4,p.getZ()>>4); }
    /** In the layer being dug, or in the one below where that is already open above. */
    private boolean due(BlockPos p) {
        return p.getY()==layer ? wanted(p) : p.getY()==layer-1 && wanted(p) && !(inside(p.up()) && wanted(p.up()));
    }
    private int spare() {
        int n=0;
        for (int s=0;s<36;s++) if (Navigator.plain(world,owner.getInventory().getStack(s))) n+=owner.getInventory().getStack(s).getCount();
        return n;
    }
    private BlockPos feet() { return BlockPos.ofFloored(owner.getX(),owner.getY()+.1,owner.getZ()); }

    // ---------------------------------------------------------------- digging

    void tick(MinecraftClient c) {
        if (!busy()) return;
        if (c.player!=owner || c.world!=world || !owner.isAlive() || owner.isRemoved()) { cancel("Stopped"); return; }
        if (!running()) return;
        mining=false;
        if (c.currentScreen!=null || c.isPaused()) { if (walker.active()) walker.tick(c); return; }
        if (owner.hasVehicle()) { pause("Paused"); return; }
        if (AutoBuild.hurt(owner.hurtTime,owner.getHealth(),FieldTools.settings.workHealth)) { halt("Paused after taking damage"); return; }
        if (c.interactionManager==null) return;
        ticks++;
        if (ticks%100==0) times.clear();
        if (phase==Phase.COUNTING) { count(); return; }
        worked++;
        if (walker.active()) { travelling(c); return; }
        var k=c.options;
        if (!FieldTools.camera.active() && (k.forwardKey.isPressed() || k.backKey.isPressed() || k.leftKey.isPressed() || k.rightKey.isPressed())) { pause("You took over · press F9 to go on"); return; }
        if (FieldTools.settings.digStopFull && owner.getInventory().getEmptySlot()<0) { halt("Inventory full · empty it and press F9"); return; }
        if (target!=null && (!wanted(target) || owner.getEyePos().distanceTo(point)>owner.getBlockInteractionRange()-.05)) {
            if (world.getBlockState(target).isAir()) mined++;
            target=null;
        }
        if (target==null && !choose()) {
            if (owner.isOnGround() || owner.isTouchingWater()) travel(c);
            return;
        }
        dig(c);
    }
    private void count() {
        int w=max.getX()-min.getX()+1, l=max.getZ()-min.getZ()+1, all=w*l*(max.getY()-min.getY()+1);
        var p=new BlockPos.Mutable();
        for (int end=Math.min(all,cursor+READS);cursor<end;cursor++) {
            p.set(min.getX()+cursor%w,min.getY()+cursor/(w*l),min.getZ()+cursor/w%l);
            if (!loaded(p) || diggable(p,world.getBlockState(p))) total++;
        }
        if (cursor<all) return;
        if (total==0) { finish(); status="Nothing to dig there"; return; }
        phase=Phase.RUNNING;
        status="Digging";
    }
    private void look() {
        var d=point.subtract(owner.getEyePos());
        boolean upright=d.horizontalLength()<.12;
        rotator.look(upright ? owner.getYaw() : (float)Math.toDegrees(Math.atan2(-d.x,d.z)),(float)-Math.toDegrees(Math.atan2(d.y,d.horizontalLength())));
    }
    private void dig(MinecraftClient c) {
        status="Digging";
        look();
        var hit=owner.raycast(owner.getBlockInteractionRange(),1f,false) instanceof BlockHitResult h && h.getType()==HitResult.Type.BLOCK ? h : null;
        if (hit==null || !hit.getBlockPos().equals(target)) {
            // At rest but on another block that has to go as well: take that one. Otherwise try something else for now.
            if (rotator.settled() && hit!=null && inside(hit.getBlockPos()) && due(hit.getBlockPos()) && safe(hit.getBlockPos())) {
                target=hit.getBlockPos();
                point=hit.getPos();
                aimTicks=0;
            } else if (++aimTicks>30) { given.add(target.asLong()); target=null; }
            return;
        }
        var state=world.getBlockState(target);
        int tool=Navigator.bestTool(owner,world,state,36);
        if (state.isToolRequired() && !owner.getInventory().getStack(tool).isSuitableFor(state) && !owner.isCreative()) {
            halt("No usable tool for "+state.getBlock().getName().getString()+" · press F9 to go on");
            return;
        }
        Navigator.holdTool(c,owner,world,state,36);
        if (++aimTicks>900) { given.add(target.asLong()); target=null; return; }
        mining=true;
        if (c.interactionManager.updateBlockBreakingProgress(target,hit.getSide())) owner.swingHand(Hand.MAIN_HAND);
        // Turn to the next one right away, while the pause between two blocks runs.
        if (world.getBlockState(target).isAir()) { mined++; failures=0; target=null; if (choose()) look(); }
    }
    /** Digging it doesn't drop the player far or into something harmful. */
    private boolean safe(BlockPos p) {
        var feet=feet();
        if (p.getY()>=feet.getY() || Math.abs(p.getX()+.5-owner.getX())>.8 || Math.abs(p.getZ()+.5-owner.getZ())>.8) return true;
        for (int y=1;y<=3;y++) {
            var b=p.down(y);
            var s=world.getBlockState(b);
            if (RouteSearch.hazard(s) || s.getFluidState().isIn(FluidTags.LAVA)) return false;
            if (!s.getCollisionShape(world,b).isEmpty()) return true;
        }
        return false;
    }
    private record Near(BlockPos pos,double cost) {}
    /** The due block in reach that needs the least turning, the one underfoot last. */
    private boolean choose() {
        var eye=owner.getEyePos();
        var list=around(eye,feet());
        if (list.isEmpty()) return false;
        float yaw=owner.getYaw(), pitch=owner.getPitch();
        var under=feet().down();
        var order=new ArrayList<Near>(list.size());
        for (var p:list) {
            var d=Vec3d.ofCenter(p).subtract(eye);
            float y=(float)Math.toDegrees(Math.atan2(-d.x,d.z)), t=(float)-Math.toDegrees(Math.atan2(d.y,d.horizontalLength()));
            order.add(new Near(p,AutoBuild.aimCost(yaw,pitch,y,t,true)+(layer-p.getY())*25+(p.equals(under) ? 400 : 0)));
        }
        order.sort(Comparator.comparingDouble(Near::cost));
        for (var near:order) {
            var p=near.pos();
            if (!safe(p)) continue;
            var at=visible(eye,p);
            if (at==null) continue;
            target=p;
            point=at;
            aimTicks=0;
            return true;
        }
        return false;
    }
    private List<BlockPos> around(Vec3d eye,BlockPos feet) {
        var out=new ArrayList<BlockPos>();
        double reach=owner.getBlockInteractionRange();
        var p=new BlockPos.Mutable();
        for (int y=layer;y>=Math.max(min.getY(),layer-1);y--) {
            if (Math.abs(y+.5-eye.y)>reach+.5) continue;
            for (int x=Math.max(min.getX(),feet.getX()-5);x<=Math.min(max.getX(),feet.getX()+5);x++)
                for (int z=Math.max(min.getZ(),feet.getZ()-5);z<=Math.min(max.getZ(),feet.getZ()+5);z++) {
                    double dx=x+.5-eye.x, dy=y+.5-eye.y, dz=z+.5-eye.z;
                    if (dx*dx+dy*dy+dz*dz<(reach+.4)*(reach+.4) && due(p.set(x,y,z))) out.add(p.toImmutable());
                }
        }
        return out;
    }
    /** A point on the block that can be seen and reached from there, or null. */
    private Vec3d visible(Vec3d eye,BlockPos p) {
        double reach=owner.getBlockInteractionRange()-.15;
        var shape=world.getBlockState(p).getOutlineShape(world,p);
        if (shape.isEmpty()) return null;
        var b=shape.getBoundingBox().offset(p);
        var m=b.getCenter();
        var points=new ArrayList<Vec3d>(List.of(m));
        if (eye.y>b.maxY) points.add(new Vec3d(m.x,b.maxY-.02,m.z));
        if (eye.y<b.minY) points.add(new Vec3d(m.x,b.minY+.02,m.z));
        if (eye.x<b.minX) points.add(new Vec3d(b.minX+.02,m.y,m.z));
        if (eye.x>b.maxX) points.add(new Vec3d(b.maxX-.02,m.y,m.z));
        if (eye.z<b.minZ) points.add(new Vec3d(m.x,m.y,b.minZ+.02));
        if (eye.z>b.maxZ) points.add(new Vec3d(m.x,m.y,b.maxZ-.02));
        for (var q:points) {
            var dir=q.subtract(eye).normalize();
            var ray=world.raycast(new RaycastContext(eye,q.add(dir.multiply(.05)),RaycastContext.ShapeType.OUTLINE,RaycastContext.FluidHandling.NONE,owner));
            if (ray.getType()==HitResult.Type.BLOCK && ray.getBlockPos().equals(p) && ray.getPos().distanceTo(eye)<=reach) return ray.getPos();
        }
        return null;
    }

    // ---------------------------------------------------------------- getting around

    /** Nothing left in reach: find the nearest block that is due, going down layer by layer, and walk to it. */
    private void travel(MinecraftClient c) {
        BlockPos near=null;
        int reads=0;
        int area=(max.getX()-min.getX()+1)*(max.getZ()-min.getZ()+1);
        while (near==null && layer>=min.getY() && reads<READS) {
            double best=Double.MAX_VALUE;
            for (var p:BlockPos.iterate(min.withY(layer),max.withY(layer))) {
                if (loaded(p) ? !wanted(p) : given.contains(p.asLong())) continue;
                double d=p.getSquaredDistance(owner.getEntityPos());
                if (d<best) { best=d; near=p.toImmutable(); }
            }
            reads+=area;
            if (near==null) layer--;
        }
        if (near==null) { if (layer<min.getY()) nextPass(); return; }
        // Something due right here that just isn't safe or visible: the search below finds a better place for it.
        var goal=near;
        double height=owner.getStandingEyeHeight();
        var here=feet();
        status="Going to the next block";
        walker.begin(c,new RouteSearch.Goal() {
            @Override public double distance(BlockPos q) { return Math.max(0,Math.sqrt(q.getSquaredDistance(goal))-3); }
            @Override public double finish(RouteSearch.Step s) {
                var p=s.pos();
                if (p.equals(here) || p.getX()<min.getX()-5 || p.getX()>max.getX()+5 || p.getZ()<min.getZ()-5 || p.getZ()>max.getZ()+5) return Double.NaN;
                var eye=new Vec3d(p.getX()+.5,s.y()+height,p.getZ()+.5);
                int seen=0;
                for (var q:around(eye,p)) if (!q.equals(p.down()) && !q.equals(p) && !q.equals(p.up()) && visible(eye,q)!=null && ++seen>=4) break;
                // Standing on the very last block of a layer is fine too.
                if (seen==0) return inside(p.down()) && due(p.down()) ? 5 : Double.NaN;
                return seen>=4 ? 0 : 4-seen;
            }
        });
    }
    private void travelling(MinecraftClient c) {
        walker.tick(c);
        if (walker.active()) { status=walker.status(); return; }
        mined+=walker.mined();
        switch (walker.outcome()) {
            case ARRIVED -> { if (++failures>12) giveLayer(); }
            case TOOK_OVER -> pause("You took over · press F9 to go on");
            case STOPPED -> pause("Walking was interrupted · press F9 to go on");
            default -> giveLayer();
        }
    }
    /** Nothing else of this layer can be reached for now. Another pass looks at it again from below. */
    private void giveLayer() {
        failures=0;
        for (var p:BlockPos.iterate(min.withY(layer),max.withY(layer))) if (!loaded(p) || wanted(p)) given.add(p.asLong());
        layer--;
        if (layer<min.getY()) nextPass();
    }
    private void nextPass() {
        boolean progress=mined>minedAtPass;
        minedAtPass=mined;
        given.clear();
        layer=max.getY();
        if (!progress || ++passes>=MAX_PASSES) finish();
        else status="Checking the area";
    }
}
