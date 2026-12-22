package dev.foundation.tests;

import dev.foundation.agent.AgentServer;
import dev.foundation.game.StandaloneAdapter;
import dev.foundation.settings.ClientSettings;
import java.nio.file.Path;

/** Hosts the standalone agent only for the lifetime of the visible smoke-test window. */
public final class UiSmokeHost {
    private UiSmokeHost() {}
    public static void main(String[] args) throws Exception {
        Path config = Path.of(args[0]).toAbsolutePath();
        Path executable = Path.of(args[1]).toAbsolutePath();
        try (AgentServer server = new AgentServer(ClientSettings.load(config), new StandaloneAdapter())) {
            server.start();
            Process frontend = new ProcessBuilder(executable.toString(), "--config", config.toString()).start();
            if (frontend.waitFor() != 0) throw new IllegalStateException("Frontend failed");
        }
        System.out.println("[smoke] Frontend closed; agent stopped cleanly.");
    }
}
