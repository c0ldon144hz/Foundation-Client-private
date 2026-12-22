package dev.foundation.game;

import java.util.*;
import net.minecraft.client.gui.Click;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.input.CharInput;
import net.minecraft.client.input.KeyInput;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;
import static dev.foundation.game.FieldTools.*;
import static dev.foundation.game.Ui.*;

/**
 * Live HUD editor. Every element shows with sample data; drag one to move it, pull its corner to resize it, and use
 * the inspector for opacity, radius, accent, shadow and border. Elements snap to the screen's edges and center, to
 * each other and optionally to a grid, with guide lines while they do. Layouts can be saved, loaded and reset.
 */
final class HudEditor extends Screen {
    private final Screen parent;
    private final Motion.Tweens anim=new Motion.Tweens();
    private final long opened=System.nanoTime();
    private record Hit(int x,int y,int w,int h,Runnable run) { boolean includes(double u,double v) { return u>=x && u<x+w && v>=y && v<y+h; } }
    private final List<Hit> hits=new ArrayList<>();
    private String selected=Hud.WATERMARK, dragging, resizing, hovered;
    private double grabX, grabY, startMouseX;
    private int startW, startScale;
    private int mx, my;
    /** Guide lines shown while snapping, in screen pixels. */
    private final List<int[]> guides=new ArrayList<>();
    private String layoutName="", note="";
    private boolean typing, layoutsOpen;
    private java.util.function.DoubleConsumer slider;
    private static final int SNAP=4, GRID=8;
    private static final int[] ACCENTS={0,0xffa78bfa,0xff7c5cfc,0xfff9a8d4,0xff8fd3ff,0xff67e8f9,0xff6ee7b7,0xffffc070,0xffff6b81,0xffffffff};

    HudEditor(Screen parent) { super(Text.literal("HUD Editor")); this.parent=parent; }
    @Override public boolean shouldPause() { return false; }
    @Override public void close() { client.setScreen(parent); }
    @Override public void removed() {
        try { settings.save(folder.resolve("settings.json")); } catch (Exception e) { System.err.println("[Foundation] Could not save HUD layout: "+e.getMessage()); }
    }
    @Override protected void init() { if (settings.hudPreview) Notifications.sample(); }

    @Override public void renderBackground(DrawContext g,int mouseX,int mouseY,float delta) {
        Theme.frame();
        float open=Motion.easeOutCubic(Motion.progress(opened,Motion.MENU_OPEN));
        g.fillGradient(0,0,width,height,alpha(BG,(int)(0x40*open)),alpha(BG,(int)(0x70*open)));
        if (settings.hudGrid) {
            int line=alpha(WHITE,(int)(10*open));
            for (int x=0;x<width;x+=GRID) fill(g,x,0,x+1,height,line);
            for (int y=0;y<height;y+=GRID) fill(g,0,y,width,y+1,line);
        }
        // Screen center, faint.
        int center=alpha(ACCENT,(int)(36*open));
        for (int y=0;y<height;y+=6) fill(g,width/2,y,width/2+1,y+3,center);
        for (int x=0;x<width;x+=6) fill(g,x,height/2,x+3,height/2+1,center);
    }
    @Override public void render(DrawContext g,int mouseX,int mouseY,float delta) {
        mx=mouseX; my=mouseY;
        hits.clear();
        float open=Motion.easeOutCubic(Motion.progress(opened,Motion.MENU_OPEN));
        Ui.opacity=open;
        Hud.render(client,g,width,height,settings.hudPreview,true);
        Ui.opacity=1;
        if (settings.hudPreview) Notifications.sample();
        Notifications.render(client,g,width,height);
        // Element outlines, labels and the resize handle.
        hovered=null;
        for (var id:Hud.ORDER) {
            var b=box(id);
            if (b==null) continue;
            if (mx>=b[0] && mx<b[0]+b[2] && my>=b[1] && my<b[1]+b[3] && (hovered==null || area(b)<area(box(hovered)))) hovered=id;
        }
        g.createNewRootLayer();
        for (var id:Hud.ORDER) {
            var b=box(id);
            if (b==null) continue;
            boolean sel=id.equals(selected), hov=id.equals(hovered);
            float hv=anim.to("hv"+id,sel ? 1 : hov ? .6f : 0,Motion.HOVER);
            int color=sel ? ACCENT : alpha(WHITE,(int)(60+80*hv));
            stroke(g,b[0]-2,b[1]-2,b[2]+4,b[3]+4,4,alpha(color,(int)(70+150*hv)));
            if (sel || hov) {
                String label=Hud.title(id)+(Hud.spot(id).visible ? "" : " · hidden");
                int lw=width(textRenderer,label,STRONG)+10, ly=b[1]-15<2 ? b[1]+b[3]+4 : b[1]-15;
                panel(g,b[0]-2,ly,lw,12,4,sel ? alpha(ACCENT,0xe0) : alpha(ELEVATED,0xe0));
                text(g,textRenderer,label,STRONG,b[0]+3,ly+2,sel ? on(ACCENT) : TEXT);
            }
            if (sel && !id.equals(Hud.NOTIFICATIONS)) {
                int hx=b[0]+b[2]-3, hy=b[1]+b[3]-3;
                panel(g,hx,hy,7,7,2,WHITE);
                stroke(g,hx,hy,7,7,2,ACCENT);
            }
        }
        for (var gd:guides) {
            if (gd[0]==0) fill(g,gd[1],0,gd[1]+1,height,alpha(ACCENT,0xc0));
            else fill(g,0,gd[1],width,gd[1]+1,alpha(ACCENT,0xc0));
        }
        toolbar(g);
        inspector(g);
        if (layoutsOpen) layouts(g);
    }
    private static int area(int[] b) { return b==null ? Integer.MAX_VALUE : b[2]*b[3]; }
    /** An element's box on screen. Notifications sit in a corner, so theirs comes from the corner. */
    private int[] box(String id) {
        if (id.equals(Hud.NOTIFICATIONS)) {
            var s=Hud.spot(id);
            float k=s.scale/100f;
            int w=Math.round(Notifications.WIDTH*k), h=Math.round((Notifications.HEIGHT*2+Notifications.GAP)*k), m=Math.round(Notifications.MARGIN*k);
            int c=settings.notifyCorner;
            return new int[]{c==1 || c==3 ? width-m-w : m,c>=2 ? height-m-h : m,w,h};
        }
        return Hud.bounds(id);
    }

