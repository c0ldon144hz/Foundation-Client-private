package dev.foundation.game.mixin;

import dev.foundation.game.FieldTools;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.network.packet.s2c.play.PlaySoundS2CPacket;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.block.BlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

@Mixin(net.minecraft.client.input.KeyboardInput.class)
abstract class TapInputHook extends net.minecraft.client.input.Input {
    @Inject(method="tick",at=@At("TAIL"))
    private void foundation$tap(CallbackInfo info) {
        int forward=FieldTools.forwardOverride();
        var old=playerInput;
        if (forward==0 || old.backward() || old.sneak()) return;
        boolean go=forward>0;
        playerInput=new net.minecraft.util.PlayerInput(go,false,old.left(),old.right(),old.jump(),old.sneak(),go && old.sprint());
        movementVector=new net.minecraft.util.math.Vec2f((old.left()?1:0)-(old.right()?1:0),go?1:0).normalize();
    }
}

@Mixin(Camera.class)
abstract class CameraHook {
    @Shadow private boolean thirdPerson;
    @Shadow protected abstract void setRotation(float yaw,float pitch);
    @Shadow protected abstract void setPos(double x,double y,double z);

    @Inject(method="update",at=@At("RETURN"))
    private void foundation$view(World level,Entity entity,boolean external,boolean inverse,float delta,CallbackInfo info) {
        var camera=FieldTools.camera;
        if (!camera.controls(entity)) {
            double bob=FieldTools.cameraBob();
            if (bob!=0 && entity==MinecraftClient.getInstance().player) {
                var point=((Camera)(Object)this).getCameraPos();
                setPos(point.x,point.y+bob,point.z);
            }
            return;
        }
        var point=camera.position(delta);
        thirdPerson=true;
        setRotation(camera.yaw(),camera.pitch());
        setPos(point.x,point.y,point.z);
    }
}

@Mixin(Entity.class)
abstract class MouseHook {
    @Inject(method="changeLookDirection",at=@At("HEAD"),cancellable=true)
    private void foundation$look(double dx,double dy,CallbackInfo info) {
        if (FieldTools.camera.controls(this)) {
            FieldTools.camera.rotate(dx,dy);
            info.cancel();
        }
    }
}

@Mixin(net.minecraft.client.Mouse.class)
abstract class AnchorClickHook {
    @Inject(method="onMouseButton",at=@At("HEAD"))
    private void foundation$anchorClick(long window,net.minecraft.client.input.MouseInput input,int action,CallbackInfo info) {
        if (input.button()==org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_RIGHT && action==org.lwjgl.glfw.GLFW.GLFW_PRESS)
            FieldTools.rightPressed(window);
    }
}

@Mixin(MinecraftClient.class)
abstract class InteractionHook {
    /** The game drops mining progress while the attack key is up. AutoBuild mines its own pillar without that key. */
    @Inject(method="handleBlockBreaking",at=@At("HEAD"),cancellable=true)
    private void foundation$builderMining(CallbackInfo info) {
        if (FieldTools.builderMining()) info.cancel();
    }
    @Inject(method="doItemUse",at=@At("HEAD"),cancellable=true)
    private void foundation$combatUse(CallbackInfo info) {
        if (FieldTools.combatUsesRightClick()) info.cancel();
    }
    @Inject(method={"doItemUse","doItemPick","handleBlockBreaking"},at=@At("HEAD"),cancellable=true)
    private void foundation$blockInteraction(CallbackInfo info) {
        if (FieldTools.camera.active()) info.cancel();
    }
    @Inject(method="doAttack",at=@At("HEAD"),cancellable=true)
    private void foundation$blockAttack(CallbackInfoReturnable<Boolean> info) {
        if (FieldTools.camera.active() || FieldTools.manualStrike()) info.setReturnValue(false);
    }
}

@Mixin(GameRenderer.class)
abstract class HandHook {
    @Inject(method="renderWorld",at=@At("HEAD"))
    private void foundation$aimFrame(net.minecraft.client.render.RenderTickCounter time,CallbackInfo info) {
        FieldTools.aimFrame(time.getTickProgress(false));
    }
    @Inject(method="renderHand",at=@At("HEAD"),cancellable=true)
    private void foundation$hand(CallbackInfo info) {
        if (FieldTools.camera.active()) info.cancel();
    }
}

@Mixin(ClientWorld.class)
abstract class WorldUpdateHook {
    @Inject(method="processPendingUpdate",at=@At("TAIL"))
    private void foundation$anchorAck(BlockPos pos,BlockState state,net.minecraft.util.math.Vec3d playerPos,CallbackInfo info) {
        FieldTools.anchorAcknowledged((ClientWorld)(Object)this,pos,state);
    }
    @Inject(method="handleBlockUpdate",at=@At("HEAD"))
    private void foundation$received(BlockPos pos,BlockState state,int flags,CallbackInfo info) {
        FieldTools.update((ClientWorld)(Object)this,pos,state);
    }
}

@Mixin(ClientPlayNetworkHandler.class)
abstract class SoundHook {
    @Inject(method="onEntityStatus",at=@At("TAIL"))
    private void foundation$totem(net.minecraft.network.packet.s2c.play.EntityStatusS2CPacket packet,CallbackInfo info) {
        var c=MinecraftClient.getInstance();
        if (packet.getStatus()==net.minecraft.entity.EntityStatuses.USE_TOTEM_OF_UNDYING &&
            c.world!=null && c.player!=null && packet.getEntity(c.world)==c.player) FieldTools.totemUsed(c);
    }
    /** At TAIL the handler has already moved itself to the main thread, so the world is safe to read. */
    @Inject(method="onPlaySound",at=@At("TAIL"))
    private void foundation$sound(PlaySoundS2CPacket packet,CallbackInfo info) {
        FieldTools.sound(packet.getSound().value().id(),packet.getX(),packet.getY(),packet.getZ());
    }
}
