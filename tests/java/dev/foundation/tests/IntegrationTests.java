package dev.foundation.tests;

import dev.foundation.agent.AgentServer;
import dev.foundation.game.StandaloneAdapter;
import dev.foundation.protocol.Wire;
import dev.foundation.settings.ClientSettings;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Real loopback integration tests. No test framework or Minecraft installation needed. */
public final class IntegrationTests {
    private static int passed;
    private static int port;
    private static byte[] key;
    private IntegrationTests() {}
    private static void check(boolean condition, String name) {
        if (!condition) throw new AssertionError(name);
        ++passed;
        System.out.println("PASS " + name);
    }
    private static Socket open() throws IOException {
        Socket s = new Socket("127.0.0.1", port);
        s.setSoTimeout(5000);
        return s;
    }
    // Independent client implementation: don't use the server's proof/frame helpers.
    private static String hmac(String role, String client, String server) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(
            (role + "|1|" + client + "|" + server).getBytes(StandardCharsets.US_ASCII)));
    }
    private static void send(Socket socket, String text) throws IOException {
        socket.getOutputStream().write((text + "\n").getBytes(StandardCharsets.US_ASCII));
    }
    private static String receive(Socket socket) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int b;
        while ((b = socket.getInputStream().read()) != '\n') {
            if (b < 0) throw new EOFException();
            if (line.size() >= 512) throw new IOException("Frame too long");
            line.write(b);
        }
        return line.toString(StandardCharsets.US_ASCII);
    }
    private static String[] hello(Socket socket) throws Exception {
        String client = HexFormat.of().formatHex(new java.security.SecureRandom().generateSeed(32));
        send(socket, "HELLO 1 " + client);
        String[] challenge = receive(socket).split(" ");
        check(challenge.length == 4 && challenge[0].equals("CHALLENGE") && challenge[1].equals("1"), "versioned challenge");
        check(challenge[3].equals(hmac("server", client, challenge[2])), "agent identity proof");
        return new String[]{client, challenge[2]};
    }
    private static void authenticate(Socket socket) throws Exception {
        String[] nonces = hello(socket);
        send(socket, "AUTH 1 " + hmac("client", nonces[0], nonces[1]));
        check(receive(socket).equals("READY 1 1.21.11 STANDALONE"), "authenticated READY identifies standalone mode");
    }
    private static void rejected(String frame, String expected, String name) throws Exception {
        try (Socket socket = open()) {
            send(socket, frame);
            check(receive(socket).equals("ERROR " + expected), name);
            check(socket.getInputStream().read() == -1, name + " closes socket");
        }
    }
    private static int runProcess(List<String> command) throws Exception {
        Process child = new ProcessBuilder(command).redirectErrorStream(true).start();
        if (!child.waitFor(15, TimeUnit.SECONDS)) {
            child.destroyForcibly();
            throw new AssertionError("Child process timed out");
        }
        if (child.exitValue() != 0)
            System.err.println(new String(child.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
        return child.exitValue();
    }
    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]).toAbsolutePath();
        try (ServerSocket reservation = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            port = reservation.getLocalPort();
        }
        key = new java.security.SecureRandom().generateSeed(32);
        Path config = Files.createTempFile(root.resolve("build"), "test-config-", ".properties");
        Path wrong = Files.createTempFile(root.resolve("build"), "test-wrong-", ".properties");
        try {
            Files.writeString(config, "port=" + port + "\ntoken=" + HexFormat.of().formatHex(key) + "\n");
            Files.writeString(wrong, "port=" + port + "\ntoken=" + "00".repeat(32) + "\n");
            ClientSettings settings = ClientSettings.load(config);
            try (AgentServer server = new AgentServer(settings, new StandaloneAdapter())) {
                server.start();
                try (AgentServer duplicate = new AgentServer(settings, new StandaloneAdapter())) {
                    try { duplicate.start(); throw new AssertionError("Duplicate bind accepted"); }
                    catch (IOException expected) { check(expected.getMessage().contains("Cannot bind"), "helpful duplicate-port failure"); }
                }
                rejected("HELLO 2 " + "ab".repeat(32), "VERSION", "unsupported version rejected");
                rejected("HELLO 1 bad", "MALFORMED", "invalid nonce rejected");
                rejected("HELLO 1 " + "ab".repeat(32) + " ", "MALFORMED", "extra field rejected");
                rejected("x".repeat(513), "MALFORMED", "oversize frame rejected");
                rejected("HELLO\r", "MALFORMED", "control bytes rejected");
                try (Socket socket = open()) {
                    hello(socket);
                    send(socket, "AUTH 1 " + "00".repeat(32));
                    check(receive(socket).equals("ERROR AUTH"), "wrong client secret rejected before game metadata");
                }
                String captured;
                try (Socket socket = open()) {
                    String[] nonces = hello(socket);
                    captured = hmac("client", nonces[0], nonces[1]);
                    send(socket, "AUTH 1 " + captured);
                    receive(socket);
                    send(socket, "PING 1");
                    check(receive(socket).equals("PONG 1"), "heartbeat");
                    send(socket, "BYE 1");
                    check(receive(socket).equals("BYE 1"), "clean BYE acknowledgement");
                    check(socket.getInputStream().read() == -1, "clean BYE EOF");
                }
                try (Socket socket = open()) {
                    hello(socket);
                    send(socket, "AUTH 1 " + captured);
                    check(receive(socket).equals("ERROR AUTH"), "old authentication proof cannot be replayed");
                }
                try (Socket socket = open()) {
                    authenticate(socket);
                    send(socket, "DO_SOMETHING 1");
                    check(receive(socket).equals("ERROR COMMAND"), "unknown command rejected");
                }
                try (Socket socket = open()) {
                    send(socket, "PING 1");
                    check(receive(socket).equals("ERROR MALFORMED"), "commands require authentication");
                }
                try (Socket socket = open()) {
                    socket.getOutputStream().write('H');
                    check(receive(socket).equals("ERROR TIMEOUT"), "partial handshake frame times out");
                }
                try (Socket socket = open()) {
                    authenticate(socket);
                    socket.setSoTimeout(7000);
                    check(receive(socket).equals("ERROR TIMEOUT"), "idle authenticated session expires");
                }
                Path exe = root.resolve("dist/injectable-client.exe");
                if (Files.isRegularFile(exe)) {
                    check(runProcess(List.of(exe.toString(), "--probe", "--config", config.toString())) == 0,
                        "C++ frontend interoperates: mutual authentication, heartbeat, BYE");
                    check(runProcess(List.of(exe.toString(), "--probe", "--config", wrong.toString())) != 0,
                        "C++ frontend rejects wrong agent identity");
                    check(runProcess(List.of(exe.toString(), "--probe", "--config", config.toString())) == 0,
                        "C++ frontend reconnects after rejected authentication");
                } else if (!Arrays.asList(args).contains("--java-only")) {
                    throw new AssertionError("Native frontend missing; build it or pass -JavaOnly to the test script");
                }
                try (Socket socket = open()) {
                    authenticate(socket);
                    // Close the server while a peer is blocked in read; no stuck worker.
                    long before = System.nanoTime();
                    closeServer(server);
                    check(socket.getInputStream().read() == -1, "shutdown closes active connection");
                    check(System.nanoTime() - before < 2_000_000_000L, "shutdown completes promptly");
                }
            }
            try (AgentServer replacement = new AgentServer(settings, new StandaloneAdapter())) {
                replacement.start();
                try (Socket socket = open()) { authenticate(socket); }
                check(true, "listener can restart on the same port");
            }
            Files.writeString(wrong, "port=-1\ntoken=bad\n");
            try { ClientSettings.load(wrong); throw new AssertionError("Bad config accepted"); }
            catch (IOException expected) { check(true, "invalid configuration rejected"); }
            Path nativeExe = root.resolve("dist/injectable-client.exe");
            if (Files.isRegularFile(nativeExe)) {
                check(runProcess(List.of(nativeExe.toString(), "--probe", "--config", config.toString())) != 0,
                    "C++ frontend reports unavailable agent without hanging");
                check(runProcess(List.of(nativeExe.toString(), "--probe", "--config", wrong.toString())) != 0,
                    "C++ frontend rejects invalid configuration");
                check(runProcess(List.of(nativeExe.toString(), "--probe", "--config", config + ".missing")) != 0,
                    "C++ frontend reports missing configuration");
            }
            Files.writeString(wrong, Files.readString(config) + "port=12345\n");
            try { ClientSettings.load(wrong); throw new AssertionError("Duplicate key accepted"); }
            catch (IOException expected) { check(true, "duplicate configuration key rejected"); }
            String java = Path.of(System.getProperty("java.home"), "bin", "java.exe").toString();
            check(runProcess(List.of(java, "-javaagent:" + root.resolve("dist/foundation-agent.jar"),
                "-cp", System.getProperty("java.class.path"), AgentLoadProbe.class.getName())) == 0,
                "actual JVM premain agent loads from packaged JAR");
            System.out.println("All " + passed + " checks passed.");
        } finally {
            Files.deleteIfExists(config);
            Files.deleteIfExists(wrong);
        }
    }
    private static void closeServer(AgentServer server) { server.close(); }
}
