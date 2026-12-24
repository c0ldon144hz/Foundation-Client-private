package dev.foundation.game;

import com.google.gson.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.PlayerSkinDrawer;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.LivingEntity;
import net.minecraft.item.*;
import net.minecraft.util.math.*;
import static dev.foundation.game.FieldTools.*;
import static dev.foundation.game.Ui.*;

/**
 * HUD elements. Each one has a {@link Spot}: where it sits (as a fraction of the free room, so it stays on screen at
 * any size and GUI scale), its scale, opacity, corner radius, accent, shadow, border and whether it shows. The same
 * drawing code serves the game and the {@link HudEditor}, which passes {@code sample} to fill empty elements with
 * example data.
 */
final class Hud {
    static final String WATERMARK="watermark", MODULES="modules", COMPASS="compass", TARGET="target", COMBAT="combat",
        FINDS="finds", INVENTORY="inventory", STATUS="status", INFO="info", FLIGHT="flight", NOTIFICATIONS="notifications";
    static final List<String> ORDER=List.of(WATERMARK,MODULES,COMPASS,TARGET,COMBAT,FINDS,INVENTORY,STATUS,INFO,FLIGHT,NOTIFICATIONS);
    static String title(String id) {
        return switch (id) {
            case WATERMARK -> "Watermark"; case MODULES -> "Active modules"; case COMPASS -> "Compass"; case TARGET -> "Target HUD";
            case COMBAT -> "Combat status"; case FINDS -> "Discoveries"; case INVENTORY -> "Inventory"; case STATUS -> "Task status";
            case INFO -> "Info strip"; case FLIGHT -> "Flight HUD"; default -> "Notifications";
        };
    }
    static boolean known(String id) { return ORDER.contains(id); }

    static final class Spot {
        float x, y;
        int scale=100, opacity=100, radius=-1, accent=0;
        boolean shadow=true, border=true, visible=true;
        Spot() {}
        Spot(float x,float y) { this.x=x; this.y=y; }
        Spot copy() {
            var s=new Spot(x,y);
            s.scale=scale; s.opacity=opacity; s.radius=radius; s.accent=accent; s.shadow=shadow; s.border=border; s.visible=visible;
            return s;
        }
        static Spot read(JsonObject o) {
            var s=new Spot();
            s.x=fraction(o,"x"); s.y=fraction(o,"y");
            s.scale=number(o,"scale",100,50,200); s.opacity=number(o,"opacity",100,20,100);
            s.radius=number(o,"radius",-1,-1,14); s.accent=o.has("accent") ? number(o,"accent",0,Integer.MIN_VALUE,Integer.MAX_VALUE) : 0;
            s.shadow=flag(o,"shadow",true); s.border=flag(o,"border",true); s.visible=flag(o,"visible",true);
            return s;
        }
        private static float fraction(JsonObject o,String k) {
            try { var e=o.get(k); return e!=null && e.isJsonPrimitive() ? Math.clamp(e.getAsFloat(),0f,1f) : 0; } catch (RuntimeException ex) { return 0; }
        }
        private static int number(JsonObject o,String k,int fallback,int min,int max) {
            try { var e=o.get(k); return e!=null && e.isJsonPrimitive() ? (int)Math.clamp(e.getAsLong(),min,max) : fallback; } catch (RuntimeException ex) { return fallback; }
        }
        private static boolean flag(JsonObject o,String k,boolean fallback) {
            var e=o.get(k); return e!=null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isBoolean() ? e.getAsBoolean() : fallback;
        }
    }
    static Spot defaults(String id) {
        var s=switch (id) {
            case WATERMARK -> new Spot(0,0);
            case MODULES -> new Spot(1,0);
            case COMPASS -> new Spot(.5f,.075f);
            case TARGET -> new Spot(.5f,.64f);
            case COMBAT -> new Spot(1,.45f);
            case FINDS -> new Spot(0,.2f);
            case INVENTORY -> new Spot(0,.72f);
            case STATUS -> new Spot(.5f,.84f);
            case INFO -> new Spot(0,1);
            case FLIGHT -> new Spot(.5f,.74f);
            default -> new Spot(1,1);
        };
        if (id.equals(INVENTORY)) s.visible=false;
        return s;
    }
    static Spot spot(String id) { return settings.hud.computeIfAbsent(id,Hud::defaults); }
    static void reset(String id) { settings.hud.put(id,defaults(id)); }
    static void resetAll() { settings.hud.clear(); }

    /** Room kept free at the screen edges. */
    static final int M=6;
    /** Size of each element drawn last, in its own scaled pixels, and where it ended up on screen. */
    private static final Map<String,int[]> SIZE=new HashMap<>(), BOUNDS=new HashMap<>();
    static int[] bounds(String id) { return BOUNDS.get(id); }
    static int[] size(String id) { return SIZE.getOrDefault(id,ZERO); }
    private static final int[] ZERO={0,0};
    private static final Motion.Tweens T=new Motion.Tweens();
    /** Size of the element just drawn. */
    private static int rw, rh;
    /** Look of the element being drawn. */
    private static Spot cur=new Spot();
    private static int accent, radius;

