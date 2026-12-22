package dev.foundation.attachment;

import com.sun.tools.attach.*;
import dev.foundation.protocol.Wire;
import dev.foundation.settings.*;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

/** Short-lived helper. Loads only the bundled agent into an explicitly selected test JVM. */
public final class AttachHelper {
    private static final AtomicReference<VirtualMachine> ACTIVE = new AtomicReference<>();
    private AttachHelper() {}
    private static void event(String type, String code, String message) {
        System.out.println(type + "\t" + code + "\t" + message);
        System.out.flush();
    }
    public static void main(String[] args) {
        Thread cancel = new Thread(() -> {
            try {
                if (System.in.read() != -1) {
                    event("ERROR", "CANCELLED", "Operation cancelled. Agent initialization may still finish in the target; refresh before retrying.");
                    try { detach(); } finally { System.exit(2); }
                }
            } catch (IOException ignored) {}
        }, "attach-helper-cancellation");
        cancel.setDaemon(true); cancel.start();
        try {
            if (Runtime.version().feature() != 21) throw new Failure("JAVA_VERSION", "Select a full JDK 21 installation.");
            if (args.length == 2 && args[0].equals("list")) {
                for (var target : TargetRegistry.list(Path.of(args[1])))
                    System.out.println("JVM\t" + target.pid() + "\t" + target.start() + "\t" + target.instance() +
                        "\t" + target.mode() + "\t" + target.version());
            } else if (args.length == 6 && args[0].equals("attach")) {
                attach(Long.parseLong(args[1]), Long.parseLong(args[2]), args[3], Path.of(args[4]), Path.of(args[5]));
            } else if (args.length == 6 && args[0].equals("live")) {
                live(Long.parseLong(args[1]), Long.parseLong(args[2]), Path.of(args[3]), Path.of(args[4]), Path.of(args[5]));
            } else throw new Failure("USAGE", "Usage: list <config> | attach <pid> <start> <instance> <config> <distribution-directory>");
        } catch (Failure e) {
            event("ERROR", e.code, e.getMessage()); System.exit(1);
        } catch (AttachNotSupportedException e) {
            event("ERROR", "ATTACH_UNSUPPORTED", "JVM exited or attachment is disabled. Refresh and use a local JDK 21 test instance."); System.exit(1);
        } catch (SecurityException e) {
            event("ERROR", "PERMISSION", "Attachment denied. Run the test instance and frontend as the same Windows account."); System.exit(1);
        } catch (AgentLoadException e) {
            event("ERROR", "AGENT_LOAD", "Agent loading refused. Check the bundled JAR and the test JVM's dynamic-agent setting."); System.exit(1);
        } catch (AgentInitializationException e) {
            event("ERROR", "INITIALIZATION", "Agent initialization failed. Check the game's foundation log, configuration, and port."); System.exit(1);
        } catch (IllegalArgumentException e) {
            event("ERROR", "INVALID_PID", "Invalid selection. Refresh and explicitly select a registered local test JVM."); System.exit(1);
        } catch (Exception e) {
            event("ERROR", "IO", "Attach or connection failed. Check instance liveness, permissions, JDK 21, configuration, and game logs."); System.exit(1);
        }
    }
    private static void attach(long pid, long start, String instance, Path config, Path distribution) throws Exception {
        // The distribution argument locates a fixed filename, never a caller-selected agent.
        Path agent = distribution.toAbsolutePath().resolve("foundation-agent.jar").toRealPath();
        Path ownDirectory = Path.of(AttachHelper.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getParent().toRealPath();
        if (!agent.getParent().equals(ownDirectory)) throw new Failure("AGENT_PATH", "Keep helper and agent JARs together in the distribution directory.");
        var selected = TargetRegistry.list(config).stream().filter(t -> t.pid() == pid && t.start() == start && t.instance().equals(instance))
            .findFirst().orElseThrow(() -> new Failure("STALE_SELECTION", "JVM selection is stale or unregistered. Refresh and select the local test instance again."));
        if (!selected.version().equals("1.21.11")) throw new Failure("GAME_VERSION", "This build supports Minecraft 1.21.11 only.");
        ClientSettings settings = ClientSettings.load(config);
        VirtualMachine vm = null;
        boolean duplicate;
        try {
            event("STATUS", "ATTACHING", "Attaching to selected local JVM " + pid + ".");
            vm = VirtualMachine.attach(Long.toString(pid));
            ACTIVE.set(vm);
            Properties p = vm.getSystemProperties();
            if (!p.getProperty("java.specification.version", "").equals("21"))
                throw new Failure("JAVA_VERSION", "Selected JVM must run Java 21.");
            if (!instance.equals(p.getProperty("foundation.attach.instance")) ||
                !selected.mode().equals(p.getProperty("foundation.attach.mode")) ||
                !"1.21.11".equals(p.getProperty("foundation.attach.version")) ||
                !config.toRealPath().toString().equals(p.getProperty("foundation.attach.config")))
                throw new Failure("TARGET_MISMATCH", "Selected JVM did not confirm this test instance and configuration. Refresh the selection.");
            duplicate = "READY".equals(p.getProperty("foundation.attach.state"));
            event("STATUS", duplicate ? "ALREADY_LOADED" : "LOADING", duplicate ?
                "Agent already initialized; verifying authenticated readiness." : "Loading the bundled Java agent with the JDK Attach API.");
            if (!duplicate) vm.loadAgent(agent.toString(), instance);
            if (!"READY".equals(vm.getSystemProperties().getProperty("foundation.attach.state")))
                throw new Failure("INITIALIZATION", "Agent did not initialize. Check the target's foundation log and configured port.");
        } finally {
            if (vm != null) {
                try { detach(); }
                catch (IOException e) { throw new Failure("DETACH", "Helper detach failed; target may have exited. Refresh before retrying."); }
            }
        }
        event("STATUS", "HANDSHAKE", "Confirming authentication, protocol, and selected JVM identity.");
        verify(settings, pid, instance, selected.mode());
        event("READY", Long.toString(pid), instance + "\t" + (duplicate ? "ALREADY_LOADED" : "LOADED"));
    }
    /** For a game that is already open without Foundation: loads the agent and the mod into it. */
    private static void live(long pid, long start, Path config, Path distribution, Path jar) throws Exception {
        Path agent = distribution.toAbsolutePath().resolve("foundation-agent.jar").toRealPath();
        Path ownDirectory = Path.of(AttachHelper.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getParent().toRealPath();
        Path mod = jar.toRealPath();
        if (!agent.getParent().equals(ownDirectory) || !mod.getParent().equals(ownDirectory) || !mod.getFileName().toString().matches("foundation-game-[0-9.]+\\.jar"))
            throw new Failure("AGENT_PATH", "Keep the app and its JARs together in one folder.");
        String user = ProcessHandle.current().info().user().orElse("");
        var info = ProcessHandle.of(pid).filter(ProcessHandle::isAlive).orElseThrow(() -> new Failure("STALE_SELECTION", "That game is no longer running.")).info();
        if (user.isEmpty() || !info.user().orElse("").equalsIgnoreCase(user) || info.startInstant().isEmpty() || info.startInstant().get().toEpochMilli() != start)
            throw new Failure("STALE_SELECTION", "That game is no longer running.");
        ClientSettings settings = ClientSettings.load(config);
        VirtualMachine vm = null;
        String instance;
        try {
            event("STATUS", "ATTACHING", "Attaching to the open game " + pid + ".");
            vm = VirtualMachine.attach(Long.toString(pid));
            ACTIVE.set(vm);
            if (!vm.getSystemProperties().getProperty("java.specification.version", "").equals("21"))
                throw new Failure("JAVA_VERSION", "This game must run on Java 21.");
            event("STATUS", "LOADING", "Loading Foundation into the open game.");
            vm.loadAgent(agent.toString(), "live|" + config.toRealPath() + "|" + mod);
            Properties after = vm.getSystemProperties();
            if (!"READY".equals(after.getProperty("foundation.attach.state"))) {
                String reason = after.getProperty("foundation.attach.error", "INITIALIZATION").replaceAll("\\s+", " ");
                throw new Failure(reason.equals("INITIALIZATION") ? reason : "LIVE", reason);
            }
            instance = after.getProperty("foundation.attach.instance", "");
        } finally {
            if (vm != null) {
                try { detach(); }
                catch (IOException e) { throw new Failure("DETACH", "Helper detach failed; target may have exited. Refresh before retrying."); }
            }
        }
        event("STATUS", "HANDSHAKE", "Confirming authentication, protocol, and selected JVM identity.");
        verify(settings, pid, instance, "FABRIC");
        event("READY", Long.toString(pid), instance + "\tLOADED");
    }
    private static void detach() throws IOException {
        VirtualMachine vm = ACTIVE.getAndSet(null);
        if (vm != null) {
            vm.detach();
            event("STATUS", "DETACHED", "JDK Attach helper detached from the target JVM.");
        }
    }
    private static void verify(ClientSettings settings, long pid, String instance, String mode) throws Exception {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", settings.port()), 1500);
            String client = Wire.nonce();
            Wire.write(socket, "HELLO 1 " + client);
            String[] challenge = Wire.read(socket, 3000).split(" ", -1);
            if (challenge.length != 4 || !challenge[0].equals("CHALLENGE") || !challenge[1].equals("1") || !Wire.isHex(challenge[2]))
                throw new Failure("PROTOCOL", "Agent protocol mismatch. Replace both JARs and the frontend from the same build.");
            if (!Wire.sameProof(challenge[3], Wire.proof(settings.token(), "server", client, challenge[2])))
                throw new Failure("AUTH", "Agent authentication failed. Restart the target with the same configuration file.");
            Wire.write(socket, "AUTH 1 " + Wire.proof(settings.token(), "client", client, challenge[2]));
            if (!Wire.read(socket, 3000).equals("READY 1 1.21.11 " + mode))
                throw new Failure("PROTOCOL", "Agent readiness/version mismatch. Check both components and the target log.");
            Wire.write(socket, "IDENTITY 1");
            if (!Wire.read(socket, 3000).equals("IDENTITY 1 " + pid + " " + instance))
                throw new Failure("IDENTITY", "Configured port belongs to a different JVM. Check the target's port and restart it.");
            Wire.write(socket, "BYE 1");
            if (!Wire.read(socket, 3000).equals("BYE 1")) throw new Failure("PROTOCOL", "Agent failed to close the readiness session.");
        } catch (SocketTimeoutException e) {
            throw new Failure("HANDSHAKE_TIMEOUT", "Readiness handshake timed out. Check target responsiveness and logs; reconnect.");
        } catch (ConnectException e) {
            throw new Failure("CONNECTION", "Agent listener unavailable. Check initialization errors and the configured port.");
        }
    }
    private static final class Failure extends Exception {
        private static final long serialVersionUID = 1L;
        private final String code;
        Failure(String code, String message) { super(message); this.code = code; }
    }
}
