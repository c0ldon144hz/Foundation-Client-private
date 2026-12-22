package dev.foundation.agent;

import java.lang.instrument.Instrumentation;
import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import javax.management.ObjectName;

/** Loaded by the attach helper into the one game the person selected. */
public final class AttachAgent {
    /** Separates the parts of a live request. Windows paths can't contain it. */
    private static final String LIVE = "live|";
    private AttachAgent() {}
    public static void agentmain(String request, Instrumentation instrumentation) throws Exception {
        if (Runtime.version().feature() != 21 || request == null) throw new IllegalStateException("Java 21 is required");
        if (request.startsWith(LIVE) && System.getProperty("foundation.live") == null) {
            String[] parts = request.split("\\|");
            System.clearProperty("foundation.attach.error");
            try {
                if (parts.length != 3) throw new IllegalArgumentException("Incomplete request");
                LiveLoader.load(Path.of(parts[1]), Path.of(parts[2]), instrumentation);
            } catch (Throwable e) {
                Throwable cause = e;
                while (cause.getCause() != null && cause.getMessage() == null) cause = cause.getCause();
                System.setProperty("foundation.attach.state", "ERROR");
                // The connection part already left its own reason when that is what failed.
                if (System.getProperty("foundation.attach.error") == null)
                    System.setProperty("foundation.attach.error", String.valueOf(cause.getMessage() == null ? cause : cause.getMessage()));
                System.err.println("[foundation] Could not load into the running game: " + e);
                e.printStackTrace();
            }
            return;
        }
        if (!request.startsWith(LIVE) && !request.equals(System.getProperty("foundation.attach.instance")))
            throw new IllegalStateException("Selected instance is not prepared for attachment");
        // A platform MBean crosses the system/Knot class-loader boundary.
        ManagementFactory.getPlatformMBeanServer().invoke(
            new ObjectName("dev.foundation:type=AttachControl"), "initialize", null, null);
    }
}