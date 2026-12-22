package dev.foundation.game;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import net.minecraft.client.gui.Click;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.item.*;
import net.minecraft.text.Text;
import net.minecraft.util.*;
import net.minecraft.util.math.*;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.tinyfd.TinyFileDialogs;
import static dev.foundation.game.FieldTools.*;

final class ToolScreen extends Screen {
    private static final String[] PAGES={"Base Finder","Amethyst","AutoBuild","FreeCam","Display"};
    private static final int INK=0xff121d29, WHITE=0xffedf6ff, MINT=0xff72e4bd, DIM=0xffacc1d5, TILE=0xff243345;
    private static final int[] COLORS={MINT,0xffc89bff,0xffffb875,0xff85caff,0xffff829a,WHITE,0xff192637,0xff34233f,0xff163633,0xff15191f};
    private static int page,slot=1;
    private static boolean loading;
    private static String message="";
    private final ModelView model=new ModelView();
    private final List<Hit> hits=new ArrayList<>();
    private record Hit(int x,int y,int w,int h,Runnable run) {
        boolean includes(double u,double v) { return u>=x && u<x+w && v>=y && v<y+h; }
    }
    private DrawContext g;
    private int x,y,w,h,mx,my,left,top,col,step,scroll,view,materials;
    private Hit viewport;
    private String tooltip;
    private boolean dragging;
    ToolScreen() { super(Text.literal("Foundation • Field tools")); }
    @Override public boolean shouldPause() { return false; }
    @Override public void removed() {
        finder.clear();
        try { settings.save(folder.resolve("settings.json")); }
        catch (Exception e) { message="Could not save display settings"; }
    }
    private void label(int x,int y,String text,int color,int max) {
        g.drawText(textRenderer,textRenderer.trimToWidth(text,Math.max(0,max)),x,y,color,false);
    }
    private void button(int x,int y,int width,String text,boolean active,Runnable action) {
        Hit box=new Hit(x,y,width,16,action);
        if (action!=null) hits.add(box);
        boolean hover=action!=null && box.includes(mx,my);
        g.fill(x,y,x+width,y+16,active?MINT:hover?0xff3a5266:TILE);
        String line=textRenderer.trimToWidth(text,Math.max(0,width-4));
        label(x+(width-textRenderer.getWidth(line))/2,y+4,line,action==null?0xff748699:active?INK:WHITE,width);
    }
    /** Show a tooltip while the mouse is over a lane cell. Drawn last so it sits above everything. */
    private void tip(int a,int b,String text) {
        int u=lane(a),v=row(b);
        if (mx>=u && mx<u+col && my>=v && my<v+16) tooltip=text;
    }
    private int row(int i) { return top+i*step; }
    private int lane(int i) { return left+i*(col+6); }
    private void toggle(int a,int b,String name,boolean value,Runnable action) {
        int u=lane(a), v=row(b);
        Hit hit=new Hit(u,v,col,16,action);
        hits.add(hit);
        g.fill(u,v,u+col,v+16,hit.includes(mx,my)?0xff3a5266:TILE);
        label(u+6,v+4,name,value?WHITE:DIM,col-34);
        int r=u+col-6;
        g.fill(r-17,v+4,r,v+12,value?MINT:0xff54677e);
        int knob=value?r-7:r-16;
        g.fill(knob,v+5,knob+6,v+11,value?INK:WHITE);
    }
    private void number(int a,int b,String label,int value,int min,int max,int delta,IntConsumer set) {
        int u=lane(a),v=row(b);
        button(u,v,16,"-",false,value<=min?null:()->set.accept(Math.max(min,value-delta)));
        button(u+col-16,v,16,"+",false,value>=max?null:()->set.accept(Math.min(max,value+delta)));
        label(u+21,v+4,label+"  "+value,WHITE,col-39);
    }
    private void color(int a,int b,String name,int rgb,IntConsumer set) {
        int u=lane(a),v=row(b);
        button(u,v,col,name,false,()->{
            int i=0;
            while (i<COLORS.length && COLORS[i]!=rgb) i++;
            set.accept(COLORS[(i+1)%COLORS.length]);
        });
        g.fill(u+4,v+4,u+12,v+12,rgb);
    }
    private static <T> T next(T[] all,T current) {
        return all[(Arrays.asList(all).indexOf(current)+1)%all.length];
    }
    @Override public void render(DrawContext context,int mouseX,int mouseY,float dt) {
        g=context; mx=mouseX; my=mouseY; hits.clear(); viewport=null; tooltip=null;
        w=Math.min(550,width-8); h=Math.min(326,height-8);
        x=(width-w)/2; y=(height-h)/2; left=x+8; top=y+51; col=(w-22)/2; step=(h-73)/8;
        g.fill(0,0,width,height,0x88101a27);
        Overlay.glass(g,x,y,w,h,INK,MINT);
        label(left,y+10,"F O U N D A T I O N",MINT,w-100);
        button(x+w-58,y+5,50,"Done",false,this::close);
        int span=(w-12)/PAGES.length;
        for (int i=0;i<PAGES.length;i++) {
            int selected=i;
            button(left+i*span,y+26,span-4,PAGES[i],page==i,()->{page=selected; message="";});
        }
        var s=settings;
        if (page==0) {
            toggle(0,0,"Base Finder",s.bases,()->s.bases=!s.bases);
            button(lane(1),top,col,s.mode.title,false,()->s.mode=next(Settings.Mode.values(),s.mode));
            number(0,1,"Range",s.range,16,128,8,n->s.range=n);
            number(1,1,"Min. score",s.threshold,1,80,1,n->s.threshold=n);
            number(0,2,"Clue types",s.variety,1,7,1,n->s.variety=n);
            color(1,2,"Outline color",s.baseColor,n->s.baseColor=n);
            int i=0;
            for (var kind:Settings.Kind.values()) {
                toggle(i%2,3+i/2,kind.name(),s.filters.contains(kind),()->{if (!s.filters.remove(kind)) s.filters.add(kind);});
                i++;
            }
            toggle(1,6,"All outlines",s.outlines,()->s.outlines=!s.outlines);
            toggle(0,7,"Cards",s.cards,()->s.cards=!s.cards);
            color(1,7,"Card tint",s.cardColor,n->s.cardColor=n);
            tip(0,0,"Scan loaded sections for signs of player bases");
            tip(1,0,"Click to change how clues are scored");
            tip(0,1,"How far from you to look, in blocks");
            tip(1,1,"Minimum points needed to show a result");
            tip(0,2,"How many different clue types are required");
            tip(1,6,"Draw an outline on every result, not just cards");
        } else if (page==1) {
            toggle(0,0,"Amethyst",s.crystals,()->s.crystals=!s.crystals);
            button(lane(1),top,col,s.method.title,false,()->s.method=next(Settings.Method.values(),s.method));
            number(0,1,"Range",s.crystalRange,16,128,8,n->s.crystalRange=n);
            number(1,1,"Min. cells",s.minimumCells,1,64,1,n->s.minimumCells=n);
            toggle(0,2,"Tracers",s.tracers,()->s.tracers=!s.tracers);
            color(1,2,"Crystal color",s.crystalColor,n->s.crystalColor=n);
            toggle(0,3,"Cards",s.cards,()->s.cards=!s.cards);
            toggle(1,3,"All outlines",s.outlines,()->s.outlines=!s.outlines);
            color(0,4,"Card tint",s.cardColor,n->s.cardColor=n);
            color(1,4,"Card text",s.textColor,n->s.textColor=n);
            tip(0,1,"How far from you to look, in blocks");
            tip(1,1,"Minimum 4 x 4 x 4 cells before a result shows");
            tip(0,2,"Draw a line from the screen center to each result");
            label(left,row(5)+5,"Each cell covers 4 x 4 x 4 blocks.",MINT,w-16);
            label(left,row(6),switch(s.method) {
                case BYPASS -> "Count budding blocks and crystal growth only.";
                case LIGHT -> "Count growth or budding cells with block light.";
                case ANBS -> "Combine geode and growth cells in one section.";
            },WHITE,w-16);
        } else if (page==2) {
            manager();
        } else if (page==4) {
            display();
        } else {
            button(left,top,col,camera.active()?"Return to player":"Detach camera",true,()->{camera.toggle(client);close();});
            number(1,0,"Speed",s.speed,1,50,1,n->s.speed=n);
            label(left,row(2),"Movement keys to fly   •   Mouse to look",WHITE,w-18);
            label(left,row(3),"Jump / Sneak to rise and descend   •   Sprint for 3x",WHITE,w-18);
            label(left,row(4),"F6 to return. Your body remains in the world.",MINT,w-18);
            label(left,row(5),"Stand still on safe ground before detaching.",DIM,w-18);
        }
        String footer=switch(page) {
            case 0 -> "Lower score = more sensitive   •   Loaded sections only";
            case 1 -> "Only uses blocks and light loaded by your client";
            case 2 -> builder.status();
            case 4 -> "Changes save when you close this screen";
            default -> "Damage or changing worlds returns the camera";
        };
        if (tooltip!=null) g.drawTooltip(textRenderer,Text.literal(tooltip),mx,my);
        label(left,y+h-15,loading?"Reading schematic...":message.isEmpty()?footer:message,
            message.isEmpty()?DIM:0xffffca87,w-16);
    }
    /** Settings that apply to every result: card count, distance, merging, scan load and defaults. */
    private void display() {
        var s=settings;
        number(0,0,"Max cards",s.maxCards,1,8,1,n->s.maxCards=n);
        toggle(1,0,"Distance + direction",s.distance,()->s.distance=!s.distance);
        number(0,1,"Merge radius",s.mergeRadius,0,64,4,n->s.mergeRadius=n);
        toggle(1,1,"Base tracers",s.baseTracers,()->s.baseTracers=!s.baseTracers);
        button(lane(0),row(2),col,"Scan load: "+s.load.title,false,()->s.load=next(Settings.Load.values(),s.load));
        number(1,2,"Rescan secs",s.rescan,1,30,1,n->s.rescan=n);
        var preset=s.preset();
        button(lane(0),row(3),col,"Sensitivity: "+(preset==null?"Custom":preset.title),false,s::nextPreset);
        color(1,3,"Card text",s.textColor,n->s.textColor=n);
        button(lane(0),row(5),col,"Reset all to defaults",false,()->{
            s.copyFrom(new Settings());
            message="Settings reset";
        });
        tip(0,0,"How many result cards the HUD may show at once");
        tip(1,0,"Show how far away a result is and which way to walk");
        tip(0,1,"Results this close together become one card. 0 = never merge");
        tip(1,1,"Draw lines to base results, like amethyst tracers");
        tip(0,2,"How much frame time the scanner may use. Light is gentlest");
        tip(1,2,"Seconds to wait between full scans. Block changes rescan sooner");
        tip(0,3,"Click to cycle Strict, Balanced and Sensitive");
        label(left,row(4)+5,"Merging keeps big bases from filling the HUD with cards.",MINT,w-16);
    }
    @Override public boolean keyPressed(net.minecraft.client.input.KeyInput input) {
        if (input.key()==org.lwjgl.glfw.GLFW.GLFW_KEY_RIGHT) { page=(page+1)%PAGES.length; message=""; return true; }
        if (input.key()==org.lwjgl.glfw.GLFW.GLFW_KEY_LEFT) { page=(page+PAGES.length-1)%PAGES.length; message=""; return true; }
        return super.keyPressed(input);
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
            if (error!=null) { message="Import failed • "+(error.getCause()==null ? error : error.getCause()).getMessage(); return; }
            if (plan==null || level!=c.world) { message="Import cancelled"; return; }
            builder.replace(plan);
            if (!restore && plan.source().getParent()!=null) settings.lastFolder=plan.source().getParent().toString();
            Overlay.preview=true;
            scroll=0;
            view=0;
            message="";
        }));
    }
    private void manager() {
        var p=builder.plan();
        int right=lane(1),half=(col-4)/2,third=(col-6)/3;
        button(left,top,half,"Import",false,loading?null:()->open(false));
        button(left+half+4,top,half,"Slot "+slot+(Plan.exists(folder,slot)?" *":""),false,loading?null:()->slot=slot%8+1);
        button(right,top,half,"Save",false,p==null||loading?null:()->{
            try { p.save(folder,slot); message="Saved plan "+slot; }
            catch (Exception ex) { message="Save failed • "+ex.getMessage(); }
        });
        button(right+half+4,top,half,"Restore",false,loading?null:()->open(true));
        if (p==null) {
            label(left,row(2),"Import .litematic, .schem or .nbt",MINT,w-18);
            label(left,row(3),"Place the anchor, check materials, then press Start.",WHITE,w-18);
            label(left,row(4),"Restored plans always open in preview.",DIM,w-18);
            return;
        }
        label(left,row(1)+4,p.source().getFileName().toString(),WHITE,col);
        button(right,row(1),col,p.creative()?"Creative • solo":"Survival / multiplayer",false,loading?null:
            ()->edit(p,p.anchor(),p.rotation(),p.mirror(),!p.creative()));
        for (int i=0;i<3;i++) {
            int mode=i;
            button(left+i*(third+3),row(2),third,new String[]{"View","Items","Boxes"}[i],view==i,()->{view=mode;scroll=0;});
        }
        int vy=row(3),vh=row(7)-vy-3;
        viewport=new Hit(left,vy,col,vh,null);
        g.fill(left,vy,left+col,vy+vh,0xff0b1420);
        if (view==0) model.draw(g,p,left,vy,col,vh);
        else list(p,vy,vh);
        var pos=p.anchor();
        int delta=net.minecraft.client.util.InputUtil.isKeyPressed(client.getWindow(),org.lwjgl.glfw.GLFW.GLFW_KEY_LEFT_SHIFT)?16:1;
        for (int i=0;i<3;i++) {
            int axis=i;
            int value=i==0?pos.getX():i==1?pos.getY():pos.getZ();
            number(1,i+2,"XYZ".substring(i,i+1),value,i==1?-4096:-30000000,i==1?4096:30000000,delta,n->{
                var moved=pos.add(axis==0?n-value:0,axis==1?n-value:0,axis==2?n-value:0);
                edit(p,moved,p.rotation(),p.mirror(),p.creative());
            });
        }
        button(right,row(5),half,p.rotation().ordinal()*90+" deg",false,()->edit(p,pos,next(BlockRotation.values(),p.rotation()),p.mirror(),p.creative()));
        button(right+half+4,row(5),half,"Flip "+switch(p.mirror()) {case NONE->"off";case FRONT_BACK->"X";case LEFT_RIGHT->"Z";},
            false,()->edit(p,pos,p.rotation(),next(BlockMirror.values(),p.mirror()),p.creative()));
        button(right,row(6),half,"Here",false,()->edit(p,client.player.getBlockPos(),p.rotation(),p.mirror(),p.creative()));
        button(right+half+4,row(6),half,"Ghost",Overlay.preview,()->Overlay.preview=!Overlay.preview);
        int span=(w-12)/4;
        boolean paused=builder.phase()==AutoBuild.Phase.PAUSED;
        button(left,row(7),span-4,"Start",!builder.busy()&&!loading,builder.busy()||loading?null:()->begin(false));
        button(left+span,row(7),span-4,"Pause",false,builder.running()?()->builder.pause("Paused"):null);
        button(left+2*span,row(7),span-4,"Resume",paused,paused&&!loading?()->begin(true):null);
        button(left+3*span,row(7),span-4,"Cancel",false,loading?null:()->{builder.cancel();message="";Overlay.preview=false;});
        if (message.isEmpty() && !loading)
            label(x+118,y+10,p.size()+" • "+builder.confirmed()+"/"+p.cells().size()+" • "+p.packing().boxes()+
                (p.packing().boxes()==1?" box":" boxes"),WHITE,w-181);
    }
    private void list(Plan p,int y,int h) {
        int line=0,slotIndex=0;
        for (var entry:p.packing().counts().entrySet()) {
            int remaining=entry.getValue(),max=entry.getKey().getMaxCount();
            do {
                int n=view==1?remaining:Math.min(remaining,(27-slotIndex%27)*max);
                int v=y+(line-scroll)*18;
                if (v>=y && v+16<=y+h) {
                    g.drawItem(new ItemStack(entry.getKey()),left+2,v);
                    String name=entry.getKey()==Items.AIR?"No item":entry.getKey().getName().getString();
                    int have=view==1 ? owned(entry.getKey()) : -1;
                    String amount=have>=0 && !p.creative() ? have+"/"+n : ""+n;
                    int color=have>=0 && !p.creative() && have<n ? 0xffffb875 : WHITE;
                    label(left+21,v+4,(view==2?"#"+(1+slotIndex/27)+"  ":"")+amount+"  "+name,color,col-23);
                }
                line++;
                remaining-=n;
                slotIndex+=Math.ceilDiv(n,max);
            } while (remaining>0);
        }
        materials=Math.max(0,line-h/18);
        scroll=Math.min(scroll,materials);
    }
    /** How many of an item the player carries, counting the whole inventory. */
    private int owned(Item item) {
        if (client.player==null) return 0;
        int total=0;
        for (var stack:client.player.getInventory().getMainStacks()) if (stack.isOf(item)) total+=stack.getCount();
        return total;
    }
    private void begin(boolean resume) {
        message="";
        builder.start(client,resume);
        if (builder.running()) close();
    }
    private void edit(Plan plan,BlockPos pos,BlockRotation rotation,BlockMirror mirror,boolean creative) {
        if (loading) return;
        builder.replace(plan.edit(pos,rotation,mirror,creative));
        message="";
        Overlay.preview=true;
    }
    @Override public boolean mouseClicked(Click click,boolean twice) {
        if (click.button()!=0) return false;
        dragging=viewport!=null && viewport.includes(click.x(),click.y()) && view==0;
        for (var hit:hits) if (hit.includes(click.x(),click.y())) { hit.run.run(); return true; }
        return dragging;
    }
    @Override public boolean mouseDragged(Click click,double dx,double dy) {
        if (!dragging || viewport==null) return false;
        model.drag(dx,dy);
        return true;
    }
    @Override public boolean mouseScrolled(double x,double y,double dx,double dy) {
        if (viewport==null || !viewport.includes(x,y)) return false;
        if (view==0) model.zoom(dy);
        else scroll=Math.clamp(scroll-(int)Math.signum(dy),0,materials);
        return true;
    }
}
