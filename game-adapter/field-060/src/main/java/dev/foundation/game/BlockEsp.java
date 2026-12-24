package dev.foundation.game;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.*;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.chunk.ChunkStatus;

/**
 * Incremental, bounded scan of client-resident sections only. Between sweeps, block updates from the server keep the
 * marks current, so a mined ore disappears at once. Marks stay while you move; a new sweep replaces them when it is done.
 */
final class BlockEsp {
    private static final int LIMIT=512, PER_TICK=20, REST=20;
    /**
     * One marked block. Bits of {@code edges}: four edges along x, four along y, four along z. Bits of {@code faces}:
     * west, east, bottom, top, north, south. What it shares with a neighbour of the same color is left out.
     */
    record Mark(BlockPos pos,int color,int edges,int faces) {}
    interface Same { boolean at(int x,int y,int z); }
    private final ArrayDeque<BlockPos> sections=new ArrayDeque<>();
    private final Set<Block> wanted=new HashSet<>();
    private final Map<Block,Integer> colors=new IdentityHashMap<>();
    private final Long2ObjectOpenHashMap<Block> found=new Long2ObjectOpenHashMap<>(), pending=new Long2ObjectOpenHashMap<>();
    private BlockPos origin=BlockPos.ORIGIN;
    private Object world;
    private Set<String> selection=Set.of();
    private int range, rest, look;
    private boolean sweeping, stale;
    List<BlockPos> visible=List.of();
    List<Mark> marks=List.of();

