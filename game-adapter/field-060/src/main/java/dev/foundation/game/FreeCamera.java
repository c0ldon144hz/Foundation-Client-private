package dev.foundation.game;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.input.Input;
import net.minecraft.client.input.KeyboardInput;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.*;

public final class FreeCamera {
    private ClientPlayerEntity player;
    private ClientWorld world;
    private Input saved;
    private final Input still = new Input();
    private Vec3d last, eye, velocity=Vec3d.ZERO;
    private float yaw, pitch;

    public boolean active() { return player != null; }
    public boolean controls(Object entity) { return player != null && entity == player && !turning; }
    /** Set while a module turns the player itself, so that turn is not taken for the mouse moving the view. */
    static boolean turning;
    static void turn(net.minecraft.entity.Entity who,double dx,double dy) {
        turning=true;
        try { who.changeLookDirection(dx,dy); } finally { turning=false; }
    }
    /** The player's own input, for a module about to drive: never the stand-in FreeCam left there. */
    Input own(Input current) { return current==still && saved!=null ? saved : current; }
    /** What a module puts back when it stops driving: the stand-in again while the view is away. */
    Input give(Input original) {
        if (!active() || !(original instanceof KeyboardInput)) return original;
        saved=original;
        return still;
    }
    /** The keys fly the view, so the player's own input stands aside. A module driving the player stays. */
    private void standAside() {
        if (!(player.input instanceof KeyboardInput)) return;
        saved=player.input;
        player.input=still;
    }
    public Vec3d position(float delta) { return last.lerp(eye, delta); }
    public float yaw() { return yaw; }
    public float pitch() { return pitch; }
    public void rotate(double dx, double dy) {
        yaw = MathHelper.wrapDegrees(yaw + (float)dx * .15f);
        pitch = MathHelper.clamp(pitch + (float)dy * .15f, -90f, 90f);
    }
    /** The wheel: a little faster or slower. */
    boolean scroll(double amount) {
        FieldTools.settings.speed=faster(FieldTools.settings.speed,amount>0);
        return true;
    }
    static int faster(int speed,boolean up) { return Math.clamp(speed+(up ? 1 : -1)*Math.max(1,speed/6),1,50); }
    private long warned;
    void toggle(MinecraftClient c) {
        if (active()) { stop(); return; }
        if (c.player==null || c.getCameraEntity()!=c.player || c.player.hasVehicle() || !c.player.isAlive()) return;
        player=c.player;
        world=c.world;
        last=eye=player.getEyePos();
        velocity=Vec3d.ZERO;
        yaw=player.getYaw();
        pitch=player.getPitch();
        saved=null;
        if (player.input instanceof KeyboardInput) player.setSprinting(false);
        standAside();
    }
    void stop() {
        if (player!=null && player.input==still && saved!=null) {
            player.input=saved;
            KeyBinding.unpressAll();
        }
        player=null;
        world=null;
        saved=null;
    }
    private static int axis(KeyBinding positive,KeyBinding negative) {
        return Boolean.compare(positive.isPressed(),negative.isPressed());
    }
    void tick(MinecraftClient c) {
        if (!active()) return;
        if (player!=c.player || world!=c.world || c.getCameraEntity()!=player ||
            !player.isAlive() || player.isRemoved() || player.hasVehicle() || player.hurtTime>0 && !FieldTools.settings.camStay) {
            stop();
            return;
        }
        if (player.hurtTime>0 && System.nanoTime()-warned>4_000_000_000L) {
            warned=System.nanoTime();
            Notifications.post(Notifications.Kind.WARNING,"FreeCam","Your body is taking damage · "+Math.round(player.getHealth())+" HP");
        }
        standAside();
        last=eye;
        if (c.currentScreen!=null || c.isPaused()) return;
        var keys=c.options;
        var vector=Vec3d.fromPolar(pitch,yaw).multiply(axis(keys.forwardKey,keys.backKey))
            .add(Vec3d.fromPolar(0,yaw+90).multiply(axis(keys.rightKey,keys.leftKey)))
            .add(0,axis(keys.jumpKey,keys.sneakKey),0);
        // Ease toward the wanted velocity so starting and stopping feels smooth instead of instant.
        var wanted=vector.lengthSquared()<1.0E-6 ? Vec3d.ZERO :
            vector.normalize().multiply(FieldTools.settings.speed*(keys.sprintKey.isPressed()?3:1)/20.0);
        velocity=velocity.lerp(wanted,.4);
        if (velocity.lengthSquared()<1.0E-6) velocity=Vec3d.ZERO;
        eye=eye.add(velocity);
        var offset=eye.subtract(player.getEyePos());
        // As far as there is something to see.
        double most=Math.max(256,c.options.getClampedViewDistance()*16);
        if (offset.lengthSquared()>most*most) eye=player.getEyePos().add(offset.normalize().multiply(most));
    }
}
