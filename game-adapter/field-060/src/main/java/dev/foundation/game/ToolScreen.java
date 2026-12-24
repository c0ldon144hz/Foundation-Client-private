package dev.foundation.game;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.gui.Click;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.util.InputUtil;
import net.minecraft.item.*;
import net.minecraft.text.Text;
import net.minecraft.util.*;
import net.minecraft.util.math.*;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.tinyfd.TinyFileDialogs;
import static dev.foundation.game.FieldTools.*;
import static dev.foundation.game.Ui.*;

/**
 * Foundation's ClickGUI: a frosted panel per category that can be dragged, collapsed and scrolled, with module rows,
 * a settings component for every kind of value, search, filters, favorites, keyboard navigation and the AutoBuild
 * workspace. Module definitions live in {@link #categories()}; everything else here is layout, drawing and input.
 */
final class ToolScreen extends Screen {
    private static final int[] COLORS={0xffa78bfa,0xff7c5cfc,0xffe08cff,0xfff9a8d4,0xff7fb7ff,0xff67e8f9,0xff6ee7b7,0xffffc070,0xffff7a9a,
        0xfff3effb,0xff191329,0xff241a3d,0xff0f0c18};
    private static final int HEAD=36, SLIM=24, GAP=10; // the AutoBuild workspace
    private static boolean workspace, loading;
    private static int slot=1, view;
    private static String message="";
    /** The config loaded or saved last in this game. */
    private static String loaded="";

    private sealed interface Row permits Toggle, Stepper, Choice, Swatch, Action, Pills, Field, Multi, Bind {}
    private record Toggle(String name,String desc,BooleanSupplier get,Runnable flip) implements Row {}
    private record Stepper(String name,String desc,IntSupplier get,int min,int max,int step,int big,IntConsumer set) implements Row {}
    /** A value picked from a list. With {@code options} it opens a dropdown; without, a click steps through. */
    private record Choice(String name,String desc,Supplier<String> get,Runnable next,Runnable prev,List<String> options,IntConsumer pick) implements Row {
        Choice(String name,String desc,Supplier<String> get,Runnable next,Runnable prev) { this(name,desc,get,next,prev,null,null); }
    }
    private record Swatch(String name,String desc,IntSupplier get,IntConsumer set,boolean alpha) implements Row {
        Swatch(String name,String desc,IntSupplier get,IntConsumer set) { this(name,desc,get,set,false); }
    }
    private record Action(String name,String desc,String label,boolean primary,Runnable run) implements Row {}
    private record Pills(String name,String desc,List<Pill> pills) implements Row {}
    /** A text box: "preset", "waypoint", "block" or "theme". The search box in the header is "search". */
    private record Field(String name,String desc,String id) implements Row {}
    /** Several switches in one dropdown with checkboxes. */
    private record Multi(String name,String desc,List<String> options,IntPredicate on,IntConsumer flip) implements Row {}
    /** The key that switches a module on and off. */
    private record Bind(String name,String desc,String module) implements Row {}
    private record Pill(String label,boolean primary,Runnable run) {}
    private record Category(String name,Identifier icon,BooleanSupplier active,List<Row> rows) {}
    private record Hit(int x,int y,int w,int h,Runnable left,Runnable right) {
        boolean includes(double u,double v) { return u>=x && u<x+w && v>=y && v<y+h; }
    }

    private final ModelView model=new ModelView();
    private final List<Hit> hits=new ArrayList<>();
    /** Hits of an open dropdown or color picker, which come before everything else. */
    private final List<Hit> popupHits=new ArrayList<>();
    private final Motion.Tweens anim=new Motion.Tweens();
    private final long opened=System.nanoTime();
    private long switched=System.nanoTime()-1_000_000_000L, closingAt;
    private DrawContext g;
    /** Mouse and screen in the menu's own scaled pixels. */
    private int mx, my, vw, vh, clipTop, clipBottom, listMax, listScroll, sideMax;
    private float k=1, side, sideGoal;
    private Hit viewport, sideArea;
    private java.util.function.DoubleConsumer slider;
    private boolean dragging;
    private List<Category> cachedCats;
    private int catFrames;
    /** Description of the row under the mouse, shown in the footer and as a tooltip after a moment. */
    private String hint="", tipKey="", tipText="", lastTipKey="";
    private long tipSince;
    /** Config Center: the name being typed, saved presets with their summaries, and a click waiting to be confirmed. */
    private String presetName="", confirm="";
    private long confirmAt;
    private boolean typing;
    /** Which shortcut is waiting for a key, and which module. */
    private int capturing=-1;
    private String binding="";
    private String blockQuery="";
    private boolean swallowChar;
    private String typingFor="preset", wayName="", themeName="";
    private Waypoints.Point editing;
    private Map<String,String> presets;
    /** Default value of every resettable setting, by "category|row". */
    private Map<String,Object> defaults;

    private enum Filter { ALL("All"), ENABLED("Enabled"), FAVORITES("Favorites"), RECENT("Recent");
        final String title; Filter(String t) { title=t; } }
    private static Filter filter=Filter.ALL;

    ToolScreen() { super(Text.literal("Foundation Client 1.0")); }
    @Override public boolean shouldPause() { return false; }
    @Override public void removed() {
        if (shuttingAt==0) saveBeforeExit();
    }
    private void saveBeforeExit() {
        Ui.opacity=1;
        waypoints.save();
        try { settings.save(folder.resolve("settings.json")); }
        catch (Exception e) { message="Could not save settings"; }
    }
    /** Closing plays the menu's exit animation first. */
    @Override public void close() {
        if (closingAt!=0 || Motion.reduced || shuttingAt!=0) { super.close(); return; }
        closingAt=System.nanoTime();
    }
    private float since(long start) { return (System.nanoTime()-start)/1e9f; }
    private void page(boolean toWorkspace) {
        if (workspace==toWorkspace) return;
        workspace=toWorkspace;
        switched=System.nanoTime();
        message="";
    }

    private List<Row> shortcutRows(Settings s) {
        var rows=new java.util.ArrayList<Row>();
        for(int i=0;i<s.shortcuts.length;i++) {
            int index=i;
            rows.add(new Action(Shortcuts.LABELS[i],"Press a key. Escape cancels, Delete clears.",
                capturing==i ? "Press key" : Shortcuts.label(s.shortcuts[i]),capturing==i,
                ()->{ capturing=index; binding=""; cachedCats=null; }));
        }
        rows.add(new Action("Defaults","Restore Foundation shortcuts","Reset",false,()->{s.shortcuts=Shortcuts.DEFAULTS.clone(); cachedCats=null;}));
        return rows;
    }
    private List<Row> storageRows(Settings s) {
        var rows=new ArrayList<>(List.of(
            new Toggle("Storage ESP","Every container through walls",()->s.storageEsp,()->s.storageEsp=!s.storageEsp),
            new Stepper("Range","Chunks around you",()->s.storageRange,2,32,1,4,n->s.storageRange=n),
            new Toggle("Fill","See-through sides besides the outline",()->s.storageFill,()->s.storageFill=!s.storageFill),
            new Toggle("Tracers","Draw a line to each one",()->s.storageTracers,()->s.storageTracers=!s.storageTracers)));
        for (var type:StorageEsp.Type.values()) {
            int bit=1<<type.ordinal();
            rows.add(new Toggle(type.title,"Show them",()->(s.storageShow&bit)!=0,()->s.storageShow^=bit));
        }
        return List.copyOf(rows);
    }
    private List<Row> espRows(Settings s) {
        var rows=new java.util.ArrayList<Row>();
        rows.add(new Toggle("Block ESP","Outline selected blocks through walls",()->s.blockEsp,()->s.blockEsp=!s.blockEsp));
        rows.add(new Stepper("Range","Loaded blocks only, up to 512 marks",()->s.espRange,8,64,4,16,n->s.espRange=n));
        rows.add(new Swatch("Color","Outline and tracer color",()->s.espColor,n->s.espColor=n));
        rows.add(new Toggle("Ore colors","Each ore, chest and spawner in its own color",()->s.espOres,()->s.espOres=!s.espOres));
        rows.add(new Toggle("Fill","See-through sides besides the outline",()->s.espFill,()->s.espFill=!s.espFill));
        rows.add(new Toggle("Tracers","Draw a line to each result",()->s.espTracers,()->s.espTracers=!s.espTracers));
        if (s==settings && s.blockEsp && !s.espBlocks.isEmpty()) rows.add(new Choice("Found","Blocks marked right now, 512 at most",()->String.valueOf(esp.marks.size()),null,null));
        rows.add(new Field("Find block","Type a block name, then click Add","block"));
        if (!blockQuery.isBlank()) {
            String filterText=blockQuery.replace(' ','_');
            var matches=net.minecraft.registry.Registries.BLOCK.getIds().stream()
                .filter(id->(filterText.contains(":") ? id.toString() : id.getPath()).contains(filterText))
                .filter(id->!s.espBlocks.contains(id.toString()) && id.toString().length()<=40)
                .filter(id->!net.minecraft.registry.Registries.BLOCK.get(id).getDefaultState().isAir())
                .sorted(java.util.Comparator.comparingInt((Identifier id)->id.getPath().length()).thenComparing(Identifier::toString))
                .limit(6).toList();
            for(var id:matches) rows.add(new Action(id.getPath(),id.toString(),"Add",true,()->{
                if (s.espBlocks.size()>=64) {message="64 blocks selected"; return;}
                s.espBlocks.add(id.toString()); blockQuery=""; cachedCats=null;
            }));
            if (matches.isEmpty()) rows.add(new Action("No new matches","Try a different name","",false,null));
        }
        for(String id:s.espBlocks) rows.add(new Action(id.replace("minecraft:",""),id,"Remove",false,()->{s.espBlocks.remove(id); cachedCats=null;}));
        return rows;
    }

    // ---------------------------------------------------------------- frame

    @Override public void renderBackground(DrawContext context,int mouseX,int mouseY,float delta) {
        Theme.frame();
        float open=openAmount();
        if (client.world!=null && FROST>0 && !lite) applyBlur(context);
        float frost=.55f+.45f*FROST;
        context.fillGradient(0,0,width,height,alpha(BG,(int)(0xb4*open*frost)),alpha(mix(BG,ACCENT_DEEP,.08f),(int)(0xd8*open*frost)));
        if (lite) return;
        double t=Motion.reduced ? 0 : System.nanoTime()/1e9;
        int size=(int)(Math.max(width,height)*1.15);
        // Two soft lights in the theme's colors drift slowly behind the glass.
        int dx=(int)(Math.sin(t*.21)*size*.03), dy=(int)(Math.cos(t*.17)*size*.02);
        context.drawTexture(RenderPipelines.GUI_TEXTURED,BLOOM,width-size*6/10+dx,-size*45/100+dy,0,0,size,size,512,512,512,512,alpha(mix(ACCENT,WHITE,.2f),(int)(200*open)));
        context.drawTexture(RenderPipelines.GUI_TEXTURED,BLOOM,-size*55/100-dx,height-size*30/100-dy,0,0,size,size,512,512,512,512,alpha(ACCENT_DEEP,(int)(0x60*open)));
    }
    /** 0 to 1 while opening, back to 0 while closing. */
    private float openAmount() {
        float in=Motion.easeOutCubic(Motion.progress(opened,Motion.MENU_OPEN));
        if (closingAt==0) return in;
        return in*(1-Motion.easeInCubic(Motion.progress(closingAt,Motion.MENU_CLOSE)));
    }
    @Override public void render(DrawContext context,int mouseX,int mouseY,float delta) {
        g=context;
        if (shuttingAt!=0) { mx=mouseX; my=mouseY; vw=width; vh=height; shutdownFrame(); return; }
        // Fully closed: tick() hands the screen back, nothing is left to draw.
        if (closingAt!=0 && Motion.progress(closingAt,Motion.MENU_CLOSE)>=1) return;
        if (defaults==null) defaults=collectDefaults();
        k=Math.clamp(settings.palette.fontSize/100f,.8f,1.3f);
        // Never larger than fits: a big text size on a small window scales down.
        k=Math.min(k,Math.max(.8f,Math.min(width/330f,height/240f)));
        vw=Math.round(width/k); vh=Math.round(height/k);
        mx=Math.round(mouseX/k); my=Math.round(mouseY/k);
        hits.clear(); popupHits.clear(); viewport=null; sideArea=null;
        clipTop=0; clipBottom=vh; hint=""; tipKey=""; tipText="";
        focusList.clear();
        float open=openAmount(), turn=Motion.easeOutCubic(Motion.progress(switched,Motion.EXPAND+40));
        int pad=pad();
        var m=g.getMatrices();
        m.pushMatrix();
        m.scale(k,k);
        // The whole menu scales in from the middle and fades.
        float grow=Motion.reduced ? 1 : .965f+.035f*open;
        m.translate(vw/2f,vh/2f); m.scale(grow,grow); m.translate(-vw/2f,-vh/2f);
        Ui.opacity=open;
        int top=header(pad);
        Ui.opacity=open*turn;
        m.pushMatrix();
        m.translate(Motion.slide((1-turn)*(workspace ? 18 : -18)),0);
        if (workspace) workspace(pad,top); else panels(pad,top);
        m.popMatrix();
        Ui.opacity=open;
        popups();
        tooltip();
        m.popMatrix();
        Ui.opacity=1;
        if (client!=null) Notifications.render(client,g,width,height);
    }
    /** The row under the mouse asks for its description to show; it appears after a short wait. */
    private void tip(String key,String text) {
        if (!settings.hoverDescriptions || text==null || text.isEmpty()) return;
        tipKey=key; tipText=text;
    }
    private void tooltip() {
        if (!tipKey.equals(lastTipKey)) { lastTipKey=tipKey; tipSince=System.nanoTime(); }
        if (tipKey.isEmpty() || dropRow!=null || pickRow!=null || held!=null) return;
        float wait=since(tipSince)-.45f;
        if (wait<=0) return;
        g.createNewRootLayer();
        Ui.tooltip(g,textRenderer,tipText,mx,my,vw,vh,Motion.easeOutCubic(Math.min(1,wait/Motion.seconds(Motion.HOVER))));
    }

    private int header(int pad) {
        var tr=textRenderer;
        int y=pad;
        // Brand.
        glow(g,pad+7,y+8,30,alpha(ACCENT,70));
        icon(g,"logo",pad,y+1,14,ACCENT);
        text(g,tr,"Foundation Client",STRONG,pad+20,y+4,TEXT);
        int bx=pad+24+width(tr,"Foundation Client",STRONG);
        panel(g,bx,y+2,26,12,6,alpha(ACCENT,0x22));
        centered(g,tr,"1.0",MONO,bx+13,y+5,ACCENT_HI);
        if (!workspace) return tools(pad,y,bx+34);
        boolean compact=vh<330;
        y+=compact ? 24 : 30;
        if (!compact) { text(g,tr,"AUTOBUILD WORKSPACE",MONO,pad,y,MUTED); y+=13; }
        title(g,tr,"AutoBuild",pad,y,TEXT);
        {
            String label="All modules";
            int w=width(tr,label,STRONG)+28, h=18, x=vw-pad-w, py=y+3;
            float hv=anim.to("back",in(x,py,w,h) ? 1 : 0,Motion.HOVER);
            pill(g,x,py,w,h,false,hv,true);
            icon(g,"chevron",x+7,py+5,8,mix(SUB,TEXT,hv));
            text(g,tr,label,STRONG,x+18,py+5,TEXT);
            hit(x,py,w,h,()->page(false),null);
        }
        y+=24;
        String sub=planLine();
        text(g,tr,fit(tr,sub,vw-2*pad,BODY),BODY,pad,y,SUB);
        return y+(compact ? 15 : 20);
    }
    /** Search, filters, the HUD editor and layout tools. */
    private int tools(int pad,int y,int leftEdge) {
        var tr=textRenderer;
        if (cachedCats==null || ++catFrames>=12) { cachedCats=categories(); catFrames=0; }
        int x=vw-pad;
        x=tool("hud","HUD Editor",x,y,()->client.setScreen(new HudEditor(this)));
        x=tool("close","Close all",x,y,settings.menuOpen.isEmpty() && query.isEmpty() ? null : ()->{ settings.menuOpen.clear(); query=""; });
        if (!settings.menuSpots.isEmpty()) x=tool("reset","Reset layout",x,y,()->{ settings.menuSpots.clear(); message="Every category is back in place"; });
        // Filter chips: a segmented control with a sliding highlight.
        int chipsW=0;
        for (var f:Filter.values()) chipsW+=width(tr,f.title,STRONG)+14;
        boolean roomForChips=x-chipsW-8-leftEdge>=120;
        if (roomForChips) {
            int cx=x-chipsW-2, cy=y;
            x=cx-8;
            panel(g,cx-2,cy,chipsW+4,16,8,alpha(ELEVATED,0xd0));
            stroke(g,cx-2,cy,chipsW+4,16,8,BORDER);
            int at=cx, selX=cx, selW=0;
            for (var f:Filter.values()) {
                int fw=width(tr,f.title,STRONG)+14;
                if (f==filter) { selX=at; selW=fw; }
                at+=fw;
            }
            float sx=anim.to("chipX",selX,Motion.DROPDOWN,selX), sw=anim.to("chipW",selW,Motion.DROPDOWN,selW);
            panel(g,Math.round(sx),cy+2,Math.round(sw),12,6,alpha(ACCENT,0x40));
            stroke(g,Math.round(sx),cy+2,Math.round(sw),12,6,alpha(ACCENT,0x60));
            at=cx;
            for (var f:Filter.values()) {
                int fw=width(tr,f.title,STRONG)+14;
                boolean over=in(at,cy,fw,16);
                float hv=anim.to("chip"+f,over ? 1 : 0,Motion.HOVER);
                centered(g,tr,f.title,STRONG,at+fw/2,cy+4,f==filter ? TEXT : mix(SUB,TEXT,hv));
                var chosen=f;
                hit(at,cy,fw,16,()->{ filter=chosen; cachedCats=null; },null);
                if (over) tip("filter"+f,switch (f) { case ALL -> "Every module"; case ENABLED -> "Only modules that are on";
                    case FAVORITES -> "Starred modules · click the star on a module"; case RECENT -> "Modules you used last"; });
                at+=fw;
            }
        }
        // Search bar, wider while focused.
        boolean here=typing && typingFor.equals("search");
        float focus=anim.to("searchFocus",here || !query.isEmpty() ? 1 : 0,Motion.DROPDOWN);
        int room=x-leftEdge-6;
        int w=Math.min(room,Math.round(130+70*focus)), px=x-w;
        if (w>=70) {
            float hv=anim.to("searchHover",in(px,y,w,16) ? 1 : 0,Motion.HOVER);
            panel(g,px,y,w,16,8,mix(alpha(ELEVATED,0xd0),ELEVATED,focus));
            stroke(g,px,y,w,16,8,mix(mix(BORDER,0x30ffffff,hv),ACCENT,focus*.8f));
            if (focus>0) glow(g,px+w/2,y+8,w,alpha(ACCENT,Math.round(22*focus)));
            icon(g,"search",px+6,y+4,8,mix(SUB,ACCENT_HI,focus));
            String shown=query;
            while (!shown.isEmpty() && width(tr,shown,STRONG)>w-36) shown=shown.substring(1);
            text(g,tr,shown.isEmpty() && !here ? fit(tr,w>=150 ? "Search modules and settings" : "Search",w-26,STRONG) : shown,STRONG,px+18,y+4,shown.isEmpty() ? MUTED : TEXT);
            if (here && System.nanoTime()/500_000_000L%2==0) fill(g,px+19+width(tr,shown,STRONG),y+4,px+20+width(tr,shown,STRONG),y+12,ACCENT_HI);
            if (!query.isEmpty()) {
                boolean over=in(px+w-18,y,18,16);
                panel(g,px+w-15,y+3,10,10,5,over ? PILL_HOVER : 0);
                icon(g,"close",px+w-14,y+4,8,over ? TEXT : SUB);
                hit(px+w-18,y,18,16,()->{ query=""; cachedCats=null; },null);
            }
            hit(px,y,w,16,()->{ typing=true; typingFor="search"; },null);
        }
        return y+26;
    }
    /** An icon button in the header, with its label as a tooltip. */
    private int tool(String iconName,String label,int right,int y,Runnable run) {
        int w=18, x=right-w;
        boolean over=in(x,y-1,w,18);
        float hv=anim.to("tool"+label,over && run!=null ? 1 : 0,Motion.HOVER);
        panel(g,x,y,w,16,8,run==null ? alpha(ELEVATED,0x80) : mix(alpha(ELEVATED,0xd0),PILL_HOVER,hv));
        stroke(g,x,y,w,16,8,mix(BORDER,0x30ffffff,hv));
        icon(g,iconName,x+5,y+4,8,run==null ? MUTED : mix(SUB,TEXT,hv));
        if (run!=null) hit(x,y,w,16,run,null);
        if (over) tip("tool"+label,label);
        return x-5;
    }
    private static void flip(Set<String> set,String name) { if (!set.remove(name)) set.add(name); }
    private String planLine() {
        var p=builder.plan();
        if (p==null) return "Import a .litematic, .schem or .nbt file to begin.";
        return p.source().getFileName()+"  ·  "+p.size()+"  ·  "+String.format("%,d",p.cells().size())+" blocks  ·  "+
            p.packing().boxes()+(p.packing().boxes()==1 ? " box" : " boxes");
    }

    // ---------------------------------------------------------------- frame parts

    private long armedAt, shuttingAt;
    private int destructWidth() {
        return 26+Math.max(width(textRenderer,"Self Destruct",STRONG),width(textRenderer,"Confirm exit",STRONG));
    }
    /** Room at the screen edges, the same for drawing and for clicks. */
    private int pad() { return vw<520 ? 10 : 16; }
    private boolean overDestruct(double x,double y) {
        int pad=pad();
        return !workspace && x>=pad && x<pad+destructWidth() && y>=vh-pad-16 && y<vh-pad+1;
    }
    @Override public void tick() {
        if (shuttingAt!=0 && since(shuttingAt)>=.9f) super.close();
        if (closingAt!=0 && Motion.progress(closingAt,Motion.MENU_CLOSE)>=1 && client!=null && client.currentScreen==this) super.close();
    }
    private void shutdownFrame() {
        float t=Math.min(1,since(shuttingAt)/.9f);
        float pull=Math.max(0,1-2*t), burst=Math.max(0,2*t-1);
        int x=width/2,y=height/2;
        Ui.opacity=1-burst;
        glow(g,x,y,72,alpha(ERROR,(int)(220*(1-pull))));
        for (int i=0;i<52;i++) {
            double angle=i*2.39996+t*3;
            double radius=(pull*pull+burst*(2-burst))*(18+i*37%93);
            int px=x+(int)(radius*Math.cos(angle)), py=y+(int)(radius*Math.sin(angle));
            fill(g,px,py,px+2,py+2,i%3==0 ? ACCENT_HI : mix(ERROR,WHITE,.25f));
        }
        icon(g,"logo",x-9,y-9,18,WHITE);
        Ui.opacity=1;
    }
    private void footer(int pad) {
        var tr=textRenderer;
        int fy=vh-pad-12;
        boolean armed=armedAt!=0 && since(armedAt)<3;
        int edge=pad+destructWidth();
        boolean hover=overDestruct(mx,my);
        float hv=anim.to("destruct",hover ? 1 : 0,Motion.HOVER);
        int tint=armed ? ERROR : mix(ERROR,WHITE,.35f);
        panel(g,pad,fy-4,edge-pad,17,8,mix(alpha(ERROR,0x1c),alpha(ERROR,0x40),hv));
        stroke(g,pad,fy-4,edge-pad,17,8,alpha(tint,Math.round(110+120*hv)));
        icon(g,"power",pad+7,fy,8,tint);
        text(g,tr,armed ? "Confirm exit" : "Self Destruct",STRONG,pad+19,fy,tint);
        if (hover || armed) hint="Click twice to pause. Click Activate in the app to return.";
        String right;
        int color=MUTED;
        var font=MONO;
        if (!message.isEmpty()) { right=message; color=WARN; font=BODY; }
        else if (digger.busy()) { right="Auto Dig  "+digger.progressText(); color=ACCENT_HI; font=BODY; }
        else if (builder.busy()) { right="AutoBuild  "+builder.progressText(); color=ACCENT_HI; font=BODY; }
        else if (!hint.isEmpty()) { right=hint; color=SUB; font=BODY; }
        else right="CLICK TO SWITCH  ·  RIGHT-CLICK FOR SETTINGS  ·  TYPE TO SEARCH  ·  ARROWS TO MOVE";
        right=fit(tr,right,Math.max(1,vw-pad-edge-8),font);
        text(g,tr,right,font,vw-pad-width(tr,right,font),fy,color);
    }

