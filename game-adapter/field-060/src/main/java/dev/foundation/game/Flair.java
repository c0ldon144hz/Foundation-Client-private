package dev.foundation.game;

import java.util.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.math.*;
import static dev.foundation.game.FieldTools.settings;

/**
 * Cosmetic effects around your own player: a ribbon trail, a halo, landing ripples, fireflies and an info strip.
 * They are drawn only on your screen, hide behind terrain, and never mark other players or hidden blocks.
 */
final class Flair {
    static final double TRAIL_LIFE=1.1, RIPPLE_LIFE=.8;
    private static final int MAX_TRAIL=160, FIREFLIES=26;
    private record Point(Vec3d pos,double at) {}
    private static final ArrayDeque<Point> TRAIL=new ArrayDeque<>(), RIPPLES=new ArrayDeque<>();
    private static Object world;
    private static boolean grounded=true;
    private static double fallFrom;

    /** The effect color, or a moving rainbow. {@code offset} shifts the hue along a shape. */
    static int color(Settings s,double t,double offset) {
        if (!s.rainbow) return s.flairColor;
        float hue=(float)MathHelper.floorMod(t*.12+offset,1.0);
        return 0xff000000|MathHelper.hsvToRgb(hue,.55f,1f);
    }
    /** One at birth, zero at the end of its life. */
    static float fade(double age,double life) { return (float)Math.clamp(1-age/life,0,1); }

    static void render(MinecraftClient c,MatrixStack m,Vec3d cam,double t) {
        var s=settings;
        if (world!=c.world) { world=c.world; TRAIL.clear(); RIPPLES.clear(); grounded=true; }
        var you=c.player;
        var at=you.getLerpedPos(c.getRenderTickCounter().getTickProgress(false));
        if (s.trail) trail(m,cam,at,t,s); else TRAIL.clear();
        if (s.ripples) ripples(m,cam,at,you.isOnGround(),t,s); else RIPPLES.clear();
        // The halo would sit in front of your eyes in first person, so it waits for third person or FreeCam.
        if (s.halo && !you.isInvisible() && (!c.options.getPerspective().isFirstPerson() || FieldTools.camera.active())) {
            double y=at.y+you.getHeight()+.28+Math.sin(t*2)*.03;
            for (int i=0;i<28;i++) {
                double a=2*Math.PI*i/28+t, b=2*Math.PI*(i+1)/28+t;
                int col=Ui.alpha(color(s,t,i/28.0),230);
                WorldFx.line(m,cam,at.x+Math.cos(a)*.34,y,at.z+Math.sin(a)*.34,at.x+Math.cos(b)*.34,y,at.z+Math.sin(b)*.34,col,col,3f,WorldFx.lines);
            }
        }
        if (s.fireflies) for (int i=0;i<FIREFLIES;i++) {
            // Each one follows its own slow loop; the golden angle spreads them evenly around you.
            double a=i*2.39996+t*(.08+i%5*.02), r=1.8+i%7*.65;
            double x=at.x+Math.cos(a)*r, y=at.y+.4+i%6*.45+Math.sin(t*.9+i)*.3, z=at.z+Math.sin(a)*r;
            double size=.018+.01*Math.sin(t*3+i*1.7);
            int glow=(int)(120+110*Math.sin(t*2.2+i*2.1));
            WorldFx.cube(m,cam,new Box(x-size,y-size,z-size,x+size,y+size,z+size),
                Ui.alpha(color(s,t,i/(double)FIREFLIES),Math.clamp(glow,0,230)),WorldFx.fill);
        }
    }
    private static void trail(MatrixStack m,Vec3d cam,Vec3d at,double t,Settings s) {
        while (!TRAIL.isEmpty() && t-TRAIL.peekFirst().at()>TRAIL_LIFE) TRAIL.removeFirst();
        var last=TRAIL.peekLast();
        if (last!=null && last.pos().squaredDistanceTo(at)>64) { TRAIL.clear(); last=null; } // a teleport
        if (last==null || last.pos().squaredDistanceTo(at)>.01) TRAIL.addLast(new Point(at,t));
        while (TRAIL.size()>MAX_TRAIL) TRAIL.removeFirst();
        if (TRAIL.size()<2) return;
        var buffer=WorldFx.buffers.getBuffer(WorldFx.fill);
        var e=m.peek();
        Point a=null;
        int i=0;
        for (var b:TRAIL) {
            if (a!=null) {
                float fa=fade(t-a.at(),TRAIL_LIFE), fb=fade(t-b.at(),TRAIL_LIFE);
                int ca=Ui.alpha(color(s,t,i*.02),(int)(150*fa)), cb=Ui.alpha(color(s,t,(i+1)*.02),(int)(150*fb));
                float ax=(float)(a.pos().x-cam.x), ay=(float)(a.pos().y-cam.y), az=(float)(a.pos().z-cam.z);
                float bx=(float)(b.pos().x-cam.x), by=(float)(b.pos().y-cam.y), bz=(float)(b.pos().z-cam.z);
                buffer.vertex(e,ax,ay+.08f,az).color(ca);
                buffer.vertex(e,bx,by+.08f,bz).color(cb);
                buffer.vertex(e,bx,by+.08f+.55f*fb,bz).color(Ui.alpha(cb,0));
                buffer.vertex(e,ax,ay+.08f+.55f*fa,az).color(Ui.alpha(ca,0));
                // A flat strip along the ground too: from straight behind, the upright one is seen edge-on.
                float dx=bx-ax, dz=bz-az, len=(float)Math.hypot(dx,dz);
                if (len>.001f) {
                    float sx=-dz/len*.2f, sz=dx/len*.2f;
                    buffer.vertex(e,ax-sx*fa,ay+.06f,az-sz*fa).color(ca);
                    buffer.vertex(e,ax+sx*fa,ay+.06f,az+sz*fa).color(ca);
                    buffer.vertex(e,bx+sx*fb,by+.06f,bz+sz*fb).color(cb);
                    buffer.vertex(e,bx-sx*fb,by+.06f,bz-sz*fb).color(cb);
                }
            }
            a=b;
            i++;
        }
    }
    private static void ripples(MatrixStack m,Vec3d cam,Vec3d at,boolean ground,double t,Settings s) {
        if (!ground) fallFrom=grounded ? at.y : Math.max(fallFrom,at.y);
        else if (!grounded && fallFrom-at.y>.3) RIPPLES.addLast(new Point(at,t));
        grounded=ground;
        while (!RIPPLES.isEmpty() && t-RIPPLES.peekFirst().at()>RIPPLE_LIFE) RIPPLES.removeFirst();
        for (var p:RIPPLES) {
            float left=fade(t-p.at(),RIPPLE_LIFE);
            for (int k=0;k<2;k++) {
                double r=(1.7-k*.6)*(1-Math.pow(left,3))+.1;
                for (int i=0;i<40;i++) {
                    double a=2*Math.PI*i/40, b=2*Math.PI*(i+1)/40;
                    int col=Ui.alpha(color(s,t,i/40.0),(int)((k==0 ? 220 : 110)*left));
                    WorldFx.line(m,cam,p.pos().x+Math.cos(a)*r,p.pos().y+.04,p.pos().z+Math.sin(a)*r,
                        p.pos().x+Math.cos(b)*r,p.pos().y+.04,p.pos().z+Math.sin(b)*r,col,col,2.5f,WorldFx.lines);
                }
            }
        }
    }
}
