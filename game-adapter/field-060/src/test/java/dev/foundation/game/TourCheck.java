package dev.foundation.game;

import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.block.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.Click;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.input.*;
import net.minecraft.client.option.Perspective;
import net.minecraft.client.util.ScreenshotRecorder;
import net.minecraft.item.*;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtIo;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.resource.DataConfiguration;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.*;
import net.minecraft.util.math.*;
import net.minecraft.world.*;
import net.minecraft.world.gen.*;
import net.minecraft.world.level.LevelInfo;
import net.minecraft.world.rule.GameRules;
import org.lwjgl.glfw.GLFW;
import static dev.foundation.game.FieldTools.*;

/** Test-only tour of the menu, presets, visuals and AutoBuild in a disposable world. Never packaged in the mod. */
public final class TourCheck implements ClientModInitializer {
    private interface Act { void run() throws Exception; }
    private record Step(String name,Act act,int hold,BooleanSupplier until,int limit) {}
    private final ArrayDeque<Step> steps=new ArrayDeque<>();
    private MinecraftClient c;
    private Step now;
    private int waited, fails, age;
    private boolean creating, ready;
    private BlockPos home;
    private String status="";
    private long began;

    @Override public void onInitializeClient() {
        if (!Boolean.getBoolean("foundation.tour") || !Files.isRegularFile(Path.of("fixture.marker"))) return;
        net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents.END_MAIN.register(context->{ if (timing && frames<FRAME.length) FRAME[frames++]=System.nanoTime(); });
        ClientTickEvents.END_CLIENT_TICK.register(client->{
            c=client;
            try { tick(); }
            catch (Throwable e) { System.out.println("TOUR FAIL "+(now==null ? "setup" : now.name())+" threw "+e); e.printStackTrace(); fails++; now=null; if (!ready) c.scheduleStop(); }
        });
    }
    private void expect(boolean ok,String label) {
        System.out.println((ok ? "TOUR PASS " : "TOUR FAIL ")+label);
        if (!ok) fails++;
    }
    private void step(String name,int wait,Act act) { steps.add(new Step(name,act,wait,()->true,wait+1)); }
    private void until(String name,int limit,BooleanSupplier done,Act act) { steps.add(new Step(name,act,2,done,limit)); }
    private void shot(String name) { step("shot "+name,2,()->ScreenshotRecorder.saveScreenshot(c.runDirectory,name+".png",c.getFramebuffer(),1,t->{})); }

    private void tick() throws Exception {
        if (!ready) {
            if (!creating && c.currentScreen instanceof TitleScreen && c.getOverlay()==null) {
                creating=true;
                expect(settings.enabled().stream().allMatch(n->n.equals("Zoom") || n.equals("Freelook")),"only the hold keys on at the title screen: "+settings.enabled());
                var data=DataConfiguration.SAFE_MODE;
                var info=new LevelInfo("Tour",GameMode.CREATIVE,false,DEEP.isEmpty() ? Difficulty.PEACEFUL : Difficulty.NORMAL,true,new GameRules(data.enabledFeatures()),data);
                c.createIntegratedServerLoader().createAndStart("Tour",info,DEEP.isEmpty() ? new GeneratorOptions(345L,false,false) : new GeneratorOptions(Long.parseLong(DEEP.split(":")[0]),true,false),
                    r->r.getOrThrow(RegistryKeys.WORLD_PRESET).getOrThrow(DEEP.isEmpty() ? WorldPresets.FLAT : WorldPresets.DEFAULT).value().createDimensionsRegistryHolder(),c.currentScreen);
            }
            if (c.player==null || c.getServer()==null || c.currentScreen!=null || !c.player.isOnGround() || ++age<30) return;
            ready=true;
            home=c.player.getBlockPos();
            script();
            return;
        }
        if (builder.running() && !builder.status().startsWith("Finding") && !builder.status().startsWith("Walking") && !builder.status().startsWith("Flying") && !status.split(" · ")[0].equals(builder.status().split(" · ")[0]) && !builder.status().equals("Aiming") && !builder.status().equals("Building")) { status=builder.status(); System.out.println("TOUR STATUS "+status+" · "+builder.progressText()); }
        if (builder.running() && ++trace%40==0) trace();
        if (digger.running()) {
            String word=digger.status().split(" · ")[0];
            if (!word.equals(navStatus) && !word.equals("Digging") && !word.startsWith("Going") && !word.startsWith("Finding") && !word.startsWith("Walking")) { navStatus=word; System.out.println("TOUR STATUS "+digger.status()+" "+digger.progressText()); }
            if (++trace%40==0) System.out.printf(Locale.ROOT,"TOUR TRACE dig pos %.2f %.2f %.2f target %s %s %s next=%s%n",c.player.getX(),c.player.getY(),c.player.getZ(),digger.focus(),digger.status(),digger.progressText(),
                digger.walker.remaining().stream().limit(4).map(s->s.kind()+"@"+s.pos().toShortString()).toList());
        }
        if (navigator.active()) {
            lowest[0]=Math.min(lowest[0],c.player.getHealth());
            peak=Math.max(peak,c.player.getY());
            boolean inAir=navigator.flying();
            // The flight lane runs along +x, so this is how far before the goal it set down; negative is past it.
            if (!inAir && airborneLast) landedShort=settings.navX+.5-c.player.getX();
            if (!inAir) airborneLast=false;
            if (inAir) {
                // Only tick to tick while in the air: a hop back onto the ground during take-off is no jerk of the view.
                if (airborneLast) {
                    jerkPitch=Math.max(jerkPitch,Math.abs(c.player.getPitch()-lastPitch));
                    jerkYaw=Math.max(jerkYaw,Math.abs(net.minecraft.util.math.MathHelper.wrapDegrees(c.player.getYaw()-lastYaw)));
                }
                lastPitch=c.player.getPitch(); lastYaw=c.player.getYaw();
                airborneLast=true;
                sawFlight=true;
                if (++flightTrace%20==0) System.out.printf(Locale.ROOT,"TOUR TRACE %s pos %.1f %.1f %.1f pitch %.0f speed %.2f gliding=%s%n",navigator.status(),c.player.getX(),c.player.getY(),c.player.getZ(),
                    c.player.getPitch(),c.player.getVelocity().length(),c.player.isGliding());
                if (!flightShot && navigator.status().contains("cruising")) { flightShot=true; ScreenshotRecorder.saveScreenshot(c.runDirectory,"29-elytra-cruise.png",c.getFramebuffer(),1,x->{}); }
            }
            if (++trace%8==0 && (navigator.status().startsWith("Bridg") || navigator.status().startsWith("Pillar") || navigator.status().startsWith("Building") || navigator.status().startsWith("Mining") || navigator.status().startsWith("Blocked"))) {
                var ray=c.player.raycast(4.5,1f,false);
                System.out.printf(Locale.ROOT,"TOUR TRACE %s pos %.2f %.2f %.2f yaw %.0f pitch %.0f sneak=%s ground=%s ray=%s held=%s placed=%d%n",navigator.status(),c.player.getX(),c.player.getY(),c.player.getZ(),
                    c.player.getYaw(),c.player.getPitch(),c.player.isSneaking(),c.player.isOnGround(),
                    ray instanceof net.minecraft.util.hit.BlockHitResult h ? ray.getType()+" "+h.getBlockPos().toShortString()+" "+h.getSide() : ray.getType(),c.player.getMainHandStack(),navigator.placed());
            }
            String word=navigator.status().split(" · ")[0];
            if (!word.equals(navStatus)) { navStatus=word; System.out.println("TOUR STATUS "+navigator.status()); }
            if (now!=null && waited==25) ScreenshotRecorder.saveScreenshot(c.runDirectory,"way-"+now.name().replace(' ','-')+".png",c.getFramebuffer(),1,x->{});
            // Half way through this one, a wall drops right across the route.
            if (now!=null && now.name().equals("wall appears on the way") && waited==30) {
                var f=c.player.getBlockPos();
                server((w,p)->{ for (int z=-4;z<=4;z++) for (int y=0;y<3;y++) w.setBlockState(f.add(4,y,z),Blocks.STONE.getDefaultState()); });
            }
        }
        if (now==null) {
            now=steps.poll();
            if (now==null) { System.out.println("TOUR DONE fails="+fails); c.scheduleStop(); ready=false; creating=true; age=Integer.MIN_VALUE/2; return; }
            waited=0;
            now.act().run();
            return;
        }
        waited++;
        if (waited>=now.hold() && now.until().getAsBoolean()) now=null;
        else if (waited>now.limit()) { System.out.println("TOUR FAIL "+now.name()+" timed out · "+builder.phase()+" "+builder.status()+" "+builder.progressText()); fails++; now=null; }
    }

    private int trace, traced;
    private Object built(String name) throws Exception { var f=AutoBuild.class.getDeclaredField(name); f.setAccessible(true); return f.get(builder); }
    private void trace() throws Exception {
        if (++traced>400) return;
        var w=builder.walker;
        System.out.printf(Locale.ROOT,"TOUR TRACE "+builder.status().split(" · ")[0]+" pos %.2f %.2f %.2f ground=%s fly=%s for=%s walker=%s %s next=%s%n",c.player.getX(),c.player.getY(),c.player.getZ(),
            c.player.isOnGround(),c.player.getAbilities().flying,builder.focus(),w.active(),w.status(),w.remaining().stream().limit(4).map(s->s.kind()+"@"+s.pos().toShortString()).toList());
    }
    private interface Server { void run(ServerWorld world,ServerPlayerEntity player); }
    private void server(Server work) {
        var id=c.player.getUuid();
        var key=c.world.getRegistryKey();
        var server=c.getServer();
        server.execute(()->work.run(server.getWorld(key),server.getPlayerManager().getPlayer(id)));
    }
    private static Object field(Object target,String name) throws Exception {
        var f=ToolScreen.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }
    private static Object read(Object record,String name) throws Exception {
        if (!record.getClass().isRecord()) { var f=record.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(record); }
        var m=record.getClass().getDeclaredMethod(name);
        m.setAccessible(true);
        return m.invoke(record);
    }
    /** Click a control the way the mouse does, at the middle of its hit box. */
    private void clickHit(int index) throws Exception {
        var hit=((List<?>)field(c.currentScreen,"hits")).get(index);
        double x=(int)read(hit,"x")+(int)read(hit,"w")/2.0, y=(int)read(hit,"y")+(int)read(hit,"h")/2.0;
        c.currentScreen.mouseClicked(new Click(x,y,new MouseInput(0,0)),false);
    }
    private Object rowPill(String row,int pill) throws Exception {
        var m=ToolScreen.class.getDeclaredMethod("categories");
        m.setAccessible(true);
        for (var cat:(List<?>)m.invoke(c.currentScreen)) if (read(cat,"name").equals("Config Center"))
            for (var r:(List<?>)read(cat,"rows")) if (read(r,"name").equals(row)) return ((List<?>)read(r,"pills")).get(pill);
        throw new AssertionError("no row "+row);
    }
    private void press(String row,int pill) throws Exception { ((Runnable)read(rowPill(row,pill),"run")).run(); }
    private void key(int code) { c.currentScreen.keyPressed(new KeyInput(code,0,0)); }

