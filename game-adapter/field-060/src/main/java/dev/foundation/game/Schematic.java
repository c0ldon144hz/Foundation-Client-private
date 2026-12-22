package dev.foundation.game;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Collectors;
import net.minecraft.block.*;
import net.minecraft.command.argument.BlockArgumentParser;
import net.minecraft.item.*;
import net.minecraft.nbt.*;
import net.minecraft.registry.Registries;
import net.minecraft.state.property.Properties;
import net.minecraft.util.*;
import net.minecraft.util.math.BlockPos;

/** Decode palette states only. Block entities, commands and entity data never run. */
final class Schematic {
    record Cell(BlockPos pos, BlockState state) {
        boolean wet() { return state.getOrEmpty(Properties.WATERLOGGED).orElse(false); }
        boolean fluid() { return state.isOf(Blocks.WATER) || state.isOf(Blocks.LAVA); }
        Item item() {
            if (state.isOf(Blocks.WATER)) return Items.WATER_BUCKET;
            if (state.isOf(Blocks.LAVA)) return Items.LAVA_BUCKET;
            return state.getBlock().asItem();
        }
    }
    record Packing(Map<Item,Integer> counts, int slots) {
        int boxes() { return Math.ceilDiv(slots, 27); }
        static Packing of(List<Cell> cells) {
            Map<Item,Integer> counts = new LinkedHashMap<>();
            for (Cell cell : cells) {
                if (cell.state.getOrEmpty(Properties.DOUBLE_BLOCK_HALF).orElse(null)
                        == net.minecraft.block.enums.DoubleBlockHalf.UPPER ||
                    cell.state.getOrEmpty(Properties.BED_PART).orElse(null)
                        == net.minecraft.block.enums.BedPart.HEAD) continue;
                int amount = cell.state.getOrEmpty(Properties.SLAB_TYPE).orElse(null)
                        == net.minecraft.block.enums.SlabType.DOUBLE ? 2 : 1;
                counts.merge(cell.item(), amount, Integer::sum);
                if (cell.wet()) counts.merge(Items.WATER_BUCKET, 1, Integer::sum);
            }
            int slots = counts.entrySet().stream().mapToInt(e ->
                Math.ceilDiv(e.getValue(), e.getKey().getMaxCount())).sum();
            return new Packing(Collections.unmodifiableMap(counts), slots);
        }
    }

    private final Map<BlockPos,BlockState> data = new LinkedHashMap<>();
    private int remaining = 4_000_000;
    private static final int MAX_BLOCKS = 300_000;

    List<Cell> transform(BlockPos anchor, BlockRotation rotation, BlockMirror mirror) {
        List<Cell> result = new ArrayList<>(data.size());
        var cache = new IdentityHashMap<BlockState,BlockState>();
        data.forEach((p,s) -> {
            int x = mirror == BlockMirror.FRONT_BACK ? -p.getX() : p.getX();
            int z = mirror == BlockMirror.LEFT_RIGHT ? -p.getZ() : p.getZ();
            var pos = new BlockPos(x, p.getY(), z).rotate(rotation).add(anchor);
            result.add(new Cell(pos, cache.computeIfAbsent(s, v -> v.mirror(mirror).rotate(rotation))));
        });
        // Bottom-up layers, rows along Z, and each row alternating direction along X (a serpentine path),
        // so consecutive targets stay next to each other and the builder walks as little as possible.
        result.sort(Comparator.comparing(Cell::fluid)
            .thenComparingInt((Cell c) -> c.pos().getY())
            .thenComparingInt(c -> c.pos().getZ())
            .thenComparingInt(c -> Math.floorMod(c.pos().getZ()-anchor.getZ(),2)==0 ? c.pos().getX() : -c.pos().getX()));
        return List.copyOf(result);
    }

    static Schematic read(Path file) throws IOException {
        if (Files.size(file) > 32L << 20) throw new IOException("File exceeds 32 MiB");
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        try {
            var root = NbtIo.readCompressed(file, NbtSizeTracker.of(96L << 20));
            var result = new Schematic();
            if (name.endsWith(".schem")) result.sponge(root.getCompound("Schematic").orElse(root));
            else if (name.endsWith(".nbt")) result.structure(root);
            else if (name.endsWith(".litematic")) {
                var regions = root.getCompound("Regions").orElseThrow();
                for (String key : new TreeSet<>(regions.getKeys()))
                    result.litematic(regions.getCompound(key).orElseThrow());
            } else throw new IOException("Select a .schem, .litematic or .nbt file");
            if (result.data.isEmpty()) throw new IOException("No blocks in schematic");
            return result;
        } catch (RuntimeException ex) {
            throw new IOException("Invalid or incomplete schematic", ex);
        }
    }

