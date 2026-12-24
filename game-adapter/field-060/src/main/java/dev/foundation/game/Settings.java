package dev.foundation.game;

import com.google.gson.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.EnumSet;

/**
 * Display and scan settings. Reading is forgiving: every field is validated on its own, so one bad or unknown
 * value never discards the rest of the file. Unknown keys are ignored, so older and newer files both load.
 */
final class Settings {
    static final int VERSION = 5;
    /** Clue kinds. The last four come from block entities and from what the server sends while you play. */
    enum Kind { Containers, Machinery, Redstone, Geode, Growth, Workstations, Lights, Markers, Mobs, Activity, Sounds }
    /** Kinds added in settings version 5: older files never mention them, so they start switched on. */
    static final EnumSet<Kind> SINCE_5=EnumSet.of(Kind.Markers,Kind.Mobs,Kind.Activity,Kind.Sounds);
    enum Mode {
        CLASSIC("Classic"), SUS("Sus Chunk Finder"), ANBS("ANBS+ Scan"), ACTIVE("Activity Clues"), CHUNK("Chunk Finder");
        final String title;
        Mode(String title) { this.title=title; }
    }
    enum Method {
        BYPASS("Bypass"), LIGHT("Light"), ANBS("ANBS+ Scan");
        final String title;
        Method(String title) { this.title=title; }
    }
    /** How much of each tick the scanner may spend. */
    enum Load {
        LIGHT("Light", 600_000), BALANCED("Balanced", 1_500_000), FAST("Fast", 3_500_000);
        final String title;
        final long nanos;
        Load(String title,long nanos) { this.title=title; this.nanos=nanos; }
    }
    /** Sensitivity presets for the Base Finder: minimum score and required clue variety. */
    enum Preset {
        STRICT("Strict", 14, 3), BALANCED("Balanced", 8, 2), SENSITIVE("Sensitive", 4, 1);
        final String title;
        final int threshold, variety;
        Preset(String title,int threshold,int variety) { this.title=title; this.threshold=threshold; this.variety=variety; }
    }

