package dev.foundation.game;

import java.util.*;
import net.minecraft.block.entity.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.world.chunk.ChunkStatus;
import net.minecraft.world.chunk.WorldChunk;

/** Storage ESP: every container the client has been sent, at any height, one color for each kind. */
final class StorageEsp {
    enum Type {
        CHEST("Chests",0xffffb454), TRAPPED("Trapped chests",0xffff5b4a), ENDER("Ender chests",0xffb46bff),
        SHULKER("Shulker boxes",0xffff6fd8), BARREL("Barrels",0xffc98a4b), HOPPER("Hoppers",0xff9aa4b2),
        DROPPER("Droppers",0xff7fa0ff), DISPENSER("Dispensers",0xff58d0c9), FURNACE("Furnaces",0xffd9d9d9),
        BREWING("Brewing stands",0xfff2e266), CRAFTER("Crafters",0xff8fd26a);
        final String title;
        final int color;
        Type(String title,int color) { this.title=title; this.color=color; }
    }
    static final int ALL=(1<<Type.values().length)-1;
    private static final int LIMIT=1500;
    record Mark(BlockPos pos,Type type,Box box) {}
    List<Mark> marks=List.of();
    private Object world;
    private int wait;

    void clear() { marks=List.of(); world=null; wait=0; }

    static Type type(BlockEntity e) {
        // A trapped chest is a chest too, so it is asked first.
        if (e instanceof TrappedChestBlockEntity) return Type.TRAPPED;
        if (e instanceof ChestBlockEntity) return Type.CHEST;
        if (e instanceof EnderChestBlockEntity) return Type.ENDER;
        if (e instanceof ShulkerBoxBlockEntity) return Type.SHULKER;
        if (e instanceof BarrelBlockEntity) return Type.BARREL;
        if (e instanceof HopperBlockEntity) return Type.HOPPER;
        if (e instanceof DropperBlockEntity) return Type.DROPPER;
        if (e instanceof DispenserBlockEntity) return Type.DISPENSER;
        if (e instanceof AbstractFurnaceBlockEntity) return Type.FURNACE;
        if (e instanceof BrewingStandBlockEntity) return Type.BREWING;
        if (e instanceof CrafterBlockEntity) return Type.CRAFTER;
        return null;
    }
    /** Every block entity in the loaded chunks up to {@code range} chunks away. */
    static void each(MinecraftClient c,int range,java.util.function.Consumer<BlockEntity> found) {
        var at=c.player.getChunkPos();
        for (int x=-range;x<=range;x++) for (int z=-range;z<=range;z++)
            if (c.world.getChunkManager().getChunk(at.x+x,at.z+z,ChunkStatus.FULL,false) instanceof WorldChunk chunk)
                chunk.getBlockEntities().values().forEach(found);
    }
    void tick(MinecraftClient c,Settings s) {
        if (!s.storageEsp || c.world==null || c.player==null) { if (world!=null) clear(); return; }
        if (world!=c.world) { clear(); world=c.world; }
        if (--wait>0) return;
        wait=10;
        var out=new ArrayList<Mark>();
        each(c,s.storageRange,e->{
            var type=type(e);
            if (type==null || (s.storageShow&1<<type.ordinal())==0) return;
            var pos=e.getPos();
            var shape=e.getCachedState().getOutlineShape(c.world,pos);
            out.add(new Mark(pos.toImmutable(),type,(shape.isEmpty() ? new Box(0,0,0,1,1,1) : shape.getBoundingBox()).offset(pos)));
        });
        var feet=c.player.getBlockPos();
        out.sort(Comparator.comparingDouble(m->m.pos().getSquaredDistance(feet)));
        marks=List.copyOf(out.size()>LIMIT ? out.subList(0,LIMIT) : out);
    }
}
