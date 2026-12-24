package dev.foundation.game;

import java.util.Arrays;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.*;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.math.Vec3d;

/** Coordinates input ownership, manual clicks and TriggerBot on the client thread. */
final class CombatController {
    private PlayerEntity owner;
    private int previous=-1, axe=-1, lifetime, queuedTicks, cooldown;
    private LivingEntity queued;
    LivingEntity target;
    boolean reserved;
    // claimed: a module owns the hotbar. struck: an attack already went out this tick.
    private boolean claimed, struck;
    int breaks, refills;
    String status="Ready";
    private final ItemStack[] observed=new ItemStack[9];
    private final int[] emptyTicks=new int[9];

    private void restore() {
        if (owner!=null && axe>=0 && owner.getInventory().getSelectedSlot()==axe)
            owner.getInventory().setSelectedSlot(previous);
        previous=axe=-1;
    }
    private void forget() {
        Arrays.fill(observed,null);
        Arrays.fill(emptyTicks,0);
        cooldown=0;
    }
    void reset() {
        restore();
        owner=null;
        target=queued=null;
        lifetime=queuedTicks=breaks=refills=0;
        reserved=claimed=true;
        struck=false;
        status="Ready";
        forget();
    }
    private static LivingEntity pointed(MinecraftClient c) {
        return c.crosshairTarget instanceof EntityHitResult h && h.getEntity() instanceof LivingEntity e ? e:null;
    }
    private boolean eligible(LivingEntity e) {
        return e!=null && owner!=null && owner!=e && e.isAlive() && !e.isRemoved() && !e.isSpectator()
            && !owner.isTeammate(e) && owner.canInteractWithEntity(e,0) && owner.canSee(e);
    }
    void begin(MinecraftClient c,Settings s,boolean blocked) {
        restore();
        owner=c.player;
        reserved=claimed=blocked;
        struck=false;
        if (blocked) queued=null;
        if (!s.refill || c.currentScreen!=null || owner.currentScreenHandler!=owner.playerScreenHandler) forget();
        else {
            if (cooldown>0) cooldown--;
            for (int i=0;i<9;i++) {
                ItemStack stack=owner.getInventory().getStack(i);
                if (!stack.isEmpty()) {
                    if (!stack.isStackable()) observed[i]=null;
                    else if (observed[i]==null || !ItemStack.areItemsAndComponentsEqual(stack,observed[i]))
                        observed[i]=stack.copyWithCount(1);
                    emptyTicks[i]=0;
                } else if (observed[i]!=null && ++emptyTicks[i]>40) observed[i]=null;
            }
        }
        if (!s.targetHud) target=null;
        else {
            var e=pointed(c);
            if (e==null) e=FieldTools.melee.triggerTarget;
            if (e==null) e=FieldTools.melee.aimTarget;
            if (e!=null && e.isAlive() && !e.isSpectator() && owner.canSee(e)) {
                target=e; lifetime=s.hudHold;
            } else if (target!=null && (--lifetime<=0 || !target.isAlive() || target.isRemoved() || !owner.canSee(target))) target=null;
        }
    }
    boolean manual(MinecraftClient c,Settings s) {
        if (owner!=c.player || owner==null || c.currentScreen!=null || c.interactionManager==null) return false;
        var e=pointed(c);
        if (!eligible(e)) return false;
        if (s.targetHud) {target=e;lifetime=s.hudHold;}
        if (!s.hitSelect && !(s.breaker && shield(e))) return false;
        if (struck) return true;
        // Busy elsewhere: leave the click to the game instead of dropping it.
        if (reserved) return false;
        if (!strike(c,s,e) && s.hitSelect) {queued=e;queuedTicks=12;}
        return true;
    }
    private boolean shield(LivingEntity e) {
        return e.isBlocking() && e.getActiveItem().isOf(Items.SHIELD)
            && facing(e.getRotationVec(1),owner.getEntityPos().subtract(e.getEntityPos()));
    }
    // Shields block by heading only, so looking up or down doesn't matter.
    static boolean facing(Vec3d look,Vec3d toAttacker) {
        return look.x*toAttacker.x+look.z*toAttacker.z>0;
    }
    boolean strike(MinecraftClient c,Settings s,LivingEntity e) {
        if (reserved || !eligible(e)) return false;
        if (s.hitSelect && (e.hurtTime>s.hitWindow || owner.getAttackCooldownProgress(0)*100<s.hitCharge)) {
            status=e.hurtTime>s.hitWindow?"Damage recovery":"Recharging";
            return false;
        }
        var inv=owner.getInventory();
        boolean switched=false;
        if (s.breaker && shield(e) && !owner.getMainHandStack().isIn(ItemTags.AXES)) {
            for (int i=0;i<9;i++) {
                if (!inv.getStack(i).isIn(ItemTags.AXES)) continue;
                previous=inv.getSelectedSlot();
                axe=i;
                inv.setSelectedSlot(i);
                switched=true;
                breaks++;
                break;
            }
        }
        reserved=struck=true;
        queued=null;
        // Vanilla syncs the selected slot before sending the attack.
        c.interactionManager.attackEntity(c.player,e);
        owner.swingHand(Hand.MAIN_HAND);
        if (switched && !s.restoreAxe) previous=axe=-1;
        status=switched?"Axe strike":"Attacked";
        if (s.targetHud) {target=e;lifetime=s.hudHold;}
        return true;
    }
    void reserve(MinecraftClient c,Settings s,boolean busy,boolean using) {
        claimed|=busy;
        reserved|=busy || using;
        if (queued==null) return;
        if (!s.hitSelect || reserved || --queuedTicks<0 || pointed(c)!=queued || !eligible(queued)) queued=null;
        else strike(c,s,queued);
    }
    void refill(MinecraftClient c,Settings s) {
        if (!s.refill || claimed || struck || cooldown>0 || c.options.attackKey.isPressed() || owner.isUsingItem()
            || !owner.playerScreenHandler.getCursorStack().isEmpty()) return;
        var inv=owner.getInventory();
        for (int i=0;i<9;i++) {
            if (observed[i]==null || !inv.getStack(i).isEmpty() || emptyTicks[i]<=s.refillDelay) continue;
            int source=-1;
            for (int j=9;j<36;j++) {
                var stack=inv.getStack(j);
                if (!stack.isEmpty() && ItemStack.areItemsAndComponentsEqual(stack,observed[i])
                    && (source<0 || stack.getCount()>inv.getStack(source).getCount())) source=j;
            }
            if (source<0) continue;
            c.interactionManager.clickSlot(owner.playerScreenHandler.syncId,source,i,SlotActionType.SWAP,c.player);
            observed[i]=null;
            cooldown=4;
            refills++;
            reserved=claimed=true;
            return;
        }
    }
}
