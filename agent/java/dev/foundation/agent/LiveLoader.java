package dev.foundation.agent;

import java.lang.instrument.Instrumentation;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;

/** Brings the agent and the game mod into a Fabric game that started without them. The person picked that game in the app. */
final class LiveLoader {
    private LiveLoader() {}
    static void load(Path config, Path jar, Instrumentation tools) throws Exception {
        ClassLoader game = null;
        for (Class<?> type : tools.getAllLoadedClasses())
            if (type.getName().equals("net.minecraft.class_310")) { game = type.getClassLoader(); break; }
        if (game == null) throw new IllegalStateException("This is not a running Fabric 1.21.11 game, or it is still starting.");
        URL own = LiveLoader.class.getProtectionDomain().getCodeSource().getLocation();
        // Stays open: its classes serve this game until it closes.
        Class<?> session = Class.forName("dev.foundation.agent.LiveSession", true, new Own(own, game));
        try {
            session.getMethod("start", Path.class, Path.class, Instrumentation.class).invoke(null, config, jar, tools);
        } catch (java.lang.reflect.InvocationTargetException e) {
            if (e.getCause() instanceof Exception cause) throw cause;
            throw e;
        }
    }
    /** Uses this agent's own classes, even when the game loaded an older agent from its mods folder. */
    private static final class Own extends URLClassLoader {
        Own(URL source, ClassLoader game) { super("foundation-live", new URL[]{source}, game); }
        private static boolean ours(String name) {
            return name.startsWith("dev.foundation.") && (!name.startsWith("dev.foundation.game.") || name.endsWith("Adapter"));
        }
        @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!ours(name)) return super.loadClass(name, resolve);
            synchronized (getClassLoadingLock(name)) {
                Class<?> type = findLoadedClass(name);
                return type != null ? type : findClass(name);
            }
        }
    }
}