    int version=VERSION;
    enum CrystalMode { CLASSIC, ANBS, SILENT }
    enum TotemMode { CLASSIC, SILENT }
    enum AnchorMode { CLASSIC, SILENT }
    AnchorMode anchorMode=AnchorMode.CLASSIC;
    transient boolean breaker,hitSelect,targetHud,refill;
    boolean restoreAxe=true,showEffects=true;
    int hitWindow=0,hitCharge=99,hudHold=30,targetTint=0xff82dcc4,refillDelay=2;
    transient boolean trigger;
    static final String[] triggerModes={"Classic","Silent","Reactive"};
    int triggerMode=0;
    int sensitivity=4;
    int reaction=3;
    int variation=1;
    boolean triggerWeak=false;
    boolean triggerMobs=false;
    boolean triggerHud=true;
    int triggerColor=0xffcc9bff;
    transient boolean aim;
    static final String[] aimModes={"Classic","Silent","Smooth"};
    int aimMode=0;
    int aimRange=5;
    int aimSpeed=6, aimSmooth=55;
    int aimFov=60;
    int aimVar=5;
    boolean aimWeak=false;
    boolean aimMobs=false;
    boolean aimHud=true;
    int aimColor=0xff7bded7;
    transient boolean tap;
    static final String[] tapModes={"Classic","Random"};
    int tapMode=0;
    int tapMin=1;
    int tapMax=3;
    int tapLength=1;
    boolean tapWalk=false;
    boolean tapHud=true;
    int tapColor=0xffffb677;
    transient boolean anchorMacro;
    transient boolean fastExp;
    int expRate=20, expLimit=0;
    boolean expSwing=true;
    boolean anchorClickRmb=true;
    int anchorTint=0xffc8a1ff;
    int anchorReach=5, explodeSlot=0;
    boolean anchorSwing=true;
    int anchorTurn=45;
    boolean anchorInstant=true;
    boolean safeAnchor=false;
    int anchorSwitchDelay=1;
    int anchorDelay=2;
    int anchorJitter=1;
    boolean anchorDeflect=true;
    boolean anchorPlayers=true;
    boolean anchorHostiles=false;
    boolean anchorDamage=true;
    int anchorMin=5;
    int anchorMax=40;
    boolean anchorHud=true;
    CrystalMode crystalMode=CrystalMode.CLASSIC;
    TotemMode totemMode=TotemMode.CLASSIC;
    // Activation is deliberately per session. Loading settings cannot attack or move inventory.
    transient boolean autoCrystal, autoTotem;
    boolean autoPlace=true, autoHit=true, doubleTap, syncDamage=true, headBob, pauseKill=true;
    boolean crystalHoldRmb=true;
    boolean targetPlayers=true, targetHostiles, crystalHud=true, totemHud=true;
    int hoverSlot=1;
    boolean hotbarFirst=true, hoverTotem=true, alerts=true;
    int placeDelay=4, hitDelay=3, jitter=2, combatRange=6, killDelay=40;
    int totemHealth=20, totemDelay=2, attackTint=0xffcd93ff, totemTint=0xffffc070;
    int speed=12, range=64, crystalRange=64, threshold=8, variety=2, minimumCells=2;
    int maxCards=4, mergeRadius=32, rescan=3;
    /** AutoBuild: placements sent per game tick. Each one is still confirmed by the server. */
    int buildSpeed=3;
    boolean blockEsp,espTracers;
    int espRange=32,espColor=0xff42e5ed;
    /** Block ESP: every ore in its own color, and see-through sides besides the outline. */
    boolean espOres=true, espFill=true;
    /** Finders: say when something new turns up, and save it as a waypoint. Names over structures. */
    boolean findAlerts=true, findSave, structureNames=true;
    /** Result cards: nearest or strongest first, and how far above or below you. */
    int cardSort=0;
    boolean cardHeight=true;
    /** AutoBuild and Auto Dig stop after a hit once health is down to this. 20 stops at any hit. */
    int workHealth=14;
    int[] shortcuts=Shortcuts.DEFAULTS.clone();
    java.util.Set<String> espBlocks=new java.util.LinkedHashSet<>(java.util.List.of("minecraft:diamond_ore","minecraft:deepslate_diamond_ore"));
    int baseColor=0xff9d7bff, crystalColor=0xffe08cff, cardColor=0xff191329, textColor=0xffefeaff;
    boolean bases, crystals, tracers, cards=true, outlines=true, distance=true, baseTracers;
    /** Base Finder: only show bases within this many blocks above or below you. 0 shows every height. */
    int baseBand;
    /** Base ESP: storage and redstone clusters under {@link #baseEspY}. Range is in chunks. */
    boolean baseEsp, baseEspTracers=true, baseEspSkip=true, baseEspAlerts=true;
    int baseEspRange=8, baseEspY=0, baseEspMin=6, baseEspStorage=0xffffb454, baseEspWire=0xffff4f4f;
    /** Underground Base Hunt: depth, what to do about a fresh base, and how close to go. */
    int huntY=-40, huntReact=0, huntStop=8;
    boolean huntMine=true, huntSave=true, huntSafe=true, huntLeads=true;
    /** Entity ESP: which kinds to show, and how. */
    /** Storage ESP and Spawner ESP, ranges in chunks. {@link #storageShow} has a bit per {@link StorageEsp.Type}. */
    boolean storageEsp, storageTracers, storageFill=true, spawnerEsp, spawnerTracers=true, spawnerTrials=true, spawnerAlerts=true;
    int storageRange=16, storageShow=StorageEsp.ALL, spawnerRange=16, spawnerColor=0xffff4f7a;
    /** Player Detector. {@link #detectorKeep} is how many seconds a lost player stays. */
    boolean playerDetector, detectorBeams=true, detectorTracers=true, detectorArrows=true, detectorList=true, detectorAlerts=true;
    int detectorKeep=60, detectorColor=0xffff2d55;
    /** Player Detector's far signals, see {@link FarSignals}. */
    boolean detectorThunder=true, detectorEvents=true;
    int detectorSignalMinutes=10;
    boolean vanishDetector, vanishBoxes=true, vanishList=true, vanishAlerts=true;
    boolean entityEsp, entityPlayers=true, entityHostiles=true, entityCreatures=true, entityItems=true, entityOther=true, entityTracers=true, entityNames=true;
    int entityPlayerColor=0xffff5db1, entityHostileColor=0xffff6b4a, entityCreatureColor=0xff6fdc8c, entityItemColor=0xff5ec8ff;
    /** AutoBuild: walk toward blocks out of reach, and only click faces in line of sight. */
    boolean autoWalk=true, strictAim=true;
    /** AutoBuild: under vanilla rules too, move materials from the inventory to the hotbar when they run out. */
    boolean buildRestock=true;
    /** AutoBuild, Survival: fetch materials out of shulker boxes carried in the inventory. */
    boolean buildBoxes=true;
    /**
     * AutoBuild: follow the limits of a player's hands. Turn the camera to the block, click with the real crosshair,
     * at most one placement per vanilla use cooldown (4 ticks), hotbar items only.
     */
    boolean natural=true;
    /** How blocks are marked in the world: see-through block copies, glowing tinted boxes, or plain outlines. */
    enum BoxStyle {
        GHOST("Ghost"), HIGHLIGHT("Highlight"), OUTLINE("Outline");
        final String title;
        BoxStyle(String title) { this.title=title; }
    }
    BoxStyle boxStyle=BoxStyle.GHOST;
    /** Ghost and highlight strength, in percent. */
    int ghostOpacity=45;
    /** Visual extras: light beams over results, a sonar ring per sweep, placement bursts and a HUD compass. */
    boolean beams=true, sonar=true, buildFx=true, compass=true;
    /** Cosmetic effects around your own player, see {@link Flair}. */
    boolean trail=true, halo=true, ripples=true, fireflies=true, infoStrip=true, rainbow;
    int flairColor=0xffa57dff;
    /** More of {@link Flair}: wings, shards circling you and glowing footprints. */
    boolean wings, shards, footprints;
    /** The effect packs, see {@link Fx}. Each has one switch, and parts that can be left out. */
    boolean elytraFx, tips=true, speedLines=true, landing=true, flightHud=true;
    boolean hitFx, sparks=true, damage=true, killFx=true, popFx=true;
    static final String[] KILLS={"Souls","Burst","Lightning"};
    int killStyle=0;
    boolean crystalFx;
    int crystalSize=100, crystalSpin=100, crystalTint=0xffc58cff;
    boolean ambience, aurora=true, skyTint;
    int weather=1, weatherAmount=50, skyColor=0xff7b5cff, skyStrength=35;
    boolean blockGlide;
    int highlightColor=0xffc6abff;
    boolean crosshair, crossMoves=true;
    int crossStyle=0, crossSize=4, crossGap=2, crossColor=0xffffffff;
    boolean zoom;
    /** Hold a key to look around without turning, see {@link FreeLook}. */
    boolean freelook;
    /** Set once Zoom and Freelook have been switched on for this player; after that their switches are theirs. */
    boolean holdTools;
    int zoomLevel=4;
    boolean pulse;
    int pulseAt=8;
    /** How much is drawn (0 low, 1 medium, 2 high), and the frame rate under which effects thin out. 0 never does. */
    int fxQuality=2, fxGuard=45;
    Mode mode=Mode.CLASSIC;
    Method method=Method.BYPASS;
    Load load=Load.BALANCED;
    EnumSet<Kind> filters=EnumSet.allOf(Kind.class);
    /**
     * Structure Detector: find generated structures from the seed, the integrated server or blocks seen,
     * and let the Base Finder ignore clues inside them.
     */
    boolean structures, exactStructures=true, ignoreStructures=true, structureMarks=true;
    int structureRange=256, structureColor=0xff6fe5c1;
    /** A typed world seed for servers. Singleplayer worlds use their own seed and ignore this. */
    String seed="";
    /** Folder of the last imported schematic, so the file dialog opens where the person left off. */
    String lastFolder="";
    /** Path Finder: the destination (its Y may be {@link RouteSearch#ANY_Y}) and what it may do on the way. */
    int navX, navY, navZ, navDrop=3;
    boolean navSet, navSprint=true, navDoors=true, navSwim=true, navLeap, navBridge=true, navMine=true, navShow=true;
    /** Path Finder trips at least {@link #navElytraFrom} blocks long are flown with an elytra and rockets when carried. */
    boolean navElytra=true, navElytraSwap=true;
    int navElytraFrom=300, navElytraHeight=32;
    /** Auto Dig: the two corners, both included, and what it leaves alone. */
    int digAX, digAY, digAZ, digBX, digBY, digBZ;
    boolean digASet, digBSet, digKeep=true, digStopFull, digShow=true;
    /** Set a corner. Starting over with the first one forgets the second. Returns what to tell the player. */
    String digCorner(net.minecraft.util.math.BlockPos p,boolean first) {
        if (p==null) return "Look at a block first";
        if (first) { digAX=p.getX(); digAY=p.getY(); digAZ=p.getZ(); digASet=true; }
        else { digBX=p.getX(); digBY=p.getY(); digBZ=p.getZ(); digBSet=true; }
        return "Corner "+(first ? 1 : 2)+" at "+p.toShortString()+(digASet && digBSet ? " · "+AutoDig.size(this) : "");
    }
    /** Auto Eat: from how many hunger points down, also when hurt, and whether golden apples may go. */
    boolean autoEat, eatHurt=true, eatGolden;
    int eatAt=14;
    /** Auto Eat: a golden apple when health runs low, even with a full stomach, and a notice when food runs out. */
    boolean eatRescue, eatWarn=true;
    int eatRescueAt=8;
    /** FreeCam: the wheel changes the speed, and getting hit doesn't end it. */
    boolean camScroll=true, camStay;
    /** Auto Tool: take tools from the whole inventory, and go back to the item held before. Tool Saver: uses to spare. */
    boolean autoTool, toolBag=true, toolBack=true, toolSaver;
    int toolMin=10;
    /** Auto Tool: which enchantment comes before speed. Tool Saver: also warn about worn armor. */
    static final String[] PREFER={"Fastest","Smart","Silk Touch","Fortune"};
    int toolPrefer=1;
    boolean gearWarn=true;
    /** Task Queue: begin again after the last step. */
    boolean queueRepeat;
    /** Waypoints: saved places shown in the world. A range of 0 shows them from any distance. */
    boolean waypoints, wayBeams=true, wayNames=true;
    int wayRange=0;
    /** Waypoints: keep the place of the last death, and show Overworld places in the Nether and the other way round. */
    boolean wayDeath=true, wayLink;
    /** Menu accent: normal, bright and deep shade. */
    enum Accent {
        VIOLET("Violet",0xffa57dff,0xffc6abff,0xff7c4dff), PINK("Pink",0xffe08cff,0xffeebcff,0xffb84de0),
        BLUE("Blue",0xff7fb7ff,0xffb0d3ff,0xff3f86e8), MINT("Mint",0xff6fe5c1,0xffa6f2da,0xff2fb890),
        AMBER("Amber",0xffffc070,0xffffdba8,0xffe0922e), ROSE("Rose",0xffff7a9a,0xffffabbf,0xffe0456b);
        final String title;
        final int color, bright, deep;
        Accent(String title,int color,int bright,int deep) { this.title=title; this.color=color; this.bright=bright; this.deep=deep; }
    }
    /** Menu panels, in order. "Pinned" holds the modules the person chose and only shows when there are any. */
    static final java.util.List<String> PANELS=java.util.List.of("PvP","Finders","Automation","Upkeep","Visuals","Configs","Settings","Appearance","Pinned");
    /** The panel a module belongs to. A module this list doesn't know goes under Settings, so it is never lost. */
    static String panelOf(String module) {
        return switch (module) {
            case "Shield Breaker","Hit Select","Target HUD","Auto Refill","TriggerBot","AimAssist","WTap","Auto Crystal", "Anchor Macro", "Auto Totem", "Fast EXP" -> "PvP";
            case "Block ESP", "Player Detector", "Vanish Detector", "Storage ESP", "Spawner ESP", "Entity ESP", "Base ESP", "Base Finder", "Structures", "Amethyst", "Waypoints", "Scan Display" -> "Finders";
            case "AutoBuild", "Auto Dig", "Path Finder", "Base Hunt", "Task Queue" -> "Automation";
            case "Auto Eat", "Auto Tool", "Tool Saver" -> "Upkeep";
            case "World Effects", "Flair", "Elytra FX", "Hit FX", "Crystal FX", "Ambience", "Block Highlight", "Crosshair", "Zoom", "Low Health", "FreeCam", "Freelook" -> "Visuals";
            case "Config Center" -> "Configs";
            case "Theme", "Interface", "Notifications", "HUD" -> "Appearance";
            default -> "Settings";
        };
    }
    /** Menu layout: small rows, accent, pinned modules, and where panels were dragged to, in 1/10000 of the window. */
    boolean menuCompact=true;
    Accent menuAccent=Accent.VIOLET;
    java.util.TreeSet<String> menuPinned=new java.util.TreeSet<>();
    java.util.TreeMap<String,int[]> menuSpots=new java.util.TreeMap<>();
    /** Open panels ("panel:" and their name) and modules. Never saved, so every game starts with all of them closed. */
    transient java.util.Set<String> menuOpen=new java.util.HashSet<>();

