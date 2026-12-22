package dev.foundation.game;

import java.nio.file.*;
import java.util.*;
import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.block.Blocks;
import net.minecraft.item.Items;
import net.minecraft.nbt.*;
import net.minecraft.util.*;
import net.minecraft.util.math.*;

public final class GameChecks {
    static int passed;
    static void check(boolean condition) {
        if (!condition) throw new AssertionError("Failed check "+(passed+1));
        passed++;
    }
    static NbtCompound sponge(int version) {
        var root=new NbtCompound();
        root.putInt("Version",version);
        root.putShort("Width",(short)3);
        root.putShort("Height",(short)1);
        root.putShort("Length",(short)1);
        root.putIntArray("Offset",new int[]{-1,0,0});
        var palette=new NbtCompound();
        palette.putInt("minecraft:oak_stairs[facing=north,waterlogged=true]",0);
        palette.putInt("minecraft:stone",1);
        palette.putInt("minecraft:air",2);
        var data=version==3 ? new NbtCompound() : root;
        data.put("Palette",palette);
        data.putByteArray(version==3?"Data":"BlockData",new byte[]{0,2,1});
        if (version!=3) return root;
        root.put("Blocks",data);
        var outer=new NbtCompound();
        outer.put("Schematic",root);
        return outer;
    }
    static NbtCompound vec(int x,int y,int z) {
        var n=new NbtCompound();
        n.putInt("x",x); n.putInt("y",y); n.putInt("z",z);
        return n;
    }
    static NbtCompound lite() {
        var root=new NbtCompound();
        var regions=new NbtCompound();
        var region=new NbtCompound();
        root.put("Regions",regions);
        regions.put("test",region);
        region.put("Position",vec(4,1,0));
        region.put("Size",vec(-22,1,1));
        var palette=new NbtList();
        for (var id:List.of("air","stone","dirt","water","gold_block")) {
            var block=new NbtCompound();
            block.putString("Name","minecraft:"+id);
            palette.add(block);
        }
        region.put("BlockStatePalette",palette);
        region.putLongArray("BlockStates",new long[]{1,2});
        return root;
    }
    public static void main(String[] args) throws Exception {
        SharedConstants.createGameVersion();
        Bootstrap.initialize();
        Path dir=Files.createTempDirectory(Path.of("build"),"checks");
        var cfg=new Settings();
        cfg.crystals=cfg.bases=true;
        var evidence=new Finder.Evidence();
        evidence.add(BlockPos.ORIGIN,Blocks.CHEST,Settings.Kind.Containers,false,false,false,0,cfg,4);
        evidence.add(new BlockPos(4,0,0),Blocks.HOPPER,Settings.Kind.Machinery,false,false,false,0,cfg,4);
        evidence.add(new BlockPos(8,0,0),Blocks.LEVER,Settings.Kind.Redstone,true,false,false,0,cfg,4);
        check(evidence.score(Settings.Mode.CLASSIC)==8);
        for (var mode:Settings.Mode.values()) {
            cfg.mode=mode;
            check(evidence.finish(cfg).size()==1);
        }
        cfg.filters.remove(Settings.Kind.Growth);
        evidence.add(new BlockPos(1,0,0),Blocks.BUDDING_AMETHYST,Settings.Kind.Geode,false,true,false,0,cfg,9);
        evidence.add(new BlockPos(2,0,0),Blocks.AMETHYST_CLUSTER,Settings.Kind.Growth,false,false,true,5,cfg,9);
        check(evidence.count(Settings.Kind.Growth)==0);
        check(evidence.cells(Settings.Method.BYPASS)==1 && evidence.finish(cfg).size()==1);
        evidence.add(new BlockPos(4,12,4),Blocks.BUDDING_AMETHYST,Settings.Kind.Geode,false,true,false,0,cfg,16);
        check(evidence.cells(Settings.Method.BYPASS)==2 && evidence.finish(cfg).size()==2);
        check(evidence.cells(Settings.Method.LIGHT)==1);
        check(evidence.cells(Settings.Method.ANBS)==2);
        evidence.add(new BlockPos(15,15,15),Blocks.AMETHYST_CLUSTER,Settings.Kind.Growth,false,false,true,5,cfg,99999);
        check(evidence.cells(Settings.Method.LIGHT)==1);
        cfg.save(dir.resolve("settings.json"));
        check(Settings.read(dir.resolve("settings.json")).filters.equals(cfg.filters));
        check(Finder.classify("chest")==Settings.Kind.Containers && Finder.classify("amethyst_cluster")==Settings.Kind.Growth);
        for (int v=1;v<=3;v++) {
            var file=dir.resolve(v+".schem");
            NbtIo.writeCompressed(sponge(v),file);
            var plan=Plan.load(file,BlockPos.ORIGIN);
            check(plan.cells().size()==2);
            check(plan.packing().counts().get(Items.WATER_BUCKET)==1);
            check(plan.packing().slots()==3 && plan.packing().boxes()==1);
            var moved=plan.edit(new BlockPos(10,64,10),BlockRotation.CLOCKWISE_90,BlockMirror.FRONT_BACK,true);
            check(moved.cells().getLast().pos().equals(new BlockPos(10,64,11)));
            check(moved.cells().getLast().state().get(net.minecraft.state.property.Properties.HORIZONTAL_FACING)==Direction.EAST);
            moved.save(dir,v);
            var copy=Plan.restore(dir,v);
            check(copy.creative() && copy.cells().equals(moved.cells()) && copy.mirror()==moved.mirror());
        }
        var file=dir.resolve("test.litematic");
        NbtIo.writeCompressed(lite(),file);
        var plan=Plan.load(file,BlockPos.ORIGIN);
        check(plan.cells().size()==2 && plan.cells().getFirst().pos().equals(new BlockPos(-17,1,0)));
        check(plan.cells().getLast().state().isOf(Blocks.GOLD_BLOCK));
        var bad=sponge(2);
        bad.putByteArray("BlockData",new byte[]{(byte)128});
        var corrupt=dir.resolve("bad.schem");
        NbtIo.writeCompressed(bad,corrupt);
        try { Plan.load(corrupt,BlockPos.ORIGIN); throw new AssertionError(); }
        catch (java.io.IOException expected) { check(true); }
        if (args.length>0) try (var samples=Files.newDirectoryStream(Path.of(args[0]),"*.litematic")) {
            for (var path:samples) {
                try {
                    var sample=Plan.load(path,BlockPos.ORIGIN);
                    System.out.println(path.getFileName()+" -> "+sample.cells().size()+" blocks, "+sample.packing().boxes()+" boxes");
                    check(!sample.cells().isEmpty());
                } catch (Exception ex) { throw new AssertionError("Sample failed: "+path.getFileName(),ex); }
            }
        }
        // Settings: one bad field never discards the rest of the file.
        var messy=dir.resolve("messy.json");
        Files.writeString(messy,"{\"speed\":9999,\"range\":\"far\",\"mode\":\"NOPE\",\"baseColor\":16711680,\"maxCards\":6,\"filters\":[\"Lights\",\"Bogus\"],\"future\":true}");
        var tolerant=Settings.read(messy);
        check(tolerant.speed==50 && tolerant.range==64 && tolerant.mode==Settings.Mode.CLASSIC);
        check(tolerant.baseColor==0xffff0000 && tolerant.maxCards==6);
        check(tolerant.filters.equals(EnumSet.of(Settings.Kind.Lights)));
        Files.writeString(messy,"not json at all");
        check(Settings.read(messy).range==64);
        check(Settings.read(dir.resolve("missing.json")).maxCards==4);
        var presets=new Settings();
        presets.nextPreset();
        check(presets.preset()!=null);
        var copy2=new Settings();
        copy2.maxCards=7;
        copy2.filters.remove(Settings.Kind.Lights);
        presets.copyFrom(copy2);
        check(presets.maxCards==7 && !presets.filters.contains(Settings.Kind.Lights) && presets.filters!=copy2.filters);
        // Finder: nearby results merge into one, far ones stay separate.
        var near=new Finder.Discovery(false,new BlockPos(0,64,0),Blocks.CHEST,3,"A","a",1,10);
        var close=new Finder.Discovery(false,new BlockPos(10,64,0),Blocks.HOPPER,5,"B","b",1,20);
        var far=new Finder.Discovery(false,new BlockPos(200,64,0),Blocks.CHEST,1,"C","c");
        var glow=new Finder.Discovery(true,new BlockPos(5,64,0),Blocks.AMETHYST_BLOCK,2,"D","d");
        var merged=Finder.merge(List.of(near,close,far,glow),32);
        check(merged.size()==3);
        check(merged.getFirst().count()==8 && merged.getFirst().sections()==2 && merged.getFirst().title().equals("B"));
        check(Finder.merge(List.of(near,close),0).size()==2);
        // Vanilla structure files import, and bad ones fail cleanly.
        var structure=new NbtCompound();
        var size=new NbtList();
        size.add(NbtInt.of(2)); size.add(NbtInt.of(1)); size.add(NbtInt.of(1));
        structure.put("size",size);
        var pal=new NbtList();
        var stone=new NbtCompound(); stone.putString("Name","minecraft:stone"); pal.add(stone);
        structure.put("palette",pal);
        var blocks=new NbtList();
        for (int x=0;x<2;x++) {
            var b=new NbtCompound();
            var at=new NbtList(); at.add(NbtInt.of(x)); at.add(NbtInt.of(0)); at.add(NbtInt.of(0));
            b.put("pos",at); b.putInt("state",0);
            blocks.add(b);
        }
        structure.put("blocks",blocks);
        var nbtFile=dir.resolve("room.nbt");
        NbtIo.writeCompressed(structure,nbtFile);
        var fromNbt=Plan.load(nbtFile,new BlockPos(5,70,5));
        check(fromNbt.cells().size()==2 && fromNbt.size().equals("2 x 1 x 1"));
        check(fromNbt.cells().getFirst().pos().equals(new BlockPos(5,70,5)));
        var outside=structure.copy();
        ((NbtCompound)((NbtList)outside.get("blocks")).getCompoundOrEmpty(0)).putInt("state",9);
        var outsideFile=dir.resolve("broken.nbt");
        NbtIo.writeCompressed(outside,outsideFile);
        try { Plan.load(outsideFile,BlockPos.ORIGIN); throw new AssertionError(); }
        catch (java.io.IOException expected) { check(true); }
        // Saved plans: corrupt slots become IOException, and slot checks work.
        check(!Plan.exists(dir,7));
        Files.writeString(dir.resolve("7.properties"),"file=x\nx=oops\ny=1\nz=2\nrotation=NONE\nmirror=NONE\n");
        check(Plan.exists(dir,7));
        try { Plan.restore(dir,7); throw new AssertionError(); }
        catch (java.io.IOException expected) { check(true); }
        // Overlay compass and build clock.
        check(Overlay.compass(0.5,0.5,new BlockPos(10,0,0)).equals("E"));
        check(Overlay.compass(0.5,0.5,new BlockPos(0,0,-10)).equals("N"));
        check(Overlay.compass(0.5,0.5,new BlockPos(0,0,10)).equals("S"));
        check(Overlay.compass(0.5,0.5,new BlockPos(-10,0,0)).equals("W"));
        check(Overlay.compass(0.5,0.5,new BlockPos(0,0,0)).equals("here"));
        check(AutoBuild.clock(65).equals("1:05") && AutoBuild.clock(3725).equals("1:02:05"));
        System.out.println(passed+" field checks passed");
    }
}
