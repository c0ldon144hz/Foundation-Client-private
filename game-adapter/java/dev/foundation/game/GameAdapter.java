package dev.foundation.game;

/** All Minecraft/Fabric inspection and future game-thread dispatch belongs here. */
public interface GameAdapter {
    String minecraftVersion();
    String mode();
    void validate();
    default String resumeClient() { return "UNAVAILABLE"; }
    default String openMenu() { return "UNAVAILABLE"; }
}