    // ------------------------------------------------------------------ appearance (2.9)

    /** The chosen theme's name and the palette in use, see {@link Theme}. */
    String theme="Midnight";
    Theme.Palette palette=new Theme.Palette();
    /** ClickGUI: panel width and panel opacity in percent, labels, descriptions, reduced motion and performance mode. */
    int menuWidth=100, menuOpacity=100;
    boolean keybindLabels=true, hoverDescriptions=true, reducedMotion, performanceMode;
    /** Favorite modules sort first and have their own filter. Recently used ones, newest first. */
    java.util.TreeSet<String> menuFavorites=new java.util.TreeSet<>();
    java.util.ArrayList<String> menuRecent=new java.util.ArrayList<>();
    /** A key per module that switches it on or off, by module name. */
    java.util.TreeMap<String,Integer> moduleKeys=new java.util.TreeMap<>();
    /** Notifications: on, module switches, sound, seconds shown, how many at once, opacity and corner (0 TL, 1 TR, 2 BL, 3 BR). */
    boolean notify=true, notifyModules=true, notifySound;
    int notifyTime=3, notifyMax=4, notifyOpacity=94, notifyCorner=3;
    /** HUD: where each element sits and how it looks, see {@link Hud}. */
    java.util.TreeMap<String,Hud.Spot> hud=new java.util.TreeMap<>();
    /** HUD editor: snap to an 8 pixel grid, and fill empty elements with example data. */
    boolean hudGrid, hudPreview=true;
    /** Watermark parts. */
    boolean wmFps=true, wmPing=true, wmTime=true, wmName;
    /** Active module list: alignment (0 auto, 1 left, 2 right), background, side bars, mode labels, gradient text and line gap. */
    int listAlign=0, listSpacing=1;
    boolean listBackground=true, listBars=true, listModes=true, listGradient=true;
    private static java.util.TreeMap<String,Hud.Spot> spotsCopy(java.util.Map<String,Hud.Spot> from) {
        var out=new java.util.TreeMap<String,Hud.Spot>();
        from.forEach((k,v)->out.put(k,v.copy()));
        return out;
    }
    /** Everything about how Foundation looks, which presets leave alone. */
    void lookFrom(Settings o) {
        theme=o.theme; palette=o.palette.copy();
        menuWidth=o.menuWidth; menuOpacity=o.menuOpacity; keybindLabels=o.keybindLabels; hoverDescriptions=o.hoverDescriptions;
        reducedMotion=o.reducedMotion; performanceMode=o.performanceMode;
        menuFavorites=new java.util.TreeSet<>(o.menuFavorites); menuRecent=new java.util.ArrayList<>(o.menuRecent);
        notify=o.notify; notifyModules=o.notifyModules; notifySound=o.notifySound; notifyTime=o.notifyTime; notifyMax=o.notifyMax;
        notifyOpacity=o.notifyOpacity; notifyCorner=o.notifyCorner;
        hud=spotsCopy(o.hud); hudGrid=o.hudGrid; hudPreview=o.hudPreview;
        wmFps=o.wmFps; wmPing=o.wmPing; wmTime=o.wmTime; wmName=o.wmName;
        listAlign=o.listAlign; listSpacing=o.listSpacing; listBackground=o.listBackground; listBars=o.listBars; listModes=o.listModes; listGradient=o.listGradient;
    }
    /** Remember a module as used just now. */
    void used(String module) {
        menuRecent.remove(module);
        menuRecent.addFirst(module);
        while (menuRecent.size()>8) menuRecent.removeLast();
    }
    private static java.util.TreeMap<String,int[]> spots(java.util.Map<String,int[]> from) {
        var out=new java.util.TreeMap<String,int[]>();
        from.forEach((k,v)->out.put(k,v.clone()));
        return out;
    }

