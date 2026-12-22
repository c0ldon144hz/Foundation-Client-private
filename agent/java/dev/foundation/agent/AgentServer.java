package dev.foundation.agent;

import dev.foundation.game.GameAdapter;
import dev.foundation.protocol.Wire;
import dev.foundation.protocol.InstanceIdentity;
import dev.foundation.protocol.Wire.ProtocolException;
import dev.foundation.settings.ClientSettings;
import dev.foundation.modules.ModuleRegistry;
import java.io.*;
import java.net.*;
import java.util.concurrent.CountDownLatch;

public final class AgentServer implements AutoCloseable {
    private final ClientSettings settings;
    private final GameAdapter game;
    private final ModuleRegistry modules = new ModuleRegistry();
    private final CountDownLatch stopped = new CountDownLatch(1);
    private final Object lifecycle = new Object();
    private volatile boolean running;
    private ServerSocket listener;
    private Socket active;
    private Thread worker;

    public AgentServer(ClientSettings settings, GameAdapter game) {
        this.settings = settings;
        this.game = game;
    }

    public void start() throws IOException {
        synchronized (lifecycle) {
            if (worker != null) throw new IllegalStateException("Server already started");
            listener = new ServerSocket();
            try {
                listener.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), settings.port()), 4);
            } catch (IOException e) {
                listener.close();
                throw new IOException("Cannot bind 127.0.0.1:" + settings.port() +
                    "; another instance may be running. " + e.getMessage(), e);
            }
            running = true;
            worker = new Thread(this::serve, "foundation-localhost");
            worker.setDaemon(true);
            worker.start();
        }
        System.out.println("[foundation] Listening on 127.0.0.1:" + settings.port() + " (" + game.mode() + ")");
    }

    private void serve() {
        try {
            while (running) {
                try (Socket socket = listener.accept()) {
                    synchronized (lifecycle) {
                        if (!running) break;
                        active = socket;
                    }
                    socket.setTcpNoDelay(true);
                    try {
                        session(socket);
                    } catch (ProtocolException e) {
                        error(socket, e.getMessage());
                    } catch (SocketTimeoutException e) {
                        error(socket, "TIMEOUT");
                    } catch (EOFException e) {
                        // Disconnects are normal. Never log credentials or raw frames.
                    } finally {
                        synchronized (lifecycle) { active = null; }
                    }
                } catch (IOException e) {
                    if (running) System.err.println("[foundation] Connection ended: " + e.getClass().getSimpleName());
                }
            }
        } finally {
            running = false;
            stopped.countDown();
        }
    }

    private void session(Socket socket) throws IOException {
        String[] hello = Wire.read(socket, 3000).split(" ", -1);
        if (hello.length != 3 || !hello[0].equals("HELLO")) throw new ProtocolException("MALFORMED");
        if (!hello[1].equals(Wire.VERSION)) throw new ProtocolException("VERSION");
        if (!Wire.isHex(hello[2])) throw new ProtocolException("MALFORMED");
        String nonce = Wire.nonce();
        Wire.write(socket, "CHALLENGE 1 " + nonce + " " + Wire.proof(settings.token(), "server", hello[2], nonce));
        String[] auth = Wire.read(socket, 3000).split(" ", -1);
        if (auth.length != 3 || !auth[0].equals("AUTH") || !auth[1].equals(Wire.VERSION))
            throw new ProtocolException("MALFORMED");
        if (!Wire.sameProof(auth[2], Wire.proof(settings.token(), "client", hello[2], nonce)))
            throw new ProtocolException("AUTH");
        Wire.write(socket, "READY 1 " + game.minecraftVersion() + " " + game.mode());
        System.out.println("[foundation] Frontend authenticated (protocol 1).");
        modules.event("CONNECTED");
        while (running) {
            String command = Wire.read(socket, 5000);
            if (command.equals("PING 1")) { modules.ping(); Wire.write(socket, "PONG 1"); }
            else if (command.equals("RESUME 1")) Wire.write(socket, "MENU 1 " + game.resumeClient());
            else if (command.equals("MENU 1")) Wire.write(socket, "MENU 1 " + game.openMenu());
            else if (command.equals("IDENTITY 1")) Wire.write(socket, InstanceIdentity.frame());
            else if (command.equals("MODULES 1")) {
                var snapshot = modules.snapshot();
                Wire.write(socket, "MODULES 1 " + snapshot.size());
                for (var module : snapshot) Wire.write(socket, "MODULE 1 " + module.fields());
            } else if (command.startsWith("SET ")) Wire.write(socket, modules.set(command.split(" ", -1)));
            else if (command.equals("STATS 1")) Wire.write(socket, modules.stats());
            else if (command.equals("LOGS 1")) {
                var events = modules.events();
                Wire.write(socket, "LOGS 1 " + events.size());
                for (var event : events) Wire.write(socket, event.frame());
            }
            else if (command.equals("BYE 1")) {
                Wire.write(socket, "BYE 1");
                modules.event("DISCONNECTED");
                System.out.println("[foundation] Frontend disconnected cleanly.");
                return;
            } else if (command.equals("RELEASE 1")) {
                // Ends the session and frees the port, so the app can move on to another game. Injecting again starts it anew.
                Wire.write(socket, "BYE 1");
                System.out.println("[foundation] Released by the frontend.");
                AgentRuntime.stop();
                return;
            } else throw new ProtocolException("COMMAND");
        }
    }

    private static void error(Socket socket, String code) {
        try { Wire.write(socket, "ERROR " + code); } catch (IOException ignored) {}
    }

    public void awaitStopped() throws InterruptedException { stopped.await(); }

    @Override public void close() {
        Thread thread;
        synchronized (lifecycle) {
            running = false;
            try { if (active != null) active.close(); } catch (IOException ignored) {}
            try { if (listener != null) listener.close(); } catch (IOException ignored) {}
            thread = worker;
        }
        if (thread != null && thread != Thread.currentThread()) {
            try { thread.join(2000); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
    }
}
