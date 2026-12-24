package dev.foundation.game;

import java.util.*;
import net.minecraft.block.entity.MobSpawnerBlockEntity;
import net.minecraft.block.entity.TrialSpawnerBlockEntity;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.BlockPos;

/** Spawner ESP: spawners and trial spawners through walls, with what they spawn and how far they are. */
final class SpawnerEsp {
    record Mark(BlockPos pos,boolean trial,String name) {}
    List<Mark> marks=List.of();
    private final Set<BlockPos> known=new HashSet<>();
    private Object world;
    private int wait;

    void clear() { marks=List.of(); known.clear(); world=null; wait=0; }

    void tick(MinecraftClient c,Settings s) {
        if (!s.spawnerEsp || c.world==null || c.player==null) { if (world!=null) clear(); return; }
        if (world!=c.world) { clear(); world=c.world; }
        if (--wait>0) return;
        wait=20;
        var out=new ArrayList<Mark>();
        StorageEsp.each(c,s.spawnerRange,e->{
            if (e instanceof MobSpawnerBlockEntity spawner) {
                var mob=spawner.getLogic().getRenderedEntity(c.world,e.getPos());
                out.add(new Mark(e.getPos().toImmutable(),false,(mob==null ? "" : mob.getType().getName().getString()+" ")+"spawner"));
            } else if (e instanceof TrialSpawnerBlockEntity && s.spawnerTrials) out.add(new Mark(e.getPos().toImmutable(),true,"Trial spawner"));
        });
        var feet=c.player.getBlockPos();
        out.sort(Comparator.comparingDouble(m->m.pos().getSquaredDistance(feet)));
        marks=List.copyOf(out);
        var fresh=out.stream().filter(m->known.add(m.pos())).toList();
        if (!fresh.isEmpty() && s.spawnerAlerts) {
            var near=fresh.getFirst();
            Notifications.post(Notifications.Kind.INFO,"Spawner ESP",near.name()+" at "+near.pos().toShortString()+(fresh.size()>1 ? " · "+(fresh.size()-1)+" more" : ""));
        }
    }
}