    // ---------------------------------------------------------------- main menu: one drop-down panel per category

    /** Modules with a single on/off switch, which then sits right on their line. */
    private static final Set<String> SWITCHED=Set.of("Block ESP","Player Detector","Vanish Detector","Storage ESP","Spawner ESP","Entity ESP","Base ESP","Base Hunt","Shield Breaker","Hit Select","Target HUD","Auto Refill","TriggerBot","AimAssist","WTap","Auto Crystal","Anchor Macro","Auto Totem","Fast EXP","Base Finder","Structures","Amethyst","Waypoints",
        "Auto Eat","Auto Tool","Tool Saver","Elytra FX","Hit FX","Crystal FX","Ambience","Block Highlight","Crosshair","Zoom","Freelook","Low Health");
    /** One line about each module, for tooltips and search. */
    private static final Map<String,String> ABOUT=Map.ofEntries(
        Map.entry("Shield Breaker","Strikes raised shields with a hotbar axe"), Map.entry("Hit Select","Times hits by hurt ticks and attack charge"),
        Map.entry("Target HUD","Health, armor, range and effects of your target"), Map.entry("Auto Refill","Refills emptied hotbar stacks"),
        Map.entry("TriggerBot","Attacks visible targets in reach"), Map.entry("AimAssist","Eases your aim toward visible targets"),
        Map.entry("WTap","Interrupts forward movement after a hit"), Map.entry("Auto Crystal","Places and breaks end crystals near a target"),
        Map.entry("Anchor Macro","Charges and detonates respawn anchors"), Map.entry("Auto Totem","Keeps a totem in your offhand"),
        Map.entry("Fast EXP","Throws experience bottles quickly while held"), Map.entry("Block ESP","Outlines chosen blocks through walls"),
        Map.entry("Base Finder","Scores loaded chunks for player builds"), Map.entry("Base ESP","Highlights storage and redstone below Y 0"), Map.entry("Entity ESP","Players, mobs and items through walls"), Map.entry("Player Detector","Finds players far off, above or below"),
        Map.entry("Vanish Detector","Spectators and vanished players"), Map.entry("Storage ESP","Every container through walls"), Map.entry("Spawner ESP","Spawners and what they spawn"),
        Map.entry("Base Hunt","Explores deep tunnels and caves for bases"), Map.entry("Structures","Finds villages, chambers and other structures"),
        Map.entry("Amethyst","Finds geodes with crystal growth"), Map.entry("Waypoints","Saved places with beams, names and compass marks"),
        Map.entry("Scan Display","How finder results are shown"), Map.entry("AutoBuild","Builds imported schematics block by block"),
        Map.entry("Auto Dig","Digs out everything between two corners"), Map.entry("Path Finder","Walks to a destination you choose"),
        Map.entry("Task Queue","Runs walk, dig, build and wait steps in order"), Map.entry("Auto Eat","Eats when hungry or hurt"),
        Map.entry("Auto Tool","Takes the quickest tool when you mine"), Map.entry("Tool Saver","Stops before a tool breaks"),
        Map.entry("World Effects","Beams, sonar pulses, build bursts and the compass"), Map.entry("Flair","Wings, trail, halo, shards, ripples, footprints and fireflies"),
        Map.entry("Elytra FX","Wingtip trails, speed lines, a landing mark and a flight HUD"), Map.entry("Hit FX","Sparks, damage numbers, kill and totem effects"),
        Map.entry("Crystal FX","Color, size, spin and light of end crystals"), Map.entry("Ambience","Petals, snow, embers, aurora and a tinted sky"),
        Map.entry("Block Highlight","A colored outline that glides from block to block"), Map.entry("Crosshair","Your own crosshair, opening while a hit recharges"),
        Map.entry("Zoom","Hold a key to look closer, scroll to go further"), Map.entry("Freelook","Hold a key to look around without turning"), Map.entry("Low Health","The screen's edges pulse red when health runs low"),
        Map.entry("FreeCam","Fly the view while your body stays put"), Map.entry("Keybinds","Foundation's own shortcuts"),
        Map.entry("Menu","Reset every setting"), Map.entry("Config Center","Save and load presets"),
        Map.entry("Theme","Colors, shadows, blur, corners, text size and speed"), Map.entry("Interface","Menu size, labels, motion and performance"),
        Map.entry("Notifications","Messages in a corner of the screen"), Map.entry("HUD","On-screen elements and the HUD editor"));
    private static final Map<String,String> PANEL_ICONS=Map.of("PvP","pvp","Finders","finders","Automation","automation","Upkeep","upkeep",
        "Visuals","visuals","Configs","configs","Settings","settings","Appearance","appearance","Pinned","pinned");
    private static final int HEADER=22, LINE_H=20, SPACE=6;
    private static final Runnable NOTHING=()->{};
    /** Panels from back to front. The one touched last is on top. */
    private static final List<String> STACK=new ArrayList<>(Settings.PANELS);
    private static final class Panel {
        final String name;
        int x, y, w, h, want;
        float open, at, goal, max;
        List<Category> cats=List.of();
        List<Hit> hits=List.of();
        Panel(String name) { this.name=name; }
        boolean includes(double u,double v) { return !cats.isEmpty() && u>=x && u<x+w && v>=y && v<y+h; }
        /** Its modules' settings show without another click. */
        boolean direct() { return name.equals("Configs") || name.equals("Settings"); }
    }
    private final Map<String,Panel> panels=new LinkedHashMap<>();
    /** Pressed by its title: let go to open or close it, or move the mouse to drag it. */
    private Panel held, scrolling;
    private double grabX, grabY, pressX, pressY;
    private boolean moved;
    /** The search text, and the modules it opens because one of their settings matches. */
    private String query="";
    private final Set<String> forced=new HashSet<>();
    /** The module opened last, which its panel scrolls into view. */
    private String follow="";
    private long followAt;
    /** Keyboard navigation: module rows as drawn, and the one with focus. */
    private final List<String> focusList=new ArrayList<>();
    private String focused="";
    private boolean keyboardFocus;

