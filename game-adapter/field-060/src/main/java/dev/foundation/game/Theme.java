package dev.foundation.game;

import com.google.gson.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/**
 * Central styling. A {@link Palette} holds every color and the shared look settings (shadow, blur, corner radius,
 * opacity, text size and animation speed). The active palette lives in {@link Settings#palette}; {@link #frame()}
 * eases the colors {@link Ui} draws with toward it, so switching theme fades over {@link Motion#THEME} instead of
 * snapping. Built-in themes can't be changed; editing one turns it into an unsaved "Custom" theme that can be saved
 * under a name, exported to the clipboard as JSON, imported again, and deleted.
 */
final class Theme {
    static final class Palette {
        int accent, accent2, background, panel, elevated, enabled, text, subtext, border, error;
        /** Percent: shadow strength, background blur and frost, surface opacity, text size, animation speed. */
        int shadow=60, blur=70, opacity=92, fontSize=100, speed=100;
        /** Corner radius of panels and cards, in GUI pixels. */
        int radius=9;
        Palette() { this(0xffa78bfa,0xff7c5cfc,0xff0c0c10,0xff131318,0xff1a1a22,0xff8b5cf6,0xfff5f5f7,0xff93939f,0x14ffffff,0xffff607d); }
        Palette(int accent,int accent2,int background,int panel,int elevated,int enabled,int text,int subtext,int border,int error) {
            this.accent=accent; this.accent2=accent2; this.background=background; this.panel=panel; this.elevated=elevated;
            this.enabled=enabled; this.text=text; this.subtext=subtext; this.border=border; this.error=error;
        }
        Palette copy() {
            var p=new Palette(accent,accent2,background,panel,elevated,enabled,text,subtext,border,error);
            p.shadow=shadow; p.blur=blur; p.opacity=opacity; p.fontSize=fontSize; p.speed=speed; p.radius=radius;
            return p;
        }
        boolean same(Palette o) {
            return o!=null && accent==o.accent && accent2==o.accent2 && background==o.background && panel==o.panel && elevated==o.elevated
                && enabled==o.enabled && text==o.text && subtext==o.subtext && border==o.border && error==o.error && shadow==o.shadow
                && blur==o.blur && opacity==o.opacity && fontSize==o.fontSize && speed==o.speed && radius==o.radius;
        }
        /** The colors in a fixed order, for transitions. */
        int[] colors() { return new int[]{accent,accent2,background,panel,elevated,enabled,text,subtext,border,error}; }
        static final String[] COLOR_NAMES={"Primary accent","Secondary accent","Background","Panel","Elevated","Enabled","Text","Secondary text","Border","Error"};
        int color(int i) { return colors()[i]; }
        void color(int i,int v) {
            switch (i) {
                case 0 -> accent=v; case 1 -> accent2=v; case 2 -> background=v; case 3 -> panel=v; case 4 -> elevated=v;
                case 5 -> enabled=v; case 6 -> text=v; case 7 -> subtext=v; case 8 -> border=v; default -> error=v;
            }
        }
        void clamp() {
            shadow=Math.clamp(shadow,0,100); blur=Math.clamp(blur,0,100); opacity=Math.clamp(opacity,40,100);
            fontSize=Math.clamp(fontSize,80,130); speed=Math.clamp(speed,25,300); radius=Math.clamp(radius,0,14);
        }
    }

