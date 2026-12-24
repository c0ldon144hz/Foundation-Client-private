package dev.foundation.game;

import java.util.Set;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.item.*;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Hand;

/**
 * Eats when hungry, at the normal speed, with food from anywhere in the inventory, then puts everything back the way it
 * was. Building, digging and walking stand still meanwhile. Food with bad effects is never touched.
 */
final class AutoEat {
    static final Set<Item> NEVER=Set.of(Items.ROTTEN_FLESH,Items.SPIDER_EYE,Items.POISONOUS_POTATO,Items.PUFFERFISH,Items.CHICKEN,
        Items.SUSPICIOUS_STEW,Items.CHORUS_FRUIT,Items.ENCHANTED_GOLDEN_APPLE);
    private ClientPlayerEntity owner;
    /** Hotbar slot eaten from, the one held before, and the inventory slot the food came out of, or -1. */
    private int slot=-1, home=-1, from=-1;
    private int ticks, wait, fails, before;
    private boolean started, rescue, warned;
    private String status="";

    boolean active() { return slot>=0; }
    String status() { return status; }

    /** Press or let go of a key, also when it is set to toggle in the controls. */
    static void press(KeyBinding key,boolean down) {
        if (key.isPressed()==down) return;
        key.setPressed(down);
        if (key.isPressed()!=down) key.setPressed(true);
    }
    /** How well a food fits: what it fills, a little for saturation, and a price for what goes to waste. */
    static double value(int nutrition,float saturation,int missing) {
        int eaten=Math.min(nutrition,missing);
        return eaten+saturation*.1-(nutrition-eaten)*1.5;
    }
    static int pick(ClientPlayerEntity p,Settings s) {
        int best=-1, missing=20-p.getHungerManager().getFoodLevel();
        double top=-1e9;
        for (int i=0;i<36;i++) {
            var stack=p.getInventory().getStack(i);
            var food=stack.get(DataComponentTypes.FOOD);
            if (food==null || !stack.contains(DataComponentTypes.CONSUMABLE) || NEVER.contains(stack.getItem())) continue;
            boolean golden=stack.isOf(Items.GOLDEN_APPLE);
            if (golden && !s.eatGolden) continue;
            // What is at hand wins a tie. Golden apples only when there is nothing else.
            double v=value(food.nutrition(),food.saturation(),missing)+(i<9 ? .2 : 0)-(golden ? 1000 : 0);
            if (v>top) { top=v; best=i; }
        }
        return best;
    }
    static boolean hungry(int food,float health,float most,Settings s) {
        return food<=s.eatAt || s.eatHurt && food<18 && health<=most*.7f;
    }

    /** Low enough for a golden apple, and not healing from one already. */
    static boolean rescue(float health,boolean healing,Settings s) { return s.eatRescue && health>0 && health<=s.eatRescueAt && !healing; }
    private static int golden(ClientPlayerEntity p) {
        for (int i=0;i<36;i++) if (p.getInventory().getStack(i).isOf(Items.GOLDEN_APPLE)) return i;
        return -1;
    }
    /** True while eating, when everything else has to wait. {@code blocked}: something is going on that can't be interrupted. */
    boolean tick(MinecraftClient c,Settings s,boolean blocked) {
        if (wait>0) wait--;
        if (active()) {
            if (c.player!=owner || !owner.isAlive() || c.interactionManager==null) { slot=home=from=-1; press(c.options.useKey,false); owner=null; return false; }
            eat(c,s);
            return active();
        }
        var p=c.player;
        if (!s.autoEat || wait>0 || blocked || p==null || c.interactionManager==null || !p.isAlive() || p.isCreative() || p.isSpectator() ||
            c.currentScreen!=null || c.isPaused() || p.isUsingItem() || c.options.useKey.isPressed() || !p.isOnGround() && !p.isTouchingWater() && !p.hasVehicle()) return false;
        int food=rescue(p.getHealth(),p.hasStatusEffect(net.minecraft.entity.effect.StatusEffects.REGENERATION),s) ? golden(p) : -1;
        rescue=food>=0;
        if (!rescue) {
            if (!hungry(p.getHungerManager().getFoodLevel(),p.getHealth(),p.getMaxHealth(),s) || !p.canConsume(false)) return false;
            food=pick(p,s);
            if (food<0) {
                status="No food carried";
                wait=40;
                if (s.eatWarn && !warned) Notifications.post(Notifications.Kind.WARNING,"Auto Eat","Hungry, and no food left that is safe to eat");
                warned=true;
                return false;
            }
        }
        warned=false;
        owner=p;
        home=p.getInventory().getSelectedSlot();
        ticks=0;
        started=false;
        before=p.getHungerManager().getFoodLevel();
        status="Eating "+p.getInventory().getStack(food).getName().getString();
        if (food<9) slot=food;
        else {
            from=food;
            slot=Navigator.freeSlot(p);
            c.interactionManager.clickSlot(p.playerScreenHandler.syncId,food,slot,SlotActionType.SWAP,p);
        }
        p.getInventory().setSelectedSlot(slot);
        return true;
    }
    private void eat(MinecraftClient c,Settings s) {
        ticks++;
        // Scrolled away, switched off or taking far too long: leave it.
        if (owner.getInventory().getSelectedSlot()!=slot || !s.autoEat || ticks>140) { end(c); wait=60; return; }
        if (!started) {
            if (ticks<2) return;
            // Straight from the hand, so a chest or door in front is not used instead.
            started=c.interactionManager.interactItem(owner,Hand.MAIN_HAND).isAccepted() && owner.isUsingItem();
            if (started) press(c.options.useKey,true);
            else if (ticks>6) { end(c); wait=++fails>2 ? 200 : 20; }
            return;
        }
        if (owner.isUsingItem()) { press(c.options.useKey,true); return; }
        boolean fed=owner.getHungerManager().getFoodLevel()>before || rescue;
        fails=fed ? 0 : fails+1;
        end(c);
        // The hunger bar follows a moment after the last bite.
        wait=fails>2 ? 200 : 12;
    }
    private void end(MinecraftClient c) {
        press(c.options.useKey,false);
        if (owner.isUsingItem()) c.interactionManager.stopUsingItem(owner);
        var inv=owner.getInventory();
        boolean here=inv.getSelectedSlot()==slot;
        if (from>=0 && owner.currentScreenHandler==owner.playerScreenHandler)
            c.interactionManager.clickSlot(owner.playerScreenHandler.syncId,from,slot,SlotActionType.SWAP,owner);
        if (here && home>=0) inv.setSelectedSlot(home);
        slot=home=from=-1;
        owner=null;
        status="";
    }
    void stop(MinecraftClient c) {
        if (active() && c.player==owner && c.interactionManager!=null) end(c);
        else if (active()) press(c.options.useKey,false);
        slot=home=from=-1;
        owner=null;
        fails=wait=0;
        warned=false;
    }
}