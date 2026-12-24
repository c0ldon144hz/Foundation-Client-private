package dev.foundation.game;

import java.util.*;
import java.util.function.*;
import net.minecraft.client.MinecraftClient;
import static dev.foundation.game.FieldTools.*;

/**
 * What the HUD and notifications need to know about each module: whether it is on, how to switch it, its mode label
 * and icon. The menu keeps its own, richer rows in {@link ToolScreen}; this list only reads and flips the same fields.
 */
final class Modules {
    /** {@code flip} is null for modules that are not a simple switch, such as AutoBuild. */
    record Module(String name,String icon,BooleanSupplier on,Runnable flip,Supplier<String> mode) {
        boolean switchable() { return flip!=null; }
    }
    private static Settings s() { return settings; }
    private static final Supplier<String> NONE=()->"";
    static final List<Module> ALL=List.of(
        new Module("Shield Breaker","pvp",()->s().breaker,()->s().breaker=!s().breaker,NONE),
        new Module("Hit Select","pvp",()->s().hitSelect,()->s().hitSelect=!s().hitSelect,()->s().hitCharge+"%"),
        new Module("Target HUD","pvp",()->s().targetHud,()->s().targetHud=!s().targetHud,NONE),
        new Module("Auto Refill","pvp",()->s().refill,()->s().refill=!s().refill,()->s().refillDelay+"t"),
        new Module("TriggerBot","pvp",()->s().trigger,()->s().trigger=!s().trigger,()->Settings.triggerModes[s().triggerMode]),
        new Module("AimAssist","pvp",()->s().aim,()->s().aim=!s().aim,()->Settings.aimModes[s().aimMode]),
        new Module("WTap","pvp",()->s().tap,()->s().tap=!s().tap,()->Settings.tapModes[s().tapMode]),
        new Module("Auto Crystal","pvp",()->s().autoCrystal,()->s().autoCrystal=!s().autoCrystal,()->switch (s().crystalMode) { case CLASSIC -> "Classic"; case ANBS -> "ANBS+"; case SILENT -> "Silent"; }),
        new Module("Anchor Macro","pvp",()->s().anchorMacro,()->s().anchorMacro=!s().anchorMacro,NONE),
        new Module("Auto Totem","pvp",()->s().autoTotem,()->s().autoTotem=!s().autoTotem,()->s().totemMode==Settings.TotemMode.CLASSIC ? "Classic" : "Silent"),
        new Module("Fast EXP","pvp",()->s().fastExp,()->s().fastExp=!s().fastExp,()->s().expRate+"/s"),
        new Module("Block ESP","finders",()->s().blockEsp,()->s().blockEsp=!s().blockEsp,()->s().espBlocks.size()+" blocks"),
        new Module("Player Detector","finders",()->s().playerDetector,()->s().playerDetector=!s().playerDetector,()->detector.list.size()+" found"),
        new Module("Vanish Detector","finders",()->s().vanishDetector,()->s().vanishDetector=!s().vanishDetector,()->vanish.list.size()+" found"),
        new Module("Storage ESP","finders",()->s().storageEsp,()->s().storageEsp=!s().storageEsp,NONE),
        new Module("Spawner ESP","finders",()->s().spawnerEsp,()->s().spawnerEsp=!s().spawnerEsp,NONE),
        new Module("Entity ESP","finders",()->s().entityEsp,()->s().entityEsp=!s().entityEsp,NONE),
        new Module("Base Finder","finders",()->s().bases,()->s().bases=!s().bases,()->s().mode.title),
        new Module("Base ESP","finders",()->s().baseEsp,()->s().baseEsp=!s().baseEsp,()->"Y < "+s().baseEspY),
        new Module("Structures","finders",()->s().structures,()->s().structures=!s().structures,NONE),
        new Module("Amethyst","finders",()->s().crystals,()->s().crystals=!s().crystals,()->s().method.title),
        new Module("Waypoints","finders",()->s().waypoints,()->s().waypoints=!s().waypoints,NONE),
        new Module("AutoBuild","automation",builder::busy,null,()->builder.running() ? builder.percent()+"%" : "Paused"),
        new Module("Auto Dig","automation",digger::busy,null,()->digger.running() ? digger.percent()+"%" : "Paused"),
        new Module("Path Finder","automation",navigator::active,()->navigator.toggle(MinecraftClient.getInstance()),NONE),
        new Module("Base Hunt","automation",hunt::active,()->hunt.toggle(MinecraftClient.getInstance()),()->"Y "+s().huntY),
        new Module("Task Queue","automation",queue::busy,null,()->(queue.at()+1)+"/"+queue.steps().size()),
        new Module("Auto Eat","upkeep",()->s().autoEat,()->s().autoEat=!s().autoEat,()->s().eatAt+""),
        new Module("Auto Tool","upkeep",()->s().autoTool,()->s().autoTool=!s().autoTool,NONE),
        new Module("Tool Saver","upkeep",()->s().toolSaver,()->s().toolSaver=!s().toolSaver,()->s().toolMin+""),
        new Module("World Effects","visuals",()->s().beams||s().sonar||s().buildFx||s().compass,null,NONE),
        new Module("Flair","visuals",()->s().trail||s().halo||s().ripples||s().fireflies||s().infoStrip||s().wings||s().shards||s().footprints,null,()->s().rainbow ? "Rainbow" : ""),
        new Module("Elytra FX","visuals",()->s().elytraFx,()->s().elytraFx=!s().elytraFx,NONE),
        new Module("Hit FX","visuals",()->s().hitFx,()->s().hitFx=!s().hitFx,()->s().killFx ? Settings.KILLS[s().killStyle] : ""),
        new Module("Crystal FX","visuals",()->s().crystalFx,()->s().crystalFx=!s().crystalFx,NONE),
        new Module("Ambience","visuals",()->s().ambience,()->s().ambience=!s().ambience,()->s().weather>0 ? Fx.WEATHER[s().weather] : ""),
        new Module("Block Highlight","visuals",()->s().blockGlide,()->s().blockGlide=!s().blockGlide,NONE),
        new Module("Crosshair","visuals",()->s().crosshair,()->s().crosshair=!s().crosshair,()->Fx.CROSSES[s().crossStyle]),
        new Module("Zoom","visuals",()->s().zoom,()->s().zoom=!s().zoom,()->s().zoomLevel+"x"),
        new Module("Freelook","visuals",()->s().freelook,()->s().freelook=!s().freelook,NONE),
        new Module("Low Health","visuals",()->s().pulse,()->s().pulse=!s().pulse,NONE),
        new Module("FreeCam","visuals",camera::active,()->camera.toggle(MinecraftClient.getInstance()),NONE));
    private static final Map<String,Module> BY_NAME=new HashMap<>();
    static { for (var m:ALL) BY_NAME.put(m.name(),m); }
    static Module get(String name) { return BY_NAME.get(name); }
    /** PvP modules need the hooks Minecraft gets at startup, so they are unavailable in a game Foundation was injected into. */
    static boolean available(Module m) { return !Live.on || !m.icon().equals("pvp"); }

