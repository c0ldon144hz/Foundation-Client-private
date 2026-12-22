package dev.foundation.tests;

import dev.foundation.agent.AgentServer;
import dev.foundation.game.StandaloneAdapter;
import dev.foundation.protocol.Wire;
import dev.foundation.settings.ClientSettings;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

public final class ModuleTests {
    private static int passed;
    private ModuleTests() {}
    private static void check(boolean condition, String name) { if (!condition) throw new AssertionError(name); ++passed; System.out.println("PASS " + name); }
    private static String command(Socket socket, String text) throws IOException { Wire.write(socket, text); return Wire.read(socket, 3000); }
    private static void login(Socket socket, byte[] key) throws Exception {
        String nonce = Wire.nonce(); String[] challenge = command(socket, "HELLO 1 " + nonce).split(" ");
        if (!Wire.sameProof(challenge[3], Wire.proof(key, "server", nonce, challenge[2]))) throw new AssertionError("Server proof");
        check(command(socket, "AUTH 1 " + Wire.proof(key, "client", nonce, challenge[2])).equals("READY 1 1.21.11 STANDALONE"), "module test session authenticates");
    }
    private static List<String> snapshot(Socket socket) throws Exception {
        check(command(socket, "MODULES 1").equals("MODULES 1 2"), "bounded module snapshot header");
        return List.of(Wire.read(socket, 3000), Wire.read(socket, 3000));
    }
    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]).toAbsolutePath(); Path directory = Files.createTempDirectory(root.resolve("build"), "module-tests-");
        Path config = directory.resolve("client.properties");
        byte[] key = HexFormat.of().parseHex(Wire.nonce()); int port;
        try (ServerSocket reservation = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) { port = reservation.getLocalPort(); }
        Files.writeString(config, "port=" + port + "\ntoken=" + HexFormat.of().formatHex(key) + "\n");
        try (AgentServer server = new AgentServer(ClientSettings.load(config), new StandaloneAdapter())) {
            server.start();
            try (Socket socket = new Socket("127.0.0.1", port)) {
                login(socket, key); var original = snapshot(socket);
                check(original.get(0).equals("MODULE 1 monitor 0 1 1000 compact None"), "authoritative module defaults");
                check(command(socket, "SET 1 1 monitor 0 enabled 0").equals("ACK 1 1 monitor 1 0 1000 compact None"), "toggle ACK contains canonical full state");
                check(command(socket, "SET 1 2 monitor 1 value 750").equals("ACK 1 2 monitor 2 0 750 compact None"), "slider value confirmed with new revision");
                check(command(socket, "SET 1 3 monitor 2 choice detailed").equals("ACK 1 3 monitor 3 0 750 detailed None"), "dropdown confirmed");
                check(command(socket, "SET 1 4 monitor 3 keybind Ctrl+Shift+K").equals("ACK 1 4 monitor 4 0 750 detailed Ctrl+Shift+K"), "modified keybind confirmed");
                var confirmed = snapshot(socket);
                check(command(socket, "SET 1 5 monitor 4 value 10000").equals("REJECT 1 5 OUT_OF_RANGE"), "out-of-range setting rejected");
                check(snapshot(socket).get(0).equals(confirmed.get(0)), "rejected request never mutates module state");
                check(command(socket, "SET 1 6 monitor 0 enabled 1").equals("REJECT 1 6 CONFLICT"), "stale revision rejected");
                check(command(socket, "SET 1 7 monitor 4 choice invalid").equals("REJECT 1 7 INVALID_VALUE"), "unsupported dropdown option rejected");
                check(command(socket, "SET 1 8 activity-log 0 keybind Ctrl+Shift+K").equals("REJECT 1 8 KEY_CONFLICT"), "duplicate shortcut rejected");
                check(command(socket, "SET 1 9 monitor 4 keybind Ctrl+Nope").equals("REJECT 1 9 INVALID_VALUE"), "invalid shortcut rejected");
                check(command(socket, "SET 1 10 monitor 4 hidden 1").equals("REJECT 1 10 UNKNOWN_FIELD"), "unknown setting rejected");
                check(command(socket, "SET 1 11 absent 0 enabled 1").equals("REJECT 1 11 UNKNOWN_MODULE"), "unknown module rejected");
                check(command(socket, "SET 1 12 monitor 4 enabled 1 extra").equals("REJECT 1 12 MALFORMED"), "malformed mutation rejected");
                long before = Long.parseLong(command(socket, "STATS 1").split(" ")[2]); command(socket, "PING 1");
                check(Long.parseLong(command(socket, "STATS 1").split(" ")[2]) == before, "disabled monitor stops recording heartbeat metrics");
                command(socket, "SET 1 13 monitor 4 enabled 1"); command(socket, "PING 1");
                check(Long.parseLong(command(socket, "STATS 1").split(" ")[2]) == before + 1, "enabled monitor records real heartbeat activity");
                command(socket, "SET 1 14 activity-log 0 value 10"); command(socket, "SET 1 15 activity-log 1 choice verbose");
                for (int i = 0; i < 20; ++i) command(socket, "PING 1");
                check(command(socket, "LOGS 1").equals("LOGS 1 10"), "activity log obeys confirmed retention capacity");
                boolean ping = false; for (int i = 0; i < 10; ++i) ping |= Wire.read(socket, 3000).endsWith(" PING");
                check(ping, "verbose log records real client events");
                command(socket, "SET 1 16 activity-log 2 enabled 0"); command(socket, "PING 1");
                check(command(socket, "LOGS 1").equals("LOGS 1 10"), "disabled activity log preserves bounded history");
                for (int i = 0; i < 10; ++i) Wire.read(socket, 3000);
                command(socket, "BYE 1");
            }
            if (!Arrays.asList(args).contains("--java-only")) {
                for (String name : List.of("injectable-client.exe", "native-state-tests.exe")) {
                    Path exe = root.resolve(name.equals("injectable-client.exe") ? "dist/" + name : "build/" + name);
                    List<String> command = name.equals("injectable-client.exe") ? List.of(exe.toString(), "--module-probe", "--config", config.toString()) : List.of(exe.toString(), config.toString());
                    Process child = new ProcessBuilder(command).inheritIO().start();
                    if (!child.waitFor(20, TimeUnit.SECONDS)) { child.destroyForcibly(); throw new AssertionError("Native module test hung"); }
                    check(child.exitValue() == 0, name + " verifies live module state and rejected mutations");
                }
            }
            System.out.println("All " + passed + " module protocol checks passed.");
        } finally { Files.deleteIfExists(config); }
    }
}
