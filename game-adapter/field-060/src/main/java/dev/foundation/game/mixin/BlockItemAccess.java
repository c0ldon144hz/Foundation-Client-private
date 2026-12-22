package dev.foundation.game.mixin;

import net.minecraft.block.BlockState;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemPlacementContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Exposes the item's own placement logic, so AutoBuild predicts exactly what the server will place
 * (wall vs. floor torches, signs, hanging blocks, collision checks) instead of guessing from the block alone.
 */
@Mixin(BlockItem.class)
public interface BlockItemAccess {
    @Invoker("getPlacementState")
    BlockState foundation$placementState(ItemPlacementContext context);
}
