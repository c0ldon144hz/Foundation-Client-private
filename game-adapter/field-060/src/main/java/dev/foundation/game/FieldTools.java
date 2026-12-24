package dev.foundation.game;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.item.Items;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;

public final class FieldTools implements ClientModInitializer {
    private static final boolean ON_DEMAND=Boolean.getBoolean("foundation.onDemand");
    static volatile boolean sessionStopped=ON_DEMAND;
    private static boolean initialized;
    private static void initializeSettings() {
        if (initialized) return;
        waypoints=new Waypoints(folder.resolve("waypoints"));
        leads=new Leads(folder.resolve("leads"));
        settings=Settings.read(folder.resolve("settings.json"));
        settings.launch();
        settings.holdDefaults();
        queue.folder=folder.resolve("queues");
        Theme.frame();
        initialized=true;
    }
    public static final FreeCamera camera=new FreeCamera();
    public static final FreeLook freeLook=new FreeLook();
    public static void update(net.minecraft.client.world.ClientWorld world,net.minecraft.util.math.BlockPos pos,
                              net.minecraft.block.BlockState state) {
        if (sessionStopped) return;
        builder.received(world,pos,state);
        if (!sessionStopped) anchor.received(world,pos,state);
        finder.dirty(world,pos);
        if (settings.baseEsp) baseEsp.changed(world,pos);
        if (settings.blockEsp) esp.changed(world,pos,state);
        var player=MinecraftClient.getInstance().player;
        if (settings.bases) clues.blockUpdate(world,pos,state,player==null ? null : player.getBlockPos());
    }
    /** A positioned sound the server sent. Machine and storage sounds become Base Finder clues. */
    public static void sound(Identifier id,double x,double y,double z) {
        var c=MinecraftClient.getInstance();
        if (!sessionStopped && settings.bases && c.world!=null && c.player!=null) clues.sound(c.world,id,x,y,z,c.player.getBlockPos());
        if (signalling(c,settings.detectorThunder) && id.getPath().equals("entity.lightning_bolt.thunder")
            && signals.thunder(x,z,c.player.getEntityPos())) { lead(c); signalNotice("Thunder heard far off"); }
    }
    /** An entity the server sent. Only lightning matters here. */
    public static void spawned(net.minecraft.network.packet.s2c.play.EntitySpawnS2CPacket packet) {
        var c=MinecraftClient.getInstance();
        if (packet.getEntityType()!=net.minecraft.entity.EntityType.LIGHTNING_BOLT || !signalling(c,settings.detectorThunder)) return;
        var at=new net.minecraft.util.math.Vec3d(packet.getX(),packet.getY(),packet.getZ());
        if (signals.lightning(at,c.player.getEntityPos())) { lead(c); signalNotice("Lightning at "+(int)Math.floor(at.x)+" "+(int)Math.floor(at.z)); }
    }
    /** A world event from the server. Only those sent to everyone matter here. */
    public static void worldEvent(net.minecraft.network.packet.s2c.play.WorldEventS2CPacket packet) {
        var c=MinecraftClient.getInstance();
        if (!packet.isGlobal() || !signalling(c,settings.detectorEvents)) return;
        var pos=packet.getPos();
        var mark=signals.event(packet.getEventId(),pos.getX()+.5,pos.getZ()+.5,c.player.getEntityPos());
        if (mark!=null) { lead(c); signalNotice(mark.kind.label+" to the "+Overlay.heading(mark.yaw)); }
    }
    private static boolean signalling(MinecraftClient c,boolean wanted) {
        if (sessionStopped || !initialized || !settings.playerDetector || !wanted || c.world==null || c.player==null) return false;
        signals.in(c.world);
        return true;
    }
    private static void signalNotice(String text) {
        if (settings.detectorAlerts) Notifications.post(Notifications.Kind.WARNING,"Far signal",text);
    }
    static final FarSignals signals=new FarSignals();
    static Leads leads;
    /** The newest far signal also goes on the list of places to check. */
    private static void lead(MinecraftClient c) {
        leads.in(waypoints.world());
        if (!signals.marks.isEmpty()) leads.heard(Waypoints.dimension(c),signals.marks.getLast());
    }
    static final PacketClues clues=new PacketClues();
    static final AutoBuild builder=new AutoBuild();
    public static boolean builderMining() { return builder.mining() || navigator.mining() || digger.mining() || hunt.mining(); }
    static final Navigator navigator=new Navigator();
    static final AutoDig digger=new AutoDig();
    static final BaseEsp baseEsp=new BaseEsp();
    static final StorageEsp storageEsp=new StorageEsp();
    static final SpawnerEsp spawnerEsp=new SpawnerEsp();
    static final PlayerDetector detector=new PlayerDetector();
    static final VanishDetector vanish=new VanishDetector();
    static final BaseHunt hunt=new BaseHunt();
    static final AutoEat eater=new AutoEat();
    static final ToolCare tools=new ToolCare();
    static final TaskQueue.Modules work=new TaskQueue.Modules();
    static final TaskQueue queue=new TaskQueue(work);
    static final AutoTotem totem=new AutoTotem();
    static final CombatController controller=new CombatController();
    public static boolean manualStrike() { return !sessionStopped && controller.manual(MinecraftClient.getInstance(),settings); }
    static final Melee melee=new Melee();
    public static void aimFrame(float progress) {
        if (!sessionStopped) melee.frame(MinecraftClient.getInstance(),settings,progress);
    }
    public static int forwardOverride() {
        if (sessionStopped || !settings.tap || MinecraftClient.getInstance().currentScreen!=null) return 0;
        return melee.interrupt ? -1 : melee.walking ? 1 : 0;
    }
    static final AutoCrystal combat=new AutoCrystal();
    static final AnchorMacro anchor=new AnchorMacro();
    public static void anchorAcknowledged(net.minecraft.client.world.ClientWorld world,net.minecraft.util.math.BlockPos pos,
                                          net.minecraft.block.BlockState state) {
        if (!sessionStopped) anchor.received(world,pos,state);
    }
    static final FastExp exp=new FastExp();
    public static void totemUsed(MinecraftClient c) { if (!sessionStopped) totem.pop(c.player,settings); }
    /** What the visual packs in {@link Fx} need from the game. None of it changes anything but the picture. */
    public static void totemSeen(net.minecraft.entity.Entity e) { if (!sessionStopped) Fx.popped(e); }
    public static float zoom(float fov) { return Fx.fov(fov); }
    public static double steady() { return Fx.steady(); }
    public static float crystalScale() { return Fx.crystalScale(); }
    public static float crystalTurn() { return Fx.crystalTurn(); }
    /** The wheel while FreeCam flies or the zoom key is held. True when it was used and the hotbar should stay put. */
    public static boolean scrolled(long window,double amount) {
        var c=MinecraftClient.getInstance();
        if (sessionStopped || amount==0 || c.currentScreen!=null || c.getOverlay()!=null || c.player==null || c.getWindow().getHandle()!=window) return false;
        if (camera.active()) return settings.camScroll && camera.scroll(amount);
        return Fx.wheel(amount);
    }
    static boolean worldFxWorks() { return !worldFxFailed; }
    public static double cameraBob() { return sessionStopped ? 0 : combat.bob(settings); }
    private enum RmbOwner { NONE, ANCHOR, CRYSTAL, EXP }
    private static RmbOwner rmbOwner=RmbOwner.NONE;
    private static boolean captureAnchorUse,captureExpUse;
    private static boolean rightPress,pressDuringCycle;
    private static BlockHitResult pressedBlock;
    // Keep even a press and release that both arrive between two client ticks.
    public static void rightPressed(long window) {
        if (sessionStopped) return;
        var c=MinecraftClient.getInstance();
        if (c.currentScreen!=null || !c.isWindowFocused()
            || c.getWindow().getHandle()!=window || !c.mouse.isCursorLocked() || c.isPaused() || c.player==null) return;
        if (!(settings.anchorMacro && settings.anchorClickRmb && (anchor.cycling() || c.player.getMainHandStack().isOf(Items.RESPAWN_ANCHOR)))
            && !(settings.fastExp && c.player.getMainHandStack().isOf(Items.EXPERIENCE_BOTTLE))) return;
        rightPress=true;
        pressDuringCycle=anchor.cycling();
        pressedBlock=c.crosshairTarget instanceof BlockHitResult hit ? hit : null;
    }
    public static boolean combatUsesRightClick() { return captureExpUse || captureAnchorUse || combat.capturing; }
    private static net.minecraft.client.network.ClientPlayerEntity owner;
    private static net.minecraft.client.world.ClientWorld level;
    static void stopTools(MinecraftClient c, boolean preserve) {
        resetCombat(preserve);
        eater.stop(c);
        tools.reset();
        queue.stop("Add steps, then press Start");
        esp.clear();
        hunt.stop("Ready");
        baseEsp.clear();
        storageEsp.clear();
        spawnerEsp.clear();
        detector.clear();
        signals.clear();
        vanish.clear();
        finder.clear();
        structures.clear();
        clues.clear();
        camera.stop();
        freeLook.stop();
        builder.disconnect();
        navigator.stop("Choose a destination");
        digger.cancel("Set two corners");
        Overlay.preview=false;
        waypoints.close();
    }
    private static void clearCombat() { resetCombat(false); }
    private static void resetCombat(boolean preserve) {
        pressedBlock=null;
        rightPress=pressDuringCycle=false;
        rmbOwner=RmbOwner.NONE;
        captureAnchorUse=false;
        captureExpUse=false;
        if (!preserve) settings.autoCrystal=settings.autoTotem=settings.anchorMacro=settings.fastExp=false;
        if (!preserve) settings.trigger=settings.aim=settings.tap=false;
        melee.stop();
        melee.taps=0;
        if (!preserve) settings.breaker=settings.hitSelect=settings.targetHud=settings.refill=false;
        controller.reset();
        anchor.reset();
        combat.reset();
        totem.reset();
        owner=null;
        level=null;
    }
    private static void combatTick(MinecraftClient c) {
        if (owner!=c.player || level!=c.world) {
            clearCombat();
            owner=c.player;
            level=c.world;
        }
        if (owner==null || level==null) return;
        if (!owner.isAlive() || owner.isRemoved()) { clearCombat(); return; }
        boolean blocked=c.currentScreen!=null || c.interactionManager==null || c.isPaused() || !c.isWindowFocused()
            || builder.running() || digger.running() || owner.isSpectator() || owner.currentScreenHandler!=owner.playerScreenHandler
            || !owner.playerScreenHandler.getCursorStack().isEmpty();
        // A totem goes to the offhand without touching the food or bow in the main hand.
        boolean totemBlocked=blocked;
        blocked|=owner.isUsingItem();
        controller.begin(c,settings,blocked || navigator.active() || hunt.active() || eater.active());
        boolean refilling=totem.tick(c,settings,totemBlocked);
        boolean busy=blocked || refilling || c.options.attackKey.isPressed();
        boolean use=c.options.useKey.isPressed();
        boolean wantAnchor=settings.anchorMacro && settings.anchorClickRmb &&
            (anchor.cycling() || owner.getMainHandStack().isOf(Items.RESPAWN_ANCHOR));
        boolean wantCrystal=settings.autoCrystal && settings.crystalHoldRmb && owner.getMainHandStack().isOf(Items.END_CRYSTAL);
        boolean wantExp=settings.fastExp && owner.getMainHandStack().isOf(Items.EXPERIENCE_BOTTLE);
        boolean pressed=rightPress && (wantAnchor || wantExp) && !blocked && c.mouse.isCursorLocked();
        boolean alreadyRunning=pressed && pressDuringCycle;
        BlockHitResult click=pressed ? pressedBlock : null;
        pressedBlock=null;
        rightPress=pressDuringCycle=false;
        boolean right=(wantAnchor || wantCrystal || wantExp || rmbOwner==RmbOwner.EXP) && c.mouse.isCursorLocked() && !blocked
            && GLFW.glfwGetMouseButton(c.getWindow().getHandle(),GLFW.GLFW_MOUSE_BUTTON_RIGHT)==GLFW.GLFW_PRESS;
        boolean useIsRight=(pressed || right) && KeyBindingHelper.getBoundKeyOf(c.options.useKey)
            .equals(InputUtil.Type.MOUSE.createFromCode(GLFW.GLFW_MOUSE_BUTTON_RIGHT));
        // Select once per hold. Switching slots to charge or using the last anchor
        // must never turn the same press into a crystal attack.
        if (!right && !pressed) {
            rmbOwner=RmbOwner.NONE;
            captureAnchorUse=false;
        } else if (pressed || rmbOwner==RmbOwner.NONE) {
            captureAnchorUse=alreadyRunning && useIsRight;
            boolean preferCrystal=wantCrystal && !anchor.cycling() && !alreadyRunning;
            if (wantExp && !alreadyRunning && !anchor.cycling()) {
                rmbOwner=RmbOwner.EXP;
                exp.begin(owner.getInventory().getSelectedSlot());
            } else {
                rmbOwner=preferCrystal ? RmbOwner.CRYSTAL : RmbOwner.ANCHOR;
            }
        }
        boolean anchorRight=rmbOwner==RmbOwner.ANCHOR;
        boolean crystalRight=rmbOwner==RmbOwner.CRYSTAL;
        boolean manualUse=use && !useIsRight;
        // Keep the press reserved through the bottle limit or an empty stack.
        captureExpUse=rmbOwner==RmbOwner.EXP && useIsRight;
        if (rmbOwner==RmbOwner.EXP) {
            controller.reserve(c,settings,true,false);
            melee.stop();
            if (!busy && !manualUse) exp.tick(c,settings);
            anchor.tick(c,settings,true,false,null);
            combat.tick(c,settings,true,false,false);
            return;
        }
        boolean anchoring=anchor.tick(c,settings,busy || manualUse || crystalRight,anchorRight && pressed && !alreadyRunning,click);
        if (anchorRight && anchoring && useIsRight) captureAnchorUse=true;
        controller.reserve(c,settings,refilling || anchoring || right || (settings.autoCrystal && !settings.crystalHoldRmb && owner.getMainHandStack().isOf(Items.END_CRYSTAL)),use);
        melee.tick(c,settings,blocked || anchoring || use || right || navigator.active() || hunt.active()
            || eater.active() || (settings.autoCrystal && owner.getMainHandStack().isOf(Items.END_CRYSTAL)),refilling);
        combat.tick(c,settings,busy || anchoring || manualUse || anchorRight,crystalRight && right,crystalRight && useIsRight);
        if (!settings.autoCrystal || settings.crystalHoldRmb || !owner.getMainHandStack().isOf(Items.END_CRYSTAL))
            controller.refill(c,settings);
    }
    static Settings settings=new Settings();
    static final Finder finder=new Finder();
    static final StructureDetector structures=new StructureDetector();
    static java.nio.file.Path folder;
    static Waypoints waypoints;
    private static boolean worldFxFailed;
    /** The block under the crosshair, up to 160 blocks away, or null. */
    static net.minecraft.util.math.BlockPos looked(MinecraftClient c) {
        return c.player!=null && c.player.raycast(160,1f,false) instanceof BlockHitResult hit &&
            hit.getType()==net.minecraft.util.hit.HitResult.Type.BLOCK ? hit.getBlockPos() : null;
    }
    static final BlockEsp esp=new BlockEsp();
    static final Scout scout=new Scout();
    private static TaskQueue.State queueWas=TaskQueue.State.IDLE;
    /** Say when the queue is through, or stuck on something other than your own pause. */
    private static void queueNews() {
        var now=queue.state();
        if (now!=queueWas && queueWas==TaskQueue.State.RUNNING) {
            if (now==TaskQueue.State.DONE) Notifications.post(Notifications.Kind.SUCCESS,"Task Queue",queue.status());
            else if (now==TaskQueue.State.PAUSED && !queue.status().equals("Paused")) Notifications.post(Notifications.Kind.WARNING,"Task Queue",queue.status());
        }
        queueWas=now;
    }
    static java.util.concurrent.CompletableFuture<String> openMenu(boolean resume) {
        var reply=new java.util.concurrent.CompletableFuture<String>();
        var c=MinecraftClient.getInstance();
        c.execute(()->{
            if (reply.isDone()) return;
            if (sessionStopped && !resume) { reply.complete("STOPPED"); return; }
            try {
                if (c.player==null || c.world==null) reply.complete("JOIN");
                else if (c.currentScreen instanceof ToolScreen) reply.complete(sessionStopped ? "BUSY" : "OPEN");
                else if (!c.player.isAlive() || c.getOverlay()!=null || (c.currentScreen!=null && !(resume && c.currentScreen instanceof net.minecraft.client.gui.screen.GameMenuScreen))) reply.complete("BUSY");
                else {
                    initializeSettings();
                    c.setScreen(new ToolScreen());
                    if (c.currentScreen instanceof ToolScreen && sessionStopped && resume) {
                        owner=c.player;
                        level=c.world;
                        sessionStopped=false;
                    }
                    reply.complete(c.currentScreen instanceof ToolScreen ? "OPEN":"BUSY");
                }
            } catch (RuntimeException ex) { reply.completeExceptionally(ex); }
        });
        return reply;
    }
    @Override public void onInitializeClient() {
        folder=net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().resolve("foundation-game");
        net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents.GAME.register((text,overlay)->{ if (!overlay) vanish.message(text.getString()); });
        if (!ON_DEMAND) initializeSettings();
        // Only the installed Fabric companion owns the in-game screen and its lifecycle.
        net.fabricmc.loader.api.FabricLoader.getInstance().getObjectShare().put("foundation_game:open_menu",
            (java.util.function.Supplier<java.util.concurrent.CompletableFuture<String>>)()->openMenu(false));
        net.fabricmc.loader.api.FabricLoader.getInstance().getObjectShare().put("foundation_game:resume",
            (java.util.function.Supplier<java.util.concurrent.CompletableFuture<String>>)()->openMenu(true));
        net.fabricmc.fabric.api.event.player.AttackEntityCallback.EVENT.register((player,world,hand,entity,hit)->{
            if (!sessionStopped && world.isClient() && player==MinecraftClient.getInstance().player && entity instanceof net.minecraft.entity.LivingEntity
                && !player.isSpectator() && player.isOnGround() && (settings.tapWalk || MinecraftClient.getInstance().options.forwardKey.isPressed()))
                melee.hit(settings);
            return net.minecraft.util.ActionResult.PASS;
        });
        // Only looks: sparks and damage numbers follow from hits, they never cause or change one.
        net.fabricmc.fabric.api.event.player.AttackEntityCallback.EVENT.register((player,world,hand,entity,hit)->{
            if (!sessionStopped && world.isClient() && player==MinecraftClient.getInstance().player && !player.isSpectator())
                Fx.struck((net.minecraft.client.network.ClientPlayerEntity)player,entity);
            return net.minecraft.util.ActionResult.PASS;
        });
        ClientPlayConnectionEvents.DISCONNECT.register((connection,c)->{
            if (initialized && !sessionStopped) stopTools(c,false);
            if (ON_DEMAND) sessionStopped=true;
        });
        HudElementRegistry.addLast(Identifier.of("foundation_game","survey"),
            (g,time)->{ if (!sessionStopped) Overlay.render(MinecraftClient.getInstance(),g); });
        HudElementRegistry.replaceElement(net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements.CROSSHAIR,
            old->(g,time)->{ if (!Fx.crosshair(MinecraftClient.getInstance(),g)) old.render(g,time); });
        net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents.BEFORE_BLOCK_OUTLINE.register((context,outline)->!Fx.highlighting());
        net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents.END_MAIN.register(context->{
            if (sessionStopped) return;
            navigator.rotator.frame();
            digger.rotator.frame();
            hunt.rotator.frame();
            if (worldFxFailed) { builder.rotator.frame(); return; }
            try { WorldFx.render(context); }
            catch (RuntimeException ex) {
                // Never take the game down over a visual effect: switch world effects off and keep playing.
                worldFxFailed=true;
                System.err.println("[Foundation] World effects disabled after an error: "+ex);
                ex.printStackTrace();
            }
        });
        ClientTickEvents.START_CLIENT_TICK.register(c->{
            if (sessionStopped) return;
            Shortcuts.poll(c,settings);
            freeLook.tick(c,settings.freelook && !camera.active() && Shortcuts.held(Shortcuts.FREELOOK));
            Modules.tick(c);
            esp.tick(c,settings);
            if (!c.isPaused()) {
                baseEsp.tick(c,settings);
                storageEsp.tick(c,settings);
                spawnerEsp.tick(c,settings);
                detector.tick(c,settings);
                if (settings.playerDetector && c.world!=null) signals.tick(c.world,settings.detectorSignalMinutes*1200L); else signals.clear();
                vanish.tick(c,settings);
            }
            if (Shortcuts.pressed(0)) if (c.player!=null && c.currentScreen==null) {
                c.setScreen(new ToolScreen());
            }
            if (Shortcuts.pressed(2)) builder.pause("Paused by key");
            if (Shortcuts.pressed(3)) if (c.currentScreen==null) {
                navigator.toggle(c);
                if (c.player!=null) Notifications.info("Path Finder",navigator.status());
            }
            if (Shortcuts.pressed(4)) if (c.currentScreen==null) {
                digger.toggle(c);
                if (c.player!=null) Notifications.info("Auto Dig",digger.status());
            }
            if (Shortcuts.pressed(5)) if (c.currentScreen==null && c.player!=null)
                Notifications.info("Auto Dig",settings.digCorner(looked(c),!settings.digASet || settings.digBSet));
            if (Shortcuts.pressed(1)) if (c.currentScreen==null) camera.toggle(c);
            waypoints.tick(c);
        leads.in(waypoints.world());
        if (c.player!=null) leads.visit(Waypoints.dimension(c),c.player.getX(),c.player.getZ());
            if (Shortcuts.pressed(6)) if (c.currentScreen==null && c.player!=null) {
                int had=waypoints.points().size();
                String said=waypoints.add(null,c.player.getBlockPos(),Waypoints.dimension(c));
                // Saving one with the module off would look as if nothing happened.
                if (waypoints.points().size()>had) settings.waypoints=true;
                Notifications.post(waypoints.points().size()>had ? Notifications.Kind.SUCCESS : Notifications.Kind.WARNING,"Waypoints",said);
            }
            if (Shortcuts.pressed(7)) if (c.currentScreen==null && c.player!=null) {
                if (queue.running()) queue.pause("Paused"); else queue.start();
                Notifications.info("Task Queue",queue.status());
            }
            queue.world(waypoints.world());
            camera.tick(c);
            Fx.tick(c,settings);
            // Eating comes first. Whatever is running stands still until the last bite, except an elytra flight,
            // which can't stand still: it eats after landing.
            if (!navigator.flying() && eater.tick(c,settings,builder.boxes.active())) {
                builder.idle();
                navigator.idle();
                digger.idle();
                hunt.idle();
            } else {
                builder.tick(c);
                navigator.tick(c);
                digger.tick(c);
                hunt.tick(c);
                queue.tick(settings.queueRepeat);
            }
            queueNews();
            tools.tick(c,settings,eater.active() || builder.running() || digger.running() || navigator.active() || hunt.active());
            if (!Live.on) combatTick(c);
            if (!c.isPaused()) structures.tick(c,settings);
            if (c.currentScreen==null && !c.isPaused()) finder.tick(c,settings);
            scout.tick(c,settings);
        });
    }
}