    // ------------------------------------------------------------------ toolbar, inspector and layouts

    private int button(DrawContext g,String icon,String label,int x,int y,boolean on,Runnable run) {
        var tr=textRenderer;
        int w=(label.isEmpty() ? 0 : width(tr,label,STRONG)+6)+(icon.isEmpty() ? 6 : 18);
        boolean over=mx>=x && mx<x+w && my>=y && my<y+16;
        float hv=anim.to("b"+icon+label,over ? 1 : 0,Motion.HOVER);
        panel(g,x,y,w,16,8,on ? alpha(ACCENT,0x50) : mix(alpha(ELEVATED,0xe0),PILL_HOVER,hv));
        stroke(g,x,y,w,16,8,on ? alpha(ACCENT,0x90) : mix(BORDER,0x30ffffff,hv));
        int tx=x+6;
        if (!icon.isEmpty()) { icon(g,icon,x+6,y+4,8,on ? ACCENT_HI : mix(SUB,TEXT,hv)); tx=x+17; }
        if (!label.isEmpty()) text(g,tr,label,STRONG,tx,y+4,TEXT);
        hits.add(new Hit(x,y,w,16,run));
        return x+w+4;
    }
    private static final String[] TOOL_LABELS={"Grid","Preview","Layouts","Reset all","Done"};
    /** How wide the toolbar is drawn with labels or as icons only, with or without its title. */
    private int toolbarWidth(boolean labels,boolean title) {
        var tr=textRenderer;
        int w=title ? 26+width(tr,"HUD Editor",STRONG) : 8;
        for (String l:TOOL_LABELS) w+=(labels ? width(tr,l,STRONG)+6 : 0)+18+4;
        return w+10;
    }
    private void toolbar(DrawContext g) {
        var tr=textRenderer;
        // In the middle of the screen, which HUD layouts leave free, and beside the inspector rather than under it.
        int left=6, right=width-6;
        if (selected!=null) {
            var b=box(selected);
            if (b!=null && b[0]+b[2]/2>width/2) left=8+INSPECTOR_W+8; else right=width-8-INSPECTOR_W-8;
        }
        int room=right-left;
        boolean title=true, labels=true;
        if (toolbarWidth(true,true)>room) title=false;
        if (toolbarWidth(true,false)>room) { labels=false; title=toolbarWidth(false,true)<=room; }
        int barW=Math.min(room,Math.max(toolbarWidth(labels,title),Math.min(room,300)));
        float slide=anim.to("bar",left+(room-barW)/2f,Motion.MOVE);
        int x=Math.round(slide), y=Math.max(30,height*3/10), cx=x+barW/2;
        glass(g,x,y-4,barW,38,10);
        int at=x+6;
        if (title) {
            icon(g,"hud",x+8,y+4,8,ACCENT);
            text(g,tr,"HUD Editor",STRONG,x+20,y+4,TEXT);
            at=x+26+width(tr,"HUD Editor",STRONG);
        }
        at=button(g,"grid",labels ? "Grid" : "",at,y,settings.hudGrid,()->settings.hudGrid=!settings.hudGrid);
        at=button(g,"visuals",labels ? "Preview" : "",at,y,settings.hudPreview,()->{ settings.hudPreview=!settings.hudPreview; if (!settings.hudPreview) Notifications.clear(); });
        at=button(g,"configs",labels ? "Layouts" : "",at,y,layoutsOpen,()->layoutsOpen=!layoutsOpen);
        button(g,"reset",labels ? "Reset all" : "",at,y,false,()->{ Hud.resetAll(); note="Every element is back in place"; });
        int doneW=labels ? width(tr,"Done",STRONG)+24 : 18;
        button(g,"check",labels ? "Done" : "",x+barW-6-doneW,y,false,this::close);
        if (!note.isEmpty()) {
            String shown=fit(tr,note,barW-16,BODY);
            int nw=width(tr,shown,BODY)+16;
            panel(g,cx-nw/2,y+36,nw,13,6,alpha(ELEVATED,0xe0));
            centered(g,tr,shown,BODY,cx,y+39,SUB);
        }
        String help="DRAG TO MOVE · CORNER RESIZES · ARROWS NUDGE · SCROLL SCALES · DEL HIDES · R RESETS · G GRID";
        if (width(tr,help,MONO)>barW-12) help="DRAG · CORNER RESIZES · ARROWS · SCROLL · DEL · R · G";
        centered(g,tr,fit(tr,help,barW-12,MONO),MONO,cx,y+23,alpha(TEXT,0xb0));
    }
    private static final int INSPECTOR_W=156;
    private void inspector(DrawContext g) {
        if (selected==null) return;
        var tr=textRenderer;
        var s=Hud.spot(selected);
        var b=box(selected);
        int w=INSPECTOR_W, h=selected.equals(Hud.NOTIFICATIONS) ? 128 : 230;
        boolean leftSide=b!=null && b[0]+b[2]/2>width/2;
        float side=anim.to("side",leftSide ? 0 : 1,Motion.MOVE);
        int x=Math.round(8+(width-w-16)*side), y=Math.clamp(height/2-h/2,32,Math.max(32,height-h-16));
        glass(g,x,y,w,h,10);
        text(g,tr,Hud.title(selected),STRONG,x+10,y+9,TEXT);
        text(g,tr,"ELEMENT",MONO,x+w-10-width(tr,"ELEMENT",MONO),y+10,MUTED);
        hgrad(g,x+10,y+22,w-20,1,alpha(ACCENT,0x80),alpha(ACCENT,0));
        int ry=y+28;
        ry=toggleRow(g,"Visible",x,ry,w,s.visible,()->s.visible=!s.visible);
        ry=sliderRow(g,"Scale",s.scale+"%",x,ry,w,(s.scale-50)/150f,f->s.scale=snap5(50+(int)Math.round(f*150)));
        if (!selected.equals(Hud.NOTIFICATIONS)) {
            ry=sliderRow(g,"Opacity",s.opacity+"%",x,ry,w,(s.opacity-20)/80f,f->s.opacity=20+(int)Math.round(f*80));
            ry=sliderRow(g,"Radius",s.radius<0 ? "Theme" : s.radius+"px",x,ry,w,(s.radius+1)/15f,f->s.radius=-1+(int)Math.round(f*15));
            // Accent swatches, the first one follows the theme.
            text(g,tr,"Accent",STRONG,x+10,ry+3,SUB);
            int sx=x+10, sy=ry+14;
            for (int c:ACCENTS) {
                boolean chosen=s.accent==c;
                int fillC=c==0 ? ACCENT : c;
                panel(g,sx,sy,12,12,4,fillC);
                if (c==0) icon(g,"appearance",sx+2,sy+2,8,on(ACCENT));
                stroke(g,sx,sy,12,12,4,chosen ? WHITE : BORDER);
                if (chosen) stroke(g,sx-2,sy-2,16,16,5,alpha(ACCENT,0x90));
                hits.add(new Hit(sx,sy,12,12,()->s.accent=c));
                sx+=14;
            }
            ry+=32;
            ry=toggleRow(g,"Shadow",x,ry,w,s.shadow,()->s.shadow=!s.shadow);
            ry=toggleRow(g,"Border",x,ry,w,s.border,()->s.border=!s.border);
        } else {
            String[] corners={"Top left","Top right","Bottom left","Bottom right"};
            ry=toggleRow(g,"Corner · "+corners[settings.notifyCorner],x,ry,w,true,()->settings.notifyCorner=(settings.notifyCorner+1)%4);
        }
        button(g,"reset","Reset element",x+10,y+h-24,false,()->{ Hud.reset(selected); note=Hud.title(selected)+" reset"; });
        hits.add(new Hit(x,y,w,h,()->{}));
    }
    private static int snap5(int v) { return Math.round(v/5f)*5; }
    private int toggleRow(DrawContext g,String label,int x,int y,int w,boolean on,Runnable run) {
        boolean over=mx>=x+4 && mx<x+w-4 && my>=y && my<y+18;
        float hv=anim.to("ir"+label,over ? 1 : 0,Motion.HOVER);
        if (hv>0) panel(g,x+4,y,w-8,18,6,alpha(WHITE,(int)(12*hv)));
        text(g,textRenderer,label,STRONG,x+10,y+5,TEXT);
        toggle(g,x+w-32,y+3,anim.to("it"+label,on ? 1 : 0,Motion.TOGGLE),hv);
        hits.add(new Hit(x+4,y,w-8,18,run));
        return y+20;
    }
    private int sliderRow(DrawContext g,String label,String value,int x,int y,int w,float t,java.util.function.DoubleConsumer set) {
        var tr=textRenderer;
        text(g,tr,label,STRONG,x+10,y+2,SUB);
        right(g,tr,value,MONO,x+w-10,y+3,TEXT);
        int sx=x+10, sw=w-20;
        boolean over=mx>=sx-3 && mx<sx+sw+3 && my>=y+10 && my<y+22;
        float grab=anim.to("ig"+label,over ? 1 : 0,Motion.HOVER);
        slider(g,sx,y+14,sw,anim.to("is"+label,t,Motion.SLIDER,t),grab);
        hits.add(new Hit(sx-3,y+10,sw+6,12,()->{ slider=u->set.accept(Math.clamp((u-sx)/(double)Math.max(1,sw-1),0,1)); slider.accept(mx); }));
        return y+26;
    }
    private void layouts(DrawContext g) {
        var tr=textRenderer;
        var names=Hud.layoutNames();
        int w=180, h=54+Math.max(1,names.size())*16, x=(width-w)/2, y=30;
        g.createNewRootLayer();
        shadow(g,x,y+3,w,h,14,.75f*SHADOW);
        panel(g,x,y,w,h,8,alpha(ELEVATED,0xfa));
        stroke(g,x,y,w,h,8,BORDER);
        text(g,tr,"Saved layouts",STRONG,x+10,y+8,TEXT);
        // Name box and Save.
        panel(g,x+10,y+22,w-64,16,6,typing ? mix(PILL,BG,.4f) : PILL);
        stroke(g,x+10,y+22,w-64,16,6,typing ? ACCENT : BORDER);
        String shown=layoutName.isEmpty() && !typing ? "Layout name" : layoutName;
        text(g,tr,fit(tr,shown,w-80,STRONG),STRONG,x+16,y+26,layoutName.isEmpty() ? MUTED : TEXT);
        if (typing && System.nanoTime()/500_000_000L%2==0) { int cx=x+17+width(tr,layoutName,STRONG); fill(g,cx,y+26,cx+1,y+34,ACCENT_HI); }
        hits.add(new Hit(x+10,y+22,w-64,16,()->typing=true));
        button(g,"save","Save",x+w-50,y+22,false,this::saveLayout);
        int ry=y+44;
        if (names.isEmpty()) text(g,tr,"None yet",BODY,x+12,ry+3,MUTED);
        for (var n:names) {
            boolean over=mx>=x+4 && mx<x+w-24 && my>=ry && my<ry+15;
            if (over) panel(g,x+4,ry,w-8,15,5,alpha(WHITE,16));
            text(g,tr,fit(tr,n,w-60,STRONG),STRONG,x+12,ry+3,TEXT);
            hits.add(new Hit(x+4,ry,w-28,15,()->{ note=Hud.loadLayout(n); Notifications.post(Notifications.Kind.CONFIG_LOADED,"HUD layout",note); }));
            boolean overX=mx>=x+w-22 && mx<x+w-6 && my>=ry && my<ry+15;
            icon(g,"close",x+w-18,ry+4,7,overX ? ERROR : MUTED);
            hits.add(new Hit(x+w-22,ry,16,15,()->note=Hud.deleteLayout(n)));
            ry+=16;
        }
        hits.add(new Hit(x,y,w,h,()->{}));
    }
    private void saveLayout() {
        String n=layoutName.strip();
        if (n.isEmpty()) { note="Type a layout name first"; return; }
        note=Hud.saveLayout(n);
        if (note.startsWith("Saved")) { layoutName=""; typing=false; Notifications.post(Notifications.Kind.CONFIG_SAVED,"HUD layout",n); }
    }