    private static Palette p(int accent,int accent2,int background,int panel,int elevated,int enabled,int text,int subtext,int border,int error) {
        return new Palette(accent,accent2,background,panel,elevated,enabled,text,subtext,border,error);
    }
    /** Built-in themes, in menu order. */
    static final LinkedHashMap<String,Palette> BUILT_IN=new LinkedHashMap<>();
    static {
        BUILT_IN.put("Midnight",  p(0xffa78bfa,0xff7c5cfc,0xff0c0c10,0xff131318,0xff1a1a22,0xff8b5cf6,0xfff5f5f7,0xff93939f,0x14ffffff,0xffff607d));
        BUILT_IN.put("Obsidian",  p(0xffd4d4d8,0xff9b9ba4,0xff09090a,0xff111113,0xff1a1a1d,0xffe4e4e7,0xfff4f4f5,0xff8c8c95,0x12ffffff,0xffff607d));
        BUILT_IN.put("Glacier",   p(0xff8fd3ff,0xff4fa8e8,0xff0b0f14,0xff111820,0xff18212b,0xff5cc2f2,0xffeef6fc,0xff8a9aab,0x16d8eeff,0xffff6b81));
        BUILT_IN.put("Sakura",    p(0xfff9a8d4,0xffec6fae,0xff0f0c0e,0xff171215,0xff21191e,0xfff472b6,0xfffbf3f7,0xffa3909b,0x14ffe4f1,0xffff6b6b));
        BUILT_IN.put("Emerald",   p(0xff6ee7b7,0xff34c08f,0xff0a0f0d,0xff101714,0xff17211c,0xff10b981,0xffeffaf5,0xff8aa39a,0x14dcfff0,0xffff6b81));
        BUILT_IN.put("Crimson",   p(0xffff6b81,0xffe0284a,0xff0e0a0b,0xff160f11,0xff201518,0xfff43f5e,0xfffaf2f3,0xffa08e92,0x14ffe4e8,0xffffb86b));
        BUILT_IN.put("Ocean",     p(0xff67e8f9,0xff2e8fd6,0xff080c16,0xff0e1524,0xff152036,0xff22b8d8,0xffeef7fb,0xff8696ae,0x16cfe8ff,0xffff6b81));
        BUILT_IN.put("Monochrome",p(0xffffffff,0xffbdbdbd,0xff0b0b0b,0xff141414,0xff1e1e1e,0xffe6e6e6,0xffffffff,0xff8c8c8c,0x18ffffff,0xffff607d));
    }
    static final String CUSTOM="Custom";
    static final int MAX_NAME=24;

    // ------------------------------------------------------------------ transitions

    private static Palette from=BUILT_IN.get("Midnight").copy(), to=from.copy();
    private static long changedAt;
    private static boolean started;

    /** Point the transition at the palette in the settings. Called whenever it may have changed. */
    static void frame() {
        Motion.reduced=FieldTools.settings.reducedMotion;
        Ui.lite=FieldTools.settings.performanceMode;
        var want=FieldTools.settings.palette;
        if (!started) { from=want.copy(); to=want.copy(); started=true; apply(1); return; }
        if (!want.same(to)) {
            from=current();
            to=want.copy();
            changedAt=System.nanoTime();
        }
        float t=Motion.progress(changedAt,Motion.THEME);
        apply(Motion.easeInOutQuint(t));
    }
    /** The colors on screen right now, which is where a new transition starts. */
    private static Palette current() {
        var p=to.copy();
        p.accent=Ui.ACCENT; p.accent2=Ui.ACCENT_DEEP; p.background=Ui.BG; p.panel=Ui.PANEL; p.elevated=Ui.ELEVATED;
        p.enabled=Ui.ENABLED; p.text=Ui.TEXT; p.subtext=Ui.SUB; p.border=Ui.BORDER; p.error=Ui.ERROR;
        return p;
    }
    private static int lerp(int a,int b,float t) { return Ui.mix(a,b,t); }
    private static void apply(float t) {
        Ui.ACCENT=lerp(from.accent,to.accent,t);
        Ui.ACCENT_DEEP=lerp(from.accent2,to.accent2,t);
        Ui.ACCENT_HI=Ui.mix(Ui.ACCENT,0xffffffff,.28f);
        Ui.BG=lerp(from.background,to.background,t);
        Ui.PANEL=lerp(from.panel,to.panel,t);
        Ui.ELEVATED=lerp(from.elevated,to.elevated,t);
        Ui.ENABLED=lerp(from.enabled,to.enabled,t);
        Ui.TEXT=lerp(from.text,to.text,t);
        Ui.SUB=lerp(from.subtext,to.subtext,t);
        Ui.BORDER=lerp(from.border,to.border,t);
        Ui.ERROR=lerp(from.error,to.error,t);
        Ui.MUTED=Ui.mix(Ui.SUB,Ui.BG,.38f);
        Ui.LINE=Ui.alpha(Ui.BORDER,Math.max(8,(Ui.BORDER>>>24)*3/4));
        Ui.PILL=Ui.ELEVATED;
        Ui.PILL_HOVER=Ui.mix(Ui.ELEVATED,0xffffffff,.07f);
        Ui.TRACK=Ui.mix(Ui.ELEVATED,0xffffffff,.05f);
        Ui.KNOB_OFF=Ui.mix(Ui.SUB,Ui.TEXT,.15f);
        Ui.INK=Ui.mix(Ui.BG,0xff000000,.2f);
        Ui.TILE=Ui.ELEVATED;
        Ui.CARD=Ui.alpha(Ui.PANEL,Math.round(2.55f*to.opacity));
        Ui.RADIUS=to.radius;
        Ui.SHADOW=to.shadow/100f;
        Ui.SURFACE=to.opacity/100f;
        Ui.FROST=to.blur/100f;
        Motion.speed=to.speed/100f;
    }

