package dev.foundation.game;

import java.util.Locale;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.LivingEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.Heightmap;
import net.minecraft.world.RaycastContext;

/**
 * Long Path Finder trips by elytra. It puts the elytra on if it is only carried, takes off with a jump and a rocket,
 * climbs to a height clear of the terrain ahead, flies toward the destination and glides down to land beside it.
 * Walking takes over from wherever it lands, so a landing short of the goal, for want of rockets, only means a longer walk.
 * <p>Pitch follows a vertical speed that never sinks faster than the game's fall-damage limit while gliding, and the last
 * stretch is flown slowly and low, so landing hurts no more than walking off a step.
 */
final class Elytra {
    enum Phase { EQUIP, TAKEOFF, FLY, LAND, LANDED }
    /** Below this, gliding still counts as a fall and builds up fall damage, blocks per tick. */
    static final double SAFE_SINK=.45;
    /** Speed along the look direction that rockets hold, blocks per tick. */
    static final double BOOSTED=1.6;
    private static final int TAKEOFF_TRIES=3;

    private final Navigator nav;
    private final ClientPlayerEntity owner;
    private final ClientWorld world;
    private final BlockPos place;
    private final double startY;
    private Phase phase=Phase.EQUIP;
    /** Where the chestplate went when the elytra was put on, to put it back after landing. -1: nothing to put back. */
    private int armorSlot=-1;
    private int ticks, tries, airTicks, sinceRocket=1000, boostTicks;
    private double lastLeft=Double.MAX_VALUE;
    /** Where the view is being led, eased toward what the flight wants a little at a time. */
    private float viewYaw=Float.NaN, viewPitch;
    /** Pitch correction learned from how fast the glide actually sinks. */
    private float trim;
    /**
     * Blocks before the destination the flight aims to set down; walking covers the rest. The settle starts a little
     * early and steers its sink onto this point, landing about 50 short.
     */
    static final double SHORT=55;
    /** Coming down onto the ground, and the pitch it holds for that. */
    private boolean settling;
    private float settlePitch=-25;
    private int noProgress;
    private String status="Elytra · getting ready";
    private String ended="";

    private Elytra(Navigator nav,ClientPlayerEntity owner,ClientWorld world,BlockPos place) {
        this.nav=nav; this.owner=owner; this.world=world; this.place=place; startY=owner.getY(); roof=roofOf(world);
    }
    /** The top of the ceiling flown over, as on the Nether roof; minus infinity without one. */
    private final double roof;
    String status() { return status; }
    /** How the flight ended, for the trip's status, once it has. */
    String ended() { return ended; }
    boolean airborne() { return phase==Phase.FLY || phase==Phase.LAND || phase==Phase.TAKEOFF && !owner.isOnGround(); }

    // ------------------------------------------------------------------ deciding