    /** Open a module's settings and close the others of its category, or close it again. */
    private void unfold(String name) {
        var open=settings.menuOpen;
        settings.used(name);
        if (open.remove(name)) return;
        open.removeIf(o->!o.startsWith("panel:") && Settings.panelOf(o).equals(Settings.panelOf(name)));
        open.add(name);
        follow=name;
        followAt=System.nanoTime();
    }
    private static String nameOf(Row r) {
        return switch (r) {
            case Toggle o -> o.name(); case Stepper o -> o.name(); case Choice o -> o.name(); case Swatch o -> o.name();
            case Action o -> o.name(); case Pills o -> o.name(); case Field o -> o.name(); case Multi o -> o.name(); case Bind o -> o.name();
        };
    }
    private static String descOf(Row r) {
        return switch (r) {
            case Toggle o -> o.desc(); case Stepper o -> o.desc(); case Choice o -> o.desc(); case Swatch o -> o.desc();
            case Action o -> o.desc(); case Pills o -> o.desc(); case Field o -> o.desc(); case Multi o -> o.desc(); case Bind o -> o.desc();
        };
    }
    private static boolean matches(Row r,String q) {
        if (nameOf(r).toLowerCase(Locale.ROOT).contains(q)) return true;
        if (r instanceof Multi mu) for (var o:mu.options()) if (o.toLowerCase(Locale.ROOT).contains(q)) return true;
        return false;
    }
    private boolean passes(Category c) {
        return switch (filter) {
            case ALL -> true;
            case ENABLED -> c.active().getAsBoolean();
            case FAVORITES -> settings.menuFavorites.contains(c.name());
            case RECENT -> settings.menuRecent.contains(c.name());
        };
    }
    /** What a panel lists: its modules, or while searching only those that match by name, description or a setting. */
    private List<Category> contents(String panel) {
        var all=new ArrayList<Category>();
        for (var c:cachedCats) {
            boolean here=panel.equals("Pinned") ? settings.menuPinned.contains(c.name()) : Settings.panelOf(c.name()).equals(panel);
            if (here && passes(c)) all.add(trimmed(c));
        }
        // Favorites first, then the usual order.
        all.sort(Comparator.comparingInt(c->settings.menuFavorites.contains(c.name()) ? 0 : 1));
        if (filter==Filter.RECENT) all.sort(Comparator.comparingInt(c->settings.menuRecent.indexOf(c.name())));
        String q=query.strip().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) return all;
        var found=new ArrayList<Category>();
        for (var c:all) {
            if (c.name().toLowerCase(Locale.ROOT).contains(q) || panel.toLowerCase(Locale.ROOT).contains(q)
                || ABOUT.getOrDefault(c.name(),"").toLowerCase(Locale.ROOT).contains(q)) { found.add(c); continue; }
            var rows=c.rows().stream().filter(r->matches(r,q)).toList();
            if (rows.isEmpty()) continue;
            forced.add(c.name());
            found.add(new Category(c.name(),c.icon(),c.active(),rows));
        }
        return found;
    }
    /** Without the module's own on/off row, since that switch already sits on its line. */
    private Category trimmed(Category c) {
        if (master(c.name())==null) return c;
        var rows=new ArrayList<Row>(c.rows().subList(1,c.rows().size()));
        if (Modules.get(c.name())!=null) rows.add(new Bind("Keybind","Key that switches "+c.name()+" on and off",c.name()));
        return new Category(c.name(),c.icon(),c.active(),rows);
    }
    private float opened(Category cat) {
        boolean open=forced.contains(cat.name()) || settings.menuOpen.contains(cat.name());
        return Motion.easeInOutQuint(anim.to("cat"+cat.name(),open ? 1 : 0,Motion.EXPAND,Motion.Ease.OUT_CUBIC,0));
    }
    private int bodyHeight(Category cat,int w) {
        int h=4;
        for (var r:cat.rows()) h+=lineHeight(r,w-2);
        return h;
    }
    /** Give each what it asks for where there is room, and share out the rest evenly. */
    static int[] share(int[] want,int room,int least) {
        var out=new int[want.length];
        var left=new ArrayList<Integer>();
        for (int i=0;i<want.length;i++) left.add(i);
        left.sort(Comparator.comparingInt(i->want[i]));
        for (int k=0;k<left.size();k++) {
            int i=left.get(k);
            out[i]=Math.max(least,Math.min(want[i],room/(left.size()-k)));
            room-=out[i];
        }
        return out;
    }
    private Panel under(double x,double y) {
        for (int i=STACK.size()-1;i>=0;i--) { var p=panels.get(STACK.get(i)); if (p!=null && p.includes(x,y)) return p; }
        return null;
    }
    private void panels(int pad,int top) {
        int bottom=vh-pad-20, avail=vw-2*pad;
        int least=(settings.menuCompact ? 146 : 200)*settings.menuWidth/100, most=(settings.menuCompact ? 170 : 230)*settings.menuWidth/100;
        least=Math.min(least,avail); most=Math.max(least,most);
        boolean searching=!query.isBlank() || filter!=Filter.ALL;
        forced.clear();
        for (var name:Settings.PANELS) panels.computeIfAbsent(name,Panel::new).cats=contents(name);
        if (!STACK.containsAll(Settings.PANELS)) for (var n:Settings.PANELS) if (!STACK.contains(n)) STACK.addFirst(n);
        int slots=Settings.PANELS.size()-(settings.menuPinned.isEmpty() ? 1 : 0);
        int cols=Math.clamp((avail+SPACE)/(least+SPACE),1,slots);
        int w=Math.min(most,(avail-SPACE*(cols-1))/cols), left=(vw-cols*w-SPACE*(cols-1))/2;
        for (var p:panels.values()) {
            p.w=w;
            boolean open=searching || settings.menuOpen.contains("panel:"+p.name);
            p.open=Motion.easeOutCubic(anim.to("panel"+p.name,open ? 1 : 0,Motion.EXPAND,0));
            int body=4;
            for (var cat:p.cats) body+=p.direct() ? bodyHeight(cat,w)+(p.cats.size()>1 ? 14 : 0) : LINE_H+Math.round(bodyHeight(cat,w)*opened(cat));
            p.want=HEADER+Math.round(body*p.open);
            p.max=body;
        }
        // Panels that were never moved stand in columns, and the ones below make room. A moved one leaves its place empty.
        var all=new ArrayList<>(panels.values());
        var visible=new ArrayList<Panel>();
        for (var p:all) if (!p.cats.isEmpty()) visible.add(p); else { p.x=p.y=0; p.h=HEADER; }
        for (int c=0;c<cols;c++) {
            var column=new ArrayList<Panel>();
            for (int i=c;i<visible.size();i+=cols) column.add(visible.get(i));
            var heights=share(column.stream().mapToInt(p->settings.menuSpots.containsKey(p.name) ? HEADER : p.want).toArray(),bottom-top-SPACE*(column.size()-1),HEADER);
            int y=top;
            for (int k=0;k<heights.length;k++) {
                var p=column.get(k);
                p.x=left+c*(w+SPACE); p.y=y; p.h=heights[k];
                y+=heights[k]+SPACE;
            }
        }
        settings.menuSpots.forEach((name,at)->{
            var p=panels.get(name);
            if (p==null) return;
            p.x=Math.clamp(Math.round(at[0]/10_000f*vw),2,Math.max(2,vw-w-2));
            int y=Math.clamp(Math.round(at[1]/10_000f*vh),top,Math.max(top,bottom-HEADER));
            // Opened near the bottom, it moves up far enough to be of use.
            p.y=Math.max(top,Math.min(y,bottom-Math.min(p.want,170)));
            p.h=Math.min(p.want,bottom-p.y);
        });
        int realX=mx, realY=my;
        var above=moved ? held : under(mx,my);
        float base=Ui.opacity;
        var m=g.getMatrices();
        for (var name:STACK) {
            var p=panels.get(name);
            if (p==null || p.cats.isEmpty()) { if (p!=null) p.hits=List.of(); continue; }
            // Only the panel on top at the mouse reacts to it.
            if (p!=above || moved || dropRow!=null || pickRow!=null) mx=my=-9999;
            int from=hits.size();
            // Categories arrive one after another.
            float enter=Motion.easeOutCubic((since(opened)-Motion.seconds(Motion.STAGGER)*Settings.PANELS.indexOf(name))/Motion.seconds(Motion.MENU_OPEN));
            Ui.opacity=base*enter;
            m.pushMatrix();
            m.translate(0,Motion.slide((1-enter)*12));
            draw(p);
            m.popMatrix();
            mx=realX; my=realY;
            var mine=hits.subList(from,hits.size());
            p.hits=new ArrayList<>(mine);
            mine.clear();
        }
        Ui.opacity=base;
        clipTop=0; clipBottom=vh;
        for (int i=STACK.size()-1;i>=0;i--) {
            var p=panels.get(STACK.get(i));
            if (p==null || p.cats.isEmpty()) continue;
            hits.addAll(p.hits);
            hits.add(new Hit(p.x,p.y,p.w,p.h,NOTHING,NOTHING));
        }
        if (searching && panels.values().stream().allMatch(p->p.cats.isEmpty())) {
            String what=!query.isBlank() ? "Nothing found for \""+query.strip()+"\"" : switch (filter) {
                case ENABLED -> "No module is on"; case FAVORITES -> "No favorites yet · click the star on a module"; case RECENT -> "Nothing used yet"; default -> ""; };
            icon(g,"search",vw/2-8,top+22,16,MUTED);
            centered(g,textRenderer,what,BODY,vw/2,top+44,SUB);
        }
        footer(pad);
    }
    private void draw(Panel p) {
        var tr=textRenderer;
        int x=p.x, y=p.y, w=p.w, h=p.h, r=Math.max(4,RADIUS);
        boolean hover=in(x,y,w,HEADER), drag=held==p && moved;
        float hv=anim.to("title"+p.name,hover || drag ? 1 : 0,Motion.HOVER);
        float surface=Math.clamp(SURFACE*settings.menuOpacity/100f,.35f,1f);
        if (drag) shadow(g,x,y+4,w,h,16,.7f*SHADOW);
        glass(g,x,y,w,h,r,surface,true);
        if (drag) stroke(g,x,y,w,h,r,alpha(ACCENT,0xa0));
        if (hv>0) panel(g,x+2,y+2,w-4,HEADER-4,r-2,alpha(WHITE,(int)(12*hv)));
        // Icon tile, name, count of modules on, and the chevron.
        long on=p.cats.stream().filter(c->c.active().getAsBoolean()).count();
        panel(g,x+6,y+4,14,14,4,alpha(ACCENT,0x26));
        icon(g,PANEL_ICONS.getOrDefault(p.name,"settings"),x+9,y+7,8,mix(ACCENT_HI,WHITE,hv*.4f));
        text(g,tr,p.name,STRONG,x+25,y+7,mix(SUB,TEXT,Math.max(hv,Math.max(p.open,.6f))));
        int at=x+30+width(tr,p.name,STRONG);
        if (p.name.equals("Configs") && !loaded.isEmpty()) text(g,tr,fit(tr,loaded,x+w-24-at,MONO),MONO,at,y+8,SUB);
        else if (on>0) {
            String n=String.valueOf(on);
            int cw=Math.max(14,width(tr,n,MONO)+8);
            panel(g,at-2,y+6,cw,10,5,alpha(ENABLED,0x40));
            centered(g,tr,n,MONO,at-2+cw/2,y+8,mix(ENABLED,WHITE,.55f));
        }
        chevron(g,x+w-12,y+11,8,(p.open-1)*.5f,mix(SUB,TEXT,hv));
        if (hover) hint=p.name.equals("Pinned") ? "Your pinned modules · drag to move" : p.open>.5f ? "Click to collapse · drag to move" : "Click to expand · drag to move";
        int bodyTop=y+HEADER, room=h-HEADER;
        float full=p.max;
        p.max=Math.max(0,full-room);
        if (p.open<=.01f || room<=2) { p.at=p.goal=0; return; }
        // A hairline under the title, brighter in the middle.
        hgrad(g,x+8,bodyTop-1,(w-16)/2,1,alpha(ACCENT,0),alpha(ACCENT,Math.round(90*p.open)));
        hgrad(g,x+8+(w-16)/2,bodyTop-1,(w-16)-(w-16)/2,1,alpha(ACCENT,Math.round(90*p.open)),alpha(ACCENT,0));
        int rowAt=0;
        if (since(followAt)<.45f) for (var cat:p.cats) {
            int ch=LINE_H+(p.direct() ? 0 : Math.round(bodyHeight(cat,w)*opened(cat)));
            if (cat.name().equals(follow) && rowAt+ch>p.goal+room) p.goal=Math.min(rowAt,rowAt+ch-room+4);
            if (cat.name().equals(follow) && rowAt<p.goal) p.goal=rowAt;
            rowAt+=ch;
        }
        p.goal=Math.clamp(p.goal,0,p.max);
        p.at=anim.to("scroll"+p.name,p.goal,Motion.SCROLL,p.goal);
        if (Math.abs(p.goal-p.at)<.5f) p.at=p.goal;
        clipTop=bodyTop; clipBottom=y+h-2;
        g.enableScissor(x,clipTop,x+w,Math.max(clipTop,clipBottom));
        float base=Ui.opacity;
        Ui.opacity=base*p.open;
        int ry=bodyTop+2-Math.round(p.at);
        for (var cat:p.cats) {
            if (p.direct()) {
                if (p.cats.size()>1) { text(g,tr,cat.name().toUpperCase(Locale.ROOT),MONO,x+12,ry+4,MUTED); ry+=14; }
                rows(cat,x,ry,w); ry+=bodyHeight(cat,w);
            }
            else { float open=opened(cat); module(cat,x,ry,w,open); ry+=LINE_H+Math.round(bodyHeight(cat,w)*open); }
        }
        if (p.max>0) {
            boolean overBar=in(x+w-6,bodyTop,6,room);
            float bh=anim.to("bar"+p.name,overBar || scrolling==p ? 1 : 0,Motion.HOVER);
            scrollbar(g,x+w-3,bodyTop+1,room-4,p.at,p.max,room,Math.round(full),bh);
            var scrolled=p;
            if (overBar) hit(x+w-6,bodyTop,6,room,()->{ scrolling=scrolled; scrollTo(scrolled,my); },null);
        }
        Ui.opacity=base;
        g.disableScissor();
        clipTop=0; clipBottom=vh;
    }
    private void scrollTo(Panel p,double y) {
        int room=p.h-HEADER;
        float t=(float)Math.clamp((y-p.y-HEADER)/Math.max(1,room),0,1);
        p.goal=t*p.max;
        anim.set("scroll"+p.name,p.goal);
    }
    private void module(Category cat,int x,int y,int w,float open) {
        var tr=textRenderer;
        String name=cat.name();
        boolean visible=y+LINE_H>clipTop && y<clipBottom;
        boolean hover=visible && in(x+3,y,w-6,LINE_H) && my>=clipTop && my<clipBottom;
        if (visible) focusList.add(name);
        boolean focus=keyboardFocus && name.equals(focused);
        float hv=anim.to("line"+name,hover || focus ? 1 : 0,Motion.HOVER);
        float on=anim.to("active"+name,cat.active().getAsBoolean() ? 1 : 0,Motion.TOGGLE);
        float press=anim.to("press"+name,0,Motion.PRESS);
        if (visible) {
            var m=g.getMatrices();
            m.pushMatrix();
            if (press>0) { m.translate(x+w/2f,y+LINE_H/2f); m.scale(1-.02f*press,1-.04f*press); m.translate(-(x+w/2f),-(y+LINE_H/2f)); }
            if (open>0 || hv>0 || on>0) panel(g,x+3,y+1,w-6,LINE_H-2,6,mix(alpha(WHITE,(int)(9*open+12*hv)),alpha(ENABLED,(int)(26+14*hv)),on*.8f));
            if (focus) stroke(g,x+3,y+1,w-6,LINE_H-2,6,alpha(ACCENT,0xb0));
            // Accent mark on the left while on.
            if (on>0) panel(g,x+4,y+5+Math.round(5*(1-on)),2,Math.max(1,Math.round((LINE_H-10)*on)),1,ENABLED);
            int right=x+w-8;
            var master=master(name);
            boolean settingsAvailable=!cat.rows().isEmpty();
            // Disclosure chevron on the left: points right while closed, down while open.
            int nameX=x+12;
            if (settingsAvailable) {
                boolean overChev=hover && in(x+5,y,15,LINE_H);
                chevron(g,x+13,y+LINE_H/2,7,(open-1)*.5f,mix(MUTED,TEXT,Math.max(open,overChev ? 1 : hv*.6f)));
                hit(x+5,y,15,LINE_H,()->unfold(name),()->unfold(name));
                if (overChev) tip("chev"+name,open>.5f ? "Hide settings" : "Show settings");
                nameX=x+21;
            }
            if (master!=null) {
                right-=22;
                toggle(g,right,y+4,on,hv);
                var flip=flipper(name,master);
                hit(right-3,y,27,LINE_H,flip,()->unfold(name));
                right-=5;
            }
            boolean fav=settings.menuFavorites.contains(name), pinned=settings.menuPinned.contains(name);
            String key=settings.keybindLabels ? Modules.keyLabel(name) : "";
            if (!key.isEmpty()) {
                int kw=width(tr,key,MONO)+8;
                right-=kw;
                panel(g,right,y+5,kw,10,4,alpha(ELEVATED,0xe0));
                stroke(g,right,y+5,kw,10,4,BORDER);
                centered(g,tr,key,MONO,right+kw/2,y+7,SUB);
                right-=4;
            }
            if (fav || hover) {
                boolean overStar=hover && in(right-11,y+3,12,14);
                icon(g,fav ? "star_fill" : "star",right-10,y+6,8,fav ? WARN : overStar ? TEXT : MUTED);
                hit(right-12,y+2,13,16,()->{ flip(settings.menuFavorites,name); cachedCats=null; },null);
                if (overStar) tip("star"+name,fav ? "Remove from favorites" : "Add to favorites");
            }
            right-=13;
            if (pinned || hover) {
                boolean overPin=hover && in(right-11,y+3,12,14);
                icon(g,"pinned",right-10,y+6,8,pinned ? ACCENT_HI : overPin ? TEXT : MUTED);
                hit(right-12,y+2,13,16,()->flip(settings.menuPinned,name),null);
                if (overPin) tip("pin"+name,pinned ? "Unpin" : "Pin to a panel of its own");
            }
            right-=13;
            boolean usable=master!=null || settingsAvailable;
            int textColor=mix(mix(SUB,TEXT,Math.max(hv,open)),WHITE,on);
            String shown=fit(tr,name,right-nameX-2,STRONG);
            highlighted(g,tr,shown,query.strip().toLowerCase(Locale.ROOT),STRONG,nameX,y+6,textColor,ACCENT);
            if (hover && !in(right,y,x+w-right,LINE_H) && !in(x+5,y,15,LINE_H)) {
                hint=(master!=null ? "Click to switch · right-click for settings" : "Click for settings")+" · star to favorite";
                tip("module"+name,ABOUT.getOrDefault(name,about(name)));
            }
            Runnable left=master!=null ? flipper(name,master) : ()->unfold(name);
            if (usable) hit(x+3,y,w-6,LINE_H,()->{ anim.set("press"+name,1); left.run(); },()->unfold(name));
            m.popMatrix();
        }
        if (open<=.01f) return;
        int top=y+LINE_H, height=Math.round(bodyHeight(cat,w)*open);
        if (top>clipBottom || top+height<clipTop) return;
        int savedTop=clipTop, savedBottom=clipBottom;
        clipTop=Math.max(clipTop,top);
        clipBottom=Math.min(clipBottom,top+height);
        g.enableScissor(x,clipTop,x+w,Math.max(clipTop,clipBottom));
        panel(g,x+4,top,w-8,height-2,6,alpha(BG,0x46));
        stroke(g,x+4,top,w-8,height-2,6,alpha(WHITE,0x08));
        float base=Ui.opacity;
        Ui.opacity=base*open;
        var mt=g.getMatrices();
        mt.pushMatrix();
        mt.translate(0,Motion.slide(-6*(1-open)));
        rows(cat,x,top,w);
        mt.popMatrix();
        Ui.opacity=base;
        g.disableScissor();
        clipTop=savedTop; clipBottom=savedBottom;
    }
    /** Switching from the menu counts as using the module. */
    private Runnable flipper(String name,Runnable master) { return ()->{ master.run(); settings.used(name); cachedCats=null; }; }
    /** The module's own switch, also while a search shows only some of its settings. */
    private Runnable master(String name) {
        if (!SWITCHED.contains(name)) return null;
        for (var c:cachedCats) if (c.name().equals(name)) return c.rows().getFirst() instanceof Toggle first ? first.flip() : null;
        return null;
    }
    private String about(String name) {
        for (var c:cachedCats) if (c.name().equals(name) && c.rows().getFirst() instanceof Toggle first) return first.desc();
        return "";
    }
    /** The widest value each choice has shown. A row that once needed two lines keeps them, so it doesn't jump while clicking through. */
    private final Map<String,Integer> widest=new HashMap<>();
    private void rows(Category cat,int x,int y,int w) {
        int ry=y+1, k=0;
        for (var r:cat.rows()) {
            int rh=lineHeight(r,w-2);
            row(r,cat.name(),cat.name()+":"+(query.isBlank() ? String.valueOf(k++) : nameOf(r)),x+1,ry,w-2,rh,rh==28);
            ry+=rh;
        }
    }
    private int controlWidth(Row r,int w) {
        var tr=textRenderer;
        return switch (r) {
            case Toggle o -> 22;
            case Swatch o -> 21+width(tr,"000000",MONO);
            case Stepper o -> slides(o) ? Math.min(Math.max(80,w/2),120) : Math.max(64,width(tr,String.valueOf(o.get().getAsInt()),STRONG)+36);
            case Choice o -> {
                int widestOption=width(tr,o.get().get(),STRONG);
                if (o.options()!=null) for (var s:o.options()) widestOption=Math.max(widestOption,width(tr,s,STRONG));
                yield widest.merge(o.name()+o.desc().length(),Math.min(widestOption,w/2)+26,Math::max);
            }
            case Action o -> width(tr,o.label(),STRONG)+20;
            case Field o -> 84;
            case Pills o -> o.pills().stream().mapToInt(p->width(tr,p.label(),STRONG)+22).sum();
            case Multi o -> 70;
            case Bind o -> Math.max(52,width(tr,bindLabel(o.module()),STRONG)+20);
        };
    }
    /** A row whose name and control don't fit side by side gets its control on a second line, so nothing is cut off. */
    private int lineHeight(Row r,int w) {
        return width(textRenderer,nameOf(r),STRONG)+controlWidth(r,w)+34>w ? 34 : settings.menuCompact ? 20 : 28;
    }
    private static boolean slides(Stepper s) { return s.max()-s.min()<=1000; }
    private String bindLabel(String module) {
        if (binding.equals(module)) return "Press a key";
        String key=Modules.keyLabel(module);
        return key.isEmpty() ? "None" : key;
    }

    // ---------------------------------------------------------------- rows

    private void row(Row r,String cat,String key,int x,int y,int w,int h,boolean described) {
        if (y>clipBottom || y+h<clipTop) return;
        var tr=textRenderer;
        int firstHit=hits.size();
        boolean hover=in(x,y,w,h) && my>=clipTop && my<clipBottom;
        boolean wholeRow=r instanceof Toggle || r instanceof Swatch || (r instanceof Choice ch && ch.next()!=null) || r instanceof Multi;
        float hv=anim.to("h"+key,hover ? 1 : 0,Motion.HOVER);
        if (hv>0) panel(g,x+5,y+1,w-10,h-2,6,alpha(WHITE,(int)((wholeRow ? 12 : 6)*hv)));
        // A tall line without a description: the name above, its control below.
        boolean stacked=!described && h>30;
        int right=x+w-10, cy=stacked ? y+h-11 : y+h/2, control;
        String name=nameOf(r), desc=descOf(r);
        String q=query.strip().toLowerCase(Locale.ROOT);
        switch (r) {
            case Toggle t -> {
                control=22;
                float on=anim.to("t"+key,t.get().getAsBoolean() ? 1 : 0,Motion.TOGGLE);
                if (on>0) glow(g,right-11,cy,30,alpha(ENABLED,(int)(50*on)));
                toggle(g,right-22,cy-6,on,hv);
                hit(x,y,w,h,t.flip(),t.flip());
            }
            case Stepper s -> {
                int value=s.get().getAsInt();
                String text=String.valueOf(value);
                boolean entering=typing && typingFor.equals("num") && numKey.equals(key);
                control=controlWidth(s,w);
                int px=right-control, py=cy-8;
                if (slides(s)) {
                    int boxW=Math.max(26,width(tr,entering ? numText+"_" : text,STRONG)+10);
                    int sx=px, sw=control-boxW-6;
                    float t=(value-s.min())/(float)Math.max(1,s.max()-s.min());
                    float shown=anim.to("sl"+key,t,Motion.SLIDER,t);
                    boolean active=slider!=null && sliderKey.equals(key);
                    float grab=anim.to("grab"+key,active || in(sx-2,py,sw+4,16) ? 1 : 0,Motion.HOVER);
                    slider(g,sx,cy-2,sw,shown,grab);
                    hit(sx-4,py,sw+8,16,()->{
                        sliderKey=key;
                        slider=u->{
                            double f=Math.clamp((u-sx)/Math.max(1,sw-1),0,1);
                            int raw=s.min()+(int)Math.round(f*(s.max()-s.min())/s.step())*s.step();
                            s.set().accept(Math.clamp(raw,s.min(),s.max()));
                        };
                        slider.accept(mx);
                    },()->numberEntry(key,s));
                    valueBox(tr,px+control-boxW,py+1,boxW,14,entering ? numText : text,entering,in(px+control-boxW,py,boxW,16),key,s);
                } else {
                    // Long ranges, such as coordinates: arrows either side, the value typed in the middle.
                    int half=control/2;
                    boolean hl=in(px,py,14,16), hr=in(px+control-14,py,14,16);
                    panel(g,px,py,control,16,8,PILL);
                    stroke(g,px,py,control,16,8,BORDER);
                    float l=anim.to("l"+key,hl && value>s.min() ? 1 : 0,Motion.HOVER), rr=anim.to("r"+key,hr && value<s.max() ? 1 : 0,Motion.HOVER);
                    if (l>0) panel(g,px+1,py+1,14,14,7,alpha(WHITE,(int)(26*l)));
                    if (rr>0) panel(g,px+control-15,py+1,14,14,7,alpha(WHITE,(int)(26*rr)));
                    icon(g,"minus",px+4,py+4,8,value>s.min() ? ACCENT_HI : MUTED);
                    icon(g,"plus",px+control-12,py+4,8,value<s.max() ? ACCENT_HI : MUTED);
                    String shown=entering ? numText : text;
                    centered(g,tr,shown,STRONG,px+half,py+4,entering ? ACCENT_HI : TEXT);
                    if (entering && System.nanoTime()/500_000_000L%2==0) { int cx=px+half+width(tr,shown,STRONG)/2+1; fill(g,cx,py+4,cx+1,py+12,ACCENT_HI); }
                    hit(px,py,14,16,()->s.set().accept(Math.max(s.min(),value-amount(s))),null);
                    hit(px+control-14,py,14,16,()->s.set().accept(Math.min(s.max(),value+amount(s))),null);
                    hit(px+14,py,control-28,16,()->numberEntry(key,s),null);
                    if (in(px+14,py,control-28,16)) tip("num"+key,"Click to type a number");
                }
            }
            case Choice c -> {
                String value=c.get().get();
                boolean drop=c.options()!=null && c.pick()!=null;
                boolean isOpen=dropRow==r || (dropKey.equals(key) && dropRow!=null);
                String text=fit(tr,value,stacked ? w-50 : Math.max(w/2-26,w-58-width(tr,name,STRONG)),STRONG);
                control=width(tr,text,STRONG)+(drop ? 26 : 24);
                if (drop) control=Math.max(control,Math.min(controlWidth(c,w),w-30));
                int px=right-control, py=cy-8;
                boolean active=c.next()!=null || drop;
                float bh=anim.to("cb"+key,in(px,py,control,16) || isOpen ? 1 : 0,Motion.HOVER);
                pill(g,px,py,control,16,false,Math.max(bh,hv*.5f),active);
                if (isOpen) stroke(g,px,py,control,16,8,alpha(ACCENT,0x90));
                text(g,tr,text,STRONG,px+9,py+4,active ? TEXT : MUTED);
                if (drop) {
                    float turn=anim.to("dd"+key,isOpen ? 1 : 0,Motion.DROPDOWN);
                    chevron(g,px+control-10,cy,7,turn,mix(SUB,ACCENT_HI,turn));
                    int ax=px, ay=py+18, aw=Math.max(control,90);
                    hit(x,y,w,h,()->openDropdown(r,key,ax,ay,aw),c.prev()==null ? null : c.prev());
                } else if (c.next()!=null) {
                    icon(g,"chevron",px+control-13,py+4,8,SUB);
                    hit(x,y,w,h,c.next(),c.prev());
                }
            }
            case Swatch s -> {
                control=controlWidth(s,w);
                int color=s.get().getAsInt();
                int px=right-control, py=cy-7;
                boolean isOpen=pickRow==r || (pickKey.equals(key) && pickRow!=null);
                glow(g,px+8,cy,30,alpha(color,(int)(30+50*hv)));
                panel(g,px,py,16,14,5,0xff000000|color);
                if ((color>>>24)<0xff) { panel(g,px,py,16,14,5,alpha(WHITE,0x30)); panel(g,px,py,16,14,5,color); }
                stroke(g,px,py,16,14,5,isOpen ? ACCENT : mix(0x33ffffff,0x88ffffff,hv));
                text(g,tr,String.format("%06X",color&0xffffff),MONO,px+21,py+4,MUTED);
                int ox=px-60, oy=py+16;
                hit(x,y,w,h,()->openPicker(r,key,ox,oy),()->s.set().accept(cycle(s.get().getAsInt(),1)));
            }
            case Action a -> {
                control=width(tr,a.label(),STRONG)+20;
                int px=right-control, py=cy-8;
                float on=anim.to("a"+key,in(px,py,control,16) ? 1 : 0,Motion.HOVER);
                pill(g,px,py,control,16,a.primary(),on,a.run()!=null);
                text(g,tr,a.label(),STRONG,px+10,py+4,a.run()==null ? MUTED : a.primary() ? on(ACCENT) : TEXT);
                if (a.run()!=null) hit(px,py,control,16,a.run(),null);
            }
            case Field f -> {
                control=stacked ? w-22 : Math.min(140,Math.max(w/2,w-30-width(tr,name,STRONG)));
                int px=right-control, py=cy-8;
                boolean here=typing && typingFor.equals(f.id());
                float fo=anim.to("f"+key,here ? 1 : 0,Motion.HOVER);
                panel(g,px,py,control,16,8,mix(PILL,mix(PILL,BG,.4f),fo));
                stroke(g,px,py,control,16,8,mix(in(px,py,control,16) ? 0x30ffffff : BORDER,ACCENT,fo));
                boolean caret=here && System.nanoTime()/500_000_000L%2==0;
                String shown=switch (f.id()) { case "block" -> blockQuery; case "waypoint" -> wayName; case "theme" -> themeName; default -> presetName; };
                // Keep the end of a long name, where the typing happens, in view.
                while (!shown.isEmpty() && width(tr,shown,STRONG)>control-18) shown=shown.substring(1);
                text(g,tr,shown.isEmpty() && !here ? "Click to type" : shown,STRONG,px+8,py+4,shown.isEmpty() ? MUTED : TEXT);
                if (caret) fill(g,px+9+width(tr,shown,STRONG),py+4,px+10+width(tr,shown,STRONG),py+12,ACCENT_HI);
                hit(x,y,w,h,()->{ typing=true; typingFor=f.id(); },null);
            }
            case Pills p -> {
                int px=right;
                for (int i=p.pills().size()-1;i>=0;i--) {
                    var b=p.pills().get(i);
                    int bw=width(tr,b.label(),STRONG)+18;
                    px-=bw;
                    float on=anim.to("p"+key+i,in(px,cy-8,bw,16) ? 1 : 0,Motion.HOVER);
                    pill(g,px,cy-8,bw,16,b.primary(),on,b.run()!=null);
                    text(g,tr,b.label(),STRONG,px+9,cy-4,b.run()==null ? MUTED : b.primary() ? on(ACCENT) : TEXT);
                    if (b.run()!=null) hit(px,cy-8,bw,16,b.run(),null);
                    px-=4;
                }
                control=right-px;
            }
            case Multi mu -> {
                int count=0;
                for (int i=0;i<mu.options().size();i++) if (mu.on().test(i)) count++;
                String text=count==mu.options().size() ? "All" : count==0 ? "None" : count+" of "+mu.options().size();
                control=70;
                int px=right-control, py=cy-8;
                boolean isOpen=dropRow==r || (dropKey.equals(key) && dropRow!=null);
                pill(g,px,py,control,16,false,Math.max(hv*.5f,isOpen ? 1 : 0),true);
                if (isOpen) stroke(g,px,py,control,16,8,alpha(ACCENT,0x90));
                text(g,tr,text,STRONG,px+9,py+4,TEXT);
                float turn=anim.to("dd"+key,isOpen ? 1 : 0,Motion.DROPDOWN);
                chevron(g,px+control-10,cy,7,turn,mix(SUB,ACCENT_HI,turn));
                int ax=px-60, ay=py+18;
                hit(x,y,w,h,()->openDropdown(r,key,ax,ay,130),null);
            }
            case Bind b -> {
                String label=bindLabel(b.module());
                boolean waiting=binding.equals(b.module());
                control=Math.max(52,width(tr,label,STRONG)+20);
                int px=right-control, py=cy-8;
                float on=anim.to("b"+key,in(px,py,control,16) || waiting ? 1 : 0,Motion.HOVER);
                panel(g,px,py,control,16,6,mix(PILL,PILL_HOVER,on));
                stroke(g,px,py,control,16,6,waiting ? ACCENT : mix(BORDER,0x30ffffff,on));
                if (waiting) glow(g,px+control/2,cy,control+10,alpha(ACCENT,0x40));
                icon(g,"keyboard",px+6,py+4,8,waiting ? ACCENT_HI : SUB);
                text(g,tr,label,STRONG,px+17,py+4,waiting ? ACCENT_HI : label.equals("None") ? MUTED : TEXT);
                hit(px,py,control,16,()->{ binding=b.module(); capturing=-1; },()->{ settings.moduleKeys.remove(b.module()); binding=""; });
                if (in(px,py,control,16)) tip("bind"+key,"Click, then press a key · Delete clears · right-click clears");
            }
        }
        // Reset to default, while hovered and different.
        Object def=defaults==null ? null : defaults.get(cat+"|"+name);
        if (hover && def!=null && differs(r,def)) {
            int rx=stacked ? x+w-24 : right-control-14, ry=stacked ? y+4 : cy-5;
            boolean over=in(rx-2,ry-2,14,14);
            icon(g,"reset",rx,ry,10,over ? ACCENT_HI : MUTED);
            // Ahead of the row's own hits, so a click on the icon resets rather than toggles.
            int before=hits.size();
            hit(rx-2,ry-2,14,14,()->resetRow(r,def),null);
            if (hits.size()>before) hits.add(firstHit,hits.removeLast());
            if (over) tip("reset"+key,"Reset to default");
            control+=14;
        }
        if (hover && desc!=null && !desc.isEmpty()) { hint=desc; if (!described) tip("row"+key,desc); }
        int max=stacked ? w-24 : right-control-8-(x+12);
        boolean two=described && desc!=null && !desc.isEmpty();
        highlighted(g,tr,fit(tr,name,max,STRONG),q,STRONG,x+12,two || stacked ? y+5 : cy-4,TEXT,ACCENT);
        if (two) text(g,tr,fit(tr,desc,max,BODY),BODY,x+12,y+16,SUB);
    }
    /** A number box next to a slider; clicking it types a value. */
    private void valueBox(net.minecraft.client.font.TextRenderer tr,int x,int y,int w,int h,String text,boolean entering,boolean over,String key,Stepper s) {
        panel(g,x,y,w,h,5,entering ? mix(PILL,BG,.4f) : over ? PILL_HOVER : alpha(PILL,0xc0));
        stroke(g,x,y,w,h,5,entering ? ACCENT : BORDER);
        centered(g,tr,text,STRONG,x+w/2,y+3,entering ? ACCENT_HI : TEXT);
        if (entering && System.nanoTime()/500_000_000L%2==0) { int cx=x+w/2+width(tr,text,STRONG)/2+1; fill(g,cx,y+3,cx+1,y+11,ACCENT_HI); }
        hit(x,y-1,w,h+2,()->numberEntry(key,s),null);
        if (over) tip("num"+key,"Click to type a number · shift-drag is not needed, type it");
    }
    private String sliderKey="", numKey="", numText="";
    private Stepper numRow;
    private void numberEntry(String key,Stepper s) {
        typing=true; typingFor="num"; numKey=key; numRow=s; numText="";
    }
    private void applyNumber() {
        if (numRow==null) return;
        try {
            if (!numText.isEmpty() && !numText.equals("-")) numRow.set().accept(Math.clamp(Long.parseLong(numText),numRow.min(),numRow.max()));
        } catch (NumberFormatException ex) { message="Not a number"; }
        numRow=null; numKey=""; numText=""; typing=false; typingFor="preset";
    }
    private int amount(Stepper s) {
        var window=client.getWindow();
        boolean shift=InputUtil.isKeyPressed(window,GLFW.GLFW_KEY_LEFT_SHIFT) || InputUtil.isKeyPressed(window,GLFW.GLFW_KEY_RIGHT_SHIFT);
        return shift ? s.big() : s.step();
    }
    private static int cycle(int color,int direction) {
        int i=0;
        while (i<COLORS.length && COLORS[i]!=color) i++;
        if (i==COLORS.length) return COLORS[0];
        return COLORS[Math.floorMod(i+direction,COLORS.length)];
    }
    private static <T> T step(T[] all,T current,int direction) {
        return all[Math.floorMod(Arrays.asList(all).indexOf(current)+direction,all.length)];
    }
    /** A dropdown choice over an enum. */
    private static <E> Choice pick(String name,String desc,E[] all,Function<E,String> label,Supplier<E> get,Consumer<E> set) {
        var options=Arrays.stream(all).map(label).toList();
        return new Choice(name,desc,()->label.apply(get.get()),()->set.accept(step(all,get.get(),1)),()->set.accept(step(all,get.get(),-1)),
            options,i->set.accept(all[i]));
    }
    /** A dropdown choice over numbered modes. */
    private static Choice pick(String name,String desc,String[] labels,IntSupplier get,IntConsumer set) {
        return new Choice(name,desc,()->labels[Math.clamp(get.getAsInt(),0,labels.length-1)],()->set.accept((get.getAsInt()+1)%labels.length),
            ()->set.accept((get.getAsInt()+labels.length-1)%labels.length),List.of(labels),set);
    }

    // ---------------------------------------------------------------- defaults and resetting

    /** Build every row once more against fresh settings and keep each value, so any setting can go back to it. */
    private Map<String,Object> collectDefaults() {
        var out=new HashMap<String,Object>();
        try {
            var fresh=new Settings();
            for (var c:categories(fresh)) for (var r:c.rows()) {
                Object v=switch (r) {
                    case Toggle t -> t.get().getAsBoolean();
                    case Stepper s -> s.get().getAsInt();
                    case Swatch s -> s.get().getAsInt();
                    case Choice ch -> ch.options()!=null ? ch.get().get() : null;
                    case Multi mu -> { var on=new boolean[mu.options().size()]; for (int i=0;i<on.length;i++) on[i]=mu.on().test(i); yield on; }
                    default -> null;
                };
                if (v!=null) out.put(c.name()+"|"+nameOf(r),v);
            }
        } catch (RuntimeException ex) { System.err.println("[Foundation] Defaults unavailable: "+ex); }
        // A theme choice is personal, not a reset target.
        out.remove("Theme|Theme");
        return out;
    }
    private static boolean differs(Row r,Object def) {
        return switch (r) {
            case Toggle t -> def instanceof Boolean b && t.get().getAsBoolean()!=b;
            case Stepper s -> def instanceof Integer i && s.get().getAsInt()!=i;
            case Swatch s -> def instanceof Integer i && s.get().getAsInt()!=i;
            case Choice ch -> ch.options()!=null && def instanceof String d && !ch.get().get().equals(d) && ch.options().contains(d);
            case Multi mu -> { if (!(def instanceof boolean[] on)) yield false; for (int i=0;i<on.length && i<mu.options().size();i++) if (mu.on().test(i)!=on[i]) yield true; yield false; }
            default -> false;
        };
    }
    private void resetRow(Row r,Object def) {
        switch (r) {
            case Toggle t -> { if (def instanceof Boolean b && t.get().getAsBoolean()!=b) t.flip().run(); }
            case Stepper s -> { if (def instanceof Integer i) s.set().accept(i); }
            case Swatch s -> { if (def instanceof Integer i) s.set().accept(i); }
            case Choice ch -> { if (def instanceof String d && ch.options()!=null) { int i=ch.options().indexOf(d); if (i>=0) ch.pick().accept(i); } }
            case Multi mu -> { if (def instanceof boolean[] on) for (int i=0;i<on.length && i<mu.options().size();i++) if (mu.on().test(i)!=on[i]) mu.flip().accept(i); }
            default -> { }
        }
        cachedCats=null;
    }

    // ---------------------------------------------------------------- dropdowns and the color picker

    private Row dropRow;
    private String dropKey="";
    private int dropX, dropY, dropW;
    private long dropAt, dropClosedAt;
    private float dropScroll;
    private void openDropdown(Row r,String key,int x,int y,int w) {
        if (dropRow!=null && dropKey.equals(key)) { closeDropdown(); return; }
        dropRow=r; dropKey=key; dropX=x; dropY=y; dropW=w; dropAt=System.nanoTime(); dropScroll=0;
        pickRow=null;
    }
    private void closeDropdown() { dropRow=null; dropClosedAt=System.nanoTime(); }
    private Swatch pickRow;
    private String pickKey="";
    private int pickX, pickY;
    private long pickAt;
    private float hue, sat, val, alphaPick=1;
    /** What is being dragged in the picker: 1 the square, 2 hue, 3 alpha. */
    private int pickDrag;
    private void openPicker(Row r,String key,int x,int y) {
        if (pickRow!=null && pickKey.equals(key)) { pickRow=null; return; }
        if (!(r instanceof Swatch s)) return;
        pickRow=s; pickKey=key; pickX=x; pickY=y; pickAt=System.nanoTime(); dropRow=null;
        int c=s.get().getAsInt();
        float[] hsv=hsv(c);
        hue=hsv[0]; sat=hsv[1]; val=hsv[2]; alphaPick=(c>>>24)/255f;
        hexText=Theme.hex(c).substring(1);
    }
    private String hexText="";
    private static float[] hsv(int c) {
        float r=((c>>16)&255)/255f, gr=((c>>8)&255)/255f, b=(c&255)/255f;
        float max=Math.max(r,Math.max(gr,b)), min=Math.min(r,Math.min(gr,b)), d=max-min, h=0;
        if (d>0) {
            if (max==r) h=((gr-b)/d)%6; else if (max==gr) h=(b-r)/d+2; else h=(r-gr)/d+4;
            h/=6; if (h<0) h+=1;
        }
        return new float[]{h,max==0 ? 0 : d/max,max};
    }
    private static int rgb(float h,float s,float v) { return 0xff000000|MathHelper.hsvToRgb(Math.clamp(h,0,.9999f),Math.clamp(s,0,1),Math.clamp(v,0,1)); }
    private void applyPicked() {
        if (pickRow==null) return;
        int c=rgb(hue,sat,val);
        int a=pickRow.alpha() ? Math.round(alphaPick*255) : 255;
        pickRow.set().accept((a<<24)|(c&0xffffff));
        hexText=Theme.hex(pickRow.get().getAsInt()).substring(1);
    }
    private static final int PICK_W=136, SQ=120, SQH=62;
    private int pickHeight() { return 8+SQH+6+8+(pickRow!=null && pickRow.alpha() ? 14 : 0)+6+12+6+16+8; }
    /** Popups go above everything else and take clicks first. */
    private void popups() {
        var tr=textRenderer;
        if (dropRow!=null) {
            g.createNewRootLayer();
            float t=Motion.easeOutCubic(Motion.progress(dropAt,Motion.DROPDOWN));
            List<String> options=dropRow instanceof Choice c ? c.options() : dropRow instanceof Multi mu ? mu.options() : List.of();
            int item=14, visible=Math.min(options.size(),10);
            int fullH=visible*item+6;
            int x=Math.clamp(dropX,2,Math.max(2,vw-dropW-2)), y=dropY;
            if (y+fullH>vh-4) y=Math.max(4,dropY-22-fullH);
            int h=Math.max(6,Math.round(fullH*(Motion.reduced ? 1 : .6f+.4f*t)));
            float base=Ui.opacity;
            Ui.opacity=base*t;
            shadow(g,x,y+3,dropW,h,12,.7f*SHADOW);
            panel(g,x,y,dropW,h,7,alpha(ELEVATED,0xf8));
            stroke(g,x,y,dropW,h,7,mix(BORDER,alpha(ACCENT,0x50),.6f));
            float maxScroll=Math.max(0,options.size()*item-visible*item);
            dropScroll=Math.clamp(dropScroll,0,maxScroll);
            g.enableScissor(x,y+3,x+dropW,y+h-3);
            String current=dropRow instanceof Choice c ? c.get().get() : "";
            for (int i=0;i<options.size();i++) {
                int iy=y+3+i*item-Math.round(dropScroll);
                if (iy+item<y || iy>y+h) continue;
                boolean over=in(x+3,iy,dropW-6,item) && my>=y && my<y+h;
                float hv=anim.to("opt"+dropKey+i,over ? 1 : 0,Motion.HOVER);
                boolean selected=dropRow instanceof Choice ? options.get(i).equals(current) : ((Multi)dropRow).on().test(i);
                if (hv>0 || selected) panel(g,x+3,iy,dropW-6,item,5,selected && dropRow instanceof Choice ? alpha(ACCENT,(int)(0x30+0x20*hv)) : alpha(WHITE,(int)(16*hv)));
                if (dropRow instanceof Multi) checkbox(g,x+7,iy+2,anim.to("ck"+dropKey+i,selected ? 1 : 0,Motion.TOGGLE),hv);
                else if (selected) icon(g,"check",x+dropW-15,iy+3,8,ACCENT_HI);
                text(g,tr,fit(tr,options.get(i),dropW-30,STRONG),STRONG,x+(dropRow instanceof Multi ? 22 : 9),iy+3,selected ? TEXT : mix(SUB,TEXT,hv));
                int index=i;
                var row=dropRow;
                if (iy>=y && iy+item<=y+h+2) popupHits.add(new Hit(x+3,Math.max(iy,y),dropW-6,item,()->{
                    if (row instanceof Choice c) { c.pick().accept(index); closeDropdown(); }
                    else if (row instanceof Multi mu) mu.flip().accept(index);
                    cachedCats=null;
                },null));
            }
            g.disableScissor();
            if (maxScroll>0) scrollbar(g,x+dropW-3,y+3,h-6,dropScroll,maxScroll,visible*item,options.size()*item,0);
            popupHits.add(new Hit(x,y,dropW,h,NOTHING,NOTHING));
            Ui.opacity=base;
        }
        if (pickRow!=null) {
            g.createNewRootLayer();
            float t=Motion.easeOutCubic(Motion.progress(pickAt,Motion.DROPDOWN));
            int ph=pickHeight();
            int x=Math.clamp(pickX,2,Math.max(2,vw-PICK_W-2)), y=pickY;
            if (y+ph>vh-4) y=Math.max(4,pickY-ph-22);
            float base=Ui.opacity;
            Ui.opacity=base*t;
            var m=g.getMatrices();
            m.pushMatrix();
            m.translate(0,Motion.slide(-4*(1-t)));
            shadow(g,x,y+3,PICK_W,ph,14,.75f*SHADOW);
            panel(g,x,y,PICK_W,ph,8,alpha(ELEVATED,0xfa));
            stroke(g,x,y,PICK_W,ph,8,BORDER);
            int sx=x+8, sy=y+8;
            // Saturation left to right, brightness top to bottom.
            for (int i=0;i<SQ;i+=2) vgrad(g,sx+i,sy,sx+i+2,sy+SQH,rgb(hue,i/(float)(SQ-1),1),0xff000000);
            stroke(g,sx-1,sy-1,SQ+2,SQH+2,2,BORDER);
            int kx=sx+Math.round(sat*(SQ-1)), ky=sy+Math.round((1-val)*(SQH-1));
            stroke(g,kx-3,ky-3,7,7,3,WHITE);
            stroke(g,kx-4,ky-4,9,9,4,0x80000000);
            popupHits.add(new Hit(sx,sy,SQ,SQH,()->{ pickDrag=1; pickAt(mx,my); },null));
            int hy=sy+SQH+6;
            for (int i=0;i<SQ;i+=2) fill(g,sx+i,hy,sx+i+2,hy+8,rgb(i/(float)(SQ-1),1,1));
            int hx=sx+Math.round(hue*(SQ-1));
            panel(g,hx-2,hy-1,4,10,2,WHITE);
            stroke(g,hx-2,hy-1,4,10,2,0x80000000);
            popupHits.add(new Hit(sx,hy-2,SQ,12,()->{ pickDrag=2; pickAt(mx,my); },null));
            int ay=hy+14;
            if (pickRow.alpha()) {
                for (int i=0;i<SQ;i+=4) fill(g,sx+i,ay,sx+i+4,ay+8,(i/4)%2==0 ? 0xff3a3a3a : 0xff5a5a5a);
                hgrad(g,sx,ay,SQ,8,alpha(rgb(hue,sat,val),0),alpha(rgb(hue,sat,val),0xff));
                int axp=sx+Math.round(alphaPick*(SQ-1));
                panel(g,axp-2,ay-1,4,10,2,WHITE);
                popupHits.add(new Hit(sx,ay-2,SQ,12,()->{ pickDrag=3; pickAt(mx,my); },null));
                ay+=14;
            }
            // Theme and preset colors.
            int px=sx;
            int[] quick={ACCENT,ACCENT_DEEP,ENABLED,0xff7fb7ff,0xff6ee7b7,0xffffc070,0xffff7a9a,0xfff9a8d4,0xffffffff};
            for (int qc:quick) {
                boolean over=in(px,ay,11,11);
                panel(g,px,ay,11,11,3,qc);
                stroke(g,px,ay,11,11,3,over ? WHITE : BORDER);
                popupHits.add(new Hit(px,ay,11,11,()->{ float[] v=hsv(qc); hue=v[0]; sat=v[1]; val=v[2]; applyPicked(); },null));
                px+=13;
            }
            int ty=ay+18;
            boolean here=typing && typingFor.equals("hex");
            panel(g,sx,ty,SQ-30,16,6,here ? mix(PILL,BG,.4f) : PILL);
            stroke(g,sx,ty,SQ-30,16,6,here ? ACCENT : BORDER);
            text(g,tr,"#",MONO,sx+6,ty+5,MUTED);
            text(g,tr,hexText,STRONG,sx+13,ty+4,TEXT);
            if (here && System.nanoTime()/500_000_000L%2==0) { int cx=sx+14+width(tr,hexText,STRONG); fill(g,cx,ty+4,cx+1,ty+12,ACCENT_HI); }
            popupHits.add(new Hit(sx,ty,SQ-30,16,()->{ typing=true; typingFor="hex"; hexText=""; },null));
            int now=pickRow.get().getAsInt();
            panel(g,sx+SQ-26,ty,26,16,6,0xff000000|now);
            stroke(g,sx+SQ-26,ty,26,16,6,BORDER);
            popupHits.add(new Hit(x,y,PICK_W,ph,NOTHING,NOTHING));
            m.popMatrix();
            Ui.opacity=base;
        }
    }
    private void pickAt(double x,double y) {
        if (pickRow==null) return;
        int px=Math.clamp(pickX,2,Math.max(2,vw-PICK_W-2)), py=pickY;
        if (py+pickHeight()>vh-4) py=Math.max(4,pickY-pickHeight()-22);
        int sx=px+8, sy=py+8;
        switch (pickDrag) {
            case 1 -> { sat=(float)Math.clamp((x-sx)/(SQ-1),0,1); val=1-(float)Math.clamp((y-sy)/(SQH-1),0,1); }
            case 2 -> hue=(float)Math.clamp((x-sx)/(SQ-1),0,.9999);
            case 3 -> alphaPick=(float)Math.clamp((x-sx)/(SQ-1),0,1);
            default -> { return; }
        }
        applyPicked();
    }

    // ---------------------------------------------------------------- module definitions

    private List<Row> anchorRows(Settings s) {
        var rows=new ArrayList<Row>(List.of(
            new Toggle("Anchor Macro","Explosions can hurt you and terrain",()->s.anchorMacro,()->s.anchorMacro=!s.anchorMacro),
            new Toggle("Single click","Keep aiming at the anchor until detonation",()->s.anchorClickRmb,()->s.anchorClickRmb=!s.anchorClickRmb),
            new Stepper("Explode slot","1–9 or 0 for original slot",()->s.explodeSlot,0,9,1,3,n->s.explodeSlot=n),
            new Stepper("Reach","Blocks, limited by game reach",()->s.anchorReach,1,6,1,2,n->s.anchorReach=n),
            new Toggle("Swing","Animate hits and interactions",()->s.anchorSwing,()->s.anchorSwing=!s.anchorSwing),
            new Toggle("Safe Anchor","Require cover between you and the blast. Keep obsidian in hotbar",()->s.safeAnchor,()->s.safeAnchor=!s.safeAnchor),
            new Stepper("Switch delay","Extra ticks after selecting a slot. Zero is fastest",()->s.anchorSwitchDelay,0,5,1,1,n->s.anchorSwitchDelay=n),
            new Toggle("Instant hit","Use as soon as charge is confirmed",()->s.anchorInstant,()->s.anchorInstant=!s.anchorInstant)));
        // Only relevant with Instant hit off.
        if (!s.anchorInstant) rows.add(new Stepper("Hit delay","Base ticks with Instant hit off",()->s.anchorDelay,0,20,1,5,n->s.anchorDelay=n));
        rows.addAll(List.of(
            new Stepper("Random delay","Extra ticks per action, including instant",()->s.anchorJitter,0,10,1,3,n->s.anchorJitter=n),
            new Toggle("Anti-fireball","Only deflect under crosshair",()->s.anchorDeflect,()->s.anchorDeflect=!s.anchorDeflect),
            new Stepper("Max self damage","Estimated HP loss limit, not guaranteed",()->s.anchorMax,0,71,1,5,n->s.anchorMax=n),
            new Toggle("Prediction HUD","Estimated damage and activity counts",()->s.anchorHud,()->s.anchorHud=!s.anchorHud),
            new Swatch("Accent","Anchor prediction card",()->s.anchorTint,n->s.anchorTint=n)));
        return rows;
    }

    /** The Path Finder's rows with its elytra options added before Show route. The details only show while it's on. */
    private static List<Row> elytraRows(Settings s,List<Row> rows) {
        var all=new ArrayList<>(rows.subList(0,rows.size()-1));
        all.add(new Toggle("Elytra","Fly far trips with a worn or carried elytra and rockets",()->s.navElytra,()->s.navElytra=!s.navElytra));
        if (s.navElytra) {
            all.add(new Stepper("Fly from","Trips at least this many blocks long",()->s.navElytraFrom,64,5000,16,100,n->s.navElytraFrom=n));
            all.add(new Stepper("Cruise height","Blocks above the highest ground ahead",()->s.navElytraHeight,12,128,4,16,n->s.navElytraHeight=n));
            all.add(new Toggle("Swap chestplate","Put a carried elytra on to fly, and the chestplate back after",()->s.navElytraSwap,()->s.navElytraSwap=!s.navElytraSwap));
        }
        all.add(rows.getLast());
        return all;
    }
    private List<Row> digRows(Settings s) {
        var run=new ArrayList<Pill>();
        boolean paused=digger.phase()==AutoDig.Phase.PAUSED;
        if (digger.busy()) run.add(new Pill("Stop",false,()->digger.cancel("Stopped")));
        if (digger.running()) run.add(new Pill("Pause",false,()->digger.pause("Paused")));
        else run.add(new Pill(paused ? "Resume" : "Start",true,()->{ digger.start(client); if (digger.running()) close(); else message=digger.status(); }));
        return List.of(
            new Pills("Auto Dig",digger.status()+(digger.busy() ? " · "+digger.progressText() : " · "+Shortcuts.label(settings.shortcuts[4])),run),
            new Pills("Corner 1",s.digASet ? s.digAX+", "+s.digAY+", "+s.digAZ : "Look at a block, or stand at it · "+Shortcuts.label(settings.shortcuts[5]),corner(true)),
            new Pills("Corner 2",s.digBSet ? s.digBX+", "+s.digBY+", "+s.digBZ : "The corner diagonally across · "+Shortcuts.label(settings.shortcuts[5]),corner(false)),
            new Choice("Area","Everything from corner to corner, both included",()->s.digASet && s.digBSet ? AutoDig.size(s) : "Not set",null,null),
            new Toggle("Keep containers","Leaves chests, furnaces, doors and tables",()->s.digKeep,()->s.digKeep=!s.digKeep),
            new Toggle("Stop when full","Pause when no inventory slot is free",()->s.digStopFull,()->s.digStopFull=!s.digStopFull),
            new Stepper("Stop when hurt","After a hit at this health or less · 20 is any hit",()->s.workHealth,2,20,1,4,n->s.workHealth=n),
            new Toggle("Show area","Draw the area in the world",()->s.digShow,()->s.digShow=!s.digShow));
    }
    /** Corner pills: the block looked at, the block stood on, or coordinates from the clipboard. */
    private List<Pill> corner(boolean first) {
        return List.of(new Pill("Aim",false,()->corner(looked(client),first)),
            new Pill("Feet",false,()->corner(client.player==null ? null : client.player.getBlockPos().down(),first)),
            new Pill("Paste",false,()->{
                var p=Navigator.parse(client.keyboard.getClipboard());
                if (p==null || p.getY()==RouteSearch.ANY_Y) message="Copy coordinates such as 100 64 -200 first"; else corner(p,first);
            }));
    }
    private void corner(BlockPos p,boolean first) {
        digger.cancel("Ready");
        message=settings.digCorner(p,first);
        var wrong=settings.digASet && settings.digBSet ? AutoDig.problem(settings) : null;
        if (wrong!=null) message=wrong;
    }
    private List<Row> crystalRows(Settings s) {
        var rows=new ArrayList<Row>(List.of(
            new Toggle("Auto Crystal","Requires crystal in main hand",()->s.autoCrystal,()->s.autoCrystal=!s.autoCrystal),
            new Toggle("Hold RMB","Hold right mouse to place and break",()->s.crystalHoldRmb,()->s.crystalHoldRmb=!s.crystalHoldRmb),
            pick("Mode","Classic, separation bias or restore slot",Settings.CrystalMode.values(),m->switch (m) {
                case CLASSIC -> "Classic"; case ANBS -> "ANBS+"; case SILENT -> "Silent"; },()->s.crystalMode,m->s.crystalMode=m),
            new Toggle("Auto Place","Visible obsidian and bedrock",()->s.autoPlace,()->s.autoPlace=!s.autoPlace),
            new Toggle("Auto Hit","Attack reachable crystals",()->s.autoHit,()->s.autoHit=!s.autoHit),
            new Toggle("Double Tap","Faster second placement",()->s.doubleTap,()->s.doubleTap=!s.doubleTap),
            new Toggle("Players","Exclude allies and creative players",()->s.targetPlayers,()->s.targetPlayers=!s.targetPlayers),
            new Toggle("Hostiles","Include hostile mobs",()->s.targetHostiles,()->s.targetHostiles=!s.targetHostiles),
            new Stepper("Range","Target search in blocks",()->s.combatRange,2,10,1,2,n->s.combatRange=n),
            new Stepper("Place delay","Minimum ticks",()->s.placeDelay,1,40,1,5,n->s.placeDelay=n),
            new Stepper("Hit delay","Ticks after spotting each crystal",()->s.hitDelay,1,40,1,5,n->s.hitDelay=n),
            new Stepper("Random delay","Extra ticks from 0 to this value",()->s.jitter,0,20,1,5,n->s.jitter=n),
            new Toggle("Damage sync","Wait for hurt ticks to expire",()->s.syncDamage,()->s.syncDamage=!s.syncDamage)));
        // Head bob only applies in Silent mode, the kill pause only with Pause on kill.
        if (s.crystalMode==Settings.CrystalMode.SILENT) rows.add(new Toggle("Silent head bob","Camera movement in Silent mode",()->s.headBob,()->s.headBob=!s.headBob));
        rows.add(new Toggle("Pause on kill","Pause when the target dies",()->s.pauseKill,()->s.pauseKill=!s.pauseKill));
        if (s.pauseKill) rows.add(new Stepper("Kill pause","Ticks before a new target",()->s.killDelay,1,200,1,20,n->s.killDelay=n));
        rows.add(new Toggle("Stats HUD","Placements, hits and pairs",()->s.crystalHud,()->s.crystalHud=!s.crystalHud));
        rows.add(new Swatch("Accent","Crystal status card",()->s.attackTint,n->s.attackTint=n));
        return rows;
    }
    private List<Row> totemRows(Settings s) {
        var rows=new ArrayList<Row>(List.of(
            new Toggle("Auto Totem","Enable automatic or hover-only refill",()->s.autoTotem,()->s.autoTotem=!s.autoTotem),
            pick("Mode","Silent keeps the current slot",Settings.TotemMode.values(),m->m==Settings.TotemMode.CLASSIC ? "Classic" : "Silent",()->s.totemMode,m->s.totemMode=m),
            new Stepper("Health","HP threshold • pops override it",()->s.totemHealth,1,40,1,5,n->s.totemHealth=n),
            new Stepper("Delay","Ticks before equipping",()->s.totemDelay,0,40,1,5,n->s.totemDelay=n),
            new Toggle("Hotbar first","Prefer slots 1–9",()->s.hotbarFirst,()->s.hotbarFirst=!s.hotbarFirst),
            new Toggle("Hover Totem","Hover only: no automatic refill, even after a pop",()->s.hoverTotem,()->s.hoverTotem=!s.hoverTotem)));
        if (s.hoverTotem) rows.add(new Stepper("Totem slot","Hotbar destination for the next hovered totem",()->s.hoverSlot,1,9,1,1,n->s.hoverSlot=n));
        rows.addAll(List.of(
            new Toggle("Alerts","Pop and refill notifications",()->s.alerts,()->s.alerts=!s.alerts),
            new Toggle("Stats HUD","Uses, refills and stock",()->s.totemHud,()->s.totemHud=!s.totemHud),
            new Swatch("Accent","Totem status card",()->s.totemTint,n->s.totemTint=n)));
        return rows;
    }

    private static String destination(Settings s) {
        return !s.navSet ? "None yet" : s.navX+", "+(s.navY==RouteSearch.ANY_Y ? "any height" : s.navY)+", "+s.navZ;
    }
    private void destination(BlockPos to,String problem) {
        if (to==null) { message=problem; return; }
        var s=settings;
        navigator.stop("Ready");
        s.navX=to.getX(); s.navY=to.getY(); s.navZ=to.getZ();
        s.navSet=true;
        message="Destination "+destination(s);
    }
    /** The place on top of, or in front of, the block being looked at, or null. */
    private BlockPos aimed() {
        return client.player!=null && client.player.raycast(160,1f,false) instanceof net.minecraft.util.hit.BlockHitResult hit &&
            hit.getType()==net.minecraft.util.hit.HitResult.Type.BLOCK ? hit.getBlockPos().offset(hit.getSide()) : null;
    }

    // ---------------------------------------------------------------- Task Queue

    /** Where the next walk step leads: a waypoint, or null for where the player stands. And how long a wait step takes. */
    private static Waypoints.Point walkPoint;
    private static int waitFor=10;
    private List<Row> queueRows(Settings s) {
        var rows=new ArrayList<Row>();
        var steps=queue.steps();
        var run=new ArrayList<Pill>();
        Runnable stop=()->{ queue.stop("Stopped"); message=""; };
        switch (queue.state()) {
            case RUNNING -> { run.add(new Pill("Pause",false,()->queue.pause("Paused"))); run.add(new Pill("Stop",false,stop)); }
            case PAUSED -> { run.add(new Pill("Go",true,this::startQueue)); run.add(new Pill("Skip",false,()->queue.skip(s.queueRepeat))); run.add(new Pill("Stop",false,stop)); }
            default -> {
                if (!steps.isEmpty()) run.add(new Pill("Clear",false,()->{ queue.clear(); message="Queue emptied"; }));
                run.add(new Pill("Start",true,steps.isEmpty() ? null : this::startQueue));
            }
        }
        rows.add(new Pills("Queue",queue.status()+(queue.rounds()>0 ? " · round "+(queue.rounds()+1) : ""),run));
        if (walkPoint!=null && !waypoints.points().contains(walkPoint)) walkPoint=null;
        rows.add(new Choice("Walk to","Waypoint for the next walk step, or where you stand now",()->walkPoint==null ? "Here" : walkPoint.name,()->nextPoint(1),()->nextPoint(-1)));
        rows.add(new Stepper("Wait","Seconds for the next wait step",()->waitFor,5,3600,5,60,n->waitFor=n));
        rows.add(new Pills("Add step","Walk to the place above, or dig the area set in Auto Dig",List.of(new Pill("Walk",false,this::addWalk),new Pill("Dig",false,this::addDig))));
        rows.add(new Pills("","Build the imported schematic, or wait as long as set above",List.of(new Pill("Build",false,this::addBuild),
            new Pill("Wait",false,()->addStep(new TaskQueue.Step(TaskQueue.Kind.WAIT,"Wait "+waitFor+" s","",null,null,waitFor))))));
        rows.add(new Toggle("Repeat","Start over after the last step, until you stop it",()->s.queueRepeat,()->s.queueRepeat=!s.queueRepeat));
        for (int i=0;i<steps.size();i++) {
            int k=i;
            var t=steps.get(i);
            boolean now=queue.fixed(i);
            String about=switch (t.kind()) {
                case WALK -> t.a().toShortString()+" · "+Waypoints.title(t.dim());
                case DIG -> t.a().toShortString()+" to "+t.b().toShortString()+" · "+Waypoints.title(t.dim());
                case BUILD -> "The schematic in the AutoBuild workspace, at its place";
                case WAIT -> "Stand still for a while";
            };
            rows.add(new Pills((now ? "Now: " : (i+1)+". ")+t.label(),about,List.of(
                new Pill("Up",false,i==0 || now || queue.fixed(i-1) ? null : ()->queue.up(k)),
                new Pill("×",false,now ? null : ()->queue.remove(k)))));
        }
        return rows;
    }
    private void startQueue() {
        queue.start();
        if (queue.running()) close(); else message=queue.status();
    }
    private void addStep(TaskQueue.Step step) { message=queue.add(step); }
    private void nextPoint(int direction) {
        if (client.player==null) return;
        String dim=Waypoints.dimension(client);
        var all=new ArrayList<Waypoints.Point>();
        all.add(null);
        for (var p:waypoints.sorted(client.player.getBlockPos(),dim)) if (p.dim.equals(dim)) all.add(p);
        if (all.size()==1) message="No waypoints here yet · press N to save one";
        walkPoint=all.get(Math.floorMod(all.indexOf(walkPoint)+direction,all.size()));
    }
    private void addWalk() {
        if (client.player==null) { message="Join a world first"; return; }
        var at=walkPoint==null ? client.player.getBlockPos() : walkPoint.pos();
        addStep(new TaskQueue.Step(TaskQueue.Kind.WALK,walkPoint==null ? "Walk to "+at.getX()+" "+at.getY()+" "+at.getZ() : "Walk to "+walkPoint.name,Waypoints.dimension(client),at,null,0));
    }
    private void addDig() {
        var s=settings;
        String wrong=client.player==null ? "Join a world first" : AutoDig.problem(s);
        if (wrong!=null) { message=wrong+(client.player==null ? "" : " in Auto Dig"); return; }
        addStep(new TaskQueue.Step(TaskQueue.Kind.DIG,"Dig "+AutoDig.size(s),Waypoints.dimension(client),new BlockPos(s.digAX,s.digAY,s.digAZ),new BlockPos(s.digBX,s.digBY,s.digBZ),0));
    }
    private void addBuild() {
        var p=builder.plan();
        if (p==null) { message="Import a schematic in the AutoBuild workspace first"; return; }
        String file=p.source().getFileName().toString();
        addStep(new TaskQueue.Step(TaskQueue.Kind.BUILD,"Build "+(file.length()>24 ? file.substring(0,23)+"…" : file),client.player==null ? "" : Waypoints.dimension(client),null,null,0));
    }

    // ---------------------------------------------------------------- Waypoints

    private List<Row> waypointRows(Settings s) {
        if (!confirm.isEmpty() && since(confirmAt)>3) confirm="";
        var rows=new ArrayList<Row>();
        rows.add(new Toggle("Waypoints","Show saved places · N saves where you stand",()->s.waypoints,()->s.waypoints=!s.waypoints));
        if (editing!=null && !waypoints.points().contains(editing)) editing=null;
        if (editing!=null) {
            var p=editing;
            rows.add(new Field("Name","Up to 24 characters","waypoint"));
            rows.add(new Swatch("Color","Beam, label and compass marker",()->p.color,n->{ p.color=n|0xff000000; waypoints.changed(); }));
            rows.add(new Toggle("Visible","Show this one in the world",()->p.shown,()->{ p.shown=!p.shown; waypoints.changed(); }));
            rows.add(new Pills("Move to",p.pos().toShortString()+" · "+Waypoints.title(p.dim),List.of(
                new Pill("Here",false,()->move(p,client.player==null ? null : client.player.getBlockPos(),"Join a world first")),
                new Pill("Aim",false,()->move(p,aimed(),"Look at a block first")))));
            rows.add(new Action("Editing","Back to the list","Done",true,this::doneEditing));
            return rows;
        }
        rows.add(new Field("Name","For the next one · empty gives it a number","waypoint"));
        rows.add(new Pills("Save place","Where you stand, the block looked at, or copied coordinates",List.of(
            new Pill("Here",true,()->saveWaypoint(client.player==null ? null : client.player.getBlockPos(),"Join a world first")),
            new Pill("Aim",false,()->saveWaypoint(aimed(),"Look at a block first")),
            new Pill("Paste",false,()->{
                var at=Navigator.parse(client.keyboard.getClipboard());
                saveWaypoint(at!=null && at.getY()==RouteSearch.ANY_Y ? null : at,"Copy coordinates such as 100 64 -200 first");
            }))));
        if (client!=null && client.player!=null) places(rows);
        rows.add(new Toggle("Light beams","A column of light on each place",()->s.wayBeams,()->s.wayBeams=!s.wayBeams));
        rows.add(new Toggle("Names","Name and distance over each place",()->s.wayNames,()->s.wayNames=!s.wayNames));
        rows.add(new Toggle("Last death","Save where you died, in place of the one before",()->s.wayDeath,()->s.wayDeath=!s.wayDeath));
        rows.add(new Toggle("Nether link","Show Overworld places in the Nether and back, 8 to 1",()->s.wayLink,()->s.wayLink=!s.wayLink));
        rows.add(new Stepper("Range","Hide ones further away · 0 shows all",()->s.wayRange,0,10_000,100,1000,n->s.wayRange=n));
        return rows;
    }
    /** One line per saved place. */
    private void places(List<Row> rows) {
        String dim=Waypoints.dimension(client);
        var from=client.player.getBlockPos();
        for (var p:waypoints.sorted(from,dim)) {
            boolean here=p.dim.equals(dim);
            String far=here ? Waypoints.length(Math.sqrt(p.pos().getSquaredDistance(from))) : Waypoints.title(p.dim);
            String about=(p.shown ? "" : "Hidden · ")+p.pos().toShortString()+" · "+(here ? Overlay.compass(from.getX()+.5,from.getZ()+.5,p.pos()) : "in another dimension");
            rows.add(new Pills(p.name+" · "+far,about,List.of(
                new Pill("Go",true,here ? ()->walkTo(p) : null),
                new Pill("Edit",false,()->{ editing=p; wayName=p.name; }),
                new Pill(confirm.equals("way:"+System.identityHashCode(p)) ? "Sure?" : "×",false,
                    ()->sure("way:"+System.identityHashCode(p),()->{ waypoints.remove(p); message="Deleted "+p.name; })))));
        }
    }
    private void saveWaypoint(BlockPos at,String problem) {
        if (at==null) { message=problem; return; }
        int had=waypoints.points().size();
        message=waypoints.add(wayName,at,Waypoints.dimension(client));
        if (waypoints.points().size()>had) { wayName=""; settings.waypoints=true; Notifications.post(Notifications.Kind.SUCCESS,"Waypoint saved",message); }
    }
    private void move(Waypoints.Point p,BlockPos at,String problem) {
        if (at==null) { message=problem; return; }
        p.x=at.getX(); p.y=at.getY(); p.z=at.getZ();
        p.dim=Waypoints.dimension(client);
        waypoints.changed();
        message="Moved "+p.name;
    }
    private void doneEditing() { editing=null; typing=false; wayName=""; }
    /** Names change while typing. An emptied box keeps the last one. */
    private void renamed() {
        String name=Waypoints.clean(wayName);
        if (editing!=null && name!=null) { editing.name=name; waypoints.changed(); }
    }
    private void walkTo(Waypoints.Point p) {
        destination(p.pos(),"");
        navigator.start(client);
        if (navigator.active()) close(); else message=navigator.status();
    }

    // ---------------------------------------------------------------- Config Center

    private static Path presetFolder() { return folder.resolve("presets"); }
    private void readPresets() {
        presets=new LinkedHashMap<>();
        for (var name:Presets.list(presetFolder())) {
            String about;
            try {
                var on=Presets.read(presetFolder(),name).enabled();
                about=on.isEmpty() ? "Everything off" : String.join(", ",on);
            } catch (java.io.IOException ex) { about=ex.getMessage(); }
            presets.put(name,about);
        }
    }
    private List<Row> presetRows(Settings s) {
        if (presets==null) readPresets();
        if (!confirm.isEmpty() && since(confirmAt)>3) confirm="";
        var on=s.enabled();
        var rows=new ArrayList<Row>();
        rows.add(new Field("New config","Type a name and press Enter. Empty gives it a number","preset"));
        rows.add(new Action("Save current",on.isEmpty() ? "Everything is off right now" : "On now: "+String.join(", ",on),"Save",true,this::savePreset));
        presets.forEach((name,about)->rows.add(new Pills(name,about,List.of(
            new Pill("Load",!loaded.equals(name),()->run("Loaded "+name,Notifications.Kind.CONFIG_LOADED,()->{ Presets.load(presetFolder(),name,settings); if (Live.on) settings.pvpOff(); loaded=name; })),
            new Pill(confirm.equals("save:"+name) ? "Sure?" : "Update",false,
                ()->sure("save:"+name,()->run("Updated "+name,Notifications.Kind.CONFIG_SAVED,()->{ Presets.save(presetFolder(),name,settings); loaded=name; }))),
            new Pill(confirm.equals("delete:"+name) ? "Sure?" : "×",false,
                ()->sure("delete:"+name,()->run("Deleted "+name,Notifications.Kind.INFO,()->{ Presets.delete(presetFolder(),name); if (loaded.equals(name)) loaded=""; })))))));
        rows.add(new Action("All modules","Switch everything off","Turn off",false,()->{ s.allOff(); message="Everything is off"; }));
        return rows;
    }
    private interface FileWork { void run() throws java.io.IOException; }
    private void run(String done,Notifications.Kind kind,FileWork work) {
        try {
            work.run(); message=done;
            Notifications.post(kind,switch (kind) { case CONFIG_LOADED -> "Config loaded"; case CONFIG_SAVED -> "Config saved"; default -> "Configs"; },done);
        }
        catch (java.io.IOException ex) {
            message=ex.getMessage()==null ? "Could not use that preset" : ex.getMessage();
            Notifications.post(Notifications.Kind.ERROR,"Config",message);
        }
        readPresets();
    }
    /** Replacing or deleting a preset takes a second click within three seconds. */
    private void sure(String what,Runnable action) {
        if (confirm.equals(what)) { confirm=""; action.run(); }
        else { confirm=what; confirmAt=System.nanoTime(); }
    }
    private void savePreset() {
        if (presets==null) readPresets();
        String name=presetName.strip();
        if (name.isEmpty()) { int n=1; while (taken("Preset "+n)) n++; name="Preset "+n; }
        if (taken(name)) { message="That name is taken · use Update on it"; return; }
        if (presets.size()>=Presets.MAX_COUNT) { message="Delete a preset first"; return; }
        String chosen=name;
        run("Saved "+chosen,Notifications.Kind.CONFIG_SAVED,()->Presets.save(presetFolder(),chosen,settings));
        if (taken(chosen)) { presetName=""; loaded=chosen; }
    }
    private boolean taken(String name) { return presets.keySet().stream().anyMatch(name::equalsIgnoreCase); }

    // ---------------------------------------------------------------- Appearance

    private void chooseTheme(String name) {
        message=Theme.choose(name);
        Notifications.post(Notifications.Kind.INFO,"Theme",name);
        cachedCats=null;
    }
    private List<Row> themeRows(Settings s) {
        var rows=new ArrayList<Row>();
        var names=new ArrayList<>(Theme.all());
        if (!names.contains(s.theme)) names.add(s.theme);
        rows.add(new Choice("Theme","Built-in and saved themes",()->s.theme,
            ()->chooseTheme(names.get(Math.floorMod(names.indexOf(s.theme)+1,names.size()))),
            ()->chooseTheme(names.get(Math.floorMod(names.indexOf(s.theme)-1,names.size()))),names,i->chooseTheme(names.get(i))));
        String[] about={"Highlights, switches and sliders","Gradients and pressed states","Behind the menu","Panels and cards",
            "Buttons, fields and popups","Modules that are on","Names and values","Descriptions and labels","Hairlines around surfaces","Errors and warnings"};
        for (int i=0;i<10;i++) {
            int index=i;
            rows.add(new Swatch(Theme.Palette.COLOR_NAMES[i],about[i],()->s.palette.color(index),v->{ s.palette.color(index,v); Theme.edited(); },index==8));
        }
        rows.add(new Stepper("Shadow","Strength of soft shadows, percent",()->s.palette.shadow,0,100,5,20,n->{ s.palette.shadow=n; Theme.edited(); }));
        rows.add(new Stepper("Background blur","Blur and frost behind menus · 0 turns blur off",()->s.palette.blur,0,100,5,20,n->{ s.palette.blur=n; Theme.edited(); }));
        rows.add(new Stepper("Corner radius","Pixels, for panels and cards",()->s.palette.radius,0,14,1,2,n->{ s.palette.radius=n; Theme.edited(); }));
        rows.add(new Stepper("UI opacity","Surface opacity, percent",()->s.palette.opacity,40,100,2,10,n->{ s.palette.opacity=n; Theme.edited(); }));
        rows.add(new Stepper("Font size","Menu text and controls, percent",()->s.palette.fontSize,80,130,5,10,n->{ s.palette.fontSize=n; Theme.edited(); }));
        rows.add(new Stepper("Animation speed","Percent · higher is faster",()->s.palette.speed,25,300,5,25,n->{ s.palette.speed=n; Theme.edited(); }));
        rows.add(new Field("Theme name","Name to save this theme under","theme"));
        boolean saved=Theme.saved().contains(s.theme);
        rows.add(new Pills("Custom theme",Theme.CUSTOM.equals(s.theme) ? "Unsaved changes · type a name, then Save" : "Save, share by clipboard, or delete",List.of(
            new Pill("Save",true,()->{ String n=themeName.isBlank() ? (saved ? s.theme : "") : themeName.strip(); message=n.isEmpty() ? "Type a theme name first" : Theme.save(n);
                if (message.startsWith("Saved")) { themeName=""; Notifications.post(Notifications.Kind.SUCCESS,"Theme saved",n); } cachedCats=null; }),
            new Pill("Export",false,()->{ client.keyboard.setClipboard(Theme.export()); message="Theme copied to the clipboard"; Notifications.post(Notifications.Kind.SUCCESS,"Theme exported","Copied to the clipboard"); }),
            new Pill("Import",false,()->{ message=Theme.importFrom(client.keyboard.getClipboard());
                Notifications.post(message.startsWith("Imported") ? Notifications.Kind.SUCCESS : Notifications.Kind.WARNING,"Theme import",message); cachedCats=null; }),
            new Pill(confirm.equals("theme:"+s.theme) ? "Sure?" : "Delete",false,saved ? ()->sure("theme:"+s.theme,()->{ message=Theme.delete(s.theme); cachedCats=null; }) : null))));
        return rows;
    }
    private List<Row> interfaceRows(Settings s) {
        return List.of(
            new Stepper("Panel width","Percent of the usual width",()->s.menuWidth,80,140,5,10,n->s.menuWidth=n),
            new Stepper("Panel opacity","Percent, on top of the theme's opacity",()->s.menuOpacity,40,100,5,10,n->s.menuOpacity=n),
            new Toggle("Compact rows","Small rows, descriptions in tooltips and the footer",()->s.menuCompact,()->s.menuCompact=!s.menuCompact),
            new Toggle("Keybind labels","Show each module's key on its line",()->s.keybindLabels,()->s.keybindLabels=!s.keybindLabels),
            new Toggle("Descriptions on hover","Tooltips after a short wait",()->s.hoverDescriptions,()->s.hoverDescriptions=!s.hoverDescriptions),
            new Toggle("Reduced motion","Changes happen at once, nothing slides",()->s.reducedMotion,()->s.reducedMotion=!s.reducedMotion),
            new Toggle("Performance mode","No blur, shadows, glows or drifting light",()->s.performanceMode,()->s.performanceMode=!s.performanceMode),
            new Action("Layout","Put every category back in its usual place","Reset",false,s.menuSpots.isEmpty() ? null : ()->s.menuSpots.clear()),
            new Action("Pins",s.menuPinned.size()+" pinned","Clear",false,s.menuPinned.isEmpty() ? null : ()->s.menuPinned.clear()),
            new Action("Favorites",s.menuFavorites.size()+" starred","Clear",false,s.menuFavorites.isEmpty() ? null : ()->{ s.menuFavorites.clear(); cachedCats=null; }),
            new Action("Recent",s.menuRecent.isEmpty() ? "Nothing yet" : String.join(", ",s.menuRecent),"Clear",false,s.menuRecent.isEmpty() ? null : ()->s.menuRecent.clear()));
    }
    private List<Row> notificationRows(Settings s) {
        return List.of(
            new Toggle("Notifications","Off sends messages to the action bar",()->s.notify,()->s.notify=!s.notify),
            new Toggle("Module switches","A notice when a module turns on or off",()->s.notifyModules,()->s.notifyModules=!s.notifyModules),
            new Toggle("Sounds","A soft click with each one",()->s.notifySound,()->s.notifySound=!s.notifySound),
            new Stepper("Duration","Seconds on screen",()->s.notifyTime,1,10,1,2,n->s.notifyTime=n),
            new Stepper("Max visible","How many at once",()->s.notifyMax,1,8,1,2,n->s.notifyMax=n),
            new Stepper("Opacity","Percent",()->s.notifyOpacity,30,100,5,10,n->s.notifyOpacity=n),
            pick("Position","Corner of the screen",new String[]{"Top left","Top right","Bottom left","Bottom right"},()->s.notifyCorner,n->s.notifyCorner=n),
            new Pills("Preview","Show one of each kind",List.of(
                new Pill("Success",false,()->Notifications.post(Notifications.Kind.SUCCESS,"Success","Everything went fine")),
                new Pill("Warning",false,()->Notifications.post(Notifications.Kind.WARNING,"Warning","Check this setting")),
                new Pill("Error",false,()->Notifications.post(Notifications.Kind.ERROR,"Error","Something failed")),
                new Pill("Info",false,()->Notifications.post(Notifications.Kind.INFO,"Information","Just so you know")))));
    }
    private static Hud.Spot spotOf(Settings s,String id) { return s.hud.computeIfAbsent(id,Hud::defaults); }
    private List<Row> hudRows(Settings s) {
        var rows=new ArrayList<Row>();
        rows.add(new Action("HUD Editor","Drag, resize and style every element","Open",true,()->client.setScreen(new HudEditor(this))));
        for (var id:Hud.ORDER) rows.add(new Toggle(Hud.title(id),"Show "+Hud.title(id).toLowerCase(Locale.ROOT),()->spotOf(s,id).visible,()->spotOf(s,id).visible=!spotOf(s,id).visible));
        rows.add(new Multi("Watermark parts","What the watermark shows",List.of("FPS","Ping","Clock","Username"),
            i->switch (i) { case 0 -> s.wmFps; case 1 -> s.wmPing; case 2 -> s.wmTime; default -> s.wmName; },
            i->{ switch (i) { case 0 -> s.wmFps=!s.wmFps; case 1 -> s.wmPing=!s.wmPing; case 2 -> s.wmTime=!s.wmTime; default -> s.wmName=!s.wmName; } }));
        rows.add(pick("List alignment","Side the module list lines up on",new String[]{"Auto","Left","Right"},()->s.listAlign,n->s.listAlign=n));
        rows.add(new Toggle("List background","A backing behind each line",()->s.listBackground,()->s.listBackground=!s.listBackground));
        rows.add(new Toggle("List side bars","Accent bar on the aligned side",()->s.listBars,()->s.listBars=!s.listBars));
        rows.add(new Toggle("List mode labels","Each module's mode after its name",()->s.listModes,()->s.listModes=!s.listModes));
        rows.add(new Toggle("List gradient text","Names shade from accent to secondary accent",()->s.listGradient,()->s.listGradient=!s.listGradient));
        rows.add(new Stepper("List spacing","Pixels between lines",()->s.listSpacing,0,6,1,2,n->s.listSpacing=n));
        rows.add(new Action("Positions","Every element back in its usual place","Reset",false,s.hud.isEmpty() ? null : ()->s.hud.clear()));
        return rows;
    }

    // ---------------------------------------------------------------- typing

    @Override public boolean charTyped(net.minecraft.client.input.CharInput input) {
        if (capturing>=0 || !binding.isEmpty() || swallowChar || shuttingAt!=0) {swallowChar=false; return true;}
        String typed=input.asString();
        if (typing && typingFor.equals("num")) {
            if (typed.matches("[0-9]") && numText.length()<9) numText+=typed;
            else if (typed.equals("-") && numText.isEmpty() && numRow!=null && numRow.min()<0) numText="-";
            return true;
        }
        if (typing && typingFor.equals("hex")) {
            if (typed.matches("[0-9a-fA-F]") && hexText.length()<8) {
                hexText+=typed.toUpperCase(Locale.ROOT);
                var c=Theme.parseHex(hexText);
                if (c!=null && pickRow!=null) { if (!pickRow.alpha()) c|=0xff000000; pickRow.set().accept(c); float[] v=hsv(c); hue=v[0]; sat=v[1]; val=v[2]; alphaPick=(c>>>24)/255f; }
            }
            return true;
        }
        if (typing && typingFor.equals("block")) {
            String ch=typed.toLowerCase(java.util.Locale.ROOT);
            if (blockQuery.length()<40 && ch.matches("[a-z0-9_: ./-]")) {blockQuery+=ch; cachedCats=null;}
            return true;
        }
        if (typing && typingFor.equals("theme")) {
            String next=themeName+typed;
            if (next.length()<=Theme.MAX_NAME && typed.matches("[A-Za-z0-9 _-]")) themeName=next;
            return true;
        }
        // Typing without having clicked a box searches the menu.
        if (!typing && !workspace) { typing=true; typingFor="search"; }
        if (!typing) return super.charTyped(input);
        if (typingFor.equals("search")) {
            if (query.length()<24 && !(query.isEmpty() && typed.isBlank())) { query+=typed; keyboardFocus=false; }
            return true;
        }
        if (typingFor.equals("waypoint")) {
            String now=wayName+typed;
            if (now.length()<=Waypoints.MAX_NAME && Waypoints.clean("a"+typed+"a").length()==typed.length()+2) { wayName=now; renamed(); }
            return true;
        }
        String next=presetName+typed;
        if (next.length()<=Presets.MAX_NAME && Presets.valid("a"+typed+"a")) presetName=next;
        return true;
    }

    private List<Category> categories() { return categories(settings); }
    private List<Category> categories(Settings s) {
        var kinds=List.of(Settings.Kind.values());
        var finder=new ArrayList<Row>(List.of(
            new Toggle("Base Finder","Scan loaded chunks for player builds",()->s.bases,()->s.bases=!s.bases),
            pick("Scoring","How clues are weighed",Settings.Mode.values(),m->m.title,()->s.mode,m->s.mode=m),
            new Choice("Sensitivity","Preset for score and clue variety",()->{ var p=s.preset(); return p==null ? "Custom" : p.title; },
                s::nextPreset,()->s.cyclePreset(-1),Arrays.stream(Settings.Preset.values()).map(p->p.title).toList(),
                i->{ var p=Settings.Preset.values()[i]; s.threshold=p.threshold; s.variety=p.variety; }),
            new Stepper("Range","Search radius in blocks",()->s.range,16,128,8,32,n->s.range=n),
            new Stepper("Min. score","Points needed to show a result",()->s.threshold,1,80,1,5,n->s.threshold=n),
            new Stepper("Clue types","Different clue kinds required",()->s.variety,1,Settings.Kind.values().length,1,1,n->s.variety=n),
            new Multi("Clues","Which kinds of clue count: "+String.join(", ",kinds.stream().map(Enum::name).toList()),
                kinds.stream().map(Enum::name).toList(),i->s.filters.contains(kinds.get(i)),
                i->{ var kind=kinds.get(i); if (!s.filters.remove(kind)) s.filters.add(kind); })));
        finder.add(new Stepper("Height band","Only bases this close to your height · 0 is all",()->s.baseBand,0,256,8,32,n->s.baseBand=n));
        finder.add(new Toggle("Tracers","Lines to results, even behind you",()->s.baseTracers,()->s.baseTracers=!s.baseTracers));
        finder.add(new Swatch("Color","Base marks, tracers and beams",()->s.baseColor,n->s.baseColor=n));
        String method=switch (s.method) {
            case BYPASS -> "Budding and crystal cells only";
            case LIGHT -> "Only cells with block light";
            case ANBS -> "Geode and growth in one section";
        };
        var p=builder.plan();
        String build=builder.busy() ? builder.progressText() : p==null ? "Import, preview and place" : p.source().getFileName().toString();
        var run=new ArrayList<Pill>();
        if (builder.running()) { run.add(new Pill("Pause",false,()->builder.pause("Paused"))); run.add(new Pill("Cancel",false,this::cancelBuild)); }
        else if (builder.phase()==AutoBuild.Phase.PAUSED) { run.add(new Pill("Resume",true,()->begin(true))); run.add(new Pill("Cancel",false,this::cancelBuild)); }
        else run.add(new Pill("Start",true,p==null||loading ? null : ()->begin(false)));
        String style=switch (s.boxStyle) {
            case GHOST -> "See-through copies of the real blocks";
            case HIGHLIGHT -> "Glowing tinted boxes with bright edges";
            case OUTLINE -> "Clean edges only";
        };
        var tap=new ArrayList<Row>(List.of(
            new Toggle("WTap","Interrupt forward input on hit",()->s.tap,()->s.tap=!s.tap),
            pick("Mode","Classic, Random",Settings.tapModes,()->s.tapMode,n->s.tapMode=n),
            new Stepper("Delay","Ticks before interrupt",()->s.tapMin,0,10,1,5,n->s.tapMin=n)));
        // The upper bound only matters in Random mode.
        if (s.tapMode==1) tap.add(new Stepper("Max delay","Random upper bound in ticks",()->s.tapMax,0,15,1,5,n->s.tapMax=n));
        tap.addAll(List.of(
            new Stepper("Interrupt","Ticks off forward",()->s.tapLength,1,6,1,5,n->s.tapLength=n),
            new Toggle("Auto walk","Advance toward a visible target",()->s.tapWalk,()->s.tapWalk=!s.tapWalk),
            new Toggle("Status HUD","Show movement state",()->s.tapHud,()->s.tapHud=!s.tapHud),
            new Swatch("Accent","Movement card",()->s.tapColor,n->s.tapColor=n)));
        var flair=new ArrayList<Row>(List.of(
            new Toggle("Ribbon trail","A fading ribbon follows you",()->s.trail,()->s.trail=!s.trail),
            new Toggle("Halo","Floats over you in third person",()->s.halo,()->s.halo=!s.halo),
            new Toggle("Landing ripples","Rings spread where you land",()->s.ripples,()->s.ripples=!s.ripples),
            new Toggle("Fireflies","Small lights drift around you",()->s.fireflies,()->s.fireflies=!s.fireflies),
            new Toggle("Info strip","FPS, position and speed",()->s.infoStrip,()->s.infoStrip=!s.infoStrip),
            new Toggle("Wings","Six glowing feathers a side, in third person",()->s.wings,()->s.wings=!s.wings),
            new Toggle("Shards","Five crystals circle you",()->s.shards,()->s.shards=!s.shards),
            new Toggle("Footprints","Glowing steps that fade behind you",()->s.footprints,()->s.footprints=!s.footprints),
            new Toggle("Rainbow","Cycle colors instead of one, in every effect",()->s.rainbow,()->s.rainbow=!s.rainbow)));
        // One color is only used while Rainbow is off.
        if (!s.rainbow) flair.add(new Swatch("Color","Used when Rainbow is off",()->s.flairColor,n->s.flairColor=n));
        List<Category> all=List.of(
            new Category("Shield Breaker",id("display"),()->s.breaker,List.of(
                new Toggle("Shield Breaker","Use a hotbar axe against raised shields",()->s.breaker,()->s.breaker=!s.breaker),
                new Toggle("Restore slot","Return after the axe strike",()->s.restoreAxe,()->s.restoreAxe=!s.restoreAxe))),
            new Category("Hit Select",id("display"),()->s.hitSelect,List.of(
                new Toggle("Hit Select","Time manual and TriggerBot hits",()->s.hitSelect,()->s.hitSelect=!s.hitSelect),
                new Stepper("Hurt ticks","Maximum remaining hurt ticks",()->s.hitWindow,0,10,1,2,n->s.hitWindow=n),
                new Stepper("Charge %","Minimum attack cooldown recovery",()->s.hitCharge,1,100,1,5,n->s.hitCharge=n))),
            new Category("Target HUD",id("display"),()->s.targetHud,List.of(
                new Toggle("Target HUD","Health, armor, range and effects",()->s.targetHud,()->s.targetHud=!s.targetHud),
                new Stepper("Hold time","Ticks after looking away",()->s.hudHold,0,100,1,5,n->s.hudHold=n),
                new Toggle("Effects","Show visible active effects",()->s.showEffects,()->s.showEffects=!s.showEffects),
                new Swatch("Accent","Target card",()->s.targetTint,n->s.targetTint=n))),
            new Category("Auto Refill",id("display"),()->s.refill,List.of(
                new Toggle("Auto Refill","Replace depleted hotbar stacks",()->s.refill,()->s.refill=!s.refill),
                new Stepper("Delay","Ticks after a slot empties",()->s.refillDelay,0,20,1,5,n->s.refillDelay=n))),
            new Category("TriggerBot",id("display"),()->s.trigger,List.of(
                new Toggle("TriggerBot","Attack visible targets in reach",()->s.trigger,()->s.trigger=!s.trigger),
                pick("Mode","Classic, Silent, Reactive",Settings.triggerModes,()->s.triggerMode,n->s.triggerMode=n),
                new Stepper("Sensitivity","Angular tolerance in degrees",()->s.sensitivity,1,25,1,5,n->s.sensitivity=n),
                new Stepper("Delay","Ticks before attack",()->s.reaction,0,20,1,5,n->s.reaction=n),
                new Stepper("Variation","Additional random ticks",()->s.variation,0,10,1,5,n->s.variation=n),
                new Toggle("Low health","Off prefers nearest",()->s.triggerWeak,()->s.triggerWeak=!s.triggerWeak),
                new Toggle("Hostiles","Include hostile mobs",()->s.triggerMobs,()->s.triggerMobs=!s.triggerMobs),
                new Toggle("Target HUD","Show target and timing",()->s.triggerHud,()->s.triggerHud=!s.triggerHud),
                new Swatch("Accent","Target card",()->s.triggerColor,n->s.triggerColor=n))),
            new Category("AimAssist",id("display"),()->s.aim,List.of(
                new Toggle("AimAssist","Track visible targets",()->s.aim,()->s.aim=!s.aim),
                pick("Mode","Classic, Silent, Smooth",Settings.aimModes,()->s.aimMode,n->s.aimMode=n),
                new Stepper("Range","Blocks",()->s.aimRange,1,10,1,5,n->s.aimRange=n),
                new Stepper("Smoothness","0 direct · 100 gradual",()->s.aimSmooth,0,100,1,5,n->s.aimSmooth=n),
                new Stepper("Speed","Degrees per tick",()->s.aimSpeed,1,45,1,5,n->s.aimSpeed=n),
                new Stepper("FOV","Full angle in degrees",()->s.aimFov,5,180,1,5,n->s.aimFov=n),
                new Stepper("Variation","Speed variation in percent",()->s.aimVar,0,40,1,5,n->s.aimVar=n),
                new Toggle("Low health","Off prefers nearest",()->s.aimWeak,()->s.aimWeak=!s.aimWeak),
                new Toggle("Hostiles","Include hostile mobs",()->s.aimMobs,()->s.aimMobs=!s.aimMobs),
                new Toggle("Target HUD","Show range and target",()->s.aimHud,()->s.aimHud=!s.aimHud),
                new Swatch("Accent","Aim card",()->s.aimColor,n->s.aimColor=n))),
            new Category("WTap",id("display"),()->s.tap,tap),
            new Category("Auto Crystal",id("amethyst"),()->s.autoCrystal,crystalRows(s)),
            new Category("Anchor Macro",id("amethyst"),()->s.anchorMacro,anchorRows(s)),
            new Category("Auto Totem",id("display"),()->s.autoTotem,totemRows(s)),
            new Category("Fast EXP",id("display"),()->s.fastExp,List.of(
                new Toggle("Fast EXP","Hold RMB with XP bottles selected",()->s.fastExp,()->s.fastExp=!s.fastExp),
                new Stepper("Throw rate","Bottles per second at 20 ticks/s",()->s.expRate,1,20,1,5,n->s.expRate=n),
                new Stepper("Bottle limit","Per hold · 0 for unlimited",()->s.expLimit,0,64,1,8,n->s.expLimit=n),
                new Toggle("Swing","Animate each throw",()->s.expSwing,()->s.expSwing=!s.expSwing))),
            new Category("Block ESP",id("finder"),()->s.blockEsp,espRows(s)),
            new Category("Player Detector",id("finder"),()->s.playerDetector,List.of(
                new Toggle("Player Detector","Loaded players and the locator bar",()->s.playerDetector,()->s.playerDetector=!s.playerDetector),
                new Toggle("Beams","A column of light where each one is",()->s.detectorBeams,()->s.detectorBeams=!s.detectorBeams),
                new Toggle("Tracers","Lines to each one",()->s.detectorTracers,()->s.detectorTracers=!s.detectorTracers),
                new Toggle("Arrows","Around the crosshair, toward players off screen",()->s.detectorArrows,()->s.detectorArrows=!s.detectorArrows),
                new Toggle("List","Names, distance and height on screen",()->s.detectorList,()->s.detectorList=!s.detectorList),
                new Toggle("Alert","A notice and a sound for someone new",()->s.detectorAlerts,()->s.detectorAlerts=!s.detectorAlerts),
                new Stepper("Remember","Seconds a lost player stays marked",()->s.detectorKeep,0,600,10,60,n->s.detectorKeep=n),
                new Toggle("Lightning","Far strikes, a hint that someone is there",()->s.detectorThunder,()->s.detectorThunder=!s.detectorThunder),
                new Toggle("World events","Direction of Withers, End portals and dragon deaths",()->s.detectorEvents,()->s.detectorEvents=!s.detectorEvents),
                new Stepper("Keep signals","Minutes a lightning or event mark stays",()->s.detectorSignalMinutes,1,60,1,10,n->s.detectorSignalMinutes=n),
                new Swatch("Color","Everything the detector draws",()->s.detectorColor,n->s.detectorColor=n))),
            new Category("Vanish Detector",id("finder"),()->s.vanishDetector,List.of(
                new Toggle("Vanish Detector","Spectators and vanished players",()->s.vanishDetector,()->s.vanishDetector=!s.vanishDetector),
                new Toggle("Boxes","Round each one, or where they were last seen",()->s.vanishBoxes,()->s.vanishBoxes=!s.vanishBoxes),
                new Toggle("List","Who and why, on the right",()->s.vanishList,()->s.vanishList=!s.vanishList),
                new Toggle("Alert","A notice and a sound for each one",()->s.vanishAlerts,()->s.vanishAlerts=!s.vanishAlerts))),
            new Category("Storage ESP",id("finder"),()->s.storageEsp,storageRows(s)),
            new Category("Spawner ESP",id("finder"),()->s.spawnerEsp,List.of(
                new Toggle("Spawner ESP","Spawners through walls, with their mob",()->s.spawnerEsp,()->s.spawnerEsp=!s.spawnerEsp),
                new Stepper("Range","Chunks around you",()->s.spawnerRange,2,32,1,4,n->s.spawnerRange=n),
                new Toggle("Trial spawners","From trial chambers",()->s.spawnerTrials,()->s.spawnerTrials=!s.spawnerTrials),
                new Toggle("Tracers","Lines to each one",()->s.spawnerTracers,()->s.spawnerTracers=!s.spawnerTracers),
                new Toggle("Notify","Says when a new one turns up",()->s.spawnerAlerts,()->s.spawnerAlerts=!s.spawnerAlerts),
                new Swatch("Color","Boxes and lines",()->s.spawnerColor,n->s.spawnerColor=n))),
            new Category("Entity ESP",id("finder"),()->s.entityEsp,List.of(
                new Toggle("Entity ESP","Everything the server sends, through walls",()->s.entityEsp,()->s.entityEsp=!s.entityEsp),
                new Toggle("Players","Invisible ones too",()->s.entityPlayers,()->s.entityPlayers=!s.entityPlayers),
                new Toggle("Hostile mobs","Monsters",()->s.entityHostiles,()->s.entityHostiles=!s.entityHostiles),
                new Toggle("Creatures","Animals, villagers and other mobs",()->s.entityCreatures,()->s.entityCreatures=!s.entityCreatures),
                new Toggle("Items","Dropped on the ground",()->s.entityItems,()->s.entityItems=!s.entityItems),
                new Toggle("Everything else","Vehicles, arrows, pearls, crystals and more",()->s.entityOther,()->s.entityOther=!s.entityOther),
                new Toggle("Names","Name, distance and health",()->s.entityNames,()->s.entityNames=!s.entityNames),
                new Toggle("Tracers","Lines to players and mobs",()->s.entityTracers,()->s.entityTracers=!s.entityTracers),
                new Swatch("Player color","Boxes and lines",()->s.entityPlayerColor,n->s.entityPlayerColor=n),
                new Swatch("Hostile color","Boxes and lines",()->s.entityHostileColor,n->s.entityHostileColor=n),
                new Swatch("Creature color","Boxes and lines",()->s.entityCreatureColor,n->s.entityCreatureColor=n),
                new Swatch("Item color","Boxes",()->s.entityItemColor,n->s.entityItemColor=n))),
            new Category("Base Finder",id("finder"),()->s.bases,finder),
            new Category("Base ESP",id("finder"),()->s.baseEsp,List.of(
                new Toggle("Base ESP","Storage and redstone clusters through walls",()->s.baseEsp,()->s.baseEsp=!s.baseEsp),
                new Stepper("Below Y","Only blocks under this height · 320 is every height",()->s.baseEspY,-56,320,8,64,n->s.baseEspY=n),
                new Stepper("Range","Chunks around you",()->s.baseEspRange,2,16,1,4,n->s.baseEspRange=n),
                new Stepper("Min. score","A chest is 3, a shulker box 5, a repeater 2",()->s.baseEspMin,1,60,1,5,n->s.baseEspMin=n),
                new Toggle("Skip structures","Leaves out loot near spawners, vaults and ruins",()->s.baseEspSkip,()->s.baseEspSkip=!s.baseEspSkip),
                new Toggle("Tracers","Lines to each cluster",()->s.baseEspTracers,()->s.baseEspTracers=!s.baseEspTracers),
                new Toggle("Notify","Says when a new cluster turns up",()->s.baseEspAlerts,()->s.baseEspAlerts=!s.baseEspAlerts),
                new Swatch("Storage","Chests, barrels, shulker boxes, hoppers",()->s.baseEspStorage,n->s.baseEspStorage=n),
                new Swatch("Redstone","Wire, repeaters, pistons and the like",()->s.baseEspWire,n->s.baseEspWire=n))),
            new Category("Structures",id("finder"),()->s.structures,structureRows(s)),
            new Category("Amethyst",id("amethyst"),()->s.crystals,List.of(
                new Toggle("Amethyst","Find geodes with crystal growth",()->s.crystals,()->s.crystals=!s.crystals),
                pick("Method",method,Settings.Method.values(),m->m.title,()->s.method,m->s.method=m),
                new Stepper("Range","Search radius in blocks",()->s.crystalRange,16,128,8,32,n->s.crystalRange=n),
                new Stepper("Min. cells","4×4×4 cells needed to show",()->s.minimumCells,1,64,1,4,n->s.minimumCells=n),
                new Toggle("Tracers","Lines to geodes, even behind you",()->s.tracers,()->s.tracers=!s.tracers),
                new Swatch("Color","Geode marks, tracers and beams",()->s.crystalColor,n->s.crystalColor=n))),
            new Category("Waypoints",id("finder"),()->s.waypoints,waypointRows(s)),
            new Category("Scan Display",id("display"),()->false,List.of(
                new Toggle("Mark results","Show results in the world",()->s.outlines,()->s.outlines=!s.outlines),
                new Toggle("Result cards","Show findings on the HUD",()->s.cards,()->s.cards=!s.cards),
                new Stepper("Max cards","Cards shown at once",()->s.maxCards,1,8,1,1,n->s.maxCards=n),
                pick("Card order","Which results come first",new String[]{"Nearest","Strongest"},()->s.cardSort,n->s.cardSort=n),
                new Toggle("Height","How far above or below you",()->s.cardHeight,()->s.cardHeight=!s.cardHeight),
                new Toggle("New find notice","Says when a base, geode or structure turns up",()->s.findAlerts,()->s.findAlerts=!s.findAlerts),
                new Toggle("Save finds","Keeps each one as a waypoint",()->s.findSave,()->s.findSave=!s.findSave),
                new Toggle("Distance","Show distance and direction",()->s.distance,()->s.distance=!s.distance),
                new Stepper("Merge radius","Join nearby results · 0 is off",()->s.mergeRadius,0,64,4,16,n->s.mergeRadius=n),
                pick("Scan load","Frame time the scanner may use",Settings.Load.values(),l->l.title,()->s.load,l->s.load=l),
                new Stepper("Rescan","Seconds between sweeps",()->s.rescan,1,30,1,5,n->s.rescan=n),
                new Swatch("Card tint","Background of result cards",()->s.cardColor,n->s.cardColor=n),
                new Swatch("Card text","Text on result cards",()->s.textColor,n->s.textColor=n))),
            new Category("AutoBuild",id("build"),builder::busy,List.of(
                new Action("Workspace",build,"Open",true,()->page(true)),
                new Pills("Build",builder.status(),run),
                new Toggle("Vanilla rules","Smooth aim and real crosshair clicks",()->s.natural,()->s.natural=!s.natural),
                s.natural ? new Toggle("Restock hotbar","Refill it from your inventory",()->s.buildRestock,()->s.buildRestock=!s.buildRestock) :
                new Choice("Restock hotbar","Always on without vanilla rules",()->"On",null,null),
                new Toggle("Use shulker boxes","Places a carried box, takes blocks, picks it up again",()->s.buildBoxes,()->s.buildBoxes=!s.buildBoxes),
                s.natural ? new Choice("Speed","Managed by vanilla rules",()->"Auto",null,null) :
                new Stepper("Speed","Blocks placed per tick",
                    ()->s.buildSpeed,1,8,1,2,n->s.buildSpeed=n),
                new Toggle("Auto-walk","Pathfind to the next part of the build",()->s.autoWalk,()->s.autoWalk=!s.autoWalk),
                s.natural ? new Choice("Strict aim","Required by vanilla rules",()->"On",null,null) :
                new Toggle("Strict aim","Only click faces in line of sight",
                    ()->s.strictAim,()->s.strictAim=!s.strictAim),
                new Stepper("Stop when hurt","After a hit at this health or less · 20 is any hit",()->s.workHealth,2,20,1,4,n->s.workHealth=n),
                new Toggle("Ghost preview","Show blocks still to place",()->Overlay.preview,()->Overlay.preview=!Overlay.preview))),
            new Category("Auto Dig",id("build"),digger::busy,digRows(s)),
            new Category("Path Finder",id("camera"),navigator::active,elytraRows(s,List.of(
                new Action("Path Finder",navigator.status()+navigator.eta()+" · "+Shortcuts.label(settings.shortcuts[3]),navigator.active() ? "Stop" : "Go",true,()->{ navigator.toggle(client); if (navigator.active()) close(); else message=navigator.status(); }),
                new Pills("Destination",destination(s),List.of(new Pill("Aim",false,()->destination(aimed(),"Look at a block first")),
                    new Pill("Paste",false,()->destination(Navigator.parse(client.keyboard.getClipboard()),"Copy coordinates such as 100 64 -200 first")),
                    new Pill("Here",false,()->destination(client.player==null ? null : client.player.getBlockPos(),"Join a world first")))),
                new Toggle("Open doors","Wooden doors and gates",()->s.navDoors,()->s.navDoors=!s.navDoors),
                new Toggle("Place blocks","Bridge gaps and pillar up walls",()->s.navBridge,()->s.navBridge=!s.navBridge),
                new Toggle("Mine through","Breaks blocks when a way round is much longer. Needs a pickaxe",()->s.navMine,()->s.navMine=!s.navMine),
                new Toggle("Jump gaps","Leap over one missing block",()->s.navLeap,()->s.navLeap=!s.navLeap),
                new Toggle("Swim","Cross water",()->s.navSwim,()->s.navSwim=!s.navSwim),
                new Toggle("Sprint","On straight, level stretches",()->s.navSprint,()->s.navSprint=!s.navSprint),
                new Stepper("Max drop","Blocks to fall at most",()->s.navDrop,1,3,1,1,n->s.navDrop=n),
                new Toggle("Show route","Draw the way ahead",()->s.navShow,()->s.navShow=!s.navShow)))),
            new Category("Base Hunt",id("camera"),hunt::active,List.of(
                new Toggle("Base Hunt",hunt.active() ? hunt.status() : "Turns Base ESP on. A movement key takes over",hunt::active,()->{ hunt.toggle(client); message=hunt.status(); }),
                new Stepper("Depth","Height to explore at",()->s.huntY,-59,0,1,8,n->s.huntY=n),
                pick("Fresh base","What to do when Base ESP finds one",BaseHunt.REACTIONS,()->s.huntReact,n->s.huntReact=n),
                new Stepper("Stop short","Blocks from the base to stop at",()->s.huntStop,4,32,1,4,n->s.huntStop=n),
                new Toggle("Dig","Tunnel where no cave leads on. Needs a pickaxe",()->s.huntMine,()->s.huntMine=!s.huntMine),
                new Toggle("Save finds","Keeps each one as a waypoint",()->s.huntSave,()->s.huntSave=!s.huntSave),
                new Toggle("Follow leads","Walks toward places far signals pointed at",()->s.huntLeads,()->s.huntLeads=!s.huntLeads),
                new Action("Leads",FieldTools.leads.all().size()+" places to check","Forget",!FieldTools.leads.all().isEmpty(),()->FieldTools.leads.clear(Waypoints.dimension(client))),
                new Toggle("Lava safety","Keeps a block from lava and stays at Y -50 or higher",()->s.huntSafe,()->s.huntSafe=!s.huntSafe),
                new Stepper("Stop when hurt","After a hit at this health or less · 20 is any hit",()->s.workHealth,2,20,1,4,n->s.workHealth=n))),
            new Category("Task Queue",id("display"),queue::busy,queueRows(s)),
            new Category("Auto Eat",id("display"),()->s.autoEat,List.of(
                new Toggle("Auto Eat","Eats from your inventory, never anything harmful",()->s.autoEat,()->s.autoEat=!s.autoEat),
                new Stepper("Eat at","Hunger points left, 20 is a full bar",()->s.eatAt,1,19,1,4,n->s.eatAt=n),
                new Toggle("When hurt","Also below 70% health, so you heal",()->s.eatHurt,()->s.eatHurt=!s.eatHurt),
                new Toggle("Golden apples","Use them when nothing else is left",()->s.eatGolden,()->s.eatGolden=!s.eatGolden),
                new Toggle("Golden rescue","A golden apple when health runs low, even when full",()->s.eatRescue,()->s.eatRescue=!s.eatRescue),
                new Stepper("Rescue at","Health points for the golden apple",()->s.eatRescueAt,2,18,1,4,n->s.eatRescueAt=n),
                new Toggle("Out of food","Says when you are hungry and carry nothing safe",()->s.eatWarn,()->s.eatWarn=!s.eatWarn))),
            new Category("Auto Tool",id("build"),()->s.autoTool,List.of(
                new Toggle("Auto Tool","Takes the quickest tool when you mine",()->s.autoTool,()->s.autoTool=!s.autoTool),
                pick("Prefer","Smart: Fortune for ores, Silk Touch for glass, ice and shelves",Settings.PREFER,()->s.toolPrefer,n->s.toolPrefer=n),
                new Toggle("All slots","Look outside the hotbar too",()->s.toolBag,()->s.toolBag=!s.toolBag),
                new Toggle("Switch back","Hold the item from before again afterwards",()->s.toolBack,()->s.toolBack=!s.toolBack))),
            new Category("Tool Saver",id("build"),()->s.toolSaver,List.of(
                new Toggle("Tool Saver","Swaps or stops before a tool breaks",()->s.toolSaver,()->s.toolSaver=!s.toolSaver),
                new Stepper("Uses left","Stop at this many. Sneak to mine anyway",()->s.toolMin,2,200,1,10,n->s.toolMin=n),
                new Toggle("Armor notice","Says when armor or an elytra has under a tenth left",()->s.gearWarn,()->s.gearWarn=!s.gearWarn))),
            new Category("World Effects",id("visuals"),()->s.beams||s.sonar||s.compass,List.of(
                pick("Box style",style,Settings.BoxStyle.values(),b->b.title,()->s.boxStyle,b->s.boxStyle=b),
                new Stepper("Strength","How solid ghosts and highlights look",()->s.ghostOpacity,10,90,5,20,n->s.ghostOpacity=n),
                new Toggle("Light beams","Columns of light over results",()->s.beams,()->s.beams=!s.beams),
                new Toggle("Sonar pulse","A ring sweeps out with each scan",()->s.sonar,()->s.sonar=!s.sonar),
                new Toggle("Build bursts","Blocks flash as they land",()->s.buildFx,()->s.buildFx=!s.buildFx),
                new Toggle("Compass","Bearing strip with result markers",()->s.compass,()->s.compass=!s.compass),
                pick("Quality","How many particles and lines effects use",new String[]{"Low","Medium","High"},()->s.fxQuality,n->s.fxQuality=n),
                new Stepper("FPS guard","Effects thin out under this frame rate · 0 is off",()->s.fxGuard,0,120,5,15,n->s.fxGuard=n),
                new Choice("Frame cost","Time all world effects take in one frame",()->String.format(Locale.ROOT,"%.2f ms",Fx.cost/1000),null,null))),
            new Category("Flair",id("visuals"),()->s.trail||s.halo||s.ripples||s.fireflies||s.infoStrip||s.wings||s.shards||s.footprints,flair),
            new Category("Elytra FX",id("visuals"),()->s.elytraFx,List.of(
                new Toggle("Elytra FX","Effects while you glide",()->s.elytraFx,()->s.elytraFx=!s.elytraFx),
                new Toggle("Wingtip trails","Two ribbons in the air behind you",()->s.tips,()->s.tips=!s.tips),
                new Toggle("Speed lines","Air rushing past once you are fast",()->s.speedLines,()->s.speedLines=!s.speedLines),
                new Toggle("Landing mark","A ring where your course meets the ground",()->s.landing,()->s.landing=!s.landing),
                new Toggle("Flight HUD","Speed, height, rockets and elytra wear",()->s.flightHud,()->s.flightHud=!s.flightHud))),
            new Category("Hit FX",id("visuals"),()->s.hitFx,List.of(
                new Toggle("Hit FX","Effects for your hits. Only looks",()->s.hitFx,()->s.hitFx=!s.hitFx),
                new Toggle("Sparks","Fly off what you hit, golden on a critical",()->s.sparks,()->s.sparks=!s.sparks),
                new Toggle("Damage numbers","The health each hit took",()->s.damage,()->s.damage=!s.damage),
                new Toggle("Kill effect","When something you hit dies",()->s.killFx,()->s.killFx=!s.killFx),
                pick("Kill style","Rising souls, a burst or a bolt",Settings.KILLS,()->s.killStyle,n->s.killStyle=n),
                new Toggle("Totem burst","Rings and shards when anyone's totem pops",()->s.popFx,()->s.popFx=!s.popFx))),
            new Category("Crystal FX",id("visuals"),()->s.crystalFx,List.of(
                new Toggle("Crystal FX","Loops of light around end crystals",()->s.crystalFx,()->s.crystalFx=!s.crystalFx),
                Live.on ? new Choice("Size","Needs a start with Foundation installed",()->"100",null,null) :
                new Stepper("Size","Percent of the usual size. Hitboxes stay the same",()->s.crystalSize,50,200,5,25,n->s.crystalSize=n),
                new Stepper("Spin","Percent of the usual speed · 0 stands still",()->s.crystalSpin,0,300,10,50,n->s.crystalSpin=n),
                new Swatch("Color","Used when Rainbow is off",()->s.crystalTint,n->s.crystalTint=n))),
            new Category("Ambience",id("visuals"),()->s.ambience,List.of(
                new Toggle("Ambience","Weather, sky and northern lights",()->s.ambience,()->s.ambience=!s.ambience),
                pick("Weather","What drifts through the air",Fx.WEATHER,()->s.weather,n->s.weather=n),
                new Stepper("Amount","Percent",()->s.weatherAmount,10,100,5,20,n->s.weatherAmount=n),
                new Toggle("Aurora","Northern lights at night and in the End",()->s.aurora,()->s.aurora=!s.aurora),
                new Toggle("Sky tint","A wash of color over the sky",()->s.skyTint,()->s.skyTint=!s.skyTint),
                new Stepper("Tint strength","Percent",()->s.skyStrength,5,100,5,20,n->s.skyStrength=n),
                new Swatch("Tint color","Strongest at the horizon",()->s.skyColor,n->s.skyColor=n))),
            new Category("Block Highlight",id("visuals"),()->s.blockGlide,List.of(
                new Toggle("Block Highlight","Glides between blocks and fills up while you mine",()->s.blockGlide,()->s.blockGlide=!s.blockGlide),
                new Swatch("Color","Used when Rainbow is off",()->s.highlightColor,n->s.highlightColor=n))),
            new Category("Crosshair",id("visuals"),()->s.crosshair,List.of(
                new Toggle("Crosshair","In place of the game's own",()->s.crosshair,()->s.crosshair=!s.crosshair),
                pick("Style","Cross, dot, circle or corners",Fx.CROSSES,()->s.crossStyle,n->s.crossStyle=n),
                new Stepper("Size","Length of the lines",()->s.crossSize,1,12,1,3,n->s.crossSize=n),
                new Stepper("Gap","Free space in the middle",()->s.crossGap,0,10,1,3,n->s.crossGap=n),
                new Toggle("Recharge","Opens after a hit and closes when ready again",()->s.crossMoves,()->s.crossMoves=!s.crossMoves),
                new Swatch("Color","Used when Rainbow is off",()->s.crossColor,n->s.crossColor=n))),
            new Category("Freelook",id("camera"),()->s.freelook,List.of(
                new Toggle("Freelook","Hold "+Shortcuts.label(settings.shortcuts[Shortcuts.FREELOOK])+" to look around you. Change the key in Keybinds",()->s.freelook,()->s.freelook=!s.freelook))),
            new Category("Zoom",id("visuals"),()->s.zoom,List.of(
                new Toggle("Zoom","Hold "+Shortcuts.label(settings.shortcuts[Shortcuts.ZOOM])+", scroll to go further. Change the key in Keybinds",()->s.zoom,()->s.zoom=!s.zoom),
                new Stepper("Strength","Times closer",()->s.zoomLevel,2,10,1,2,n->s.zoomLevel=n))),
            new Category("Low Health",id("visuals"),()->s.pulse,List.of(
                new Toggle("Low Health","A red heartbeat around the screen",()->s.pulse,()->s.pulse=!s.pulse),
                new Stepper("Starts at","Health points, 20 is full",()->s.pulseAt,1,20,1,4,n->s.pulseAt=n))),
            new Category("FreeCam",id("camera"),camera::active,List.of(
                new Action("FreeCam",camera.active() ? "Detached · "+Shortcuts.label(settings.shortcuts[1])+" returns" : "Fly the view, your body stays put",
                    camera.active() ? "Return" : "Detach",true,()->{ camera.toggle(client); close(); }),
                new Stepper("Speed","Flight speed · Sprint for 3×",()->s.speed,1,50,1,5,n->s.speed=n),
                new Toggle("Scroll speed","The wheel makes it faster or slower",()->s.camScroll,()->s.camScroll=!s.camScroll),
                new Toggle("Stay when hit","Damage doesn't end it, you only get a notice",()->s.camStay,()->s.camStay=!s.camStay))),
            new Category("Keybinds",id("display"),()->false,shortcutRows(s)),
            new Category("Menu",id("display"),()->false,List.of(
                new Action("Defaults","Reset every setting. Configs, themes and waypoints stay",confirm.equals("defaults") ? "Sure?" : "Reset",false,
                    ()->sure("defaults",()->{ s.copyFrom(new Settings()); s.allOff(); loaded=""; message="Settings reset";
                        Notifications.post(Notifications.Kind.WARNING,"Settings reset","Every setting is back to its default"); })))),
            new Category("Config Center",id("display"),()->false,presetRows(s)),
            new Category("Theme",id("display"),()->false,themeRows(s)),
            new Category("Interface",id("display"),()->false,interfaceRows(s)),
            new Category("Notifications",id("display"),()->s.notify,notificationRows(s)),
            new Category("HUD",id("display"),()->false,hudRows(s)));
        // Loaded into an open game, the PvP tools are missing the hooks they get when Minecraft starts with the mod.
        return !Live.on ? all : all.stream().map(c->!Settings.panelOf(c.name()).equals("PvP") ? c : new Category(c.name(),c.icon(),()->false,
            List.of(new Action("Needs a restart","Loads when Minecraft starts with Foundation installed","Not loaded",false,null)))).toList();
    }

    /** Structure Detector card: where the seed comes from, what was found, and whether the Base Finder skips it. */
    private List<Row> structureRows(Settings s) {
        var found=structures.sites;
        long exact=found.stream().filter(x->x.status()==StructureDetector.Status.EXACT || x.status()==StructureDetector.Status.SEEN).count();
        String summary=!s.structures ? "Off" : found.isEmpty() ? "None yet" : found.size()+" · "+exact+" confirmed";
        String nearest="None", where="Nothing in range";
        if (!found.isEmpty() && client!=null && client.player!=null) {
            var n=found.getFirst();
            int m=(int)Math.round(Math.sqrt(client.player.getBlockPos().getSquaredDistance(n.center())));
            nearest=n.name();
            where=m+"m "+Overlay.compass(client.player.getX(),client.player.getZ(),n.center())+" · "+n.status().title;
        }
        String shown=nearest;
        boolean local=client!=null && client.getServer()!=null;
        String seedText=local ? "This world's own seed" : s.seed.isBlank() ? "Copy a seed, then Paste" : "Seed "+s.seed;
        var seedPills=new ArrayList<Pill>();
        if (!local) {
            seedPills.add(new Pill("Paste",true,()->{
                var clip=client.keyboard.getClipboard().strip();
                if (clip.isEmpty() || clip.length()>64) message="Clipboard has no seed";
                else { s.seed=clip; message="Seed set"; }
            }));
            if (!s.seed.isBlank()) seedPills.add(new Pill("Clear",false,()->s.seed=""));
        }
        return List.of(
            new Toggle("Structure Detector","Villages, trial chambers, dungeons and more",()->s.structures,()->s.structures=!s.structures),
            new Pills("Seed",seedText,seedPills),
            new Toggle("Exact in singleplayer","Read real structures from your own world",()->s.exactStructures,()->s.exactStructures=!s.exactStructures),
            new Toggle("Ignore in Base Finder","Clues inside structures don't count",()->s.ignoreStructures,()->s.ignoreStructures=!s.ignoreStructures),
            new Stepper("Range","Search radius in blocks",()->s.structureRange,64,1024,32,128,n->s.structureRange=n),
            new Toggle("Outlines","Draw each structure's bounds",()->s.structureMarks,()->s.structureMarks=!s.structureMarks),
            new Toggle("Names","Name and distance over each one that is sure",()->s.structureNames,()->s.structureNames=!s.structureNames),
            new Swatch("Color","Structure outlines",()->s.structureColor,n->s.structureColor=n),
            new Choice("Found",structures.source,()->summary,null,null),
            new Choice("Nearest",where,()->shown,null,null));
    }

    // ---------------------------------------------------------------- AutoBuild workspace

    private void workspace(int pad,int top) {
        var tr=textRenderer;
        var p=builder.plan();
        int bottom=vh-pad-28;
        int avail=vw-2*pad;
        int rightW=Math.max(176,Math.min(268,avail*42/100));
        int leftW=avail-rightW-GAP;
        int x=pad, h=bottom-top;
        clipTop=0; clipBottom=vh;

        // Preview card.
        glass(g,x,top,leftW,h,Math.max(6,RADIUS));
        String[] tabs={"View","Items","Boxes"};
        int tx=x+10;
        int segW=0;
        for (int i=0;i<3;i++) segW+=Math.min(width(tr,tabs[i],STRONG)+20,(leftW-28)/3)+2;
        panel(g,tx-2,top+8,segW+2,19,9,alpha(ELEVATED,0xd0));
        for (int i=0;i<3;i++) {
            int bw=Math.min(width(tr,tabs[i],STRONG)+20,(leftW-28)/3), mode=i;
            float hv=anim.to("tab"+i,in(tx,top+9,bw,17) ? 1 : 0,Motion.HOVER);
            float sel=anim.to("tabsel"+i,view==i ? 1 : 0,Motion.TOGGLE);
            if (sel>0) panel(g,tx,top+9,bw,17,8,alpha(ACCENT,(int)(0x50*sel)));
            else if (hv>0) panel(g,tx,top+9,bw,17,8,alpha(WHITE,(int)(14*hv)));
            centered(g,tr,tabs[i],STRONG,tx+bw/2,top+14,view==i ? TEXT : p==null ? MUTED : mix(SUB,TEXT,hv));
            if (p!=null) hit(tx,top+9,bw,17,()->{ view=mode; listScroll=0; },null);
            tx+=bw+2;
        }
        if (p!=null && tx+width(tr,p.size(),MONO)<=x+leftW-10)
            text(g,tr,p.size(),MONO,x+leftW-10-width(tr,p.size(),MONO),top+15,SUB);
        int vx=x+8, vy=top+34, vwid=leftW-16, vhgt=h-42;
        panel(g,vx,vy,vwid,vhgt,7,alpha(BG,0xc0));
        stroke(g,vx,vy,vwid,vhgt,7,BORDER);
        viewport=new Hit(vx,vy,vwid,vhgt,null,null);
        if (p==null) {
            float bob=Motion.reduced ? 0 : (float)Math.sin(System.nanoTime()/1e9*1.6)*3;
            glow(g,vx+vwid/2,vy+vhgt/2-18+(int)bob,64,alpha(ACCENT,70));
            icon(g,"automation",vx+vwid/2-12,vy+vhgt/2-30+(int)bob,24,alpha(ACCENT_HI,0xaa));
            centered(g,tr,"No schematic loaded",STRONG,vx+vwid/2,vy+vhgt/2+2,TEXT);
            centered(g,tr,"Import one to preview it here",BODY,vx+vwid/2,vy+vhgt/2+14,SUB);
        } else if (view==0) {
            g.enableScissor(vx+1,vy+1,vx+vwid-1,vy+vhgt-1);
            model.draw(g,p,vx+1,vy+1,vwid-2,vhgt-2);
            g.disableScissor();
            text(g,tr,fit(tr,"DRAG TO ORBIT · SCROLL TO ZOOM",vwid-16,MONO),MONO,vx+8,vy+vhgt-12,MUTED);
        } else list(p,vx+4,vy+4,vwid-8,vhgt-8);

        // Placement card.
        int rx=x+leftW+GAP;
        glass(g,rx,top,rightW,h,Math.max(6,RADIUS));
        text(g,tr,"Placement",STRONG,rx+12,top+9,TEXT);
        text(g,tr,"ANCHOR · ENGINE · PATH",MONO,rx+12,top+21,MUTED);
        hgrad(g,rx+10,top+HEAD,rightW-20,1,alpha(ACCENT,0x70),alpha(ACCENT,0));
        var rows=placementRows(p);
        int listTop=top+HEAD+2, listBottom=top+h-4;
        sideMax=Math.max(0,rows.size()*SLIM-(listBottom-listTop));
        sideGoal=Math.clamp(sideGoal,0,sideMax);
        side=anim.to("side",sideGoal,Motion.SCROLL,sideGoal);
        sideArea=new Hit(rx,listTop,rightW,listBottom-listTop,null,null);
        clipTop=listTop; clipBottom=listBottom;
        g.enableScissor(rx,listTop,rx+rightW,listBottom);
        for (int i=0;i<rows.size();i++) {
            int ry=listTop+i*SLIM-Math.round(side);
            row(rows.get(i),"Placement","w"+i,rx,ry,rightW,SLIM,false);
            if (i<rows.size()-1 && ry+SLIM>listTop) fill(g,rx+12,ry+SLIM-1,rx+rightW-12,ry+SLIM,LINE);
        }
        g.disableScissor();
        if (sideMax>0) scrollbar(g,rx+rightW-3,listTop,listBottom-listTop,side,sideMax,listBottom-listTop,rows.size()*SLIM,0);
        clipTop=0; clipBottom=vh;

        // Action bar with an animated progress line.
        int fy=vh-pad-18;
        fill(g,pad,fy-6,vw-pad,fy-5,LINE);
        float progress=anim.to("progress",p==null ? 0 : builder.percent()/100f,400);
        int px=pad+Math.round((vw-2*pad)*progress);
        if (progress>0) {
            hgrad(g,pad,fy-6,px-pad,1,ACCENT_DEEP,ACCENT);
            glow(g,px,fy-6,18,alpha(ACCENT_HI,builder.running() ? 200 : 90));
        }
        var actions=new ArrayList<Pill>();
        boolean paused=builder.phase()==AutoBuild.Phase.PAUSED;
        if (builder.skipped()>0 && (paused || builder.phase()==AutoBuild.Phase.COMPLETE))
            actions.add(new Pill("Retry skipped",false,()->{ if (builder.retrySkipped()) message=""; }));
        if (builder.running()) actions.add(new Pill("Pause",false,()->builder.pause("Paused")));
        if (paused) actions.add(new Pill("Resume",true,loading ? null : ()->begin(true)));
        if (!builder.busy()) actions.add(new Pill("Start",true,p==null||loading ? null : ()->begin(false)));
        actions.add(new Pill("Cancel",false,loading||p==null ? null : this::cancelBuild));
        int ax=vw-pad;
        for (int i=actions.size()-1;i>=0;i--) {
            var b=actions.get(i);
            int bw=width(tr,b.label(),STRONG)+22;
            ax-=bw;
            float hv=anim.to("act"+b.label(),in(ax,fy,bw,18) ? 1 : 0,Motion.HOVER);
            pill(g,ax,fy,bw,18,b.primary(),hv,b.run()!=null);
            text(g,tr,b.label(),STRONG,ax+11,fy+5,b.run()==null ? MUTED : b.primary() ? on(ACCENT) : TEXT);
            if (b.run()!=null) hit(ax,fy,bw,18,b.run(),null);
            ax-=6;
        }
        String status;
        int color=SUB;
        if (loading) { status="Reading schematic…"; spinner(g,pad+4,fy+9,4,ACCENT_HI); }
        else if (!message.isEmpty()) { status=message; color=WARN; }
        else {
            status=builder.status();
            if (builder.busy() || builder.phase()==AutoBuild.Phase.COMPLETE) status+="   "+builder.progressText();
            String need=builder.missingText();
            if (!need.isEmpty() && builder.running()) { status=need; color=WARN; }
        }
        text(g,tr,fit(tr,status,ax-pad-8-(loading ? 12 : 0),BODY),BODY,pad+(loading ? 12 : 0),fy+5,color);
    }
    private List<Row> placementRows(Plan p) {
        var rows=new ArrayList<Row>();
        rows.add(new Pills("File","",List.of(
            new Pill("Import",p==null,loading ? null : ()->open(false)),
            new Pill("Restore",false,loading ? null : ()->open(true)),
            new Pill("Save",false,p==null||loading ? null : ()->{
                try { p.save(folder,slot); message="Saved to slot "+slot; Notifications.post(Notifications.Kind.SUCCESS,"Schematic saved","Slot "+slot); }
                catch (Exception ex) { message="Save failed · "+ex.getMessage(); }
            }))));
        rows.add(new Choice("Slot","",()->"Slot "+slot+(Plan.exists(folder,slot) ? " ★" : ""),
            ()->slot=slot%8+1,()->slot=(slot+6)%8+1));
        if (p==null) return rows;
        rows.add(new Choice("Engine","",()->p.creative() ? "Creative solo" : "Survival",
            ()->edit(p,p.anchor(),p.rotation(),p.mirror(),!p.creative()),()->edit(p,p.anchor(),p.rotation(),p.mirror(),!p.creative())));
        var pos=p.anchor();
        for (int i=0;i<3;i++) {
            int axis=i;
            int value=i==0 ? pos.getX() : i==1 ? pos.getY() : pos.getZ();
            rows.add(new Stepper("XYZ".substring(i,i+1),"",()->value,i==1 ? -4096 : -30_000_000,i==1 ? 4096 : 30_000_000,1,16,n->{
                var moved=pos.add(axis==0 ? n-value : 0,axis==1 ? n-value : 0,axis==2 ? n-value : 0);
                edit(p,moved,p.rotation(),p.mirror(),p.creative());
            }));
        }
        rows.add(new Choice("Rotation","",()->p.rotation().ordinal()*90+"°",
            ()->edit(p,pos,step(BlockRotation.values(),p.rotation(),1),p.mirror(),p.creative()),
            ()->edit(p,pos,step(BlockRotation.values(),p.rotation(),-1),p.mirror(),p.creative())));
        rows.add(new Choice("Mirror","",()->switch (p.mirror()) { case NONE -> "Off"; case FRONT_BACK -> "X"; case LEFT_RIGHT -> "Z"; },
            ()->edit(p,pos,p.rotation(),step(BlockMirror.values(),p.mirror(),1),p.creative()),
            ()->edit(p,pos,p.rotation(),step(BlockMirror.values(),p.mirror(),-1),p.creative())));
        rows.add(new Action("Anchor","","Move here",false,()->edit(p,client.player.getBlockPos(),p.rotation(),p.mirror(),p.creative())));
        rows.add(new Toggle("Ghost","",()->Overlay.preview,()->Overlay.preview=!Overlay.preview));
        rows.add(new Choice("Box style","",()->settings.boxStyle.title,
            ()->settings.boxStyle=step(Settings.BoxStyle.values(),settings.boxStyle,1),
            ()->settings.boxStyle=step(Settings.BoxStyle.values(),settings.boxStyle,-1)));
        rows.add(new Toggle("Vanilla rules","",()->settings.natural,()->settings.natural=!settings.natural));
        if (!settings.natural) rows.add(new Stepper("Speed","",()->settings.buildSpeed,1,8,1,2,n->settings.buildSpeed=n));
        rows.add(new Toggle("Auto-walk","",()->settings.autoWalk,()->settings.autoWalk=!settings.autoWalk));
        return rows;
    }
    private void list(Plan p,int x,int y,int w,int h) {
        var tr=textRenderer;
        int line=0, slotIndex=0;
        g.enableScissor(x,y,x+w,y+h);
        for (var entry:p.packing().counts().entrySet()) {
            int remaining=entry.getValue(), max=entry.getKey().getMaxCount();
            do {
                int n=view==1 ? remaining : Math.min(remaining,(27-slotIndex%27)*max);
                int v=y+(line-listScroll)*20;
                if (v+18>y && v<y+h) {
                    if (line%2==0) panel(g,x,v,w,19,6,0x0affffff);
                    g.drawItem(new ItemStack(entry.getKey()),x+3,v+1);
                    String name=entry.getKey()==Items.AIR ? "No item" : entry.getKey().getName().getString();
                    int have=view==1 && !p.creative() ? owned(entry.getKey()) : -1;
                    String amount=have>=0 ? have+" / "+n : String.valueOf(n);
                    if (view==2) { String box="BOX "+(1+slotIndex/27); text(g,tr,box,MONO,x+w-6-width(tr,box,MONO),v+6,MUTED); }
                    text(g,tr,fit(tr,name,w-110,BODY),BODY,x+24,v+6,TEXT);
                    int ac=have>=0 && have<n ? WARN : ACCENT_HI;
                    int ax=view==2 ? x+w-70-width(tr,amount,STRONG) : x+w-6-width(tr,amount,STRONG);
                    text(g,tr,amount,STRONG,ax,v+6,ac);
                }
                line++;
                remaining-=n;
                slotIndex+=Math.ceilDiv(n,max);
            } while (remaining>0);
        }
        g.disableScissor();
        listMax=Math.max(0,line-h/20);
        listScroll=Math.min(listScroll,listMax);
    }
    /** How many of an item the player carries, counting the whole inventory. */
    private int owned(Item item) {
        if (client.player==null) return 0;
        int total=0;
        for (var stack:client.player.getInventory().getMainStacks()) if (stack.isOf(item)) total+=stack.getCount();
        return total;
    }

    // ---------------------------------------------------------------- actions

    private void cancelBuild() {
        builder.cancel();
        message="";
        Overlay.preview=false;
    }
    private void begin(boolean resume) {
        if (loading) return;
        message="";
        builder.start(client,resume);
        if (builder.running()) close();
        else message=builder.status();
    }
    private void edit(Plan plan,BlockPos pos,BlockRotation rotation,BlockMirror mirror,boolean creative) {
        if (loading) return;
        try { builder.replace(plan.edit(pos,rotation,mirror,creative)); }
        catch (IllegalArgumentException ex) { message=ex.getMessage(); return; }
        message="";
        Overlay.preview=true;
    }
    private void open(boolean restore) {
        if (loading) return;
        builder.cancel();
        int index=slot;
        var anchor=client.player.getBlockPos().offset(client.player.getHorizontalFacing(),3);
        var level=client.world;
        var c=client;
        String startFolder=settings.lastFolder;
        loading=true;
        cachedCats=null;
        message="";
        CompletableFuture.supplyAsync(()->{
            try {
                if (restore) return Plan.restore(folder,index);
                String file;
                try (var stack=MemoryStack.stackPush()) {
                    var filters=stack.pointers(stack.UTF8("*.schem"),stack.UTF8("*.litematic"),stack.UTF8("*.nbt"));
                    String start=startFolder.isEmpty() ? "" : startFolder+java.io.File.separator;
                    file=TinyFileDialogs.tinyfd_openFileDialog("Import schematic",start,filters,"Minecraft schematics",false);
                }
                return file==null ? null : Plan.load(Path.of(file),anchor);
            } catch (Exception ex) { throw new CompletionException(ex); }
        }).whenComplete((plan,error)->c.execute(()->{
            loading=false;
            cachedCats=null;
            if (error!=null) { message="Import failed · "+(error.getCause()==null ? error : error.getCause()).getMessage(); Notifications.post(Notifications.Kind.ERROR,"Import failed",message); return; }
            if (plan==null || level!=c.world) { message="Import cancelled"; return; }
            builder.replace(plan);
            if (!restore && plan.source().getParent()!=null) settings.lastFolder=plan.source().getParent().toString();
            Overlay.preview=true;
            listScroll=0;
            view=0;
            message="";
            Notifications.post(Notifications.Kind.SUCCESS,"Schematic loaded",plan.source().getFileName().toString());
        }));
    }

    // ---------------------------------------------------------------- input

    private boolean in(int x,int y,int w,int h) { return mx>=x && mx<x+w && my>=y && my<y+h; }
    private void hit(int x,int y,int w,int h,Runnable left,Runnable right) {
        int top=Math.max(y,clipTop), bottom=Math.min(y+h,clipBottom);
        if (bottom>top) hits.add(new Hit(x,top,w,bottom-top,left,right));
    }
    @Override public boolean mouseClicked(Click click,boolean twice) {
        if (shuttingAt!=0 || closingAt!=0) return true;
        double cx=click.x()/k, cy=click.y()/k;
        mx=(int)Math.round(cx); my=(int)Math.round(cy);
        int button=click.button();
        keyboardFocus=false;
        if (button==0 && overDestruct(cx,cy)) {
            if (armedAt==0 || since(armedAt)>=3) armedAt=System.nanoTime();
            else {
                saveBeforeExit();
                shuttingAt=System.nanoTime();
                sessionStopped=true;
                stopTools(client,true);
                hits.clear();
            }
            return true;
        }
        armedAt=0;
        // An open dropdown or picker takes the click, or closes when clicked beside.
        if (dropRow!=null || pickRow!=null) {
            if (typing && (typingFor.equals("hex"))) { typing=false; typingFor="preset"; }
            for (var hit:popupHits) {
                if (!hit.includes(cx,cy)) continue;
                var action=button==0 ? hit.left() : hit.right();
                if (action!=null) action.run();
                return true;
            }
            dropRow=null; pickRow=null;
            return true;
        }
        if (typing && typingFor.equals("num")) applyNumber();
        cachedCats=null;
        typing=false;
        capturing=-1; binding=""; swallowChar=false;
        typingFor="preset";
        if (button!=0 && button!=1) return false;
        if (!workspace && under(cx,cy) instanceof Panel p) {
            STACK.remove(p.name);
            STACK.add(p.name);
            if (cy<p.y+HEADER) {
                held=p; moved=false;
                pressX=cx; pressY=cy;
                grabX=cx-p.x; grabY=cy-p.y;
                if (button==1) { held=null; flip(settings.menuOpen,"panel:"+p.name); }
                return true;
            }
        }
        dragging=button==0 && workspace && view==0 && viewport!=null && viewport.includes(cx,cy) && builder.plan()!=null;
        for (var hit:hits) {
            if (!hit.includes(cx,cy)) continue;
            var action=button==0 ? hit.left() : hit.right();
            if (action==null) continue;
            action.run();
            return true;
        }
        return dragging;
    }
    @Override public boolean mouseReleased(Click click) {
        slider=null; sliderKey="";
        pickDrag=0;
        dragging=false;
        scrolling=null;
        if (held!=null) {
            if (!moved) flip(settings.menuOpen,"panel:"+held.name);
            held=null;
            moved=false;
            return true;
        }
        return super.mouseReleased(click);
    }
    @Override public boolean mouseDragged(Click click,double dx,double dy) {
        double cx=click.x()/k, cy=click.y()/k;
        mx=(int)Math.round(cx); my=(int)Math.round(cy);
        if (pickDrag!=0) { pickAt(cx,cy); return true; }
        if (slider!=null) { slider.accept(cx); return true; }
        if (scrolling!=null) { scrollTo(scrolling,cy); return true; }
        if (held!=null) {
            if (!moved && Math.hypot(cx-pressX,cy-pressY)<4) return true;
            moved=true;
            drop(held,(int)Math.round(cx-grabX),(int)Math.round(cy-grabY));
            return true;
        }
        if (!dragging) return false;
        model.drag(dx,dy);
        return true;
    }
    /** Move a panel there, lining up with the edges of others when close to them. */
    private void drop(Panel p,int x,int y) {
        int bestX=6, bestY=6, toX=x, toY=y;
        for (var o:panels.values()) {
            if (o==p || o.cats.isEmpty()) continue;
            for (int at:new int[]{o.x,o.x+o.w+SPACE,o.x-p.w-SPACE}) if (Math.abs(x-at)<bestX) { bestX=Math.abs(x-at); toX=at; }
            for (int at:new int[]{o.y,o.y+o.h+SPACE}) if (Math.abs(y-at)<bestY) { bestY=Math.abs(y-at); toY=at; }
        }
        // Never off screen, at any size.
        toX=Math.clamp(toX,2,Math.max(2,vw-p.w-2));
        toY=Math.clamp(toY,0,Math.max(0,vh-HEADER-2));
        settings.menuSpots.put(p.name,new int[]{Math.clamp(Math.round(toX*10_000f/vw),0,10_000),Math.clamp(Math.round(toY*10_000f/vh),0,10_000)});
    }
    @Override public boolean mouseScrolled(double x,double y,double dx,double dy) {
        x/=k; y/=k;
        if (dropRow!=null) { dropScroll-=(float)dy*14; return true; }
        if (pickRow!=null) return true;
        if (workspace) {
            if (viewport!=null && viewport.includes(x,y) && builder.plan()!=null) {
                if (view==0) model.zoom(dy);
                else listScroll=Math.clamp(listScroll-(int)Math.signum(dy),0,listMax);
                return true;
            }
            if (sideArea!=null && sideArea.includes(x,y)) { sideGoal=Math.clamp(sideGoal-(float)dy*SLIM,0,sideMax); return true; }
            return false;
        }
        followAt=0;
        if (under(x,y) instanceof Panel p) p.goal=Math.clamp(p.goal-(float)dy*30,0,p.max);
        return true;
    }
    /** Arrow keys walk through the module lines as drawn; Enter switches, right and left open and close. */
    private boolean navigate(int key) {
        if (workspace || focusList.isEmpty()) return false;
        int at=focusList.indexOf(focused);
        switch (key) {
            case GLFW.GLFW_KEY_DOWN -> { focused=focusList.get(at<0 ? 0 : Math.min(focusList.size()-1,at+1)); }
            case GLFW.GLFW_KEY_UP -> { focused=focusList.get(at<0 ? 0 : Math.max(0,at-1)); }
            case GLFW.GLFW_KEY_RIGHT -> { if (at>=0 && !settings.menuOpen.contains(focused)) unfold(focused); }
            case GLFW.GLFW_KEY_LEFT -> { if (at>=0) settings.menuOpen.remove(focused); }
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> {
                if (at<0) return false;
                var m=master(focused);
                if (m!=null) flipper(focused,m).run(); else unfold(focused);
            }
            default -> { return false; }
        }
        keyboardFocus=true;
        follow=focused; followAt=System.nanoTime();
        cachedCats=null;
        return true;
    }
    @Override public boolean keyPressed(net.minecraft.client.input.KeyInput input) {
        if (shuttingAt!=0 || closingAt!=0) return true;
        armedAt=0;
        swallowChar=false;
        int key=input.key();
        if (!binding.isEmpty()) {
            String module=binding;
            binding=""; swallowChar=true; cachedCats=null;
            if (key==GLFW.GLFW_KEY_ESCAPE || key<32 || key>GLFW.GLFW_KEY_LAST) return true;
            if (key==GLFW.GLFW_KEY_DELETE || key==GLFW.GLFW_KEY_BACKSPACE) { settings.moduleKeys.remove(module); message="No key for "+module; return true; }
            for (int i=0;i<settings.shortcuts.length;i++) if (settings.shortcuts[i]==key) { message="Already used by "+Shortcuts.LABELS[i]; return true; }
            for (var e:settings.moduleKeys.entrySet()) if (e.getValue()==key && !e.getKey().equals(module)) { message="Already used by "+e.getKey(); return true; }
            settings.moduleKeys.put(module,key);
            message=module+" · "+Shortcuts.label(key);
            return true;
        }
        if (capturing>=0) {
            int index=capturing, k2=key;
            capturing=-1; cachedCats=null; swallowChar=true;
            if (k2==GLFW.GLFW_KEY_ESCAPE || k2<32 || k2>GLFW.GLFW_KEY_LAST) return true;
            if (k2==GLFW.GLFW_KEY_DELETE || k2==GLFW.GLFW_KEY_BACKSPACE) k2=-1;
            if (k2<0 && index==0) {message="Menu needs a key"; return true;}
            for(int i=0;i<settings.shortcuts.length;i++) if (i!=index && k2>=0 && settings.shortcuts[i]==k2) {
                message="Already used by "+Shortcuts.LABELS[i]; return true;
            }
            for (var e:settings.moduleKeys.entrySet()) if (k2>=0 && e.getValue()==k2) { message="Already used by "+e.getKey(); return true; }
            settings.shortcuts[index]=k2; message=""; return true;
        }
        if (typing && typingFor.equals("num")) {
            switch (key) {
                case GLFW.GLFW_KEY_BACKSPACE -> { if (!numText.isEmpty()) numText=numText.substring(0,numText.length()-1); }
                case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER, GLFW.GLFW_KEY_TAB -> applyNumber();
                case GLFW.GLFW_KEY_ESCAPE -> { numRow=null; numKey=""; numText=""; typing=false; typingFor="preset"; }
                default -> { }
            }
            return true;
        }
        if (typing && typingFor.equals("hex")) {
            switch (key) {
                case GLFW.GLFW_KEY_BACKSPACE -> { if (!hexText.isEmpty()) hexText=hexText.substring(0,hexText.length()-1); }
                case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER, GLFW.GLFW_KEY_ESCAPE -> { typing=false; typingFor="preset"; if (pickRow!=null) hexText=Theme.hex(pickRow.get().getAsInt()).substring(1); }
                default -> { }
            }
            return true;
        }
        if (dropRow!=null || pickRow!=null) {
            if (key==GLFW.GLFW_KEY_ESCAPE) { dropRow=null; pickRow=null; return true; }
        }
        if (typing && typingFor.equals("block")) {
            switch(key) {
                case GLFW.GLFW_KEY_ESCAPE, GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> typing=false;
                case GLFW.GLFW_KEY_BACKSPACE -> {if (!blockQuery.isEmpty()) blockQuery=blockQuery.substring(0,blockQuery.length()-1);}
                default -> {}
            }
            cachedCats=null; return true;
        }
        if (typing && typingFor.equals("theme")) {
            switch (key) {
                case GLFW.GLFW_KEY_BACKSPACE -> { if (!themeName.isEmpty()) themeName=themeName.substring(0,themeName.length()-1); }
                case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> { typing=false; if (!themeName.isBlank()) { message=Theme.save(themeName.strip()); if (message.startsWith("Saved")) themeName=""; } cachedCats=null; }
                case GLFW.GLFW_KEY_ESCAPE -> typing=false;
                default -> { }
            }
            return true;
        }
        if (!workspace && (typing ? typingFor.equals("search") : !query.isEmpty())) switch (key) {
            case GLFW.GLFW_KEY_BACKSPACE -> { if (!query.isEmpty()) query=query.substring(0,query.offsetByCodePoints(query.length(),-1)); return true; }
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> {
                typing=false;
                // Enter on a search goes to the first result.
                if (!focusList.isEmpty()) { focused=focusList.getFirst(); keyboardFocus=true; }
                return true;
            }
            case GLFW.GLFW_KEY_ESCAPE -> { typing=false; if (!query.isEmpty()) { query=""; return true; } return super.keyPressed(input); }
            case GLFW.GLFW_KEY_UP, GLFW.GLFW_KEY_DOWN -> { typing=false; return navigate(key); }
            default -> { return super.keyPressed(input); }
        }
        if (typing && typingFor.equals("waypoint")) {
            switch (key) {
                case GLFW.GLFW_KEY_BACKSPACE -> { if (!wayName.isEmpty()) { wayName=wayName.substring(0,wayName.offsetByCodePoints(wayName.length(),-1)); renamed(); } }
                case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> {
                    typing=false;
                    if (editing!=null) doneEditing(); else saveWaypoint(client.player==null ? null : client.player.getBlockPos(),"Join a world first");
                    cachedCats=null;
                }
                case GLFW.GLFW_KEY_ESCAPE -> typing=false;
                default -> { }
            }
            return true;
        }
        if (typing) {
            switch (key) {
                case GLFW.GLFW_KEY_BACKSPACE -> { if (!presetName.isEmpty()) presetName=presetName.substring(0,presetName.length()-1); }
                case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> { typing=false; savePreset(); cachedCats=null; }
                case GLFW.GLFW_KEY_ESCAPE -> typing=false;
                default -> { }
            }
            return true;
        }
        if (workspace && key==GLFW.GLFW_KEY_BACKSPACE) { page(false); return true; }
        if (!workspace && key==GLFW.GLFW_KEY_TAB) {
            filter=Filter.values()[(filter.ordinal()+1)%Filter.values().length];
            cachedCats=null;
            return true;
        }
        if (navigate(key)) return true;
        return super.keyPressed(input);
    }
}