    /** The preset that matches the current sensitivity, or null when the values were tuned by hand. */
    Preset preset() {
        for (var p:Preset.values()) if (p.threshold==threshold && p.variety==variety) return p;
        return null;
    }
    void nextPreset() {
        cyclePreset(1);
    }
    void cyclePreset(int direction) {
        var now=preset();
        var all=Preset.values();
        var next=now==null ? Preset.BALANCED : all[Math.floorMod(now.ordinal()+direction,all.length)];
        threshold=next.threshold;
        variety=next.variety;
    }
    /** A game Foundation was injected into has no PvP modules, so a config cannot switch them on there. */
    void pvpOff() {
        breaker=hitSelect=targetHud=refill=trigger=aim=tap=autoCrystal=autoTotem=anchorMacro=fastExp=false;
    }
    /** Switch every module and on-screen effect off. Their settings stay as they are. */
    void allOff() {
        breaker=hitSelect=targetHud=refill=false;
        trigger=aim=tap=false;
        autoCrystal=autoTotem=anchorMacro=fastExp=false;
        blockEsp=storageEsp=spawnerEsp=playerDetector=vanishDetector=entityEsp=bases=baseEsp=crystals=structures=waypoints=false;
        autoEat=autoTool=toolSaver=false;
        beams=sonar=buildFx=compass=false;
        trail=halo=ripples=fireflies=infoStrip=wings=shards=footprints=false;
        elytraFx=hitFx=crystalFx=ambience=blockGlide=crosshair=zoom=freelook=pulse=false;
    }
    /** Zoom and Freelook only act while their key is held, so they start on, once, for files that predate that. */
    void holdDefaults() {
        if (holdTools) return;
        zoom=freelook=holdTools=true;
    }
    /** How the game starts: everything off, and everything in the menu closed. */
    void launch() {
        // Zoom and Freelook do nothing until their key is held, so they stay as you left them.
        boolean keptZoom=zoom, keptLook=freelook;
        allOff();
        zoom=keptZoom; freelook=keptLook;
        menuOpen.clear();
    }
    /** The cards that have something switched on, for preset summaries. */
    java.util.List<String> enabled() {
        var on=new java.util.ArrayList<String>();
        if (blockEsp) on.add("Block ESP");
        if (bases) on.add("Base Finder");
        if (baseEsp) on.add("Base ESP");
        if (entityEsp) on.add("Entity ESP");
        if (storageEsp) on.add("Storage ESP");
        if (spawnerEsp) on.add("Spawner ESP");
        if (playerDetector) on.add("Player Detector");
        if (vanishDetector) on.add("Vanish Detector");
        if (structures) on.add("Structures");
        if (crystals) on.add("Amethyst");
        if (waypoints) on.add("Waypoints");
        if (autoEat) on.add("Auto Eat");
        if (autoTool) on.add("Auto Tool");
        if (toolSaver) on.add("Tool Saver");
        if (beams || sonar || buildFx || compass) on.add("World Effects");
        if (trail || halo || ripples || fireflies || infoStrip || wings || shards || footprints) on.add("Flair");
        if (elytraFx) on.add("Elytra FX");
        if (hitFx) on.add("Hit FX");
        if (crystalFx) on.add("Crystal FX");
        if (ambience) on.add("Ambience");
        if (blockGlide) on.add("Block Highlight");
        if (crosshair) on.add("Crosshair");
        if (zoom) on.add("Zoom");
        if (freelook) on.add("Freelook");
        if (pulse) on.add("Low Health");
        return on;
    }
    /** Take over what belongs to the person rather than to a preset: menu layout, seed and schematic folder. */
    void keepPersonal(Settings o) {
        menuCompact=o.menuCompact; menuAccent=o.menuAccent; menuPinned=new java.util.TreeSet<>(o.menuPinned); menuSpots=spots(o.menuSpots);
        seed=o.seed; lastFolder=o.lastFolder;
        lookFrom(o);
        placesFrom(o);
    }
    /** The Path Finder's destination and Auto Dig's corners. */
    void placesFrom(Settings o) {
        navX=o.navX; navY=o.navY; navZ=o.navZ; navSet=o.navSet;
        corners(o);
    }
    private void corners(Settings o) {
        digAX=o.digAX; digAY=o.digAY; digAZ=o.digAZ; digASet=o.digASet;
        digBX=o.digBX; digBY=o.digBY; digBZ=o.digBZ; digBSet=o.digBSet;
    }
    /** Copy every value from another instance. The screen keeps a reference to this object, so reset in place. */
    void copyFrom(Settings o) {
        autoCrystal=o.autoCrystal; autoTotem=o.autoTotem;
        breaker=o.breaker;hitSelect=o.hitSelect;targetHud=o.targetHud;refill=o.refill;
        restoreAxe=o.restoreAxe;showEffects=o.showEffects;
        hitWindow=o.hitWindow;hitCharge=o.hitCharge;hudHold=o.hudHold;targetTint=o.targetTint;refillDelay=o.refillDelay;
        trigger=o.trigger;
        triggerMode=o.triggerMode;
        sensitivity=o.sensitivity;
        reaction=o.reaction;
        variation=o.variation;
        triggerWeak=o.triggerWeak;
        triggerMobs=o.triggerMobs;
        triggerHud=o.triggerHud;
        triggerColor=o.triggerColor;
        aim=o.aim;
        aimMode=o.aimMode;
        aimRange=o.aimRange;
        aimSpeed=o.aimSpeed; aimSmooth=o.aimSmooth;
        aimFov=o.aimFov;
        aimVar=o.aimVar;
        aimWeak=o.aimWeak;
        aimMobs=o.aimMobs;
        aimHud=o.aimHud;
        aimColor=o.aimColor;
        tap=o.tap;
        tapMode=o.tapMode;
        tapMin=o.tapMin;
        tapMax=o.tapMax;
        tapLength=o.tapLength;
        tapWalk=o.tapWalk;
        tapHud=o.tapHud;
        tapColor=o.tapColor;
        anchorMacro=o.anchorMacro;
        fastExp=o.fastExp;
        expRate=o.expRate; expLimit=o.expLimit; expSwing=o.expSwing;
        anchorClickRmb=o.anchorClickRmb;
        anchorMode=o.anchorMode;
        anchorTint=o.anchorTint;
        anchorReach=o.anchorReach; explodeSlot=o.explodeSlot;
        anchorSwing=o.anchorSwing;
        anchorTurn=o.anchorTurn;
        anchorInstant=o.anchorInstant;
        safeAnchor=o.safeAnchor; anchorSwitchDelay=o.anchorSwitchDelay;
        anchorDelay=o.anchorDelay;
        anchorJitter=o.anchorJitter;
        anchorDeflect=o.anchorDeflect;
        anchorPlayers=o.anchorPlayers;
        anchorHostiles=o.anchorHostiles;
        anchorDamage=o.anchorDamage;
        anchorMin=o.anchorMin;
        anchorMax=o.anchorMax;
        anchorHud=o.anchorHud;
        crystalMode=o.crystalMode; totemMode=o.totemMode;
        autoPlace=o.autoPlace; autoHit=o.autoHit; doubleTap=o.doubleTap; syncDamage=o.syncDamage;
        crystalHoldRmb=o.crystalHoldRmb;
        headBob=o.headBob; pauseKill=o.pauseKill; targetPlayers=o.targetPlayers; targetHostiles=o.targetHostiles;
        crystalHud=o.crystalHud; totemHud=o.totemHud; hotbarFirst=o.hotbarFirst; hoverTotem=o.hoverTotem; hoverSlot=o.hoverSlot;
        alerts=o.alerts; placeDelay=o.placeDelay; hitDelay=o.hitDelay; jitter=o.jitter;
        combatRange=o.combatRange; killDelay=o.killDelay; totemHealth=o.totemHealth; totemDelay=o.totemDelay;
        attackTint=o.attackTint; totemTint=o.totemTint;
        version=o.version; speed=o.speed; range=o.range; crystalRange=o.crystalRange; threshold=o.threshold;
        variety=o.variety; minimumCells=o.minimumCells; maxCards=o.maxCards; mergeRadius=o.mergeRadius;
        blockEsp=o.blockEsp; espTracers=o.espTracers; espRange=o.espRange; espColor=o.espColor;
        espBlocks=new java.util.LinkedHashSet<>(o.espBlocks); shortcuts=o.shortcuts.clone();
        rescan=o.rescan; baseColor=o.baseColor; crystalColor=o.crystalColor; cardColor=o.cardColor;
        textColor=o.textColor; baseBand=o.baseBand; baseEsp=o.baseEsp; baseEspTracers=o.baseEspTracers; baseEspSkip=o.baseEspSkip; baseEspAlerts=o.baseEspAlerts;
        baseEspRange=o.baseEspRange; baseEspY=o.baseEspY; baseEspMin=o.baseEspMin; baseEspStorage=o.baseEspStorage; baseEspWire=o.baseEspWire;
        huntY=o.huntY; huntReact=o.huntReact; huntStop=o.huntStop; huntMine=o.huntMine; huntSave=o.huntSave; huntSafe=o.huntSafe; huntLeads=o.huntLeads;
        storageEsp=o.storageEsp; storageTracers=o.storageTracers; storageFill=o.storageFill; spawnerEsp=o.spawnerEsp; spawnerTracers=o.spawnerTracers;
        spawnerTrials=o.spawnerTrials; spawnerAlerts=o.spawnerAlerts; storageRange=o.storageRange; storageShow=o.storageShow; spawnerRange=o.spawnerRange;
        spawnerColor=o.spawnerColor; playerDetector=o.playerDetector; detectorBeams=o.detectorBeams; detectorTracers=o.detectorTracers;
        detectorArrows=o.detectorArrows; detectorList=o.detectorList; detectorAlerts=o.detectorAlerts; detectorKeep=o.detectorKeep; detectorColor=o.detectorColor;
        detectorThunder=o.detectorThunder; detectorEvents=o.detectorEvents; detectorSignalMinutes=o.detectorSignalMinutes;
        vanishDetector=o.vanishDetector; vanishBoxes=o.vanishBoxes; vanishList=o.vanishList; vanishAlerts=o.vanishAlerts;
        entityEsp=o.entityEsp; entityPlayers=o.entityPlayers; entityHostiles=o.entityHostiles; entityCreatures=o.entityCreatures; entityItems=o.entityItems;
        entityOther=o.entityOther; entityTracers=o.entityTracers; entityNames=o.entityNames; entityPlayerColor=o.entityPlayerColor;
        entityHostileColor=o.entityHostileColor; entityCreatureColor=o.entityCreatureColor; entityItemColor=o.entityItemColor;
        bases=o.bases; crystals=o.crystals; tracers=o.tracers; cards=o.cards;
        outlines=o.outlines; distance=o.distance; baseTracers=o.baseTracers; mode=o.mode; method=o.method;
        load=o.load; buildSpeed=o.buildSpeed; autoWalk=o.autoWalk; buildRestock=o.buildRestock; buildBoxes=o.buildBoxes; strictAim=o.strictAim; natural=o.natural;
        boxStyle=o.boxStyle; ghostOpacity=o.ghostOpacity; beams=o.beams; sonar=o.sonar; buildFx=o.buildFx; compass=o.compass;
        trail=o.trail; halo=o.halo; ripples=o.ripples; fireflies=o.fireflies; infoStrip=o.infoStrip; rainbow=o.rainbow; flairColor=o.flairColor;
        wings=o.wings; shards=o.shards; footprints=o.footprints; elytraFx=o.elytraFx; tips=o.tips; speedLines=o.speedLines;
        landing=o.landing; flightHud=o.flightHud; hitFx=o.hitFx; sparks=o.sparks; damage=o.damage; killFx=o.killFx;
        popFx=o.popFx; crystalFx=o.crystalFx; ambience=o.ambience; aurora=o.aurora; skyTint=o.skyTint; blockGlide=o.blockGlide;
        crosshair=o.crosshair; crossMoves=o.crossMoves; zoom=o.zoom; freelook=o.freelook; holdTools=o.holdTools; pulse=o.pulse; espOres=o.espOres; espFill=o.espFill;
        findAlerts=o.findAlerts; findSave=o.findSave; structureNames=o.structureNames; cardHeight=o.cardHeight; eatRescue=o.eatRescue; eatWarn=o.eatWarn;
        camScroll=o.camScroll; camStay=o.camStay; gearWarn=o.gearWarn; wayDeath=o.wayDeath; wayLink=o.wayLink; killStyle=o.killStyle;
        crystalSize=o.crystalSize; crystalSpin=o.crystalSpin; weather=o.weather; weatherAmount=o.weatherAmount; skyStrength=o.skyStrength; crossStyle=o.crossStyle;
        crossSize=o.crossSize; crossGap=o.crossGap; zoomLevel=o.zoomLevel; pulseAt=o.pulseAt; fxQuality=o.fxQuality; fxGuard=o.fxGuard;
        cardSort=o.cardSort; workHealth=o.workHealth; eatRescueAt=o.eatRescueAt; toolPrefer=o.toolPrefer; crystalTint=o.crystalTint; skyColor=o.skyColor;
        highlightColor=o.highlightColor; crossColor=o.crossColor;
        filters=EnumSet.noneOf(Kind.class);
        filters.addAll(o.filters);
        lastFolder=o.lastFolder;
        navX=o.navX; navY=o.navY; navZ=o.navZ; navSet=o.navSet; navDrop=o.navDrop;
        corners(o);
        digKeep=o.digKeep; digStopFull=o.digStopFull; digShow=o.digShow;
        navSprint=o.navSprint; navDoors=o.navDoors; navSwim=o.navSwim; navLeap=o.navLeap; navBridge=o.navBridge; navMine=o.navMine; navShow=o.navShow;
        navElytra=o.navElytra; navElytraSwap=o.navElytraSwap; navElytraFrom=o.navElytraFrom; navElytraHeight=o.navElytraHeight;
        menuCompact=o.menuCompact; menuAccent=o.menuAccent; menuPinned=new java.util.TreeSet<>(o.menuPinned); menuSpots=spots(o.menuSpots);
        autoEat=o.autoEat; eatHurt=o.eatHurt; eatGolden=o.eatGolden; eatAt=o.eatAt;
        autoTool=o.autoTool; toolBag=o.toolBag; toolBack=o.toolBack; toolSaver=o.toolSaver; toolMin=o.toolMin; queueRepeat=o.queueRepeat;
        waypoints=o.waypoints; wayBeams=o.wayBeams; wayNames=o.wayNames; wayRange=o.wayRange;
        structures=o.structures; exactStructures=o.exactStructures; ignoreStructures=o.ignoreStructures;
        structureMarks=o.structureMarks; structureRange=o.structureRange; structureColor=o.structureColor; seed=o.seed;
        moduleKeys=new java.util.TreeMap<>(o.moduleKeys);
        lookFrom(o);
    }