    static boolean active(String id) {
        var s=settings;
        return switch (id) {
            case COMPASS -> s.compass;
            case TARGET -> s.targetHud && !Live.on;
            case COMBAT -> !Live.on && (s.trigger && s.triggerHud || s.aim && s.aimHud || s.tap && s.tapHud || s.anchorMacro && s.anchorHud
                || s.autoCrystal && s.crystalHud || s.autoTotem && s.totemHud);
            case FINDS -> s.cards && !finder.visible.isEmpty();
            case STATUS -> camera.active() || eater.active() || navigator.active() || hunt.active() || digger.busy() || builder.busy() || queue.busy();
            case INFO -> s.infoStrip;
            case FLIGHT -> s.elytraFx && s.flightHud && MinecraftClient.getInstance().player!=null && MinecraftClient.getInstance().player.isGliding();
            default -> true;
        };
    }
    /** Where an element's top left corner goes, in its scaled pixels, given the screen in those pixels. */
    static int[] place(String id,int vw,int vh) {
        var s=spot(id);
        var size=size(id);
        int x=M+Math.round(s.x*Math.max(0,vw-2*M-size[0])), y=M+Math.round(s.y*Math.max(0,vh-2*M-size[1]));
        return new int[]{x,y};
    }

    /** Draw every element. {@code sample} fills them with example data and shows those that are off. */
    static void render(MinecraftClient c,DrawContext g,int w,int h,boolean sample) { render(c,g,w,h,sample,false); }
    /** In the editor, hidden elements still show, faintly, so they can be found and switched back on. */
    static void render(MinecraftClient c,DrawContext g,int w,int h,boolean sample,boolean editor) {
        var tr=c.textRenderer;
        var m=g.getMatrices();
        float base=opacity;
        for (var id:ORDER) {
            if (id.equals(NOTIFICATIONS)) continue;
            var s=spot(id);
            boolean want=(s.visible || editor) && (sample || active(id));
            float show=T.to("show"+id,want ? 1 : 0,want ? Motion.NOTE_IN : 1,0);
            if (!want) { T.set("show"+id,0); BOUNDS.remove(id); continue; }
            float k=s.scale/100f;
            int vw=Math.round(w/k), vh=Math.round(h/k);
            var at=place(id,vw,vh);
            cur=s; accent=s.accent!=0 ? (s.accent|0xff000000) : ACCENT; radius=s.radius>=0 ? s.radius : Math.min(RADIUS,10);
            m.pushMatrix();
            m.scale(k,k);
            opacity=base*show*s.opacity/100f*(s.visible ? 1 : .35f);
            rw=rh=0;
            draw(c,g,tr,id,at[0],at[1],vw,vh,sample);
            m.popMatrix();
            opacity=base;
            SIZE.put(id,new int[]{rw,rh});
            if (rw>0 && rh>0) BOUNDS.put(id,new int[]{Math.round(at[0]*k),Math.round(at[1]*k),Math.max(1,Math.round(rw*k)),Math.max(1,Math.round(rh*k))});
            else BOUNDS.remove(id);
        }
    }
    private static void draw(MinecraftClient c,DrawContext g,TextRenderer tr,String id,int x,int y,int vw,int vh,boolean sample) {
        switch (id) {
            case WATERMARK -> watermark(c,g,tr,x,y,sample);
            case MODULES -> modules(g,tr,x,y,sample);
            case COMPASS -> compass(c,g,tr,x,y,vw);
            case TARGET -> target(c,g,tr,x,y,sample);
            case COMBAT -> combat(g,tr,x,y,sample);
            case FINDS -> finds(c,g,tr,x,y,sample);
            case INVENTORY -> inventory(c,g,tr,x,y,sample);
            case STATUS -> status(g,tr,x,y,vw,sample);
            case INFO -> info(c,g,tr,x,y,sample);
            case FLIGHT -> flight(c,g,tr,x,y,sample);
            default -> { }
        }
    }
    /** The element's surface, following its own shadow, border, radius and the theme's opacity. */
    private static void box(DrawContext g,int x,int y,int w,int h) {
        if (cur.shadow) shadow(g,x,y+2,w,h,Math.min(12,4+h/5),.55f*SHADOW);
        panel(g,x,y,w,h,radius,alpha(PANEL,Math.round(255*SURFACE)));
        if (!lite && h>14) vgrad(g,x+Math.max(1,radius/2),y+1,x+w-Math.max(1,radius/2),y+Math.min(h-1,14),0x0affffff,0);
        if (cur.border) stroke(g,x,y,w,h,radius,BORDER);
    }
    private static final Map<Item,ItemStack> STACKS=new IdentityHashMap<>();
    /** One shared stack per item, so cards don't allocate every frame. */
    static ItemStack stack(Item item) { return STACKS.computeIfAbsent(item,ItemStack::new); }
    private static void item(DrawContext g,ItemStack stack,int x,int y,float size) {
        if (stack.isEmpty() || opacity<.5f) return;
        var m=g.getMatrices();
        m.pushMatrix();
        m.translate(x,y);
        m.scale(size/16f,size/16f);
        g.drawItem(stack,0,0);
        m.popMatrix();
    }

    // ------------------------------------------------------------------ watermark