    private void script() {
        if (!DEEP.isEmpty()) { deep(); return; }
        if (Boolean.getBoolean("foundation.tour.gallery")) { gallery(); return; }
        if (Boolean.getBoolean("foundation.tour.visuals")) { visuals(); return; }
        if (Boolean.getBoolean("foundation.tour.paths")) { paths(); digs(); return; }
        if (!Boolean.getBoolean("foundation.tour.builds")) menus();
        builds();
    }
    // ---- the visual packs and what the other modules learned
    private static final long[] FRAME=new long[200_000];
    private boolean timing;
    private int frames;
    private static Object fx(Class<?> of,String name) throws Exception { var f=of.getDeclaredField(name); f.setAccessible(true); return f.get(null); }
    /** How many of these moments were less than so many seconds ago. */
    private static int recent(String times,double within) throws Exception {
        int n=0;
        double now=System.nanoTime()/1e9;
        for (double at:(double[])fx(Fx.class,times)) if (now-at<within) n++;
        return n;
    }
    private void drew(String what) throws Exception { expect(!(boolean)fx(FieldTools.class,"worldFxFailed"),what+" drew without errors"); }
    private static void clear(ServerWorld w) {
        var all=new ArrayList<net.minecraft.entity.Entity>();
        for (var e:w.iterateEntities()) if (!(e instanceof net.minecraft.entity.player.PlayerEntity)) all.add(e);
        all.forEach(net.minecraft.entity.Entity::discard);
    }
    private <E> E near(Class<E> kind) { for (var e:c.world.getEntities()) if (kind.isInstance(e) && e.isAlive()) return kind.cast(e); return null; }
    private boolean zoomKey() { try { ((boolean[])fx(Shortcuts.class,"down"))[Shortcuts.ZOOM]=true; return true; } catch (Exception ex) { throw new IllegalStateException(ex); } }
    private int side() { var at=Overlay.onScreen(c,c.player.getEyePos().add(Vec3d.fromPolar(0,-6).multiply(20)),960,600); return at==null ? 9999 : Math.abs(at[0]-480); }
    private void stand(GameMode mode,long time) {
        server((w,p)->{ clear(w); w.setTimeOfDay(time); p.changeGameMode(mode); p.setHealth(20); p.getHungerManager().setFoodLevel(20); p.getInventory().clear(); p.getInventory().setStack(0,new ItemStack(Items.NETHERITE_SWORD)); p.requestTeleport(home.getX()+.5,home.getY(),home.getZ()+.5); });
        settings.allOff();
        c.options.setPerspective(Perspective.FIRST_PERSON);
        c.player.setYaw(0); c.player.setPitch(0);
    }
    private int zoomBefore, speedBefore;
    private void visuals() {
        if (wanted("look")) looks();
        if (wanted("modules")) learned();
        if (wanted("cost")) cost();
        if (wanted("hold")) holdKeys();
        if (wanted("huntsafe")) huntSafety();
        if (wanted("freecam")) freecamUse();
        if (wanted("leads")) leadWalk();
        if (wanted("sweep")) sweep();
        if (wanted("speed")) speeds();
    }
    private void leadWalk() {
        step("lead setup",60,()->{ stand(GameMode.SURVIVAL,6000); });
        step("lead start",5,()->{
            settings.huntSafe=true; settings.huntMine=false; settings.huntLeads=true; settings.huntY=0;
            FieldTools.leads.point(Waypoints.dimension(c),c.player.getX()-200,c.player.getZ(),50,"Test");
            setOff=c.player.getEntityPos(); c.player.setYaw(0); FieldTools.hunt.start(c);
        });
        until("lead walked",400,()->c.player.getX()<setOff.x-20,()->{});
        step("lead followed",2,()->{ expect(c.player.getX()<setOff.x-12,"Base Hunt headed for the lead: "+(c.player.getX()-setOff.x)+" · "+FieldTools.hunt.status()); FieldTools.hunt.stop("Stopped"); FieldTools.leads.clear(Waypoints.dimension(c)); settings.huntMine=true; });
    }
    // ---- every switch on its own: what a frame costs with it, and whether it stays on
    private void sweepScene() {
        stand(GameMode.SURVIVAL,18000);
        server((w,p)->{
            w.setBlockState(home.add(3,0,6),Blocks.CHEST.getDefaultState());
            w.setBlockState(home.add(4,0,6),Blocks.SPAWNER.getDefaultState());
            w.setBlockState(home.add(5,0,6),Blocks.DIAMOND_ORE.getDefaultState());
            w.setBlockState(home.add(6,0,6),Blocks.AMETHYST_CLUSTER.getDefaultState());
            for (int i=0;i<6;i++) { var z=new net.minecraft.entity.passive.PigEntity(net.minecraft.entity.EntityType.PIG,w); z.setAiDisabled(true); z.refreshPositionAndAngles(home.getX()-5.5+i*2,home.getY(),home.getZ()+10.5,0,0); w.spawnEntity(z); }
            p.getInventory().setStack(1,new ItemStack(Items.DIAMOND_PICKAXE));
            p.getInventory().setStack(2,new ItemStack(Items.COOKED_BEEF,16));
        });
    }
    private void measure(String name,Runnable on) {
        step("sweep set "+name,15,()->{ FieldTools.hunt.stop("Stopped"); FieldTools.navigator.stop("Stopped"); FieldTools.camera.stop(); settings.allOff(); c.player.setYaw(0); c.player.setPitch(8); c.player.requestTeleport(home.getX()+.5,home.getY(),home.getZ()+.5); });
        step("sweep on "+name,30,()->on.run());
        step("sweep time "+name,100,()->{ frames=0; timing=true; });
        step("sweep read "+name,2,()->{
            timing=false;
            var each=new long[Math.max(1,frames-1)];
            for (int i=1;i<frames;i++) each[i-1]=FRAME[i]-FRAME[i-1];
            Arrays.sort(each);
            var m=Modules.get(name);
            System.out.printf(Locale.ROOT,"TOUR STATUS sweep %-18s median %6.2f ms  p99 %7.2f ms  worst %7.2f ms  frames %d  on=%s%n",name,each[each.length/2]/1e6,each[(int)(each.length*.99)]/1e6,each[each.length-1]/1e6,frames,m==null ? "-" : m.on().getAsBoolean());
            drew("sweep "+name);
        });
    }
    private void sweep() {
        step("sweep scene",80,()->{ sweepScene(); c.options.getMaxFps().setValue(260); c.options.getEnableVsync().setValue(false); });
        measure("baseline",()->{});
        for (var m:Modules.ALL) if (m.switchable()) measure(m.name(),()->{
            if (m.name().equals("Path Finder")) { settings.navSet=true; settings.navX=home.getX()+20; settings.navY=home.getY(); settings.navZ=home.getZ()+20; }
            m.flip().run();
        });
        measure("baseline again",()->{});
        step("sweep end",10,()->{ FieldTools.hunt.stop("Stopped"); FieldTools.navigator.stop("Stopped"); FieldTools.camera.stop(); settings.allOff(); settings.navSet=false; c.options.getMaxFps().setValue(60); });
    }
    // ---- how fast the modules that act on their own are
    private int ticked, hits, lastHurt, took;
    private net.minecraft.entity.mob.ZombieEntity dummy;
    private void zombie(double dx,double dz) {
        server((w,p)->{
            var z=new net.minecraft.entity.mob.ZombieEntity(w);
            z.setAiDisabled(true); z.setSilent(true);
            z.getAttributeInstance(net.minecraft.entity.attribute.EntityAttributes.MAX_HEALTH).setBaseValue(1000); z.setHealth(1000);
            z.equipStack(net.minecraft.entity.EquipmentSlot.HEAD,new ItemStack(Items.LEATHER_HELMET));
            z.refreshPositionAndAngles(home.getX()+.5+dx,home.getY(),home.getZ()+.5+dz,180,0);
            w.spawnEntity(z); dummy=z;
        });
    }
    private void count(String name,int limit,BooleanSupplier done,Runnable each) {
        until(name,limit,()->{ ticked++; each.run(); return done.getAsBoolean(); },()->ticked=0);
    }
    private void speeds() {
        step("speed totem setup",40,()->{ stand(GameMode.SURVIVAL,6000); server((w,p)->p.getInventory().setStack(12,new ItemStack(Items.TOTEM_OF_UNDYING))); });
        step("speed focus",1,()->System.out.println("TOUR STATUS speed window focused="+c.isWindowFocused()+" cursor locked="+c.mouse.isCursorLocked()));
        count("speed totem",200,()->c.player.getOffHandStack().isOf(Items.TOTEM_OF_UNDYING),()->{ if (ticked==1) settings.autoTotem=true; });
        step("speed totem read",2,()->expect(c.player.getOffHandStack().isOf(Items.TOTEM_OF_UNDYING),"Auto Totem filled the offhand in "+ticked+" ticks, mode "+settings.totemMode));
        step("speed eat setup",40,()->{ stand(GameMode.SURVIVAL,6000); server((w,p)->{ p.getHungerManager().setFoodLevel(8); p.getInventory().setStack(3,new ItemStack(Items.COOKED_BEEF,8)); }); });
        count("speed eat",300,()->c.player.getHungerManager().getFoodLevel()>8,()->{ if (ticked==1) settings.autoEat=true; });
        step("speed eat read",2,()->expect(c.player.getHungerManager().getFoodLevel()>8,"Auto Eat finished a bite in "+ticked+" ticks (vanilla takes 32)"));
        step("speed trigger setup",40,()->{ stand(GameMode.SURVIVAL,6000); zombie(0,2.6); });
        step("speed trigger on",20,()->{ c.player.setYaw(0); c.player.setPitch(12); hits=0; lastHurt=0; settings.trigger=true; });
        count("speed trigger",202,()->ticked>=200,()->{ int h=c.world.getEntityById(dummy.getId()) instanceof net.minecraft.entity.LivingEntity z ? z.hurtTime : 0; if (h>lastHurt) hits++; lastHurt=h; });
        step("speed trigger read",2,()->{ System.out.println("TOUR STATUS speed trigger mode "+Settings.triggerModes[settings.triggerMode]); expect(hits>=8 && hits<=20,"TriggerBot hit "+hits+" times in 10 s with a sword (full cooldown allows about 16)"); settings.trigger=false; });
        step("speed aim setup",40,()->{ stand(GameMode.SURVIVAL,6000); zombie(2,3); });
        step("speed aim start",5,()->{ c.player.setYaw(0); c.player.setPitch(8); });
        count("speed aim",100,()->Math.abs(net.minecraft.util.math.MathHelper.wrapDegrees(c.player.getYaw()+33.7f))<6,()->{ if (ticked==1) settings.aim=true; });
        step("speed aim read",2,()->{ expect(Math.abs(net.minecraft.util.math.MathHelper.wrapDegrees(c.player.getYaw()+33.7f))<6,"AimAssist reached a target 34 degrees off in "+ticked+" ticks, yaw "+c.player.getYaw()+", mode "+Settings.aimModes[settings.aimMode]); settings.aim=false; });
        step("speed crystal setup",40,()->{ stand(GameMode.SURVIVAL,6000); server((w,p)->{ p.getAbilities().invulnerable=true; p.sendAbilitiesUpdate(); w.setBlockState(home.add(0,0,3),Blocks.OBSIDIAN.getDefaultState()); p.getInventory().setStack(0,new ItemStack(Items.END_CRYSTAL,64)); }); zombie(0,5); });
        step("speed crystal on",10,()->{ c.player.setYaw(0); c.player.setPitch(28); hits=0; lastHurt=0; settings.autoCrystal=true; });
        count("speed crystal",102,()->ticked>=100,()->{ boolean there=false; for (var e:c.world.getEntities()) if (e instanceof net.minecraft.entity.decoration.EndCrystalEntity && e.isAlive()) there=true; if (there && lastHurt==0) hits++; lastHurt=there ? 1 : 0; });
        step("speed crystal read",2,()->{ System.out.println("TOUR STATUS speed Auto Crystal mode "+settings.crystalMode+" hold-RMB="+settings.crystalHoldRmb+" placed "+hits+" crystals in 5 s, left "+c.player.getInventory().getStack(0).getCount()); settings.autoCrystal=false; server((w,p)->{ p.getAbilities().invulnerable=false; p.sendAbilitiesUpdate(); }); });
    }
    private float camYaw;
    private BlockPos under;
    private void press(net.minecraft.client.option.KeyBinding key,boolean down) {
        key.setPressed(down);
        if (down) net.minecraft.client.option.KeyBinding.onKeyPressed(net.minecraft.client.util.InputUtil.fromTranslationKey(key.getBoundKeyTranslationKey()));
    }
    private void freecamUse() {
        step("freecam setup",40,()->{ stand(GameMode.CREATIVE,6000); c.player.setPitch(90); server((w,p)->{ p.getInventory().clear(); w.setBlockState(home.add(0,-1,0),Blocks.DIRT.getDefaultState()); }); });
        step("freecam on",5,()->{ under=c.player.getBlockPos().down(); FieldTools.camera.toggle(c); c.player.changeLookDirection(900,-300); camYaw=FieldTools.camera.yaw(); });
        step("freecam look",5,()->expect(FieldTools.camera.active() && c.player.getPitch()==90 && c.crosshairTarget instanceof net.minecraft.util.hit.BlockHitResult hit && hit.getBlockPos().equals(under),"the aim stays where the player looks"));
        step("freecam dig",10,()->press(c.options.attackKey,true));
        step("freecam dug",2,()->{ press(c.options.attackKey,false); expect(c.world.getBlockState(under).isAir(),"dug the block underfoot from FreeCam"); });
        step("freecam food",40,()->{ FieldTools.camera.stop(); stand(GameMode.SURVIVAL,6000); server((w,p)->{ p.getHungerManager().setFoodLevel(10); p.getInventory().setStack(1,new ItemStack(Items.COOKED_BEEF,4)); w.setBlockState(under,Blocks.DIRT.getDefaultState()); }); });
        step("freecam equip",10,()->{ FieldTools.camera.toggle(c); press(c.options.hotbarKeys[1],true); });
        step("freecam eat",60,()->{ press(c.options.hotbarKeys[1],false); expect(c.player.getMainHandStack().isOf(Items.COOKED_BEEF),"switched item from FreeCam"); press(c.options.useKey,true); });
        step("freecam fed",2,()->{ press(c.options.useKey,false); expect(c.player.getHungerManager().getFoodLevel()>10,"ate from FreeCam: "+c.player.getHungerManager().getFoodLevel()); });
        step("freecam walk",5,()->{ setOff=c.player.getEntityPos(); settings.navSet=true; settings.navX=home.getX()+10; settings.navY=home.getY(); settings.navZ=home.getZ()+10; camYaw=FieldTools.camera.yaw(); FieldTools.navigator.start(c); press(c.options.forwardKey,true); });
        step("freecam keys",20,()->press(c.options.forwardKey,false));
        until("freecam arrives",600,()->!FieldTools.navigator.active(),()->{});
        step("freecam arrived",2,()->{
            expect(c.player.getEntityPos().distanceTo(setOff)>9,"the Path Finder walked the player while in FreeCam: "+FieldTools.navigator.status());
            expect(FieldTools.camera.active() && FieldTools.camera.yaw()==camYaw,"and the view stayed where it was left");
        });
        step("freecam off",10,()->FieldTools.camera.stop());
        step("freecam walk back",5,()->{ expect(c.player.input instanceof net.minecraft.client.input.KeyboardInput,"the keys are the player's again"); settings.navSet=false; });
    }
    // ---- Freelook and Zoom by their keys, then Base Hunt beside lava and shut in
    private float lookYaw, lookView;
    private void holdKeys() {
        step("hold setup",30,()->{ stand(GameMode.CREATIVE,6000); settings.holdTools=false; settings.holdDefaults(); expect(settings.zoom && settings.freelook,"zoom and freelook start on"); });
        step("freelook press",5,()->{ lookYaw=c.player.getYaw(); Shortcuts.forced=Shortcuts.FREELOOK; });
        step("freelook held",5,()->{ expect(FieldTools.freeLook.controls(c.player) && c.options.getPerspective()==Perspective.THIRD_PERSON_BACK,"holding the key turns freelook on"); lookView=c.gameRenderer.getCamera().getYaw(); c.player.changeLookDirection(600,0); });
        step("freelook turned",5,()->{
            var view=c.gameRenderer.getCamera();
            float turned=Math.abs(net.minecraft.util.math.MathHelper.wrapDegrees(view.getYaw()-lookView));
            expect(turned>80 && turned<100,"the camera turned "+turned);
            expect(c.player.getYaw()==lookYaw,"the player did not turn");
            double far=view.getCameraPos().distanceTo(c.player.getEyePos());
            expect(far>2 && far<4.5,"the camera sits behind, "+far+" away");
        });
        shot("60-freelook");
        step("freelook release",5,()->Shortcuts.forced=-1);
        step("freelook off",2,()->expect(!FieldTools.freeLook.controls(c.player) && c.options.getPerspective()==Perspective.FIRST_PERSON,"letting go puts the view back"));
        step("zoom key",5,()->zoomBefore=side());
        step("zoom press",20,()->Shortcuts.forced=Shortcuts.ZOOM);
        step("zoom held",2,()->expect(side()>zoomBefore*2,"the zoom key brings things closer: "+zoomBefore+" to "+side()));
        shot("61-zoom");
        step("zoom release",20,()->Shortcuts.forced=-1);
        step("zoom back",2,()->expect(side()<=zoomBefore+2,"and back again"));
    }
    private boolean burned;
    private net.minecraft.util.math.Vec3d setOff;
    private void huntSafety() {
        step("hunt lava setup",60,()->{
            stand(GameMode.SURVIVAL,6000);
            server((w,p)->{
                // A lake of lava across the way ahead, level with the floor.
                for (int x=-8;x<=8;x++) for (int z=5;z<=9;z++) w.setBlockState(home.add(x,-1,z),Blocks.LAVA.getDefaultState());
                p.getInventory().setStack(0,new ItemStack(Items.DIAMOND_PICKAXE));
            });
        });
        step("hunt start",5,()->{ settings.huntSafe=true; settings.huntMine=false; settings.huntY=-59; burned=false; setOff=c.player.getEntityPos(); FieldTools.hunt.start(c); expect(FieldTools.hunt.active(),"hunt started: "+FieldTools.hunt.status()); });
        until("hunt runs",400,()->{ burned|=c.player.isInLava() || c.player.getHealth()<20; return burned || c.player.getEntityPos().distanceTo(setOff)>40; },()->{});
        step("hunt stayed safe",2,()->{ expect(!burned,"never touched lava"); expect(c.player.getEntityPos().distanceTo(setOff)>20,"got on its way: "+c.player.getEntityPos().distanceTo(setOff)+" · "+FieldTools.hunt.status()); });
        shot("62-hunt-lava");
        step("hunt trap",40,()->{
            FieldTools.hunt.stop("Stopped");
            var at=c.player.getBlockPos();
            server((w,p)->{ for (int x=-2;x<=2;x++) for (int y=0;y<=3;y++) for (int z=-2;z<=2;z++) if (Math.abs(x)==2 || Math.abs(z)==2 || y==3) w.setBlockState(at.add(x,y,z),Blocks.BEDROCK.getDefaultState()); });
        });
        step("hunt trapped",5,()->{ FieldTools.hunt.start(c); expect(FieldTools.hunt.active(),"hunt started in the box"); });
        until("hunt gives up",2400,()->!FieldTools.hunt.active(),()->{});
        step("hunt gave up cleanly",2,()->{ expect(!FieldTools.hunt.active() && c.player.getHealth()==20,"stops instead of spinning: "+FieldTools.hunt.status()); settings.huntMine=true; });
    }
    private void looks() {
        step("wings",45,()->{
            stand(GameMode.CREATIVE,6000);
            settings.wings=settings.shards=settings.footprints=true;
            c.options.setPerspective(Perspective.THIRD_PERSON_BACK);
            c.player.setPitch(18);
            c.options.forwardKey.setPressed(true);
        });
        shot("40-wings");
        step("wings done",2,()->{ c.options.forwardKey.setPressed(false); expect(recent("PRINTAT",5)>=4,"footprints left while walking: "+recent("PRINTAT",5)); drew("wings, shards and footprints"); });
        for (int k=0;k<Settings.KILLS.length;k++) {
            int style=k;
            step("cow "+style,25,()->{ stand(GameMode.CREATIVE,6000); settings.hitFx=true; settings.killStyle=style; c.player.setPitch(20);
                if (style==0) expect(Fx.budget>.95f || c.getCurrentFps()<50,String.format(Locale.ROOT,"effects are whole again soon after joining: %.2f at %d FPS",Fx.budget,c.getCurrentFps()));
                server((w,p)->{ var cow=new net.minecraft.entity.passive.CowEntity(net.minecraft.entity.EntityType.COW,w); cow.setAiDisabled(true); cow.refreshPositionAndAngles(home.getX()+.5,home.getY(),home.getZ()+3,0,0); w.spawnEntity(cow); }); });
            step("hit "+style,4,()->{ var cow=near(net.minecraft.entity.passive.CowEntity.class); expect(cow!=null,"a cow is there"); c.interactionManager.attackEntity(c.player,cow); expect(Fx.alive()>=8,"sparks fly from the hit: "+Fx.alive()); });
            if (style==0) shot("41-hit");
            step("hit check "+style,18,()->{ expect(recent("NAT",1)==1,"one damage number: "+recent("NAT",1)); });
            step("kill "+style,5,()->{ var cow=near(net.minecraft.entity.passive.CowEntity.class); if (cow!=null) c.interactionManager.attackEntity(c.player,cow); });
            shot("42-kill-"+Settings.KILLS[style]);
            step("kill check "+style,2,()->{ boolean seen=false; var at=(double[])fx(Fx.class,"MAT"); var kind=(int[])fx(Fx.class,"MKIND"); for (int i=0;i<at.length;i++) seen|=System.nanoTime()/1e9-at[i]<1.5 && kind[i]==style+1; expect(seen,"kill effect "+Settings.KILLS[style]); });
        }
        step("pop",20,()->{ stand(GameMode.CREATIVE,6000); settings.hitFx=true; c.options.setPerspective(Perspective.THIRD_PERSON_BACK); });
        step("popped",4,()->server((w,p)->w.sendEntityStatus(p,net.minecraft.entity.EntityStatuses.USE_TOTEM_OF_UNDYING)));
        shot("43-totem");
        step("pop check",2,()->{ expect(recent("MAT",1.5)>=1 && Fx.alive()>20,"totem burst from the server's packet: "+Fx.alive()+" shards"); drew("hit effects"); });
        step("crystal",30,()->{ stand(GameMode.CREATIVE,6000); settings.crystalFx=true; settings.crystalSize=150; settings.crystalSpin=50; c.player.setPitch(5);
            server((w,p)->{ for (int x=-2;x<=2;x+=4) { var e=new net.minecraft.entity.decoration.EndCrystalEntity(w,home.getX()+.5+x,home.getY(),home.getZ()+6.5); e.setShowBottom(false); w.spawnEntity(e); } }); });
        shot("44-crystals");
        step("crystal check",2,()->{
            var e=near(net.minecraft.entity.decoration.EndCrystalEntity.class);
            expect((int)fx(Fx.class,"crystals")==2 && Fx.crystalScale()==1.5f,"both crystals get their loops");
            float age=c.getEntityRenderDispatcher().getAndUpdateRenderState(e,1f).age;
            expect(Math.abs(age-(e.endCrystalAge+1)*.5f)<.01f,"crystals turn at half speed: "+age+" of "+(e.endCrystalAge+1));
            settings.crystalFx=false;
            float plain=c.getEntityRenderDispatcher().getAndUpdateRenderState(e,1f).age;
            expect(Math.abs(plain-(e.endCrystalAge+1))<.01f,"and as usual when it is off");
            drew("crystals");
        });
        for (int k=1;k<Fx.WEATHER.length;k++) {
            int kind=k;
            step("weather "+kind,25,()->{ stand(GameMode.CREATIVE,kind==1 ? 6000 : 18000); settings.ambience=true; settings.weather=kind; settings.weatherAmount=100; settings.aurora=kind!=1; settings.skyTint=kind==1; settings.skyStrength=60; c.player.setYaw(180); c.player.setPitch(-22); });
            shot("45-"+Fx.WEATHER[kind]);
        }
        step("weather check",2,()->drew("weather, aurora and sky tint"));
        step("highlight",30,()->{ stand(GameMode.CREATIVE,6000); settings.blockGlide=settings.crosshair=true; settings.crossStyle=0; c.player.setPitch(55); });
        shot("46-highlight");
        step("highlight check",2,()->{ expect(Fx.highlighting() && (float)fx(Fx.class,"shown")>.9f,"the block in view is highlighted"); settings.crossStyle=2; });
        shot("46-crosshair-circle");
        step("zoom before",10,()->{ stand(GameMode.CREATIVE,6000); settings.zoom=true; });
        step("zoom measure",1,()->{ zoomBefore=side(); expect(!FieldTools.scrolled(c.getWindow().getHandle(),1) && Fx.steady()==1,"the wheel is free while not zooming"); });
        until("zoom in",60,()->zoomKey() && Fx.steady()<.27,this::zoomKey);
        step("zoomed",1,()->{ zoomKey(); int now=side(); expect(now>zoomBefore*3,"zoom brings things closer: "+zoomBefore+" to "+now+" pixels from the middle"); expect(FieldTools.scrolled(c.getWindow().getHandle(),1) && (float)fx(Fx.class,"wheel")>1,"the wheel zooms further"); });
        until("zoom out",60,()->Fx.steady()==1,()->{});
        step("zoom over",2,()->expect(side()<=zoomBefore+2 && (float)fx(Fx.class,"wheel")==1,"and back when the key is released"));
        step("low health",20,()->{ stand(GameMode.SURVIVAL,6000); settings.pulse=true; server((w,p)->p.setHealth(3)); });
        shot("47-low-health");
        step("glide up",12,()->{ stand(GameMode.SURVIVAL,6000); settings.elytraFx=true;
            server((w,p)->{ p.equipStack(net.minecraft.entity.EquipmentSlot.CHEST,new ItemStack(Items.ELYTRA)); p.getInventory().setStack(3,new ItemStack(Items.FIREWORK_ROCKET,16)); p.requestTeleport(home.getX()+.5,home.getY()+70,home.getZ()+.5); }); });
        step("glide",24,()->{ c.player.startGliding(); c.player.networkHandler.sendPacket(new net.minecraft.network.packet.c2s.play.ClientCommandC2SPacket(c.player,net.minecraft.network.packet.c2s.play.ClientCommandC2SPacket.Mode.START_FALL_FLYING)); c.player.setPitch(48); });
        shot("48-elytra-first-person");
        step("glide check",6,()->{
            expect(c.player.isGliding() && (int)fx(Fx.class,"tips")>5,"wingtip trails while gliding: "+fx(Fx.class,"tips"));
            expect(Fx.height>0 && Fx.height<75 && Fx.rockets==16 && Fx.land!=null,"flight HUD and landing mark: height "+Fx.height+", rockets "+Fx.rockets+", land "+Fx.land);
            c.options.setPerspective(Perspective.THIRD_PERSON_BACK); c.player.setPitch(5);
        });
        shot("48-elytra-behind");
        step("glide end",30,()->{ drew("elytra effects"); stand(GameMode.CREATIVE,6000); });
    }
    private void learned() {
        step("esp",10,()->{ stand(GameMode.CREATIVE,6000); settings.espBlocks.clear(); settings.espBlocks.add("minecraft:emerald_ore"); settings.blockEsp=true; settings.espFill=true; });
        until("esp swept",300,()->esp.marks.isEmpty(),()->{});
        until("esp new ore",40,()->esp.marks.size()==2,()->server((w,p)->{ w.setBlockState(home.add(1,1,5),Blocks.EMERALD_ORE.getDefaultState()); w.setBlockState(home.add(2,1,5),Blocks.EMERALD_ORE.getDefaultState()); }));
        shot("50-esp");
        until("esp ore gone",40,()->esp.marks.size()==1,()->server((w,p)->w.setBlockState(home.add(1,1,5),Blocks.AIR.getDefaultState())));
        step("esp check",15,()->{ expect(esp.marks.size()==1,"Block ESP follows placed and mined ores within two seconds"); server((w,p)->w.setBlockState(home.add(2,1,5),Blocks.AIR.getDefaultState())); });
        step("cam",10,()->{ stand(GameMode.CREATIVE,6000); settings.speed=12; speedBefore=settings.speed; camera.toggle(c); });
        step("cam check",5,()->{ expect(camera.active() && FieldTools.scrolled(c.getWindow().getHandle(),1) && settings.speed>speedBefore,"the wheel changes FreeCam's speed: "+settings.speed); camera.stop(); });
        step("tool",25,()->{ stand(GameMode.SURVIVAL,6000); server((w,p)->{
            var ench=w.getRegistryManager().getOrThrow(RegistryKeys.ENCHANTMENT);
            var quick=new ItemStack(Items.NETHERITE_PICKAXE); quick.addEnchantment(ench.getOrThrow(net.minecraft.enchantment.Enchantments.EFFICIENCY),5);
            var rich=new ItemStack(Items.IRON_PICKAXE); rich.addEnchantment(ench.getOrThrow(net.minecraft.enchantment.Enchantments.FORTUNE),3);
            p.getInventory().setStack(3,quick); p.getInventory().setStack(5,rich);
            w.setBlockState(home.add(0,1,2),Blocks.DEEPSLATE_DIAMOND_ORE.getDefaultState());
        }); });
        step("tool ore",4,()->{ settings.autoTool=true; settings.toolPrefer=1; c.player.getInventory().setSelectedSlot(0); AutoEat.press(c.options.attackKey,true); });
        step("tool ore check",20,()->{ expect(c.player.getInventory().getSelectedSlot()==5,"Fortune for a diamond ore: slot "+c.player.getInventory().getSelectedSlot()); AutoEat.press(c.options.attackKey,false); server((w,p)->w.setBlockState(home.add(0,1,2),Blocks.OBSIDIAN.getDefaultState())); });
        step("tool rock",4,()->AutoEat.press(c.options.attackKey,true));
        step("tool rock check",20,()->{ expect(c.player.getInventory().getSelectedSlot()==3,"Efficiency for plain obsidian: slot "+c.player.getInventory().getSelectedSlot()); AutoEat.press(c.options.attackKey,false); server((w,p)->w.setBlockState(home.add(0,1,2),Blocks.AIR.getDefaultState())); });
        step("rescue",15,()->{ stand(GameMode.SURVIVAL,6000); server((w,p)->p.getInventory().setStack(4,new ItemStack(Items.GOLDEN_APPLE,3))); });
        until("rescue start",60,()->eater.active(),()->{ settings.autoEat=settings.eatRescue=true; settings.eatRescueAt=8; server((w,p)->p.setHealth(5)); });
        until("rescue eat",120,()->!eater.active(),()->{});
        step("rescue check",10,()->expect(c.player.getInventory().getStack(4).getCount()==2 && c.player.getAbsorptionAmount()>0,"one golden apple eaten on a full stomach: "+c.player.getInventory().getStack(4)));
        step("find",5,()->{ stand(GameMode.CREATIVE,6000); settings.bases=settings.waypoints=settings.findSave=settings.findAlerts=true; settings.threshold=4; server((w,p)->{
            int i=0;
            for (var b:List.of(Blocks.CHEST,Blocks.FURNACE,Blocks.BARREL,Blocks.CRAFTING_TABLE,Blocks.HOPPER,Blocks.BREWING_STAND,Blocks.CHEST,Blocks.BLAST_FURNACE,Blocks.ENCHANTING_TABLE,Blocks.ANVIL)) w.setBlockState(home.add(-3+2*(i%4),0,8+2*(i++/4)),b.getDefaultState());
        }); });
        until("find saved",600,()->waypoints.points().stream().anyMatch(p->p.name.startsWith("Base ")),()->{});
        step("find check",60,()->{});
        shot("51-find");
        step("find once",5,()->{ long n=waypoints.points().stream().filter(p->p.name.startsWith("Base ")).count(); expect(n==1,"a new base is saved as one waypoint: "+n); });
        step("death",20,()->{ stand(GameMode.SURVIVAL,6000); settings.waypoints=settings.wayDeath=true; server((w,p)->p.damage(w,w.getDamageSources().genericKill(),1000)); });
        step("death check",20,()->{ expect(waypoints.points().stream().filter(p->p.name.equals(Waypoints.DEATH)).count()==1,"the place of death is saved"); c.player.requestRespawn(); c.setScreen(null); });
        step("modules over",20,()->{ drew("everything here"); while (!waypoints.points().isEmpty()) waypoints.remove(waypoints.points().getFirst()); stand(GameMode.CREATIVE,6000); });
    }
    private static final List<String> PACKS=List.of("none","everything","Flair","Elytra and Hit FX","Crystal FX","weather","aurora","sky tint","Block Highlight","Crosshair and Low Health","everything + list");
    private void pack(int which) {
        settings.allOff();
        settings.fxGuard=0; settings.fxQuality=2; settings.notifyModules=false;
        boolean all=which==1 || which==10;
        Hud.spot(Hud.MODULES).visible=which==10;
        if (all || which==2) settings.wings=settings.shards=settings.footprints=settings.trail=settings.halo=settings.ripples=settings.fireflies=true;
        if (all || which==3) settings.elytraFx=settings.hitFx=true;
        if (all || which==4) { settings.crystalFx=true; settings.crystalSize=100; settings.crystalSpin=100; }
        settings.aurora=all || which==6; settings.skyTint=all || which==7; settings.weather=all || which==5 ? 2 : 0; settings.weatherAmount=100;
        settings.ambience=all || which>=5 && which<=7;
        if (all || which==8) settings.blockGlide=true;
        if (all || which==9) { settings.crosshair=settings.pulse=true; }
        settings.zoom=all;
    }
    /** Every effect at once against none, taking turns so whatever else the computer does hits both alike, then each alone. */
    private void cost() {
        var ms=new double[PACKS.size()][3];
        var own=new double[PACKS.size()];
        step("cost scene",40,()->{
            stand(GameMode.CREATIVE,18000);
            settings.waypoints=false;
            // The list of what is on grows with every module. That is the HUD, not an effect.
            Hud.spot(Hud.MODULES).visible=false;
            c.options.getMaxFps().setValue(260); c.options.getEnableVsync().setValue(false);
            server((w,p)->{ for (int i=0;i<8;i++) { var e=new net.minecraft.entity.decoration.EndCrystalEntity(w,home.getX()-6.5+i*2,home.getY(),home.getZ()+8.5); e.setShowBottom(false); w.spawnEntity(e); } });
        });
        var turns=new ArrayList<int[]>();
        for (int round=0;round<3;round++) for (int k=0;k<PACKS.size();k++) turns.add(new int[]{k,round});
        for (var turn:turns) {
            int k=turn[0], r=turn[1];
            step("cost set",14,()->{ pack(k); c.options.setPerspective(Perspective.THIRD_PERSON_BACK); c.player.setYaw(0); c.player.setPitch(4); });
            step("cost run",26,()->{ if (settings.hitFx) { Fx.popped(c.player); Fx.popped(c.player); } frames=0; timing=true; });
            step("cost read",1,()->{
                timing=false;
                var each=new long[frames-1];
                for (int i=1;i<frames;i++) each[i-1]=FRAME[i]-FRAME[i-1];
                Arrays.sort(each);
                ms[k][r]=each[each.length/2]/1e6;
                own[k]=Fx.cost/1000;
            });
            if (r==0 && k==1) shot("49-everything");
        }
        step("cost result",2,()->{
            for (var each:ms) Arrays.sort(each);
            for (int k=0;k<PACKS.size();k++) System.out.printf(Locale.ROOT,"TOUR STATUS cost %-26s frame %.2f ms (%.2f to %.2f), world effects %.3f ms%n",PACKS.get(k),ms[k][1],ms[k][0],ms[k][2],own[k]);
            double off=ms[0][1], full=ms[1][1];
            expect(own[1]<1 && full-off<1.5,String.format(Locale.ROOT,"every effect at once: %.2f ms a frame (%.0f FPS) against %.2f ms (%.0f FPS) with none, effects themselves %.2f ms",full,1000/full,off,1000/off,own[1]));
            drew("everything at once");
            settings.allOff();
            Hud.spot(Hud.MODULES).visible=true;
            settings.notifyModules=true;
            c.options.getMaxFps().setValue(60);
        });
    }
    private void menus() {
        // Launch and menu.
        step("launch",1,()->{
            expect(settings.enabled().stream().allMatch(n->n.equals("Zoom") || n.equals("Freelook")) && c.currentScreen==null,"launch: only the hold keys on, menu closed: "+settings.enabled());
            expect(settings.menuOpen.isEmpty(),"launch: everything in the menu closed");
        });
        shot("00-launch-hud");
        step("open menu",20,()->c.setScreen(new ToolScreen()));
        step("menu closed panels",1,()->{ for (var n:List.of("PvP","Finders","Automation","Upkeep","Visuals","Configs","Settings")) expect(box(n)[3]==22,n+" starts closed"); });
        shot("01-closed");
        step("click Finders",20,()->title("Finders",0,0));
        step("Finders open",1,()->expect(box("Finders")[3]>80 && box("PvP")[3]==22,"clicking a category drops it open, alone"));
        shot("02-finders");
        // Right-click opens a module's settings; a left click would switch it.
        step("click module",20,()->rightClickAt(box("Finders")[0]+40,box("Finders")[1]+32));
        step("choices",2,()->expect(((List<?>)read(((List<?>)read(panelOf("Finders"),"cats")).getFirst(),"rows")).stream().noneMatch(x->x.toString().contains("name=Base Finder")),"no second on/off row"));
        step("module open",1,()->expect(settings.menuOpen.contains("Base Finder") && !settings.bases,"clicking a module opens its settings"));
        shot("03-base-finder");
        step("wheel",15,()->c.currentScreen.mouseScrolled(box("Finders")[0]+20,box("Finders")[1]+60,0,-5));
        step("wheel moved",1,()->expect((float)read(panelOf("Finders"),"at")>50 && (float)read(panelOf("PvP"),"at")==0,"a panel scrolls on its own"));
        step("switch",15,()->{ c.currentScreen.mouseScrolled(box("Finders")[0]+20,box("Finders")[1]+60,0,50); });
        step("switch click",10,()->{ clickAt(box("Finders")[0]+box("Finders")[2]-14,box("Finders")[1]+32); expect(settings.bases,"the small switch turns a module on"); settings.allOff(); });
        step("drag",15,()->{ int[] b=box("PvP"); before=b; title("PvP",150,90); });
        step("drag result",1,()->{ int[] b=box("PvP"); expect(Math.abs(b[0]-before[0]-150)<=6 && Math.abs(b[1]-before[1]-90)<=6 && b[3]==22,"dragging moves a category: "+Arrays.toString(before)+" to "+Arrays.toString(b)); });
        step("open dragged",20,()->title("PvP",0,0));
        step("dragged open",1,()->expect(box("PvP")[3]>60,"a moved category still opens"));
        shot("04-dragged");
        step("under",5,()->{
            // Where both lie on top of each other, only the one on top may react.
            int[] a=box("PvP"), f=box("Finders");
            settings.menuSpots.put("Finders",new int[]{Math.round(a[0]*10000f/c.currentScreen.width),Math.round((a[1]+30)*10000f/c.currentScreen.height)});
        });
        step("under click",15,()->{ var was=settings.enabled(); var open=settings.menuOpen.size(); int[] a=box("PvP"); title("PvP",0,0); title("PvP",0,0); rightClickAt(a[0]+40,a[1]+52); expect(settings.menuOpen.contains("Anchor Macro") && settings.enabled().equals(was),"only the panel on top is clicked"); });
        shot("05-overlap");
        step("kept",20,()->{ settings.save(folder.resolve("settings.json")); var back=Settings.read(folder.resolve("settings.json")); expect(back.menuSpots.containsKey("PvP") && back.menuOpen.isEmpty(),"places are saved, open panels are not"); settings.menuSpots.clear(); settings.menuOpen.clear(); });
        step("search",20,()->{ for (char ch:"tracers".toCharArray()) c.currentScreen.charTyped(new CharInput(ch,0)); });
        step("search result",1,()->expect(box("Finders")[3]>60 && ((List<?>)read(panelOf("PvP"),"cats")).isEmpty(),"typing finds settings in every category"));
        shot("06-search");
        step("search away",20,()->key(GLFW.GLFW_KEY_ESCAPE));
        step("search gone",1,()->expect(c.currentScreen!=null && box("PvP")[3]==22,"escape first clears the search"));
        step("all open",25,()->{ for (var n:Settings.PANELS) settings.menuOpen.add("panel:"+n); settings.menuPinned.add("Flair"); });
        shot("07-all-open");
        step("small",25,()->{ c.options.getGuiScale().setValue(3); c.onResolutionChanged(); });
        step("small fits",1,()->{ for (var n:Settings.PANELS) { int[] b=box(n); expect(b[0]>=0 && b[0]+b[2]<=c.currentScreen.width && b[1]+b[3]<=c.currentScreen.height,n+" fits a small screen "+Arrays.toString(b)); } });
        shot("08-small");
        step("wide",25,()->{ c.options.getGuiScale().setValue(1); c.onResolutionChanged(); });
        shot("09-wide");
        step("roomy",25,()->{ c.options.getGuiScale().setValue(2); c.onResolutionChanged(); settings.menuCompact=false; });
        shot("10-roomy");
        step("compact again",20,()->{ settings.menuCompact=true; settings.menuPinned.clear(); settings.menuOpen.clear(); settings.menuOpen.add("panel:Configs"); });
        // Presets, typed and clicked.
        step("type name",10,()->{
            settings.bases=settings.halo=true; settings.range=48;
            int[] b=box("Configs");
            // The first line of Configs is the name box, whatever its height.
            clickAt(b[0]+b[2]-30,b[1]+34);
            for (char ch:"Trip/ 1".toCharArray()) c.currentScreen.charTyped(new CharInput(ch,0));
            key(GLFW.GLFW_KEY_ENTER);
            expect(Presets.list(folder.resolve("presets")).equals(List.of("Trip 1")),"typed preset saved");
        });
        shot("05-preset-saved");
        step("load preset",5,()->{
            settings.allOff(); settings.range=100;
            press("Trip 1",0);
            expect(settings.bases && settings.halo && settings.range==48 && settings.menuOpen.contains("panel:Configs"),"preset loaded");
            press("Trip 1",2);
            expect(Presets.list(folder.resolve("presets")).size()==1,"one click does not delete");
            press("Trip 1",2);
            expect(Presets.list(folder.resolve("presets")).isEmpty(),"second click deletes");
            settings.allOff();
        });
        step("close menu",5,()->key(GLFW.GLFW_KEY_ESCAPE));
        step("menu closed",1,()->expect(c.currentScreen==null,"escape closes the menu"));
        if (!wanted("flair")) return;
        // Visuals, seen from behind while walking and jumping.
        step("flair",24,()->{
            settings.trail=settings.halo=settings.ripples=settings.fireflies=settings.infoStrip=settings.compass=settings.rainbow=true;
            c.options.setPerspective(Perspective.THIRD_PERSON_BACK);
            c.player.setPitch(20);
            c.options.forwardKey.setPressed(true);
            c.options.jumpKey.setPressed(true);
        });
        shot("06-flair-jump");
        step("land",8,()->c.options.jumpKey.setPressed(false));
        shot("07-flair-land");
        step("stop",20,()->{ c.options.forwardKey.setPressed(false); c.options.setPerspective(Perspective.FIRST_PERSON); });
        shot("08-flair-first-person");
        step("flair off",2,()->{
            var f=WorldFx.class.getDeclaredField("buffers"); f.setAccessible(true);
            var failed=FieldTools.class.getDeclaredField("worldFxFailed"); failed.setAccessible(true);
            expect(!failed.getBoolean(null),"world effects drew without errors");
            settings.allOff();
        });
    }
    private int[] before;
    private Object panelOf(String name) throws Exception { return ((Map<?,?>)field(c.currentScreen,"panels")).get(name); }
    private int[] box(String name) throws Exception { var p=panelOf(name); return new int[]{(int)read(p,"x"),(int)read(p,"y"),(int)read(p,"w"),(int)read(p,"h")}; }
    private void clickAt(double x,double y) {
        var at=new Click(x,y,new MouseInput(0,0));
        c.currentScreen.mouseClicked(at,false);
        c.currentScreen.mouseReleased(at);
    }
    private void rightClickAt(double x,double y) {
        var at=new Click(x,y,new MouseInput(1,0));
        c.currentScreen.mouseClicked(at,false);
        c.currentScreen.mouseReleased(at);
    }
    private Object row(String category,String name) throws Exception {
        for (var cat:(List<?>)call("categories")) if (read(cat,"name").equals(category))
            for (var r:(List<?>)read(cat,"rows")) if (read(r,"name").equals(name)) return r;
        throw new AssertionError("no row "+category+" / "+name);
    }
    /** The 1.0 interface in its states, saved as screenshots, with checks on what is persistent. */
    private void gallery() {
        step("gallery setup",30,()->{
            settings.allOff();
            settings.trigger=settings.autoTotem=settings.targetHud=settings.bases=settings.waypoints=settings.compass=settings.infoStrip=settings.autoTool=true;
            Hud.spot(Hud.INVENTORY).visible=true;
            server((w,p)->{
                var inv=p.getInventory();
                inv.setStack(0,new ItemStack(Items.NETHERITE_SWORD));
                inv.setStack(1,new ItemStack(Items.END_CRYSTAL,64));
                inv.setStack(2,new ItemStack(Items.OBSIDIAN,64));
                inv.setStack(3,new ItemStack(Items.TOTEM_OF_UNDYING,3));
                inv.setStack(4,new ItemStack(Items.GOLDEN_APPLE,16));
                inv.setStack(5,new ItemStack(Items.EXPERIENCE_BOTTLE,64));
                inv.setStack(40,new ItemStack(Items.TOTEM_OF_UNDYING));
            });
            waypoints.add("Spawn",home.add(30,0,-20),Waypoints.dimension(c));
        });
        step("gallery notes",12,()->{
            Notifications.post(Notifications.Kind.CONFIG_LOADED,"Config loaded","PvP preset");
            Notifications.post(Notifications.Kind.WARNING,"Auto Totem","Totem popped · 2 left");
        });
        shot("29-hud");
        step("gallery menu",25,()->{
            c.setScreen(new ToolScreen());
            settings.menuOpen.addAll(List.of("panel:PvP","panel:Finders","panel:Appearance","Auto Totem","Theme"));
            settings.menuFavorites.add("Auto Totem");
            settings.moduleKeys.put("TriggerBot",GLFW.GLFW_KEY_R);
        });
        shot("29-clickgui");
        step("gallery dropdown",12,()->{ var r=row("Theme","Theme"); int[] b=box("Appearance"); call("openDropdown",r,"Theme:0",b[0]+b[2]-110,b[1]+64,110); });
        shot("29-dropdown");
        step("gallery picker",12,()->{ settings.menuOpen.clear(); settings.menuOpen.addAll(List.of("panel:Appearance","Theme")); call("closeDropdown");
            var r=row("Theme","Primary accent"); int[] b=box("Appearance"); call("openPicker",r,"Theme:1",b[0]+20,b[1]+80); });
        shot("29-color-picker");
        step("gallery search",15,()->{ call("openPicker",row("Theme","Primary accent"),"Theme:1",0,0);
            for (char ch:"aim".toCharArray()) c.currentScreen.charTyped(new CharInput(ch,0)); });
        shot("29-search");
        step("gallery filter",15,()->{ key(GLFW.GLFW_KEY_ESCAPE); key(GLFW.GLFW_KEY_TAB); });
        shot("29-filter-enabled");
        step("gallery filter back",5,()->{ for (int i=0;i<3;i++) key(GLFW.GLFW_KEY_TAB); settings.menuOpen.addAll(List.of("panel:PvP","panel:Visuals","panel:Upkeep","TriggerBot")); });
        for (var theme:Theme.BUILT_IN.keySet()) {
            step("theme "+theme,22,()->Theme.choose(theme));
            shot("29-theme-"+theme.toLowerCase(Locale.ROOT));
        }
        step("theme back",22,()->Theme.choose("Midnight"));
        step("gallery editor",25,()->c.setScreen(new HudEditor(c.currentScreen)));
        shot("29-hud-editor");
        step("gallery editor grid",10,()->{ settings.hudGrid=true; });
        shot("29-hud-editor-grid");
        step("gallery scales",25,()->{ settings.hudGrid=false; c.setScreen(new ToolScreen()); c.options.getGuiScale().setValue(3); c.onResolutionChanged(); });
        shot("29-gui-scale-3");
        step("gallery scale fits",1,()->{ for (var n:Settings.PANELS) { int[] b=box(n); if (b[2]>0) expect(b[0]>=0 && b[0]+b[2]<=c.currentScreen.width && b[1]+b[3]<=c.currentScreen.height,n+" fits at GUI scale 3 "+Arrays.toString(b)); } });
        step("gallery scale 4",25,()->{ c.options.getGuiScale().setValue(4); c.onResolutionChanged(); });
        shot("29-gui-scale-4");
        step("gallery scale 1",25,()->{ c.options.getGuiScale().setValue(1); c.onResolutionChanged(); });
        shot("29-gui-scale-1");
        step("gallery persist",5,()->{
            c.options.getGuiScale().setValue(2); c.onResolutionChanged();
            Theme.choose("Ocean");
            settings.palette.radius=12;
            Hud.spot(Hud.WATERMARK).x=.25f; Hud.spot(Hud.WATERMARK).scale=120;
            settings.notifyCorner=1; settings.menuWidth=110;
            settings.save(folder.resolve("settings.json"));
            var back=Settings.read(folder.resolve("settings.json"));
            expect(back.theme.equals("Ocean") && back.palette.radius==12 && back.palette.accent==settings.palette.accent,"theme and palette persist");
            expect(Math.abs(back.hud.get(Hud.WATERMARK).x-.25f)<.001f && back.hud.get(Hud.WATERMARK).scale==120,"HUD layout persists");
            expect(back.notifyCorner==1 && back.menuWidth==110 && back.menuFavorites.contains("Auto Totem") && back.moduleKeys.get("TriggerBot")==GLFW.GLFW_KEY_R,"interface preferences, favorites and module keys persist");
            var json=Theme.export();
            Theme.choose("Midnight");
            Theme.importFrom(json);
            expect(settings.palette.radius==12 && settings.palette.accent==Theme.BUILT_IN.get("Ocean").accent,"a theme survives export and import");
            expect(Hud.saveLayout("Gallery").startsWith("Saved") && Hud.layoutNames().contains("Gallery"),"HUD layout saves");
            Hud.resetAll();
            expect(Hud.loadLayout("Gallery").startsWith("Loaded") && Hud.spot(Hud.WATERMARK).scale==120,"HUD layout loads");
            Hud.deleteLayout("Gallery");
        });
        step("gallery motion",25,()->{ settings.reducedMotion=true; settings.performanceMode=true; Theme.choose("Monochrome"); });
        shot("29-performance-mode");
        step("gallery done",5,()->{ settings.reducedMotion=settings.performanceMode=false; Theme.choose("Midnight"); key(GLFW.GLFW_KEY_ESCAPE); });
        step("gallery closed",8,()->expect(c.currentScreen==null,"escape closes the menu"));
    }
    /** Press a category's title, move the mouse by this much, and let go. */
    private void title(String name,int dx,int dy) throws Exception {
        int[] b=box(name);
        double x=b[0]+30, y=b[1]+10;
        c.currentScreen.mouseClicked(new Click(x,y,new MouseInput(0,0)),false);
        for (int i=1;i<=5 && (dx!=0 || dy!=0);i++) c.currentScreen.mouseDragged(new Click(x+dx*i/5.0,y+dy*i/5.0,new MouseInput(0,0)),dx/5.0,dy/5.0);
        c.currentScreen.mouseReleased(new Click(x+dx,y+dy,new MouseInput(0,0)));
    }
    private Object call(String name,Object... args) throws Exception {
        for (var m:ToolScreen.class.getDeclaredMethods()) if (m.getName().equals(name) && m.getParameterCount()==args.length) { m.setAccessible(true); return m.invoke(c.currentScreen,args); }
        throw new AssertionError("no method "+name);
    }
    /** A pill on the Waypoints card, by the start of its row's name. */
    private void way(String row,int pill) throws Exception {
        for (var r:(List<?>)call("waypointRows",settings)) if (String.valueOf(read(r,"name")).startsWith(row)) { ((Runnable)read(((List<?>)read(r,"pills")).get(pill),"run")).run(); return; }
        throw new AssertionError("no waypoint row "+row);
    }
    private void write(String box,String text) throws Exception {
        var on=ToolScreen.class.getDeclaredField("typing"); on.setAccessible(true); on.setBoolean(c.currentScreen,true);
        var to=ToolScreen.class.getDeclaredField("typingFor"); to.setAccessible(true); to.set(c.currentScreen,box);
        for (char ch:text.toCharArray()) c.currentScreen.charTyped(new CharInput(ch,0));
    }
    private void waypointSteps() {
        step("way setup",30,()->{ if (c.currentScreen!=null) c.setScreen(null); settings.allOff(); server((w,p)->{ p.changeGameMode(GameMode.SURVIVAL); p.requestTeleport(home.getX()+.5,home.getY(),home.getZ()+.5); p.setYaw(0); }); });
        step("way key",10,()->net.minecraft.client.option.KeyBinding.onKeyPressed(net.minecraft.client.util.InputUtil.Type.KEYSYM.createFromCode(GLFW.GLFW_KEY_N)));
        step("way key result",1,()->expect(waypoints.points().size()==1 && settings.waypoints && waypoints.points().getFirst().pos().equals(c.player.getBlockPos()),"N saves where you stand"));
        step("way more",20,()->{
            String dim=Waypoints.dimension(c);
            c.player.setYaw(0); c.player.setPitch(0);
            waypoints.add("Ahead",home.add(0,0,24),dim);
            waypoints.add("To the right",home.add(-14,0,24),dim);
            waypoints.add("Far away",home.add(900,0,2600),dim);
            waypoints.add("Behind",home.add(0,0,-30),dim);
            waypoints.add("Elsewhere",home.add(2,0,20),"minecraft:the_nether");
            settings.compass=true;
        });
        step("way labels",1,()->{
            int w=c.getWindow().getScaledWidth(), h=c.getWindow().getScaledHeight();
            var eye=c.player.getEyePos();
            var mid=Overlay.onScreen(c,eye.add(0,0,24),w,h);
            var right=Overlay.onScreen(c,eye.add(-14,0,24),w,h);
            var up=Overlay.onScreen(c,eye.add(0,6,24),w,h);
            expect(mid!=null && Math.abs(mid[0]-w/2)<=2 && Math.abs(mid[1]-h/2)<=2,"label straight ahead is at the crosshair: "+Arrays.toString(mid)+" of "+w+"x"+h);
            expect(right!=null && right[0]>w/2+20 && up!=null && up[1]<h/2-20,"labels right and above are on the right side");
            expect(Overlay.onScreen(c,eye.add(0,0,-30),w,h)==null,"nothing drawn for places behind");
            expect(waypoints.near(c.player.getBlockPos(),Waypoints.dimension(c),0).stream().noneMatch(p->p.name.equals("Elsewhere")),"other dimension stays hidden");
        });
        shot("20-waypoints");
        step("way look far",10,()->{ c.player.setYaw((float)Math.toDegrees(Math.atan2(-900,2600))); c.player.setPitch(-4); });
        shot("21-waypoints-far");
        step("way menu",20,()->{ settings.menuOpen.addAll(List.of("panel:Finders","Waypoints")); c.setScreen(new ToolScreen()); });
        shot("22-waypoint-menu");
        step("way typed",5,()->{ write("waypoint","Iron§ farm"); call("saveWaypoint",home.add(6,0,6),""); });
        step("way typed result",1,()->expect(waypoints.points().getLast().name.equals("Iron farm"),"typed name used: "+waypoints.points().getLast().name));
        step("way edit",5,()->{ way("Iron farm",1); write("waypoint"," 2"); });
        shot("23-waypoint-edit");
        step("way edit result",5,()->{ expect(waypoints.points().getLast().name.equals("Iron farm 2"),"renamed: "+waypoints.points().getLast().name); key(GLFW.GLFW_KEY_ENTER); });
        step("way delete",2,()->{ way("Behind",2); expect(waypoints.points().size()==7,"one click does not delete a waypoint"); way("Behind",2); expect(waypoints.points().size()==6,"second click deletes it"); });
        shot("24-waypoint-tab");
        step("way go",3,()->{ way("Ahead",0); expect(c.currentScreen==null && navigator.active(),"Go starts the Path Finder and closes the menu"); });
        steps.add(new Step("way walk",()->{},5,()->!navigator.active(),400));
        step("way arrived",30,()->expect(c.player.getBlockPos().getManhattanDistance(home.add(0,0,24))<=1,"walked to the waypoint: "+c.player.getBlockPos().toShortString()+" · "+navigator.status()));
        step("way reload",2,()->{ waypoints.close(); waypoints.load("world:Tour"); expect(waypoints.points().size()==6 && waypoints.points().stream().anyMatch(p->p.name.equals("Iron farm 2")),"saved to a file and read back: "+waypoints.points().size()); });
        step("way done",5,()->{ settings.allOff(); while (!waypoints.points().isEmpty()) waypoints.remove(waypoints.points().getFirst()); server((w,p)->p.changeGameMode(GameMode.CREATIVE)); });
    }
    /** Everything here happens standing still: no building, digging module or walking. */
    private void upkeepSteps() {
        var attack=c.options.attackKey;
        step("up setup",40,()->{ if (c.currentScreen!=null) c.setScreen(null); settings.allOff(); settings.menuOpen.clear(); server((w,p)->{
            w.getServer().setDifficulty(Difficulty.NORMAL,true);
            p.changeGameMode(GameMode.SURVIVAL);
            p.requestTeleport(home.getX()+.5,home.getY(),home.getZ()+.5);
            w.setBlockState(home.add(0,1,2),Blocks.CHEST.getDefaultState());
            var inv=p.getInventory();
            inv.clear();
            inv.setStack(0,new ItemStack(Items.DIAMOND_SWORD)); inv.setStack(1,new ItemStack(Items.ROTTEN_FLESH,9)); inv.setStack(2,new ItemStack(Items.GOLDEN_APPLE,3)); inv.setStack(3,new ItemStack(Items.STONE,20));
            inv.setStack(20,new ItemStack(Items.BREAD,5));
            p.getHungerManager().setFoodLevel(12);
        }); });
        step("up look",10,()->{ c.player.getInventory().setSelectedSlot(0); c.player.setYaw(0); c.player.setPitch(0); });
        step("up eat",5,()->{ expect(c.crosshairTarget instanceof net.minecraft.util.hit.BlockHitResult h && c.world.getBlockState(h.getBlockPos()).isOf(Blocks.CHEST),"a chest is right in front"); settings.autoEat=true; });
        step("up eating",1,()->expect(eater.active() && c.player.isUsingItem() && c.currentScreen==null,"eats instead of opening the chest: "+eater.status()));
        shot("30-eating");
        steps.add(new Step("up eaten",()->{},40,()->!eater.active(),120));
        step("up eaten result",30,()->{});
        step("up eaten check",1,()->{
            var inv=c.player.getInventory();
            expect(c.player.getHungerManager().getFoodLevel()==17 && inv.getStack(20).isOf(Items.BREAD) && inv.getStack(20).getCount()==4,"ate one bread, the rest is back in its place: "+c.player.getHungerManager().getFoodLevel()+" "+inv.getStack(20));
            expect(inv.getSelectedSlot()==0 && inv.getStack(0).isOf(Items.DIAMOND_SWORD) && inv.getStack(1).getCount()==9 && inv.getStack(2).getCount()==3 && !c.options.useKey.isPressed(),"sword in hand, rotten flesh and golden apples untouched");
        });
        step("up no food",50,()->server((w,p)->{ p.getInventory().setStack(20,ItemStack.EMPTY); p.getHungerManager().setFoodLevel(5); }));
        step("up no food check",1,()->{ expect(!eater.active() && c.player.getInventory().getStack(1).getCount()==9,"stays hungry rather than eat rotten flesh or golden apples"); settings.autoEat=false; });
        // Tools, on obsidian: it doesn't break in the second or so this takes.
        step("up tools",20,()->server((w,p)->{
            w.setBlockState(home.add(0,1,2),Blocks.OBSIDIAN.getDefaultState());
            p.getHungerManager().setFoodLevel(20);
            p.getInventory().setStack(5,new ItemStack(Items.DIAMOND_PICKAXE));
        }));
        step("up tool hold",4,()->{ settings.autoTool=true; AutoEat.press(attack,true); });
        step("up tool held",1,()->expect(c.player.getInventory().getSelectedSlot()==5,"Auto Tool takes the pickaxe: slot "+c.player.getInventory().getSelectedSlot()));
        step("up tool off",16,()->AutoEat.press(attack,false));
        step("up tool back",1,()->expect(c.player.getInventory().getSelectedSlot()==0,"and goes back to the sword"));
        step("up worn",20,()->{ settings.autoTool=false; settings.toolSaver=true; c.player.getInventory().setSelectedSlot(5); server((w,p)->{ var pick=new ItemStack(Items.DIAMOND_PICKAXE); pick.setDamage(pick.getMaxDamage()-6); p.getInventory().setStack(5,pick); }); });
        step("up saver",6,()->AutoEat.press(attack,true));
        step("up saver stops",1,()->expect(!attack.isPressed() && !c.interactionManager.isBreakingBlock() && c.world.getBlockState(home.add(0,1,2)).isOf(Blocks.OBSIDIAN),"Tool Saver stops a worn pickaxe"));
        shot("31-tool-saver");
        step("up spare",20,()->server((w,p)->p.getInventory().setStack(25,new ItemStack(Items.IRON_PICKAXE))));
        step("up spare hold",4,()->AutoEat.press(attack,true));
        step("up spare weak",1,()->{ expect(!attack.isPressed(),"an iron pickaxe can't take over on obsidian"); });
        step("up spare good",20,()->server((w,p)->p.getInventory().setStack(26,new ItemStack(Items.NETHERITE_PICKAXE))));
        step("up spare hold 2",4,()->AutoEat.press(attack,true));
        step("up spare used",3,()->{ expect(attack.isPressed() && c.player.getMainHandStack().isOf(Items.NETHERITE_PICKAXE),"a good spare takes over: "+c.player.getMainHandStack()); AutoEat.press(attack,false); settings.toolSaver=false; });
        // The queue, with waiting only.
        step("up queue add",5,()->{
            c.setScreen(new ToolScreen());
            waypoints.add("Home",home,Waypoints.dimension(c));
        });
        step("up queue steps",5,()->{
            call("addDig");
            expect(queue.steps().isEmpty(),"no dig step without corners");
            call("addBuild");
            expect(queue.steps().isEmpty(),"no build step without a schematic");
            call("nextPoint",1); call("addWalk");
            settings.digCorner(home.add(1,-3,1),true); settings.digCorner(home.add(4,-1,4),false);
            call("addDig");
            for (int i=0;i<2;i++) queue.add(new TaskQueue.Step(TaskQueue.Kind.WAIT,"Wait 1 s","",null,null,1));
            expect(queue.steps().stream().map(TaskQueue.Step::label).toList().equals(List.of("Walk to Home","Dig 4 × 3 × 4","Wait 1 s","Wait 1 s")),"steps added from the menu: "+queue.steps().stream().map(TaskQueue.Step::label).toList());
            settings.menuOpen.addAll(List.of("panel:Automation","Task Queue","panel:Upkeep","Auto Eat"));
        });
        step("up queue look",20,()->{});
        shot("32-task-queue");
        step("up queue run",30,()->{ queue.remove(0); queue.remove(0); settings.navX=77; settings.navSet=true; call("startQueue"); expect(queue.running() && c.currentScreen==null,"Start closes the menu and runs the queue"); });
        shot("33-queue-running");
        steps.add(new Step("up queue wait",()->{},5,()->!queue.running(),200));
        step("up queue done",1,()->expect(queue.state()==TaskQueue.State.DONE && settings.navX==77 && !navigator.active() && !digger.running(),"both waits done in order: "+queue.status()));
        step("up clean",20,()->{ queue.clear(); settings.navSet=settings.digASet=settings.digBSet=false; settings.allOff(); while (!waypoints.points().isEmpty()) waypoints.remove(waypoints.points().getFirst());
            server((w,p)->{ w.setBlockState(home.add(0,1,2),Blocks.AIR.getDefaultState()); w.getServer().setDifficulty(Difficulty.PEACEFUL,true); p.getInventory().clear(); p.changeGameMode(GameMode.CREATIVE); }); });
    }
    private void builds() {
        if (wanted("upkeep")) upkeepSteps();
        if (wanted("waypoints")) waypointSteps();
        traced=0;
        survival("survival house, vanilla rules",home.add(4,0,4),this::house,true,3600);
        shot("11-survival-house");
        survival("survival house, fast mode",home.add(-10,0,4),this::house,false,2400);
        // The same build over and over ends in different places, also on its own closed roof.
        if (!System.getProperty("foundation.tour.only","").isEmpty()) for (int again=1;again<=4;again++) { survival("repeat house "+again,home.add(-30,0,10*again),this::house,false,2400); survival("repeat vanilla "+again,home.add(-44,0,10*again),this::house,true,3600); }
        shulkers("shulker house, vanilla rules",home.add(14,0,14),true,3600);
        shulkers("shulker house, fast mode",home.add(14,0,26),false,2400);
        // Paused with the box open: it is broken and picked up after resuming. No free slot: it says so instead.
        if (wanted("shulker pause")) {
            shulkers("shulker pause kit",home.add(26,0,14),true,3600);
            steps.removeLast(); steps.removeLast();
            steps.add(new Step("shulker pause",()->start(plan(()->solid(3,2,1,"minecraft:stone"),home.add(26,0,14),false),true),5,()->builder.status().startsWith("Taking"),600));
            step("pause it",30,()->builder.pause("Paused"));
            step("resume it",2,()->{ expect(c.currentScreen==null && boxesCarried()==2,"pausing closes the box"); builder.start(c,true); });
            until("after the pause",1200,this::finished,()->{});
            step("pause result",1,()->{ result("shulker pause",0); expect(boxesCarried()==3,"box picked up after a pause, "+boxesCarried()); });
            step("fill up",20,()->server((w,p)->{ for (int s=0;s<36;s++) if (!BoxRestock.isBox(p.getInventory().getStack(s))) p.getInventory().setStack(s,new ItemStack(Items.STICK,64)); }));
            steps.add(new Step("full inventory",()->start(plan(()->solid(2,1,1,"minecraft:glass"),home.add(26,0,20),false),true),5,()->builder.status().startsWith("Free an"),300));
            step("full result",1,()->{ expect(builder.running() && boxesCarried()==3,"waits for a free slot: "+builder.status()); builder.cancel(); });
        }
        survival("survival cottage",home.add(14,0,-4),this::cottage,true,6000);
        shot("12-survival-cottage");
        survival("survival tower",home.add(4,0,-10),()->solid(2,7,2,"minecraft:stone"),true,2400);
        survival("survival long wall",home.add(-10,0,-8),()->solid(9,4,1,"minecraft:oak_planks"),true,3000);
        if (wanted("survival no spare blocks")) {
            step("bare kit",30,()->server((w,p)->{ p.changeGameMode(GameMode.SURVIVAL); p.getInventory().clear(); p.getInventory().setStack(9,new ItemStack(Items.STONE,28)); }));
            steps.add(new Step("survival no spare blocks",()->start(plan(()->solid(2,7,2,"minecraft:stone"),home.add(4,0,-20),false),true),5,()->builder.status().startsWith("Carry") || finished(),1200));
            step("give dirt",30,()->{ expect(builder.running() && builder.status().startsWith("Carry") && builder.skipped()==0,"asks for spare blocks: "+builder.status()+" "+builder.progressText()); server((w,p)->p.getInventory().setStack(20,new ItemStack(Items.DIRT,32))); });
            until("survival goes on with dirt",2400,this::finished,()->{});
            step("no spare result",1,()->{ result("survival tower after getting dirt",0); });
        }
        step("creative",30,()->server((w,p)->{ p.changeGameMode(GameMode.CREATIVE); p.getInventory().clear(); }));
        // A closed stone hut around the player, with a door: the way out is on foot.
        if (wanted("creative house, vanilla rules")) step("hut",30,()->server((w,p)->{
            var o=home.add(-4,0,26);
            for (int x=-2;x<=2;x++) for (int z=-2;z<=2;z++) for (int y=0;y<4;y++) w.setBlockState(o.add(x,y,z),(Math.abs(x)==2 || Math.abs(z)==2 || y==3 ? Blocks.STONE : Blocks.AIR).getDefaultState());
            var door=Blocks.OAK_DOOR.getDefaultState().with(net.minecraft.state.property.Properties.HORIZONTAL_FACING,Direction.EAST);
            set(w,o.add(2,0,0),door); set(w,o.add(2,1,0),door.with(net.minecraft.state.property.Properties.DOUBLE_BLOCK_HALF,net.minecraft.block.enums.DoubleBlockHalf.UPPER));
            p.requestTeleport(o.getX()+.5,o.getY(),o.getZ()+.5);
        }));
        build("creative house, vanilla rules",true,false,home.add(4,0,14),this::house,2400,0);
        step("damage house",20,()->server((w,p)->{
            w.setBlockState(home.add(4,1,14),Blocks.AIR.getDefaultState());
            w.setBlockState(home.add(6,3,18),Blocks.AIR.getDefaultState());
        }));
        build("resume damaged house",true,false,home.add(4,0,14),this::house,600,50);
        build("creative house, fast mode",false,false,home.add(-10,0,14),this::house,1200,0);
        if (wanted("creative again")) for (int again=1;again<=6;again++) build("creative again "+again,false,false,home.add(-60,0,12*again),this::house,1200,0);
        step("view",20,()->{ server((w,p)->p.requestTeleport(home.getX()+12.5,home.getY()+3,home.getZ()+12.5)); c.player.setYaw(135); c.player.setPitch(15); });
        shot("10-houses");
    }
    private static ItemStack box(Item box,ItemStack... contents) {
        var s=new ItemStack(box);
        s.set(net.minecraft.component.DataComponentTypes.CONTAINER,net.minecraft.component.type.ContainerComponent.fromStacks(List.of(contents)));
        return s;
    }
    private int boxesCarried() {
        int n=0;
        for (int s=0;s<36;s++) if (BoxRestock.isBox(c.player.getInventory().getStack(s))) n++;
        return n;
    }
    /** Everything for the house is in three shulker boxes; the inventory has only tools. */
    private void shulkers(String name,BlockPos at,boolean natural,int limit) {
        if (!wanted(name)) return;
        step("box kit",30,()->server((w,p)->{
            p.changeGameMode(GameMode.SURVIVAL);
            var inv=p.getInventory();
            inv.clear();
            inv.setStack(0,new ItemStack(Items.DIAMOND_SWORD));
            inv.setStack(1,new ItemStack(Items.IRON_PICKAXE));
            inv.setStack(12,box(Items.SHULKER_BOX,new ItemStack(Items.OAK_PLANKS,40),new ItemStack(Items.STONE,64),new ItemStack(Items.DIRT,64),new ItemStack(Items.DIAMOND,5)));
            inv.setStack(13,box(Items.BLUE_SHULKER_BOX,new ItemStack(Items.OAK_LOG,20),new ItemStack(Items.OAK_SLAB,32),new ItemStack(Items.OAK_DOOR)));
            inv.setStack(14,box(Items.RED_SHULKER_BOX,new ItemStack(Items.GLASS,2),new ItemStack(Items.OAK_STAIRS,3),new ItemStack(Items.CHEST),new ItemStack(Items.TORCH,4)));
        }));
        steps.add(new Step(name,()->start(plan(this::house,at,false),natural),5,this::finished,limit));
        step(name+" result",1,()->{
            result(name,0);
            expect(boxesCarried()==3,name+": all 3 boxes carried again, "+boxesCarried());
            int diamonds=0;
            for (int s=0;s<36;s++) diamonds+=BoxRestock.holds(c.player.getInventory().getStack(s),Items.DIAMOND);
            expect(diamonds==5,name+": other contents left in the box, "+diamonds+" of 5 diamonds");
        });
    }
    private static boolean wanted(String name) { return java.util.regex.Pattern.compile(System.getProperty("foundation.tour.only","")).matcher(name).find(); }
    private void survival(String name,BlockPos at,Shape shape,boolean natural,int limit) {
        if (!wanted(name)) return;
        step("kit",30,()->server((w,p)->{
            p.changeGameMode(GameMode.SURVIVAL);
            p.getInventory().clear();
            p.getInventory().setStack(0,new ItemStack(Items.DIAMOND_SWORD));
            p.getInventory().setStack(1,new ItemStack(Items.BREAD,16));
            int s=9;
            for (var stack:List.of(new ItemStack(Items.OAK_PLANKS,64),new ItemStack(Items.STONE,64),new ItemStack(Items.OAK_LOG,64),
                new ItemStack(Items.OAK_SLAB,32),new ItemStack(Items.OAK_DOOR,1),new ItemStack(Items.OAK_STAIRS,40),new ItemStack(Items.COBBLESTONE,64),new ItemStack(Items.CRAFTING_TABLE),new ItemStack(Items.FURNACE),new ItemStack(Items.CHEST,1),
                new ItemStack(Items.TORCH,4),new ItemStack(Items.GLASS,8),new ItemStack(Items.DIRT,64))) p.getInventory().setStack(s++,stack);
        }));
        steps.add(new Step(name,()->start(plan(shape,at,false),natural),5,this::finished,limit));
        step(name+" result",1,()->{
            int left=((Collection<?>)built("scaffold")).size();
            result(name,0);
            expect(left==0,name+": pillars removed, "+left+" left "+(left==0 ? "" : built("scaffold")+" from "+c.player.getEntityPos()));
            expect(c.player.getInventory().getStack(0).isOf(Items.DIAMOND_SWORD),name+": sword stays");
        });
    }

