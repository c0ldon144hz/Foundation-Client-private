package dev.foundation.game;

import java.util.*;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.text.Style;
import net.minecraft.text.StyleSpriteSource;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.ColorHelper;

/**
 * Foundation's drawing kit, shared by the menu, the HUD, the HUD editor and notifications. Rounded shapes are
 * nine-slice textures (nine quads each, smooth edges), icons are tinted line art, text uses the bundled Inter and
 * IBM Plex Mono fonts with cached text objects, and everything honours a global {@link #opacity} so whole screens can
 * fade. The colors are set by {@link Theme#frame()} every frame; nothing here allocates per frame once caches are warm.
 */
final class Ui {
    // ------------------------------------------------------------------ colors, eased by Theme
    static int TEXT=0xfff5f5f7, SUB=0xff93939f, MUTED=0xff5e5e68, TRACK=0xff22222b, KNOB_OFF=0xffa6a6b1, LINE=0x0fffffff,
        BORDER=0x14ffffff, CARD=0xeb131318, TILE=0xff1a1a22, PILL=0xff1a1a22, PILL_HOVER=0xff26262e, INK=0xff09090c;
    static int ACCENT=0xffa78bfa, ACCENT_HI=0xffc2affb, ACCENT_DEEP=0xff7c5cfc, BG=0xff0c0c10, PANEL=0xff131318,
        ELEVATED=0xff1a1a22, ENABLED=0xff8b5cf6, ERROR=0xffff607d;
    static final int WARN=0xffffc07a, GOOD=0xff7ee2b8, WHITE=0xffffffff;
    /** Corner radius, shadow strength (0..1), surface opacity (0..1) and frost (0..1), from the theme. */
    static int RADIUS=9;
    static float SHADOW=.6f, SURFACE=.92f, FROST=.7f;
    /** Performance mode: no shadows, glows or drifting light. Set from the settings each frame. */
    static boolean lite;

    static final Identifier BLOOM=id("bloom"), LOGO=id("logo"), GLOW=id("glow"), FADE=id("fade_h"), SHADE=id("shadow"),
        ROUND_LG=id("round_lg"), RING_LG=id("ring_lg"), ROUND_SM=id("round_sm"), RING_SM=id("ring_sm");
    static Identifier id(String name) { return Identifier.of("foundation_game","textures/gui/"+name+".png"); }
    private static final Map<String,Identifier> ICONS=new HashMap<>();
    /** A 64 px line icon from textures/gui/icons. */
    static Identifier ico(String name) { return ICONS.computeIfAbsent(name,n->Identifier.of("foundation_game","textures/gui/icons/"+n+".png")); }

    // ------------------------------------------------------------------ opacity and color

    /** Global alpha multiplier, used for fades. */
    static float opacity=1;
    static int a(int color) {
        if (opacity>=1) return color;
        return ((int)((color>>>24)*Math.max(0,opacity))<<24)|(color&0xffffff);
    }
    static int mix(int a,int b,float t) {
        if (t<=0) return a;
        if (t>=1) return b;
        return ColorHelper.getArgb(
            (int)(ColorHelper.getAlpha(a)+(ColorHelper.getAlpha(b)-ColorHelper.getAlpha(a))*t),
            (int)(ColorHelper.getRed(a)+(ColorHelper.getRed(b)-ColorHelper.getRed(a))*t),
            (int)(ColorHelper.getGreen(a)+(ColorHelper.getGreen(b)-ColorHelper.getGreen(a))*t),
            (int)(ColorHelper.getBlue(a)+(ColorHelper.getBlue(b)-ColorHelper.getBlue(a))*t));
    }
    static int alpha(int color,int alpha) { return (Math.clamp(alpha,0,255)<<24)|(color&0xffffff); }
    /** Multiply a color's own alpha. */
    static int fade(int color,float f) { return alpha(color,Math.round((color>>>24)*Math.clamp(f,0,1))); }
    /** Perceived brightness 0..1, to pick readable text on a colored fill. */
    static float luma(int c) { return (.299f*((c>>16)&255)+.587f*((c>>8)&255)+.114f*(c&255))/255f; }
    static int on(int fill) { return luma(fill)>.62f ? 0xff0b0b0f : 0xffffffff; }

    // ------------------------------------------------------------------ fonts