    // ------------------------------------------------------------------ choosing, saving and sharing

    static Path folder() { return FieldTools.folder.resolve("themes"); }
    static boolean valid(String name) {
        return name!=null && !name.isBlank() && name.length()<=MAX_NAME && name.equals(name.strip()) && name.matches("[A-Za-z0-9 _-]+")
            && !BUILT_IN.containsKey(name) && !name.equalsIgnoreCase(CUSTOM);
    }
    private static Path file(String name) throws IOException {
        if (!valid(name)) throw new IOException("Use letters, numbers, spaces, - or _");
        return folder().resolve("theme-"+name+".json");
    }
    private static List<String> savedCache;
    /** Saved custom themes, sorted by name. Read from disk once, then after each change. */
    static List<String> saved() {
        if (savedCache==null) savedCache=List.copyOf(list());
        return savedCache;
    }
    private static List<String> list() {
        var names=new ArrayList<String>();
        var dir=folder();
        if (!Files.isDirectory(dir)) return names;
        try (var files=Files.newDirectoryStream(dir,"theme-*.json")) {
            for (var f:files) {
                String n=f.getFileName().toString();
                n=n.substring(6,n.length()-5);
                if (valid(n)) names.add(n);
            }
        } catch (IOException | DirectoryIteratorException ex) { System.err.println("[Foundation] Could not list themes: "+ex.getMessage()); }
        names.sort(String.CASE_INSENSITIVE_ORDER);
        return names.size()>40 ? names.subList(0,40) : names;
    }
    /** Every theme name the menu offers: built-ins, then saved ones. */
    static List<String> all() {
        var out=new ArrayList<>(BUILT_IN.keySet());
        out.addAll(saved());
        return out;
    }
    /** Switch to a theme by name. Returns what to tell the person. */
    static String choose(String name) {
        var s=FieldTools.settings;
        var built=BUILT_IN.get(name);
        if (built!=null) { keepLook(built.copy(),s); s.theme=name; return "Theme · "+name; }
        try {
            var p=read(Files.readString(file(name)));
            s.palette=p; s.theme=name;
            return "Theme · "+name;
        } catch (IOException | RuntimeException ex) { return "Could not load "+name; }
    }
    /** A built-in keeps the person's look settings (sizes, speed, blur), only its colors change. */
    private static void keepLook(Palette colors,Settings s) {
        var old=s.palette;
        colors.shadow=old.shadow; colors.blur=old.blur; colors.opacity=old.opacity; colors.fontSize=old.fontSize; colors.speed=old.speed; colors.radius=old.radius;
        s.palette=colors;
    }
    /** After a color or look value was edited by hand: built-ins become "Custom", a saved theme keeps its name. */
    static void edited() {
        var s=FieldTools.settings;
        s.palette.clamp();
        if (BUILT_IN.containsKey(s.theme)) {
            var b=BUILT_IN.get(s.theme);
            boolean colorsSame=Arrays.equals(b.colors(),s.palette.colors());
            if (!colorsSame) s.theme=CUSTOM;
        }
    }
    static String save(String name) {
        var s=FieldTools.settings;
        try {
            if (!valid(name)) return BUILT_IN.containsKey(name) ? "Built-in themes can't be replaced" : "Use letters, numbers, spaces, - or _";
            if (saved().size()>=40 && !saved().contains(name)) return "Delete a theme first";
            Files.createDirectories(folder());
            Files.writeString(file(name),write(s.palette));
            savedCache=null;
            s.theme=name;
            return "Saved theme "+name;
        } catch (IOException ex) { return "Could not save · "+ex.getMessage(); }
    }
    static String delete(String name) {
        var s=FieldTools.settings;
        try {
            if (!valid(name)) return "Built-in themes can't be deleted";
            Files.deleteIfExists(file(name));
            savedCache=null;
            if (name.equals(s.theme)) s.theme=CUSTOM;
            return "Deleted theme "+name;
        } catch (IOException ex) { return "Could not delete · "+ex.getMessage(); }
    }
    /** The active theme as JSON, ready to paste somewhere else. */
    static String export() {
        var o=JsonParser.parseString(write(FieldTools.settings.palette)).getAsJsonObject();
        o.addProperty("name",FieldTools.settings.theme);
        return o.toString();
    }
    /** A theme copied as JSON. It becomes the active one; saving it keeps it. */
    static String importFrom(String json) {
        var s=FieldTools.settings;
        try {
            if (json==null || json.isBlank() || json.length()>8192) return "Copy a Foundation theme first";
            var p=read(json);
            s.palette=p;
            String name=null;
            var root=JsonParser.parseString(json).getAsJsonObject();
            if (root.get("name") instanceof JsonPrimitive n) name=n.getAsString().strip();
            s.theme=CUSTOM;
            if (valid(name)) { save(name); return "Imported theme "+name; }
            return "Imported theme · save it to keep it";
        } catch (RuntimeException ex) { return "That isn't a Foundation theme"; }
    }