    private static long fpsChanged;
    private static int lastFps;
    private static void watermark(MinecraftClient c,DrawContext g,TextRenderer tr,int x,int y,boolean sample) {
        var s=settings;
        int fps=c.getCurrentFps();
        if (fps!=lastFps) { lastFps=fps; fpsChanged=System.nanoTime(); }
        String fpsText=String.valueOf(Math.round(T.to("wmfps",fps,300,fps)));
        int ping=sample ? 24 : ping(c);
        String pingText=String.valueOf(Math.round(T.to("wmping",ping,300,ping)));
        var now=java.time.LocalTime.now();
        String time=two(now.getHour())+":"+two(now.getMinute());
        String name=c.getSession().getUsername();
        int h=18, pad=7;
        int width=pad+11+5+width(tr,"Foundation Client 1.0",STRONG)+pad;
        if (s.wmFps) width+=9+width(tr,fpsText,STRONG)+3+width(tr,"FPS",MONO);
        if (s.wmPing) width+=9+width(tr,pingText,STRONG)+3+width(tr,"MS",MONO);
        if (s.wmTime) width+=9+width(tr,time,STRONG);
        if (s.wmName) width+=9+width(tr,name,BODY);
        box(g,x,y,width,h);
        if (!lite) glow(g,x+pad+5,y+9,22,alpha(accent,60));
        icon(g,"logo",x+pad,y+4,10,accent);
        int at=x+pad+16;
        text(g,tr,"Foundation Client 1.0",STRONG,at,y+5,TEXT);
        at+=width(tr,"Foundation Client 1.0",STRONG);
        float fresh=1-Motion.progress(fpsChanged,400);
        if (s.wmFps) at=part(g,tr,at,y,fpsText,"FPS",mix(TEXT,accent,.35f*fresh));
        if (s.wmPing) at=part(g,tr,at,y,pingText,"MS",ping>150 ? WARN : TEXT);
        if (s.wmTime) at=part(g,tr,at,y,time,"",TEXT);
        if (s.wmName) { fill(g,at+4,y+5,at+5,y+13,LINE); text(g,tr,name,BODY,at+9,y+5,SUB); }
        rw=width; rh=h;
    }
    private static int part(DrawContext g,TextRenderer tr,int at,int y,String value,String unit,int color) {
        fill(g,at+4,y+5,at+5,y+13,alpha(WHITE,0x22));
        at+=9;
        text(g,tr,value,STRONG,at,y+5,color);
        at+=width(tr,value,STRONG);
        if (!unit.isEmpty()) { text(g,tr,unit,MONO,at+3,y+6,SUB); at+=3+width(tr,unit,MONO); }
        return at;
    }
    static int ping(MinecraftClient c) {
        if (c.getNetworkHandler()==null || c.player==null) return 0;
        var entry=c.getNetworkHandler().getPlayerListEntry(c.player.getUuid());
        return entry==null ? 0 : entry.getLatency();
    }

    // ------------------------------------------------------------------ active module list

    private static final ArrayList<String> LIST=new ArrayList<>();
    private static final Set<String> SAMPLE_ON=Set.of("Auto Totem","TriggerBot","Base Finder","AimAssist","Waypoints","Auto Tool");
    private static String label(Modules.Module m) {
        String mode=settings.listModes ? m.mode().get() : "";
        return mode.isEmpty() ? m.name() : m.name()+" "+mode;
    }
    /** One module's line in the list, kept from frame to frame. */
    private static final class Line {
        final Modules.Module m;
        final String key;
        String mode="";
        int wide, x, top, color;
        float in;
        Line(Modules.Module m) { this.m=m; key="ml"+m.name(); }
    }
    private static List<Line> lines=List.of();
    private static final ArrayList<Line> SHOWING=new ArrayList<>();
    private static final Comparator<Line> WIDEST=Comparator.comparingInt((Line l)->-l.wide).thenComparing(l->l.m.name());
    private static void modules(DrawContext g,TextRenderer tr,int x,int y,boolean sample) {
        var s=settings;
        if (lines.isEmpty()) lines=Modules.ALL.stream().map(Line::new).toList();
        SHOWING.clear();
        int extra=10+(s.listBars ? 3 : 0), widest=0;
        for (var l:lines) {
            boolean on=sample ? SAMPLE_ON.contains(l.m.name()) : Modules.available(l.m) && l.m.on().getAsBoolean();
            float v=T.to(l.key,on ? 1 : 0,on ? Motion.NOTE_IN : Motion.NOTE_OUT,0);
            if (v<=.01f) continue;
            l.in=Motion.easeOutCubic(v);
            l.mode=s.listModes ? l.m.mode().get() : "";
            l.wide=width(tr,l.m.name(),STRONG)+(l.mode.isEmpty() ? 0 : 4+width(tr,l.mode,BODY))+extra;
            widest=Math.max(widest,l.wide);
            SHOWING.add(l);
        }
        if (SHOWING.isEmpty()) return;
        SHOWING.sort(WIDEST);
        boolean right=s.listAlign==2 || (s.listAlign==0 && cur.x>.5f);
        int rowH=12, gap=s.listSpacing, n=SHOWING.size();
        float ly=y;
        double t=System.nanoTime()/1e9;
        float base=opacity;
        int accent2=cur.accent!=0 ? mix(accent,0xff000000,.35f) : ACCENT_DEEP;
        for (int i=0;i<n;i++) {
            var l=SHOWING.get(i);
            int slide=Math.round(Motion.slide((1-l.in)*(l.wide+8)));
            l.x=right ? x+widest-l.wide+slide : x-slide;
            l.top=Math.round(ly);
            float phase=n<2 ? 0 : i/(float)(n-1);
            if (!Motion.reduced) phase=(float)(.5+.5*Math.sin((phase*2-t*.6)*Math.PI*.5+1));
            l.color=s.listGradient ? mix(accent,accent2,phase) : TEXT;
            ly+=(rowH+gap)*l.in;
        }
        // Each kind of thing in one go, so the game can draw it together.
        if (s.listBackground) for (var l:SHOWING) { opacity=base*l.in; panel(g,l.x,l.top,l.wide,rowH,Math.min(radius,3),alpha(PANEL,Math.round(200*SURFACE))); }
        if (s.listBars) for (var l:SHOWING) { opacity=base*l.in; fill(g,right ? l.x+l.wide-2 : l.x,l.top+1,right ? l.x+l.wide : l.x+2,l.top+rowH-1,l.color); }
        for (var l:SHOWING) {
            opacity=base*l.in;
            int tx=l.x+5+(s.listBars && !right ? 3 : 0);
            text(g,tr,l.m.name(),STRONG,tx,l.top+2,l.color);
            if (!l.mode.isEmpty()) text(g,tr,l.mode,BODY,tx+width(tr,l.m.name(),STRONG)+4,l.top+2,SUB);
        }
        opacity=base;
        rw=widest; rh=Math.max(1,Math.round(ly-y-gap));
    }

