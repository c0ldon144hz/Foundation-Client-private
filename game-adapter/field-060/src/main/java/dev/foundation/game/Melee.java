package dev.foundation.game;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.mob.HostileEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.*;
import net.minecraft.util.math.*;

final class Melee {

    LivingEntity aimTarget, triggerTarget;
    int wait, taps, remaining, start;
    boolean pending, walking, interrupt;
    double yaw,pitch,speedNoise;
    int lostTicks,lastMode=-1;
    String triggerState="Ready", aimState="Scanning", tapState="Ready";
    void stop() {
        aimTarget=triggerTarget=null;
        lostTicks=0;
        resetTurn();
        wait=remaining=start=0;
        walking=interrupt=pending=false;
        triggerState=aimState=tapState="Paused";
    }
    static boolean valid(PlayerEntity p,LivingEntity e,boolean mobs) {
        if (e==p || !e.isAlive() || e.isSpectator() || e.isRemoved() || p.isTeammate(e) || !p.canSee(e)) return false;
        return e instanceof PlayerEntity other ? !other.isCreative() : mobs && e instanceof HostileEntity;
    }
    static Vec3d vector(PlayerEntity p,LivingEntity e) {
        return e.getBoundingBox().getCenter().subtract(p.getEyePos());
    }
    static LivingEntity find(MinecraftClient c,double range,double angle,boolean weak,boolean mobs,boolean attack) {
        var p=c.player;
        LivingEntity best=null;
        double score=Double.MAX_VALUE;
        for (var e:c.world.getEntitiesByClass(LivingEntity.class,p.getBoundingBox().expand(range+1),e->valid(p,e,mobs))) {
            if (attack ? !p.canInteractWithEntity(e,0) : p.squaredDistanceTo(e)>range*range) continue;
            boolean under=c.crosshairTarget instanceof EntityHitResult h && h.getEntity()==e;
            if (!under && vector(p,e).normalize().dotProduct(p.getRotationVec(1))<Math.cos(Math.toRadians(angle))) continue;
            double cost=weak ? e.getHealth()+e.getAbsorptionAmount() : p.squaredDistanceTo(e);
            if (cost<score) {best=e;score=cost;}
        }
        return best;
    }
    // Render-time crosshairTarget can be a frame behind a jump or a turn.
    private static LivingEntity aimed(PlayerEntity p,double reach,boolean mobs) {
        Vec3d eye=p.getEyePos(),delta=p.getRotationVec(1).multiply(reach);
        var wall=p.raycast(reach,1,false);
        double limit=wall.getType()==HitResult.Type.MISS ? reach*reach : eye.squaredDistanceTo(wall.getPos());
        var hit=net.minecraft.entity.projectile.ProjectileUtil.raycast(p,eye,eye.add(delta),
            p.getBoundingBox().stretch(delta).expand(1),e->!e.isSpectator() && e.canHit(),limit);
        return hit!=null && hit.getEntity() instanceof LivingEntity e && valid(p,e,mobs)
            && p.canInteractWithEntity(e,0) ? e : null;
    }
    void hit(Settings s) {
        if (!s.tap || pending || remaining>0) return;
        start=s.tapMode==0?s.tapMin:AutoCrystal.delay(Math.min(s.tapMin,s.tapMax),Math.abs(s.tapMax-s.tapMin));
        pending=true;
    }
    private long frameTime;
    private double velocityYaw,velocityPitch;
    private void resetTurn() {
        frameTime=0;
        velocityYaw=velocityPitch=speedNoise=0;
    }

    // Use interpolated positions at render time. Camera deltas are relative so the
    // player's mouse motion is never replaced with an old absolute direction.
    void frame(MinecraftClient c,Settings s,float partial) {
        long now=System.nanoTime();
        double dt=frameTime==0 ? .15 : Math.clamp((now-frameTime)/50_000_000.0,0,1);
        frameTime=now;
        var p=c.player;
        if (!s.aim || s.aimMode==1 || p==null || c.world==null || c.currentScreen!=null ||
            !c.isWindowFocused() || c.isPaused() || c.getCameraEntity()!=p || aimTarget==null ||
            aimTarget.isRemoved() || !aimTarget.isAlive() || !p.isAlive() || FieldTools.camera.active()) {
            resetTurn();
            return;
        }
        var center=aimTarget.getLerpedPos(partial).add(0,aimTarget.getHeight()*.55,0);
        var v=center.subtract(p.getCameraPosVec(partial));
        if (v.horizontalLength()<.18) {resetTurn();return;}
        // Drop excess time on a stalled frame instead of applying a catch-up snap.
        turn(p,s,v,Math.min(dt,1-.45*s.aimSmooth/100.0));
    }

    private void turn(PlayerEntity p,Settings s,Vec3d v,double dt) {
        boolean silent=s.aimMode==1;
        if (!silent) {yaw=p.getYaw();pitch=p.getPitch();}
        double dx=MathHelper.wrapDegrees(Math.toDegrees(Math.atan2(-v.x,v.z))-yaw);
        double dy=-Math.toDegrees(Math.atan2(v.y,v.horizontalLength()))-pitch;
        double smooth=s.aimSmooth/100.0;
        double tau=smooth*(s.aimMode==2?3.4:2.2);
        double response=1-Math.exp(-dt/(.08+tau*.48));
        double gain=1/(.5+tau*1.35);
        double speed=s.aimSpeed*(1+speedNoise*s.aimVar/100.0);
        double scale=Math.min(gain,speed/Math.max(.001,Math.hypot(dx,dy)));
        velocityYaw+=response*(dx*scale-velocityYaw);
        velocityPitch+=response*(dy*scale-velocityPitch);
        double x=step(dx,velocityYaw,dt),y=step(dy,velocityPitch,dt);
        if (x==0) velocityYaw=0;
        if (y==0) velocityPitch=0;
        yaw+=x;pitch+=y;
        if (!silent && (x!=0 || y!=0)) p.changeLookDirection(x/.15,y/.15);
    }
    private static double step(double error,double velocity,double dt) {
        if (Math.abs(error)<.04 || velocity*error<=0) return 0;
        return Math.copySign(Math.min(Math.abs(error),Math.abs(velocity)*dt),error);
    }