    // ------------------------------------------------------------------ moving and resizing

    private void moveTo(String id,int x,int y) { moveTo(id,x,y,true); }
    /** Put an element's top left corner there. {@code snap} lines it up with edges, the center, others and the grid. */
    private void moveTo(String id,int x,int y,boolean snap) {
        guides.clear();
        var s=Hud.spot(id);
        var b=box(id);
        if (b==null) return;
        int w=b[2], h=b[3];
        if (id.equals(Hud.NOTIFICATIONS)) {
            // Notifications live in a corner: the nearest one wins.
            boolean right=x+w/2>width/2, bottom=y+h/2>height/2;
            settings.notifyCorner=(bottom ? 2 : 0)+(right ? 1 : 0);
            return;
        }
        // Snap to the screen's center and edges, to other elements, then to the grid.
        int bestX=snap ? SNAP+1 : -1, bestY=snap ? SNAP+1 : -1, toX=x, toY=y, gx=-1, gy=-1;
        int[] xs={width/2-w/2,Hud.M,width-Hud.M-w}, xg={width/2,-1,-1};
        for (int i=0;i<xs.length;i++) if (Math.abs(x-xs[i])<bestX) { bestX=Math.abs(x-xs[i]); toX=xs[i]; gx=xg[i]; }
        int[] ys={height/2-h/2,Hud.M,height-Hud.M-h}, yg={height/2,-1,-1};
        for (int i=0;i<ys.length;i++) if (Math.abs(y-ys[i])<bestY) { bestY=Math.abs(y-ys[i]); toY=ys[i]; gy=yg[i]; }
        for (var other:Hud.ORDER) {
            if (other.equals(id)) continue;
            var o=box(other);
            if (o==null) continue;
            int[][] cx={{o[0],o[0]},{o[0]+o[2]-w,o[0]+o[2]},{o[0]+o[2]+4,o[0]+o[2]+2},{o[0]-w-4,o[0]-2},{o[0]+o[2]/2-w/2,o[0]+o[2]/2}};
            for (var c:cx) if (Math.abs(x-c[0])<bestX) { bestX=Math.abs(x-c[0]); toX=c[0]; gx=c[1]; }
            int[][] cy={{o[1],o[1]},{o[1]+o[3]-h,o[1]+o[3]},{o[1]+o[3]+4,o[1]+o[3]+2},{o[1]-h-4,o[1]-2},{o[1]+o[3]/2-h/2,o[1]+o[3]/2}};
            for (var c:cy) if (Math.abs(y-c[0])<bestY) { bestY=Math.abs(y-c[0]); toY=c[0]; gy=c[1]; }
        }
        if (snap && settings.hudGrid) {
            if (bestX>SNAP) toX=Math.round(x/(float)GRID)*GRID;
            if (bestY>SNAP) toY=Math.round(y/(float)GRID)*GRID;
        }
        if (snap && bestX<=SNAP && gx>=0) guides.add(new int[]{0,gx});
        if (snap && bestY<=SNAP && gy>=0) guides.add(new int[]{1,gy});
        // Into the element's own scaled pixels, then into a fraction of the free room, which keeps it on screen.
        float k=s.scale/100f;
        int vw=Math.round(width/k), vh=Math.round(height/k);
        var size=Hud.size(id);
        float fx=(toX/k-Hud.M)/Math.max(1,vw-2*Hud.M-size[0]), fy=(toY/k-Hud.M)/Math.max(1,vh-2*Hud.M-size[1]);
        s.x=Math.clamp(fx,0f,1f); s.y=Math.clamp(fy,0f,1f);
    }
    @Override public boolean mouseClicked(Click click,boolean twice) {
        double x=click.x(), y=click.y();
        mx=(int)x; my=(int)y;
        boolean wasTyping=typing;
        typing=false;
        for (var h:hits) if (h.includes(x,y)) { h.run().run(); return true; }
        if (wasTyping) return true;
        if (layoutsOpen) { layoutsOpen=false; return true; }
        // The selected element's corner handle.
        if (selected!=null && !selected.equals(Hud.NOTIFICATIONS)) {
            var b=box(selected);
            if (b!=null && x>=b[0]+b[2]-6 && x<b[0]+b[2]+6 && y>=b[1]+b[3]-6 && y<b[1]+b[3]+6) {
                resizing=selected; startMouseX=x; startW=Math.max(1,b[2]); startScale=Hud.spot(selected).scale;
                return true;
            }
        }
        if (hovered!=null) {
            selected=hovered;
            if (click.button()==1) { Hud.spot(selected).visible=!Hud.spot(selected).visible; return true; }
            var b=box(hovered);
            dragging=hovered; grabX=x-b[0]; grabY=y-b[1];
            return true;
        }
        selected=null;
        return true;
    }
    @Override public boolean mouseDragged(Click click,double dx,double dy) {
        mx=(int)click.x(); my=(int)click.y();
        if (slider!=null) { slider.accept(click.x()); return true; }
        if (resizing!=null) {
            float f=(float)((startW+(click.x()-startMouseX))/startW);
            Hud.spot(resizing).scale=Math.clamp(snap5(Math.round(startScale*f)),50,200);
            return true;
        }
        if (dragging!=null) { moveTo(dragging,(int)Math.round(click.x()-grabX),(int)Math.round(click.y()-grabY)); return true; }
        return false;
    }
    @Override public boolean mouseReleased(Click click) {
        slider=null; dragging=null; resizing=null; guides.clear();
        return true;
    }
    @Override public boolean mouseScrolled(double x,double y,double dx,double dy) {
        if (hovered==null) return false;
        var s=Hud.spot(hovered);
        s.scale=Math.clamp(s.scale+(int)Math.signum(dy)*5,50,200);
        return true;
    }
    @Override public boolean charTyped(CharInput input) {
        if (!typing) return false;
        String next=layoutName+input.asString();
        if (next.length()<=Presets.MAX_NAME && Presets.valid("a"+input.asString()+"a")) layoutName=next;
        return true;
    }
    @Override public boolean keyPressed(KeyInput input) {
        int key=input.key();
        if (typing) {
            switch (key) {
                case GLFW.GLFW_KEY_BACKSPACE -> { if (!layoutName.isEmpty()) layoutName=layoutName.substring(0,layoutName.length()-1); }
                case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> saveLayout();
                case GLFW.GLFW_KEY_ESCAPE -> typing=false;
                default -> { }
            }
            return true;
        }
        if (selected!=null) {
            boolean shift=(input.modifiers()&GLFW.GLFW_MOD_SHIFT)!=0;
            int step=shift ? 10 : 1;
            var b=box(selected);
            switch (key) {
                case GLFW.GLFW_KEY_LEFT -> { if (b!=null) moveTo(selected,b[0]-step,b[1],false); return true; }
                case GLFW.GLFW_KEY_RIGHT -> { if (b!=null) moveTo(selected,b[0]+step,b[1],false); return true; }
                case GLFW.GLFW_KEY_UP -> { if (b!=null) moveTo(selected,b[0],b[1]-step,false); return true; }
                case GLFW.GLFW_KEY_DOWN -> { if (b!=null) moveTo(selected,b[0],b[1]+step,false); return true; }
                case GLFW.GLFW_KEY_DELETE -> { Hud.spot(selected).visible=false; note=Hud.title(selected)+" hidden · it stays here, faint"; return true; }
                case GLFW.GLFW_KEY_R -> { Hud.reset(selected); note=Hud.title(selected)+" reset"; return true; }
                default -> { }
            }
        }
        if (key==GLFW.GLFW_KEY_G) { settings.hudGrid=!settings.hudGrid; return true; }
        return super.keyPressed(input);
    }
}