    // ------------------------------------------------------------------ target HUD

    private static LivingEntity shown;
    private static float lastHealth=-1;
    private static long flashAt;
    private static int lastId=Integer.MIN_VALUE;
    private static void target(MinecraftClient c,DrawContext g,TextRenderer tr,int x,int y,boolean sample) {
        LivingEntity e=sample ? c.player : controller.target;
        boolean present=e!=null && e.isAlive() && !e.isRemoved();
        if (present) shown=e;
        float vis=T.to("tgt",present ? 1 : 0,present ? Motion.NOTE_IN : Motion.NOTE_OUT,0);
        if (vis<=.01f || shown==null) { if (!present) shown=null; return; }
        e=shown;
        float max=Math.max(1,e.getMaxHealth()), health=e.getHealth(), hp=Math.clamp(health/max,0,1);
        if (e.getId()!=lastId) { lastId=e.getId(); lastHealth=health; T.set("tgthp",hp); T.set("tgttrail",hp); }
        if (health<lastHealth-.01f) flashAt=System.nanoTime();
        lastHealth=health;
        float bar=T.to("tgthp",hp,250,hp);
        // The lighter trail waits and then follows, so a hit reads as a chunk falling away.
        float trail=T.to("tgttrail",hp,700,Motion.Ease.IN_OUT_QUINT,hp);
        float flash=flashAt==0 ? 0 : 1-Motion.easeOutCubic(Motion.progress(flashAt,320));
        String effects="";
        if (settings.showEffects) {
            var b=new StringBuilder(e.isBlocking() ? "Blocking" : "");
            for (var effect:e.getStatusEffects()) {
                if (!b.isEmpty()) b.append(" · ");
                b.append(effect.getEffectType().value().getName().getString());
                if (effect.getAmplifier()>0) b.append(" ").append(effect.getAmplifier()+1);
            }
            effects=b.toString();
        }
        int w=150, h=effects.isEmpty() ? 48 : 58;
        var m=g.getMatrices();
        m.pushMatrix();
        float grow=Motion.reduced ? 1 : .94f+.06f*Motion.easeOutCubic(vis);
        m.translate(x+w/2f,y+h/2f);
        m.scale(grow,grow);
        m.translate(-(x+w/2f),-(y+h/2f));
        float base=opacity;
        opacity=base*vis;
        box(g,x,y,w,h);
        if (flash>0) stroke(g,x,y,w,h,radius,alpha(ERROR,Math.round(200*flash)));
        int tint=cur.accent!=0 ? accent : settings.targetTint;
        // Head, with rounded corners.
        int hx=x+8, hy=y+9, hs=30;
        panel(g,hx,hy,hs,hs,7,alpha(ELEVATED,0xff));
        if (e instanceof AbstractClientPlayerEntity p) PlayerSkinDrawer.draw(g,p.getSkin(),hx,hy,hs);
        else {
            var egg=net.minecraft.item.SpawnEggItem.forEntity(e.getType());
            if (egg!=null) item(g,stack(egg),hx+5,hy+5,20);
            else centered(g,tr,e.getName().getString().substring(0,1),TITLE,hx+hs/2,hy-8,TEXT);
        }
        if (flash>0) panel(g,hx,hy,hs,hs,7,alpha(ERROR,Math.round(110*flash)));
        mask(g,hx,hy,hs,hs,7,alpha(PANEL,Math.round(255*SURFACE)));
        stroke(g,hx,hy,hs,hs,7,alpha(tint,0x60));
        // Name and health.
        int tx=x+46, tw=w-54;
        String hpText=String.format(Locale.ROOT,"%.1f",health);
        int hpW=width(tr,hpText,STRONG);
        text(g,tr,fit(tr,e.getName().getString(),tw-hpW-8,STRONG),STRONG,tx,y+8,TEXT);
        text(g,tr,hpText,STRONG,x+w-8-hpW,y+8,mix(ERROR,GOOD,hp));
        int by=y+20;
        panel(g,tx,by,tw,5,2,TRACK);
        int trailW=Math.round(tw*Math.max(trail,bar)), barW=Math.round(tw*bar);
        if (trailW>barW) panel(g,tx,by,trailW,5,2,alpha(mix(ERROR,WHITE,.35f),0xb0));
        if (barW>2) { panel(g,tx,by,barW,5,2,mix(ERROR,tint,Math.min(1,hp*1.6f))); if (!lite) fill(g,tx+2,by+1,tx+barW-2,by+2,0x30ffffff); }
        float absorb=e.getAbsorptionAmount();
        if (absorb>0) {
            int aw=Math.round(tw*Math.clamp(absorb/max,0,1));
            panel(g,tx,by+6,aw,2,1,0xffffd166);
        }
        // Armor and held items, and the distance.
        int ix=tx;
        if (opacity>.5f) for (var slot:SLOTS) {
            var stack=e.getEquippedStack(slot);
            if (stack.isEmpty()) continue;
            item(g,stack,ix,y+31,10);
            ix+=12;
        }
        if (ix==tx) text(g,tr,e.getArmor()+" armor",BODY,tx,y+32,SUB);
        String far=c.player==null || sample ? "3.2m" : String.format(Locale.ROOT,"%.1fm",c.player.distanceTo(e));
        right(g,tr,far,MONO,x+w-8,y+33,SUB);
        if (!effects.isEmpty()) text(g,tr,fit(tr,effects,w-16,BODY),BODY,x+8,y+45,SUB);
        opacity=base;
        m.popMatrix();
        rw=w; rh=h;
    }
    private static final EquipmentSlot[] SLOTS={EquipmentSlot.HEAD,EquipmentSlot.CHEST,EquipmentSlot.LEGS,EquipmentSlot.FEET,EquipmentSlot.MAINHAND,EquipmentSlot.OFFHAND};

