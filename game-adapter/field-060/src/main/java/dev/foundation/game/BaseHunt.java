package dev.foundation.game;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.*;
import net.minecraft.block.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.util.math.*;

/**
 * Underground Base Hunt: goes down to a chosen depth and explores, through caves where there are some and by digging
 * where there are none, always toward ground it has not been near. When Base ESP turns up a fresh cluster it reacts.
 * The walking, digging and staying clear of lava are the Path Finder's. It never breaks storage or redstone.
 */
final class BaseHunt {
    static final String[] REACTIONS={"Go and stop","Stop at once","Note and go on"};
    private static final int LEG=32, STEP_DOWN=12, MAX_FAILS=8;
    /** Caves fill with lava from Y -54 down, so a safe hunt stays above it. */
    static final int SAFE_DEPTH=-50;
    /** Less than four blocks of headway in this many ticks counts as stuck; so many times over ends the hunt. */
    private static final int STALL=400, MAX_STUCK=6, TRAIL=32;
    /** Places passed on the way, to back out to. */
    private final ArrayDeque<BlockPos> trail=new ArrayDeque<>();
    private Vec3d headway;
    private int headwayAt, stuck;
    private boolean backing;
    /** The lead being walked toward, and how often the way to it has failed. */
    private Leads.Lead lead;
    private int leadMisses;
    static int depth(int wanted,boolean safe) { return safe ? Math.max(wanted,SAFE_DEPTH) : wanted; }
    final Rotator rotator=new Rotator();
    final Navigator walker=new Navigator(rotator,new Navigator.Host() {
        @Override public RouteSearch.Options options() {
            boolean dig=FieldTools.settings.huntMine && pickaxe();
            return new RouteSearch.Options(true,true,false,3,spare(),dig ? BaseHunt.this::cost : null,null,false,FieldTools.settings.huntSafe);
        }
        @Override public boolean building(ItemStack stack) { return Navigator.plain(world,stack); }
        @Override public int slots() { return 36; }
        @Override public void placed(BlockPos pos) { }
    });
    private ClientPlayerEntity owner;
    private ClientWorld world;
    /** Chunks already passed by, so the hunt keeps to new ground. */
    private final LongOpenHashSet visited=new LongOpenHashSet();
    private final Map<BlockState,Double> times=new IdentityHashMap<>();
    private BaseEsp.Cluster chasing;
    private long seen;
    private int heading, fails, ticks, homeSlot=-1;
    private boolean active;
    private String status="Ready", doing="Exploring";
    int found;

    boolean active() { return active; }
    String status() { return status; }
    boolean mining() { return active && walker.mining(); }
    void idle() { if (active) walker.idle(); }

    void toggle(MinecraftClient c) { if (active) stop("Stopped"); else start(c); }
    void start(MinecraftClient c) {
        if (active) return;
        if (c.player==null || c.world==null || !c.player.isAlive() || c.player.isSpectator() || c.player.hasVehicle()) {
            status="Return to your player first";
            return;
        }
        if (FieldTools.builder.running()) { status="Pause AutoBuild first"; return; }
        FieldTools.navigator.stop("Stopped");
        FieldTools.digger.pause("Paused for Base Hunt");
        owner=c.player;
        world=c.world;
        FieldTools.settings.baseEsp=true;
        seen=FieldTools.baseEsp.seq();
        heading=Math.floorMod(Math.round(owner.getYaw()/45f),8)*45;
        visited.clear();
        times.clear();
        chasing=null;
        fails=ticks=found=0;
        trail.clear();
        headway=null;
        headwayAt=stuck=0;
        backing=false;
        lead=null;
        leadMisses=0;
        // Far signals are what leads are made of.
        if (FieldTools.settings.huntLeads) FieldTools.settings.playerDetector=true;
        homeSlot=owner.getInventory().getSelectedSlot();
        active=true;
        status="Starting";
    }
    void stop(String why) {
        if (!active) return;
        active=false;
        walker.stop("");
        rotator.stop();
        var c=MinecraftClient.getInstance();
        if (owner!=null && owner==c.player && homeSlot>=0) owner.getInventory().setSelectedSlot(homeSlot);
        homeSlot=-1;
        owner=null;
        world=null;
        chasing=null;
        status=why;
    }
    /** Stop for a reason the player should hear about. */
    private void halt(Notifications.Kind kind,String why) { stop(why); Notifications.post(kind,"Base Hunt",why); }

