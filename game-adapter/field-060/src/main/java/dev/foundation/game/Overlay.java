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
            Fx.overlay(c,g,w,h);
            if (settings.structures && settings.structureNames) structures(c,g,w,h);
            if (settings.waypoints && settings.wayNames) labels(c,g,w,h);
            if (settings.entityEsp && settings.entityNames) entities(c,g,w,h);
            Hud.render(c,g,w,h,false);
            if (settings.spawnerEsp) spawners(c,g,w,h);
            if (settings.playerDetector) { players(c,g,w,h); farSignals(c,g,w,h); }
            if (settings.vanishDetector && settings.vanishList) vanished(c,g,w,h);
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
        var list=waypoints.drawn(c.player.getBlockPos(),Waypoints.dimension(c),settings);
        // Far ones first, so near ones end up on top.
        for (int i=Math.min(list.size(),32)-1;i>=0;i--) {
            var p=list.get(i);
            if (!Fx.seen(p.x+.5,p.y+2.3,p.z+.5,1)) continue;
            double d=c.player.getEntityPos().distanceTo(Vec3d.ofBottomCenter(p.pos()));
            if (d>=2.5) tag(c,g,new Vec3d(p.x+.5,p.y+2.3,p.z+.5),w,h,p.name,Waypoints.length(d),p.color);
        }
    }
    /** Entity ESP names for the nearest few dozen, the far ones first so near ones end up on top. */
    private static void entities(MinecraftClient c,DrawContext g,int w,int h) {
        var list=EntityEsp.list(c,settings);
        float delta=c.getRenderTickCounter().getTickProgress(false);
        for (int i=Math.min(list.size(),48)-1;i>=0;i--) {
            var seen=list.get(i);
            var e=seen.entity();
            var at=e.getLerpedPos(delta).add(0,e.getHeight()+.35,0);
            tag(c,g,at,w,h,EntityEsp.name(e),EntityEsp.detail(seen),EntityEsp.color(settings,seen.kind()));
        }
    }
    private static void spawners(MinecraftClient c,DrawContext g,int w,int h) {
        var list=spawnerEsp.marks;
        for (int i=Math.min(list.size(),12)-1;i>=0;i--) {
            var mark=list.get(i);
            var at=Vec3d.ofCenter(mark.pos());
            tag(c,g,at.add(0,.9,0),w,h,mark.name(),Waypoints.length(c.player.getEntityPos().distanceTo(at)),settings.spawnerColor);
        }
    }
    /** Player Detector: a name over each one, an arrow toward those off screen, and the list on the left. */
    private static void players(MinecraftClient c,DrawContext g,int w,int h) {
        var tr=c.textRenderer;
        var here=c.player.getEntityPos();
        var camera=c.gameRenderer.getCamera();
        var list=detector.list;
        int color=settings.detectorColor;
        for (int i=Math.min(list.size(),24)-1;i>=0;i--) {
            var t=list.get(i);
            var at=t.pos==null ? null : new Vec3d(t.pos.x,t.height ? t.pos.y+2.4 : camera.getCameraPos().y,t.pos.z);
            if (at!=null && onScreen(c,at,w,h)!=null) { tag(c,g,at,w,h,t.name,PlayerDetector.where(t,here),color); continue; }
            if (!settings.detectorArrows) continue;
            // Straight up the screen is ahead of you, down is behind.
            double turn=Math.toRadians(net.minecraft.util.math.MathHelper.wrapDegrees(t.yaw-camera.getYaw()));
            // Those in much the same direction as a nearer one step outward, so their names stay readable.
            int ring=0;
            for (int j=0;j<i && ring<3;j++) {
                var o=list.get(j);
                if (Math.abs(net.minecraft.util.math.MathHelper.wrapDegrees(o.yaw-t.yaw))<25) ring++;
            }
            float out=58+ring*28;
            float x=w/2f+(float)Math.sin(turn)*out, y=h/2f-(float)Math.cos(turn)*out;
            var pose=g.getMatrices();
            pose.pushMatrix();
            pose.translate(x,y);
            pose.rotate((float)turn);
            int shade=t.live() ? color : alpha(color,130);
            // The whole outline first: drawn row by row with the fill, it would paint over the color.
            for (int row=0;row<11;row++) g.fill(-row-2,row-9,row+3,row-6,0xd0000000);
            for (int row=0;row<11;row++) g.fill(-row,row-8,row+1,row-7,shade);
            pose.popMatrix();
            text(g,tr,t.name,STRONG,(int)x-width(tr,t.name,STRONG)/2,(int)y+8,TEXT);
        }
        if (!settings.detectorList) return;
        int shown=Math.min(list.size(),8), x=6, y=34;
        String head="PLAYERS "+list.size()+(detector.hidden>0 ? " · "+detector.hidden+" online not located" : "");
        int bw=width(tr,head,MONO);
        var lines=new String[shown];
        for (int i=0;i<shown;i++) {
            var t=list.get(i);
            lines[i]=PlayerDetector.where(t,here)+(t.fix.note.isEmpty() ? "" : " · "+t.fix.note);
            bw=Math.max(bw,width(tr,list.get(i).name,STRONG)+8+width(tr,lines[i],MONO));
        }
        panel(g,x,y,bw+14,18+shown*12,7,alpha(PANEL,215));
        stroke(g,x,y,bw+14,18+shown*12,7,alpha(color,shown>0 ? 210 : 90));
        text(g,tr,head,MONO,x+7,y+6,color);
        for (int i=0;i<shown;i++) {
            var t=list.get(i);
            text(g,tr,t.name,STRONG,x+7,y+18+i*12,t.live() ? TEXT : mix(TEXT,0xff808080,.6f));
            text(g,tr,lines[i],MONO,x+15+width(tr,t.name,STRONG),y+18+i*12,mix(TEXT,color,.45f));
        }
    }
    /** The compass direction of a game yaw. */
    static String heading(float yaw) {
        return compass(0,0,BlockPos.ofFloored(-Math.sin(Math.toRadians(yaw))*1000,0,Math.cos(Math.toRadians(yaw))*1000));
    }
    /** Far signals: a label over each lightning area, and the newest few in a list under the players. */
    private static void farSignals(MinecraftClient c,DrawContext g,int w,int h) {
        var marks=signals.marks;
        if (marks.isEmpty()) return;
        var tr=c.textRenderer;
        var here=c.player.getEntityPos();
        int color=0xffffc07a, shown=Math.min(marks.size(),6), x=6;
        var names=new String[shown];
        var lines=new String[shown];
        String head="FAR SIGNALS "+marks.size();
        int bw=width(tr,head,MONO);
        for (int i=0;i<shown;i++) {
            var m=marks.get(marks.size()-1-i);
            names[i]=m.kind.label+(m.count>1 ? " x"+m.count : "");
            if (m.pos!=null) lines[i]=Waypoints.length(Math.hypot(m.pos.x-here.x,m.pos.z-here.z))+" "
                +heading(PlayerDetector.yaw(here.x,here.z,m.pos.x,m.pos.z))+" · "+(int)Math.floor(m.pos.x)+" "+(int)Math.floor(m.pos.z);
            else lines[i]=heading(m.yaw)+" from "+(int)Math.floor(m.from.x)+" "+(int)Math.floor(m.from.z);
            bw=Math.max(bw,width(tr,names[i],STRONG)+8+width(tr,lines[i],MONO));
            if (m.pos!=null) {
                var at=new Vec3d(m.pos.x,c.gameRenderer.getCamera().getCameraPos().y,m.pos.z);
                if (onScreen(c,at,w,h)!=null) tag(c,g,at,w,h,names[i],Waypoints.length(Math.hypot(m.pos.x-here.x,m.pos.z-here.z)),color);
            }
        }
        if (!settings.detectorList) return;
        // Below the player list, which shows up to eight rows.
        int y=34+18+Math.min(detector.list.size(),8)*12+4;
        panel(g,x,y,bw+14,18+shown*12,7,alpha(PANEL,215));
        stroke(g,x,y,bw+14,18+shown*12,7,alpha(color,190));
        text(g,tr,head,MONO,x+7,y+6,color);
        for (int i=0;i<shown;i++) {
            text(g,tr,names[i],STRONG,x+7,y+18+i*12,TEXT);
            text(g,tr,lines[i],MONO,x+15+width(tr,names[i],STRONG),y+18+i*12,mix(TEXT,color,.45f));
        }
    }
    /** Vanish Detector: who and why, on the right. Those in the world also say where. */
    private static void vanished(MinecraftClient c,DrawContext g,int w,int h) {
        var list=vanish.list;
        if (list.isEmpty()) return;
        var tr=c.textRenderer;
        int shown=Math.min(list.size(),8), color=0xffffb02e;
        var lines=new String[shown];
        String head="VANISH "+list.size();
        int bw=width(tr,head,MONO);
        for (int i=0;i<shown;i++) {
            var f=list.get(i);
            var seen=c.world.getPlayerByUuid(f.id());
            var at=seen!=null ? seen.getEntityPos() : vanish.last(f.id());
            lines[i]=f.why().note+(at==null ? "" : (seen!=null ? " · " : " · was ")+Waypoints.length(c.player.getEntityPos().distanceTo(at))+" · Y "+(int)Math.floor(at.y));
            bw=Math.max(bw,width(tr,f.name(),STRONG)+8+width(tr,lines[i],MONO));
        }
        int x=w-bw-20, y=h/2-40;
        panel(g,x,y,bw+14,18+shown*12,7,alpha(PANEL,215));
        stroke(g,x,y,bw+14,18+shown*12,7,alpha(color,210));
        text(g,tr,head,MONO,x+7,y+6,color);
        for (int i=0;i<shown;i++) {
            var f=list.get(i);
            text(g,tr,f.name(),STRONG,x+7,y+18+i*12,TEXT);
            text(g,tr,lines[i],MONO,x+15+width(tr,f.name(),STRONG),y+18+i*12,mix(TEXT,color,.45f));
        }
    }
    /** Names of the nearest known structures. Mere guesses from the seed stay without one. */
    private static void structures(MinecraftClient c,DrawContext g,int w,int h) {
        var list=structures.sites;
        for (int i=Math.min(list.size(),12)-1;i>=0;i--) {
            var site=list.get(i);
            var p=site.center();
            if (site.status()==StructureDetector.Status.POSSIBLE || !Fx.seen(p.getX(),p.getY(),p.getZ(),1)) continue;
            double d=Math.sqrt(p.getSquaredDistance(c.player.getEntityPos()));
            if (d>8) tag(c,g,Vec3d.ofCenter(p),w,h,site.name(),Waypoints.length(d),settings.structureColor);
        }
    }
    private static void tag(MinecraftClient c,DrawContext g,Vec3d at,int w,int h,String name,String far,int color) {
        var tr=c.textRenderer;
        var s=onScreen(c,at,w,h);
        if (s==null) return;
        float look=1-Math.clamp((float)Math.hypot(s[0]-w/2f,s[1]-h/2f)/70f,0,1);
        int nw=width(tr,name,STRONG), fw=width(tr,far,MONO), bw=nw+fw+24, x=s[0]-bw/2, y=s[1]-8;
        Ui.opacity=.85f+.15f*look;
        shadow(g,x,y+1,bw,15,5,.4f*SHADOW);
        panel(g,x,y,bw,15,7,alpha(PANEL,(int)(185+50*look)));
        stroke(g,x,y,bw,15,7,alpha(color,(int)(90+150*look)));
        panel(g,x+6,y+5,5,5,2,color);
        text(g,tr,name,STRONG,x+15,y+4,TEXT);
        text(g,tr,far,MONO,x+18+nw,y+4,mix(TEXT,color,.45f));
        Ui.opacity=1;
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
