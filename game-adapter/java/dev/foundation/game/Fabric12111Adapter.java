package dev.foundation.game;

import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;

public final class Fabric12111Adapter implements GameAdapter {
    @Override public String minecraftVersion() {
        return FabricLoader.getInstance().getModContainer("minecraft")
            .orElseThrow(() -> new IllegalStateException("Minecraft mod container is absent"))
            .getMetadata().getVersion().getFriendlyString();
    }
    @Override public String mode() { return "FABRIC"; }
    @Override public String openMenu() { return menuRequest("foundation_game:open_menu"); }
    @Override public String resumeClient() { return menuRequest("foundation_game:resume"); }
    private String menuRequest(String callbackName) {
        Object callback=FabricLoader.getInstance().getObjectShare().get(callbackName);
        if (!(callback instanceof java.util.function.Supplier<?> menu)) return "UNAVAILABLE";
        try {
            if (!(menu.get() instanceof java.util.concurrent.CompletableFuture<?> result)) return "UNAVAILABLE";
            try {
                Object status=result.get(900,java.util.concurrent.TimeUnit.MILLISECONDS);
                return switch(String.valueOf(status)) {
                    case "OPEN","JOIN","BUSY","STOPPED" -> String.valueOf(status);
                    default -> "UNAVAILABLE";
                };
            } finally { result.cancel(false); }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return "BUSY";
        } catch (Exception ex) { return "BUSY"; }
    }
    @Override public void validate() {
        if (FabricLoader.getInstance().getEnvironmentType() != EnvType.CLIENT)
            throw new IllegalStateException("This foundation runs only in the Minecraft client");
        if (!"1.21.11".equals(minecraftVersion()))
            throw new IllegalStateException("Expected Minecraft 1.21.11; found " + minecraftVersion());
    }
}
