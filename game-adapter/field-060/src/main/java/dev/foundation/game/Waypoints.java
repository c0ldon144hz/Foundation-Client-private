package dev.foundation.game;

import com.google.gson.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.BlockPos;

/**
 * Saved places, one file per world or server in {@code waypoints}. They never leave this computer and are not part of
 * a preset. A file that can't be understood is set aside instead of being overwritten.
 */
final class Waypoints {
    static final int MAX_COUNT=200, MAX_NAME=24, LIMIT=30_000_000;
    private static final int[] COLORS={0xffa57dff,0xff6fe5c1,0xffffc070,0xff7fb7ff,0xffff7a9a,0xffe08cff};
    static final class Point {
        String name, dim;
        int x, y, z, color;
        boolean shown=true;
        Point(String name,BlockPos at,String dim,int color) { this.name=name; x=at.getX(); y=at.getY(); z=at.getZ(); this.dim=dim; this.color=color; }
        BlockPos pos() { return new BlockPos(x,y,z); }
    }
    private final List<Point> points=new ArrayList<>();
    private final Path folder;
    private Object seen;
    private String key;
    private boolean dirty, locked;
    private int age;

    Waypoints(Path folder) { this.folder=folder; }
    List<Point> points() { return Collections.unmodifiableList(points); }
    boolean open() { return key!=null; }
    /** Which world or server this is, or null outside of one. */
    String world() { return key; }

