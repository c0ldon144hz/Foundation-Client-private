package dev.foundation.game;

import java.util.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.decoration.ArmorStandEntity;
import net.minecraft.entity.decoration.DisplayEntity;
import net.minecraft.entity.decoration.InteractionEntity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.mob.Monster;
import net.minecraft.entity.player.PlayerEntity;

/**
 * Entity ESP: everything the server has told the client about, through walls and whether it is invisible or not.
 * {@link WorldFx} draws the boxes and lines, {@link Overlay} the names.
 */
final class EntityEsp {
    enum Kind { PLAYER, HOSTILE, CREATURE, ITEM, OTHER }
    private static final int LIMIT=600;
    record Seen(Entity entity,Kind kind,double distance) {}

    static Kind kind(Entity e) {
        if (e instanceof PlayerEntity) return Kind.PLAYER;
        if (e instanceof Monster) return Kind.HOSTILE;
        if (e instanceof MobEntity) return Kind.CREATURE;
        if (e instanceof ItemEntity) return Kind.ITEM;
        return Kind.OTHER;
    }
    static boolean shown(Settings s,Kind kind) {
        return switch (kind) {
            case PLAYER -> s.entityPlayers;
            case HOSTILE -> s.entityHostiles;
            case CREATURE -> s.entityCreatures;
            case ITEM -> s.entityItems;
            case OTHER -> s.entityOther;
        };
    }
    static int color(Settings s,Kind kind) {
        return switch (kind) {
            case PLAYER -> s.entityPlayerColor;
            case HOSTILE -> s.entityHostileColor;
            case CREATURE -> s.entityCreatureColor;
            case ITEM -> s.entityItemColor;
            case OTHER -> 0xffc9c9d6;
        };
    }
    /** What to show now, nearest first. */
    static List<Seen> list(MinecraftClient c,Settings s) {
        var out=new ArrayList<Seen>();
        if (c.world==null || c.player==null) return out;
        for (var e:c.world.getEntities()) {
            // Yourself only from outside, and not the invisible helpers servers use to draw text and menus.
            if (e==c.player && !FieldTools.camera.active() || e.isRemoved() || e instanceof DisplayEntity || e instanceof InteractionEntity) continue;
            var kind=kind(e);
            if (shown(s,kind)) out.add(new Seen(e,kind,Math.sqrt(e.squaredDistanceTo(c.player))));
        }
        out.sort(Comparator.comparingDouble(Seen::distance));
        return out.size()>LIMIT ? out.subList(0,LIMIT) : out;
    }
    static String name(Entity e) {
        if (e instanceof ItemEntity item) return item.getStack().getName().getString()+(item.getStack().getCount()>1 ? " × "+item.getStack().getCount() : "");
        return e.getName().getString();
    }
    static String detail(Seen seen) {
        String far=Waypoints.length(seen.distance());
        if (!(seen.entity() instanceof LivingEntity living) || living instanceof ArmorStandEntity) return far;
        return far+"  "+(int)Math.ceil(living.getHealth()+living.getAbsorptionAmount())+" hp"+(living.isInvisible() ? "  hidden" : "");
    }
}
