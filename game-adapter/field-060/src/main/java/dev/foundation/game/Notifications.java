package dev.foundation.game;

import java.util.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.sound.SoundEvents;
import static dev.foundation.game.FieldTools.settings;
import static dev.foundation.game.Ui.*;

/**
 * Animated notifications, stacked in a corner of the screen (bottom right by default). Each one slides and fades in,
 * shows a shrinking bar for the time it has left, and slides out; the others glide into the freed space. They draw
 * over the HUD and over Foundation's own screens.
 */
final class Notifications {
    enum Kind {
        MODULE_ON("power"), MODULE_OFF("power"), CONFIG_LOADED("load"), CONFIG_SAVED("save"),
        SUCCESS("success"), WARNING("warning"), ERROR("error"), INFO("info");
        final String icon;
        Kind(String icon) { this.icon=icon; }
        int color() {
            return switch (this) {
                case MODULE_ON -> ENABLED; case MODULE_OFF -> SUB; case CONFIG_LOADED, CONFIG_SAVED, INFO -> ACCENT;
                case SUCCESS -> GOOD; case WARNING -> WARN; case ERROR -> Ui.ERROR;
            };
        }
    }
    private static final class Note {
        final Kind kind; final String title; String text; long born; long leftAt; final int id;
        Note(Kind kind,String title,String text,int id) { this.kind=kind; this.title=title; this.text=text; this.id=id; born=System.nanoTime(); }
        boolean leaving() { return leftAt!=0; }
    }
    private static final ArrayList<Note> NOTES=new ArrayList<>();
    private static final Motion.Tweens SLOT=new Motion.Tweens();
    private static int ids;
    static final int WIDTH=184, HEIGHT=34, GAP=6, MARGIN=8;

    /** Show a notification. With notifications off it goes to the action bar, as Foundation did before. */
    static void post(Kind kind,String title,String text) {
        var c=MinecraftClient.getInstance();
        if (!c.isOnThread()) { c.execute(()->post(kind,title,text)); return; }
        if (!settings.notify) {
            if (c.player!=null) c.player.sendMessage(net.minecraft.text.Text.literal(title+(text.isEmpty() ? "" : " · "+text)),true);
            return;
        }
        long now=System.nanoTime();
        // The same thing again soon after: refresh the one on screen instead of stacking a copy.
        for (var n:NOTES) if (!n.leaving() && n.title.equals(title) && (n.kind==kind || isSwitch(n.kind) && isSwitch(kind))) {
            if (n.kind==kind && n.text.equals(text)) { n.born=now; return; }
            if (isSwitch(kind)) { n.leftAt=now; break; }
        }
        NOTES.add(new Note(kind,title,text,++ids));
        if (settings.notifySound) {
            float pitch=switch (kind) { case MODULE_OFF -> .8f; case ERROR, WARNING -> .6f; default -> 1.2f; };
            c.getSoundManager().play(PositionedSoundInstance.ui(SoundEvents.UI_BUTTON_CLICK,pitch));
        }
        if (NOTES.size()>24) NOTES.removeFirst();
    }
    private static boolean isSwitch(Kind k) { return k==Kind.MODULE_ON || k==Kind.MODULE_OFF; }
    static void info(String title,String text) { post(Kind.INFO,title,text); }
    static void clear() { NOTES.clear(); }

    /** Lifetime in nanoseconds, longer for warnings and errors. */
    private static long life(Note n) {
        long base=settings.notifyTime*1_000_000_000L;
        return n.kind==Kind.ERROR || n.kind==Kind.WARNING ? base+1_500_000_000L : base;
    }

    /** Draw them. {@code preview} shows a sample stack for the HUD editor. */
    static void render(MinecraftClient c,DrawContext g,int w,int h) {
        if (NOTES.isEmpty()) return;
        var tr=c.textRenderer;
        long now=System.nanoTime();
        int max=settings.notifyMax;
        // Too many: the oldest ones leave early.
        int staying=0;
        for (int i=NOTES.size()-1;i>=0;i--) {
            var n=NOTES.get(i);
            if (n.leaving()) continue;
            if (++staying>max || now-n.born>life(n)) n.leftAt=now;
        }
        NOTES.removeIf(n->n.leaving() && Motion.progress(n.leftAt,Motion.NOTE_OUT)>=1);
        if (NOTES.isEmpty()) return;
        int corner=settings.notifyCorner;
        boolean right=corner==1 || corner==3, bottom=corner>=2;
        var spot=settings.hud.get(Hud.NOTIFICATIONS);
        float scale=spot==null ? 1 : spot.scale/100f;
        int vw=Math.round(w/scale), vh=Math.round(h/scale);
        var m=g.getMatrices();
        m.pushMatrix();
        m.scale(scale,scale);
        float base=opacity;
        int slot=0;
        for (int i=NOTES.size()-1;i>=0;i--) {
            var n=NOTES.get(i);
            float in=Motion.easeOutCubic(Motion.progress(n.born,Motion.NOTE_IN));
            float out=n.leaving() ? Motion.easeInCubic(Motion.progress(n.leftAt,Motion.NOTE_OUT)) : 0;
            // Each stays in its slot until it leaves; the ones behind glide up as it goes.
            float wantY=slot*(HEIGHT+GAP);
            float y=SLOT.to("n"+n.id,wantY,Motion.MOVE,wantY);
            if (!n.leaving()) slot++;
            float show=in*(1-out);
            int x=right ? vw-MARGIN-WIDTH : MARGIN;
            int dx=Math.round(Motion.slide((1-in+out)*(WIDTH*.35f+12))*(right ? 1 : -1));
            int top=bottom ? Math.round(vh-MARGIN-HEIGHT-y) : Math.round(MARGIN+y);
            opacity=base*show*settings.notifyOpacity/100f;
            draw(g,tr,n,x+dx,top,now);
        }
        opacity=base;
        m.popMatrix();
    }
    private static void draw(DrawContext g,net.minecraft.client.font.TextRenderer tr,Note n,int x,int y,long now) {
        int tint=n.kind.color();
        glass(g,x,y,WIDTH,HEIGHT,Math.min(RADIUS,8),.94f,true);
        // Accent edge and icon tile.
        panel(g,x+5,y+7,2,HEIGHT-14,1,tint);
        panel(g,x+11,y+7,20,20,6,alpha(tint,0x26));
        stroke(g,x+11,y+7,20,20,6,alpha(tint,0x40));
        icon(g,n.kind.icon,x+15,y+11,12,n.kind==Kind.MODULE_OFF ? SUB : tint);
        text(g,tr,fit(tr,n.title,WIDTH-46,STRONG),STRONG,x+37,y+8,TEXT);
        text(g,tr,fit(tr,n.text,WIDTH-46,BODY),BODY,x+37,y+19,SUB);
        // Time left.
        float left=n.leaving() ? 0 : 1-Math.clamp((now-n.born)/(float)life(n),0,1);
        int bar=Math.round((WIDTH-16)*left);
        fill(g,x+8,y+HEIGHT-3,x+WIDTH-8,y+HEIGHT-2,alpha(WHITE,0x10));
        if (bar>0) fill(g,x+8,y+HEIGHT-3,x+8+bar,y+HEIGHT-2,alpha(tint,0xc0));
    }
    /** Sample notifications for the HUD editor's preview. */
    static void sample() {
        if (NOTES.stream().anyMatch(n->!n.leaving())) return;
        post(Kind.MODULE_ON,"Auto Totem","Enabled");
        post(Kind.CONFIG_SAVED,"Config saved","Preset 1");
    }
}
