package dev.foundation.tests;

import dev.foundation.settings.TargetRegistry;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

public final class AttachmentTests {
    private static int passed;
    private static Path root, config, directory;
    private static String java;
    private AttachmentTests() {}
    private record Result(int exit, String text) {}
    private static void check(boolean condition, String name) {
        if (!condition) throw new AssertionError(name);
        ++passed; System.out.println("PASS " + name);
    }
    private static Result run(List<String> args) throws Exception {
        Process child = new ProcessBuilder(args).redirectErrorStream(true).start();
        if (!child.waitFor(25, TimeUnit.SECONDS)) { child.destroyForcibly(); throw new AssertionError("Helper did not finish"); }
        return new Result(child.exitValue(), new String(child.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
    }
    private static Result helper(String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of(java, "--add-modules", "jdk.attach", "-jar", root.resolve("dist/foundation-attach-helper.jar").toString()));
        command.addAll(List.of(args)); return run(command);
    }
    private static Result attach(TargetRegistry.Target target) throws Exception {
        return helper("attach", Long.toString(target.pid()), Long.toString(target.start()), target.instance(), config.toString(), root.resolve("dist").toString());
    }
    private static final class Target implements AutoCloseable {
        final Process process;
        final TargetRegistry.Target identity;
        Target(String mode, boolean enabled) throws Exception {
            List<String> args = new ArrayList<>(List.of(java, enabled ? "-XX:+EnableDynamicAgentLoading" : "-XX:-EnableDynamicAgentLoading",
                "-cp", System.getProperty("java.class.path"), AttachTestTarget.class.getName(), config.toString(),
                root.resolve("dist/foundation-agent.jar").toString(), mode));
            process = new ProcessBuilder(args).redirectErrorStream(true).redirectOutput(directory.resolve("target-" + UUID.randomUUID() + ".log").toFile()).start();
            TargetRegistry.Target found = null;
            long until = System.nanoTime() + 8_000_000_000L;
            while (System.nanoTime() < until && process.isAlive()) {
                found = TargetRegistry.list(config).stream().filter(t -> t.pid() == process.pid()).findFirst().orElse(null);
                if (found != null) break;
                Thread.sleep(50);
            }
            if (found == null) { process.destroyForcibly(); throw new AssertionError("Test target failed to register"); }
            identity = found;
            // Registry publication precedes the final property writes by a few instructions.
            Thread.sleep(100);
        }
        @Override public void close() {
            try {
                process.getOutputStream().write("stop\n".getBytes(StandardCharsets.US_ASCII));
                process.getOutputStream().flush();
                if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly().waitFor();
            } catch (Exception e) { process.destroyForcibly(); }
        }
    }
    public static void main(String[] args) throws Exception {
        root = Path.of(args[0]).toAbsolutePath();
        directory = Files.createTempDirectory(root.resolve("build"), "attach-tests-");
        config = directory.resolve("client.properties");
        java = Path.of(System.getProperty("java.home"), "bin", "java.exe").toString();
        int port;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) { port = socket.getLocalPort(); }
        String original = "port=" + port + "\ntoken=" + dev.foundation.protocol.Wire.nonce() + "\n";
        Files.writeString(config, original);
        try {
            check(helper("list", config.toString()).text().isEmpty(), "empty discovery makes no implicit selection");
            check(helper("attach", "0", "0", UUID.randomUUID().toString(), config.toString(), root.resolve("dist").toString()).text().contains("STALE_SELECTION"), "invalid PID rejected before attachment");
            try (Target target = new Target("normal", true)) {
                check(helper("list", config.toString()).text().contains("JVM\t" + target.process.pid() + "\t"), "local discovery finds registered JVM");
                var stale = new TargetRegistry.Target(target.identity.pid(), target.identity.start() - 1, target.identity.instance(), "STANDALONE", "1.21.11");
                check(attach(stale).text().contains("STALE_SELECTION"), "process start time prevents PID reuse mistakes");
                Result first = attach(target.identity);
                check(first.exit() == 0 && first.text().contains("\tLOADED"), "real JDK loadAgent initializes through separate application class loader: " + first.text());
                check(first.text().contains("STATUS\tDETACHED") && first.text().contains("READY\t" + target.process.pid()), "helper detaches and authenticates selected instance before READY");
                Result duplicate = attach(target.identity);
                check(duplicate.exit() == 0 && duplicate.text().contains("ALREADY_LOADED"), "duplicate initialization uses existing agent and verifies readiness");
                Files.writeString(config, "port=" + port + "\ntoken=" + "00".repeat(32) + "\n");
                Result wrongSecret = attach(target.identity);
                check(wrongSecret.exit() != 0 && wrongSecret.text().contains("ERROR\tAUTH") && !wrongSecret.text().contains("READY\t"), "readiness authentication failure cannot report success");
                Files.writeString(config, original);
                try (Target impostor = new Target("pretend-ready", true)) {
                    Result mismatch = attach(impostor.identity);
                    check(mismatch.exit() != 0 && mismatch.text().contains("ERROR\tIDENTITY"), "authenticated server on another JVM cannot satisfy selected-target readiness");
                }
                if (!Arrays.asList(args).contains("--java-only")) {
                    Result nativeProbe = run(List.of(root.resolve("dist/injectable-client.exe").toString(), "--attach-probe", "--pid",
                        Long.toString(target.process.pid()), "--config", config.toString(), "--jdk", System.getProperty("java.home")));
                    check(nativeProbe.exit() == 0, "C++ frontend discovers, selects, runs helper, and authenticates target: " + nativeProbe.text());
                    Result noPid = run(List.of(root.resolve("dist/injectable-client.exe").toString(), "--attach-probe", "--config", config.toString(), "--jdk", System.getProperty("java.home")));
                    check(noPid.exit() != 0, "C++ attach probe refuses implicit selection");
                }
                check(target.process.isAlive(), "helper exits and disconnects leave target JVM running");
            }
            check(helper("list", config.toString()).text().isEmpty(), "target shutdown removes registration");
            try (Target unsupported = new Target("wrong-version", true)) {
                check(attach(unsupported.identity).text().contains("GAME_VERSION"), "unsupported Minecraft version rejected");
            }
            try (Target unsupported = new Target("wrong-java", true)) {
                Result rejected = attach(unsupported.identity);
                check(rejected.text().contains("JAVA_VERSION") && rejected.text().contains("STATUS\tDETACHED"), "unsupported target Java version rejects and detaches");
            }
            try (Target slow = new Target("slow", true)) {
                Process operation = new ProcessBuilder(java, "--add-modules", "jdk.attach", "-jar", root.resolve("dist/foundation-attach-helper.jar").toString(),
                    "attach", Long.toString(slow.identity.pid()), Long.toString(slow.identity.start()), slow.identity.instance(), config.toString(), root.resolve("dist").toString())
                    .redirectErrorStream(true).start();
                StringBuilder output = new StringBuilder();
                BufferedReader reader = new BufferedReader(new InputStreamReader(operation.getInputStream(), StandardCharsets.UTF_8));
                String line;
                while ((line = reader.readLine()) != null) {
                    output.append(line).append('\n');
                    if (line.startsWith("STATUS\tLOADING")) break;
                }
                operation.getOutputStream().write("CANCEL\n".getBytes(StandardCharsets.US_ASCII)); operation.getOutputStream().flush();
                if (!operation.waitFor(5, TimeUnit.SECONDS)) { operation.destroyForcibly(); throw new AssertionError("Cancellation hung helper"); }
                output.append(reader.lines().collect(Collectors.joining("\n")));
                check(operation.exitValue() != 0 && output.toString().contains("CANCELLED"), "in-progress helper accepts cooperative cancellation");
                check(output.toString().contains("STATUS\tDETACHED"), "cancelled helper explicitly detaches from the JVM");
                check(slow.process.isAlive(), "helper cancellation leaves the local target running");
            }
            try (Target disabled = new Target("normal", false)) {
                Result rejected = attach(disabled.identity);
                check(rejected.exit() != 0 && rejected.text().contains("AGENT_LOAD"), "disabled dynamic loading yields actionable failure");
                check(rejected.text().contains("STATUS\tDETACHED"), "helper detaches after rejected agent load");
                check(disabled.process.isAlive(), "rejected attachment preserves target process");
            }
            try (Target failure = new Target("normal", true)) {
                try (ServerSocket occupied = new ServerSocket(port, 1, InetAddress.getByName("127.0.0.1"))) {
                    check(occupied.isBound(), "initialization failure fixture occupies configured port");
                    Result rejected = attach(failure.identity);
                    check(rejected.exit() != 0 && rejected.text().contains("INITIALIZATION"), "agent initialization failure reported without false readiness");
                    check(rejected.text().contains("STATUS\tDETACHED"), "helper detaches after initialization failure");
                }
                check(attach(failure.identity).exit() == 0, "failed initialization can be retried after releasing port");
            }
            check(helper("list", config.toString()).text().isEmpty(), "all test target registrations cleaned up");
            System.out.println("All " + passed + " attachment checks passed.");
        } finally { Files.deleteIfExists(config); }
    }
}
