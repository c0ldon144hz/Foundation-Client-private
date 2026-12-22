package dev.foundation.tests;

import dev.foundation.agent.AgentServer;
import dev.foundation.game.StandaloneAdapter;
import dev.foundation.protocol.Wire;
import dev.foundation.settings.ClientSettings;
import java.io.*;
import java.net.*;
import java.nio.file.Path;
import java.util.concurrent.CopyOnWriteArrayList;

/** Transparent loopback test proxy delays ACKs so pending UI state can be inspected. */
public final class DelayedUiSmokeHost {
    private DelayedUiSmokeHost() {}
    private static void relay(Socket from, Socket to, boolean delay) {
        try {
            while (true) {
                String frame = Wire.read(from, 10000);
                if (delay && frame.startsWith("ACK ")) Thread.sleep(1400);
                Wire.write(to, frame);
            }
        } catch (Exception expected) {
            try { from.close(); } catch (IOException ignored) {}
            try { to.close(); } catch (IOException ignored) {}
        }
    }
    public static void main(String[] args) throws Exception {
        Path config = Path.of(args[0]).toAbsolutePath();
        var settings = ClientSettings.load(config);
        int backendPort;
        try (ServerSocket reservation = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) { backendPort = reservation.getLocalPort(); }
        var connections = new CopyOnWriteArrayList<Socket>();
        try (AgentServer agent = new AgentServer(new ClientSettings(backendPort, settings.token()), new StandaloneAdapter());
             ServerSocket proxy = new ServerSocket(settings.port(), 4, InetAddress.getByName("127.0.0.1"))) {
            agent.start();
            Thread.ofPlatform().daemon().start(() -> {
                try {
                    while (!proxy.isClosed()) {
                        Socket client = proxy.accept(); Socket server = new Socket("127.0.0.1", backendPort);
                        connections.add(client); connections.add(server);
                        Thread.startVirtualThread(() -> relay(client, server, false));
                        Thread.startVirtualThread(() -> relay(server, client, true));
                    }
                } catch (IOException expected) {}
            });
            Process frontend = new ProcessBuilder(Path.of(args[1]).toAbsolutePath().toString(), "--config", config.toString()).start();
            if (frontend.waitFor() != 0) throw new IllegalStateException("Frontend failed");
        } finally {
            for (Socket socket : connections) try { socket.close(); } catch (IOException ignored) {}
        }
        System.out.println("Delayed-ACK UI fixture stopped cleanly.");
    }
}
