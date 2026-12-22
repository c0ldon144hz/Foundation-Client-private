package dev.foundation.game;

import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.item.ItemStack;
import net.minecraft.util.hit.*;
import net.minecraft.util.math.BlockPos;

/**
 * Auto Tool and Tool Saver, for blocks the player mines by hand. Auto Tool takes the quickest tool in hand, Tool Saver
 * swaps or stops before one breaks. The other modules pick their own tools and follow Tool Saver's limit as well.
 */
final class ToolCare {
    private ClientPlayerEntity owner;
    /** Slot to go back to after mining, the slot that was chosen instead, and ticks since the last block. */
    private int back=-1, used=-1, idle;
    private long told;

    static int left(ItemStack s) { return s.isDamageable() ? s.getMaxDamage()-s.getDamage() : Integer.MAX_VALUE; }
    /** Uses a tool has to have left before any module may mine with it. */
    static int least() { return FieldTools.settings.toolSaver ? Math.max(8,FieldTools.settings.toolMin) : 8; }
    private static boolean helps(ItemStack s,BlockState state) { return state.isToolRequired() ? s.isSuitableFor(state) : s.getMiningSpeedMultiplier(state)>1; }

    void reset() { owner=null; back=used=-1; }
    void tick(MinecraftClient c,Settings s,boolean busy) {
        var p=c.player;
        if (p!=owner) { reset(); owner=p; }
        if (p==null || c.world==null || c.interactionManager==null || busy || c.currentScreen!=null || p.isCreative() || p.isSpectator() || p.isUsingItem() || !s.autoTool && !s.toolSaver) { back=-1; return; }
        var inv=p.getInventory();
        if (!c.options.attackKey.isPressed() || !(c.crosshairTarget instanceof BlockHitResult hit) || hit.getType()!=HitResult.Type.BLOCK) {
            if (back<0 || ++idle<=8) return;
            if (s.toolBack && inv.getSelectedSlot()==used) inv.setSelectedSlot(back);
            back=-1;
            return;
        }
        idle=0;
        var state=c.world.getBlockState(hit.getBlockPos());
        if (state.isAir() || state.getHardness(c.world,hit.getBlockPos())<=0) return;
        int slots=s.toolBag ? 36 : 9;
        if (s.autoTool) take(c,state,Navigator.bestTool(p,c.world,state,slots,s.toolSaver ? s.toolMin : 0));
        var held=p.getMainHandStack();
        if (!s.toolSaver || !held.contains(DataComponentTypes.TOOL) || left(held)>s.toolMin || p.isSneaking()) return;
        int other=Navigator.bestTool(p,c.world,state,36,s.toolMin);
        var spare=inv.getStack(other);
        if (other!=inv.getSelectedSlot() && left(spare)>s.toolMin && helps(spare,state)) {
            say(c,"Tool Saver · "+held.getName().getString()+" put aside with "+left(held)+" uses left",true);
            take(c,state,other);
            back=-1;
            return;
        }
        // Nothing to take over: let go of the mouse button, also for a press that just came in.
        AutoEat.press(c.options.attackKey,false);
        while (c.options.attackKey.wasPressed()) { }
        c.interactionManager.cancelBlockBreaking();
        say(c,"Tool Saver · "+held.getName().getString()+" has "+left(held)+" uses left · sneak to use it anyway",false);
    }
    private void take(MinecraftClient c,BlockState state,int slot) {
        var inv=owner.getInventory();
        int now=inv.getSelectedSlot();
        if (slot==now) return;
        if (back<0) back=now;
        Navigator.hold(c,owner,slot);
        used=inv.getSelectedSlot();
        // It went into the very slot that was held, so there is nothing to go back to.
        if (used==back) back=-1;
    }
    private void say(MinecraftClient c,String what,boolean always) {
        if (!always && System.nanoTime()-told<1_500_000_000L) return;
        told=System.nanoTime();
        Notifications.post(Notifications.Kind.WARNING,"Tool Saver",what);
    }
}