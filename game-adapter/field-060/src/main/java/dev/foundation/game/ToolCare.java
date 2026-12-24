package dev.foundation.game;

import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.registry.RegistryKey;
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

    void reset() { owner=null; back=used=-1; java.util.Arrays.fill(worn,false); }

    static int level(ItemStack s,RegistryKey<Enchantment> which) {
        for (var e:s.getEnchantments().getEnchantmentEntries()) if (e.getKey().matchesKey(which)) return e.getIntValue();
        return 0;
    }
    /** Which enchantment a block is best mined with: 0 none, 1 Fortune, 2 Silk Touch. {@code prefer} as in {@link Settings#PREFER}. */
    static int wish(String block,int prefer) {
        if (prefer==0) return 0;
        if (prefer>1) return prefer==2 ? 2 : 1;
        if (block.endsWith("_ore") || block.equals("glowstone") || block.equals("melon") || block.equals("sea_lantern") || block.equals("amethyst_cluster")) return 1;
        if (block.contains("glass") && !block.startsWith("tinted") || block.equals("ice") || block.equals("packed_ice") || block.equals("blue_ice") ||
            block.equals("ender_chest") || block.endsWith("bookshelf")) return 2;
        return 0;
    }
    /** The tool to mine this with: one with the wanted enchantment if there is one, else simply the quickest. */
    private static int choose(ClientPlayerEntity p,ClientWorld world,BlockState state,int slots,int least,int prefer) {
        int quickest=Navigator.bestTool(p,world,state,slots,least), wish=wish(Registries.BLOCK.getId(state.getBlock()).getPath(),prefer);
        if (wish==0) return quickest;
        int best=-1, top=0;
        double time=Double.POSITIVE_INFINITY;
        for (int i=0;i<slots;i++) {
            var stack=p.getInventory().getStack(i);
            int level=level(stack,wish==1 ? Enchantments.FORTUNE : Enchantments.SILK_TOUCH);
            // Silk Touch on glass works with any tool. Anything else has to be a tool for that block.
            if (level==0 || !Navigator.usable(stack,least) || state.isToolRequired() && !stack.isSuitableFor(state) || (prefer>1 || wish==1) && !helps(stack,state)) continue;
            double t=Navigator.breakTicks(p,world,state,i)+(i<9 ? 0 : 4)-(i==p.getInventory().getSelectedSlot() ? .5 : 0);
            if (level>top || level==top && t<time) { top=level; time=t; best=i; }
        }
        return best<0 ? quickest : best;
    }
    private static final EquipmentSlot[] ARMOR={EquipmentSlot.HEAD,EquipmentSlot.CHEST,EquipmentSlot.LEGS,EquipmentSlot.FEET};
    private final boolean[] worn=new boolean[4];
    private int look;
    /** Nearly worn out: less than a tenth left. */
    static boolean failing(int left,int most) { return most>0 && left*10<most; }
    /** One notice per piece of armor, or elytra, when it is nearly worn out. */
    private void gear(ClientPlayerEntity p) {
        if (++look%20!=0) return;
        for (int i=0;i<4;i++) {
            var stack=p.getEquippedStack(ARMOR[i]);
            boolean low=stack.isDamageable() && failing(left(stack),stack.getMaxDamage());
            if (low && !worn[i]) Notifications.post(Notifications.Kind.WARNING,"Tool Saver",stack.getName().getString()+" has "+left(stack)+" uses left");
            worn[i]=low;
        }
    }
    void tick(MinecraftClient c,Settings s,boolean busy) {
        var p=c.player;
        if (p!=owner) { reset(); owner=p; }
        if (p!=null && s.toolSaver && s.gearWarn && !p.isCreative()) gear(p);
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
        if (s.autoTool) take(c,state,choose(p,c.world,state,slots,s.toolSaver ? s.toolMin : 0,s.toolPrefer));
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