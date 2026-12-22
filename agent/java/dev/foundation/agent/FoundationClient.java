package dev.foundation.agent;

import dev.foundation.game.Fabric12111Adapter;
import dev.foundation.settings.ClientSettings;
import net.fabricmc.api.ClientModInitializer;

public final class FoundationClient implements ClientModInitializer {
    @Override public void onInitializeClient() {
        try {
            var path = ClientSettings.defaultPath();
            var adapter = new Fabric12111Adapter();
            // Wait to be injected, whatever launcher started the game. "startup" listens right away instead.
            if ("startup".equals(System.getProperty("foundation.loadMode"))) {
                AgentRuntime.start(path, adapter);
            } else {
                AttachBootstrap.prepare(path, adapter);
            }
        } catch (Exception e) {
            // A missing config must not bring down the user's game.
            System.err.println("[foundation] Not started: " + e.getMessage());
        }
    }
}
