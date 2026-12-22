package dev.foundation.modules;

/** Future modules receive a GameAdapter; they must never depend on Minecraft classes. */
public interface ClientModule extends AutoCloseable {
    String id();
    @Override void close();
}
