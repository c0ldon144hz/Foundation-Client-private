package dev.foundation.game;

import java.nio.file.*;
import net.minecraft.block.Blocks;
import net.minecraft.item.*;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.util.ScreenshotRecorder;
import net.minecraft.nbt.NbtIo;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.resource.DataConfiguration;
import net.minecraft.util.*;
import net.minecraft.util.math.*;
import net.minecraft.world.*;
import net.minecraft.world.gen.*;
import net.minecraft.world.level.LevelInfo;
import net.minecraft.world.rule.GameRules;
import static dev.foundation.game.FieldTools.*;

/** Test-only entry point. Never packaged in the client mod. */
public final class WorldCheck implements ClientModInitializer {
    private int tick, age, stage, after;
    private boolean started;
    private Vec3d body;
    private Plan plan;
    private String last="";
    private Plan single(String id,BlockPos pos,boolean creative) throws Exception {
        var sample=GameChecks.sponge(2);
        var palette=new net.minecraft.nbt.NbtCompound();
        palette.putInt(id,0);
        sample.put("Palette",palette);
        sample.putShort("Width",(short)1);
        sample.putIntArray("Offset",new int[3]);
        sample.putByteArray("BlockData",new byte[]{0});
        var file=Path.of("single.schem");
        NbtIo.writeCompressed(sample,file);
        return Plan.load(file,pos).edit(pos,BlockRotation.NONE,BlockMirror.NONE,creative);
    }
    private void expect(boolean condition,String label) {
        if (!condition) throw new AssertionError(label);
        System.out.println("FIELD PASS "+label);
    }
    @Override public void onInitializeClient() {
        if (!Boolean.getBoolean("foundation.smoke") || !Files.isRegularFile(Path.of("fixture.marker"))) return;
        ClientTickEvents.END_CLIENT_TICK.register(c->{
            try { run(c); }
            catch (Throwable e) { System.err.println("FIELD FAILURE "+e); e.printStackTrace(); c.scheduleStop(); }
        });
    }
    private void run(MinecraftClient c) throws Exception {
        if (++age>2000) throw new AssertionError("timeout "+c.currentScreen);
        if (!started && c.currentScreen instanceof TitleScreen && c.getOverlay()==null) {
            started=true;
            var data=DataConfiguration.SAFE_MODE;
            var info=new LevelInfo("FieldCheck",GameMode.CREATIVE,false,Difficulty.PEACEFUL,true,
                new GameRules(data.enabledFeatures()),data);
            c.createIntegratedServerLoader().createAndStart("FieldCheck",info,new GeneratorOptions(345L,false,false),
                r->r.getOrThrow(RegistryKeys.WORLD_PRESET).getOrThrow(WorldPresets.FLAT).value().createDimensionsRegistryHolder(),c.currentScreen);
            return;
        }
        if (c.player==null || c.getServer()==null || !c.player.isOnGround() || (tick==0 && c.currentScreen!=null)) return;
        tick++;
        if (tick==6) {
            body=c.player.getEntityPos();
            var path=Path.of("trial.schem");
            var sample=GameChecks.sponge(2);
            sample.putByteArray("BlockData",new byte[]{1,1,1});
            NbtIo.writeCompressed(sample,path);
            var anchor=c.player.getBlockPos().add(0,0,7);
            var loaded=Plan.load(path,anchor);
            plan=loaded.edit(anchor,BlockRotation.NONE,BlockMirror.NONE,true);
            plan.save(Path.of("testplans"),1);
            builder.replace(Plan.restore(Path.of("testplans"),1));
            expect(!builder.busy(),"restored plan idle");
            var server=c.getServer();
            var key=c.world.getRegistryKey();
            var wall=c.player.getBlockPos().west(2);
            server.execute(()->{
                for (int i=0;i<3;i++) server.getWorld(key).setBlockState(wall.up(i),Blocks.STONE.getDefaultState());
            });
            c.setScreen(new ToolScreen());
        }
        if (tick>=11 && tick<=27 && (tick-11)%4==0) {
            int index=(tick-11)/4;
            String[] tabs={"panel","amethyst","manager","camera","display"};
            ScreenshotRecorder.saveScreenshot(c.runDirectory,tabs[index]+".png",c.getFramebuffer(),1,t->{});
            if (index+1<tabs.length) {
                int width=c.currentScreen.width,height=c.currentScreen.height;
                int w=Math.min(550,width-8), h=Math.min(326,height-8);
                int x=(width-w)/2+8+(w-12)/tabs.length*(index+1)+(w-12)/tabs.length/2;
                expect(c.currentScreen.mouseClicked(new net.minecraft.client.gui.Click(x,(height-h)/2+34,
                    new net.minecraft.client.input.MouseInput(0,0)),false),"open "+tabs[index+1]);
            }
        }
        if (tick==28) {
            c.setScreen(null);
            camera.toggle(c);
            camera.rotate((90-camera.yaw())/.15,-camera.pitch()/.15);
            c.options.forwardKey.setPressed(true);
        }
        if (tick==36) {
            c.options.forwardKey.setPressed(false);
            expect(camera.active() && camera.position(1).distanceTo(c.player.getEyePos())>1,"camera moves independently");
            expect(c.world.getBlockState(c.player.getBlockPos().west(2).up()).isOf(Blocks.STONE) &&
                camera.position(1).x<body.x-3,"camera passed through solid wall");
            expect(c.player.getEntityPos().distanceTo(body)<.01,"body stationary");
            var wall=c.player.getBlockPos().west(2);
            var server=c.getServer();
            var key=c.world.getRegistryKey();
            server.execute(()->{
                for (int i=0;i<3;i++) server.getWorld(key).setBlockState(wall.up(i),Blocks.AIR.getDefaultState());
            });
            camera.stop();
            builder.start(c,false);
            expect(builder.running(),"explicit start");
            builder.replace(Plan.restore(Path.of("testplans"),1));
            expect(!builder.busy() && builder.confirmed()==0,"restoring during build cancels execution");
            builder.start(c,false);
            builder.pause("testing");
            expect(builder.phase()==AutoBuild.Phase.PAUSED,"pause");
            builder.start(c,true);
            expect(builder.running(),"resume");
        }
        if (tick>=36) {
            if (!last.equals(builder.status())) {
                last=builder.status();
                System.out.println("FIELD TICK "+tick+" "+last+" "+builder.confirmed()+" focus="+c.isWindowFocused());
            }
            if (tick>=380 || builder.phase()==AutoBuild.Phase.PAUSED)
                throw new AssertionError("stage "+stage+" "+builder.status());
            if (stage==0 && builder.phase()==AutoBuild.Phase.COMPLETE) {
                expect(builder.confirmed()==3,"three placements confirmed");
                expect(c.player.getEntityPos().distanceTo(body)>1,"creative walking");
                builder.cancel();
                expect(!builder.busy() && builder.confirmed()==0,"cancel");
                builder.replace(single("minecraft:oak_slab[type=bottom,waterlogged=true]",c.player.getBlockPos().east(2),true));
                builder.start(c,false);
                stage=1;
            } else if (stage==1 && builder.phase()==AutoBuild.Phase.COMPLETE) {
                expect(builder.confirmed()==1 && !c.world.getFluidState(builder.plan().anchor()).isEmpty(),"waterlogged slab");
                var id=c.player.getUuid();
                var server=c.getServer();
                var at=c.player.getBlockPos().add(0,0,2);
                var dim=c.world.getRegistryKey();
                settings.bases=settings.crystals=settings.tracers=true;
                settings.minimumCells=1;
                settings.threshold=3;
                settings.variety=1;
                server.execute(()->{
                    var player=server.getPlayerManager().getPlayer(id);
                    player.changeGameMode(GameMode.SURVIVAL);
                    player.getInventory().setStack(1,new ItemStack(Items.STONE,4));
                    var level=server.getWorld(dim);
                    level.setBlockState(at,Blocks.CHEST.getDefaultState());
                    level.setBlockState(at.east(),Blocks.BUDDING_AMETHYST.getDefaultState());
                });
                stage=2;
                after=tick+30;
            } else if (stage==2 && tick>=after) {
                expect(!c.player.isCreative(),"Survival mode");
                expect(finder.visible.stream().anyMatch(Finder.Discovery::crystal),"amethyst detected");
                expect(finder.visible.stream().anyMatch(d->!d.crystal()),"base detected");
                ScreenshotRecorder.saveScreenshot(c.runDirectory,"discoveries.png",c.getFramebuffer(),1,t->{});
                builder.replace(single("minecraft:stone",c.player.getBlockPos().west(2).north(),false));
                builder.start(c,false);
                stage=3;
            } else if (stage==3 && builder.phase()==AutoBuild.Phase.COMPLETE) {
                expect(builder.confirmed()==1 && c.player.getInventory().getStack(1).getCount()==3,"Survival hotbar placement");
                var id=c.player.getUuid();
                var server=c.getServer();
                server.execute(()->server.getPlayerManager().getPlayer(id).changeGameMode(GameMode.CREATIVE));
                stage=4;
            } else if (stage==4 && c.player.isCreative()) {
                builder.replace(single("minecraft:water",c.player.getBlockPos().north(3),true));
                builder.start(c,false);
                stage=5;
            } else if (stage==5 && builder.phase()==AutoBuild.Phase.COMPLETE) {
                expect(builder.confirmed()==1 && c.world.getBlockState(builder.plan().anchor()).isOf(Blocks.WATER),"water bucket");
                System.out.println("FIELD DONE");
                c.scheduleStop();
                tick=-10000;
            }
        }
    }
}
