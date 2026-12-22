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
    static final int VERSION = 3;
    enum Kind { Containers, Machinery, Redstone, Geode, Growth, Workstations, Lights }
    enum Mode {
        CLASSIC("Classic"), SUS("Sus Chunk Finder"), ANBS("ANBS+ Scan"), ACTIVE("Activity Clues");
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
    int speed=12, range=64, crystalRange=64, threshold=8, variety=2, minimumCells=2;
    int maxCards=4, mergeRadius=32, rescan=3;
    int baseColor=0xff68e2ca, crystalColor=0xffc89bff, cardColor=0xff192637, textColor=0xffeff7ff;
    boolean bases, crystals, tracers, cards=true, outlines=true, distance=true, baseTracers;
    Mode mode=Mode.CLASSIC;
    Method method=Method.BYPASS;
    Load load=Load.BALANCED;
    EnumSet<Kind> filters=EnumSet.allOf(Kind.class);
    /** Folder of the last imported schematic, so the file dialog opens where the person left off. */
    String lastFolder="";

    /** The preset that matches the current sensitivity, or null when the values were tuned by hand. */
    Preset preset() {
        for (var p:Preset.values()) if (p.threshold==threshold && p.variety==variety) return p;
        return null;
    }
    void nextPreset() {
        var now=preset();
        var all=Preset.values();
        var next=now==null ? Preset.BALANCED : all[(now.ordinal()+1)%all.length];
        threshold=next.threshold;
        variety=next.variety;
    }
    /** Copy every value from another instance. The screen keeps a reference to this object, so reset in place. */
    void copyFrom(Settings o) {
        version=o.version; speed=o.speed; range=o.range; crystalRange=o.crystalRange; threshold=o.threshold;
        variety=o.variety; minimumCells=o.minimumCells; maxCards=o.maxCards; mergeRadius=o.mergeRadius;
        rescan=o.rescan; baseColor=o.baseColor; crystalColor=o.crystalColor; cardColor=o.cardColor;
        textColor=o.textColor; bases=o.bases; crystals=o.crystals; tracers=o.tracers; cards=o.cards;
        outlines=o.outlines; distance=o.distance; baseTracers=o.baseTracers; mode=o.mode; method=o.method;
        load=o.load;
        filters=EnumSet.noneOf(Kind.class);
        filters.addAll(o.filters);
        lastFolder=o.lastFolder;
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
    static Settings read(Path file) {
        var s=new Settings();
        try {
            if (!Files.isRegularFile(file) || Files.size(file)>=16384) return s;
            var root=JsonParser.parseString(Files.readString(file));
            if (!root.isJsonObject()) return s;
            var o=root.getAsJsonObject();
            s.speed=integer(o,"speed",s.speed,1,50);
            s.range=integer(o,"range",s.range,16,128);
            s.crystalRange=integer(o,"crystalRange",s.crystalRange,16,128);
            s.threshold=integer(o,"threshold",s.threshold,1,80);
            s.variety=integer(o,"variety",s.variety,1,Kind.values().length);
            s.minimumCells=integer(o,"minimumCells",s.minimumCells,1,64);
            s.maxCards=integer(o,"maxCards",s.maxCards,1,8);
            s.mergeRadius=integer(o,"mergeRadius",s.mergeRadius,0,64);
            s.rescan=integer(o,"rescan",s.rescan,1,30);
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
                s.filters=kinds;
            }
            var folder=o.get("lastFolder");
            if (folder!=null && folder.isJsonPrimitive() && folder.getAsString().length()<1024) s.lastFolder=folder.getAsString();
            s.version=VERSION;
        } catch (IOException | RuntimeException ex) {
            System.err.println("[Foundation] Could not read field settings: "+ex.getMessage());
            return new Settings();
        }
        return s;
    }
    void save(Path file) throws IOException {
        Files.createDirectories(file.getParent());
        Path tmp=Files.createTempFile(file.getParent(),"settings",".tmp");
        try {
            version=VERSION;
            Files.writeString(tmp,new GsonBuilder().setPrettyPrinting().create().toJson(this));
            try {
                Files.move(tmp,file,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(tmp,file,StandardCopyOption.REPLACE_EXISTING);
            }
        } finally { Files.deleteIfExists(tmp); }
    }
}
