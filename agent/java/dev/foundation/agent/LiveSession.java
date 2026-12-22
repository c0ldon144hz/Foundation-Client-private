package dev.foundation.agent;

import dev.foundation.game.Fabric12111Adapter;
import java.lang.instrument.Instrumentation;
import java.lang.management.ManagementFactory;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Path;
import javax.management.ObjectName;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.impl.launch.FabricLauncherBase;

/** The part of a live load that runs beside the game's own classes. */
public final class LiveSession {
    private LiveSession() {}
    public static void start(Path config, Path jar, Instrumentation tools) throws Exception {
        var adapter = new Fabric12111Adapter();
        adapter.validate();
        if (!FabricLoader.getInstance().isModLoaded("fabric-api"))
            throw new IllegalStateException("This game runs without Fabric API, which Foundation needs.");
        if (!FabricLoader.getInstance().isModLoaded("foundation_game")) {
            FabricLauncherBase.getLauncher().addToClassPath(jar);
            Class<?> live = Class.forName("dev.foundation.game.Live", true, LiveSession.class.getClassLoader().getParent());
            try {
                live.getMethod("start", Path.class, Instrumentation.class).invoke(null, jar, tools);
            } catch (InvocationTargetException e) {
                if (e.getCause() instanceof Exception cause) throw cause;
                throw e;
            }
        }
        // An older agent from the mods folder may be waiting here already. This one takes over.
        var beans = ManagementFactory.getPlatformMBeanServer();
        var name = new ObjectName(AttachBootstrap.CONTROL);
        if (beans.isRegistered(name)) beans.unregisterMBean(name);
        try {
            Class.forName("dev.foundation.agent.AgentRuntime", true, LiveSession.class.getClassLoader().getParent()).getMethod("stop").invoke(null);
        } catch (ClassNotFoundException e) { /* No older agent in this game. */ }
        AttachBootstrap.prepare(config, adapter);
        System.setProperty("foundation.live", "true");
        beans.invoke(name, "initialize", null, null);
    }
}