package dev.foundation.game;

import java.net.*;
import java.io.*;
import java.util.*;
import net.fabricmc.loader.impl.transformer.PackageAccessFixer;
import org.objectweb.asm.*;

/** Apply the same package access fix as Fabric's development launcher when running without a window. */
public final class TestLauncher extends URLClassLoader {
    TestLauncher(URL[] paths) { super(paths,ClassLoader.getPlatformClassLoader()); }

    @Override protected Class<?> findClass(String name) throws ClassNotFoundException {
        if (!name.startsWith("net.minecraft.")) return super.findClass(name);
        try (var stream=getResourceAsStream(name.replace('.','/')+".class")) {
            if (stream==null) throw new ClassNotFoundException(name);
            ClassReader reader=new ClassReader(stream);
            ClassWriter writer=new ClassWriter(reader,0);
            reader.accept(new PackageAccessFixer(Opcodes.ASM9,writer),0);
            byte[] bytes=writer.toByteArray();
            return defineClass(name,bytes,0,bytes.length);
        } catch (IOException ex) { throw new ClassNotFoundException(name,ex); }
    }
    public static void main(String[] args) throws Exception {
        List<URL> path=new ArrayList<>();
        for (String file:System.getProperty("java.class.path").split(File.pathSeparator))
            path.add(new File(file).toURI().toURL());
        var loader=new TestLauncher(path.toArray(URL[]::new));
        Thread.currentThread().setContextClassLoader(loader);
        loader.loadClass("dev.foundation.game.GameChecks").getMethod("main",String[].class).invoke(null,(Object)args);
    }
}