    static final StyleSpriteSource BODY=font("body"), STRONG=font("strong"), MONO=font("mono"), TITLE=font("title");
    private static StyleSpriteSource font(String name) { return new StyleSpriteSource.Font(Identifier.of("foundation_game",name)); }
    private static final Map<StyleSpriteSource,Map<String,Text>> TEXTS=new IdentityHashMap<>();
    private static final Map<StyleSpriteSource,Map<String,Integer>> WIDTHS=new IdentityHashMap<>();
    static Text t(String s,StyleSpriteSource f) {
        var cache=TEXTS.computeIfAbsent(f,k->new HashMap<>());
        if (cache.size()>4096) cache.clear();
        return cache.computeIfAbsent(s,k->Text.literal(k).setStyle(Style.EMPTY.withFont(f)));
    }
    static int width(TextRenderer tr,String s,StyleSpriteSource f) {
        var cache=WIDTHS.computeIfAbsent(f,k->new HashMap<>());
        if (cache.size()>4096) cache.clear();
        return cache.computeIfAbsent(s,k->tr.getWidth(t(k,f)));
    }
    static void text(DrawContext g,TextRenderer tr,String s,StyleSpriteSource f,int x,int y,int color) {
        color=a(color);
        if ((color>>>24)<8 || s.isEmpty()) return;
        g.drawText(tr,t(s,f),x,y,color,false);
    }
    static void centered(DrawContext g,TextRenderer tr,String s,StyleSpriteSource f,int cx,int y,int color) {
        text(g,tr,s,f,cx-width(tr,s,f)/2,y,color);
    }
    static void right(DrawContext g,TextRenderer tr,String s,StyleSpriteSource f,int rx,int y,int color) {
        text(g,tr,s,f,rx-width(tr,s,f),y,color);
    }
    static String fit(TextRenderer tr,String s,int max,StyleSpriteSource f) {
        if (max<=0) return "";
        if (width(tr,s,f)<=max) return s;
        int lo=0, hi=s.length();
        while (lo<hi) {
            int mid=(lo+hi+1)/2;
            if (width(tr,s.substring(0,mid)+"…",f)<=max) lo=mid; else hi=mid-1;
        }
        return lo==0 ? "" : s.substring(0,lo).stripTrailing()+"…";
    }
    /** Word-wrapped lines no wider than {@code max}. */
    static List<String> wrap(TextRenderer tr,String s,int max,StyleSpriteSource f) {
        var out=new ArrayList<String>();
        var line=new StringBuilder();
        for (var word:s.split(" ")) {
            String next=line.isEmpty() ? word : line+" "+word;
            if (width(tr,next,f)<=max || line.isEmpty()) { line.setLength(0); line.append(next); }
            else { out.add(fit(tr,line.toString(),max,f)); line.setLength(0); line.append(word); }
        }
        if (!line.isEmpty()) out.add(fit(tr,line.toString(),max,f));
        return out;
    }
    /** Big display text. The TrueType baseline sits 7 px below the given y, so the title is nudged down to top-align. */
    static void title(DrawContext g,TextRenderer tr,String s,int x,int y,int color) { text(g,tr,s,TITLE,x,y+13,color); }
    /** Text with the part matching {@code query} marked, for search results. */
    static void highlighted(DrawContext g,TextRenderer tr,String s,String query,StyleSpriteSource f,int x,int y,int color,int mark) {
        int at=query.isEmpty() ? -1 : s.toLowerCase(Locale.ROOT).indexOf(query);
        if (at<0) { text(g,tr,s,f,x,y,color); return; }
        String head=s.substring(0,at), hit=s.substring(at,Math.min(s.length(),at+query.length())), tail=s.substring(at+hit.length());
        int hx=x+width(tr,head,f), hw=width(tr,hit,f);
        panel(g,hx-1,y-2,hw+2,12,3,alpha(mark,0x55));
        text(g,tr,head,f,x,y,color);
        text(g,tr,hit,f,hx,y,mix(mark,WHITE,.35f));
        text(g,tr,tail,f,hx+hw,y,color);
    }

    // ------------------------------------------------------------------ shapes