    /** Flat distance at which flying pays off for these settings. */
    static boolean worth(double flat,int from) { return flat>=from; }
    /** Start a flight when it is worth it and possible. Null otherwise, with the reason in {@code why[0]} when it matters. */
    static Elytra plan(Navigator nav,ClientPlayerEntity owner,ClientWorld world,BlockPos place,String[] why) {
        var s=FieldTools.settings;
        why[0]="";
        if (!s.navElytra || place==null) return null;
        double flat=Math.hypot(place.getX()+.5-owner.getX(),place.getZ()+.5-owner.getZ());
        if (!worth(flat,s.navElytraFrom)) return null;
        // Under a ceiling, as in most of the Nether, there's no room to fly. On top of it, on the Nether roof, there is.
        if (owner.getY()<roofOf(world)) { why[0]="Under the Nether roof · flying only works on top of it · walking"; return null; }
        if (owner.isTouchingWater() || owner.isInLava() || owner.hasVehicle() || owner.getAbilities().flying) { why[0]="Can't take off from here · walking"; return null; }
        int seconds=(int)Math.ceil(flat/25);
        boolean wearing=wearable(owner.getEquippedStack(EquipmentSlot.CHEST),seconds);
        if (!wearing && (!s.navElytraSwap || elytraSlot(owner,seconds)<0)) {
            if (worn(owner) || elytraSlot(owner,0)>=0) why[0]="Elytra too worn for this trip · walking";
            return null;
        }
        if (rocketSlot(owner)==null) { why[0]="Elytra but no rockets · walking"; return null; }
        return new Elytra(nav,owner,world,place);
    }
    /**
     * The top of a dimension's ceiling, where the Nether roof is walked on (y 128), or minus infinity in a dimension
     * without one. Flights there stay on top of it.
     */
    static double roofOf(ClientWorld world) {
        var d=world.getDimension();
        return d.hasCeiling() ? d.minY()+d.logicalHeight() : Double.NEGATIVE_INFINITY;
    }
    /** An elytra that can fly this many seconds and keep a few uses to spare. */
    static boolean wearable(ItemStack stack,int seconds) {
        if (stack.isEmpty() || !LivingEntity.canGlideWith(stack,EquipmentSlot.CHEST)) return false;
        return !stack.isDamageable() || stack.getMaxDamage()-stack.getDamage()>Math.max(10,seconds*6/5);
    }
    private static boolean worn(ClientPlayerEntity p) { return p.getEquippedStack(EquipmentSlot.CHEST).contains(DataComponentTypes.GLIDER); }
    /** The carried elytra with the most uses left that is good for this trip, as an inventory index, or -1. */
    static int elytraSlot(ClientPlayerEntity p,int seconds) {
        int best=-1, most=-1;
        for (int i=0;i<36;i++) {
            var st=p.getInventory().getStack(i);
            if (!st.contains(DataComponentTypes.GLIDER) || seconds>0 && !wearable(st,seconds)) continue;
            int left=st.isDamageable() ? st.getMaxDamage()-st.getDamage() : Integer.MAX_VALUE;
            if (left>most) { most=left; best=i; }
        }
        return best;
    }
    /** A rocket with no stars, so it boosts without hurting: off hand first, then the inventory. Null when there is none. */
    static Hand rocketSlot(ClientPlayerEntity p) {
        if (plainRocket(p.getOffHandStack())) return Hand.OFF_HAND;
        for (int i=0;i<36;i++) if (plainRocket(p.getInventory().getStack(i))) return Hand.MAIN_HAND;
        return null;
    }
    static boolean plainRocket(ItemStack s) {
        if (!s.isOf(Items.FIREWORK_ROCKET)) return false;
        var fw=s.get(DataComponentTypes.FIREWORKS);
        return fw==null || fw.explosions().isEmpty();
    }
    private int rocketsLeft() {
        int n=plainRocket(owner.getOffHandStack()) ? owner.getOffHandStack().getCount() : 0;
        for (int i=0;i<36;i++) if (plainRocket(owner.getInventory().getStack(i))) n+=owner.getInventory().getStack(i).getCount();
        return n;
    }

    // ------------------------------------------------------------------ flying

