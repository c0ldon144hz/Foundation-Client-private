package dev.foundation.game;

import java.util.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.item.ItemStack;
import net.minecraft.util.math.*;
import static dev.foundation.game.FieldTools.*;

final class Overlay {
    private static final int MINT=0xff6fe5c1;
    static boolean preview=true;
    static void glass(DrawContext g,int x,int y,int w,int h,int tint,int accent) {
        int base=tint&0xffffff;
        g.fill(x+2,y+3,x+w+2,y+h+2,0x38020810);
        g.fillGradient(x,y,x+w,y+h,0xcd000000|base,0xf0000000|base);
        g.fillGradient(x+1,y+1,x+w-1,y+h/2,0x28ffffff,0x02ffffff);
        g.drawStrokedRectangle(x,y,w,h,0x36ffffff);
        g.fill(x,y+3,x+2,y+h-3,accent);
    }
    static void render(MinecraftClient c,DrawContext g) {
        if (c.world==null || c.player==null || c.options.hudHidden || c.currentScreen!=null) return;
        int w=g.getScaledWindowWidth(), h=g.getScaledWindowHeight();
        if (preview && builder.plan()!=null && builder.phase()!=AutoBuild.Phase.COMPLETE) {
            var cells=builder.plan().cells();
            int start=builder.confirmed(), shown=0;
            for (int i=start;i<Math.min(start+800,cells.size()) && shown<96;i++) {
                var cell=cells.get(i);
                if (c.player.getBlockPos().getSquaredDistance(cell.pos())>48*48 || c.world.getBlockState(cell.pos())==cell.state()) continue;
                box(c,g,cell.pos(),0x704edcba,false);
                shown++;
            }
            if (builder.current()!=null) box(c,g,builder.current().pos(),0xffffcb7a,false);
        }
        int y=8, shownCards=0;
        for (var d:finder.visible) {
            int color=d.crystal()?settings.crystalColor:settings.baseColor;
            boolean line=d.crystal() ? settings.tracers : settings.baseTracers;
            if (settings.outlines || line) box(c,g,d.pos(),color,line);
            if (!settings.cards || shownCards>=settings.maxCards || y+56>h-58) continue;
            shownCards++;
            int width=Math.min(w-16,213), x=8;
            glass(g,x,y,width,55,settings.cardColor,color);
            g.drawItem(new ItemStack(d.icon().asItem()),x+7,y+6);
            var tr=c.textRenderer;
            g.drawText(tr,tr.trimToWidth(d.title(),width-33),x+28,y+5,color,false);
            String qty=d.count()+(d.crystal()?" cell":" clue")+(d.count()==1?"":"s");
            String where=d.pos().toShortString();
            if (settings.distance) where=(int)Math.round(Math.sqrt(c.player.getBlockPos().getSquaredDistance(d.pos())))+"m "+
                compass(c.player.getX(),c.player.getZ(),d.pos())+"  "+where;
            if (d.sections()>1) qty+=" • "+d.sections()+" areas";
            g.drawText(tr,tr.trimToWidth(qty+"   •   "+where,width-33),x+28,y+16,settings.textColor,false);
            String text="";
            int row=0;
            for (String part:d.detail().split("  ")) {
                if (tr.getWidth(text+part)>width-16) {
                    g.drawText(tr,text,x+8,y+30+11*row,settings.textColor,false);
                    text="";
                    if (++row==2) break;
                }
                text+=part+"  ";
            }
            if (row<2) g.drawText(tr,text,x+8,y+30+11*row,settings.textColor,false);
            y+=60;
        }
        if (camera.active() || builder.busy()) {
            String text=camera.active() ? "FREECAM   "+BlockPos.ofFloored(camera.position(1)).toShortString() :
                builder.phase()+"   "+builder.progressText()+"   "+builder.status();
            text=c.textRenderer.trimToWidth(text,w-38);
            int size=c.textRenderer.getWidth(text)+18;
            glass(g,(w-size)/2,h-69,size,20,settings.cardColor,MINT);
            g.drawCenteredTextWithShadow(c.textRenderer,text,w/2,h-63,MINT);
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
    private static void box(MinecraftClient c,DrawContext g,BlockPos p,int color,boolean tracer) {
        int width=g.getScaledWindowWidth(), height=g.getScaledWindowHeight();
        int left=width,top=height,right=0,bottom=0;
        for (int i=0;i<8;i++) {
            Vec3d v=c.gameRenderer.project(new Vec3d(p.getX()+(i&1),p.getY()+((i>>1)&1),p.getZ()+(i>>2)));
            if (!(v.z>=-1 && v.z<1)) return;
            int x=(int)((v.x+1)*width*.5),y=(int)((1-v.y)*height*.5);
            left=Math.min(left,x); right=Math.max(right,x);
            top=Math.min(top,y); bottom=Math.max(bottom,y);
        }
        if (left>=width || top>=height || right<=0 || bottom<=0) return;
        if (settings.outlines || (color>>>24)!=255 || color==0xffffcb7a)
            g.drawStrokedRectangle(left,top,Math.max(3,right-left),Math.max(3,bottom-top),color);
        if (tracer) {
            int dx=Math.clamp((left+right)/2,0,width)-width/2,dy=Math.clamp((top+bottom)/2,0,height)-height/2;
            int steps=Math.min(200,Math.max(Math.abs(dx),Math.abs(dy)));
            for (int i=1;i<=steps;i+=2) {
                int x=width/2+dx*i/steps,y=height/2+dy*i/steps;
                g.fill(x,y,x+2,y+2,color);
            }
        }
    }
}
