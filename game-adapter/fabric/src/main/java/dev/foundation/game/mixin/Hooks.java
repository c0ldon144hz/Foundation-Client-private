package dev.foundation.game.mixin;

import dev.foundation.game.FieldTools;

import net.minecraft.client.MinecraftClient;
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

@Mixin(Camera.class)
abstract class CameraHook {
    @Shadow private boolean thirdPerson;
    @Shadow protected abstract void setRotation(float yaw,float pitch);
    @Shadow protected abstract void setPos(double x,double y,double z);

    @Inject(method="update",at=@At("RETURN"))
    private void foundation$view(World level,Entity entity,boolean external,boolean inverse,float delta,CallbackInfo info) {
        var camera=FieldTools.camera;
        if (!camera.controls(entity)) return;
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

@Mixin(MinecraftClient.class)
abstract class InteractionHook {
    @Inject(method={"doItemUse","doItemPick","handleBlockBreaking"},at=@At("HEAD"),cancellable=true)
    private void foundation$blockInteraction(CallbackInfo info) {
        if (FieldTools.camera.active()) info.cancel();
    }
    @Inject(method="doAttack",at=@At("HEAD"),cancellable=true)
    private void foundation$blockAttack(CallbackInfoReturnable<Boolean> info) {
        if (FieldTools.camera.active()) info.setReturnValue(false);
    }
}

@Mixin(GameRenderer.class)
abstract class HandHook {
    @Inject(method="renderHand",at=@At("HEAD"),cancellable=true)
    private void foundation$hand(CallbackInfo info) {
        if (FieldTools.camera.active()) info.cancel();
    }
}

@Mixin(ClientWorld.class)
abstract class WorldUpdateHook {
    @Inject(method="handleBlockUpdate",at=@At("HEAD"))
    private void foundation$received(BlockPos pos,BlockState state,int flags,CallbackInfo info) {
        FieldTools.update((ClientWorld)(Object)this,pos,state);
    }
}