    // ---- Path Finder course
    private interface Lane { void build(ServerWorld w,BlockPos o); }
    private int laneNo, flightTrace;
    private double peak, landedShort=-1;
    /** The biggest turn of the view in one tick during a flight. */
    private float jerkPitch, jerkYaw, lastPitch, lastYaw;
    private boolean sawFlight, flightShot, airborneLast;
    private final double[] lowest={20};
    private String navStatus="";
    private static void set(ServerWorld w,BlockPos p,BlockState s) { w.setBlockState(p,s,Block.NOTIFY_LISTENERS|Block.FORCE_STATE); }
    /** A corridor one wide and 16 long with high walls, so the obstacle can't be walked around. */
    private static void corridor(ServerWorld w,BlockPos o,int width) {
        for (int x=-1;x<=17;x++) for (int y=-2;y<6;y++) for (int z : new int[]{-1,width}) set(w,o.add(x,y,z),Blocks.REINFORCED_DEEPSLATE.getDefaultState());
        for (int x : new int[]{-2,17}) for (int y=0;y<6;y++) for (int z=-1;z<=width;z++) set(w,o.add(x,y,z),Blocks.REINFORCED_DEEPSLATE.getDefaultState());
    }
    private static void lava(ServerWorld w,BlockPos o,int from,int to,int width) {
        for (int x=from;x<=to;x++) for (int z=0;z<width;z++) {
            set(w,o.add(x,-1,z),Blocks.AIR.getDefaultState()); set(w,o.add(x,-2,z),Blocks.AIR.getDefaultState()); set(w,o.add(x,-3,z),Blocks.LAVA.getDefaultState());
        }
    }
    private void lane(String name,int blocks,BlockPos goal,boolean reachable,Lane lane) {
        var o=home.add(6,0,10+laneNo++*8);
        if (!java.util.regex.Pattern.compile(System.getProperty("foundation.tour.only","")).matcher(name).find()) return;
        step("respawn",25,()->{ if (!c.player.isAlive()) { c.player.requestRespawn(); c.setScreen(null); } });
        step("set up "+name,30,()->{
            settings.navLeap=name.contains("leap");
            settings.navElytra=settings.navElytraSwap=true; settings.navElytraFrom=200; settings.navElytraHeight=32;
            server((w,p)->{
                p.changeGameMode(GameMode.SURVIVAL);
                p.setHealth(20);
                p.getInventory().clear();
                p.getInventory().setStack(0,new ItemStack(Items.DIAMOND_SWORD));
                if (name.startsWith("elytra")) {
                    p.equipStack(net.minecraft.entity.EquipmentSlot.CHEST,new ItemStack(Items.DIAMOND_CHESTPLATE));
                    p.getInventory().setStack(20,new ItemStack(Items.ELYTRA));
                    if (!name.contains("no rockets")) p.getInventory().setStack(21,new ItemStack(Items.FIREWORK_ROCKET,32));
                }
                if (name.startsWith("mine")) p.getInventory().setStack(22,new ItemStack(Items.IRON_PICKAXE));
                if (name.startsWith("mine")) { p.getInventory().setStack(0,new ItemStack(Items.DIAMOND_SWORD)); for (int s=1;s<9;s++) p.getInventory().setStack(s,new ItemStack(Items.BREAD)); p.getInventory().setStack(8,new ItemStack(Items.TORCH)); }
                if (blocks>0) p.getInventory().setStack(20,new ItemStack(Items.COBBLESTONE,blocks));
                p.requestTeleport(o.getX()+.5,o.getY(),o.getZ()+.5);
                lane.build(w,o);
            });
        });
        var to=o.add(goal);
        steps.add(new Step(name,()->{
            settings.navX=to.getX(); settings.navY=to.getY(); settings.navZ=to.getZ(); settings.navSet=true;
            lowest[0]=20;
            peak=c.player.getY();
            sawFlight=false;
            jerkPitch=jerkYaw=0;
            landedShort=-1;
            began=System.nanoTime();
            navigator.start(c);
        },3,()->!navigator.active(),1500));
        step(name+" result",2,()->{
            var at=c.player.getEntityPos();
            boolean there=at.distanceTo(new Vec3d(to.getX()+.5,to.getY(),to.getZ()+.5))<1;
            expect(there==reachable && (reachable ? navigator.status().startsWith("Arrived") : navigator.status().startsWith("No way")) && lowest[0]>=20,
                String.format(Locale.ROOT,"%s: %s, %.1fs, health %.0f, placed %d, mined %d, at %.1f %.1f %.1f of %s",name,navigator.status(),(System.nanoTime()-began)/1e9,lowest[0],
                    navigator.placed(),navigator.mined(),at.x-o.getX(),at.y-o.getY(),at.z-o.getZ(),goal.toShortString()));
            if (navigator.active()) navigator.stop("test over");
        });
    }
    private void paths() {
        var stone=Blocks.STONE.getDefaultState();
        var end=new BlockPos(15,0,0);
        lane("open diagonal",0,new BlockPos(20,0,-9),true,(w,o)->{});
        lane("steps and slabs",0,end,true,(w,o)->{
            corridor(w,o,1);
            set(w,o.add(3,0,0),Blocks.STONE_SLAB.getDefaultState()); set(w,o.add(4,0,0),stone); set(w,o.add(5,0,0),stone); set(w,o.add(5,1,0),Blocks.STONE_SLAB.getDefaultState());
            set(w,o.add(6,0,0),stone); set(w,o.add(6,1,0),stone); set(w,o.add(7,0,0),stone); set(w,o.add(9,0,0),Blocks.SNOW.getDefaultState().with(net.minecraft.state.property.Properties.LAYERS,4));
            set(w,o.add(11,0,0),Blocks.OAK_STAIRS.getDefaultState().with(net.minecraft.state.property.Properties.HORIZONTAL_FACING,Direction.EAST)); set(w,o.add(12,0,0),stone);
        });
        lane("maze",0,new BlockPos(15,0,4),true,(w,o)->{
            corridor(w,o,5);
            for (int x=2;x<15;x+=2) for (int z=0;z<5;z++) if (z!=(x%4==0 ? 0 : 4)) for (int y=0;y<3;y++) set(w,o.add(x,y,z),stone);
        });
        lane("door and gate",0,end,true,(w,o)->{
            corridor(w,o,1);
            var door=Blocks.OAK_DOOR.getDefaultState().with(net.minecraft.state.property.Properties.HORIZONTAL_FACING,Direction.EAST);
            set(w,o.add(4,0,0),door); set(w,o.add(4,1,0),door.with(net.minecraft.state.property.Properties.DOUBLE_BLOCK_HALF,net.minecraft.block.enums.DoubleBlockHalf.UPPER));
            set(w,o.add(4,2,0),stone);
            set(w,o.add(9,0,0),Blocks.OAK_FENCE_GATE.getDefaultState().with(net.minecraft.state.property.Properties.HORIZONTAL_FACING,Direction.WEST));
        });
        // Starting in the doorway itself, once with the closed panel ahead and once behind.
        for (var facing:List.of(Direction.EAST,Direction.WEST)) lane("from a doorway "+facing,0,new BlockPos(8,0,0),true,(w,o)->{
            corridor(w,o,1);
            var door=Blocks.OAK_DOOR.getDefaultState().with(net.minecraft.state.property.Properties.HORIZONTAL_FACING,facing);
            set(w,o,door); set(w,o.up(),door.with(net.minecraft.state.property.Properties.DOUBLE_BLOCK_HALF,net.minecraft.block.enums.DoubleBlockHalf.UPPER));
        });
        lane("ladders",0,end,true,(w,o)->{
            corridor(w,o,1);
            for (int y=0;y<4;y++) { set(w,o.add(6,y,0),stone); set(w,o.add(7,y,0),stone);
                set(w,o.add(5,y,0),Blocks.LADDER.getDefaultState().with(net.minecraft.state.property.Properties.HORIZONTAL_FACING,Direction.WEST));
                set(w,o.add(8,y,0),Blocks.LADDER.getDefaultState().with(net.minecraft.state.property.Properties.HORIZONTAL_FACING,Direction.EAST)); }
        });
        lane("water",0,end,true,(w,o)->{
            corridor(w,o,1);
            for (int x=4;x<=9;x++) { set(w,o.add(x,-1,0),Blocks.WATER.getDefaultState()); set(w,o.add(x,-2,0),Blocks.WATER.getDefaultState()); }
        });
        lane("bridge over lava",16,end,true,(w,o)->{ corridor(w,o,1); lava(w,o,4,8,1); });
        lane("narrow path over lava",0,new BlockPos(15,0,2),true,(w,o)->{
            corridor(w,o,3); lava(w,o,2,13,3);
            for (int x=2;x<=13;x++) set(w,o.add(x,-1,x<6 ? 0 : x<10 ? 1 : 2),stone);
            set(w,o.add(6,-1,0),stone); set(w,o.add(10,-1,1),stone);
        });
        lane("leap over lava",0,end,true,(w,o)->{ corridor(w,o,1); lava(w,o,5,5,1); lava(w,o,10,10,1); });
        lane("pillar over a wall",16,end,true,(w,o)->{ corridor(w,o,1); for (int y=0;y<3;y++) set(w,o.add(7,y,0),stone); });
        lane("wall appears on the way",0,new BlockPos(24,0,0),true,(w,o)->{});
        lane("no way",0,end,false,(w,o)->{ corridor(w,o,1); for (int y=0;y<5;y++) set(w,o.add(7,y,0),stone); });
        lane("long trip",0,new BlockPos(140,0,-60),true,(w,o)->{});
        for (var top:List.of("minecraft:stone","slabs")) lane("way down from a tower of "+(top.equals("slabs") ? "slabs" : "stone"),16,new BlockPos(6,0,0),true,(w,o)->{
            for (int x=-1;x<=1;x++) for (int z=-1;z<=1;z++) for (int y=0;y<9;y++) set(w,o.add(x,y,z),y==8 && top.equals("slabs") ? Blocks.OAK_SLAB.getDefaultState() : stone);
            w.getPlayers().forEach(q->q.requestTeleport(o.getX()+.5,o.getY()+9,o.getZ()+.5));
        });
        lane("dead end trap",0,new BlockPos(15,0,2),true,(w,o)->{
            for (int x=-3;x<=9;x++) for (int y=0;y<3;y++) { set(w,o.add(x,y,-2),stone); set(w,o.add(x,y,5),stone); }
            for (int z=-2;z<=5;z++) for (int y=0;y<3;y++) set(w,o.add(9,y,z),stone);
        });
        lane("pit with blocks",16,end,true,(w,o)->{
            corridor(w,o,1);
            for (int x=0;x<=16;x++) for (int y=0;y<3;y++) if (x>0) set(w,o.add(x,y,0),stone);
            for (int x=8;x<=16;x++) for (int y=0;y<3;y++) set(w,o.add(x,y,0),Blocks.AIR.getDefaultState());
        });
        lane("iron door detour",0,new BlockPos(12,0,1),true,(w,o)->{
            var iron=Blocks.IRON_DOOR.getDefaultState().with(net.minecraft.state.property.Properties.HORIZONTAL_FACING,Direction.EAST);
            for (int z=-3;z<=4;z++) for (int y=0;y<3;y++) if (z!=0 && !(z==4 && y<2)) set(w,o.add(6,y,z),stone);
            set(w,o.add(6,0,0),iron); set(w,o.add(6,1,0),iron.with(net.minecraft.state.property.Properties.DOUBLE_BLOCK_HALF,net.minecraft.block.enums.DoubleBlockHalf.UPPER)); set(w,o.add(6,2,0),stone);
        });
        for (int again=0;again<4;again++) lane("fences webs and fire "+(again+1),0,new BlockPos(15,0,2),true,(w,o)->{
            corridor(w,o,4);
            for (int z=0;z<4;z++) {
                if (z!=3) set(w,o.add(3,0,z),Blocks.OAK_FENCE.getDefaultState());
                if (z!=0) set(w,o.add(6,0,z),Blocks.COBWEB.getDefaultState());
                if (z!=3) { set(w,o.add(9,-1,z),Blocks.MAGMA_BLOCK.getDefaultState()); }
                if (z!=0) set(w,o.add(12,0,z),Blocks.COBBLESTONE_WALL.getDefaultState());
            }
        });
        lane("mine a wall",0,end,true,(w,o)->{ corridor(w,o,1); for (int x=6;x<9;x++) for (int y=0;y<6;y++) set(w,o.add(x,y,0),stone); });
        lane("mine out and up",0,new BlockPos(8,4,0),true,(w,o)->{
            for (int x=-2;x<=8;x++) for (int z=-2;z<=2;z++) for (int y=0;y<4;y++) if (x!=0 || z!=0 || y>1) set(w,o.add(x,y,z),stone);
        });
        lane("mine down to a room",0,new BlockPos(9,0,0),true,(w,o)->{
            for (int x=-1;x<=12;x++) for (int z=-2;z<=2;z++) for (int y=0;y<4;y++) set(w,o.add(x,y,z),x>7 && x<11 && Math.abs(z)<2 && y<2 ? Blocks.AIR.getDefaultState() : stone);
            for (int y=0;y<2;y++) set(w,o.add(0,y,0),stone);
            w.getPlayers().forEach(q->q.requestTeleport(o.getX()+.5,o.getY()+4,o.getZ()+.5));
        });
        lane("mine around lava and chest",0,end,true,(w,o)->{
            corridor(w,o,5);
            for (int x=4;x<12;x++) for (int z=0;z<5;z++) for (int y=0;y<6;y++) set(w,o.add(x,y,z),stone);
            for (int z=0;z<3;z++) set(w,o.add(8,0,z),Blocks.LAVA.getDefaultState());
            for (int y=0;y<2;y++) set(w,o.add(5,y,0),Blocks.CHEST.getDefaultState());
        });
        lane("mine out of a blocked doorway",0,new BlockPos(8,0,0),true,(w,o)->{
            corridor(w,o,1);
            var door=Blocks.OAK_DOOR.getDefaultState().with(net.minecraft.state.property.Properties.HORIZONTAL_FACING,Direction.EAST);
            set(w,o.add(2,0,0),door); set(w,o.add(2,1,0),door.with(net.minecraft.state.property.Properties.DOUBLE_BLOCK_HALF,net.minecraft.block.enums.DoubleBlockHalf.UPPER));
            for (int y=2;y<6;y++) set(w,o.add(2,y,0),Blocks.REINFORCED_DEEPSLATE.getDefaultState());
            for (int y=0;y<6;y++) set(w,o.add(3,y,0),Blocks.DIRT.getDefaultState());
        });
        lane("mine not needed",0,new BlockPos(12,0,0),true,(w,o)->{ for (int z=-2;z<=2;z++) for (int y=0;y<3;y++) set(w,o.add(6,y,z),stone); });
        int sealed=laneNo;
        lane("mine under sealed chests",0,end,true,(w,o)->{ corridor(w,o,1); for (int y=0;y<6;y++) set(w,o.add(7,y,0),Blocks.CHEST.getDefaultState()); });
        if (wanted("mine under sealed chests")) step("chests",1,()->{ int n=0; for (int y=0;y<6;y++) if (c.world.getBlockState(home.add(13,y,10+sealed*8)).isOf(Blocks.CHEST)) n++; expect(n==6,"chests left alone, "+n+" of 6"); });
        for (int seed=1;seed<=3;seed++) {
            int n=seed;
            laneNo+=4;
            lane("rough terrain "+n,24,new BlockPos(30,0,20),true,(w,o)->{
                var random=new Random(n*7919L);
                for (int x=-1;x<=31;x++) for (int z=-1;z<=21;z++) {
                    if (Math.hypot(x,z)<2 || Math.hypot(x-30,z-20)<2) continue;
                    double h=1.6+1.8*Math.sin(x*.45+n)+1.4*Math.cos(z*.55+n*2)+random.nextDouble()*1.6;
                    for (int y=0;y<(int)h;y++) set(w,o.add(x,y,z),stone);
                    int top=Math.max(0,(int)h);
                    int roll=random.nextInt(40);
                    if (roll==0) for (int y=0;y<4;y++) set(w,o.add(x,top+y,z),Blocks.OAK_LOG.getDefaultState());
                    else if (roll==1) set(w,o.add(x,top,z),Blocks.OAK_LEAVES.getDefaultState());
                    else if (roll==2) set(w,o.add(x,top,z),Blocks.STONE_SLAB.getDefaultState());
                    else if (roll<5 && h<1) set(w,o.add(x,-1,z),Blocks.LAVA.getDefaultState());
                    else if (roll<8 && h<1) { set(w,o.add(x,-1,z),Blocks.AIR.getDefaultState()); set(w,o.add(x,-2,z),Blocks.AIR.getDefaultState()); }
                }
            });
        }
        elytra();
        netherRoof();
    }
    /**
     * On the Nether roof: a destination given at a height under the roof (as Nether coordinates are) is flown to and
     * reached on the roof right above it, and nothing goes below the roof.
     */
    private void netherRoof() {
        if (!wanted("elytra on the nether roof")) return;
        double[] lowestY={1000};
        step("to the nether roof",80,()->{
            settings.navElytra=settings.navElytraSwap=true; settings.navElytraFrom=200; settings.navElytraHeight=32;
            server((w,p)->{
                p.changeGameMode(GameMode.SURVIVAL);
                p.setHealth(20);
                p.getInventory().clear();
                p.equipStack(net.minecraft.entity.EquipmentSlot.CHEST,new ItemStack(Items.DIAMOND_CHESTPLATE));
                p.getInventory().setStack(20,new ItemStack(Items.ELYTRA));
                p.getInventory().setStack(21,new ItemStack(Items.FIREWORK_ROCKET,32));
                var nether=w.getServer().getWorld(World.NETHER);
                p.teleport(nether,.5,128,.5,Set.of(),0,0,true);
            });
        });
        steps.add(new Step("elytra on the nether roof",()->{
            settings.navX=320; settings.navY=64; settings.navZ=0; settings.navSet=true;
            lowest[0]=20; peak=c.player.getY(); sawFlight=false; jerkPitch=jerkYaw=0; lowestY[0]=1000;
            began=System.nanoTime();
            navigator.start(c);
        },3,()->{ lowestY[0]=Math.min(lowestY[0],c.player.getY()); return !navigator.active(); },1500));
        step("nether roof result",2,()->{
            var at=c.player.getEntityPos();
            expect(c.world.getRegistryKey()==World.NETHER && sawFlight && navigator.status().startsWith("Arrived") && Math.abs(at.x-320.5)<1 && Math.abs(at.z-.5)<1 &&
                at.y>=128 && lowestY[0]>=127.9 && lowest[0]>=20,
                String.format(Locale.ROOT,"flew the Nether roof to above the spot: %s, at %.1f %.1f %.1f, lowest y %.1f, health %.0f, flew %s",
                    navigator.status(),at.x,at.y,at.z,lowestY[0],lowest[0],sawFlight));
            if (navigator.active()) navigator.stop("test over");
        });
    }
    /** Far trips fly when an elytra and rockets are carried, short ones and those without rockets walk. */
    private void elytra() {
        laneNo+=2;
        lane("elytra short trip walks",0,new BlockPos(40,0,0),true,(w,o)->{});
        if (wanted("elytra short trip walks")) step("short walk",1,()->expect(!sawFlight,"a 40 block trip walks: peak "+(peak-c.player.getY())));
        lane("elytra with no rockets walks",0,new BlockPos(230,0,0),true,(w,o)->{});
        if (wanted("elytra with no rockets walks")) step("no rockets",1,()->expect(!sawFlight,"no rockets, no flight"));
        laneNo+=2;
        // Open ground and a usual sight: it should set down about 50 blocks before the goal and walk in.
        if (wanted("elytra trip in the open")) step("open sight",5,()->c.options.getViewDistance().setValue(12));
        lane("elytra trip in the open",0,new BlockPos(400,0,0),true,(w,o)->{});
        if (wanted("elytra trip in the open")) step("open landing",2,()->{
            c.options.getViewDistance().setValue(4);
            expect(sawFlight && landedShort>=35 && landedShort<=70,String.format(Locale.ROOT,"open trip set down %.0f blocks before the goal",landedShort));
        });
        laneNo+=2;
        // At the test's own short sight (4 chunks) the wall only loads 64 blocks ahead: the flight must still get over it
        // safely and arrive, wherever it sets down.
        lane("elytra trip with short sight",0,new BlockPos(320,0,0),true,(w,o)->{
            for (int z=-3;z<=3;z++) for (int y=0;y<40;y++) set(w,o.add(160,y,z),Blocks.STONE.getDefaultState());
        });
        if (wanted("elytra trip with short sight")) step("short sight flown",2,()->expect(sawFlight && peak>home.getY()+40,"flew over the wall unseen until close: peak "+(int)(peak-home.getY())));
        laneNo+=2;
        // A 40 high wall half way: the flight has to see it coming and climb over. A usual sight of 12 chunks, so it can
        // plan the landing too.
        if (wanted("elytra trip over a wall")) step("far sight",5,()->c.options.getViewDistance().setValue(12));
        lane("elytra trip over a wall",0,new BlockPos(320,0,0),true,(w,o)->{
            for (int z=-3;z<=3;z++) for (int y=0;y<40;y++) set(w,o.add(160,y,z),Blocks.STONE.getDefaultState());
        });
        if (wanted("elytra trip over a wall")) step("flown",2,()->{
            c.options.getViewDistance().setValue(4);
            var inv=c.player.getInventory();
            int rockets=0;
            boolean elytra=false;
            for (int i=0;i<36;i++) { if (inv.getStack(i).isOf(Items.FIREWORK_ROCKET)) rockets+=inv.getStack(i).getCount(); elytra|=inv.getStack(i).isOf(Items.ELYTRA); }
            var chest=c.player.getEquippedStack(net.minecraft.entity.EquipmentSlot.CHEST);
            expect(sawFlight && peak>home.getY()+40 && rockets<32,String.format(Locale.ROOT,"flew over the wall: peak %.0f above start, %d rockets used",peak-home.getY(),32-rockets));
            expect(chest.isOf(Items.DIAMOND_CHESTPLATE) && elytra,"chestplate back on, elytra back in the bag: wearing "+chest);
            expect(landedShort>=20 && landedShort<=110,String.format(Locale.ROOT,"set down before the goal and walked: %.0f blocks before it",landedShort));
            expect(jerkPitch<=11 && jerkYaw<=15,String.format(Locale.ROOT,"smooth view in flight: at most %.1f° pitch and %.1f° heading in a tick",jerkPitch,jerkYaw));
        });
    }

