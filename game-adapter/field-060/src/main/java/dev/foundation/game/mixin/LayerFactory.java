package dev.foundation.game.mixin;

import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.RenderSetup;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Vanilla's package-private render layer factory. */
@Mixin(RenderLayer.class)
public interface LayerFactory {
    @Invoker("of")
    static RenderLayer foundation$of(String name,RenderSetup setup) { throw new AssertionError(); }
}