    /** Run one tick. False once the flight is over and walking should take over. */
    boolean tick(MinecraftClient c) {
        ticks++;
        sinceRocket++;
        switch (phase) {
            case EQUIP -> equip(c);
            case TAKEOFF -> takeoff(c);
            case FLY, LAND -> fly(c);
            case LANDED -> { }
        }
        return phase!=Phase.LANDED;
    }
    private void equip(MinecraftClient c) {
        if (!wearable(owner.getEquippedStack(EquipmentSlot.CHEST),0)) {
            int from=elytraSlot(owner,1);
            if (from<0) { end("No elytra left · walking"); return; }
            int slot=from<9 ? 36+from : from;
            var handler=owner.playerScreenHandler;
            boolean hadArmor=!owner.getEquippedStack(EquipmentSlot.CHEST).isEmpty();
            c.interactionManager.clickSlot(handler.syncId,slot,0,SlotActionType.PICKUP,owner);
            c.interactionManager.clickSlot(handler.syncId,6,0,SlotActionType.PICKUP,owner);
            c.interactionManager.clickSlot(handler.syncId,slot,0,SlotActionType.PICKUP,owner);
            if (!wearable(owner.getEquippedStack(EquipmentSlot.CHEST),0)) { end("Couldn't put the elytra on · walking"); return; }
            if (hadArmor) armorSlot=from;
        }
        phase=Phase.TAKEOFF;
        ticks=0;
        Notifications.post(Notifications.Kind.INFO,"Path Finder",String.format(Locale.ROOT,"Flying by elytra · %d blocks",(int)flat()));
    }
    /** Jump, open the elytra at the top of the jump, then fire a rocket looking steeply up. */
    private void takeoff(MinecraftClient c) {
        status="Elytra · taking off";
        nav.flightKeys(0,false);
        if (owner.isGliding()) {
            steer(yawToGoal(),-55,4);
            if (owner.getPitch()<-35 && sinceRocket>8) rocket(c);
            if (owner.getY()>startY+4 || ticks>60) { phase=Phase.FLY; ticks=0; }
            return;
        }
        steer(yawToGoal(),-30,3);
        if (owner.isOnGround()) {
            airTicks=0;
            if (ticks>40) { if (++tries>=TAKEOFF_TRIES) { end("Couldn't take off here · walking"); return; } ticks=0; }
            // Room overhead for a jump and a climb.
            for (int y=2;y<=4;y++) if (!world.getBlockState(owner.getBlockPos().up(y)).getCollisionShape(world,owner.getBlockPos().up(y)).isEmpty()) { end("No room to take off · walking"); return; }
            nav.flightKeys(0,ticks%10<2);
            return;
        }
        // Let go of the jump key, then press it again in the air: that opens the elytra.
        airTicks++;
        nav.flightKeys(0,airTicks>=3 && airTicks%2==1);
    }
    private void fly(MinecraftClient c) {
        var pos=owner.getEntityPos();
        var v=owner.getVelocity();
        double speed=v.length(), flat=flat();
        if (owner.isOnGround() || owner.isTouchingWater() || owner.isInLava()) {
            end(String.format(Locale.ROOT,"Landed · %d blocks to walk",(int)flat));
            return;
        }
        if (!owner.isGliding()) {
            // Knocked out of the glide: open the elytra again before the fall gets long.
            nav.flightKeys(0,ticks%2==0);
            status="Elytra · reopening";
            return;
        }
        nav.flightKeys(0,false);
        var elytra=owner.getEquippedStack(EquipmentSlot.CHEST);
        boolean failing=elytra.isDamageable() && elytra.getMaxDamage()-elytra.getDamage()<=8;
        double ground=groundAt(pos.x,pos.z);
        if (Double.isNaN(ground)) ground=pos.y-64;
        double horiz=v.horizontalLength();
        // The flight sets down about SHORT blocks before the destination, on the way in, and walking does the rest.
        // Coming down is one move, begun early enough: the nose comes up, which brakes but also climbs (the speed becomes
        // height), then the elytra "mushes", moving slowly and sinking steadily, aimed at the touchdown point. Slow, it can
        // turn on the spot, so a miss never means circling at speed.
        double toTouch=flat-SHORT;
        double landY=landingY(pos,flat);
        // Ground rising ahead, above the ground here, to near this height. Level ground being close is just the landing.
        double rising=terrainAhead(pos,v,60);
        boolean blocked=rising>ground+2 && rising>pos.y-4;
        // Slow, it can't climb over anything: something high turning up ahead means flying over it first.
        if (settling && blocked) { settling=false; phase=Phase.FLY; noProgress=0; }
        if (!settling && !blocked) {
            // Only over ground seen to be clear between here and the touchdown point. Past that point, come down anyway:
            // the settle is slow, so it is safe over ground not seen yet. Braking climbs, so something high just ahead may
            // stay in the way, if the climb is sure to clear it by a margin: that climb then goes over it anyway.
            double k=Math.min(horiz,2.6)/1.7, brakeRun=50*k, brakeGain=45*k*k, end=Math.max(4,Math.min(flat,toTouch+30));
            boolean clear=highestAlong(pos,toGoal(pos),3,Math.min(brakeRun,end),true)<=Math.max(landY+6,pos.y+brakeGain*.6-6)
                && (end<=brakeRun || highestAlong(pos,toGoal(pos),brakeRun,end,true)<=landY+6);
            if (clear && toTouch<settleRoom(pos.y-landY,horiz) || toTouch<0 || failing || rocketsLeft()==0 && pos.y-ground<12) {
                settling=true;
                phase=Phase.LAND;
                settlePitch=owner.getPitch();
                if (failing) Notifications.post(Notifications.Kind.WARNING,"Path Finder","Elytra nearly broken · landing");
            }
        }
        boolean wall=obstacle(pos,v,settling);
        boolean boosted=sinceRocket<boostTicks;
        double err;
        float pitch;
        if (settling) {
            // Never down into lava or fire, and up over ground rising ahead.
            double floor=lavaAt(pos.x,pos.z,ground) ? ground+5 : Double.NEGATIVE_INFINITY;
            double terrain=terrainAhead(pos,v,50);
            if (terrain>ground+1) floor=Math.max(floor,terrain+2);
            if (wall) floor=Math.max(floor,pos.y+3);
            err=floor-pos.y;
            // Sink just fast enough to reach the ground at the touchdown point: its height spread over the distance
            // left, at the speed it moves. Past the point, straight down over the next few blocks.
            double need=(pos.y-ground)/Math.max(4,toTouch)*Math.max(horiz,.3);
            double wantVy=err>0 ? .1 : -Math.clamp(need,MIN_SINK,MUSH_SINK);
            // Boosted over something, flight follows the view; after that the settle picks up from the same pitch.
            if (boosted || wall) pitch=settlePitch=(float)Math.clamp(pitch(Math.max(err,3),speed,boosted),-50,40);
            else pitch=settlePitch=settleStep(settlePitch,horiz,v.y,wantVy);
            trim=0;
        } else {
            // Cruising: clear of the ground along the next stretch, never below the highest ground in the next few seconds.
            double want=Math.max(cruiseClear(pos,v,landY),terrainAhead(pos,v,90)+8);
            if (wall) want=Math.max(want,pos.y+12);
            err=want-pos.y;
            // Sinking slower or faster than wanted is corrected from the measured vertical speed: a glide sinks far less
            // than it points down, so the angle alone can't say how fast it goes down. Rockets fly where they point.
            double wantSink=Math.clamp(err*.05,-SAFE_SINK,.8);
            trim=boosted ? 0 : (float)Math.clamp(trim+(v.y-wantSink)*6,-20,25);
            pitch=(float)Math.clamp(pitch(err,speed,boosted)+trim,-50,40);
        }
        // Gentle pitch and heading changes, quicker when something is in the way.
        steer(yawToGoal(),pitch,wall || err>10 ? 5f : 3f);
        // Rockets keep the speed up while climbing or cruising, more sparingly while the land ahead is still loading,
        // and while setting down only to get over something.
        boolean rocket=settling ? err>2 && speed<.6 || wall : speed<1.35 && loadedAhead(pos,v) || speed<.9 || err>6 && speed<1.5 || wall;
        if (rocket && !boosted && sinceRocket>4) rocket(c);
        // Going nowhere for a long time while cruising: come down and walk.
        if (flat<lastLeft-.5) { lastLeft=flat; noProgress=0; } else if (++noProgress>400 && !settling) { settling=true; phase=Phase.LAND; settlePitch=owner.getPitch(); }
        status=String.format(Locale.ROOT,"Elytra · %s · %d to go",settling ? horiz>SETTLE_SPEED ? "braking" : "setting down" : err>8 ? "climbing" : "cruising",(int)flat);
    }
    /**
     * Lead the view toward a heading and pitch, changing the pitch by at most {@code rate} degrees a tick and the heading by
     * twice that. The view then follows with the Rotator's soft turn, so the flight sweeps in smooth curves.
     */
    private void steer(float yaw,float pitch,float rate) {
        if (Float.isNaN(viewYaw)) { viewYaw=owner.getYaw(); viewPitch=owner.getPitch(); }
        viewYaw+=Math.clamp(MathHelper.wrapDegrees(yaw-viewYaw),-rate*2,rate*2);
        viewPitch+=Math.clamp(pitch-viewPitch,-rate,rate);
        nav.glance(viewYaw,viewPitch);
    }
    private void end(String why) {
        phase=Phase.LANDED;
        ended=why;
        status=why;
    }
    /**
     * Put the chestplate back on in place of the elytra, when it was swapped and the player is back on the ground. Right at
     * touchdown the game still counts the glide for a tick, so this is tried again until it is done. True once nothing
     * is left to do.
     */
    boolean restore(MinecraftClient c) {
        if (armorSlot<0) return true;
        if (owner.isGliding() || !owner.isOnGround() || c.interactionManager==null || c.player!=owner) return false;
        // Only if what sits there now is still a chestplate: the inventory may have changed since.
        var eq=owner.getInventory().getStack(armorSlot).get(DataComponentTypes.EQUIPPABLE);
        if (eq==null || eq.slot()!=EquipmentSlot.CHEST) { armorSlot=-1; return true; }
        int slot=armorSlot<9 ? 36+armorSlot : armorSlot;
        var handler=owner.playerScreenHandler;
        c.interactionManager.clickSlot(handler.syncId,slot,0,SlotActionType.PICKUP,owner);
        c.interactionManager.clickSlot(handler.syncId,6,0,SlotActionType.PICKUP,owner);
        c.interactionManager.clickSlot(handler.syncId,slot,0,SlotActionType.PICKUP,owner);
        armorSlot=-1;
        return true;
    }
    private void rocket(MinecraftClient c) {
        var hand=rocketSlot(owner);
        if (hand==null) return;
        if (hand==Hand.MAIN_HAND && !plainRocket(owner.getMainHandStack())) {
            int best=-1;
            for (int i=0;i<36;i++) if (plainRocket(owner.getInventory().getStack(i))) { best=i; if (i<9) break; }
            if (best<0) return;
            Navigator.hold(c,owner,best);
            if (!plainRocket(owner.getMainHandStack())) return;
        }
        var stack=owner.getStackInHand(hand);
        var fw=stack.get(DataComponentTypes.FIREWORKS);
        int duration=fw==null ? 1 : Math.max(1,fw.flightDuration());
        if (c.interactionManager.interactItem(owner,hand).isAccepted()) {
            owner.swingHand(hand);
            sinceRocket=0;
            boostTicks=10*(duration+1)+4;
        }
    }