    // ---- Auto Dig
    private interface Survivor { boolean keep(BlockState s); }
    /** Dig a box and check that nothing is left inside but what has to stay, and that nothing outside was touched. */
    private void dig(String name,BlockPos at,BlockPos a,BlockPos b,Lane lane,int mayStay,int limit) {
        if (!wanted(name)) return;
        var lo=new BlockPos(Math.min(a.getX(),b.getX()),Math.min(a.getY(),b.getY()),Math.min(a.getZ(),b.getZ()));
        var hi=new BlockPos(Math.max(a.getX(),b.getX()),Math.max(a.getY(),b.getY()),Math.max(a.getZ(),b.getZ()));
        var before=new HashMap<BlockPos,BlockState>();
        step("dig setup "+name,40,()->server((w,p)->{
            p.changeGameMode(GameMode.SURVIVAL);
            p.setHealth(20);
            p.getInventory().clear();
            p.getInventory().setStack(0,new ItemStack(Items.DIAMOND_SWORD));
            p.getInventory().setStack(10,new ItemStack(Items.DIAMOND_PICKAXE));
            p.getInventory().setStack(11,new ItemStack(Items.DIAMOND_SHOVEL));
            p.requestTeleport(at.getX()-1.5,at.getY(),at.getZ()-1.5);
            lane.build(w,at);
        }));
        steps.add(new Step(name,()->{
            for (var p:BlockPos.iterate(at.add(lo).add(-3,-3,-3),at.add(hi).add(3,3,3))) before.put(p.toImmutable(),c.world.getBlockState(p));
            settings.digCorner(at.add(a),true); settings.digCorner(at.add(b),false);
            began=System.nanoTime();
            lowest[0]=20;
            digger.start(c);
        },3,()->!digger.running(),limit));
        step(name+" result",5,()->{
            int left=0, harmed=0;
            var box=new BlockBox(at.getX()+lo.getX(),at.getY()+lo.getY(),at.getZ()+lo.getZ(),at.getX()+hi.getX(),at.getY()+hi.getY(),at.getZ()+hi.getZ());
            for (var e:before.entrySet()) {
                var now=c.world.getBlockState(e.getKey());
                if (box.contains(e.getKey())) { if (!now.isAir() && !(now.getBlock() instanceof FluidBlock) && left++<8) System.out.println("TOUR LEFT "+e.getKey().subtract(at).toShortString()+" "+now); }
                else if (now.getBlock()!=e.getValue().getBlock() && !(now.isOf(Blocks.DIRT) && e.getValue().isOf(Blocks.GRASS_BLOCK)) && !(now.isOf(Blocks.GRASS_BLOCK) && e.getValue().isOf(Blocks.DIRT)) && harmed++<8) System.out.println("TOUR HARMED "+e.getKey().subtract(at).toShortString()+" was "+e.getValue()+" now "+now);
            }
            expect(digger.phase()==AutoDig.Phase.DONE && left==mayStay && harmed==0 && c.player.getHealth()>=20,
                String.format(Locale.ROOT,"%s: %s, %d left (%d expected), %d outside changed, health %.0f, %.1fs",name,digger.status(),left,mayStay,harmed,c.player.getHealth(),(System.nanoTime()-began)/1e9));
            digger.cancel("test over");
        });
    }
    /** "seed:plain" or "seed:best": dig 16 x 3 x 16 at deepslate level of a normally generated world. */
    private static final String DEEP=System.getProperty("foundation.tour.deep","");
    private volatile BlockPos rockAt;
    private int deepPauses, deepWait, deepShots;
    private void deep() {
        boolean best=DEEP.endsWith("best");
        var before=new HashMap<BlockPos,BlockState>();
        step("find rock",200,()->server((w,p)->{
            p.changeGameMode(GameMode.SURVIVAL);
            BlockPos pick=null;
            int most=-1;
            for (int dx=-48;dx<=32;dx+=8) for (int dz=-48;dz<=32;dz+=8) {
                var at=new BlockPos(home.getX()+dx,-40,home.getZ()+dz);
                int n=0;
                for (var q:BlockPos.iterate(at,at.add(15,2,15))) { var b=w.getBlockState(q); if (!b.isAir() && b.getFluidState().isEmpty()) n++; }
                // Mostly rock, as someone digging a room would choose, but not picked for being perfect.
                if (n>most && most<700) { most=n; pick=at; }
            }
            var at=pick;
            for (int y=0;y<2;y++) w.setBlockState(at.up(y),Blocks.AIR.getDefaultState());
            p.getInventory().clear();
            var ench=w.getRegistryManager().getOrThrow(RegistryKeys.ENCHANTMENT);
            var tool=new ItemStack(best ? Items.NETHERITE_PICKAXE : Items.DIAMOND_PICKAXE);
            if (best) tool.addEnchantment(ench.getOrThrow(net.minecraft.enchantment.Enchantments.EFFICIENCY),5);
            p.getInventory().setStack(0,tool);
            p.getInventory().setStack(1,new ItemStack(Items.DIAMOND_SHOVEL));
            p.setHealth(20);
            p.addStatusEffect(new net.minecraft.entity.effect.StatusEffectInstance(net.minecraft.entity.effect.StatusEffects.NIGHT_VISION,72000,0,false,false));
            p.requestTeleport(at.getX()+.5,at.getY(),at.getZ()+.5);
            rockAt=at;
            System.out.println("TOUR STATUS area at "+at.toShortString()+" with "+most+" of 768 solid");
        }));
        shot("deep-0-start");
        steps.add(new Step("deep dig",()->{
            var kinds=new TreeMap<String,Integer>();
            for (var q:BlockPos.iterate(rockAt.add(-4,-4,-4),rockAt.add(19,6,19))) before.put(q.toImmutable(),c.world.getBlockState(q));
            for (var q:BlockPos.iterate(rockAt,rockAt.add(15,2,15))) kinds.merge(c.world.getBlockState(q).getBlock().getName().getString(),1,Integer::sum);
            System.out.println("TOUR STATUS contents "+kinds);
            settings.digCorner(rockAt,true); settings.digCorner(rockAt.add(15,2,15),false);
            began=System.nanoTime();
            digger.start(c);
        },3,()->{
            if (digger.percent()>=(deepShots+1)*33 && deepShots<3) { deepShots++; ScreenshotRecorder.saveScreenshot(c.runDirectory,"deep-"+deepShots+".png",c.getFramebuffer(),1,x->{}); }
            if (digger.phase()==AutoDig.Phase.PAUSED && c.player.isAlive() && deepPauses<8) {
                // Press F9 again after a moment, as a player would.
                if (deepWait++==0) System.out.printf(Locale.ROOT,"TOUR STATUS paused: %s at %s, health %.0f, %s%n",digger.status(),c.player.getBlockPos().toShortString(),c.player.getHealth(),digger.progressText());
                if (deepWait>60) { deepWait=0; deepPauses++; digger.start(c); }
                return false;
            }
            return !digger.running();
        },26000));
        step("deep result",10,()->{
            int left=0, held=0, harmed=0;
            for (var e:before.entrySet()) {
                var q=e.getKey();
                var now=c.world.getBlockState(q);
                var d=q.subtract(rockAt);
                boolean in=d.getX()>=0 && d.getX()<16 && d.getY()>=0 && d.getY()<3 && d.getZ()>=0 && d.getZ()<16;
                if (in) {
                    if (now.isAir() || now.getBlock() instanceof FluidBlock) continue;
                    boolean wet=now.getBlock() instanceof BlockWithEntity;
                    for (var s:Direction.values()) wet|=!c.world.getFluidState(q.offset(s)).isEmpty();
                    if (wet) held++; else if (left++<12) System.out.println("TOUR LEFT "+d.toShortString()+" "+now);
                } else if (now.getBlock()!=e.getValue().getBlock() && e.getValue().getFluidState().isEmpty() && now.getFluidState().isEmpty() && harmed++<12) System.out.println("TOUR HARMED "+d.toShortString()+" was "+e.getValue()+" now "+now);
            }
            double s=(System.nanoTime()-began)/1e9;
            expect(digger.phase()==AutoDig.Phase.DONE && left==0 && harmed==0 && c.player.isAlive(),String.format(Locale.ROOT,"deepslate room: %s, %d left by mistake, %d kept at water or lava, %d outside changed, %d pauses, health %.0f, %.0fs, %.0f blocks a minute",
                digger.status(),left,held,harmed,deepPauses,c.player.getHealth(),s,digger.mined()/s*60));
            digger.cancel("test over");
        });
        shot("deep-4-end");
        step("rest",20,()->{});
    }
    private void digs() {
        var stone=Blocks.STONE.getDefaultState();
        Lane rock=(w,o)->{ for (int x=-4;x<=12;x++) for (int z=-4;z<=12;z++) for (int y=-3;y<0;y++) set(w,o.add(x,y,z),y==-1 ? Blocks.GRASS_BLOCK.getDefaultState() : stone); };
        dig("dig a pit",home.add(-30,0,0),new BlockPos(0,-1,0),new BlockPos(5,-3,5),rock,0,2400);
        dig("dig a hill",home.add(-30,0,24),new BlockPos(6,5,6),new BlockPos(0,0,0),(w,o)->{
            for (int x=0;x<7;x++) for (int z=0;z<7;z++) for (int y=0;y<6-Math.max(Math.abs(x-3),Math.abs(z-3));y++) set(w,o.add(x,y,z),y%2==0 ? stone : Blocks.DIRT.getDefaultState());
        },0,3000);
        dig("dig a tall wall",home.add(-30,0,48),new BlockPos(0,0,0),new BlockPos(1,7,3),(w,o)->{
            for (int x=0;x<2;x++) for (int z=0;z<4;z++) for (int y=0;y<8;y++) set(w,o.add(x,y,z),stone);
        },0,3000);
        dig("dig a tunnel",home.add(-56,0,0),new BlockPos(0,0,0),new BlockPos(9,2,1),(w,o)->{
            for (int x=0;x<13;x++) for (int z=-3;z<5;z++) for (int y=0;y<6;y++) set(w,o.add(x,y,z),stone);
        },0,2400);
        dig("dig around lava and a chest",home.add(-56,0,24),new BlockPos(0,0,0),new BlockPos(5,2,5),(w,o)->{
            for (int x=0;x<6;x++) for (int z=0;z<6;z++) for (int y=0;y<3;y++) set(w,o.add(x,y,z),stone);
            set(w,o.add(4,0,4),Blocks.LAVA.getDefaultState());
            set(w,o.add(1,0,1),Blocks.CHEST.getDefaultState());
        },6,2400);
        if (wanted("dig without a pickaxe")) {
            dig("dig without a pickaxe setup",home.add(-56,0,48),new BlockPos(0,0,0),new BlockPos(0,0,0),(w,o)->set(w,o,Blocks.DIRT.getDefaultState()),0,600);
            step("take pickaxe",20,()->server((w,p)->{ p.getInventory().clear(); set(w,home.add(-56,0,48),stone); }));
            steps.add(new Step("dig without a pickaxe",()->digger.start(c),5,()->!digger.running(),400));
            step("no pickaxe result",1,()->{ expect(digger.phase()==AutoDig.Phase.PAUSED && digger.status().startsWith("No usable tool"),"asks for a tool: "+digger.status()); digger.cancel(""); });
        }
    }