    /** Follow the world being played, and write changes about a second after they were made. */
    void tick(MinecraftClient c) {
        if (c.world==null) { if (key!=null) close(); seen=null; return; }
        if (c.world!=seen) {
            seen=c.world;
            String now=key(c);
            if (!Objects.equals(now,key)) { close(); load(now); }
        }
        boolean dead=c.player!=null && c.player.getHealth()<=0;
        if (dead && !fell && FieldTools.settings.waypoints && FieldTools.settings.wayDeath)
            Notifications.post(Notifications.Kind.WARNING,"Waypoints",died(c.player.getBlockPos(),dimension(c)));
        fell=dead;
        if (dirty && ++age>=20) save();
    }
    private static String key(MinecraftClient c) {
        if (c.getServer()!=null) return "world:"+c.getServer().getSavePath(WorldSavePath.ROOT).toAbsolutePath().normalize().getFileName();
        var server=c.getCurrentServerEntry();
        if (server==null) return "server:unknown";
        return "server:"+(server.address==null || server.address.isBlank() ? server.name : server.address.strip().toLowerCase(Locale.ROOT));
    }
    /** A safe file name that still tells worlds apart whose names only differ in unusual characters. */
    static String fileName(String key) {
        String plain=key.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]+","_");
        if (plain.length()>48) plain=plain.substring(0,48);
        return plain+"-"+Integer.toHexString(key.hashCode())+".json";
    }
    static String dimension(MinecraftClient c) { return c.world==null ? "" : c.world.getRegistryKey().getValue().toString(); }
    static String title(String dim) {
        return switch (dim) {
            case "minecraft:overworld" -> "Overworld";
            case "minecraft:the_nether" -> "Nether";
            case "minecraft:the_end" -> "End";
            default -> dim.substring(dim.indexOf(':')+1);
        };
    }
    static String length(double blocks) {
        return blocks<1000 ? Math.round(blocks)+" m" : String.format(Locale.ROOT,blocks<9950 ? "%.1f km" : "%.0f km",blocks/1000);
    }
    /** A name without control or formatting characters, or null when nothing is left of it. */
    static String clean(String name) {
        if (name==null) return null;
        var out=new StringBuilder();
        name.codePoints().filter(ch->ch>=32 && ch!=127 && ch!='§').forEach(out::appendCodePoint);
        String s=out.toString().strip();
        if (s.length()>MAX_NAME) s=s.substring(0,MAX_NAME).strip();
        return s.isEmpty() ? null : s;
    }

    // ---------------------------------------------------------------- changes

    /** Save a place under this name, or a numbered one. Returns what to tell the player. */
    String add(String name,BlockPos at,String dim) {
        if (key==null || at==null) return "Join a world first";
        if (locked) return "The waypoint file could not be read · nothing was changed";
        if (points.size()>=MAX_COUNT) return "Delete a waypoint first · "+MAX_COUNT+" is the limit";
        String n=clean(name);
        if (n==null) { int i=1; while (taken("Waypoint "+i)) i++; n="Waypoint "+i; }
        points.add(new Point(n,at,dim,COLORS[points.size()%COLORS.length]));
        changed();
        return "Saved "+n+" at "+at.toShortString();
    }
    private boolean taken(String name) { return points.stream().anyMatch(p->p.name.equalsIgnoreCase(name)); }
    void remove(Point p) { if (points.remove(p)) changed(); }
    void changed() { dirty=true; age=0; version++; }
    /** This dimension first, nearest on top; places elsewhere after that, by name. */
    List<Point> sorted(BlockPos from,String dim) {
        var out=new ArrayList<>(points);
        out.sort(Comparator.comparing((Point p)->!p.dim.equals(dim)).thenComparingDouble(p->p.dim.equals(dim) ? p.pos().getSquaredDistance(from) : 0)
            .thenComparing(p->p.name,String.CASE_INSENSITIVE_ORDER));
        return out;
    }
    /** What to draw here: visible, in this dimension and within the chosen range, nearest first. */
    List<Point> near(BlockPos from,String dim,int range) {
        var out=new ArrayList<Point>();
        for (var p:sorted(from,dim)) {
            if (!p.dim.equals(dim)) break;
            if (p.shown && (range==0 || p.pos().getSquaredDistance(from)<=(double)range*range)) out.add(p);
        }
        return out;
    }

    /** Counts changes, so what is drawn is only worked out again when something did change. */
    private int version, drawnVersion=-1, drawnRange;
    private boolean drawnLink;
    private String drawnDim="";
    private BlockPos drawnFrom=BlockPos.ORIGIN;
    private List<Point> drawn=List.of();
    /** Like {@link #near}, kept from one frame to the next, and with the places of the linked dimension if wanted. */
    List<Point> drawn(BlockPos from,String dim,Settings s) {
        if (drawnVersion==version && drawnRange==s.wayRange && drawnLink==s.wayLink && drawnDim.equals(dim) && drawnFrom.getSquaredDistance(from)<9) return drawn;
        drawnVersion=version; drawnRange=s.wayRange; drawnLink=s.wayLink; drawnDim=dim; drawnFrom=from.toImmutable();
        var out=near(from,dim,s.wayRange);
        if (s.wayLink) {
            for (var p:points) {
                var at=p.shown ? linked(p.pos(),p.dim,dim) : null;
                if (at!=null && (s.wayRange==0 || at.getSquaredDistance(from)<=(double)s.wayRange*s.wayRange)) out.add(new Point(p.name+" · "+title(p.dim),at,dim,p.color));
            }
            out.sort(Comparator.comparingDouble(p->p.pos().getSquaredDistance(from)));
        }
        return drawn=List.copyOf(out);
    }
    /** Where a place in the Overworld lies in the Nether, or the other way round. Null for any other pair. */
    static BlockPos linked(BlockPos p,String from,String to) {
        if (from.equals("minecraft:overworld") && to.equals("minecraft:the_nether")) return new BlockPos(Math.floorDiv(p.getX(),8),p.getY(),Math.floorDiv(p.getZ(),8));
        if (from.equals("minecraft:the_nether") && to.equals("minecraft:overworld")) return new BlockPos(p.getX()*8,p.getY(),p.getZ()*8);
        return null;
    }
    static final String DEATH="Last death";
    private boolean fell;
    /** Keep the place of the last death. A renamed one stays, a new one takes the place of the old. */
    String died(BlockPos at,String dim) {
        points.removeIf(p->p.name.equals(DEATH));
        String said=add(DEATH,at,dim);
        if (said.startsWith("Saved")) points.getLast().color=0xffff5f6d;
        return said;
    }
    /** Is something saved here already? */
    boolean has(BlockPos at,String dim,double within) {
        for (var p:points) if (p.dim.equals(dim) && p.pos().getSquaredDistance(at)<=within*within) return true;
        return false;
    }
    boolean named(String name) { return taken(name); }

    // ---------------------------------------------------------------- files

    void close() {
        save();
        points.clear();
        version++;
        key=null;
        dirty=locked=false;
    }
    void load(String world) {
        points.clear();
        version++;
        key=world;
        dirty=locked=false;
        var file=folder.resolve(fileName(world));
        if (!Files.exists(file)) return;
        try {
            for (var p:parse(Files.readString(file))) points.add(p);
        } catch (RuntimeException damaged) {
            points.clear();
            try {
                Files.move(file,folder.resolve(fileName(world)+".damaged-"+System.currentTimeMillis()));
                System.err.println("[Foundation] Damaged waypoint file set aside: "+damaged.getMessage());
            } catch (IOException ex) { locked=true; }
        } catch (IOException ex) {
            // It may hold places that just can't be read right now, so leave it alone.
            points.clear();
            locked=true;
            System.err.println("[Foundation] Could not read waypoints: "+ex.getMessage());
        }
    }
    static List<Point> parse(String json) {
        var out=new ArrayList<Point>();
        for (var e:JsonParser.parseString(json).getAsJsonObject().getAsJsonArray("points")) {
            if (out.size()>=MAX_COUNT) break;
            // One bad entry doesn't cost the others.
            try {
                var o=e.getAsJsonObject();
                String name=clean(o.get("name").getAsString()), dim=o.get("dim").getAsString();
                long x=o.get("x").getAsLong(), y=o.get("y").getAsLong(), z=o.get("z").getAsLong();
                if (name==null || dim.length()>200 || Math.abs(x)>LIMIT || Math.abs(y)>4096 || Math.abs(z)>LIMIT) continue;
                var p=new Point(name,new BlockPos((int)x,(int)y,(int)z),dim,0xff000000|(o.has("color") ? o.get("color").getAsInt() : COLORS[0]));
                p.shown=!o.has("shown") || o.get("shown").getAsBoolean();
                out.add(p);
            } catch (RuntimeException skipped) { /* keep reading */ }
        }
        return out;
    }
    void save() {
        if (!dirty || key==null || locked) return;
        dirty=false;
        try {
            Files.createDirectories(folder);
            var root=new JsonObject();
            root.addProperty("version",1);
            root.addProperty("world",key);
            var list=new JsonArray();
            for (var p:points) {
                var o=new JsonObject();
                o.addProperty("name",p.name); o.addProperty("x",p.x); o.addProperty("y",p.y); o.addProperty("z",p.z);
                o.addProperty("dim",p.dim); o.addProperty("color",p.color); o.addProperty("shown",p.shown);
                list.add(o);
            }
            root.add("points",list);
            var file=folder.resolve(fileName(key));
            var tmp=Files.createTempFile(folder,"waypoints",".tmp");
            try {
                Files.writeString(tmp,new GsonBuilder().setPrettyPrinting().create().toJson(root));
                try { Files.move(tmp,file,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE); }
                catch (AtomicMoveNotSupportedException unsupported) { Files.move(tmp,file,StandardCopyOption.REPLACE_EXISTING); }
            } finally { Files.deleteIfExists(tmp); }
        } catch (IOException ex) {
            // Try again in a while instead of losing it.
            dirty=true;
            age=-200;
            System.err.println("[Foundation] Could not save waypoints: "+ex.getMessage());
        }
    }
}
