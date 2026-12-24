package dev.foundation.game;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.util.InputUtil;

/** Local shortcuts, independent of the Minecraft Controls registry. */
final class Shortcuts {
    static final String[] LABELS={"Menu","FreeCam","Pause build","Path Finder","Auto Dig","Dig corner","Waypoint","Task queue","Trigger key","Zoom","Freelook"};
    static final int[] DEFAULTS={344,295,297,296,298,299,78,-1,-1,67,90};
    private static final boolean[] down=new boolean[DEFAULTS.length], edge=new boolean[DEFAULTS.length];
    static String label(int code) {
        return code<0 ? "Unbound" : InputUtil.Type.KEYSYM.createFromCode(code).getLocalizedText().getString();
    }
    /** A shortcut the in-game tour holds down, as it cannot press real keys; -1 for none. */
    static int forced=-1;
    static void poll(MinecraftClient c, Settings s) {
        for (int i=0;i<down.length;i++) {
            int code=s.shortcuts[i];
            boolean pressed=code>=32 && InputUtil.isKeyPressed(c.getWindow(),code);
            edge[i]=pressed && !down[i] && c.isWindowFocused() && c.currentScreen==null && c.player!=null;
            down[i]=pressed || i==forced;
        }
    }
    static boolean pressed(int index) { return edge[index]; }
    static final int ZOOM=9, FREELOOK=10;
    static boolean held(int index) { return down[index]; }
    static boolean triggerHeld() { return down[8]; }
}