    // ---- AutoBuild helpers
    private interface Shape { String[][][] get(); }
    private void build(String name,boolean natural,boolean unused,BlockPos at,Shape shape,int limit,int already) {
        if (!wanted(name)) return;
        steps.add(new Step(name,()->start(plan(shape,at==null ? c.player.getBlockPos().add(-1,0,-1) : at,true),natural),5,this::finished,limit));
        step(name+" result",1,()->result(name,already));
    }
    private void start(Plan plan,boolean natural) {
        settings.natural=natural;
        settings.autoWalk=settings.strictAim=settings.buildRestock=true;
        builder.replace(plan);
        began=System.nanoTime();
        status="";
        builder.start(c,false);
        if (!builder.running()) System.out.println("TOUR FAIL did not start: "+builder.status());
    }
    private boolean finished() {
        if (builder.phase()==AutoBuild.Phase.COMPLETE) return true;
        if (builder.phase()==AutoBuild.Phase.PAUSED) { System.out.println("TOUR STATUS paused: "+builder.status()); return true; }
        return false;
    }
    private void result(String name,int already) {
        int wrong=0;
        for (var cell:builder.plan().cells()) {
            var have=c.world.getBlockState(cell.pos());
            if (builder.matches(have,cell.state())) continue;
            if (wrong++<14) System.out.println("TOUR WRONG "+name+" "+cell.pos().toShortString()+" want "+cell.state()+" have "+have);
        }
        double seconds=(System.nanoTime()-began)/1e9;
        expect(wrong==0 && builder.phase()==AutoBuild.Phase.COMPLETE,String.format(Locale.ROOT,"%s: %d blocks, %d wrong, %.1fs, %s",
            name,builder.plan().cells().size(),wrong,seconds,builder.status()));
        builder.cancel();
    }
    private Plan plan(Shape shape,BlockPos at,boolean creative) throws Exception {
        var s=shape.get(); // [y][z][x]
        int h=s.length, l=s[0].length, w=s[0][0].length;
        var palette=new LinkedHashMap<String,Integer>();
        byte[] data=new byte[w*h*l];
        for (int y=0;y<h;y++) for (int z=0;z<l;z++) for (int x=0;x<w;x++) {
            String id=s[y][z][x]==null ? "minecraft:air" : s[y][z][x];
            data[(y*l+z)*w+x]=(byte)(int)palette.computeIfAbsent(id,k->palette.size());
        }
        var root=new NbtCompound();
        root.putInt("Version",2);
        root.putShort("Width",(short)w); root.putShort("Height",(short)h); root.putShort("Length",(short)l);
        root.putIntArray("Offset",new int[3]);
        var p=new NbtCompound();
        palette.forEach(p::putInt);
        root.put("Palette",p);
        root.putByteArray("BlockData",data);
        var file=Path.of("tour.schem");
        NbtIo.writeCompressed(root,file);
        return Plan.load(file,at).edit(at,BlockRotation.NONE,BlockMirror.NONE,creative);
    }
    private String[][][] solid(int w,int h,int l,String id) {
        var s=new String[h][l][w];
        for (var a:s) for (var b:a) Arrays.fill(b,id);
        return s;
    }
    private String[][][] twoTone() {
        var s=solid(4,2,2,"minecraft:stone");
        for (var b:s[1]) Arrays.fill(b,"minecraft:oak_planks");
        return s;
    }
    /** 7 x 7 x 6: log frame with sideways beams, windows, a stair roof with gables, and furniture, one piece upside down. */
    private String[][][] cottage() {
        var s=new String[7][6][7];
        for (int z=0;z<6;z++) for (int x=0;x<7;x++) {
            s[0][z][x]="minecraft:cobblestone";
            boolean side=x==0 || x==6, front=z==0 || z==5;
            for (int y=1;y<4;y++) if (side || front) s[y][z][x]=side && front ? "minecraft:oak_log[axis=y]" : "minecraft:oak_planks";
            if (front && !side) s[3][z][x]="minecraft:oak_log[axis=x]";
            if (side && !front) s[3][z][x]="minecraft:oak_log[axis=z]";
            if (side && !front) s[4][z][x]="minecraft:oak_planks";
            if (side && (z==2 || z==3)) s[5][z][x]="minecraft:oak_planks";
            if (z==2 || z==3) s[6][z][x]="minecraft:oak_slab[type=bottom,waterlogged=false]";
            if (front) s[4][z][x]="minecraft:oak_stairs[facing="+(z==0 ? "south" : "north")+",half=bottom,shape=straight,waterlogged=false]";
            if (z==1 || z==4) s[5][z][x]="minecraft:oak_stairs[facing="+(z==1 ? "south" : "north")+",half=bottom,shape=straight,waterlogged=false]";
        }
        s[2][0][1]=s[2][0][5]=s[2][5][3]=s[2][2][0]=s[2][3][6]="minecraft:glass";
        s[1][0][3]="minecraft:oak_door[facing=south,half=lower,hinge=left,open=false,powered=false]";
        s[2][0][3]="minecraft:oak_door[facing=south,half=upper,hinge=left,open=false,powered=false]";
        s[1][4][1]="minecraft:crafting_table";
        s[1][4][2]="minecraft:furnace[facing=north,lit=false]";
        s[1][4][5]="minecraft:chest[facing=north,type=single,waterlogged=false]";
        s[2][4][5]="minecraft:oak_stairs[facing=south,half=top,shape=straight,waterlogged=false]";
        s[2][4][3]="minecraft:wall_torch[facing=north]";
        s[2][5][3]="minecraft:oak_planks";
        return s;
    }
    /** 5 x 5 x 5: plank floor, stone walls with log corners, a door, a window, stairs, slabs, a torch and a chest. */
    private String[][][] house() {
        var s=new String[5][5][5];
        for (int z=0;z<5;z++) for (int x=0;x<5;x++) {
            s[0][z][x]="minecraft:oak_planks";
            s[4][z][x]="minecraft:oak_slab[type=bottom,waterlogged=false]";
            boolean edge=x==0 || x==4 || z==0 || z==4, corner=(x==0 || x==4) && (z==0 || z==4);
            for (int y=1;y<4;y++) if (edge) s[y][z][x]=corner ? "minecraft:oak_log[axis=y]" : "minecraft:stone";
        }
        s[1][0][2]="minecraft:oak_door[facing=south,half=lower,hinge=left,open=false,powered=false]";
        s[2][0][2]="minecraft:oak_door[facing=south,half=upper,hinge=left,open=false,powered=false]";
        s[2][2][0]="minecraft:glass";
        s[1][3][1]="minecraft:oak_stairs[facing=south,half=bottom,shape=straight,waterlogged=false]";
        s[1][3][3]="minecraft:chest[facing=north,type=single,waterlogged=false]";
        s[2][3][2]="minecraft:wall_torch[facing=north]";
        return s;
    }
}
