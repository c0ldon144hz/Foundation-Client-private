package dev.foundation.tests;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URLClassLoader;
import java.nio.file.Path;

/** Cooperative local test application. A private loader models Fabric's Knot boundary. */
public final class AttachTestTarget {
    private AttachTestTarget() {}
    public static void main(String[] args) throws Exception {
        try (var loader = new URLClassLoader(new java.net.URL[]{Path.of(args[1]).toUri().toURL()}, ClassLoader.getPlatformClassLoader())) {
            var adapterType = loader.loadClass("dev.foundation.game.GameAdapter");
            Object adapter;
            if (args.length > 2 && (args[2].equals("wrong-version") || args[2].equals("slow"))) {
                var validations = new java.util.concurrent.atomic.AtomicInteger();
                adapter = java.lang.reflect.Proxy.newProxyInstance(loader, new Class<?>[]{adapterType}, (proxy, method, values) ->
                    switch (method.getName()) {
                        case "minecraftVersion" -> args[2].equals("wrong-version") ? "1.21.12" : "1.21.11";
                        case "mode" -> "STANDALONE";
                        case "validate" -> { if (args[2].equals("slow") && validations.incrementAndGet() == 2) Thread.sleep(2000); yield null; }
                        default -> null;
                    });
            } else adapter = loader.loadClass("dev.foundation.game.StandaloneAdapter").getConstructor().newInstance();
            var bootstrap = loader.loadClass("dev.foundation.agent.AttachBootstrap");
            var runtime = loader.loadClass("dev.foundation.agent.AgentRuntime");
            bootstrap.getMethod("prepare", Path.class, adapterType).invoke(null, Path.of(args[0]), adapter);
            if (args.length > 2 && args[2].equals("pretend-ready")) System.setProperty("foundation.attach.state", "READY");
            if (args.length > 2 && args[2].equals("wrong-java")) System.setProperty("java.specification.version", "22");
            System.out.println("TARGET_PREPARED");
            try { new BufferedReader(new InputStreamReader(System.in)).readLine(); }
            finally {
                runtime.getMethod("stop").invoke(null);
                bootstrap.getMethod("cleanup").invoke(null);
            }
        }
    }
}
