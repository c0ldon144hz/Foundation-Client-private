package dev.foundation.tests;

import dev.foundation.settings.TargetRegistry;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/** Keeps a cooperative fixture alive for UI checks and cleans it up with the window. */
public final class AttachmentUiSmokeHost {
    private AttachmentUiSmokeHost() {}
    private static void stop(Process target) throws Exception {
        if (target.isAlive()) {
            target.getOutputStream().write("stop\n".getBytes(StandardCharsets.US_ASCII));
            target.getOutputStream().flush();
            if (!target.waitFor(5, TimeUnit.SECONDS)) target.destroyForcibly().waitFor();
        }
    }
    public static void main(String[] args) throws Exception {
        Path config = Path.of(args[0]).toAbsolutePath();
        Path executable = Path.of(args[1]).toAbsolutePath();
        Path agent = Path.of(args[2]).toAbsolutePath();
        Path trigger = config.getParent().resolve("stop-target");
        Files.deleteIfExists(trigger);
        String java = Path.of(System.getProperty("java.home"), "bin", "java.exe").toString();
        Process target = new ProcessBuilder(java, "-XX:+EnableDynamicAgentLoading", "-cp", System.getProperty("java.class.path"),
            AttachTestTarget.class.getName(), config.toString(), agent.toString(), "normal")
            .redirectErrorStream(true).redirectOutput(config.getParent().resolve("target.log").toFile()).start();
        try {
            long deadline = System.nanoTime() + 8_000_000_000L;
            while (System.nanoTime() < deadline && TargetRegistry.list(config).stream().noneMatch(t -> t.pid() == target.pid())) Thread.sleep(50);
            if (TargetRegistry.list(config).stream().noneMatch(t -> t.pid() == target.pid())) throw new IllegalStateException("Fixture not registered");
            Process frontend = new ProcessBuilder(executable.toString(), "--config", config.toString(), "--jdk", System.getProperty("java.home")).start();
            while (frontend.isAlive()) {
                if (Files.exists(trigger)) stop(target);
                Thread.sleep(100);
            }
            if (frontend.exitValue() != 0) throw new IllegalStateException("Frontend exited with an error");
        } finally { stop(target); Files.deleteIfExists(trigger); }
        System.out.println("UI attachment smoke host stopped and cleaned up its target.");
    }
}