    // ------------------------------------------------------------------ cards

    /** Shared status card: icon tile, title, status, and two lines of detail. 168 by 52. */
    static void stat(DrawContext g,TextRenderer tr,int x,int y,int w,Item icon,String title,int tint,String status,String counts,String detail) {
        int h=52;
        box(g,x,y,w,h);
        panel(g,x+3,y+8,2,h-16,1,tint);
        panel(g,x+9,y+7,22,22,6,alpha(tint,0x22));
        stroke(g,x+9,y+7,22,22,6,alpha(tint,0x3a));
        item(g,stack(icon),x+12,y+10,16);
        text(g,tr,fit(tr,title,w-46,STRONG),STRONG,x+37,y+8,tint);
        text(g,tr,fit(tr,status,w-46,BODY),BODY,x+37,y+19,settings.textColor);
        fill(g,x+9,y+33,x+w-9,y+34,LINE);
        text(g,tr,fit(tr,counts+(detail.isEmpty() ? "" : "  ·  "+detail),w-18,BODY),BODY,x+9,y+39,alpha(settings.textColor,0xb8));
    }
    private static int cardY;
    private static void card(DrawContext g,TextRenderer tr,int x,Item icon,String title,int tint,String status,String counts,String detail) {
        stat(g,tr,x,cardY,158,icon,title,cur.accent!=0 ? accent : tint,status,counts,detail);
        cardY+=56;
    }
    private static void combat(DrawContext g,TextRenderer tr,int x,int y,boolean sample) {
        var s=settings;
        cardY=y;
        if (sample && !active(COMBAT)) {
            card(g,tr,x,Items.IRON_SWORD,"TriggerBot",s.triggerColor,"Ready","No target","Classic · 3t · Auto");
            card(g,tr,x,Items.TOTEM_OF_UNDYING,"Auto Totem",s.totemTint,"Holding","0 used · 0 refills · 4 left","Classic · 20 HP · 2t");
        } else {
            if (s.trigger && s.triggerHud) card(g,tr,x,Items.IRON_SWORD,"TriggerBot",s.triggerColor,melee.triggerState,Melee.preview(melee.triggerTarget),
                Settings.triggerModes[s.triggerMode]+" · "+s.reaction+"t · "+(s.shortcuts[8]<0 ? "Auto" : Shortcuts.label(s.shortcuts[8])));
            if (s.aim && s.aimHud) card(g,tr,x,Items.SPYGLASS,"AimAssist",s.aimColor,melee.aimState,Melee.preview(melee.aimTarget),
                Settings.aimModes[s.aimMode]+" · "+s.aimRange+"m · "+s.aimFov+"°");
            if (s.tap && s.tapHud) card(g,tr,x,Items.DIAMOND_BOOTS,"WTap",s.tapColor,melee.tapState,melee.taps+" interrupts",
                Settings.tapModes[s.tapMode]+" · "+s.tapLength+"t release");
            if (s.anchorMacro && s.anchorHud) card(g,tr,x,Items.RESPAWN_ANCHOR,"Anchor Macro",s.anchorTint,anchor.status,anchor.prediction,
                anchor.placed+" placed · "+anchor.hits+" hits · "+anchor.deflected+" deflects");
            if (s.autoCrystal && s.crystalHud) card(g,tr,x,Items.END_CRYSTAL,"Auto Crystal",s.attackTint,combat.status,
                combat.placements+" placed · "+combat.hits+" hits · "+combat.pairs+" pairs","Down "+combat.deaths+" · Place "+combat.placeWait+"t · Hit "+combat.hitWait+"t");
            if (s.autoTotem && s.totemHud) card(g,tr,x,Items.TOTEM_OF_UNDYING,"Auto Totem",s.totemTint,totem.status,
                totem.pops+" used · "+totem.swaps+" refills · "+totem.remaining+" left",(s.totemMode==Settings.TotemMode.SILENT ? "Silent" : "Classic")+" · "+s.totemHealth+" HP · "+s.totemDelay+"t");
        }
        rw=cardY>y ? 158 : 0; rh=Math.max(0,cardY-y-4);
    }
    private static List<Finder.Discovery> cardsFrom=List.of(), cards=List.of();
    /** Results in the order the cards show them. The scanner lists them nearest first. */
    private static List<Finder.Discovery> cards(Settings s) {
        if (s.cardSort==0) return finder.visible;
        if (cardsFrom!=finder.visible) {
            cardsFrom=finder.visible;
            cards=cardsFrom.stream().sorted(Comparator.comparingInt(Finder.Discovery::score).reversed()).toList();
        }
        return cards;
    }
    /** How far above or below, left out when it is about level. */
    static String level(int dy) { return Math.abs(dy)<4 ? "" : dy>0 ? "  ·  "+dy+" up" : "  ·  "+-dy+" down"; }
    private static void finds(MinecraftClient c,DrawContext g,TextRenderer tr,int x,int y,boolean sample) {
        var s=settings;
        int at=y, width=184, shownCards=0;
        if (finder.visible.isEmpty() && sample) {
            at=find(g,tr,x,at,width,Items.CHEST,"Possible base",s.baseColor,"14 clues · 2 areas","212m NE  ·  1204, 64, -388","Containers, Lights, Workstations","s1");
            at=find(g,tr,x,at,width,Items.AMETHYST_CLUSTER,"Amethyst geode",s.crystalColor,"6 cells","84m W  ·  -96, 22, 140","Budding and crystal cells","s2");
        } else for (var d:cards(s)) {
            if (shownCards>=s.maxCards) break;
            shownCards++;
            int color=d.crystal() ? s.crystalColor : s.baseColor;
            String qty=d.count()+(d.crystal() ? " cell" : " clue")+(d.count()==1 ? "" : "s")+(d.sections()>1 ? " · "+d.sections()+" areas" : "");
            String where=d.pos().toShortString();
            if (s.distance && c.player!=null) where=(int)Math.round(Math.sqrt(c.player.getBlockPos().getSquaredDistance(d.pos())))+"m "+
                Overlay.compass(c.player.getX(),c.player.getZ(),d.pos())+(s.cardHeight ? level(d.pos().getY()-c.player.getBlockY()) : "")+"  ·  "+where;
            at=find(g,tr,x,at,width,d.icon().asItem(),d.title(),color,qty,where,d.detail(),"card"+d.pos().asLong());
        }
        rw=at>y ? width : 0; rh=Math.max(0,at-y-4);
    }
    private static int find(DrawContext g,TextRenderer tr,int x,int y,int w,Item icon,String title,int color,String qty,String where,String detail,String key) {
        // Cards slide in the first time they appear.
        float enter=T.to(key,1,Motion.NOTE_IN,0);
        float base=opacity;
        opacity=base*enter;
        x-=Math.round(Motion.slide((1-Motion.easeOutCubic(enter))*24));
        int h=48;
        box(g,x,y,w,h);
        if (settings.cardColor!=0xff191329) panel(g,x+1,y+1,w-2,h-2,Math.max(0,radius-1),alpha(settings.cardColor,0x50));
        panel(g,x+3,y+8,2,h-16,1,color);
        panel(g,x+9,y+7,20,20,6,alpha(color,0x22));
        item(g,stack(icon),x+11,y+9,16);
        text(g,tr,fit(tr,title,w-44,STRONG),STRONG,x+35,y+8,color);
        text(g,tr,fit(tr,qty+"  ·  "+where,w-44,BODY),BODY,x+35,y+19,alpha(settings.textColor,0xb8));
        text(g,tr,fit(tr,detail,w-18,BODY),BODY,x+9,y+34,settings.textColor);
        opacity=base;
        return y+h+4;
    }
    private static final Item[] TRACKED={Items.TOTEM_OF_UNDYING,Items.END_CRYSTAL,Items.OBSIDIAN,Items.RESPAWN_ANCHOR,Items.GLOWSTONE,
        Items.EXPERIENCE_BOTTLE,Items.GOLDEN_APPLE,Items.ENCHANTED_GOLDEN_APPLE,Items.ENDER_PEARL,Items.COOKED_BEEF};
    private static final int[] COUNTS=new int[TRACKED.length];
    private static final int[] SAMPLE_COUNTS={4,96,128,12,48,64,16,1,8,32};
    private static void inventory(MinecraftClient c,DrawContext g,TextRenderer tr,int x,int y,boolean sample) {
        int shown=0;
        Arrays.fill(COUNTS,0);
        if (c.player!=null) {
            var inv=c.player.getInventory();
            for (var stack:inv.getMainStacks()) for (int i=0;i<TRACKED.length;i++) if (stack.isOf(TRACKED[i])) COUNTS[i]+=stack.getCount();
            var off=c.player.getOffHandStack();
            for (int i=0;i<TRACKED.length;i++) if (off.isOf(TRACKED[i])) COUNTS[i]+=off.getCount();
        }
        boolean any=false;
        for (int n:COUNTS) any|=n>0;
        int[] counts=!any && sample ? SAMPLE_COUNTS : COUNTS;
        for (int n:counts) if (n>0) shown++;
        int cols=Math.min(5,Math.max(1,shown)), rows=Math.max(1,(shown+4)/5);
        int w=Math.max(96,cols*24+12), h=20+rows*26;
        box(g,x,y,w,h);
        text(g,tr,"INVENTORY",MONO,x+8,y+7,SUB);
        if (shown==0) { text(g,tr,"Nothing tracked",BODY,x+8,y+22,MUTED); rw=w; rh=h; return; }
        int k=0;
        for (int i=0;i<TRACKED.length;i++) {
            if (counts[i]<=0) continue;
            int ix=x+6+(k%5)*24, iy=y+18+(k/5)*26;
            panel(g,ix,iy,22,24,5,alpha(ELEVATED,0x90));
            item(g,stack(TRACKED[i]),ix+3,iy+2,16);
            String n=counts[i]>999 ? (counts[i]/1000)+"k" : String.valueOf(counts[i]);
            centered(g,tr,n,MONO,ix+11,iy+17,counts[i]<=2 && i<2 ? WARN : TEXT);
            k++;
        }
        rw=w; rh=h;
    }

