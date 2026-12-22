package dev.foundation.agent;

import java.nio.file.Path;
import dev.foundation.game.GameAdapter;
import dev.foundation.settings.ClientSettings;

public final class AgentRuntime {
    private static AgentServer server;
    private static boolean hooked;
    private AgentRuntime() {}

    public static synchronized AgentServer start(Path config, GameAdapter adapter) throws Exception {
        if (server != null) return server;
        adapter.validate();
        AgentServer candidate = new AgentServer(ClientSettings.load(config), adapter);
        candidate.start();
        if (!hooked) { Runtime.getRuntime().addShutdownHook(new Thread(AgentRuntime::stop, "foundation-shutdown")); hooked = true; }
        server = candidate;
        return server;
    }

    public static synchronized void stop() {
        if (server != null) { server.close(); server = null; }
        if (System.getProperty("foundation.attach.state") != null) System.setProperty("foundation.attach.state", "PREPARED");
    }
}
