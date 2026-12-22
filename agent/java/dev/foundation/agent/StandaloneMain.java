package dev.foundation.agent;

import dev.foundation.game.StandaloneAdapter;
import dev.foundation.settings.ClientSettings;

public final class StandaloneMain {
    private StandaloneMain() {}
    public static void main(String[] args) {
        try {
            System.out.println("[foundation] STANDALONE transport test; Minecraft is not loaded. Ctrl+C stops.");
            AgentRuntime.start(ClientSettings.defaultPath(), new StandaloneAdapter()).awaitStopped();
        } catch (Exception e) {
            System.err.println("[foundation] Startup failed: " + e.getMessage());
            System.exit(1);
        }
    }
}
