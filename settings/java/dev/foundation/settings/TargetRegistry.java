package dev.foundation.settings;

import dev.foundation.protocol.InstanceIdentity;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Discovery of cooperating local instances; listing never attaches to other JVMs. */
public final class TargetRegistry {
    public record Target(long pid, long start, String instance, String mode, String version) {}
    private TargetRegistry() {}
    public static Path directory(Path config) { return config.toAbsolutePath().getParent().resolve("instances"); }
    public static Path register(Path config, String mode, String version) throws IOException {
        Path directory = directory(config);
        Files.createDirectories(directory);
        Path file = directory.resolve(InstanceIdentity.PID + ".properties");
        String data = "pid=" + InstanceIdentity.PID + "\nstart=" + InstanceIdentity.START +
            "\ninstance=" + InstanceIdentity.ID + "\nmode=" + mode + "\nversion=" + version + "\n";
        Files.writeString(file, data, java.nio.charset.StandardCharsets.US_ASCII);
        return file;
    }
    public static List<Target> list(Path config) throws IOException {
        List<Target> targets = new ArrayList<>();
        Path directory = directory(config);
        if (!Files.isDirectory(directory)) return targets;
        String user = ProcessHandle.current().info().user().orElse("");
        if (user.isEmpty()) throw new IOException("Cannot determine the current process owner");
        try (var files = Files.newDirectoryStream(directory, "*.properties")) {
            int examined = 0;
            for (Path file : files) {
                if (++examined > 256) break;
                try {
                    if (Files.size(file) > 1024) continue;
                    Properties p = new Properties();
                    try (Reader reader = Files.newBufferedReader(file)) { p.load(reader); }
                    long pid = Long.parseLong(p.getProperty("pid"));
                    long start = Long.parseLong(p.getProperty("start"));
                    String id = p.getProperty("instance", "");
                    String mode = p.getProperty("mode", "");
                    String version = p.getProperty("version", "");
                    if (!file.getFileName().toString().equals(pid + ".properties") ||
                        !id.matches("[0-9a-f-]{36}") || !(mode.equals("FABRIC") || mode.equals("STANDALONE")) ||
                        !version.matches("[0-9.]{1,32}")) continue;
                    var process = ProcessHandle.of(pid);
                    if (process.isEmpty() || !process.get().isAlive()) continue;
                    var info = process.get().info();
                    if (!info.user().orElse("").equalsIgnoreCase(user) ||
                        info.startInstant().isEmpty() || info.startInstant().get().toEpochMilli() != start) continue;
                    targets.add(new Target(pid, start, id, mode, version));
                } catch (IOException | IllegalArgumentException ignored) {
                    // Ignore incomplete, stale, or malformed registry entries.
                }
            }
        }
        targets.sort(Comparator.comparingLong(Target::pid));
        return targets;
    }
}
