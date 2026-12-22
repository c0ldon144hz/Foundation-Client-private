package dev.foundation.game;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import net.minecraft.util.BlockMirror;
import net.minecraft.util.BlockRotation;
import net.minecraft.util.math.BlockPos;

/** Immutable plan geometry. No run state or commands exist in the saved format. */
record Plan(Path source, Schematic schematic, BlockPos anchor, BlockRotation rotation, BlockMirror mirror,
            boolean creative, List<Schematic.Cell> cells, Schematic.Packing packing) {
    static Plan load(Path path, BlockPos anchor) throws IOException {
        return create(path, Schematic.read(path), anchor, BlockRotation.NONE, BlockMirror.NONE, false);
    }
    private static Plan create(Path file, Schematic schematic, BlockPos pos, BlockRotation turn, BlockMirror flip, boolean creative) {
        if (Math.abs((long)pos.getX())>30_000_000 || Math.abs((long)pos.getZ())>30_000_000 || Math.abs((long)pos.getY())>4096)
            throw new IllegalArgumentException("Anchor outside world limits");
        var cells = schematic.transform(pos,turn,flip);
        return new Plan(file,schematic,pos,turn,flip,creative,cells,Schematic.Packing.of(cells));
    }
    Plan edit(BlockPos pos, BlockRotation turn, BlockMirror flip, boolean single) {
        return create(source,schematic,pos,turn,flip,single);
    }
    void save(Path folder, int slot) throws IOException {
        Files.createDirectories(folder);
        Path tmp=Files.createTempFile(folder,"plan",".tmp");
        try {
            var p=new Properties();
            p.setProperty("file",source.toAbsolutePath().toString());
            p.setProperty("x",""+anchor.getX());
            p.setProperty("y",""+anchor.getY());
            p.setProperty("z",""+anchor.getZ());
            p.setProperty("rotation",rotation.name());
            p.setProperty("mirror",mirror.name());
            p.setProperty("engine",creative ? "creative" : "survival");
            try (var out=Files.newOutputStream(tmp)) { p.store(out,"Foundation plan"); }
            Files.move(tmp,folder.resolve(slot+".properties"),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);
        } finally { Files.deleteIfExists(tmp); }
    }
    /** True when the slot holds a saved plan file. Does not read the schematic itself. */
    static boolean exists(Path folder, int slot) {
        return folder!=null && Files.isRegularFile(folder.resolve(slot+".properties"));
    }
    /** Size of the plan as width x height x depth, for the screen caption. */
    String size() {
        var d=schematic.dimensions();
        return d.getX()+" x "+d.getY()+" x "+d.getZ();
    }
    static Plan restore(Path folder, int slot) throws IOException {
        Path file=folder.resolve(slot+".properties");
        if (!Files.isRegularFile(file)) throw new IOException("Empty plan slot");
        if (Files.size(file)>16384) throw new IOException("Invalid saved plan");
        var p=new Properties();
        try (var in=Files.newInputStream(file)) { p.load(in); }
        try {
            var path=Path.of(p.getProperty("file",""));
            var pos=new BlockPos(Integer.parseInt(p.getProperty("x")), Integer.parseInt(p.getProperty("y")), Integer.parseInt(p.getProperty("z")));
            return create(path,Schematic.read(path),pos,BlockRotation.valueOf(p.getProperty("rotation")),
                          BlockMirror.valueOf(p.getProperty("mirror")),"creative".equals(p.getProperty("engine")));
        } catch (NullPointerException | IllegalArgumentException ex) {
            throw new IOException("Invalid saved plan",ex);
        }
    }
}
