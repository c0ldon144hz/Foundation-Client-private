package dev.foundation.game;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.Perspective;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.*;
import net.minecraft.world.RaycastContext;
import net.minecraft.world.World;

/**
 * Hold a key to turn the camera around yourself in third person. The player keeps facing and walking the way they
 * were; releasing the key puts the view back.
 */
public final class FreeLook {
    private static final double DISTANCE=4;
    private Entity player;
    private Perspective before;
    private float yaw, pitch;

    public boolean controls(Object entity) { return !FreeCamera.turning && (player!=null && entity==player); }
    public float yaw() { return yaw; }
    public float pitch() { return pitch; }
    public void rotate(double dx,double dy) {
        yaw=MathHelper.wrapDegrees(yaw+(float)dx*.15f);
        pitch=MathHelper.clamp(pitch+(float)dy*.15f,-90f,90f);
    }
    /** Behind the view from your eyes, pulled in where a wall is in the way. */
    public Vec3d position(World world,float delta) {
        var eye=player.getCameraPosVec(delta);
        var back=Vec3d.fromPolar(pitch,yaw).multiply(-1);
        var hit=world.raycast(new RaycastContext(eye,eye.add(back.multiply(DISTANCE)),
            RaycastContext.ShapeType.VISUAL,RaycastContext.FluidHandling.NONE,player));
        double reach=hit.getType()==net.minecraft.util.hit.HitResult.Type.MISS ? DISTANCE : Math.max(0,hit.getPos().distanceTo(eye)-.2);
        return eye.add(back.multiply(reach));
    }
    void tick(MinecraftClient c,boolean wanted) {
        boolean on=wanted && c.player!=null && c.world!=null && c.currentScreen==null && c.player.isAlive() && c.getCameraEntity()==c.player;
        if (player!=null && (!on || player!=c.player)) stop();
        if (player==null && on) {
            player=c.player;
            yaw=player.getYaw();
            pitch=player.getPitch();
            before=c.options.getPerspective();
            c.options.setPerspective(Perspective.THIRD_PERSON_BACK);
        }
    }
    void stop() {
        if (player==null) return;
        player=null;
        MinecraftClient.getInstance().options.setPerspective(before);
    }
}