    // ------------------------------------------------------------------ module keys and switch notifications

    private static final boolean[] last=new boolean[ALL.size()], keyDown=new boolean[ALL.size()];
    private static boolean primed;

    /** Every client tick: per-module keys, and a notification for each module that was switched. */
    static void tick(MinecraftClient c) {
        var s=settings;
        boolean playing=c.player!=null && c.world!=null;
        for (int i=0;i<ALL.size();i++) {
            var m=ALL.get(i);
            Integer key=s.moduleKeys.get(m.name());
            boolean down=key!=null && key>=32 && net.minecraft.client.util.InputUtil.isKeyPressed(c.getWindow(),key);
            if (down && !keyDown[i] && playing && c.currentScreen==null && c.isWindowFocused() && m.switchable() && available(m)) m.flip().run();
            keyDown[i]=down;
        }
        for (int i=0;i<ALL.size();i++) {
            var m=ALL.get(i);
            boolean on=m.on().getAsBoolean();
            if (primed && playing && on!=last[i] && s.notifyModules && (m.switchable() || m.name().equals("AutoBuild") || m.name().equals("Auto Dig")))
                Notifications.post(on ? Notifications.Kind.MODULE_ON : Notifications.Kind.MODULE_OFF,m.name(),on ? "Enabled" : "Disabled");
            last[i]=on;
        }
        primed=playing;
    }
    /** The label for a module's key, or empty. */
    static String keyLabel(String module) {
        Integer k=settings.moduleKeys.get(module);
        return k==null ? "" : Shortcuts.label(k);
    }
}
