package dev.foundation.game;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;

public final class FieldTools implements ClientModInitializer {
    public static final FreeCamera camera=new FreeCamera();
    public static void update(net.minecraft.client.world.ClientWorld world,net.minecraft.util.math.BlockPos pos,
                              net.minecraft.block.BlockState state) {
        builder.received(world,pos,state);
        finder.dirty(world,pos);
    }
    static final AutoBuild builder=new AutoBuild();
    static Settings settings=new Settings();
    static final Finder finder=new Finder();
    static java.nio.file.Path folder;
    private static KeyBinding key(KeyBinding.Category group,String name,int code) {
        return KeyBindingHelper.registerKeyBinding(new KeyBinding("key.foundation_game."+name,code,group));
    }
    @Override public void onInitializeClient() {
        folder=net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().resolve("foundation-game");
        settings=Settings.read(folder.resolve("settings.json"));
        var group=KeyBinding.Category.create(Identifier.of("foundation_game","tools"));
        var menu=key(group,"panel",GLFW.GLFW_KEY_RIGHT_SHIFT);
        var fly=key(group,"camera",GLFW.GLFW_KEY_F6);
        var pause=key(group,"pause",GLFW.GLFW_KEY_F8);
        ClientPlayConnectionEvents.DISCONNECT.register((connection,c)->{
            finder.clear();
            camera.stop();
            builder.disconnect();
            Overlay.preview=false;
        });
        HudElementRegistry.addLast(Identifier.of("foundation_game","survey"),
            (g,time)->Overlay.render(MinecraftClient.getInstance(),g));
        ClientTickEvents.START_CLIENT_TICK.register(c->{
            while (menu.wasPressed()) if (c.player!=null && c.currentScreen==null) {
                builder.openMenu();
                c.setScreen(new ToolScreen());
            }
            while (pause.wasPressed()) builder.pause("Paused by key");
            while (fly.wasPressed()) if (c.currentScreen==null) camera.toggle(c);
            camera.tick(c);
            builder.tick(c);
            if (c.currentScreen==null && !c.isPaused()) finder.tick(c,settings);
        });
    }
}