    void clear() {
        sections.clear(); pending.clear(); found.clear(); visible=List.of(); marks=List.of(); world=null; rest=0; sweeping=stale=false;
    }
    /** A color that is easy to tell apart for each kind of ore, or {@code fallback} for everything else. */
    static int oreColor(String id,int fallback) {
        if (id.contains("ancient_debris")) return 0xffd98a62;
        if (id.contains("spawner") || id.contains("vault")) return 0xffff7ad9;
        if (id.endsWith("chest") || id.endsWith("shulker_box") || id.endsWith("barrel")) return 0xffffb454;
        if (!id.endsWith("_ore")) return fallback;
        if (id.contains("diamond")) return 0xff5df2e8;
        if (id.contains("emerald")) return 0xff3ddc84;
        if (id.contains("gold")) return 0xffffd54a;
        if (id.contains("iron")) return 0xffe6b894;
        if (id.contains("copper")) return 0xfff0885c;
        if (id.contains("redstone")) return 0xffff4f4f;
        if (id.contains("lapis")) return 0xff5486ff;
        if (id.contains("coal")) return 0xffa3a8b5;
        return id.contains("quartz") ? 0xfff5efe6 : fallback;
    }
    /** Which edges to draw: outer ones and inner corners, not the seams of a flat side. */
    static int edges(int x,int y,int z,Same same) {
        int mask=0;
        for (int i=0;i<12;i++) {
            int a=(i&2)!=0 ? 1 : -1, b=(i&1)!=0 ? 1 : -1;
            boolean first, second, corner;
            switch (i>>2) {
                case 0 -> { first=same.at(x,y+a,z); second=same.at(x,y,z+b); corner=same.at(x,y+a,z+b); }
                case 1 -> { first=same.at(x+a,y,z); second=same.at(x,y,z+b); corner=same.at(x+a,y,z+b); }
                default -> { first=same.at(x+a,y,z); second=same.at(x,y+b,z); corner=same.at(x+a,y+b,z); }
            }
            if (!first && !second || first && second && !corner) mask|=1<<i;
        }
        return mask;
    }
    static int faces(int x,int y,int z,Same same) {
        return (same.at(x-1,y,z) ? 0 : 1)|(same.at(x+1,y,z) ? 0 : 2)|(same.at(x,y-1,z) ? 0 : 4)|(same.at(x,y+1,z) ? 0 : 8)|
            (same.at(x,y,z-1) ? 0 : 16)|(same.at(x,y,z+1) ? 0 : 32);
    }
    /** Called for every block update the client receives. */
    void changed(ClientWorld level,BlockPos pos,BlockState state) {
        if (level!=world || wanted.isEmpty()) return;
        long key=pos.asLong();
        if (wanted.contains(state.getBlock()) && pos.getSquaredDistance(origin)<=range*range) {
            if (sweeping && pending.size()<LIMIT) pending.put(key,state.getBlock());
            if (found.size()<LIMIT && found.put(key,state.getBlock())!=state.getBlock()) stale=true;
        } else {
            pending.remove(key);
            stale|=found.remove(key)!=null;
        }
    }
    void tick(MinecraftClient c, Settings s) {
        if (!s.blockEsp || c.world==null || c.player==null || s.espBlocks.isEmpty()) {
            if (world!=null) clear();
            return;
        }
        var center=c.player.getBlockPos();
        if (world!=c.world || range!=s.espRange || !selection.equals(s.espBlocks)) {
            clear(); world=c.world; range=s.espRange; selection=Set.copyOf(s.espBlocks);
            wanted.clear();
            for (String name:selection) {
                var id=Identifier.tryParse(name);
                if (id!=null && Registries.BLOCK.containsId(id)) wanted.add(Registries.BLOCK.get(id));
            }
            wanted.remove(Blocks.AIR);
        }
        if (wanted.isEmpty()) return;
        int now=Objects.hash(s.espColor,s.espOres);
        if (now!=look) { look=now; colors.clear(); stale=true; }
        if (sweeping) sweep(c);
        else if (--rest<=0 || origin.getSquaredDistance(center)>64) { begin(c,center); sweep(c); }
        if (stale) rebuild(s);
    }
    private void begin(MinecraftClient c,BlockPos center) {
        origin=center.toImmutable();
        pending.clear();
        sections.clear();
        sweeping=true;
        int r=(range+15)/16;
        var all=new ArrayList<BlockPos>();
        for(int x=-r;x<=r;x++) for(int y=-r;y<=r;y++) for(int z=-r;z<=r;z++) {
            var p=new BlockPos(((origin.getX()>>4)+x)<<4,((origin.getY()>>4)+y)<<4,((origin.getZ()>>4)+z)<<4);
            if (!c.world.isOutOfHeightLimit(p) && p.add(8,8,8).getSquaredDistance(origin)<=(range+14)*(range+14)) all.add(p);
        }
        all.sort(Comparator.comparingDouble(p->p.add(8,8,8).getSquaredDistance(origin)));
        sections.addAll(all);
    }
    private void sweep(MinecraftClient c) {
        for(int i=0;i<PER_TICK && !sections.isEmpty() && pending.size()<LIMIT;i++) {
            var p=sections.removeFirst();
            var chunk=c.world.getChunkManager().getChunk(p.getX()>>4,p.getZ()>>4,ChunkStatus.FULL,false);
            if (chunk==null) continue;
            var section=chunk.getSection(c.world.getSectionIndex(p.getY()));
            if (section.isEmpty() || !section.hasAny(st->wanted.contains(st.getBlock()))) continue;
            for(int j=0;j<4096 && pending.size()<LIMIT;j++) {
                int x=j&15,z=(j>>4)&15,y=j>>8;
                var block=section.getBlockState(x,y,z).getBlock();
                if (!wanted.contains(block)) continue;
                int dx=p.getX()+x-origin.getX(), dy=p.getY()+y-origin.getY(), dz=p.getZ()+z-origin.getZ();
                if (dx*dx+dy*dy+dz*dz<=range*range) pending.put(BlockPos.asLong(p.getX()+x,p.getY()+y,p.getZ()+z),block);
            }
        }
        if (!sections.isEmpty() && pending.size()<LIMIT) return;
        sweeping=false;
        rest=REST;
        if (!pending.equals(found)) { found.clear(); found.putAll(pending); stale=true; }
        pending.clear();
        sections.clear();
    }
    private int color(Block block,Settings s) {
        return colors.computeIfAbsent(block,b->s.espOres ? oreColor(Registries.BLOCK.getId(b).getPath(),s.espColor) : s.espColor);
    }
    private void rebuild(Settings s) {
        stale=false;
        var all=new ArrayList<Mark>(found.size());
        var places=new ArrayList<BlockPos>(found.size());
        for (var e:found.long2ObjectEntrySet()) {
            var p=BlockPos.fromLong(e.getLongKey());
            int color=color(e.getValue(),s);
            Same same=(x,y,z)->{ var other=found.get(BlockPos.asLong(x,y,z)); return other!=null && color(other,s)==color; };
            all.add(new Mark(p,color,edges(p.getX(),p.getY(),p.getZ(),same),faces(p.getX(),p.getY(),p.getZ(),same)));
            places.add(p);
        }
        marks=List.copyOf(all);
        visible=List.copyOf(places);
    }
}
