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
        var heard=new FarSignals();
        var here=new Vec3d(0,64,0);
        heard.in("overworld");
        check(heard.lightning(new Vec3d(1000,70,0),here) && !heard.lightning(new Vec3d(1030,70,10),here));
        check(heard.marks.size()==1 && heard.marks.getFirst().count==2);
        // Thunder from the same strike adds nothing; from elsewhere it is a direction only.
        check(!heard.thunder(160,1,here) && heard.thunder(0,160,here) && heard.marks.getLast().pos==null);
        check(Math.abs(heard.marks.getLast().yaw)<.01f);
        // A bolt placed after its thunder replaces the direction.
        check(heard.lightning(new Vec3d(0,70,900),here) && heard.marks.size()==2);
        var wither=heard.event(FarSignals.WITHER,-31.5,.5,here);
        check(wither!=null && wither.pos==null && Math.abs(wither.yaw-90)<2);
        check(heard.event(FarSignals.PORTAL,.5,.5,here)==null && heard.event(2001,32,0,here)==null);
        check(heard.event(FarSignals.DRAGON,5,5,here).pos!=null);
        heard.tick("overworld",0);
        check(heard.marks.isEmpty());
        heard.thunder(0,160,here);
        heard.in("nether");
        check(heard.marks.isEmpty());
        check(AutoTotem.source(true,i->i==7 || i==9)==7);
        check(AutoTotem.source(false,i->i==7 || i==9)==9);
        check(AutoTotem.source(true,i->false)==-1);
        var combatSettings=new Settings();
        combatSettings.totemHealth=6;
        combatSettings.hoverTotem=true;
        check(!AutoTotem.needed(1,true,false,false,combatSettings));
        check(!AutoTotem.needed(1,true,false,true,combatSettings));
        combatSettings.hoverTotem=false;
        check(!AutoTotem.needed(7,true,false,false,combatSettings));
        check(AutoTotem.needed(6,true,false,false,combatSettings));
        check(AutoTotem.needed(9,true,false,true,combatSettings));
        check(!AutoTotem.needed(1,true,true,true,combatSettings));
        check(!AutoCrystal.damageReady(true,4) && AutoCrystal.damageReady(true,0) && AutoCrystal.damageReady(false,9));
        check(AutoCrystal.delay(3,0)==3);
        check(BaseEsp.type("chest")==3 && BaseEsp.type("red_shulker_box")==5 && BaseEsp.weight(BaseEsp.type("repeater"))==2);
        check(BaseEsp.type("trial_spawner")==-1 && BaseEsp.weight(-1)==0 && BaseEsp.type("redstone_ore")==0 && BaseEsp.type("stone")==0);
        var loot=java.util.List.of(new BaseEsp.Hit(new BlockPos(0,-30,0),3,true),new BaseEsp.Hit(new BlockPos(9,-30,0),2,false),
            new BaseEsp.Hit(new BlockPos(60,-30,0),3,true));
        var groups=BaseEsp.cluster(loot,5);
        check(groups.size()==1 && groups.getFirst().storage()==1 && groups.getFirst().redstone()==1 && groups.getFirst().score()==5);
        check(BaseEsp.cluster(loot,1).size()==2 && BaseEsp.cluster(loot,6).isEmpty());
        var boxes=new java.util.ArrayList<net.minecraft.util.math.BlockBox>();
        check(BaseEsp.remember(boxes,groups.getFirst().box()) && !BaseEsp.remember(boxes,new net.minecraft.util.math.BlockBox(new BlockPos(20,-30,0)))
            && BaseEsp.remember(boxes,new net.minecraft.util.math.BlockBox(new BlockPos(200,-30,0))));
        var walked=new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        check(BaseHunt.course(BlockPos.ORIGIN,0,walked)==0);
        for (int far=32;far<=80;far+=16) { var p=BaseHunt.along(BlockPos.ORIGIN,0,far); walked.add(net.minecraft.util.math.ChunkPos.toLong(p.getX()>>4,p.getZ()>>4)); }
        check(BaseHunt.course(BlockPos.ORIGIN,0,walked)!=0);
        check(Finder.classify("diamond_block")==Settings.Kind.Containers && Finder.classify("lectern")==Settings.Kind.Workstations);
        check(Settings.panelOf("Base ESP").equals("Finders") && Settings.panelOf("Base Hunt").equals("Automation"));
        check(AutoCrystal.lagTicks(0)==0 && AutoCrystal.lagTicks(120)==3 && AutoCrystal.lagTicks(5000)==20);
        var ahead=new net.minecraft.util.math.Vec3d(0,-.95,.31);
        check(CombatController.facing(ahead,new net.minecraft.util.math.Vec3d(0,3,1)) && !CombatController.facing(ahead,new net.minecraft.util.math.Vec3d(0,-3,-1)));
        int randomDelay=AutoCrystal.delay(5,8);
        check(randomDelay>=5 && randomDelay<=13);
        combatSettings.autoTotem=combatSettings.autoCrystal=true;
        combatSettings.crystalMode=Settings.CrystalMode.SILENT;
        var file7=dir.resolve("combat.json");
        combatSettings.hoverSlot=7;
        combatSettings.save(file7);
        check(Settings.read(file7).hoverSlot==7);
        check(AutoTotem.hoverTarget(false,true,7)==40);
        check(AutoTotem.hoverTarget(true,false,7)==6);
        check(AutoTotem.hoverTarget(true,true,7)==-1);
        check(AutoTotem.hoverTarget(true,false,1)==0 && AutoTotem.hoverTarget(true,false,9)==8);
        var loaded7=Settings.read(file7);
        check(!loaded7.autoTotem && !loaded7.autoCrystal && loaded7.crystalMode==Settings.CrystalMode.SILENT && loaded7.totemHealth==6);
        var espSettings=new Settings();
        espSettings.blockEsp=true;
        espSettings.espBlocks.clear();
        espSettings.espBlocks.add("minecraft:emerald_ore");
        espSettings.espRange=48;
        espSettings.espColor=0xff124578;
        espSettings.espTracers=true;
        espSettings.shortcuts[0]=72;
        espSettings.save(dir.resolve("esp.json"));
        var savedEsp=Settings.read(dir.resolve("esp.json"));
        check(savedEsp.espBlocks.equals(espSettings.espBlocks));
        check(savedEsp.espRange==48 && savedEsp.espTracers && savedEsp.espColor==0xff124578);
        check(savedEsp.shortcuts[0]==72 && new Settings().shortcuts[0]==344);
        var restoredEsp=new Settings();
        restoredEsp.copyFrom(savedEsp);
        savedEsp.shortcuts[0]=89;
        savedEsp.espBlocks.clear();
        check(restoredEsp.shortcuts[0]==72 && restoredEsp.espBlocks.size()==1);
        restoredEsp.launch();
        check(!restoredEsp.blockEsp && restoredEsp.espBlocks.size()==1);
        check(Settings.panelOf("Block ESP").equals("Finders") && Settings.panelOf("Keybinds").equals("Settings"));
        var column=new Settings();
        column.bases=true;
        column.mode=Settings.Mode.CHUNK;
        var one=new Finder.Evidence(); var two=new Finder.Evidence();
        one.add(BlockPos.ORIGIN,Blocks.CHEST,Settings.Kind.Containers,false,false,false,0,column,0);
        two.add(BlockPos.ORIGIN.up(32),Blocks.HOPPER,Settings.Kind.Machinery,false,false,false,0,column,0);
        check(Finder.bases(Map.of(BlockPos.ORIGIN,one,BlockPos.ORIGIN.up(32),two),column).size()==1);
        check(Finder.bases(Map.of(BlockPos.ORIGIN,one,BlockPos.ORIGIN.east(16),two),column).isEmpty());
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
        // A file from before version 5 keeps its choices and gets the newer clue kinds switched on.
        var wanted=EnumSet.of(Settings.Kind.Lights);
        wanted.addAll(Settings.SINCE_5);
        check(tolerant.filters.equals(wanted));
        Files.writeString(messy,"{\"version\":5,\"filters\":[\"Lights\"]}");
        check(Settings.read(messy).filters.equals(EnumSet.of(Settings.Kind.Lights)));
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
        // AutoBuild matching: neighbour-driven shapes are ignored, placement-controlled properties are not.
        var builder=new AutoBuild();
        var fence=Blocks.OAK_FENCE.getDefaultState();
        check(builder.matches(fence.with(net.minecraft.state.property.Properties.NORTH,true),fence));
        var stairs=Blocks.OAK_STAIRS.getDefaultState();
        check(!builder.matches(stairs.with(net.minecraft.state.property.Properties.HORIZONTAL_FACING,Direction.EAST),
            stairs.with(net.minecraft.state.property.Properties.HORIZONTAL_FACING,Direction.WEST)));
        check(builder.matches(stairs.with(net.minecraft.state.property.Properties.STAIR_SHAPE,net.minecraft.block.enums.StairShape.OUTER_LEFT),stairs));
        check(!builder.matches(Blocks.STONE.getDefaultState(),Blocks.DIRT.getDefaultState()));
        check(!builder.matches(Blocks.WATER.getDefaultState().with(net.minecraft.block.FluidBlock.LEVEL,3),Blocks.WATER.getDefaultState()));
        check(AutoBuild.dependent(Blocks.OAK_DOOR.getDefaultState().with(net.minecraft.state.property.Properties.DOUBLE_BLOCK_HALF,net.minecraft.block.enums.DoubleBlockHalf.UPPER)));
        check(!AutoBuild.dependent(Blocks.OAK_DOOR.getDefaultState()));
        check(AutoBuild.interactive(Blocks.CHEST.getDefaultState()) && !AutoBuild.interactive(Blocks.STONE.getDefaultState()));
        // Serpentine order: odd rows run backwards along X.
        var rows=new NbtCompound();
        rows.putInt("Version",2); rows.putShort("Width",(short)2); rows.putShort("Height",(short)1); rows.putShort("Length",(short)2);
        var rowPalette=new NbtCompound(); rowPalette.putInt("minecraft:stone",0); rows.put("Palette",rowPalette);
        rows.putByteArray("BlockData",new byte[]{0,0,0,0});
        var rowFile=dir.resolve("rows.schem");
        NbtIo.writeCompressed(rows,rowFile);
        var snake=Plan.load(rowFile,BlockPos.ORIGIN).cells();
        check(snake.get(0).pos().equals(new BlockPos(0,0,0)) && snake.get(1).pos().equals(new BlockPos(1,0,0)) &&
              snake.get(2).pos().equals(new BlockPos(1,0,1)) && snake.get(3).pos().equals(new BlockPos(0,0,1)));
        // New settings load and clamp.
        Files.writeString(messy,"{\"buildSpeed\":99,\"autoWalk\":false}");
        var speedy=Settings.read(messy);
        check(speedy.buildSpeed==8 && !speedy.autoWalk && speedy.strictAim);
        // Pathfinding: a stone floor with a wall across it. The route must go around the wall's open end.
        var blocks2=new HashMap<BlockPos,net.minecraft.block.BlockState>();
        for (int x=-2;x<=14;x++) for (int z=-6;z<=6;z++) blocks2.put(new BlockPos(x,0,z),Blocks.STONE.getDefaultState());
        for (int z=-6;z<=3;z++) for (int y=1;y<=3;y++) blocks2.put(new BlockPos(5,y,z),Blocks.STONE.getDefaultState());
        blocks2.put(new BlockPos(2,1,5),Blocks.FIRE.getDefaultState());
        var view2=new net.minecraft.world.BlockView() {
            @Override public net.minecraft.block.entity.BlockEntity getBlockEntity(BlockPos p) { return null; }
            @Override public net.minecraft.block.BlockState getBlockState(BlockPos p) { return blocks2.getOrDefault(p,Blocks.AIR.getDefaultState()); }
            @Override public net.minecraft.fluid.FluidState getFluidState(BlockPos p) { return getBlockState(p).getFluidState(); }
            @Override public int getHeight() { return 64; }
            @Override public int getBottomY() { return 0; }
        };
        // Routes: round the wall and not through fire; through the wall only with something to mine it with.
        var start=new RouteSearch.Step(new BlockPos(0,1,0),1,RouteSearch.Kind.WALK);
        var beyond=new BlockPos(10,1,0);
        var plain=new RouteSearch.Options(true,true,false,3,0);
        var round=new RouteSearch(view2,start,RouteSearch.at(view2,beyond,plain),plain,Set.of(),6000);
        while (!round.advance(500));
        check(round.complete() && round.route().getLast().pos().equals(beyond));
        check(round.route().stream().noneMatch(s->s.pos().getX()==5 && s.pos().getZ()<=3 || s.pos().equals(new BlockPos(2,1,5))));
        var digging=new RouteSearch.Options(true,true,false,3,0,(p,s)->s.isOf(Blocks.STONE) ? .5 : Double.POSITIVE_INFINITY,null,false);
        var through=new RouteSearch(view2,start,RouteSearch.at(view2,beyond,digging),digging,Set.of(),6000);
        while (!through.advance(500));
        check(through.complete() && through.route().stream().anyMatch(s->s.kind()==RouteSearch.Kind.MINE));
        // Nothing next to a liquid is mined, and a goal may ask for more than a place, such as a better end further on.
        blocks2.put(new BlockPos(5,3,0),Blocks.LAVA.getDefaultState());
        check(!RouteSearch.valid(view2,new RouteSearch.Step(new BlockPos(4,1,0),1,RouteSearch.Kind.WALK),new RouteSearch.Step(new BlockPos(5,1,0),1,RouteSearch.Kind.MINE),digging));
        blocks2.put(new BlockPos(5,3,0),Blocks.STONE.getDefaultState());
        var picky=new RouteSearch(view2,start,new RouteSearch.Goal() {
            @Override public double distance(BlockPos p) { return 0; }
            @Override public double finish(RouteSearch.Step s) { return s.pos().equals(start.pos()) ? 5 : s.pos().getX()==2 && s.pos().getZ()==0 ? 0 : Double.NaN; }
        },plain,Set.of(),6000);
        while (!picky.advance(500));
        check(picky.route().getLast().pos().equals(new BlockPos(2,1,0)));
        // On the low half of a stair you are on that stair, not in mid air.
        blocks2.put(new BlockPos(8,1,0),Blocks.OAK_STAIRS.getDefaultState());
        var onStair=Navigator.locate(view2,new Vec3d(8.5,1.5,.8),plain);
        check(onStair!=null && onStair.pos().equals(new BlockPos(8,2,0)));
        blocks2.remove(new BlockPos(8,1,0));
        // A wary walker keeps a block away from lava, and will not open a block with lava two from it.
        var wary=new RouteSearch.Options(true,true,false,3,0,null,null,false,true);
        blocks2.put(new BlockPos(2,0,0),Blocks.LAVA.getDefaultState());
        var around=new RouteSearch(view2,start,RouteSearch.at(view2,beyond,wary),wary,Set.of(),6000);
        while (!around.advance(500));
        check(RouteSearch.lavaBeside(view2,new BlockPos(2,1,0)));
        check(around.complete() && around.route().stream().skip(1).noneMatch(s->RouteSearch.lavaBeside(view2,s.pos())));
        blocks2.put(new BlockPos(2,0,0),Blocks.STONE.getDefaultState());
        blocks2.put(new BlockPos(7,1,0),Blocks.LAVA.getDefaultState());
        var wall=new RouteSearch.Step(new BlockPos(4,1,0),1,RouteSearch.Kind.WALK);
        var into=new RouteSearch.Step(new BlockPos(5,1,0),1,RouteSearch.Kind.MINE);
        check(RouteSearch.valid(view2,wall,into,digging));
        check(!RouteSearch.valid(view2,wall,into,new RouteSearch.Options(true,true,false,3,0,digging.miner(),null,false,true)));
        blocks2.remove(new BlockPos(7,1,0));
        check(BaseHunt.depth(-55,true)==-50 && BaseHunt.depth(-55,false)==-55 && BaseHunt.depth(-20,true)==-20);
        // Leads: signals close together add up, crossing bearings give a place, going there settles it, and they are kept.
        var leads=new Leads(dir.resolve("leads"));
        leads.in("server:test");
        leads.point("over",1000,0,5,"Wither spawned");
        leads.point("over",1040,0,1,"Lightning");
        check(leads.all().size()==1 && leads.all().getFirst().score==6 && leads.best("nether",0,0)==null);
        leads.heard("over",0,0,0,1,"Thunder");
        leads.heard("over",500,500,90,1,"Thunder");
        check(leads.all().stream().anyMatch(l->l.why.equals("Two bearings cross") && Math.hypot(l.x,l.z-500)<1));
        var kept=new Leads(dir.resolve("leads"));
        kept.in("server:test");
        check(kept.all().size()==leads.all().size() && kept.best("over",0,0).score==6);
        kept.visit("over",1010,0);
        check(kept.all().stream().noneMatch(l->l.score==6));
        // Zoom and Freelook are switched on once for older files, and a later "off" is respected.
        Files.writeString(dir.resolve("hold.json"),"{\"zoom\":false}");
        var older=Settings.read(dir.resolve("hold.json"));
        older.holdDefaults();
        check(older.zoom && older.freelook);
        older.zoom=false;
        older.save(dir.resolve("hold.json"));
        older=Settings.read(dir.resolve("hold.json"));
        older.holdDefaults();
        check(!older.zoom && older.freelook);
        // Flying never passes through the wall.
        var air=new RouteSearch.Options(true,true,false,3,0,null,null,true);
        var over=new RouteSearch(view2,Navigator.locate(view2,new Vec3d(.5,1,.5),air),RouteSearch.at(view2,beyond,air),air,Set.of(),20000);
        while (!over.advance(500));
        check(over.complete() && over.route().stream().allMatch(s->s.kind()==RouteSearch.Kind.FLY && !blocks2.containsKey(s.pos()) && !blocks2.containsKey(s.pos().up())));
        structureChecks();
        packetChecks();
        // AutoBuild: restocking uses empty slots, then the oldest material, and leaves tools alone.
        boolean[] none=new boolean[9], mats=new boolean[9], oneEmpty=new boolean[9];
        long[] used=new long[9];
        mats[2]=mats[5]=true; used[2]=50; used[5]=20; oneEmpty[7]=true;
        check(AutoBuild.swapTarget(oneEmpty,mats,used)==7 && AutoBuild.swapTarget(none,mats,used)==5);
        check(AutoBuild.swapTarget(none,none,used)==8);
        // Aim choice: the short way around counts, and keeping the held item wins a near tie.
        check(AutoBuild.aimCost(170,0,-170,0,true)==20 && AutoBuild.aimCost(0,0,5,0,false)>AutoBuild.aimCost(0,0,10,0,true));
        // Walking: keys for straight, right, back and forward-left.
        check(AutoBuild.keys(0)==9 && AutoBuild.keys(90)==4 && AutoBuild.keys(180)==1 && AutoBuild.keys(-45)==10 && AutoBuild.keys(315)==10);
        // Launch: everything off, cards folded, settings kept.
        var fresh=new Settings();
        fresh.bases=fresh.autoTotem=true; fresh.range=96; fresh.menuOpen.addAll(List.of("panel:PvP","Flair"));
        fresh.launch();
        check(fresh.enabled().isEmpty() && !fresh.autoTotem && fresh.range==96 && fresh.menuOpen.isEmpty());
        // Presets: every switch and its setup comes back; personal things stay yours.
        var presetDir=dir.resolve("presets");
        var setup=new Settings();
        setup.allOff();
        setup.bases=setup.halo=setup.autoCrystal=true; setup.range=40; setup.seed="secret"; setup.lastFolder="C:/private"; setup.menuSpots.put("PvP",new int[]{1,2});
        Presets.save(presetDir,"My setup",setup);
        Presets.save(presetDir,"con",new Settings());
        check(Presets.list(presetDir).equals(List.of("con","My setup")));
        String stored=Files.readString(presetDir.resolve("preset-My setup.json"));
        check(!stored.contains("secret") && !stored.contains("private"));
        var using=new Settings();
        using.allOff();
        using.structures=true; using.seed="42"; using.menuSpots.put("Configs",new int[]{50,60}); using.menuOpen.add("panel:Configs"); using.menuPinned.add("Flair");
        Presets.load(presetDir,"My setup",using);
        check(using.enabled().containsAll(List.of("Base Finder","Flair")) && using.range==40 && !using.structures && using.autoCrystal);
        check(using.seed.equals("42") && using.menuSpots.keySet().equals(Set.of("Configs")) && using.menuOpen.contains("panel:Configs") && using.menuPinned.contains("Flair"));
        check(!Presets.valid("../x") && !Presets.valid("") && !Presets.valid(" a") && !Presets.valid("a".repeat(25)) && Presets.valid("PvE-1"));
        Files.writeString(presetDir.resolve("preset-bad.json"),"nope");
        try { Presets.load(presetDir,"bad",using); throw new AssertionError("damaged preset loaded"); }
        catch (java.io.IOException refused) { check(using.range==40); }
        Presets.delete(presetDir,"bad");
        Presets.delete(presetDir,"con");
        // Waypoints: files per world, damaged ones set aside, sorting and range.
        var wayDir=presetDir.resolve("ways");
        var ways=new Waypoints(wayDir);
        check(ways.add("x",new net.minecraft.util.math.BlockPos(0,0,0),"a:b").startsWith("Join") && ways.points().isEmpty());
        ways.load("server:play.example");
        ways.add("  Home §cbase  ",new net.minecraft.util.math.BlockPos(100,64,-20),"minecraft:overworld");
        ways.add(null,new net.minecraft.util.math.BlockPos(5,70,5),"minecraft:overworld");
        ways.add("",new net.minecraft.util.math.BlockPos(1,50,1),"minecraft:the_nether");
        check(ways.points().get(0).name.equals("Home cbase") && ways.points().get(1).name.equals("Waypoint 1") && ways.points().get(2).name.equals("Waypoint 2"));
        ways.points().get(0).color=0xff112233;
        var origin=new net.minecraft.util.math.BlockPos(0,64,0);
        check(ways.sorted(origin,"minecraft:overworld").stream().map(p->p.name).toList().equals(List.of("Waypoint 1","Home cbase","Waypoint 2")));
        check(ways.near(origin,"minecraft:overworld",0).size()==2 && ways.near(origin,"minecraft:overworld",50).size()==1 && ways.near(origin,"minecraft:the_nether",0).size()==1);
        ways.close();
        check(ways.points().isEmpty());
        ways.load("server:other");
        check(ways.points().isEmpty());
        ways.close();
        ways.load("server:play.example");
        check(ways.points().size()==3 && ways.points().get(0).color==0xff112233 && ways.points().get(0).x==100 && ways.points().get(2).dim.equals("minecraft:the_nether"));
        ways.points().get(1).shown=false;
        check(ways.near(origin,"minecraft:overworld",0).size()==1);
        while (ways.points().size()<Waypoints.MAX_COUNT) ways.add(null,origin,"minecraft:overworld");
        check(ways.add(null,origin,"minecraft:overworld").startsWith("Delete") && ways.points().size()==Waypoints.MAX_COUNT);
        ways.close();
        var wayFile=wayDir.resolve(Waypoints.fileName("server:play.example"));
        Files.writeString(wayFile,"{\"points\":[{\"name\":\"ok\",\"x\":1,\"y\":2,\"z\":3,\"dim\":\"a:b\"},{\"name\":5},{\"name\":\"far\",\"x\":99999999999,\"y\":2,\"z\":3,\"dim\":\"a:b\"}]}");
        ways.load("server:play.example");
        check(ways.points().size()==1 && ways.points().get(0).shown);
        Files.writeString(wayFile,"not json at all");
        ways.load("server:play.example");
        try (var all=Files.list(wayDir)) { check(ways.points().isEmpty() && all.anyMatch(f->f.getFileName().toString().contains(".damaged-"))); }
        check(!Waypoints.fileName("world:../../evil").contains("/") && !Waypoints.fileName("world:é").equals(Waypoints.fileName("world:è")));
        check(Waypoints.length(12.4).equals("12 m") && Waypoints.length(1234).equals("1.2 km") && Waypoints.clean(" \n ")==null);
        check(Presets.list(presetDir).equals(List.of("My setup")));
        // Auto Eat: fills up without waste, and only when it is time.
        check(AutoEat.value(5,6,6)>AutoEat.value(8,12.8f,6) && AutoEat.value(8,12.8f,10)>AutoEat.value(5,6,10));
        var upkeep=new Settings();
        check(AutoEat.hungry(14,20,20,upkeep) && !AutoEat.hungry(15,20,20,upkeep) && AutoEat.hungry(16,10,20,upkeep) && !AutoEat.hungry(18,10,20,upkeep));
        upkeep.eatHurt=false;
        check(!AutoEat.hungry(16,10,20,upkeep));
        upkeep.allOff();
        upkeep.autoEat=upkeep.toolSaver=true; upkeep.eatAt=7; upkeep.toolMin=33; upkeep.queueRepeat=true;
        upkeep.save(dir.resolve("upkeep.json"));
        var upkeepBack=Settings.read(dir.resolve("upkeep.json"));
        check(upkeepBack.autoEat && upkeepBack.toolSaver && !upkeepBack.autoTool && upkeepBack.eatAt==7 && upkeepBack.toolMin==33 && upkeepBack.queueRepeat && !upkeepBack.eatHurt);
        check(upkeepBack.enabled().equals(List.of("Auto Eat","Tool Saver")));
        upkeepBack.launch();
        check(upkeepBack.enabled().isEmpty() && upkeepBack.eatAt==7);
        // Task Queue, with pretend work: order, trouble, going on, skipping, editing and repeating.
        var log=new ArrayList<String>();
        var answer=new TaskQueue.Result[]{TaskQueue.Result.DONE};
        var refuse=new String[1];
        var queue=new TaskQueue(new TaskQueue.Worker() {
            public String start(TaskQueue.Step s,boolean again) { log.add((again ? "again " : "start ")+s.label()); return refuse[0]; }
            public TaskQueue.Result look(TaskQueue.Step s) { return answer[0]; }
            public String why(TaskQueue.Step s) { return "stuck"; }
            public void halt(TaskQueue.Step s) { log.add("halt "+s.label()); }
            public void open() { log.add("open"); }
            public void close() { log.add("close"); }
        });
        java.util.function.IntConsumer run=n->{ for (int i=0;i<n;i++) queue.tick(false); };
        queue.start();
        check(!queue.running() && queue.status().startsWith("Add a step"));
        for (var name:List.of("a","b","c")) queue.add(new TaskQueue.Step(TaskQueue.Kind.WAIT,name,"",null,null,1));
        queue.up(2);
        check(queue.steps().stream().map(TaskQueue.Step::label).toList().equals(List.of("a","c","b")));
        queue.start(); run.accept(100);
        check(queue.state()==TaskQueue.State.DONE && log.equals(List.of("open","start a","start c","start b","close")));
        log.clear(); answer[0]=TaskQueue.Result.GOING;
        queue.start(); run.accept(50);
        check(queue.running() && queue.at()==0 && queue.fixed(0));
        queue.remove(0); queue.up(1);
        check(queue.steps().size()==3 && queue.steps().getFirst().label().equals("a"));
        answer[0]=TaskQueue.Result.STOPPED; run.accept(1);
        check(queue.state()==TaskQueue.State.PAUSED && queue.status().equals("stuck"));
        run.accept(50);
        check(log.equals(List.of("open","start a")));
        answer[0]=TaskQueue.Result.GOING; queue.start();
        check(queue.running() && log.getLast().equals("again a"));
        queue.pause("Paused");
        check(log.getLast().equals("halt a") && queue.status().equals("Paused"));
        queue.skip(false); run.accept(12);
        check(queue.running() && queue.at()==1 && log.getLast().equals("start c"));
        queue.remove(0);
        check(queue.at()==0 && queue.current().label().equals("c") && queue.steps().size()==2);
        queue.stop("Stopped");
        check(queue.state()==TaskQueue.State.IDLE && log.getLast().equals("close") && log.contains("halt c"));
        refuse[0]="no way"; queue.start(); run.accept(5);
        check(queue.state()==TaskQueue.State.PAUSED && queue.status().equals("no way"));
        refuse[0]=null; answer[0]=TaskQueue.Result.DONE; queue.start();
        for (int i=0;i<600;i++) queue.tick(true);
        check(queue.running() && queue.rounds()>3);
        queue.world("one"); queue.world(null); queue.world("one");
        check(queue.steps().size()==2);
        queue.world("two");
        check(queue.steps().isEmpty() && queue.state()==TaskQueue.State.IDLE);
        // Path Finder: coordinates as people copy them.
        check(Navigator.parse("100 64 -200").equals(new BlockPos(100,64,-200)) && Navigator.parse("XYZ: 1.5 / 70.00000 / -3.2").equals(new BlockPos(1,70,-4)));
        check(Navigator.parse("12, -40").equals(new BlockPos(12,RouteSearch.ANY_Y,-40)) && Navigator.parse("hello")==null && Navigator.parse("1 2 3 4")==null);
        check(Navigator.across(new Vec3d(1,0,2),new Vec3d(0,0,0),new Vec3d(4,0,0))==2);
        // Path Finder by elytra: only far trips, only with harmless rockets, and never sinking into fall damage.
        var flySettings=new Settings();
        check(flySettings.navElytra && flySettings.navElytraFrom==300 && Elytra.worth(300,300) && Elytra.worth(450,300) && !Elytra.worth(250,300));
        check(Elytra.plainRocket(new net.minecraft.item.ItemStack(net.minecraft.item.Items.FIREWORK_ROCKET)) &&
            !Elytra.plainRocket(new net.minecraft.item.ItemStack(net.minecraft.item.Items.FIREWORK_STAR)));
        var starred=new net.minecraft.item.ItemStack(net.minecraft.item.Items.FIREWORK_ROCKET);
        starred.set(net.minecraft.component.DataComponentTypes.FIREWORKS,new net.minecraft.component.type.FireworksComponent(1,
            List.of(new net.minecraft.component.type.FireworkExplosionComponent(net.minecraft.component.type.FireworkExplosionComponent.Type.SMALL_BALL,
                it.unimi.dsi.fastutil.ints.IntList.of(0xff0000),it.unimi.dsi.fastutil.ints.IntList.of(),false,false))));
        check(!Elytra.plainRocket(starred));
        var elytra=new net.minecraft.item.ItemStack(net.minecraft.item.Items.ELYTRA);
        check(Elytra.wearable(elytra,40) && !Elytra.wearable(new net.minecraft.item.ItemStack(net.minecraft.item.Items.DIAMOND_CHESTPLATE),1));
        elytra.setDamage(elytra.getMaxDamage()-12);
        check(Elytra.wearable(elytra,1) && !Elytra.wearable(elytra,60));
        // Far below the cruise height: nose up. Far above while gliding: nose down, but slower than the fall-damage limit.
        check(Elytra.pitch(40,1.6,true)<-20 && Elytra.pitch(-40,1.2,false)>0 && Elytra.pitch(0,1.2,false)==0);
        for (double speed:new double[]{.6,1,1.6,2.4}) check(Math.sin(Math.toRadians(Elytra.pitch(-200,speed,false)))*Math.max(.6,speed)<=Elytra.SAFE_SINK+1e-6);
        // A stall noses down to keep flying.
        check(Elytra.pitch(10,.3,false)>=12);
        // Coming down begins earlier when higher or faster, and always leaves room to brake.
        check(Elytra.settleRoom(40,1.7)>Elytra.settleRoom(10,1.7) && Elytra.settleRoom(40,2.4)>Elytra.settleRoom(40,1.7) && Elytra.settleRoom(0,1.7)>=45);
        // Setting down: still fast, the nose comes up to brake; slow, sinking too fast brings it toward level and too
        // slowly raises it; never past the limits.
        check(Elytra.settleStep(-25,1.5,-.1,-5)<-25 && Elytra.settleStep(-40,1.5,-.1,-5)==-40);
        check(Elytra.settleStep(-25,.4,-.6,-5)>-25 && Elytra.settleStep(-25,.4,-.1,-5)<-25 && Elytra.settleStep(5,.4,-.9,-5)==5);
        check(Elytra.MUSH_SINK<Elytra.SAFE_SINK);
        // Auto Dig: corners in any order, both included, with sane limits.
        var area=new Settings();
        check(AutoDig.problem(area)!=null && area.digCorner(null,true).startsWith("Look"));
        area.digCorner(new BlockPos(5,10,-3),true); area.digCorner(new BlockPos(1,12,2),false);
        check(AutoDig.size(area).equals("5 × 3 × 6") && AutoDig.problem(area)==null);
        area.save(dir.resolve("dig.json"));
        var areaBack=Settings.read(dir.resolve("dig.json"));
        check(AutoDig.area(areaBack).equals(AutoDig.area(area)));
        area.digCorner(new BlockPos(5000,12,2),false);
        check(AutoDig.problem(area).startsWith("Too big"));
        // Menu: layout survives a save, open panels don't, and bad values fall back.
        var menu=new Settings();
        menu.menuAccent=Settings.Accent.MINT; menu.menuCompact=false;
        menu.menuPinned.add("Flair"); menu.menuOpen.add("panel:PvP"); menu.menuSpots.put("PvP",new int[]{1200,3400});
        menu.save(dir.resolve("menu.json"));
        var menuBack=Settings.read(dir.resolve("menu.json"));
        check(menuBack.menuAccent==Settings.Accent.MINT && !menuBack.menuCompact && menuBack.menuPinned.equals(Set.of("Flair")) && menuBack.menuOpen.isEmpty());
        check(Arrays.equals(menuBack.menuSpots.get("PvP"),new int[]{1200,3400}) && menuBack.menuSpots.size()==1);
        var menuCopy=new Settings();
        menuCopy.copyFrom(menuBack);
        menuCopy.menuSpots.get("PvP")[0]=9;
        check(menuBack.menuSpots.get("PvP")[0]==1200);
        Files.writeString(dir.resolve("menu.json"),"{\"menuTab\":\"PvP\",\"menuFolded\":[\"x\"],\"menuPinned\":\"x\",\"range\":40,\"menuSpots\":{\"PvP\":[99999,-5],\"Nope\":[1,2],\"Visuals\":\"x\",\"Configs\":[1]}}");
        menuBack=Settings.read(dir.resolve("menu.json"));
        check(menuBack.menuPinned.isEmpty() && menuBack.range==40 && menuBack.menuSpots.keySet().equals(Set.of("PvP")) && Arrays.equals(menuBack.menuSpots.get("PvP"),new int[]{10000,0}));
        check(Settings.PANELS.contains(Settings.panelOf("Something new")) && Settings.panelOf("Waypoints").equals("Finders"));
        check(Arrays.equals(ToolScreen.share(new int[]{22,300,90},200,22),new int[]{22,89,89}) && Arrays.equals(ToolScreen.share(new int[]{22,60},200,22),new int[]{22,60}));
        // Flair: settings survive a save, and the color and fade helpers stay in range.
        var flair=new Settings();
        flair.trail=false; flair.rainbow=true; flair.flairColor=0xff123456;
        flair.save(dir.resolve("flair.json"));
        var flairBack=Settings.read(dir.resolve("flair.json"));
        check(!flairBack.trail && flairBack.halo && flairBack.rainbow && flairBack.flairColor==0xff123456);
        check(Flair.color(flairBack,3,.2)>>>24==255 && Flair.color(flairBack,0,0)!=Flair.color(flairBack,4,0));
        check(Flair.fade(0,1)==1 && Flair.fade(2,1)==0);
        visualChecks(dir);
        moduleChecks(dir);
        System.out.println(passed+" field checks passed");
    }

    /** The visual packs: their settings, the frame budget and the small sums behind them. */
    static void visualChecks(Path dir) throws Exception {
        var on=new Settings();
        on.allOff();
        check(on.enabled().isEmpty());
        on.elytraFx=on.hitFx=on.crystalFx=on.ambience=on.blockGlide=on.crosshair=on.zoom=on.pulse=true;
        var names=List.of("Elytra FX","Hit FX","Crystal FX","Ambience","Block Highlight","Crosshair","Zoom","Low Health");
        check(on.enabled().equals(names));
        for (var name:names) check(Settings.panelOf(name).equals("Visuals"));
        on.weather=3; on.killStyle=2; on.crystalSize=150; on.crystalSpin=0; on.crossStyle=2; on.zoomLevel=7; on.fxQuality=1; on.fxGuard=0; on.skyColor=0xff123456; on.tips=false; on.workHealth=9; on.toolPrefer=3;
        on.save(dir.resolve("visuals.json"));
        var back=Settings.read(dir.resolve("visuals.json"));
        check(back.enabled().equals(names) && back.weather==3 && back.killStyle==2 && back.crystalSize==150 && back.crystalSpin==0 && back.crossStyle==2 && back.zoomLevel==7);
        check(back.fxQuality==1 && back.fxGuard==0 && back.skyColor==0xff123456 && !back.tips && back.speedLines && back.workHealth==9 && back.toolPrefer==3);
        back.launch();
        check(back.enabled().equals(List.of("Zoom")) && back.weather==3 && back.zoomLevel==7);
        // A config brings every switch back, PvP ones included.
        var switches=List.of("breaker","hitSelect","targetHud","refill","trigger","aim","tap","autoCrystal","autoTotem","anchorMacro","fastExp","playerDetector","zoom","freelook");
        var chosen=new Settings();
        for (var key:switches) Settings.class.getDeclaredField(key).setBoolean(chosen,true);
        Presets.save(dir.resolve("switches"),"All",chosen);
        var restored=new Settings();
        Presets.load(dir.resolve("switches"),"All",restored);
        for (var key:switches) { if (!Settings.class.getDeclaredField(key).getBoolean(restored)) System.out.println("NOT RESTORED "+key); }
        for (var key:switches) check(Settings.class.getDeclaredField(key).getBoolean(restored));
        Files.writeString(dir.resolve("visuals.json"),"{\"weather\":99,\"crystalSize\":9999,\"zoomLevel\":-4,\"fxQuality\":7,\"killStyle\":\"x\"}");
        back=Settings.read(dir.resolve("visuals.json"));
        check(back.weather==4 && back.crystalSize==200 && back.zoomLevel==2 && back.fxQuality==2 && back.killStyle==0);
        var wings=new Settings();
        wings.allOff(); wings.wings=true;
        check(wings.enabled().equals(List.of("Flair")));
        // The guard thins out quickly, comes back slowly, never quite to nothing, and stays out of the way when off.
        check(Fx.guard(1,30,45,.1f)<1 && Fx.guard(.1f,5,45,1)==.1f && Fx.guard(.5f,60,45,.1f)>.5f && Fx.guard(.5f,47,45,.1f)==.5f && Fx.guard(.3f,5,0,.1f)==1);
        check(1-Fx.guard(1,30,45,.1f)>Fx.guard(.5f,60,45,.1f)-.5f && Fx.guard(1,500,45,1)==1);
        check(Fx.share(0)<Fx.share(1) && Fx.share(1)<Fx.share(2) && Fx.share(2)==1);
        // A wider view needs a wider cone.
        check(Fx.cone(110,1.8)<Fx.cone(70,1.8) && Fx.cone(70,2.4)<Fx.cone(70,1.3));
        for (double v:new double[]{-31,-26,-.01,0,12,26,990.5}) check(Fx.wrap(v,26)>=0 && Fx.wrap(v,26)<=26);
        check(Fx.night(6000)==0 && Fx.night(18000)==1 && Fx.night(18000+24000*7)==1 && Fx.night(13200)>0 && Fx.night(13200)<1);
        check(Fx.danger(20,8)==0 && Fx.danger(0,8)==0 && Fx.danger(8,8)>0 && Fx.danger(1,8)>Fx.danger(6,8) && Fx.danger(1,8)<=1);
        check(Fx.amount(4).equals("4") && Fx.amount(3.5f).equals("3.5") && Fx.amount(12.4f).equals("12"));
        check(Fx.level(4,1)==4 && Fx.level(4,.01f)==1.5f && Fx.level(10,15)==30);
    }
    /** What the other modules learned. */
    static void moduleChecks(Path dir) throws Exception {
        // Block ESP: touching blocks share one outline.
        BlockEsp.Same alone=(x,y,z)->false, pair=(x,y,z)->x==1 && y==0 && z==0;
        check(Integer.bitCount(BlockEsp.edges(0,0,0,alone))==12 && Integer.bitCount(BlockEsp.faces(0,0,0,alone))==6);
        check(Integer.bitCount(BlockEsp.edges(0,0,0,pair))==8 && Integer.bitCount(BlockEsp.faces(0,0,0,pair))==5);
        check(BlockEsp.edges(0,0,0,(x,y,z)->true)==0 && BlockEsp.faces(0,0,0,(x,y,z)->true)==0);
        check(BlockEsp.oreColor("minecraft:diamond_ore",1)!=BlockEsp.oreColor("minecraft:gold_ore",1) && BlockEsp.oreColor("minecraft:oak_planks",0xff010203)==0xff010203);
        // Waypoints: the other dimension's places, and the last death only once.
        check(Waypoints.linked(new BlockPos(800,64,-81),"minecraft:overworld","minecraft:the_nether").equals(new BlockPos(100,64,-11)));
        check(Waypoints.linked(new BlockPos(100,64,-10),"minecraft:the_nether","minecraft:overworld").equals(new BlockPos(800,64,-80)) && Waypoints.linked(BlockPos.ORIGIN,"minecraft:the_end","minecraft:overworld")==null);
        var ways=new Waypoints(dir.resolve("linked"));
        ways.load("server:linked");
        ways.add("Farm",new BlockPos(800,64,-80),"minecraft:overworld");
        ways.add("Roof",new BlockPos(5,64,5),"minecraft:the_nether");
        var s=new Settings();
        s.wayRange=0; s.wayLink=false;
        check(ways.drawn(BlockPos.ORIGIN,"minecraft:the_nether",s).size()==1);
        s.wayLink=true;
        var drawn=ways.drawn(BlockPos.ORIGIN,"minecraft:the_nether",s);
        check(drawn.size()==2 && drawn.getLast().pos().equals(new BlockPos(100,64,-10)) && drawn.getLast().name.startsWith("Farm"));
        check(ways.drawn(BlockPos.ORIGIN,"minecraft:the_nether",s)==drawn && ways.points().size()==2);
        ways.points().getFirst().shown=false; ways.changed();
        check(ways.drawn(BlockPos.ORIGIN,"minecraft:the_nether",s).size()==1);
        ways.died(new BlockPos(1,2,3),"minecraft:overworld"); ways.died(new BlockPos(9,8,7),"minecraft:overworld");
        check(ways.points().stream().filter(p->p.name.equals(Waypoints.DEATH)).map(Waypoints.Point::pos).toList().equals(List.of(new BlockPos(9,8,7))));
        check(ways.has(new BlockPos(12,8,7),"minecraft:overworld",4) && !ways.has(new BlockPos(12,8,7),"minecraft:the_nether",4));
        ways.close();
        // New finds are told once, also when their middle shifts a little.
        var scout=new Scout();
        check(scout.fresh("base",new BlockPos(0,60,0),48) && !scout.fresh("base",new BlockPos(30,60,10),48) && scout.fresh("base",new BlockPos(200,60,0),48) && scout.fresh("geode",new BlockPos(0,60,0),48));
        // Tools and working speed.
        check(ToolCare.wish("diamond_ore",1)==1 && ToolCare.wish("glass",1)==2 && ToolCare.wish("stone",1)==0 && ToolCare.wish("stone",2)==2 && ToolCare.wish("stone",3)==1 && ToolCare.wish("diamond_ore",0)==0);
        check(ToolCare.failing(20,363) && !ToolCare.failing(200,363) && !ToolCare.failing(0,0));
        check(Navigator.speed(8,5)==34 && Navigator.speed(8,0)==8 && Navigator.speed(1,5)==1);
        check(Navigator.eta(100,5).equals(" · "+AutoBuild.clock(20)) && Navigator.eta(100,0).isEmpty() && Navigator.eta(-1,5).isEmpty());
        check(AutoDig.eta(100,50,1000)==100 && AutoDig.eta(100,3,1000)==-1 && AutoDig.eta(0,50,1000)==-1);
        check(!AutoBuild.hurt(5,18,14) && AutoBuild.hurt(5,14,14) && !AutoBuild.hurt(0,2,14) && AutoBuild.hurt(5,20,20));
        s.eatRescue=true; s.eatRescueAt=8;
        check(AutoEat.rescue(8,false,s) && !AutoEat.rescue(9,false,s) && !AutoEat.rescue(5,true,s) && !AutoEat.rescue(0,false,s));
        s.eatRescue=false;
        check(!AutoEat.rescue(2,false,s));
        check(FreeCamera.faster(12,true)==14 && FreeCamera.faster(1,false)==1 && FreeCamera.faster(50,true)==50 && FreeCamera.faster(2,true)==3);
        check(Hud.level(2).isEmpty() && Hud.level(20).endsWith("20 up") && Hud.level(-9).endsWith("9 down"));
        // The queue comes back with its world, and a damaged step doesn't cost the rest.
        var idle=new TaskQueue.Worker() {
            public String start(TaskQueue.Step step,boolean again) { return null; }
            public TaskQueue.Result look(TaskQueue.Step step) { return TaskQueue.Result.GOING; }
            public String why(TaskQueue.Step step) { return ""; }
            public void halt(TaskQueue.Step step) {}
            public void open() {}
            public void close() {}
        };
        var first=new TaskQueue(idle);
        first.folder=dir.resolve("queues");
        first.world("server:a");
        first.add(new TaskQueue.Step(TaskQueue.Kind.WAIT,"Wait 5 s","",null,null,5));
        first.add(new TaskQueue.Step(TaskQueue.Kind.DIG,"Dig","minecraft:overworld",new BlockPos(1,-60,3),new BlockPos(-4,-58,6),0));
        var second=new TaskQueue(idle);
        second.folder=first.folder;
        second.world("server:b");
        check(second.steps().isEmpty());
        second.world("server:a");
        check(second.steps().equals(first.steps()) && !second.running());
        second.clear();
        var third=new TaskQueue(idle);
        third.folder=first.folder;
        third.world("server:a");
        check(third.steps().isEmpty());
        String json=TaskQueue.write(first.steps());
        check(TaskQueue.parse("[{\"kind\":\"NOPE\"},7,"+json.substring(1)).equals(first.steps()));
    }

    static void packetChecks() {
        // Activity: a steady clock counts, a single burst doesn't.
        var steady=new ArrayList<Long>();
        for (long t=0;t<400;t+=20) steady.add(t);
        check(PacketClues.activityClues(steady,400)==3);
        check(PacketClues.activityClues(List.of(1L,2L,3L,4L,5L,6L,7L,8L),10)==0);
        check(PacketClues.activityClues(steady,400+PacketClues.ACTIVITY_WINDOW*2)==0);
        // Sounds: different machine sounds from one section, recent only.
        check(PacketClues.machineSound("block.piston.extend") && !PacketClues.machineSound("entity.cow.ambient"));
        check(PacketClues.soundClues(Map.of("block.chest.open",100L,"block.piston.extend",150L,"block.anvil.use",-5000L),200)==2);
        // Mobs: pets and names count; herds only when kept.
        check(PacketClues.mobClues(2,0,0,false)==2);
        check(PacketClues.mobClues(0,4,0,false)==0 && PacketClues.mobClues(0,4,0,true)==2);
        check(PacketClues.mobClues(0,12,0,false)==3 && PacketClues.mobClues(0,0,3,true)==1 && PacketClues.mobClues(0,0,3,false)==0);
        // Markers: signs, banners and heads; they add to the score.
        check(Finder.classify("oak_wall_sign")==Settings.Kind.Markers && Finder.classify("red_banner")==Settings.Kind.Markers &&
              Finder.classify("player_head")==Settings.Kind.Markers);
        var cfg=new Settings();
        cfg.bases=true;
        var e=new Finder.Evidence();
        e.add(BlockPos.ORIGIN,Blocks.OAK_SIGN,Settings.Kind.Markers,false,false,false,0,cfg,0);
        e.add(BlockPos.ORIGIN,Blocks.OBSERVER,Settings.Kind.Activity,true,false,false,0,cfg,0);
        e.add(BlockPos.ORIGIN,Blocks.NOTE_BLOCK,Settings.Kind.Sounds,true,false,false,0,cfg,0);
        check(e.score(Settings.Mode.CLASSIC)==7 && e.score(Settings.Mode.ACTIVE)==15);
        cfg.filters.remove(Settings.Kind.Sounds);
        var off=new Finder.Evidence();
        off.add(BlockPos.ORIGIN,Blocks.NOTE_BLOCK,Settings.Kind.Sounds,true,false,false,0,cfg,0);
        check(!off.hasClues());
    }

    static void structureChecks() throws Exception {
        var cfg=new Settings();
        cfg.bases=true;
        cfg.mode=Settings.Mode.CLASSIC;
        cfg.threshold=8;
        cfg.variety=2;
        // A base split across a section edge: each half scores 6, short of 8; together they make one result.
        var left=new Finder.Evidence();
        left.add(new BlockPos(15,64,3),Blocks.CHEST,Settings.Kind.Containers,false,false,false,0,cfg,0);
        left.add(new BlockPos(14,64,3),Blocks.FURNACE,Settings.Kind.Machinery,false,false,false,0,cfg,0);
        var right=new Finder.Evidence();
        right.add(new BlockPos(16,64,3),Blocks.CRAFTING_TABLE,Settings.Kind.Workstations,false,false,false,0,cfg,0);
        right.add(new BlockPos(17,64,3),Blocks.BARREL,Settings.Kind.Containers,false,false,false,0,cfg,0);
        check(left.base(cfg,1)==null && right.base(cfg,1)==null);
        var split=new HashMap<BlockPos,Finder.Evidence>();
        split.put(new BlockPos(0,64,0),left);
        split.put(new BlockPos(16,64,0),right);
        var joined=Finder.bases(split,cfg);
        check(joined.size()==1 && joined.getFirst().sections()==2 && joined.getFirst().score()==12);
        // Far apart sections stay separate and, being short, find nothing.
        var apart=new HashMap<BlockPos,Finder.Evidence>();
        apart.put(new BlockPos(0,64,0),left);
        apart.put(new BlockPos(64,64,0),right);
        check(Finder.bases(apart,cfg).isEmpty());
        // Clues with no kind (inside a known structure) don't count.
        var skipped=new Finder.Evidence();
        skipped.add(new BlockPos(1,1,1),Blocks.CHEST,null,false,false,false,0,cfg,0);
        check(!skipped.hasClues());

        // Seeds: numbers as typed, text hashed like the Create World screen.
        check(StructureDetector.parseSeed("123").getAsLong()==123);
        check(StructureDetector.parseSeed(" hello ").getAsLong()=="hello".hashCode());
        check(StructureDetector.parseSeed("  ").isEmpty());
        check(StructureDetector.family("village_desert").equals("village") && StructureDetector.family("monument").equals("ocean_monument"));
        // Placement: one start per region, inside the region's allowed area.
        for (var kind:StructureDetector.KINDS) {
            var starts=StructureDetector.starts(kind,42L,new ChunkPos(0,0),kind.spacing()*3);
            check(!starts.isEmpty() || kind.frequency()<1);
            for (var st:starts) {
                int ox=Math.floorMod(st.x,kind.spacing()), oz=Math.floorMod(st.z,kind.spacing());
                check(ox<kind.spacing()-kind.separation() && oz<kind.spacing()-kind.separation());
            }
        }
        var outposts=StructureDetector.KINDS.stream().filter(k->k.id().equals("pillager_outpost")).findFirst().orElseThrow();
        var villages=StructureDetector.KINDS.getFirst();
        int thin=StructureDetector.starts(outposts,7L,new ChunkPos(0,0),3200).size();
        int full=StructureDetector.starts(villages,7L,new ChunkPos(0,0),3200).size();
        check(thin>full/10 && thin<full*4/10);

        // The real test world: every structure start saved in its region files must be one the seed predicts.
        var save=Path.of("run","saves","New World");
        if (Files.isRegularFile(save.resolve("level.dat"))) {
            var level=NbtIo.readCompressed(save.resolve("level.dat"),NbtSizeTracker.ofUnlimitedBytes());
            var data=level.getCompoundOrEmpty("Data");
            long seed=data.getCompoundOrEmpty("WorldGenSettings").getLong("seed").orElseGet(()->data.getLong("RandomSeed").orElse(0L));
            int compared=0, matched=0;
            try (var files=Files.newDirectoryStream(save.resolve("region"),"*.mca")) {
                for (var file:files) for (var chunk:regionChunks(file)) {
                    var starts=chunk.getCompoundOrEmpty("structures").getCompoundOrEmpty("starts");
                    for (var key:starts.getKeys()) {
                        var start=starts.getCompoundOrEmpty(key);
                        if (start.getString("id").orElse("INVALID").equals("INVALID")) continue;
                        String path=Identifier.of(key).getPath();
                        var kind=StructureDetector.KINDS.stream()
                            .filter(k->StructureDetector.family(k.id()).equals(StructureDetector.family(path))).findFirst();
                        if (kind.isEmpty()) continue;
                        var at=new ChunkPos(start.getInt("ChunkX").orElse(0),start.getInt("ChunkZ").orElse(0));
                        compared++;
                        if (StructureDetector.starts(kind.get(),seed,at,0).contains(at)) matched++;
                        else System.out.println("Seed prediction missed "+path+" at chunk "+at);
                    }
                }
            }
            System.out.println("Test world: "+matched+" of "+compared+" saved structure starts predicted from the seed");
            check(compared==matched);
        }
    }
    /** Chunk NBT from an Anvil region file: a 4 KiB offset table, then length-prefixed, compressed chunks. */
    static List<NbtCompound> regionChunks(Path file) throws Exception {
        var out=new ArrayList<NbtCompound>();
        byte[] bytes=Files.readAllBytes(file);
        if (bytes.length<8192) return out;
        var buf=java.nio.ByteBuffer.wrap(bytes);
        for (int i=0;i<1024;i++) {
            int entry=buf.getInt(i*4);
            int offset=(entry>>>8)*4096;
            if (offset==0 || offset+5>bytes.length) continue;
            int length=buf.getInt(offset);
            int type=bytes[offset+4];
            if (length<=1 || offset+4+length>bytes.length) continue;
            java.io.InputStream in=new java.io.ByteArrayInputStream(bytes,offset+5,length-1);
            in=switch (type) {
                case 1 -> new java.util.zip.GZIPInputStream(in);
                case 2 -> new java.util.zip.InflaterInputStream(in);
                case 3 -> in;
                default -> null;
            };
            if (in==null) continue;
            try (var din=new java.io.DataInputStream(new java.io.BufferedInputStream(in))) {
                out.add(NbtIo.readCompound(din,NbtSizeTracker.ofUnlimitedBytes()));
            }
        }
        return out;
    }
}
