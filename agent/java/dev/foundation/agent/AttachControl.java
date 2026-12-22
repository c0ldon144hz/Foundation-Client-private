package dev.foundation.agent;

import dev.foundation.game.GameAdapter;
import java.nio.file.Path;

/** JDK MBean bridge keeps initialization in Fabric's original class loader. */
public final class AttachControl implements AttachControlMBean {
    private final Path config;
    private final GameAdapter adapter;
    public AttachControl(Path config, GameAdapter adapter) { this.config = config; this.adapter = adapter; }
    @Override public synchronized void initialize() {
        try {
            AgentRuntime.start(config, adapter);
            System.setProperty("foundation.attach.state", "READY");
            System.clearProperty("foundation.attach.error");
        } catch (Exception e) {
            System.setProperty("foundation.attach.state", "ERROR");
            System.setProperty("foundation.attach.error", "INITIALIZATION");
            System.err.println("[foundation] Agent initialization failed: " + e.getMessage());
            throw new IllegalStateException("INITIALIZATION", e);
        }
    }
}
