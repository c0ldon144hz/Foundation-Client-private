package dev.foundation.game;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/**
 * Named snapshots of which modules are on and how they are set up, one file each in {@code presets}. Menu layout, the
 * world seed and the schematic folder are not part of a preset. Loading restores every switch, PvP modules included.
 */
final class Presets {
    static final int MAX_NAME=24, MAX_COUNT=50;
    /** File prefix. It also keeps names such as "con", which Windows reserves, usable. */
    private static final String PREFIX="preset-", SUFFIX=".json";

    static boolean valid(String name) {
        return name!=null && name.length()<=MAX_NAME && name.equals(name.strip()) && name.matches("[A-Za-z0-9 _-]+");
    }
    private static Path file(Path folder,String name) throws IOException {
        if (!valid(name)) throw new IOException("Use letters, numbers, spaces, - or _");
        return folder.resolve(PREFIX+name+SUFFIX);
    }
    static List<String> list(Path folder) {
        var names=new ArrayList<String>();
        if (!Files.isDirectory(folder)) return names;
        try (var files=Files.newDirectoryStream(folder,PREFIX+"*"+SUFFIX)) {
            for (var f:files) {
                String n=f.getFileName().toString();
                n=n.substring(PREFIX.length(),n.length()-SUFFIX.length());
                if (valid(n)) names.add(n);
            }
        } catch (IOException | DirectoryIteratorException ex) { System.err.println("[Foundation] Could not list presets: "+ex.getMessage()); }
        names.sort(String.CASE_INSENSITIVE_ORDER);
        return names.size()>MAX_COUNT ? names.subList(0,MAX_COUNT) : names;
    }
    static void save(Path folder,String name,Settings now) throws IOException {
        var copy=new Settings();
        copy.copyFrom(now);
        copy.seed=copy.lastFolder="";
        copy.navSet=copy.digASet=copy.digBSet=false;
        copy.digAX=copy.digAY=copy.digAZ=copy.digBX=copy.digBY=copy.digBZ=0;
        copy.navX=copy.navY=copy.navZ=0;
        copy.save(file(folder,name),true);
    }
    /** Read a preset, refusing a missing or damaged file rather than quietly loading defaults. */
    static Settings read(Path folder,String name) throws IOException {
        var f=file(folder,name);
        com.google.gson.JsonElement root;
        try {
            root=JsonParser.parseString(Files.readString(f));
            if (!root.isJsonObject()) throw new IOException("Preset file is damaged");
        } catch (NoSuchFileException ex) { throw new IOException("Preset file is gone"); }
        catch (RuntimeException ex) { throw new IOException("Preset file is damaged"); }
        var settings=Settings.read(f);
        settings.switchesFrom(root.getAsJsonObject());
        // A config from before that carries an "off" nobody chose.
        settings.holdDefaults();
        return settings;
    }
    static void load(Path folder,String name,Settings into) throws IOException {
        var next=read(folder,name);
        next.keepPersonal(into);
        into.copyFrom(next);
    }
    static void delete(Path folder,String name) throws IOException { Files.deleteIfExists(file(folder,name)); }
}