    private static int integer(JsonObject o,String key,int fallback,int min,int max) {
        try {
            var e=o.get(key);
            if (e==null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber()) return fallback;
            return (int)Math.clamp(e.getAsLong(),min,max);
        } catch (RuntimeException ex) { return fallback; }
    }
    private static boolean bool(JsonObject o,String key,boolean fallback) {
        var e=o.get(key);
        return e!=null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isBoolean() ? e.getAsBoolean() : fallback;
    }
    /** Colors always keep a fully opaque alpha, so a hand edited value can never make the overlay invisible. */
    private static int color(JsonObject o,String key,int fallback) {
        try {
            var e=o.get(key);
            if (e==null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber()) return fallback;
            return 0xff000000 | ((int)e.getAsLong() & 0xffffff);
        } catch (RuntimeException ex) { return fallback; }
    }
    private static <E extends Enum<E>> E choice(JsonObject o,String key,Class<E> type,E fallback) {
        try {
            var e=o.get(key);
            if (e==null || !e.isJsonPrimitive()) return fallback;
            return Enum.valueOf(type,e.getAsString());
        } catch (RuntimeException ex) { return fallback; }
    }
    private static void names(JsonObject o,String key,java.util.Set<String> into) {
        var e=o.get(key);
        if (e==null || !e.isJsonArray()) return;
        for (var item:e.getAsJsonArray())
            if (item.isJsonPrimitive() && item.getAsString().length()<=40 && into.size()<64) into.add(item.getAsString());
    }
    static Settings read(Path file) {
        var s=new Settings();
        try {
            if (!Files.isRegularFile(file) || Files.size(file)>=262144) return s;
            var root=JsonParser.parseString(Files.readString(file));
            if (!root.isJsonObject()) return s;
            var o=root.getAsJsonObject();
            s.restoreAxe=bool(o,"restoreAxe",s.restoreAxe);
            s.showEffects=bool(o,"showEffects",s.showEffects);
            s.hitWindow=integer(o,"hitWindow",s.hitWindow,0,10);
            s.hitCharge=integer(o,"hitCharge",s.hitCharge,1,100);
            s.hudHold=integer(o,"hudHold",s.hudHold,0,100);
            s.refillDelay=integer(o,"refillDelay",s.refillDelay,0,20);
            s.targetTint=color(o,"targetTint",s.targetTint);
            s.triggerMode=integer(o,"triggerMode",s.triggerMode,0,2);
            s.sensitivity=integer(o,"sensitivity",s.sensitivity,1,25);
            s.reaction=integer(o,"reaction",s.reaction,0,20);
            s.variation=integer(o,"variation",s.variation,0,10);
            s.triggerWeak=bool(o,"triggerWeak",s.triggerWeak);
            s.triggerMobs=bool(o,"triggerMobs",s.triggerMobs);
            s.triggerHud=bool(o,"triggerHud",s.triggerHud);
            s.triggerColor=color(o,"triggerColor",s.triggerColor);
            s.aimMode=integer(o,"aimMode",s.aimMode,0,2);
            s.aimRange=integer(o,"aimRange",s.aimRange,1,10);
            s.aimSmooth=integer(o,"aimSmooth",s.aimSmooth,0,100);
            s.aimSpeed=integer(o,"aimSpeed",s.aimSpeed,1,45);
            s.aimFov=integer(o,"aimFov",s.aimFov,5,180);
            s.aimVar=integer(o,"aimVar",s.aimVar,0,40);
            s.aimWeak=bool(o,"aimWeak",s.aimWeak);
            s.aimMobs=bool(o,"aimMobs",s.aimMobs);
            s.aimHud=bool(o,"aimHud",s.aimHud);
            s.aimColor=color(o,"aimColor",s.aimColor);
            s.tapMode=integer(o,"tapMode",s.tapMode,0,1);
            s.tapMin=integer(o,"tapMin",s.tapMin,0,10);
            s.tapMax=integer(o,"tapMax",s.tapMax,0,15);
            s.tapLength=integer(o,"tapLength",s.tapLength,1,6);
            s.tapWalk=bool(o,"tapWalk",s.tapWalk);
            s.tapHud=bool(o,"tapHud",s.tapHud);
            s.tapColor=color(o,"tapColor",s.tapColor);
            s.anchorMode=choice(o,"anchorMode",AnchorMode.class,s.anchorMode);
            s.anchorTint=color(o,"anchorTint",s.anchorTint);
            s.explodeSlot=integer(o,"explodeSlot",0,0,9);
            s.anchorReach=integer(o,"anchorReach",s.anchorReach,1,6);
            s.expRate=integer(o,"expRate",s.expRate,1,20);
            s.expLimit=integer(o,"expLimit",s.expLimit,0,64);
            s.expSwing=bool(o,"expSwing",s.expSwing);
            s.anchorSwing=bool(o,"anchorSwing",s.anchorSwing);
            s.anchorClickRmb=bool(o,"anchorClickRmb",bool(o,"anchorHoldRmb",s.anchorClickRmb));
            s.anchorTurn=integer(o,"anchorTurn",s.anchorTurn,5,180);
            s.anchorInstant=bool(o,"anchorInstant",s.anchorInstant);
            s.safeAnchor=bool(o,"safeAnchor",false);
            s.anchorSwitchDelay=integer(o,"anchorSwitchDelay",1,0,5);
            s.anchorDelay=integer(o,"anchorDelay",s.anchorDelay,0,20);
            s.anchorJitter=integer(o,"anchorJitter",s.anchorJitter,0,10);
            s.anchorDeflect=bool(o,"anchorDeflect",s.anchorDeflect);
            s.anchorPlayers=bool(o,"anchorPlayers",s.anchorPlayers);
            s.anchorHostiles=bool(o,"anchorHostiles",s.anchorHostiles);
            s.anchorDamage=bool(o,"anchorDamage",s.anchorDamage);
            s.anchorMin=integer(o,"anchorMin",s.anchorMin,1,70);
            s.anchorMax=integer(o,"anchorMax",s.anchorMax,0,71);
            s.anchorHud=bool(o,"anchorHud",s.anchorHud);
            s.crystalMode=choice(o,"crystalMode",CrystalMode.class,s.crystalMode);
            s.totemMode=choice(o,"totemMode",TotemMode.class,s.totemMode);
            s.autoPlace=bool(o,"autoPlace",s.autoPlace);
            s.crystalHoldRmb=bool(o,"crystalHoldRmb",s.crystalHoldRmb);
            s.autoHit=bool(o,"autoHit",s.autoHit);
            s.doubleTap=bool(o,"doubleTap",s.doubleTap);
            s.syncDamage=bool(o,"syncDamage",s.syncDamage);
            s.headBob=bool(o,"headBob",s.headBob);
            s.pauseKill=bool(o,"pauseKill",s.pauseKill);
            s.targetPlayers=bool(o,"targetPlayers",s.targetPlayers);
            s.targetHostiles=bool(o,"targetHostiles",s.targetHostiles);
            s.crystalHud=bool(o,"crystalHud",s.crystalHud);
            s.totemHud=bool(o,"totemHud",s.totemHud);
            s.hotbarFirst=bool(o,"hotbarFirst",s.hotbarFirst);
            s.hoverSlot=integer(o,"hoverSlot",s.hoverSlot,1,9);
            s.hoverTotem=bool(o,"hoverTotem",s.hoverTotem);
            s.alerts=bool(o,"alerts",s.alerts);
            s.placeDelay=integer(o,"placeDelay",s.placeDelay,1,40);
            s.hitDelay=integer(o,"hitDelay",s.hitDelay,1,40);
            s.jitter=integer(o,"jitter",s.jitter,0,20);
            s.combatRange=integer(o,"combatRange",s.combatRange,2,10);
            s.killDelay=integer(o,"killDelay",s.killDelay,1,200);
            s.totemHealth=integer(o,"totemHealth",s.totemHealth,1,40);
            s.totemDelay=integer(o,"totemDelay",s.totemDelay,0,40);
            s.attackTint=color(o,"attackTint",s.attackTint);
            s.totemTint=color(o,"totemTint",s.totemTint);
            s.speed=integer(o,"speed",s.speed,1,50);
            s.range=integer(o,"range",s.range,16,128);
            s.crystalRange=integer(o,"crystalRange",s.crystalRange,16,128);
            s.threshold=integer(o,"threshold",s.threshold,1,80);
            s.variety=integer(o,"variety",s.variety,1,Kind.values().length);
            s.minimumCells=integer(o,"minimumCells",s.minimumCells,1,64);
            s.maxCards=integer(o,"maxCards",s.maxCards,1,8);
            s.mergeRadius=integer(o,"mergeRadius",s.mergeRadius,0,64);
            s.rescan=integer(o,"rescan",s.rescan,1,30);
            s.blockEsp=bool(o,"blockEsp",false); s.espTracers=bool(o,"espTracers",false);
            s.espRange=integer(o,"espRange",32,8,64); s.espColor=color(o,"espColor",s.espColor);
            if (o.get("espBlocks") instanceof com.google.gson.JsonArray) { s.espBlocks.clear(); names(o,"espBlocks",s.espBlocks); }
            if (o.get("shortcuts") instanceof com.google.gson.JsonArray keys) {
                for(int i=0;i<Math.min(s.shortcuts.length,keys.size());i++) try {
                    int k=keys.get(i).getAsInt();
                    if ((i!=0 && k==-1) || (k>=32 && k<=348 && k!=256)) s.shortcuts[i]=k;
                } catch (RuntimeException ignored) {}
            }
            s.baseColor=color(o,"baseColor",s.baseColor);
            s.crystalColor=color(o,"crystalColor",s.crystalColor);
            s.cardColor=color(o,"cardColor",s.cardColor);
            s.textColor=color(o,"textColor",s.textColor);
            s.bases=bool(o,"bases",s.bases);
            s.crystals=bool(o,"crystals",s.crystals);
            s.tracers=bool(o,"tracers",s.tracers);
            s.cards=bool(o,"cards",s.cards);
            s.outlines=bool(o,"outlines",s.outlines);
            s.distance=bool(o,"distance",s.distance);
            s.baseTracers=bool(o,"baseTracers",s.baseTracers);
            s.baseBand=integer(o,"baseBand",s.baseBand,0,256);
            s.storageEsp=bool(o,"storageEsp",false); s.storageTracers=bool(o,"storageTracers",false); s.storageFill=bool(o,"storageFill",true);
            s.spawnerEsp=bool(o,"spawnerEsp",false); s.spawnerTracers=bool(o,"spawnerTracers",true); s.spawnerTrials=bool(o,"spawnerTrials",true);
            s.spawnerAlerts=bool(o,"spawnerAlerts",true); s.storageRange=integer(o,"storageRange",16,2,32);
            s.storageShow=integer(o,"storageShow",StorageEsp.ALL,0,StorageEsp.ALL); s.spawnerRange=integer(o,"spawnerRange",16,2,32);
            s.spawnerColor=color(o,"spawnerColor",s.spawnerColor); s.playerDetector=bool(o,"playerDetector",false);
            s.detectorBeams=bool(o,"detectorBeams",true); s.detectorTracers=bool(o,"detectorTracers",true); s.detectorArrows=bool(o,"detectorArrows",true);
            s.detectorList=bool(o,"detectorList",true); s.detectorAlerts=bool(o,"detectorAlerts",true);
            s.detectorKeep=integer(o,"detectorKeep",60,0,600); s.detectorColor=color(o,"detectorColor",s.detectorColor);
            s.detectorThunder=bool(o,"detectorThunder",true); s.detectorEvents=bool(o,"detectorEvents",true);
            s.detectorSignalMinutes=integer(o,"detectorSignalMinutes",10,1,60);
            s.vanishDetector=bool(o,"vanishDetector",false); s.vanishBoxes=bool(o,"vanishBoxes",true); s.vanishList=bool(o,"vanishList",true); s.vanishAlerts=bool(o,"vanishAlerts",true);
            s.entityEsp=bool(o,"entityEsp",false); s.entityPlayers=bool(o,"entityPlayers",true); s.entityHostiles=bool(o,"entityHostiles",true);
            s.entityCreatures=bool(o,"entityCreatures",true); s.entityItems=bool(o,"entityItems",true); s.entityOther=bool(o,"entityOther",true);
            s.entityTracers=bool(o,"entityTracers",true); s.entityNames=bool(o,"entityNames",true);
            s.entityPlayerColor=color(o,"entityPlayerColor",s.entityPlayerColor); s.entityHostileColor=color(o,"entityHostileColor",s.entityHostileColor);
            s.entityCreatureColor=color(o,"entityCreatureColor",s.entityCreatureColor); s.entityItemColor=color(o,"entityItemColor",s.entityItemColor);
            s.baseEsp=bool(o,"baseEsp",false); s.baseEspTracers=bool(o,"baseEspTracers",true); s.baseEspSkip=bool(o,"baseEspSkip",true);
            s.baseEspAlerts=bool(o,"baseEspAlerts",true); s.baseEspRange=integer(o,"baseEspRange",8,2,16); s.baseEspY=integer(o,"baseEspY",0,-56,320);
            s.baseEspMin=integer(o,"baseEspMin",6,1,60); s.baseEspStorage=color(o,"baseEspStorage",s.baseEspStorage);
            s.baseEspWire=color(o,"baseEspWire",s.baseEspWire); s.huntY=integer(o,"huntY",-40,-59,0); s.huntReact=integer(o,"huntReact",0,0,2);
            s.huntStop=integer(o,"huntStop",8,4,32); s.huntMine=bool(o,"huntMine",true); s.huntSave=bool(o,"huntSave",true); s.huntSafe=bool(o,"huntSafe",true); s.huntLeads=bool(o,"huntLeads",true);
            s.buildSpeed=integer(o,"buildSpeed",s.buildSpeed,1,8);
            s.autoWalk=bool(o,"autoWalk",s.autoWalk);
            s.buildRestock=bool(o,"buildRestock",s.buildRestock);
            s.buildBoxes=bool(o,"buildBoxes",s.buildBoxes);
            s.strictAim=bool(o,"strictAim",s.strictAim);
            s.natural=bool(o,"natural",s.natural);
            s.boxStyle=choice(o,"boxStyle",BoxStyle.class,s.boxStyle);
            s.ghostOpacity=integer(o,"ghostOpacity",s.ghostOpacity,10,90);
            s.beams=bool(o,"beams",s.beams);
            s.sonar=bool(o,"sonar",s.sonar);
            s.buildFx=bool(o,"buildFx",s.buildFx);
            s.compass=bool(o,"compass",s.compass);
            s.trail=bool(o,"trail",s.trail);
            s.halo=bool(o,"halo",s.halo);
            s.ripples=bool(o,"ripples",s.ripples);
            s.fireflies=bool(o,"fireflies",s.fireflies);
            s.infoStrip=bool(o,"infoStrip",s.infoStrip);
            s.rainbow=bool(o,"rainbow",s.rainbow);
            s.flairColor=color(o,"flairColor",s.flairColor);
            s.wings=bool(o,"wings",s.wings);
            s.shards=bool(o,"shards",s.shards);
            s.footprints=bool(o,"footprints",s.footprints);
            s.elytraFx=bool(o,"elytraFx",s.elytraFx);
            s.tips=bool(o,"tips",s.tips);
            s.speedLines=bool(o,"speedLines",s.speedLines);
            s.landing=bool(o,"landing",s.landing);
            s.flightHud=bool(o,"flightHud",s.flightHud);
            s.hitFx=bool(o,"hitFx",s.hitFx);
            s.sparks=bool(o,"sparks",s.sparks);
            s.damage=bool(o,"damage",s.damage);
            s.killFx=bool(o,"killFx",s.killFx);
            s.popFx=bool(o,"popFx",s.popFx);
            s.crystalFx=bool(o,"crystalFx",s.crystalFx);
            s.ambience=bool(o,"ambience",s.ambience);
            s.aurora=bool(o,"aurora",s.aurora);
            s.skyTint=bool(o,"skyTint",s.skyTint);
            s.blockGlide=bool(o,"blockGlide",s.blockGlide);
            s.crosshair=bool(o,"crosshair",s.crosshair);
            s.crossMoves=bool(o,"crossMoves",s.crossMoves);
            s.zoom=bool(o,"zoom",s.zoom);
            s.freelook=bool(o,"freelook",s.freelook);
            s.holdTools=bool(o,"holdTools",false);
            s.pulse=bool(o,"pulse",s.pulse);
            s.espOres=bool(o,"espOres",s.espOres);
            s.espFill=bool(o,"espFill",s.espFill);
            s.findAlerts=bool(o,"findAlerts",s.findAlerts);
            s.findSave=bool(o,"findSave",s.findSave);
            s.structureNames=bool(o,"structureNames",s.structureNames);
            s.cardHeight=bool(o,"cardHeight",s.cardHeight);
            s.eatRescue=bool(o,"eatRescue",s.eatRescue);
            s.eatWarn=bool(o,"eatWarn",s.eatWarn);
            s.camScroll=bool(o,"camScroll",s.camScroll);
            s.camStay=bool(o,"camStay",s.camStay);
            s.gearWarn=bool(o,"gearWarn",s.gearWarn);
            s.wayDeath=bool(o,"wayDeath",s.wayDeath);
            s.wayLink=bool(o,"wayLink",s.wayLink);
            s.killStyle=integer(o,"killStyle",s.killStyle,0,2);
            s.crystalSize=integer(o,"crystalSize",s.crystalSize,50,200);
            s.crystalSpin=integer(o,"crystalSpin",s.crystalSpin,0,300);
            s.weather=integer(o,"weather",s.weather,0,4);
            s.weatherAmount=integer(o,"weatherAmount",s.weatherAmount,10,100);
            s.skyStrength=integer(o,"skyStrength",s.skyStrength,5,100);
            s.crossStyle=integer(o,"crossStyle",s.crossStyle,0,3);
            s.crossSize=integer(o,"crossSize",s.crossSize,1,12);
            s.crossGap=integer(o,"crossGap",s.crossGap,0,10);
            s.zoomLevel=integer(o,"zoomLevel",s.zoomLevel,2,10);
            s.pulseAt=integer(o,"pulseAt",s.pulseAt,1,20);
            s.fxQuality=integer(o,"fxQuality",s.fxQuality,0,2);
            s.fxGuard=integer(o,"fxGuard",s.fxGuard,0,120);
            s.cardSort=integer(o,"cardSort",s.cardSort,0,1);
            s.workHealth=integer(o,"workHealth",s.workHealth,2,20);
            s.eatRescueAt=integer(o,"eatRescueAt",s.eatRescueAt,2,18);
            s.toolPrefer=integer(o,"toolPrefer",s.toolPrefer,0,3);
            s.crystalTint=color(o,"crystalTint",s.crystalTint);
            s.skyColor=color(o,"skyColor",s.skyColor);
            s.highlightColor=color(o,"highlightColor",s.highlightColor);
            s.crossColor=color(o,"crossColor",s.crossColor);
            s.mode=choice(o,"mode",Mode.class,s.mode);
            s.method=choice(o,"method",Method.class,s.method);
            s.load=choice(o,"load",Load.class,s.load);
            var list=o.get("filters");
            if (list!=null && list.isJsonArray()) {
                var kinds=EnumSet.noneOf(Kind.class);
                for (var item:list.getAsJsonArray()) {
                    try { kinds.add(Kind.valueOf(item.getAsString())); }
                    catch (RuntimeException ignored) { /* an unknown clue type from another version */ }
                }
                if (integer(o,"version",1,1,VERSION)<5) kinds.addAll(SINCE_5);
                s.filters=kinds;
            }
            s.structures=bool(o,"structures",s.structures);
            s.exactStructures=bool(o,"exactStructures",s.exactStructures);
            s.ignoreStructures=bool(o,"ignoreStructures",s.ignoreStructures);
            s.structureMarks=bool(o,"structureMarks",s.structureMarks);
            s.structureRange=integer(o,"structureRange",s.structureRange,64,1024);
            s.structureColor=color(o,"structureColor",s.structureColor);
            var typed=o.get("seed");
            if (typed!=null && typed.isJsonPrimitive() && typed.getAsString().length()<=64) s.seed=typed.getAsString();
            s.navX=integer(o,"navX",0,-30_000_000,30_000_000);
            s.navY=integer(o,"navY",0,RouteSearch.ANY_Y,4096);
            s.navZ=integer(o,"navZ",0,-30_000_000,30_000_000);
            s.navDrop=integer(o,"navDrop",s.navDrop,1,3);
            s.navSet=bool(o,"navSet",false);
            s.navSprint=bool(o,"navSprint",s.navSprint);
            s.navDoors=bool(o,"navDoors",s.navDoors);
            s.navSwim=bool(o,"navSwim",s.navSwim);
            s.navLeap=bool(o,"navLeap",s.navLeap);
            s.navBridge=bool(o,"navBridge",s.navBridge);
            s.navMine=bool(o,"navMine",s.navMine);
            s.navShow=bool(o,"navShow",s.navShow);
            s.navElytra=bool(o,"navElytra",s.navElytra);
            s.navElytraSwap=bool(o,"navElytraSwap",s.navElytraSwap);
            s.navElytraFrom=integer(o,"navElytraFrom",s.navElytraFrom,64,5000);
            s.navElytraHeight=integer(o,"navElytraHeight",s.navElytraHeight,12,128);
            s.digAX=integer(o,"digAX",0,-30_000_000,30_000_000); s.digAY=integer(o,"digAY",0,-4096,4096); s.digAZ=integer(o,"digAZ",0,-30_000_000,30_000_000);
            s.digBX=integer(o,"digBX",0,-30_000_000,30_000_000); s.digBY=integer(o,"digBY",0,-4096,4096); s.digBZ=integer(o,"digBZ",0,-30_000_000,30_000_000);
            s.digASet=bool(o,"digASet",false); s.digBSet=bool(o,"digBSet",false);
            s.digKeep=bool(o,"digKeep",s.digKeep);
            s.digStopFull=bool(o,"digStopFull",s.digStopFull);
            s.digShow=bool(o,"digShow",s.digShow);
            s.autoEat=bool(o,"autoEat",s.autoEat);
            s.eatHurt=bool(o,"eatHurt",s.eatHurt);
            s.eatGolden=bool(o,"eatGolden",s.eatGolden);
            s.eatAt=integer(o,"eatAt",s.eatAt,1,19);
            s.autoTool=bool(o,"autoTool",s.autoTool);
            s.toolBag=bool(o,"toolBag",s.toolBag);
            s.toolBack=bool(o,"toolBack",s.toolBack);
            s.toolSaver=bool(o,"toolSaver",s.toolSaver);
            s.toolMin=integer(o,"toolMin",s.toolMin,2,200);
            s.queueRepeat=bool(o,"queueRepeat",s.queueRepeat);
            s.waypoints=bool(o,"waypoints",s.waypoints);
            s.wayBeams=bool(o,"wayBeams",s.wayBeams);
            s.wayNames=bool(o,"wayNames",s.wayNames);
            s.wayRange=integer(o,"wayRange",s.wayRange,0,10_000);
            s.menuCompact=bool(o,"menuCompact",s.menuCompact);
            s.menuAccent=choice(o,"menuAccent",Accent.class,s.menuAccent);
            names(o,"menuPinned",s.menuPinned);
            if (o.get("menuSpots") instanceof JsonObject all) for (var name:PANELS) {
                try {
                    var at=all.getAsJsonArray(name);
                    if (at!=null && at.size()==2) s.menuSpots.put(name,new int[]{Math.clamp(at.get(0).getAsInt(),0,10_000),Math.clamp(at.get(1).getAsInt(),0,10_000)});
                } catch (RuntimeException ignored) { /* back to its usual place */ }
            }
            // Appearance, added in 2.9. Older files have none of it and get the defaults.
            if (o.get("theme") instanceof JsonPrimitive th && th.getAsString().length()<=Theme.MAX_NAME) s.theme=th.getAsString();
            if (o.get("palette") instanceof JsonObject pal) {
                try { s.palette=Theme.read(pal,new Theme.Palette()); } catch (RuntimeException ignored) { /* keep the default palette */ }
            } else if (o.has("menuAccent")) {
                // A file from before themes: keep its accent on the Midnight palette.
                s.palette.accent=s.menuAccent.color; s.palette.accent2=s.menuAccent.deep;
                if (s.menuAccent!=Accent.VIOLET) s.theme=Theme.CUSTOM;
            }
            s.menuWidth=integer(o,"menuWidth",s.menuWidth,80,140);
            s.menuOpacity=integer(o,"menuOpacity",s.menuOpacity,40,100);
            s.keybindLabels=bool(o,"keybindLabels",s.keybindLabels);
            s.hoverDescriptions=bool(o,"hoverDescriptions",s.hoverDescriptions);
            s.reducedMotion=bool(o,"reducedMotion",s.reducedMotion);
            s.performanceMode=bool(o,"performanceMode",s.performanceMode);
            names(o,"menuFavorites",s.menuFavorites);
            var recent=new java.util.LinkedHashSet<String>();
            names(o,"menuRecent",recent);
            s.menuRecent.addAll(recent.stream().limit(8).toList());
            if (o.get("moduleKeys") instanceof JsonObject keys) for (var e:keys.entrySet()) {
                try {
                    int k=e.getValue().getAsInt();
                    if (e.getKey().length()<=40 && k>=32 && k<=348 && k!=256 && s.moduleKeys.size()<64) s.moduleKeys.put(e.getKey(),k);
                } catch (RuntimeException ignored) { /* an unreadable key stays unbound */ }
            }
            s.notify=bool(o,"notify",s.notify);
            s.notifyModules=bool(o,"notifyModules",s.notifyModules);
            s.notifySound=bool(o,"notifySound",s.notifySound);
            s.notifyTime=integer(o,"notifyTime",s.notifyTime,1,10);
            s.notifyMax=integer(o,"notifyMax",s.notifyMax,1,8);
            s.notifyOpacity=integer(o,"notifyOpacity",s.notifyOpacity,30,100);
            s.notifyCorner=integer(o,"notifyCorner",s.notifyCorner,0,3);
            if (o.get("hud") instanceof JsonObject spots) for (var e:spots.entrySet()) {
                if (Hud.known(e.getKey()) && e.getValue() instanceof JsonObject spot) s.hud.put(e.getKey(),Hud.Spot.read(spot));
            }
            s.hudGrid=bool(o,"hudGrid",s.hudGrid); s.hudPreview=bool(o,"hudPreview",s.hudPreview);
            s.wmFps=bool(o,"wmFps",s.wmFps); s.wmPing=bool(o,"wmPing",s.wmPing); s.wmTime=bool(o,"wmTime",s.wmTime); s.wmName=bool(o,"wmName",s.wmName);
            s.listAlign=integer(o,"listAlign",s.listAlign,0,2);
            s.listSpacing=integer(o,"listSpacing",s.listSpacing,0,6);
            s.listBackground=bool(o,"listBackground",s.listBackground);
            s.listBars=bool(o,"listBars",s.listBars);
            s.listModes=bool(o,"listModes",s.listModes);
            s.listGradient=bool(o,"listGradient",s.listGradient);
            var folder=o.get("lastFolder");
            if (folder!=null && folder.isJsonPrimitive() && folder.getAsString().length()<1024) s.lastFolder=folder.getAsString();
            s.version=VERSION;
        } catch (IOException | RuntimeException ex) {
            System.err.println("[Foundation] Could not read field settings: "+ex.getMessage());
            return new Settings();
        }
        return s;
    }
    /** The PvP switches are never kept in {@code settings.json}; only a config the user saves carries them. */
    void switchesFrom(JsonObject o) {
        breaker=bool(o,"breaker",false); hitSelect=bool(o,"hitSelect",false); targetHud=bool(o,"targetHud",false); refill=bool(o,"refill",false);
        trigger=bool(o,"trigger",false); aim=bool(o,"aim",false); tap=bool(o,"tap",false);
        autoCrystal=bool(o,"autoCrystal",false); autoTotem=bool(o,"autoTotem",false); anchorMacro=bool(o,"anchorMacro",false); fastExp=bool(o,"fastExp",false);
    }
    void save(Path file) throws IOException { save(file,false); }
    void save(Path file,boolean switches) throws IOException {
        Files.createDirectories(file.getParent());
        Path tmp=Files.createTempFile(file.getParent(),"settings",".tmp");
        try {
            version=VERSION;
            var gson=new GsonBuilder().setPrettyPrinting().create();
            var tree=gson.toJsonTree(this).getAsJsonObject();
            if (switches) {
                tree.addProperty("breaker",breaker); tree.addProperty("hitSelect",hitSelect); tree.addProperty("targetHud",targetHud); tree.addProperty("refill",refill);
                tree.addProperty("trigger",trigger); tree.addProperty("aim",aim); tree.addProperty("tap",tap);
                tree.addProperty("autoCrystal",autoCrystal); tree.addProperty("autoTotem",autoTotem); tree.addProperty("anchorMacro",anchorMacro); tree.addProperty("fastExp",fastExp);
            }
            Files.writeString(tmp,gson.toJson(tree));
            try {
                Files.move(tmp,file,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(tmp,file,StandardCopyOption.REPLACE_EXISTING);
            }
        } finally { Files.deleteIfExists(tmp); }
    }
}