    // ------------------------------------------------------------------ geometry

    private double flat() { return Math.hypot(place.getX()+.5-owner.getX(),place.getZ()+.5-owner.getZ()); }
    private float yawToGoal() {
        return (float)Math.toDegrees(Math.atan2(owner.getX()-(place.getX()+.5),(place.getZ()+.5)-owner.getZ()));
    }
    /**
     * First free height above the ground here, NaN when this part isn't loaded. On the Nether roof never below the roof,
     * so a hole in it counts as roof and the flight neither aims for it nor sinks into it.
     */
    private double groundAt(double x,double z) {
        int bx=MathHelper.floor(x), bz=MathHelper.floor(z);
        if (!world.isChunkLoaded(bx>>4,bz>>4)) return Double.NaN;
        return Math.max(world.getTopY(Heightmap.Type.MOTION_BLOCKING,bx,bz),roof);
    }
    /**
     * Ground height at the touchdown point, {@link #SHORT} blocks before the destination on the way in, or at the
     * destination itself while that part isn't loaded yet.
     */
    private double landingY(Vec3d pos,double flat) {
        double dx=place.getX()+.5-pos.x, dz=place.getZ()+.5-pos.z, k=flat<1e-6 ? 0 : Math.max(0,flat-SHORT)/flat;
        double g=groundAt(pos.x+dx*k,pos.z+dz*k);
        if (Double.isNaN(g)) g=groundAt(place.getX(),place.getZ());
        return Double.isNaN(g) ? Math.max(startY,owner.getY()-80) : g;
    }
    /** The touchdown point itself, for the mark in the world. Null while that part isn't loaded. */
    Vec3d touchdown() {
        double dx=place.getX()+.5-owner.getX(), dz=place.getZ()+.5-owner.getZ(), flat=flat(), k=flat<1e-6 ? 0 : Math.max(0,flat-SHORT)/flat;
        double x=owner.getX()+dx*k, z=owner.getZ()+dz*k, y=groundAt(x,z);
        return Double.isNaN(y) ? null : new Vec3d(x,y,z);
    }
    /** Lava or fire on top of the ground here, where it mustn't set down. */
    private boolean lavaAt(double x,double z,double ground) {
        var top=BlockPos.ofFloored(x,ground-1,z);
        return world.getFluidState(top).isIn(net.minecraft.registry.tag.FluidTags.LAVA) || world.getBlockState(top.up()).isOf(net.minecraft.block.Blocks.FIRE);
    }
    /**
     * The highest loaded ground over the next {@code ticks} ticks of flight, along the course actually flown and along the
     * line to the goal, not counting the spot underneath. Minus infinity when none of it is loaded.
     */
    private double terrainAhead(Vec3d pos,Vec3d v,int ticks) {
        var course=new Vec3d(v.x,0,v.z);
        var toGoal=toGoal(pos);
        double reach=Math.max(16,course.length()*ticks);
        return Math.max(highestAlong(pos,course,3,reach,false),highestAlong(pos,toGoal,3,Math.min(reach,toGoal.horizontalLength()),false));
    }
    private Vec3d toGoal(Vec3d pos) { return new Vec3d(place.getX()+.5-pos.x,0,place.getZ()+.5-pos.z); }
    /**
     * The highest ground along a flat direction, from {@code from} to {@code reach} blocks out, over a strip 3 blocks wide
     * so the body's width is covered. Every block near by and every other one further out, so nothing thin, like a wall or
     * a tree trunk, slips between the samples. Strict: infinite when part of it isn't loaded, as ground not seen can't be
     * called clear.
     */
    private double highestAlong(Vec3d pos,Vec3d dir,double from,double reach,boolean strict) {
        double best=Double.NEGATIVE_INFINITY, l=dir.horizontalLength();
        if (l<1e-3) return best;
        double ux=dir.x/l, uz=dir.z/l;
        for (double d=from;d<=reach;d+=d<64 ? 1 : 2) for (int side=-1;side<=1;side++) {
            double g=groundAt(pos.x+ux*d-uz*side*1.2,pos.z+uz*d+ux*side*1.2);
            if (Double.isNaN(g)) { if (strict) return Double.POSITIVE_INFINITY; continue; }
            best=Math.max(best,g);
        }
        return best;
    }
    private double cruiseClear(Vec3d pos,Vec3d v,double landY) {
        var to=toGoal(pos);
        double ahead=Math.min(Math.max(48,v.horizontalLength()*20*6),to.horizontalLength());
        // Not loaded yet: assume it's at least as high as the highest seen so far.
        double highest=Math.max(Math.max(startY,landY),highestAlong(pos,to,3,ahead,false));
        return Math.min(world.getTopYInclusive()-4,highest+FieldTools.settings.navElytraHeight);
    }
    /** Whether the terrain a few seconds ahead is loaded, so speeding on is safe. */
    private boolean loadedAhead(Vec3d pos,Vec3d v) {
        var flatV=new Vec3d(v.x,0,v.z);
        double l=flatV.length();
        if (l<1e-3) return true;
        var at=pos.add(flatV.multiply(Math.max(48,l*20*4)/l));
        return world.isChunkLoaded(MathHelper.floor(at.x)>>4,MathHelper.floor(at.z)>>4);
    }
    /**
     * A block straight ahead at this height within the next second. Looking level, not along the glide, so the ground the
     * landing aims for doesn't count as a wall.
     */
    private boolean obstacle(Vec3d pos,Vec3d v,boolean touchdown) {
        var flatV=new Vec3d(v.x,0,v.z);
        if (flatV.lengthSquared()<1e-4) return false;
        // Setting down, a step in the ground is no wall: only what would hit the body counts, and only close by.
        for (double up:touchdown ? new double[]{.9,1.7} : new double[]{.1,.9,1.7}) {
            var from=pos.add(0,up,0);
            var hit=world.raycast(new RaycastContext(from,from.add(flatV.multiply(touchdown ? 12 : 40)),RaycastContext.ShapeType.COLLIDER,RaycastContext.FluidHandling.NONE,owner));
            if (hit.getType()==HitResult.Type.BLOCK) return true;
        }
        return false;
    }

