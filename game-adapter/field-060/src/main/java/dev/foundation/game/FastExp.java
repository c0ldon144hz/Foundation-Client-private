package dev.foundation.game;

import net.minecraft.client.MinecraftClient;
import net.minecraft.item.Items;
import net.minecraft.util.Hand;

/** One throw immediately, then spread the requested rate across 20 client ticks. */
final class FastExp {
    private int credit, thrown, slot;
    private boolean stopped;

    void begin(int selectedSlot) {
        slot=selectedSlot;
        credit=20;
        thrown=0;
        stopped=false;
    }

    void tick(MinecraftClient c,Settings s) {
        var p=c.player;
        if (stopped || !s.fastExp) return;
        if (p.getInventory().getSelectedSlot()!=slot || !p.getMainHandStack().isOf(Items.EXPERIENCE_BOTTLE)
            || (s.expLimit>0 && thrown>=s.expLimit)) {
            stopped=true;
            return;
        }
        if (credit>=20) {
            credit-=20;
            if (c.interactionManager.interactItem(p,Hand.MAIN_HAND).isAccepted()) {
                thrown++;
                if (s.expSwing) p.swingHand(Hand.MAIN_HAND);
            }
        }
        credit+=s.expRate;
    }
}
