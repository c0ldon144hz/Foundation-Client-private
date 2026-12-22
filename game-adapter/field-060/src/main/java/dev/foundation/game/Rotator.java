package dev.foundation.game;

import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.MathHelper;

/**
 * Turns the player's camera toward a goal once per rendered frame, through the same call the mouse uses, so the view
 * glides instead of stepping 20 times a second. A critically damped spring gives a natural ease-in and ease-out with
 * no overshoot. The game sends the resulting rotation to the server with its normal movement packets.
 * <p>Two feels: precise, for aiming at a block to click, and smooth, for travelling, where the view only has to show the
 * way and a slow, soft turn looks like a person rather than a machine. Switching between them blends over a moment.
 */
final class Rotator {
    /** Spring stiffness for precise aiming, and the slower one for travelling. Higher is snappier. */
    private static final double K=140, K_SMOOTH=50, MAX_SPEED=420, MAX_SMOOTH=200;
    private float goalYaw, goalPitch;
    private double vy, vp, k=K, max=MAX_SPEED;
    private boolean smooth;
    private long last;
    private boolean active;

    /** Look there precisely, for clicking. */
    void look(float yaw,float pitch) { aim(yaw,pitch,false); }
    /** Look there with a slow, soft turn, for walking and flying where the view only shows the way. */
    void glance(float yaw,float pitch) { aim(yaw,pitch,true); }
    private void aim(float yaw,float pitch,boolean soft) {
        if (!active) { vy=vp=0; last=System.nanoTime(); k=soft ? K_SMOOTH : K; max=soft ? MAX_SMOOTH : MAX_SPEED; }
        smooth=soft;
        goalYaw=yaw;
        goalPitch=MathHelper.clamp(pitch,-90,90);
        active=true;
    }
    void stop() { active=false; vy=vp=0; }
    boolean active() { return active; }
    /** The view is on target and has come to rest. */
    boolean settled() {
        var p=MinecraftClient.getInstance().player;
        if (!active || p==null) return false;
        return Math.abs(MathHelper.wrapDegrees(goalYaw-p.getYaw()))<.6 && Math.abs(goalPitch-p.getPitch())<.6 &&
            Math.abs(vy)<25 && Math.abs(vp)<25;
    }
    /** Called every frame. */
    void frame() {
        long now=System.nanoTime();
        double dt=Math.min(.05,(now-last)/1e9);
        last=now;
        var c=MinecraftClient.getInstance();
        var p=c.player;
        if (!active || p==null || c.currentScreen!=null || c.isPaused() || dt<=0) return;
        // Ease between the two feels rather than jumping, so a change of task never jerks the view.
        double blend=1-Math.exp(-dt*4);
        k+=((smooth ? K_SMOOTH : K)-k)*blend;
        max+=((smooth ? MAX_SMOOTH : MAX_SPEED)-max)*blend;
        double damping=2*Math.sqrt(k);
        double dy=MathHelper.wrapDegrees(goalYaw-p.getYaw()), dp=goalPitch-p.getPitch();
        vy=Math.clamp(vy+(k*dy-damping*vy)*dt,-max,max);
        vp=Math.clamp(vp+(k*dp-damping*vp)*dt,-max,max);
        double sy=vy*dt, sp=vp*dt;
        // Never step past the goal.
        if (Math.abs(sy)>Math.abs(dy)) { sy=dy; vy=0; }
        if (Math.abs(sp)>Math.abs(dp)) { sp=dp; vp=0; }
        // Same entry point as mouse movement, which also keeps the frame interpolation consistent.
        p.changeLookDirection(sy/.15,sp/.15);
    }
}
