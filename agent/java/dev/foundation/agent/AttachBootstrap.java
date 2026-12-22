package dev.foundation.agent;

import dev.foundation.game.GameAdapter;
import dev.foundation.protocol.InstanceIdentity;
import dev.foundation.settings.TargetRegistry;
import java.lang.management.ManagementFactory;
import java.nio.file.*;
import javax.management.ObjectName;

public final class AttachBootstrap {
    public static final String CONTROL = "dev.foundation:type=AttachControl";
    private static Path registration;
    private AttachBootstrap() {}

    public static synchronized void prepare(Path config, GameAdapter adapter) throws Exception {
        if (registration != null) return;
        if (Runtime.version().feature() != 21) throw new IllegalStateException("Attachment requires Java 21");
        adapter.validate();
        Path realConfig = config.toRealPath();
        AttachControl control = new AttachControl(realConfig, adapter);
        var beans = ManagementFactory.getPlatformMBeanServer();
        ObjectName name = new ObjectName(CONTROL);
        beans.registerMBean(control, name);
        try {
            registration = TargetRegistry.register(config, adapter.mode(), adapter.minecraftVersion());
        } catch (Exception e) {
            beans.unregisterMBean(name);
            throw e;
        }
        System.setProperty("foundation.attach.instance", InstanceIdentity.ID);
        System.setProperty("foundation.attach.config", realConfig.toString());
        System.setProperty("foundation.attach.mode", adapter.mode());
        System.setProperty("foundation.attach.version", adapter.minecraftVersion());
        System.setProperty("foundation.attach.state", "PREPARED");
        Runtime.getRuntime().addShutdownHook(new Thread(AttachBootstrap::cleanup, "foundation-registry-cleanup"));
        System.out.println("[foundation] Local attach test instance registered (PID " + InstanceIdentity.PID + ").");
    }

    public static synchronized void cleanup() {
        if (registration == null) return;
        try { Files.deleteIfExists(registration); } catch (Exception ignored) {}
        try { ManagementFactory.getPlatformMBeanServer().unregisterMBean(new ObjectName(CONTROL)); }
        catch (Exception ignored) {}
        registration = null;
    }
}
