package dev.foundation.tests;

import dev.foundation.protocol.Wire;
import dev.foundation.settings.*;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Explicit opt-in acceptance check for a selected, registered real Fabric JVM. */
public final class MinecraftAcceptance {
    private record State(String id, long revision, String enabled, String value, String choice, String key) {
        String field(String name) { return switch (name) { case "enabled" -> enabled; case "value" -> value; case "choice" -> choice; case "keybind" -> key; default -> throw new IllegalArgumentException(name); }; }
    }
    private static int passed;
    private static long request;
    private static ClientSettings settings;
    private static TargetRegistry.Target target;
    private static Map<String, State> current = new LinkedHashMap<>();
    private MinecraftAcceptance() {}
    private static void check(boolean condition, String name) { if (!condition) throw new AssertionError(name); ++passed; System.out.println("PASS " + name); }
    private static String exchange(Socket socket, String frame) throws IOException { Wire.write(socket, frame); return Wire.read(socket, 3000); }
    private static State state(String[] p, int offset) {
        if (p.length != offset + 6) throw new AssertionError("Invalid module frame");
        return new State(p[offset], Long.parseLong(p[offset + 1]), p[offset + 2], p[offset + 3], p[offset + 4], p[offset + 5]);
    }
    private static Map<String, State> snapshot(Socket socket) throws IOException {
        if (!exchange(socket, "MODULES 1").equals("MODULES 1 2")) throw new AssertionError("Expected two real diagnostic modules");
        Map<String, State> modules = new LinkedHashMap<>();
        for (int i = 0; i < 2; ++i) { String[] p = Wire.read(socket, 3000).split(" "); State module = state(p, 2); modules.put(module.id(), module); }
        return modules;
    }
    private static Socket login() throws Exception {
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress("127.0.0.1", settings.port()), 1500);
            String client = Wire.nonce(); String[] challenge = exchange(socket, "HELLO 1 " + client).split(" ");
            if (challenge.length != 4 || !Wire.sameProof(challenge[3], Wire.proof(settings.token(), "server", client, challenge[2]))) throw new AssertionError("Server authentication");
            check(exchange(socket, "AUTH 1 " + Wire.proof(settings.token(), "client", client, challenge[2])).equals("READY 1 1.21.11 FABRIC"), "authenticated real Fabric 1.21.11 readiness");
            check(exchange(socket, "IDENTITY 1").equals("IDENTITY 1 " + target.pid() + " " + target.instance()), "listener identity matches selected Minecraft PID and instance");
            return socket;
        } catch (Throwable e) { socket.close(); throw e; }
    }
    private static void change(Socket socket, String id, String field, String value) throws Exception {
        State before = current.get(id); String rid = Long.toString(++request);
        String[] reply = exchange(socket, "SET 1 " + rid + " " + id + " " + before.revision() + " " + field + " " + value).split(" ");
        if (reply.length != 9 || !reply[0].equals("ACK") || !reply[2].equals(rid)) throw new AssertionError("Expected matching ACK for " + id + ":" + field);
        State confirmed = state(reply, 3);
        check(confirmed.id().equals(id) && confirmed.revision() == before.revision() + 1 && confirmed.field(field).equals(value), id + " " + field + " acknowledged with canonical state");
        current.put(id, confirmed);
    }
    private static void reject(Socket socket, String id, String field, String value, String reason) throws Exception {
        State before = current.get(id); String rid = Long.toString(++request);
        check(exchange(socket, "SET 1 " + rid + " " + id + " " + before.revision() + " " + field + " " + value).equals("REJECT 1 " + rid + " " + reason), reason + " rejects invalid change");
        check(snapshot(socket).get(id).equals(before), "rejected " + reason + " preserves confirmed module state");
    }
    private static void bye(Socket socket) throws Exception {
        check(exchange(socket, "BYE 1").equals("BYE 1") && socket.getInputStream().read() == -1, "clean disconnect acknowledged and socket closed");
    }
    public static void main(String[] args) throws Exception {
        if (args.length != 3) throw new IllegalArgumentException("Supply <config> <explicit Minecraft PID> <distribution directory>");
        Path config = Path.of(args[0]).toAbsolutePath(); long pid = Long.parseLong(args[1]); Path distribution = Path.of(args[2]).toAbsolutePath();
        settings = ClientSettings.load(config);
        target = TargetRegistry.list(config).stream().filter(t -> t.pid() == pid && t.mode().equals("FABRIC") && t.version().equals("1.21.11"))
            .findFirst().orElseThrow(() -> new IllegalArgumentException("Explicit PID is not a registered Fabric 1.21.11 test instance"));
        Map<String, State> original = new LinkedHashMap<>();
        try {
            try (Socket socket = login()) {
                current = snapshot(socket); original.putAll(current);
                change(socket, "monitor", "enabled", "0"); change(socket, "monitor", "value", "750");
                change(socket, "monitor", "choice", "detailed"); change(socket, "monitor", "keybind", "Ctrl+Shift+F10");
                change(socket, "activity-log", "enabled", "1"); change(socket, "activity-log", "value", "10");
                change(socket, "activity-log", "choice", "verbose"); change(socket, "activity-log", "keybind", "Ctrl+Shift+F11");
                reject(socket, "monitor", "value", "9000", "OUT_OF_RANGE");
                reject(socket, "activity-log", "keybind", "Ctrl+Shift+F10", "KEY_CONFLICT");
                long before = Long.parseLong(exchange(socket, "STATS 1").split(" ")[2]); exchange(socket, "PING 1");
                check(Long.parseLong(exchange(socket, "STATS 1").split(" ")[2]) == before, "disabled monitor stops recording real game connection metrics");
                change(socket, "monitor", "enabled", "1"); exchange(socket, "PING 1");
                check(Long.parseLong(exchange(socket, "STATS 1").split(" ")[2]) == before + 1, "enabled monitor records real game connection heartbeat");
                for (int i = 0; i < 14; ++i) exchange(socket, "PING 1");
                check(exchange(socket, "LOGS 1").equals("LOGS 1 10"), "real activity log honors confirmed retention capacity");
                boolean heartbeat = false; for (int i = 0; i < 10; ++i) heartbeat |= Wire.read(socket, 3000).endsWith(" PING");
                check(heartbeat, "verbose activity log contains live heartbeat events");
                bye(socket);
            }
            String java = Path.of(System.getProperty("java.home"), "bin", "java.exe").toString();
            Process helper = new ProcessBuilder(java, "--add-modules", "jdk.attach", "-jar", distribution.resolve("foundation-attach-helper.jar").toString(),
                "attach", Long.toString(target.pid()), Long.toString(target.start()), target.instance(), config.toString(), distribution.toString()).redirectErrorStream(true).start();
            if (!helper.waitFor(15, TimeUnit.SECONDS)) { helper.destroyForcibly(); throw new AssertionError("Reattachment helper timed out"); }
            String output = new String(helper.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            check(helper.exitValue() == 0 && output.contains("ALREADY_LOADED") && output.contains("STATUS\tDETACHED"), "duplicate real-game attachment reuses agent and detaches helper");
            try (Socket socket = login()) {
                check(snapshot(socket).equals(current), "all confirmed module settings persist across reconnect and duplicate attachment");
                bye(socket);
            }
        } finally {
            if (!original.isEmpty()) try (Socket socket = login()) {
                current = snapshot(socket);
                // Clear temporary shortcuts first so restoration cannot collide across modules.
                for (String id : original.keySet()) if (!current.get(id).key().equals("None")) change(socket, id, "keybind", "None");
                for (State saved : original.values()) for (String field : List.of("enabled", "value", "choice", "keybind"))
                    if (!current.get(saved.id()).field(field).equals(saved.field(field))) change(socket, saved.id(), field, saved.field(field));
                bye(socket);
                System.out.println("Restored the module values present before the acceptance check.");
            }
        }
        System.out.println("All " + passed + " real Minecraft acceptance checks passed.");
    }
}