    private static void slice(DrawContext g,Identifier tex,int size,int x,int y,int w,int h,int u,int v,int rw,int rh,int color) {
        if (w<=0 || h<=0 || rw<=0 || rh<=0) return;
        g.drawTexture(RenderPipelines.GUI_TEXTURED,tex,x,y,u,v,w,h,rw,rh,size,size,color);
    }
    private static void nine(DrawContext g,Identifier tex,int s,int c,int x,int y,int w,int h,int r,int color,boolean middle) {
        int mid=s-2*c;
        slice(g,tex,s,x,y,r,r,0,0,c,c,color);
        slice(g,tex,s,x+w-r,y,r,r,s-c,0,c,c,color);
        slice(g,tex,s,x,y+h-r,r,r,0,s-c,c,c,color);
        slice(g,tex,s,x+w-r,y+h-r,r,r,s-c,s-c,c,c,color);
        slice(g,tex,s,x+r,y,w-2*r,r,c,0,mid,c,color);
        slice(g,tex,s,x+r,y+h-r,w-2*r,r,c,s-c,mid,c,color);
        slice(g,tex,s,x,y+r,r,h-2*r,0,c,c,mid,color);
        slice(g,tex,s,x+w-r,y+r,r,h-2*r,s-c,c,c,mid,color);
        if (middle) slice(g,tex,s,x+r,y+r,w-2*r,h-2*r,c,c,mid,mid,color);
    }
    private static void rounded(DrawContext g,boolean ring,int x,int y,int w,int h,int r,int color) {
        color=a(color);
        if ((color>>>24)==0 || w<=0 || h<=0) return;
        if (r<=0) {
            if (ring) { g.fill(x,y,x+w,y+1,color); g.fill(x,y+h-1,x+w,y+h,color); g.fill(x,y+1,x+1,y+h-1,color); g.fill(x+w-1,y+1,x+w,y+h-1,color); }
            else g.fill(x,y,x+w,y+h,color);
            return;
        }
        r=Math.max(1,Math.min(r,Math.min(w,h)/2));
        boolean big=r>=7;
        var tex=ring ? (big ? RING_LG : RING_SM) : (big ? ROUND_LG : ROUND_SM);
        nine(g,tex,big ? 64 : 32,big ? 24 : 12,x,y,w,h,r,color,!ring);
    }
    static void panel(DrawContext g,int x,int y,int w,int h,int r,int color) { rounded(g,false,x,y,w,h,r,color); }
    static void stroke(DrawContext g,int x,int y,int w,int h,int r,int color) { rounded(g,true,x,y,w,h,r,color); }
    static void fill(DrawContext g,int x0,int y0,int x1,int y1,int color) {
        color=a(color);
        if ((color>>>24)!=0 && x1>x0 && y1>y0) g.fill(x0,y0,x1,y1,color);
    }
    static void vgrad(DrawContext g,int x0,int y0,int x1,int y1,int top,int bottom) {
        top=a(top); bottom=a(bottom);
        if (((top|bottom)>>>24)!=0 && x1>x0 && y1>y0) g.fillGradient(x0,y0,x1,y1,top,bottom);
    }
    /** Left-to-right gradient: the right color underneath, the left one fading out on top. */
    static void hgrad(DrawContext g,int x,int y,int w,int h,int left,int right) {
        if (w<=0 || h<=0) return;
        fill(g,x,y,x+w,y+h,right);
        left=a(left);
        if ((left>>>24)!=0) g.drawTexture(RenderPipelines.GUI_TEXTURED,FADE,x,y,0,0,w,h,64,4,64,4,left);
    }
    private static final Identifier MASK=id("mask");
    /** Paints {@code color} outside a rounded box, which rounds the corners of a picture drawn there. */
    static void mask(DrawContext g,int x,int y,int w,int h,int r,int color) {
        color=a(color);
        if ((color>>>24)==0 || r<=0) return;
        r=Math.min(r,Math.min(w,h)/2);
        nine(g,MASK,64,24,x,y,w,h,r,color,false);
    }
    /** Soft shadow reaching {@code spread} pixels past the box. */
    static void shadow(DrawContext g,int x,int y,int w,int h,int spread,float strength) {
        if (lite || strength<=.01f || spread<=0) return;
        int color=a(alpha(0,Math.round(255*Math.clamp(strength,0,1))));
        if ((color>>>24)==0) return;
        nine(g,SHADE,64,22,x-spread,y-spread,w+2*spread,h+2*spread,spread,color,true);
    }
    /**
     * Frosted glass surface: soft shadow, translucent body that lets the blurred world show through, a hairline
     * border and a faint highlight along the top edge.
     */
    static void glass(DrawContext g,int x,int y,int w,int h,int r) { glass(g,x,y,w,h,r,SURFACE,true); }
    static void glass(DrawContext g,int x,int y,int w,int h,int r,float surface,boolean border) {
        shadow(g,x,y+2,w,h,Math.min(14,4+h/6),.55f*SHADOW);
        panel(g,x,y,w,h,r,alpha(PANEL,Math.round(255*Math.clamp(surface,0,1))));
        if (!lite && h>12) vgrad(g,x+Math.max(1,r/2),y+1,x+w-Math.max(1,r/2),y+Math.min(h-1,16),0x0cffffff,0);
        if (border) stroke(g,x,y,w,h,r,BORDER);
    }
    /** Previous card style, kept for callers that want an opaque card. */
    static void card(DrawContext g,int x,int y,int w,int h,int r) { glass(g,x,y,w,h,r); }
    /** Card tinted with a custom color and an accent bar, for HUD cards. */
    static void tinted(DrawContext g,int x,int y,int w,int h,int r,int tint,int accent) {
        shadow(g,x,y+2,w,h,8,.5f*SHADOW);
        panel(g,x,y,w,h,r,alpha(tint,0xd8));
        stroke(g,x,y,w,h,r,BORDER);
        panel(g,x+3,y+6,2,h-12,1,accent);
    }
    /** Switch with an animated knob. {@code on} runs from 0 (off) to 1 (on). 22 by 12 pixels. */
    static void toggle(DrawContext g,int x,int y,float on,float hover) {
        int track=mix(mix(TRACK,PILL_HOVER,hover),ENABLED,on);
        panel(g,x,y,22,12,6,track);
        stroke(g,x,y,22,12,6,mix(mix(BORDER,0x28ffffff,hover),0x40ffffff,on));
        int k=x+1+Math.round(10*on);
        if (!lite) panel(g,k,y+2,10,10,5,0x30000000);
        panel(g,k,y+1,10,10,5,mix(KNOB_OFF,luma(ENABLED)>.7f ? BG : WHITE,on));
    }
    /** Checkbox 10 by 10, for multi-select lists. */
    static void checkbox(DrawContext g,int x,int y,float on,float hover) {
        panel(g,x,y,10,10,3,mix(mix(PILL,PILL_HOVER,hover),ENABLED,on));
        stroke(g,x,y,10,10,3,mix(mix(BORDER,0x40ffffff,hover),0x50ffffff,on));
        if (on>.05f) icon(g,ico("check"),x+1,y+1,8,alpha(on(ENABLED),Math.round(255*on)));
    }
    /**
     * Slider track with a filled part and a round handle. {@code t} is the position 0..1, {@code grab} grows the
     * handle while hovered or dragged.
     */
    static void slider(DrawContext g,int x,int y,int w,float t,float grab) {
        t=Math.clamp(t,0,1);
        panel(g,x,y,w,4,2,TRACK);
        int fillW=Math.round((w-2)*t)+2;
        if (fillW>2) { panel(g,x,y,fillW,4,2,ACCENT_DEEP); hgrad(g,x+2,y,Math.max(0,fillW-4),4,ACCENT_DEEP,ACCENT); panel(g,x+fillW-2,y,2,4,1,ACCENT); }
        int k=x+Math.round((w-1)*t);
        int size=8+Math.round(2*grab);
        if (!lite) glow(g,k,y+2,18+Math.round(8*grab),alpha(ACCENT,Math.round(70*grab)));
        if (!lite) panel(g,k-size/2,y+2-size/2+1,size,size,size/2,0x40000000);
        panel(g,k-size/2,y+2-size/2,size,size,size/2,WHITE);
        stroke(g,k-size/2,y+2-size/2,size,size,size/2,alpha(ACCENT,Math.round(120+100*grab)));
    }
    /** Pill button. */
    static void pill(DrawContext g,int x,int y,int w,int h,boolean primary,float hover,boolean enabled) {
        if (primary && enabled) {
            if (!lite) glow(g,x+w/2,y+h/2,Math.max(w,h)+12,alpha(ACCENT,Math.round(40+40*hover)));
            panel(g,x,y,w,h,h/2,mix(ACCENT_DEEP,ACCENT,.5f+.5f*hover));
            hgrad(g,x+h/2,y+1,w-h,h-2,mix(ACCENT,ACCENT_HI,hover),ACCENT_DEEP);
            stroke(g,x,y,w,h,h/2,0x40ffffff);
        } else {
            panel(g,x,y,w,h,h/2,enabled ? mix(PILL,PILL_HOVER,hover) : alpha(PILL,0x90));
            stroke(g,x,y,w,h,h/2,enabled ? mix(BORDER,0x30ffffff,hover) : BORDER);
        }
    }
    /** 32 px textures from textures/gui. */
    static void icon32(DrawContext g,Identifier texture,int x,int y,int size,int color) {
        color=a(color);
        if ((color>>>24)==0) return;
        g.drawTexture(RenderPipelines.GUI_TEXTURED,texture,x,y,0,0,size,size,32,32,32,32,color);
    }
    /** 64 px line icons from {@link #ico(String)}, and the logo. */
    static void icon(DrawContext g,Identifier texture,int x,int y,int size,int color) {
        color=a(color);
        if ((color>>>24)==0) return;
        g.drawTexture(RenderPipelines.GUI_TEXTURED,texture,x,y,0,0,size,size,64,64,64,64,color);
    }
    static void icon(DrawContext g,String name,int x,int y,int size,int color) { icon(g,ico(name),x,y,size,color); }
    /** A chevron that points down at 0 and right at -0.5 (quarter turns, so the expansion animation can turn it). */
    static void chevron(DrawContext g,int cx,int cy,int size,float turns,int color) {
        var m=g.getMatrices();
        m.pushMatrix();
        m.translate(cx,cy);
        m.rotate((float)(turns*Math.PI));
        icon(g,ico("chevron"),-size/2,-size/2,size,color);
        m.popMatrix();
    }
    static void glow(DrawContext g,int cx,int cy,int size,int color) {
        if (lite) return;
        color=a(color);
        if ((color>>>24)==0) return;
        g.drawTexture(RenderPipelines.GUI_TEXTURED,GLOW,cx-size/2,cy-size/2,0,0,size,size,64,64,64,64,color);
    }
    /** Slim scrollbar on the right edge of a list. */
    static void scrollbar(DrawContext g,int x,int y,int h,float at,float max,int visible,int total,float hover) {
        if (max<=0 || total<=0) return;
        int thumb=Math.max(14,Math.round(h*(float)visible/total));
        int ty=y+Math.round((h-thumb)*Math.clamp(at/max,0,1));
        int w=2+Math.round(hover);
        panel(g,x-w+2,ty,w,thumb,1,alpha(WHITE,Math.round(70+60*hover)));
    }
    /** Description bubble near the mouse, kept on screen. */
    static void tooltip(DrawContext g,TextRenderer tr,String s,int mx,int my,int screenW,int screenH,float show) {
        if (s==null || s.isEmpty() || show<=.01f) return;
        var lines=wrap(tr,s,170,BODY);
        int w=0;
        for (var l:lines) w=Math.max(w,width(tr,l,BODY));
        w+=16;
        int h=lines.size()*11+10;
        int x=Math.clamp(mx+10,4,Math.max(4,screenW-w-4)), y=my+14;
        if (y+h>screenH-4) y=my-h-6;
        float base=opacity;
        opacity=base*show;
        var m=g.getMatrices();
        m.pushMatrix();
        m.translate(0,Motion.slide(4*(1-show)));
        shadow(g,x,y+2,w,h,8,.6f*SHADOW);
        panel(g,x,y,w,h,6,alpha(ELEVATED,0xf4));
        stroke(g,x,y,w,h,6,BORDER);
        int ty=y+6;
        for (var l:lines) { text(g,tr,l,BODY,x+8,ty,SUB); ty+=11; }
        m.popMatrix();
        opacity=base;
    }
    /** Small spinning arc for loading states. */
    static void spinner(DrawContext g,int cx,int cy,int r,int color) {
        double t=System.nanoTime()/1e9*(Motion.reduced ? 0 : 5);
        for (int i=0;i<8;i++) {
            double a=t+i*Math.PI/4;
            int px=cx+(int)Math.round(Math.cos(a)*r), py=cy+(int)Math.round(Math.sin(a)*r);
            panel(g,px-1,py-1,3,3,1,alpha(color,40+i*27));
        }
    }
    static String two(int n) { return n<10 ? "0"+n : ""+n; }
    static float easeOut(float t) { return Motion.easeOutCubic(t); }
}
