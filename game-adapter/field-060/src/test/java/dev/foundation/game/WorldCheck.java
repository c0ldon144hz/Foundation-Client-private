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
    private int tick, age, stage, after, selected;
    private BlockPos arena;
    private net.minecraft.entity.mob.HuskEntity dummy;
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
    private static Object read(Object target,String name) throws Exception {
        var m=target.getClass().getDeclaredMethod(name);
        m.setAccessible(true);
        return m.invoke(target);
    }
    private void controls(String group,java.util.List<?> rows) throws Exception {
        for (var row:rows) {
            String label=group+" / "+read(row,"name");
            switch(row.getClass().getSimpleName()) {
                case "Toggle" -> {
                    var flip=(Runnable)read(row,"flip");
                    var get=(java.util.function.BooleanSupplier)read(row,"get");
                    boolean before=get.getAsBoolean();
                    flip.run();
                    boolean changed=before!=get.getAsBoolean();
                    flip.run();
                    if (!changed) throw new AssertionError("CONTROL INERT "+label);
                    expect(before==get.getAsBoolean(),label);
                }
                case "Stepper","Swatch" -> {
                    var set=(java.util.function.IntConsumer)read(row,"set");
                    var get=(java.util.function.IntSupplier)read(row,"get");
                    int before=get.getAsInt();
                    boolean color=row.getClass().getSimpleName().equals("Swatch");
                    for (int n:new int[]{color?0xff779977:(int)read(row,"min"),color?0xff336699:(int)read(row,"max"),before}) {
                        set.accept(n);
                        if (!group.equals("Placement") && get.getAsInt()!=n) throw new AssertionError(label);
                    }
                    expect(!builder.running(),label);
                }
                case "Choice" -> {
                    Runnable next=(Runnable)read(row,"next");
                    if (next==null) continue;
                    var get=(java.util.function.Supplier<?>)read(row,"get");
                    Object initial=get.get();
                    next.run();
                    ((Runnable)read(row,"prev")).run();
                    if (!initial.equals(get.get())) throw new AssertionError("CONTROL ROUNDTRIP "+label);
                    expect(!builder.running(),label);
                }
                case "Action" -> {
                    if (label.endsWith("Defaults") || label.endsWith("Anchor") || label.endsWith("Workspace"))
                        ((Runnable)read(row,"run")).run();
                }
            }
        }
    }
    private int hovered=-1;
    private boolean sawCharge;
    private class TestInventory extends net.minecraft.client.gui.screen.ingame.InventoryScreen {
        TestInventory(MinecraftClient c) { super(c.player); }
        @Override public void render(net.minecraft.client.gui.DrawContext g,int mx,int my,float dt) {
            if (hovered>=0) {
                var slot=handler.getSlot(hovered);
                mx=x+slot.x+6; my=y+slot.y+6;
            }
            super.render(g,hovered<0 ? 0 : mx,hovered<0 ? 0 : my,dt);
        }
    }
    private void demand(MinecraftClient c) throws Exception {
        if (tick==1) {
            expect(sessionStopped && openMenu(false).join().equals("STOPPED"),"inactive before Activate");
            System.out.println("FIELD ACTIVATE "+ProcessHandle.current().pid());
            return;
        }
        if (stage==0 && !sessionStopped && c.currentScreen instanceof ToolScreen screen) {
            expect(true,"Activate opened menu");
            var cats=(java.util.List<?>)read(screen,"categories");
            int count=0;
            for(var cat:cats) {
                String name=(String)read(cat,"name");
                var rows=(java.util.List<?>)read(cat,"rows");
                if (Settings.panelOf(name).equals("PvP")) {
                    expect(!read(rows.getFirst(),"name").equals("Needs a restart"),name+" available");
                    controls(name,rows); count++;
                }
                if(name.equals("Keybinds")) {
                    expect(rows.size()==10,"nine shortcuts and reset");
                    ((Runnable)read(rows.getFirst(),"run")).run();
                    c.currentScreen.keyPressed(new net.minecraft.client.input.KeyInput(72,0,0));
                    expect(settings.shortcuts[0]==72,"menu key capture");
                }
            }
            expect(count==11,"PvP module count");
            c.setScreen(null);
            settings.espRange=16; settings.blockEsp=true;
            arena=c.player.getBlockPos().add(0,1,5);
            var server=c.getServer();
            server.execute(()->{
                server.getOverworld().setBlockState(arena,Blocks.DIAMOND_ORE.getDefaultState());
                server.getOverworld().setBlockState(arena.north(),Blocks.STONE.getDefaultState());
            });
            stage=1;after=tick+45;
        } else if(stage==1 && tick>=after) {
            expect(esp.visible.contains(arena),"selected ore behind stone");
            expect(!esp.visible.contains(arena.north()),"unselected stone excluded");
            expect(openMenu(false).join().equals("OPEN"),"reopen menu");
            var screen=c.currentScreen;
            var click=new net.minecraft.client.gui.Click(32,screen.height-(screen.width<520?16:24),new net.minecraft.client.input.MouseInput(0,0));
            screen.mouseClicked(click,false);
            expect(!sessionStopped,"Self Destruct confirmation");
            screen.mouseClicked(click,true);
            expect(sessionStopped && esp.visible.isEmpty(),"Self Destruct paused and cleared highlights");
            stage=2;
        } else if(stage==2 && sessionStopped && c.currentScreen==null) {
            expect(openMenu(false).join().equals("STOPPED"),"inactive after animation");
            System.out.println("FIELD REACTIVATE");stage=3;
        } else if(stage==3 && !sessionStopped && c.currentScreen instanceof ToolScreen) {
            expect(settings.shortcuts[0]==72 && settings.blockEsp,"reactivation preserved controls");
            c.setScreen(null);
            var server=c.getServer(); var id=c.player.getUuid();
            arena=c.player.getBlockPos().add(0,0,4);
            server.execute(()->{
                var inv=server.getPlayerManager().getPlayer(id).getInventory();
                inv.setStack(0,new ItemStack(Items.RESPAWN_ANCHOR,4));
                inv.setStack(1,new ItemStack(Items.GLOWSTONE,4));
                inv.setStack(2,new ItemStack(Items.STICK));
                inv.setStack(3,new ItemStack(Items.OBSIDIAN,5));
                server.getOverworld().setBlockState(arena.down(),Blocks.OBSIDIAN.getDefaultState());
            });
            stage=4; after=tick+16;
        } else if(stage==4 && tick>=after) {
            c.onWindowFocusChanged(true);
            c.player.getInventory().setSelectedSlot(0);
            settings.anchorMacro=true; settings.anchorClickRmb=true; settings.explodeSlot=3;
            settings.anchorMax=40; settings.anchorJitter=0; settings.anchorSwitchDelay=0;
            settings.anchorInstant=false; settings.anchorDelay=8;
            c.player.setYaw(0);c.player.setPitch(22);
            c.crosshairTarget=new net.minecraft.util.hit.BlockHitResult(Vec3d.ofBottomCenter(arena),Direction.UP,arena.down(),false);
            expect(c.player.getMainHandStack().isOf(Items.RESPAWN_ANCHOR),"holding anchors");
            FieldTools.rightPressed(c.getWindow().getHandle());
            stage=30; after=tick+60;
        } else if(stage==30) {
            var state=c.world.getBlockState(arena);
            if (tick<after && (!state.isOf(Blocks.RESPAWN_ANCHOR) || state.get(net.minecraft.block.RespawnAnchorBlock.CHARGES)==0)) return;
            expect(state.isOf(Blocks.RESPAWN_ANCHOR) && state.get(net.minecraft.block.RespawnAnchorBlock.CHARGES)>0,"placed and charged while aiming "+anchor.status);
            sawCharge=true; c.player.setYaw(180);stage=31; after=tick+15;
        } else if(stage==31 && tick>=after) {
            expect(!anchor.cycling() && anchor.hits==0 && c.world.getBlockState(arena).isOf(Blocks.RESPAWN_ANCHOR),"look away cancels charged anchor");
            settings.safeAnchor=true;settings.anchorInstant=true;settings.anchorDelay=0;
            c.player.setYaw(0);c.player.setPitch(14);
            stage=32; after=tick+4;
        } else if(stage==32 && tick>=after) {
            expect(!anchor.cycling() && anchor.hits==0,"looking back alone does not restart");
            c.crosshairTarget=c.player.raycast(5,1f,false);
            expect(c.crosshairTarget instanceof net.minecraft.util.hit.BlockHitResult h && h.getBlockPos().equals(arena),"crosshair on original anchor");
            FieldTools.rightPressed(c.getWindow().getHandle());
            stage=5; after=tick+60;
        } else if(stage==5) {
            var state=c.world.getBlockState(arena);
            if (state.isOf(Blocks.RESPAWN_ANCHOR) && state.get(net.minecraft.block.RespawnAnchorBlock.CHARGES)>0) sawCharge=true;
            if (tick<after && anchor.hits==0) return;
            System.out.println("FIELD anchor result "+anchor.status+" placed "+anchor.placed+" hits "+anchor.hits);
            var testServer=c.getServer();
            var blastState=testServer.submit(()->testServer.getOverworld().getBlockState(arena)).join();
            expect(anchor.placed==1 && sawCharge && anchor.hits==1 && !state.isOf(Blocks.RESPAWN_ANCHOR) && (blastState.isAir() || blastState.isOf(Blocks.FIRE)),"fresh click detonates after cover "+blastState);
            expect(c.world.getBlockState(arena.north(3)).isOf(Blocks.OBSIDIAN),"protective obsidian survived blast");
            expect(c.player.getInventory().getSelectedSlot()==0,"restored anchor slot");
            settings.anchorMacro=false;
            var server=c.getServer(); var id=c.player.getUuid();
            server.execute(()->{
                var player=server.getPlayerManager().getPlayer(id);
                player.changeGameMode(GameMode.SURVIVAL);
                var inv=player.getInventory();
                for(int i=12;i<=15;i++) inv.setStack(i,new ItemStack(Items.TOTEM_OF_UNDYING));
                inv.setStack(6,new ItemStack(Items.STONE,5));
            });
            stage=6;after=tick+16;
        } else if(stage==6 && tick>=after) {
            expect(!c.player.isCreative(),"survival inventory");
            settings.hoverSlot=7;settings.hoverTotem=settings.autoTotem=true;settings.totemHealth=40;
            settings.totemDelay=0;
            totem.pop(c.player,settings);
            stage=20; after=tick+16;
        } else if(stage==20 && tick>=after) {
            expect(c.player.getOffHandStack().isEmpty(),"no automatic refill after pop with inventory closed");
            hovered=-1;c.setScreen(new TestInventory(c));stage=21;after=tick+12;
        } else if(stage==21 && tick>=after) {
            expect(c.player.getOffHandStack().isEmpty(),"no refill over empty space");
            hovered=12;stage=7;after=tick+12;
        } else if(stage>=7 && stage<=10 && tick>=after) {
            var inv=c.player.getInventory();
            var server=c.getServer();var id=c.player.getUuid();
            int dest=stage==7?40:stage==10?8:6;
            boolean synced=server.submit(()->server.getPlayerManager().getPlayer(id).getInventory().getStack(dest).isOf(Items.TOTEM_OF_UNDYING)).join();
            expect(synced && inv.getStack(dest).isOf(Items.TOTEM_OF_UNDYING),"server and client totem destination "+(dest==40?"offhand":dest+1));
            if(stage==8) expect(inv.getStack(13).isOf(Items.STONE) && inv.getStack(13).getCount()==5,"displaced stack preserved");
            if(stage==9) {
                expect(inv.getStack(14).isOf(Items.TOTEM_OF_UNDYING),"filled destination unchanged");
                settings.hoverSlot=9;
            }
            if(stage==10) {
                expect(inv.getSelectedSlot()==0,"held slot unchanged");
                System.out.println("FIELD DONE");stage=11;c.scheduleStop();return;
            }
            hovered++;stage++;after=tick+12;
        }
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
        if (c.player==null || c.getServer()==null || (stage<6 && !c.player.isOnGround()) || (tick==0 && c.currentScreen!=null)) return;
        tick++;
        if (Boolean.getBoolean("foundation.onDemand")) { demand(c); return; }
        if (stage>=12 && tick%4==0)
            System.out.println("Combat fixture "+stage+" "+combat.status+" eye "+c.player.getEyePos()+" location "+arena);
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
        if (tick==11) ScreenshotRecorder.saveScreenshot(c.runDirectory,"panel.png",c.getFramebuffer(),1,t->{});
        if (tick==12) {
            var screen=c.currentScreen;
            var cats=(java.util.List<?>)read(screen,"categories");
            expect(cats.size()==11,"eleven modules");
            for (var category:cats) controls((String)read(category,"name"),(java.util.List<?>)read(category,"rows"));
            var method=ToolScreen.class.getDeclaredMethod("placementRows",Plan.class);
            method.setAccessible(true);
            settings.natural=false;
            for (var category:(java.util.List<?>)read(screen,"categories"))
                if (read(category,"name").equals("AutoBuild")) controls("Manual build",(java.util.List<?>)read(category,"rows"));
            controls("Placement",(java.util.List<?>)method.invoke(screen,builder.plan()));
            settings.copyFrom(new Settings());
            builder.replace(plan);
            settings.structures=true;
            settings.sonar=settings.beams=settings.compass=true;
        }
        if (tick==15) ScreenshotRecorder.saveScreenshot(c.runDirectory,"manager.png",c.getFramebuffer(),1,t->{});
        if (tick==16 || tick==20) {
            var field=ToolScreen.class.getDeclaredField("view");
            field.setAccessible(true);
            field.setInt(null,tick==16?1:2);
        }
        if (tick==19 || tick==23)
            ScreenshotRecorder.saveScreenshot(c.runDirectory,tick==19?"items.png":"boxes.png",c.getFramebuffer(),1,t->{});
        if (tick==24) {
            c.setScreen(null);
            camera.toggle(c);
            camera.rotate((90-camera.yaw())/.15,-camera.pitch()/.15);
            c.options.forwardKey.setPressed(true);
        }
        if (tick==32) {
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
        if (tick>=32) {
            if (!last.equals(builder.status())) {
                last=builder.status();
                System.out.println("FIELD TICK "+tick+" "+last+" "+builder.confirmed()+" focus="+c.isWindowFocused());
            }
            if (tick>=560 || builder.phase()==AutoBuild.Phase.PAUSED)
                throw new AssertionError("stage "+stage+" "+builder.status()+" "+combat.status+" "+totem.status+
                    " hits="+combat.hits+" placements="+combat.placements+" pops="+totem.pops+" swaps="+totem.swaps);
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
                var id=c.player.getUuid();
                var server=c.getServer();
                arena=c.player.getBlockPos().east(16);
                selected=c.player.getInventory().getSelectedSlot();
                server.execute(()->{
                    var player=server.getPlayerManager().getPlayer(id);
                    player.requestTeleport(arena.getX()+.5,arena.getY(),arena.getZ()+.5);
                    player.changeGameMode(GameMode.SURVIVAL);
                    player.getInventory().setStack(6,new ItemStack(Items.TOTEM_OF_UNDYING));
                    player.getInventory().setStack(12,new ItemStack(Items.TOTEM_OF_UNDYING));
                });
                settings.hoverTotem=false;
                settings.totemHealth=10;
                settings.autoTotem=true;
                settings.mode=Settings.Mode.CHUNK;
                stage=6;
                after=tick+12;
            } else if (stage==6 && tick>=after) {
                expect(c.player.getOffHandStack().isEmpty() && totem.remaining==2,"health gate");
                settings.totemHealth=20;
                stage=7;
            } else if (stage==7 && totem.swaps==1) {
                expect(c.player.getInventory().getSelectedSlot()==selected && c.player.getInventory().getStack(6).isEmpty(),
                    "hotbar priority and Hover Totem return");
                settings.totemMode=Settings.TotemMode.SILENT;
                settings.totemHealth=1;
                var server=c.getServer();
                var id=c.player.getUuid();
                var dim=c.world.getRegistryKey();
                server.execute(()->{
                    var player=server.getPlayerManager().getPlayer(id);
                    var level=server.getWorld(dim);
                    if (player.getOffHandStack().isOf(Items.TOTEM_OF_UNDYING))
                        player.damage(level,level.getDamageSources().generic(),100);
                });
                stage=8;
            } else if (stage==8 && totem.swaps==2) {
                expect(totem.pops==1 && c.player.getOffHandStack().isOf(Items.TOTEM_OF_UNDYING),"server pop and Silent restock");
                expect(c.player.getInventory().getSelectedSlot()==selected,"Silent totem preserves hand");
                var id=c.player.getUuid();
                var dim=c.world.getRegistryKey();
                var server=c.getServer();
                server.execute(()->{
                    var level=server.getWorld(dim);
                    var player=server.getPlayerManager().getPlayer(id);
                    player.changeGameMode(GameMode.CREATIVE);
                    player.getInventory().setStack(7,new ItemStack(Items.END_CRYSTAL,4));
                    server.setDifficulty(Difficulty.EASY,true);
                    for (int z=0;z<=6;z++)
                        level.setBlockState(arena.south(z).down(),(z==3?Blocks.OBSIDIAN:Blocks.REINFORCED_DEEPSLATE).getDefaultState());
                    // Small blast-resistant alcoves keep both entities in normal interaction reach.
                    for (int y=0;y<3;y++) {
                        level.setBlockState(arena.north().up(y),Blocks.REINFORCED_DEEPSLATE.getDefaultState());
                        level.setBlockState(arena.south(6).up(y),Blocks.REINFORCED_DEEPSLATE.getDefaultState());
                    }
                    level.setBlockState(arena.up(2),Blocks.REINFORCED_DEEPSLATE.getDefaultState());
                    level.setBlockState(arena.south(5).up(2),Blocks.REINFORCED_DEEPSLATE.getDefaultState());
                    var husk=new net.minecraft.entity.mob.HuskEntity(net.minecraft.entity.EntityType.HUSK,level);
                    husk.setAiDisabled(true);
                    husk.getAttributeInstance(net.minecraft.entity.attribute.EntityAttributes.MAX_HEALTH).setBaseValue(256);
                    husk.setHealth(256);
                    husk.addStatusEffect(new net.minecraft.entity.effect.StatusEffectInstance(
                        net.minecraft.entity.effect.StatusEffects.FIRE_RESISTANCE,1000,0));
                    husk.getAttributeInstance(net.minecraft.entity.attribute.EntityAttributes.EXPLOSION_KNOCKBACK_RESISTANCE).setBaseValue(1);
                    dummy=husk;
                    husk.setPosition(Vec3d.ofBottomCenter(arena.south(5)));
                    level.spawnEntity(husk);
                });
                stage=9;
            } else if (stage==9 && c.player.isCreative()) {
                settings.autoCrystal=settings.targetHostiles=settings.headBob=true;
                settings.crystalMode=Settings.CrystalMode.SILENT;
                settings.autoHit=false;
                stage=10;
            } else if (stage==10 && combat.placements>0) {
                expect(combat.hits==0 && c.player.getInventory().getSelectedSlot()==selected,"Silent placement, hit disabled");
                settings.autoPlace=false;
                after=tick+12;
                stage=11;
            } else if (stage==11 && tick>=after) {
                ScreenshotRecorder.saveScreenshot(c.runDirectory,"combat.png",c.getFramebuffer(),1,t->{});
                settings.crystalMode=Settings.CrystalMode.ANBS;
                settings.autoHit=true;
                settings.doubleTap=true;
                stage=12;
            } else if (stage==12 && combat.hits==1) {
                expect(combat.placements==1,"ANBS+ hit");
                settings.autoHit=false;
                settings.crystalMode=Settings.CrystalMode.CLASSIC;
                settings.autoPlace=true;
                stage=13;
            } else if (stage==13 && combat.placements==2) {
                expect(combat.hits==1 && combat.deaths==0,"second distinct crystal placed before follow-up");
                c.getServer().execute(()->{
                    dummy.setHealth(5);
                    dummy.setPosition(Vec3d.ofBottomCenter(arena.south(5)));
                    dummy.setVelocity(Vec3d.ZERO);
                });
                settings.autoPlace=false;
                settings.autoHit=true;
                stage=14;
            } else if (stage==14 && combat.deaths>0) {
                expect(combat.hits==2 && combat.pairs==1,"Classic Double Tap on distinct crystals");
                expect(combat.pause>0,"pause on target death");
                expect(finder.visible.stream().anyMatch(d->d.title().startsWith("Chunk ")),"chunk scoring and discovery");
                System.out.println("FIELD DONE");
                c.scheduleStop();
                tick=-10000;
            }
        }
    }
}
