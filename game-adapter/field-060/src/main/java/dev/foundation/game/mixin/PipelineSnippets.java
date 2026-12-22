package dev.foundation.game.mixin;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import net.minecraft.client.gl.RenderPipelines;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Vanilla's shader snippets, reused to build see-through variants of lines, fills and translucent blocks. */
@Mixin(RenderPipelines.class)
public interface PipelineSnippets {
    @Accessor("RENDERTYPE_LINES_SNIPPET")
    static RenderPipeline.Snippet foundation$lines() { throw new AssertionError(); }
    @Accessor("POSITION_COLOR_SNIPPET")
    static RenderPipeline.Snippet foundation$positionColor() { throw new AssertionError(); }
    @Accessor("TRANSFORMS_AND_PROJECTION_SNIPPET")
    static RenderPipeline.Snippet foundation$transforms() { throw new AssertionError(); }
}