    void tick(MinecraftClient c) {
        if (!active) return;
        var s=FieldTools.settings;
        if (c.player!=owner || c.world!=world || !owner.isAlive() || owner.isRemoved()) { stop("Stopped"); return; }
        if (owner.hasVehicle() || FieldTools.builder.running() || FieldTools.digger.running()
            || FieldTools.navigator.active()) { stop("Stopped for something else"); return; }
        if (!s.baseEsp) { halt(Notifications.Kind.WARNING,"Base ESP was switched off"); return; }
        if (AutoBuild.hurt(owner.hurtTime,owner.getHealth(),s.workHealth)) { halt(Notifications.Kind.WARNING,"Stopped after taking damage"); return; }
        if (c.currentScreen!=null || c.isPaused()) { if (walker.active()) walker.tick(c); return; }
        var k=c.options;
        if (!FieldTools.camera.active() && (k.forwardKey.isPressed() || k.backKey.isPressed() || k.leftKey.isPressed() || k.rightKey.isPressed())) { stop("You took over"); return; }
        if (++ticks%100==0) times.clear();
        var at=owner.getChunkPos();
        for (int x=-1;x<=1;x++) for (int z=-1;z<=1;z++) visited.add(ChunkPos.toLong(at.x+x,at.z+z));
        if (chasing==null && ticks%5==0 && react(c,s)) return;
        var here=owner.getEntityPos();
        if (owner.isOnGround() && (trail.isEmpty() || trail.peekLast().getSquaredDistance(owner.getBlockPos())>=144)) {
            trail.addLast(owner.getBlockPos().toImmutable());
            if (trail.size()>TRAIL) trail.removeFirst();
        }
        if (headway==null || here.squaredDistanceTo(headway)>=16) { headway=here; headwayAt=ticks; }
        else if (walker.active() && ticks-headwayAt>=STALL) { headwayAt=ticks; unstick(c); return; }
        if (walker.active()) {
            walker.tick(c);
            if (walker.active()) {
                status=(chasing!=null ? "Going to the base" : doing)+" · "+walker.status();
                return;
            }
            arrived(c,s);
            return;
        }
        if (owner.isOnGround() || owner.isTouchingWater() || owner.isClimbing()) leg(c,s);
    }
    /** The nearest cluster that turned up since the last look. True when the hunt has something else to do now. */
    private boolean react(MinecraftClient c,Settings s) {
        BaseEsp.Cluster near=null;
        long newest=seen;
        for (var f:FieldTools.baseEsp.finds()) {
            if (f.seq()<=seen) continue;
            newest=Math.max(newest,f.seq());
            found++;
            if (s.huntSave) save(c,f.cluster());
            if (near==null || f.cluster().center().getSquaredDistance(owner.getBlockPos())<near.center().getSquaredDistance(owner.getBlockPos())) near=f.cluster();
        }
        seen=newest;
        if (near==null) return false;
        String what="Fresh base · "+BaseEsp.describe(near)+" at "+near.center().toShortString();
        if (s.huntReact==1) { halt(Notifications.Kind.SUCCESS,what); return true; }
        Notifications.post(Notifications.Kind.SUCCESS,"Base Hunt",what);
        if (s.huntReact==2) return false;
        chasing=near;
        walker.stop("");
        walker.begin(c,near(near.center(),s.huntStop));
        status="Going to the base";
        return true;
    }
    private void save(MinecraftClient c,BaseEsp.Cluster k) {
        var places=FieldTools.waypoints;
        if (places==null) return;
        String dim=Waypoints.dimension(c);
        if (places.has(k.center(),dim,32)) return;
        int i=1;
        while (places.named("Hunt "+i)) i++;
        if (places.add("Hunt "+i,k.center(),dim).startsWith("Saved")) FieldTools.settings.waypoints=true;
    }
    /** Going nowhere: drop this route, turn well away, and from the second time back out the way we came. */
    private void unstick(MinecraftClient c) {
        walker.stop("");
        chasing=null;
        backing=false;
        // Twice with no way through: leave that lead be.
        if (lead!=null && ++leadMisses>=2) { FieldTools.leads.drop(lead); lead=null; }
        if (++stuck>MAX_STUCK) { halt(Notifications.Kind.WARNING,"Stuck · could not find a new way"); return; }
        turnAway();
        Notifications.post(Notifications.Kind.INFO,"Base Hunt","Stuck · trying a new way");
        if (stuck>=2) backOut(c);
    }
    private void turnAway() {
        for (int far=16;far<=48;far+=16) { var p=along(owner.getBlockPos(),heading,far); visited.add(ChunkPos.toLong(p.getX()>>4,p.getZ()>>4)); }
        heading=Math.floorMod(heading+135,360);
        // Keeps the next leg on this heading instead of choosing afresh.
        fails=1;
    }
    /** Walk back to the latest place passed that is a fair way off. False when there is none. */
    private boolean backOut(MinecraftClient c) {
        while (!trail.isEmpty()) {
            var back=trail.pollLast();
            if (back.getSquaredDistance(owner.getBlockPos())<144) continue;
            backing=true;
            status=doing="Backing out";
            walker.begin(c,near(back,3));
            return true;
        }
        return false;
    }
    private void arrived(MinecraftClient c,Settings s) {
        var outcome=walker.outcome();
        if (outcome==Navigator.Outcome.TOOK_OVER) { stop("You took over"); return; }
        if (outcome==Navigator.Outcome.STOPPED) { stop("Stopped"); return; }
        if (chasing!=null) {
            var at=chasing.center().toShortString();
            chasing=null;
            if (outcome==Navigator.Outcome.ARRIVED) halt(Notifications.Kind.SUCCESS,"Reached the base at "+at);
            else Notifications.post(Notifications.Kind.WARNING,"Base Hunt","No safe way to "+at+" · exploring on");
            return;
        }
        if (backing) { backing=false; fails=1; return; }
        if (outcome==Navigator.Outcome.ARRIVED) { fails=0; stuck=0; return; }
        // Turn away from what stopped us, to one side and then the other.
        if (++fails>=MAX_FAILS && ++stuck<=MAX_STUCK) {
            turnAway();
            if (backOut(c)) return;
            fails=MAX_FAILS;
        }
        if (fails>=MAX_FAILS) { halt(Notifications.Kind.WARNING,pickaxe() ? "No safe way on from here" : "No way on · carry a pickaxe to dig"); return; }
        heading=Math.floorMod(heading+(fails%2==0 ? -90*fails : 90*fails),360);
    }
    private void leg(MinecraftClient c,Settings s) {
        var feet=owner.getBlockPos();
        Leads.Lead next=null;
        if (fails==0) {
            next=s.huntLeads && FieldTools.leads!=null ? FieldTools.leads.best(Waypoints.dimension(c),feet.getX(),feet.getZ()) : null;
            if (next!=lead) leadMisses=0;
            lead=next;
            heading=next==null ? course(feet,heading,visited) : Math.floorMod(Math.round(PlayerDetector.yaw(feet.getX()+.5,feet.getZ()+.5,next.x,next.z)),360);
        }
        int deep=depth(s.huntY,s.huntSafe);
        boolean high=feet.getY()>deep+6;
        int far=high ? 16 : fails>2 ? 16 : LEG;
        var ahead=along(feet,heading,far);
        if (high) {
            // Down in short stretches, so each one is found quickly and ends on firm ground.
            int down=Math.max(deep,feet.getY()-STEP_DOWN);
            status=doing="Going down to Y "+deep;
            walker.begin(c,new RouteSearch.Goal() {
                @Override public double distance(BlockPos p) { return Math.max(0,p.getY()-down)*2+flat(p,ahead)*.25; }
                @Override public double finish(RouteSearch.Step step) {
                    return step.pos().getY()<=down+1 && !step.pos().equals(feet) ? 0 : Double.NaN;
                }
            });
            return;
        }
        var cave=cave(ahead.withY(deep));
        if (next!=null) cave=null;
        status=doing=next!=null ? "Following a lead: "+next.why.toLowerCase(java.util.Locale.ROOT) : cave!=null ? "Following a cave" : "Exploring";
        walker.begin(c,cave!=null ? near(cave,4) : toward(ahead.withY(deep)));
    }
    private static double flat(BlockPos a,BlockPos b) { return Math.hypot(a.getX()-b.getX(),a.getZ()-b.getZ()); }
    /** Anywhere within {@code reach} blocks of a place counts as there. */
    private static RouteSearch.Goal near(BlockPos to,int reach) {
        return new RouteSearch.Goal() {
            @Override public double distance(BlockPos p) { return Math.max(0,flat(p,to)+Math.abs(p.getY()-to.getY())-reach); }
            @Override public double finish(RouteSearch.Step step) { return step.pos().getSquaredDistance(to)<=reach*reach ? 0 : Double.NaN; }
        };
    }
    /** New ground over there, at roughly the hunting depth: a cave floor a few blocks higher or lower will do. */
    private static RouteSearch.Goal toward(BlockPos to) {
        return new RouteSearch.Goal() {
            @Override public double distance(BlockPos p) { return Math.max(0,flat(p,to)-5)+Math.max(0,Math.abs(p.getY()-to.getY())-10); }
            @Override public double finish(RouteSearch.Step step) { return distance(step.pos())==0 ? 0 : Double.NaN; }
        };
    }
    static BlockPos along(BlockPos from,int heading,int far) {
        double r=Math.toRadians(heading);
        return from.add((int)Math.round(-Math.sin(r)*far),0,(int)Math.round(Math.cos(r)*far));
    }
    /** The heading with the most new chunks ahead. Straight on wins a tie, turning back comes last. */
    static int course(BlockPos from,int heading,LongOpenHashSet visited) {
        int best=heading;
        double score=-1e9;
        for (int turn:new int[]{0,45,-45,90,-90,135,-135,180}) {
            int to=Math.floorMod(heading+turn,360);
            double value=-Math.abs(turn)/90.0;
            for (int far=32;far<=80;far+=16) {
                var p=along(from,to,far);
                if (!visited.contains(ChunkPos.toLong(p.getX()>>4,p.getZ()>>4))) value+=2;
            }
            if (value>score) { score=value; best=to; }
        }
        return best;
    }
    /** An open place to stand near there, at about the hunting depth, or null when it is all solid. */
    private BlockPos cave(BlockPos around) {
        if (!world.isChunkLoaded(around.getX()>>4,around.getZ()>>4)) return null;
        var o=new RouteSearch.Options(true,false,false,3,0);
        boolean wary=FieldTools.settings.huntSafe;
        BlockPos best=null;
        double near=Double.MAX_VALUE;
        for (int x=-10;x<=10;x+=2) for (int z=-10;z<=10;z+=2) for (int y=-8;y<=8;y++) {
            var p=around.add(x,y,z);
            if (world.isOutOfHeightLimit(p) || !world.isChunkLoaded(p.getX()>>4,p.getZ()>>4) || !world.getBlockState(p).isAir()) continue;
            double d=x*x+z*z+y*y*2;
            if (d<near && !Double.isNaN(RouteSearch.stand(world,p,o)) && !(wary && RouteSearch.lavaBeside(world,p))) { near=d; best=p; }
        }
        return best;
    }
    private boolean pickaxe() {
        for (int i=0;i<36;i++) {
            var stack=owner.getInventory().getStack(i);
            if (stack.isIn(ItemTags.PICKAXES) && Navigator.usable(stack,ToolCare.least())) return true;
        }
        return false;
    }
    private int spare() {
        int n=0;
        for (int i=0;i<36;i++) if (Navigator.plain(world,owner.getInventory().getStack(i))) n+=owner.getInventory().getStack(i).getCount();
        return n;
    }
    /** Digging costs more than walking, so open caves are taken first. Anything someone placed to keep stays. */
    private double cost(BlockPos pos,BlockState state) {
        if (state.getHardness(world,pos)<0 || state.getBlock() instanceof BlockWithEntity || AutoBuild.interactive(state)
            || FieldTools.baseEsp.counts(state)) return Double.POSITIVE_INFINITY;
        double ticks=times.computeIfAbsent(state,k->Navigator.breakTicks(owner,world,k,Navigator.bestTool(owner,world,k,36)));
        return ticks>160 ? Double.POSITIVE_INFINITY : 2+ticks/4.6;
    }
}