    private LivingEntity selectAim(MinecraftClient c,Settings s) {
        if (!s.aim) return null;
        var p=c.player;
        var best=find(c,s.aimRange,s.aimFov*.5,s.aimWeak,s.aimMobs,false);
        // Keep a lock through small distance changes when two opponents cross.
        if (aimTarget==null || aimTarget==best || !valid(p,aimTarget,s.aimMobs)
            || p.squaredDistanceTo(aimTarget)>s.aimRange*s.aimRange
            || vector(p,aimTarget).normalize().dotProduct(p.getRotationVec(1))<
                Math.cos(Math.toRadians(s.aimFov*.5+3))) return best;
        if (best==null) return aimTarget;
        double advantage=s.aimWeak ? aimTarget.getHealth()+aimTarget.getAbsorptionAmount()
            -best.getHealth()-best.getAbsorptionAmount() : p.distanceTo(aimTarget)-p.distanceTo(best);
        return advantage>(s.aimWeak?1:.55) ? best : aimTarget;
    }

    void tick(MinecraftClient c,Settings s,boolean blocked,boolean refill) {
        if (blocked || !(s.trigger || s.aim || s.tap)) {stop();return;}
        var p=c.player;
        var oldAim=aimTarget;
        aimTarget=selectAim(c,s);
        aimState=aimTarget==null?"Scanning":s.aimMode==1?"Local aim ray":"Tracking";
        if (oldAim!=aimTarget || lastMode!=s.aimMode) {
            resetTurn();lastMode=s.aimMode;
            yaw=p.getYaw();pitch=p.getPitch();
        }
        if (aimTarget!=null) {
            speedNoise+=.15*((Math.random()*2-1)-speedNoise);
            if (s.aimMode==1) turn(p,s,vector(p,aimTarget),1);
        }
        if (!s.tap) {pending=false;remaining=0;}
        if (pending && start--<=0) {remaining=s.tapLength;pending=false;taps++;}
        interrupt=remaining>0;
        if (interrupt) remaining--;
        var ahead=s.tap && s.tapWalk && !interrupt && !p.isSneaking() && p.isOnGround()
            ? find(c,4,18,false,true,false):null;
        walking=ahead!=null && p.squaredDistanceTo(ahead)>2.25;
        tapState=interrupt?"Forward released":pending?"Delay "+start+"t":walking?"Walking":"Ready";
        boolean bound=s.shortcuts[8]>=0;
        if (!s.trigger || (bound && !Shortcuts.triggerHeld()) || c.options.attackKey.isPressed()) {
            lostTicks=0;triggerTarget=null;triggerState="Waiting for key";return;
        }
        double reach=p.getEntityInteractionRange();
        var cross=aimed(p,reach,s.triggerMobs);
        var e=cross!=null ? cross : find(c,reach,s.sensitivity,s.triggerWeak,s.triggerMobs,true);
        if (s.triggerMode==1 && s.aim && s.aimMode==1 && aimTarget!=null) {
            var end=p.getEyePos().add(Vec3d.fromPolar((float)pitch,(float)yaw).multiply(p.getEntityInteractionRange()));
            e=p.canInteractWithEntity(aimTarget,0) && valid(p,aimTarget,s.triggerMobs)
                && aimTarget.getBoundingBox().raycast(p.getEyePos(),end).isPresent()?aimTarget:null;
        }
        if (e==null) {
            if (triggerTarget!=null && ++lostTicks<=(p.hurtTime>0?10:5) && valid(p,triggerTarget,s.triggerMobs)
                && p.squaredDistanceTo(triggerTarget)<(reach+1)*(reach+1)) {
                if (wait>0) wait--;
                triggerState="Reacquiring";
                return;
            }
            triggerTarget=null;triggerState="Scanning";return;
        }
        lostTicks=0;
        if (e!=triggerTarget) {triggerTarget=e;wait=AutoCrystal.delay(s.reaction,s.variation);}
        if (wait>0) {triggerState="Reaction "+wait--+"t";return;}
        if (refill) {triggerState="Refilling totem";return;}
        if (s.triggerMode==2 && e.hurtTime>0) {triggerState="Damage recovery";return;}
        if (!s.hitSelect && p.getAttackCooldownProgress(0)<.99f) {triggerState="Recharging";return;}
        if (s.triggerMode!=1 && cross!=e) {
            triggerState="Aim at target";return;
        }
        if (!FieldTools.controller.strike(c,s,e)) {
            triggerState=FieldTools.controller.status;
            return;
        }
        wait=AutoCrystal.delay(s.reaction,s.variation);
        triggerState="Attacked";
    }
    static String preview(LivingEntity e) {
        return e==null?"No target":e.getName().getString()+" · "+Math.ceil(e.getHealth())+" HP";
    }
}