    private static BlockState parse(String state) throws IOException {
        if (state.equals("minecraft:chain") || state.startsWith("minecraft:chain["))
            state = "minecraft:iron_chain" + state.substring("minecraft:chain".length());
        try {
            return BlockArgumentParser.block(Registries.BLOCK, state, false).blockState();
        } catch (Exception ex) {
            throw new IOException("Unsupported block state: " + state.substring(0,Math.min(80,state.length())),ex);
        }
    }
    private static BlockPos vector(NbtCompound tag) {
        return new BlockPos(tag.getInt("x").orElseThrow(), tag.getInt("y").orElseThrow(), tag.getInt("z").orElseThrow());
    }
    private int volume(int x,int y,int z) throws IOException {
        if (x < 1 || y < 1 || z < 1 || Math.max(x, Math.max(y,z)) > 4096 || (long)x*y*z > remaining)
            throw new IOException("Invalid dimensions or over 4 million cells");
        remaining -= x*y*z;
        return x*y*z;
    }
    private void put(BlockPos origin,int i,int w,int d,BlockState[] palette,int index) throws IOException {
        if (index < 0 || index >= palette.length || palette[index] == null) throw new IOException("Invalid palette index");
        var state = palette[index];
        if (state.isAir() || state.isOf(Blocks.STRUCTURE_VOID)) return;
        place(origin.add(i%w, i/(w*d), (i/w)%d), state);
    }
    private void place(BlockPos pos,BlockState state) throws IOException {
        if (Math.abs((long)pos.getX())>65536 || Math.abs((long)pos.getY())>65536 || Math.abs((long)pos.getZ())>65536)
            throw new IOException("Region is too far from the anchor");
        var overlap = data.put(pos,state);
        if (overlap != null && overlap != state) throw new IOException("Conflicting overlapping regions");
        if (data.size()>MAX_BLOCKS) throw new IOException("Over 300,000 solid blocks");
    }
    /** Width, height and depth of the loaded blocks, or zeros when empty. */
    BlockPos dimensions() {
        if (data.isEmpty()) return BlockPos.ORIGIN;
        int x0=Integer.MAX_VALUE,y0=x0,z0=x0,x1=Integer.MIN_VALUE,y1=x1,z1=x1;
        for (var p:data.keySet()) {
            x0=Math.min(x0,p.getX()); x1=Math.max(x1,p.getX());
            y0=Math.min(y0,p.getY()); y1=Math.max(y1,p.getY());
            z0=Math.min(z0,p.getZ()); z1=Math.max(z1,p.getZ());
        }
        return new BlockPos(x1-x0+1,y1-y0+1,z1-z0+1);
    }
    /** Vanilla structure block file: size, palette and a list of positioned palette indexes. */
    private void structure(NbtCompound root) throws IOException {
        var size=root.getListOrEmpty("size");
        if (size.size()!=3) throw new IOException("Not a structure file");
        int w=size.getInt(0,0), h=size.getInt(1,0), d=size.getInt(2,0);
        volume(w,h,d);
        var entries=root.getListOrEmpty("palette");
        if (entries.isEmpty() || entries.size()>65536) throw new IOException("Invalid block palette");
        var palette=new BlockState[entries.size()];
        for (int i=0;i<palette.length;i++) {
            var tag=entries.getCompoundOrEmpty(i);
            String name=tag.getString("Name").orElseThrow();
            var props=tag.getCompoundOrEmpty("Properties");
            if (!props.isEmpty()) name+=props.getKeys().stream().sorted().map(k->k+"="+props.getString(k).orElseThrow())
                .collect(Collectors.joining(",","[","]"));
            palette[i]=parse(name);
        }
        var blocks=root.getListOrEmpty("blocks");
        for (int i=0;i<blocks.size();i++) {
            var entry=blocks.getCompoundOrEmpty(i);
            var at=entry.getListOrEmpty("pos");
            int index=entry.getInt("state",-1);
            if (at.size()!=3 || index<0 || index>=palette.length) throw new IOException("Invalid structure block");
            int x=at.getInt(0,-1), y=at.getInt(1,-1), z=at.getInt(2,-1);
            if (x<0 || y<0 || z<0 || x>=w || y>=h || z>=d) throw new IOException("Structure block outside its size");
            var state=palette[index];
            if (state.isAir() || state.isOf(Blocks.STRUCTURE_VOID)) continue;
            var overlap=data.put(new BlockPos(x,y,z),state);
            if (overlap!=null && overlap!=state) throw new IOException("Conflicting structure blocks");
            if (data.size()>MAX_BLOCKS) throw new IOException("Over 300,000 solid blocks");
        }
    }
    private void litematic(NbtCompound region) throws IOException {
        var size = vector(region.getCompound("Size").orElseThrow());
        int w=Math.abs(size.getX()), h=Math.abs(size.getY()), d=Math.abs(size.getZ());
        int count = volume(w,h,d);
        var origin = vector(region.getCompound("Position").orElseThrow()).add(
            Math.min(0,size.getX()+1), Math.min(0,size.getY()+1), Math.min(0,size.getZ()+1));
        var entries = region.getList("BlockStatePalette").orElseThrow();
        if (entries.isEmpty() || entries.size()>65536) throw new IOException("Invalid block palette");
        BlockState[] palette = new BlockState[entries.size()];
        for (int i=0;i<palette.length;i++) {
            var tag = entries.getCompound(i).orElseThrow();
            String name = tag.getString("Name").orElseThrow();
            var props = tag.getCompoundOrEmpty("Properties");
            if (!props.isEmpty()) name += props.getKeys().stream().map(k -> k+"="+props.getString(k).orElseThrow())
                .collect(Collectors.joining(",", "[", "]"));
            palette[i] = parse(name);
        }
        long[] packed = region.getLongArray("BlockStates").orElseThrow();
        int bits = Math.max(2,32-Integer.numberOfLeadingZeros(palette.length-1));
        if (packed.length < Math.ceilDiv(count*bits,64)) throw new IOException("Truncated packed block data");
        for (int i=0;i<count;i++) {
            int word=i*bits/64, shift=i*bits%64;
            long value=packed[word] >>> shift;
            if (shift+bits>64) value |= packed[word+1] << (64-shift);
            put(origin,i,w,d,palette,(int)value & ((1<<bits)-1));
        }
    }
    private void sponge(NbtCompound tag) throws IOException {
        int version=tag.getInt("Version").orElseThrow();
        if (version<1 || version>3) throw new IOException("Unsupported Sponge version");
        int w=tag.getInt("Width").orElseThrow(), d=tag.getInt("Length").orElseThrow();
        int count=volume(w,tag.getInt("Height").orElseThrow(),d);
        int[] offset=tag.getIntArray("Offset").orElse(new int[3]);
        if (offset.length!=3) throw new IOException("Invalid offset");
        var origin=new BlockPos(offset[0],offset[1],offset[2]);
        var blocks=version==3 ? tag.getCompound("Blocks").orElseThrow() : tag;
        var entries=blocks.getCompound("Palette").orElseThrow();
        if (entries.isEmpty() || entries.getSize()>65536) throw new IOException("Invalid block palette");
        var palette=new BlockState[entries.getSize()];
        for (var name : entries.getKeys()) {
            int index=entries.getInt(name).orElseThrow();
            if (index<0 || index>=palette.length || palette[index]!=null) throw new IOException("Invalid palette key");
            palette[index]=parse(name);
        }
        byte[] stream=blocks.getByteArray(version==3 ? "Data" : "BlockData").orElseThrow();
        int cursor=0;
        for (int i=0;i<count;i++) {
            int index=0;
            for (int shift=0;;shift+=7) {
                if (cursor>=stream.length || shift>14) throw new IOException("Invalid schematic VarInt");
                int b=stream[cursor++]&255;
                index |= (b&127)<<shift;
                if (b<128) break;
            }
            put(origin,i,w,d,palette,index);
        }
        if (cursor!=stream.length) throw new IOException("Excess schematic data");
    }
}
