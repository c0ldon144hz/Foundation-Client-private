package dev.foundation.game;

import java.util.*;
import net.minecraft.block.Block;
import net.minecraft.client.MinecraftClient;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.chunk.ChunkStatus;

/** Incremental, bounded scan of client-resident sections only. */
final class BlockEsp {
    private static final int LIMIT=512;
    private final ArrayDeque<BlockPos> sections=new ArrayDeque<>();
    private final Set<Block> wanted=new HashSet<>();
    private final List<BlockPos> pending=new ArrayList<>();
    private BlockPos origin;
    private Object world;
    private Set<String> selection=Set.of();
    private int range, rest;
    List<BlockPos> visible=List.of();

    void clear() {
        sections.clear(); pending.clear(); visible=List.of(); world=null; rest=0;
    }
    void tick(MinecraftClient c, Settings s) {
        if (!s.blockEsp || c.world==null || c.player==null || s.espBlocks.isEmpty()) {
            if (world!=null) clear();
            return;
        }
        var center=c.player.getBlockPos();
        if (world!=c.world || range!=s.espRange || !selection.equals(s.espBlocks) ||
                origin.getSquaredDistance(center)>256) {
            clear(); origin=center.toImmutable(); world=c.world; range=s.espRange; selection=Set.copyOf(s.espBlocks);
            wanted.clear();
            for (String name:selection) {
                var id=Identifier.tryParse(name);
                if (id!=null && Registries.BLOCK.containsId(id)) wanted.add(Registries.BLOCK.get(id));
            }
            wanted.remove(net.minecraft.block.Blocks.AIR);
        }
        if (wanted.isEmpty()) return;
        if (rest>0) { rest--; return; }
        if (sections.isEmpty()) {
            origin=center.toImmutable();
            int r=(range+15)/16;
            for(int x=-r;x<=r;x++) for(int y=-r;y<=r;y++) for(int z=-r;z<=r;z++) {
                var p=new BlockPos(((origin.getX()>>4)+x)<<4,((origin.getY()>>4)+y)<<4,((origin.getZ()>>4)+z)<<4);
                if (!c.world.isOutOfHeightLimit(p) && p.add(8,8,8).getSquaredDistance(origin)<=(range+14)*(range+14))
                    sections.add(p);
            }
            var sorted=new ArrayList<>(sections);
            sorted.sort(Comparator.comparingDouble(p->p.add(8,8,8).getSquaredDistance(origin)));
            sections.clear(); sections.addAll(sorted);
        }
        for(int i=0;i<12 && !sections.isEmpty() && pending.size()<LIMIT;i++) {
            var p=sections.removeFirst();
            var chunk=c.world.getChunkManager().getChunk(p.getX()>>4,p.getZ()>>4,ChunkStatus.FULL,false);
            if (chunk==null) continue;
            var section=chunk.getSection(c.world.getSectionIndex(p.getY()));
            if (section.isEmpty() || !section.hasAny(st->wanted.contains(st.getBlock()))) continue;
            for(int j=0;j<4096 && pending.size()<LIMIT;j++) {
                int x=j&15,z=(j>>4)&15,y=j>>8;
                if (!wanted.contains(section.getBlockState(x,y,z).getBlock())) continue;
                var pos=p.add(x,y,z);
                if (pos.getSquaredDistance(origin)<=range*range) pending.add(pos);
            }
        }
        if (sections.isEmpty() || pending.size()==LIMIT) {
            visible=List.copyOf(pending); pending.clear(); sections.clear(); rest=10;
        }
    }
}
