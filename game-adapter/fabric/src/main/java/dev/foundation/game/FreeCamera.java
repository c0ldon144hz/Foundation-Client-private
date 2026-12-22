package dev.foundation.game;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.input.Input;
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
    public boolean controls(Object entity) { return player != null && entity == player; }
    public Vec3d position(float delta) { return last.lerp(eye, delta); }
    public float yaw() { return yaw; }
    public float pitch() { return pitch; }
    public void rotate(double dx, double dy) {
        yaw = MathHelper.wrapDegrees(yaw + (float)dx * .15f);
        pitch = MathHelper.clamp(pitch + (float)dy * .15f, -90f, 90f);
    }
    void toggle(MinecraftClient c) {
        if (active()) { stop(); return; }
        if (c.player==null || c.getCameraEntity()!=c.player || c.player.hasVehicle() || !c.player.isAlive()) return;
        FieldTools.builder.pause("Camera active");
        player=c.player;
        world=c.world;
        last=eye=player.getEyePos();
        velocity=Vec3d.ZERO;
        yaw=player.getYaw();
        pitch=player.getPitch();
        saved=player.input;
        player.input=still;
        player.setSprinting(false);
        c.interactionManager.cancelBlockBreaking();
    }
    void stop() {
        if (player!=null && player.input==still) {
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
        if (player!=c.player || player.input!=still || world!=c.world || c.getCameraEntity()!=player ||
            !player.isAlive() || player.isRemoved() || player.hasVehicle() || player.hurtTime>0) {
            stop();
            return;
        }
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
        if (offset.lengthSquared()>256*256) eye=player.getEyePos().add(offset.normalize().multiply(256));
    }
}
