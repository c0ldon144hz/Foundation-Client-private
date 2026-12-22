package dev.foundation.game;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.util.math.*;
import static dev.foundation.game.FieldTools.*;
import static dev.foundation.game.Ui.*;

/**
 * HUD entry point: waypoint labels over places, then the {@link Hud} elements and {@link Notifications}.
 * World marks, ghosts and tracers are drawn in 3D by {@link WorldFx}.
 */
final class Overlay {
    static boolean preview=true;

    /** The in-game HUD: waypoint labels, every {@link Hud} element and the notifications. */
    static void render(MinecraftClient c,DrawContext g) {
        if (c.world==null || c.player==null || c.options.hudHidden) return;
        Theme.frame();
        int w=g.getScaledWindowWidth(), h=g.getScaledWindowHeight();
        boolean own=c.currentScreen instanceof ToolScreen || c.currentScreen instanceof HudEditor;
        if (c.currentScreen==null) {
            if (settings.waypoints && settings.wayNames) labels(c,g,w,h);
            Hud.render(c,g,w,h,false);
        }
        // Foundation's own screens draw notifications above themselves.
        if (!own) Notifications.render(c,g,w,h);
    }
    /** Where a place in the world is on the screen, in GUI pixels, or null when it is behind or far off to the side. */
    static int[] onScreen(MinecraftClient c,Vec3d at,int w,int h) {
        var cam=c.gameRenderer.getCamera();
        var to=at.subtract(cam.getCameraPos());
        if (to.dotProduct(Vec3d.fromPolar(cam.getPitch(),cam.getYaw()))<.05) return null;
        var v=c.gameRenderer.project(at);
        if (!(Math.abs(v.x)<1.3) || !(Math.abs(v.y)<1.3)) return null;
        return new int[]{(int)Math.round((v.x*.5+.5)*w),(int)Math.round((.5-v.y*.5)*h)};
    }
    /** Waypoint names with their distance, right over the place. The one being looked at stands out. */
    private static void labels(MinecraftClient c,DrawContext g,int w,int h) {
        var tr=c.textRenderer;
        var list=waypoints.near(c.player.getBlockPos(),Waypoints.dimension(c),settings.wayRange);
        // Far ones first, so near ones end up on top.
        for (int i=Math.min(list.size(),32)-1;i>=0;i--) {
            var p=list.get(i);
            var at=new Vec3d(p.x+.5,p.y+2.3,p.z+.5);
            double d=c.player.getEntityPos().distanceTo(Vec3d.ofBottomCenter(p.pos()));
            var s=d<2.5 ? null : onScreen(c,at,w,h);
            if (s==null) continue;
            float look=1-Math.clamp((float)Math.hypot(s[0]-w/2f,s[1]-h/2f)/70f,0,1);
            String far=Waypoints.length(d);
            int nw=width(tr,p.name,STRONG), fw=width(tr,far,MONO), bw=nw+fw+24, x=s[0]-bw/2, y=s[1]-8;
            Ui.opacity=.85f+.15f*look;
            shadow(g,x,y+1,bw,15,5,.4f*SHADOW);
            panel(g,x,y,bw,15,7,alpha(PANEL,(int)(185+50*look)));
            stroke(g,x,y,bw,15,7,alpha(p.color,(int)(90+150*look)));
            panel(g,x+6,y+5,5,5,2,p.color);
            text(g,tr,p.name,STRONG,x+15,y+4,TEXT);
            text(g,tr,far,MONO,x+18+nw,y+4,mix(TEXT,p.color,.45f));
            Ui.opacity=1;
        }
    }
    /** Eight point compass direction from the player toward a block. North is negative Z, as in the game. */
    static String compass(double fromX,double fromZ,BlockPos to) {
        double dx=to.getX()+.5-fromX, dz=to.getZ()+.5-fromZ;
        if (dx*dx+dz*dz<4) return "here";
        String[] names={"E","SE","S","SW","W","NW","N","NE"};
        int index=(int)Math.round(Math.toDegrees(Math.atan2(dz,dx))/45.0);
        return names[Math.floorMod(index,8)];
    }
}