    /**
     * The settle's range of sink rates, blocks per tick, that it steers within to come down on the touchdown point: from
     * nearly holding its height to its quickest, still under the fall-damage limit.
     */
    static final double MIN_SINK=.05, MUSH_SINK=.4;
    /** Above this flat speed the settle brakes first, blocks per tick. */
    static final double SETTLE_SPEED=.8;
    /**
     * Height the settle loses per block flown, for planning when to begin: about 0.75 measured. Planning with less starts
     * it early on purpose, as the settle can then ease its sink onto the point, while starting late can't be made up.
     */
    static final double MUSH_RATIO=.6;
    /**
     * Distance before the touchdown point at which to begin coming down, from this height over the landing ground and at
     * this flat speed. Braking from cruising speed (1.7 blocks a tick) climbs about 45 blocks over about 50 flown, with the
     * square of the speed; after that the settle sinks up to {@link #MUSH_RATIO} a block. It aims its sink at the point
     * from there, so starting a little early only means a gentler sink.
     */
    static double settleRoom(double height,double speed) {
        double k=Math.min(speed,2.6)/1.7;
        return (Math.max(0,height)+45*k*k)/MUSH_RATIO+50*k;
    }
    /**
     * One tick of the settle's pitch. A level glide barely sinks and a dive only gains speed, but an elytra held nose up
     * "mushes": it moves forward slowly and sinks steadily. So: still fast, raise the nose a little more, which turns the
     * speed into height; slow, adjust the nose for the vertical speed wanted. Counter to intuition, raising it further
     * sinks faster (less lift), so sinking too fast lowers it toward level and too slowly raises it.
     */
    static float settleStep(float pitch,double flatSpeed,double vy,double wantVy) {
        if (flatSpeed>SETTLE_SPEED) return Math.max(-40,pitch-2);
        wantVy=Math.clamp(wantVy,-MUSH_SINK,.3);
        return (float)Math.clamp(pitch+Math.clamp((wantVy-vy)*15,-2,2),-55,5);
    }
    /**
     * The pitch, in Minecraft's degrees (negative is up), that brings the height closer by {@code err} blocks. It asks for a
     * vertical speed in proportion to the error, never sinking faster than {@link #SAFE_SINK}. Boosted, flight follows the
     * view; gliding, the same angle is relative to the current speed, and a slow glide noses down to keep flying.
     */
    static float pitch(double err,double speed,boolean boosted) {
        double want=Math.clamp(err*.05,-SAFE_SINK,.8);
        double over=boosted ? BOOSTED : Math.max(.6,speed);
        double angle=Math.toDegrees(Math.asin(Math.clamp(want/over,-.8,.8)));
        float pitch=(float)Math.clamp(-angle,boosted ? -50 : -30,35);
        if (!boosted && speed<.7) pitch=Math.max(pitch,12);
        return pitch;
    }
}