    private static final String[] KEYS={"accent","accent2","background","panel","elevated","enabled","text","subtext","border","error"};
    static String write(Palette p) {
        var o=new JsonObject();
        o.addProperty("format","foundation-theme-1");
        int[] c=p.colors();
        for (int i=0;i<KEYS.length;i++) o.addProperty(KEYS[i],String.format("#%08X",c[i]));
        o.addProperty("shadow",p.shadow); o.addProperty("blur",p.blur); o.addProperty("opacity",p.opacity);
        o.addProperty("fontSize",p.fontSize); o.addProperty("speed",p.speed); o.addProperty("radius",p.radius);
        return new GsonBuilder().setPrettyPrinting().create().toJson(o);
    }
    /** Reads a theme, keeping the default for any value that is missing or unreadable. */
    static Palette read(String json) {
        var root=JsonParser.parseString(json);
        if (!root.isJsonObject()) throw new JsonParseException("not an object");
        return read(root.getAsJsonObject(),new Palette());
    }
    static Palette read(JsonObject o,Palette into) {
        int found=0;
        for (int i=0;i<KEYS.length;i++) {
            Integer v=color(o.get(KEYS[i]));
            if (v!=null) { into.color(i,v); found++; }
        }
        if (found==0) throw new JsonParseException("no colors");
        into.shadow=number(o,"shadow",into.shadow); into.blur=number(o,"blur",into.blur); into.opacity=number(o,"opacity",into.opacity);
        into.fontSize=number(o,"fontSize",into.fontSize); into.speed=number(o,"speed",into.speed); into.radius=number(o,"radius",into.radius);
        into.clamp();
        // Text and backgrounds always stay visible, whatever a file says.
        into.text|=0xff000000; into.background|=0xff000000; into.panel|=0xff000000; into.elevated|=0xff000000;
        into.accent|=0xff000000; into.accent2|=0xff000000; into.enabled|=0xff000000; into.subtext|=0xff000000; into.error|=0xff000000;
        return into;
    }
    private static int number(JsonObject o,String key,int fallback) {
        try { var e=o.get(key); return e!=null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber() ? e.getAsInt() : fallback; }
        catch (RuntimeException ex) { return fallback; }
    }
    /** "#RRGGBB", "#AARRGGBB" or a plain ARGB number. */
    static Integer color(JsonElement e) {
        try {
            if (e==null || !e.isJsonPrimitive()) return null;
            if (e.getAsJsonPrimitive().isNumber()) return (int)e.getAsLong();
            return parseHex(e.getAsString());
        } catch (RuntimeException ex) { return null; }
    }
    static Integer parseHex(String s) {
        if (s==null) return null;
        s=s.strip();
        if (s.startsWith("#")) s=s.substring(1);
        if (!s.matches("[0-9a-fA-F]{6}|[0-9a-fA-F]{8}")) return null;
        long v=Long.parseLong(s,16);
        return s.length()==6 ? (int)(0xff000000L|v) : (int)v;
    }
    static String hex(int color) {
        return (color>>>24)==0xff ? String.format("#%06X",color&0xffffff) : String.format("#%08X",color);
    }
}
