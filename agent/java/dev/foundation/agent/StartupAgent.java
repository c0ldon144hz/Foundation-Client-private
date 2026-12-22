package dev.foundation.agent;

import java.lang.instrument.Instrumentation;

/** Explicit JVM startup agent. Fabric's client entrypoint owns the runtime lifecycle. */
public final class StartupAgent {
    private StartupAgent() {}
    public static void premain(String options, Instrumentation instrumentation) {
        if (options != null && !options.isBlank())
            System.err.println("[foundation] Agent options are unused; configure with -Dclient.config=...");
        System.setProperty("foundation.startupAgent", "true");
        System.out.println("[foundation] Java startup agent loaded; waiting for the Fabric client entrypoint.");
    }
}