    // ------------------------------------------------------------------ status, info strip and compass

    private static void status(DrawContext g,TextRenderer tr,int x,int y,int vw,boolean sample) {
        String step=queue.running() ? "TASK "+(queue.at()+1)+"/"+queue.steps().size()+"  " : "";
        String caption, detail;
        int percent=-1;
        if (camera.active()) { caption="FREECAM"; detail=BlockPos.ofFloored(camera.position(1)).toShortString()+"   speed "+settings.speed; }
        else if (eater.active()) { caption=step+"EATING"; detail=eater.status(); }
        else if (navigator.active()) { caption=step+"PATH"; detail=navigator.status()+navigator.eta(); }
        else if (hunt.active()) { caption="BASE HUNT"; detail=hunt.status()+"   "+hunt.found+" found"; }
        else if (digger.busy()) {
            caption=step+(digger.running() ? "DIGGING" : "PAUSED");
            detail=digger.phase()==AutoDig.Phase.COUNTING ? digger.status() : digger.progressText()+"   "+digger.status();
            percent=digger.percent();
        } else if (builder.busy()) {
            caption=step+(builder.running() ? "BUILDING" : "PAUSED");
            String need=builder.missingText();
            detail=builder.progressText()+"   "+(need.isEmpty() ? builder.status() : need);
            percent=builder.percent();
        } else if (queue.busy()) {
            var now=queue.current();
            boolean waits=queue.running() && now!=null && now.kind()==TaskQueue.Kind.WAIT;
            caption=queue.running() ? step.strip() : "TASKS PAUSED";
            detail=waits ? "Waiting "+AutoBuild.clock((work.waiting()+19)/20) : queue.status();
        } else if (sample) { caption="BUILDING"; detail="1,204 / 2,860 blocks   Placing oak planks"; percent=42; }
        else return;
        int capW=width(tr,caption,MONO);
        detail=fit(tr,detail,Math.max(40,vw-capW-80),BODY);
        int w=capW+width(tr,detail,BODY)+40, h=22;
        box(g,x,y,w,h);
        float pulse=Motion.reduced ? 1 : .55f+.45f*(float)Math.sin(System.nanoTime()/1e9*3);
        int dot=percent<0 ? GOOD : accent;
        glow(g,x+11,y+10,14,alpha(dot,(int)(200*pulse)));
        panel(g,x+9,y+8,5,5,2,dot);
        text(g,tr,caption,MONO,x+19,y+7,accent);
        text(g,tr,detail,BODY,x+27+capW,y+6,TEXT);
        if (percent>=0) {
            int bar=w-22;
            float shownP=T.to("badge",Math.clamp(percent,0,100)/100f,400,0);
            fill(g,x+11,y+18,x+11+bar,y+19,0x22ffffff);
            hgrad(g,x+11,y+18,Math.round(bar*shownP),1,accent,ACCENT_DEEP);
        }
        rw=w; rh=h;
    }
    private static void info(MinecraftClient c,DrawContext g,TextRenderer tr,int x,int y,boolean sample) {
        var you=c.player;
        if (you==null) return;
        double speed=Math.hypot(you.getX()-you.lastX,you.getZ()-you.lastZ)*20;
        var at=you.getBlockPos();
        String fps=String.valueOf(c.getCurrentFps()), pos=at.getX()+" "+at.getY()+" "+at.getZ(), sp=String.format(Locale.ROOT,"%.1f",speed);
        int w=16+width(tr,fps,STRONG)+3+width(tr,"FPS",MONO)+14+width(tr,pos,STRONG)+14+width(tr,sp,STRONG)+3+width(tr,"M/S",MONO)+8, h=16;
        int col=Flair.color(settings,System.nanoTime()/1e9,0);
        box(g,x,y,w,h);
        panel(g,x+7,y+6,4,4,2,col);
        int tx=x+15;
        text(g,tr,fps,STRONG,tx,y+4,TEXT); tx+=width(tr,fps,STRONG)+3; text(g,tr,"FPS",MONO,tx,y+5,SUB); tx+=width(tr,"FPS",MONO)+6;
        fill(g,tx,y+4,tx+1,y+12,alpha(WHITE,0x22)); tx+=8;
        text(g,tr,pos,STRONG,tx,y+4,TEXT); tx+=width(tr,pos,STRONG)+6;
        fill(g,tx,y+4,tx+1,y+12,alpha(WHITE,0x22)); tx+=8;
        text(g,tr,sp,STRONG,tx,y+4,TEXT); tx+=width(tr,sp,STRONG)+3; text(g,tr,"M/S",MONO,tx,y+5,SUB);
        rw=w; rh=h;
    }
    private static final String[] FLIGHT_LABELS={"M/S","HEIGHT","ROCKETS","ELYTRA"};
    /** Speed, free height, rockets and elytra wear while gliding. */
    private static void flight(MinecraftClient c,DrawContext g,TextRenderer tr,int x,int y,boolean sample) {
        var you=c.player;
        if (you==null || !you.isGliding() && !sample) return;
        boolean real=you.isGliding();
        double speed=real ? you.getVelocity().length()*20 : 32.4;
        var worn=you.getEquippedStack(EquipmentSlot.CHEST);
        int height=real ? Fx.height : 64, rockets=real ? Fx.rockets : 48, uses=real && worn.isDamageable() ? 100*(worn.getMaxDamage()-worn.getDamage())/worn.getMaxDamage() : 87;
        int cell=46, w=cell*4+8, h=32;
        box(g,x,y,w,h);
        for (int i=0;i<4;i++) {
            String value=switch (i) { case 0 -> String.format(Locale.ROOT,"%.1f",speed); case 1 -> height<0 ? "—" : String.valueOf(height); case 2 -> String.valueOf(rockets); default -> uses+"%"; };
            boolean low=i==2 && rockets<=3 || i==3 && uses<=10 || i==1 && height>=0 && height<8 && speed>20;
            int mid=x+4+cell*i+cell/2;
            centered(g,tr,value,STRONG,mid,y+6,low ? WARN : TEXT);
            centered(g,tr,FLIGHT_LABELS[i],MONO,mid,y+17,SUB);
            if (i>0) fill(g,x+4+cell*i,y+7,x+5+cell*i,y+23,LINE);
        }
        int bar=w-16;
        fill(g,x+8,y+h-4,x+8+bar,y+h-3,0x22ffffff);
        hgrad(g,x+8,y+h-4,Math.round(bar*T.to("flight",(float)Math.clamp(speed/60,0,1),250,0)),1,accent,ACCENT_DEEP);
        rw=w; rh=h;
    }
    /**
     * Bearing strip: cardinal letters, tick marks, and a marker for each finder result, structure, waypoint and
     * AutoBuild's next block. Markers outside the strip sit at its edge.
     */
    private static void compass(MinecraftClient c,DrawContext g,TextRenderer tr,int x,int y,int vw) {
        if (c.player==null) return;
        var cam=c.gameRenderer.getCamera();
        float yaw=cam.getYaw();
        int width=Math.min(280,vw-60), h=20, cx=x+width/2;
        float span=120, ppd=width/span;
        box(g,x,y,width,h);
        g.enableScissor(x+6,y,x+width-6,y+h);
        String[] names={"S","SW","W","NW","N","NE","E","SE"};
        for (int a=-180;a<180;a+=15) {
            float rel=MathHelper.wrapDegrees(a-yaw);
            if (Math.abs(rel)>span/2+10) continue;
            int px=cx+Math.round(rel*ppd);
            float fade=1-Math.min(1,Math.abs(rel)/(span/2));
            if (a%45==0) {
                String n=names[Math.floorMod(a/45,8)];
                boolean cardinal=n.length()==1;
                int col=alpha(cardinal ? (n.equals("N") ? accent : TEXT) : SUB,(int)(90+165*fade));
                centered(g,tr,n,cardinal ? STRONG : MONO,px,y+6,col);
            } else fill(g,px,y+8,px+1,y+12,alpha(WHITE,(int)(30+60*fade)));
        }
        g.disableScissor();
        var eye=c.player.getEyePos();
        for (var d:finder.visible) marker(g,eye,Vec3d.ofCenter(d.pos()),yaw,d.crystal() ? settings.crystalColor : settings.baseColor,x,width,y,cx,ppd,span);
        if (settings.structures) {
            int n=0;
            for (var site:structures.sites) { if (n++>=8) break; marker(g,eye,Vec3d.ofCenter(site.center()),yaw,settings.structureColor,x,width,y,cx,ppd,span); }
        }
        if (settings.waypoints) {
            int n=0;
            for (var p:waypoints.drawn(c.player.getBlockPos(),Waypoints.dimension(c),settings)) { if (n++>=16) break; marker(g,eye,Vec3d.ofCenter(p.pos()),yaw,p.color,x,width,y,cx,ppd,span); }
        }
        var focus=builder.focus();
        if (focus!=null) marker(g,eye,Vec3d.ofCenter(focus),yaw,WARN,x,width,y,cx,ppd,span);
        panel(g,cx-1,y+h-4,2,6,1,accent);
        glow(g,cx,y+h,14,alpha(accent,160));
        rw=width; rh=h;
    }
    private static void marker(DrawContext g,Vec3d eye,Vec3d target,float yaw,int color,int x,int width,int y,int cx,float ppd,float span) {
        var d=target.subtract(eye);
        float bearing=(float)Math.toDegrees(Math.atan2(-d.x,d.z));
        float rel=MathHelper.wrapDegrees(bearing-yaw);
        boolean inside=Math.abs(rel)<=span/2;
        int px=inside ? cx+Math.round(rel*ppd) : (rel<0 ? x+8 : x+width-8);
        glow(g,px,y+15,16,alpha(color,inside ? 200 : 110));
        panel(g,px-2,y+13,5,5,2,alpha(color,inside ? 255 : 150));
    }

