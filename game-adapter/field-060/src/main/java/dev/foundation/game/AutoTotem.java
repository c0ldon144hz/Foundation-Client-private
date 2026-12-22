package dev.foundation.game;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Items;
import net.minecraft.screen.slot.SlotActionType;
import java.util.function.IntPredicate;

/** One normal offhand swap per refill. Watches the server's totem status separately from inventory changes. */
final class AutoTotem {
    int pops, swaps, remaining;
    String status="Ready";
    private int age=-1, original=-1, held=-1, pending, popWindow, lastHover=-1;
    private ClientPlayerEntity owner;

    static int source(boolean hotbarFirst,IntPredicate available) {
        int start=hotbarFirst ? 0 : 9;
        for (int i=0;i<36;i++) {
            int slot=(start+i)%36;
            if (available.test(slot)) return slot;
        }
        return -1;
    }
    static boolean needed(float health,boolean empty,boolean equipped,boolean popped,Settings s) {
        return !s.hoverTotem && !equipped && (empty || popped) && (popped || health<=s.totemHealth);
    }
    private void notice(Settings s,String text) {
        if (s.alerts && owner!=null) Notifications.post(text.toLowerCase(java.util.Locale.ROOT).contains("pop") ? Notifications.Kind.WARNING : Notifications.Kind.INFO,"Auto Totem",text);
    }
    void pop(ClientPlayerEntity player,Settings s) {
        if (!s.autoTotem || player!=owner) return;
        pops++;
        popWindow=s.hoverTotem ? 0 : s.totemDelay+12;
        pending=0;
        age=-1;
        restore();
        notice(s,"Used "+pops+(s.hoverTotem ? " - hover to equip" : " - checking offhand"));
    }
    private void restore() {
        if (owner!=null && original>=0 && owner.getInventory().getSelectedSlot()==held)
            owner.getInventory().setSelectedSlot(original);
        held=original=-1;
    }
    void reset() {
        restore();
        owner=null;
        age=-1;
        pending=popWindow=pops=swaps=remaining=0;
        lastHover=-1;
        status="Ready";
    }
    private void hold(PlayerInventory inv,int slot) {
        if (original>=0 || slot>=9 || inv.getSelectedSlot()==slot) return;
        original=inv.getSelectedSlot();
        held=slot;
        inv.setSelectedSlot(slot);
    }
    static int hoverTarget(boolean equipped,boolean filled,int slot) {
        return !equipped ? PlayerInventory.OFF_HAND_SLOT : filled ? -1 : slot-1;
    }
    private boolean hover(MinecraftClient c,Settings s) {
        restore(); age=-1;
        var handler=owner.playerScreenHandler;
        if (!c.isWindowFocused() || c.isPaused() || owner.isSpectator() || c.interactionManager==null ||
            owner.currentScreenHandler!=handler || !handler.getCursorStack().isEmpty() ||
            FieldTools.camera.active() || FieldTools.builder.running() || FieldTools.digger.running() ||
            org.lwjgl.glfw.GLFW.glfwGetMouseButton(c.getWindow().getHandle(),0)!=0 ||
            org.lwjgl.glfw.GLFW.glfwGetMouseButton(c.getWindow().getHandle(),1)!=0) return false;
        var slot=((dev.foundation.game.mixin.InventoryFocus)c.currentScreen).foundationFocusedSlot();
        var inv=owner.getInventory();
        if (slot==null || slot.inventory!=inv || slot.getIndex()<0 || slot.getIndex()>=36 ||
                !slot.getStack().isOf(Items.TOTEM_OF_UNDYING)) {
            lastHover=-1; return false;
        }
        if (slot.id==lastHover || !slot.canTakeItems(owner)) return false;
        lastHover=slot.id;
        int target=hoverTarget(owner.getOffHandStack().isOf(Items.TOTEM_OF_UNDYING),
            inv.getStack(s.hoverSlot-1).isOf(Items.TOTEM_OF_UNDYING),s.hoverSlot);
        if (target<0 || !inv.getStack(target).isEmpty() && !slot.canInsert(inv.getStack(target))) return false;
        c.interactionManager.clickSlot(handler.syncId,slot.id,target,SlotActionType.SWAP,owner);
        if (target==PlayerInventory.OFF_HAND_SLOT) {
            pending=10; popWindow=0; status="Hover to offhand";
        } else status="Hover to slot "+s.hoverSlot;
        return true;
    }
    boolean tick(MinecraftClient c,Settings s,boolean blocked) {
        if (owner!=c.player) { reset(); owner=c.player; }
        if (s.autoTotem && s.hoverTotem && owner!=null &&
                c.currentScreen instanceof net.minecraft.client.gui.screen.ingame.InventoryScreen)
            return hover(c,s);
        lastHover=-1;
        if (!s.autoTotem || blocked || owner==null) {
            restore(); age=-1;
            if (!s.autoTotem) { pending=popWindow=0; lastHover=-1; }
            status="Paused";
            return false;
        }
        var inv=owner.getInventory();
        boolean equipped=owner.getOffHandStack().isOf(Items.TOTEM_OF_UNDYING);
        remaining=equipped?1:0;
        for (int i=0;i<36;i++) if (inv.getStack(i).isOf(Items.TOTEM_OF_UNDYING)) remaining+=inv.getStack(i).getCount();
        if (pending>0) {
            if (equipped) { swaps++; notice(s,"Equipped • "+remaining+" left"); pending=0; }
            else if (--pending>0) { status="Waiting for offhand"; return true; }
        }
        if (s.hoverTotem) {
            restore(); age=-1; popWindow=0;
            status=equipped ? "Hover for slot "+s.hoverSlot : "Hover to equip";
            return false;
        }
        boolean popped=popWindow>0;
        if (popped) popWindow--;
        if (!needed(owner.getHealth(),owner.getOffHandStack().isEmpty(),equipped,popped,s)) {
            age=-1;
            restore();
            status=equipped?"Equipped":owner.getOffHandStack().isEmpty()?"Above threshold":"Offhand occupied";
            return false;
        }
        if (!owner.getOffHandStack().isEmpty()) { restore(); age=-1; status="Offhand occupied"; return false; }
        int slot=source(s.hotbarFirst,i->inv.getStack(i).isOf(Items.TOTEM_OF_UNDYING));
        if (slot<0) {
            if (!status.equals("No totems")) notice(s,"No totems left");
            restore(); status="No totems"; age=-1;
            return false;
        }
        if (held>=0 && inv.getSelectedSlot()!=held) { original=held=-1; age=-1; return false; }
        // A direct offhand swap preserves the current weapon's attack cooldown.
        boolean classic=s.totemMode==Settings.TotemMode.CLASSIC
            && !(s.trigger && FieldTools.melee.triggerTarget!=null);
        if (++age<s.totemDelay) {
            if (classic) hold(inv,slot);
            status="Refill in "+(s.totemDelay-age)+"t";
            return true;
        }
        try {
            if (classic) hold(inv,slot);
            c.interactionManager.clickSlot(owner.playerScreenHandler.syncId,slot<9?36+slot:slot,
                PlayerInventory.OFF_HAND_SLOT,SlotActionType.SWAP,owner);
            pending=10; popWindow=0; age=-1;
            status="Refilling";
        } finally { restore(); }
        return true;
    }
}
