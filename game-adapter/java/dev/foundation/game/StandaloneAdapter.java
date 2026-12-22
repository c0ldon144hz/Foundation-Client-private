package dev.foundation.game;

/** Transport testing only. Does not load or impersonate Minecraft. */
public final class StandaloneAdapter implements GameAdapter {
    @Override public String minecraftVersion() { return "1.21.11"; }
    @Override public String mode() { return "STANDALONE"; }
    @Override public void validate() {}
}