    // ------------------------------------------------------------------ saved layouts

    static Path layouts() { return FieldTools.folder.resolve("hud-layouts"); }
    static boolean validName(String n) { return Presets.valid(n); }
    static List<String> layoutNames() {
        var out=new ArrayList<String>();
        if (!Files.isDirectory(layouts())) return out;
        try (var files=Files.newDirectoryStream(layouts(),"layout-*.json")) {
            for (var f:files) { String n=f.getFileName().toString(); n=n.substring(7,n.length()-5); if (validName(n)) out.add(n); }
        } catch (IOException | DirectoryIteratorException ex) { System.err.println("[Foundation] Could not list HUD layouts: "+ex.getMessage()); }
        out.sort(String.CASE_INSENSITIVE_ORDER);
        return out.size()>30 ? out.subList(0,30) : out;
    }
    static String saveLayout(String name) {
        if (!validName(name)) return "Use letters, numbers, spaces, - or _";
        try {
            Files.createDirectories(layouts());
            for (var id:ORDER) spot(id);
            Files.writeString(layouts().resolve("layout-"+name+".json"),new GsonBuilder().setPrettyPrinting().create().toJson(settings.hud));
            return "Saved layout "+name;
        } catch (IOException ex) { return "Could not save · "+ex.getMessage(); }
    }
    static String loadLayout(String name) {
        if (!validName(name)) return "Unknown layout";
        try {
            var root=JsonParser.parseString(Files.readString(layouts().resolve("layout-"+name+".json")));
            if (!root.isJsonObject()) return "Layout file is damaged";
            var next=new TreeMap<String,Spot>();
            for (var e:root.getAsJsonObject().entrySet()) if (known(e.getKey()) && e.getValue() instanceof JsonObject o) next.put(e.getKey(),Spot.read(o));
            settings.hud=next;
            return "Loaded layout "+name;
        } catch (IOException | RuntimeException ex) { return "Could not load "+name; }
    }
    static String deleteLayout(String name) {
        if (!validName(name)) return "Unknown layout";
        try { Files.deleteIfExists(layouts().resolve("layout-"+name+".json")); return "Deleted layout "+name; }
        catch (IOException ex) { return "Could not delete · "+ex.getMessage(); }
    }
}
