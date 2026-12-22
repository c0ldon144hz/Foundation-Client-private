package dev.foundation.game;

import java.util.*;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.item.Items;
import net.minecraft.util.math.*;
import net.minecraft.world.EmptyBlockView;

/** Cache a depth-sorted orthographic projection until the view or the plan changes. */
final class ModelView {
    private record Dot(double x,double y,double depth,int color) {}
    private Plan last;
    private final List<Dot> dots=new ArrayList<>();
    private double yaw=.7, pitch=.48, scale=1;
    private double size;
    private int width,height;
    private void project(Plan plan,int w,int h) {
        last=plan;
        width=w;
        height=h;
        dots.clear();
        double cos=Math.cos(yaw),sin=Math.sin(yaw),a=Math.cos(pitch),b=Math.sin(pitch);
        double minX=Double.POSITIVE_INFINITY,maxX=-minX,minY=minX,maxY=-minX;
        var cells=plan.cells();
        // At most ~2000 cubes: plenty for a preview, and cheap enough to keep the screen smooth.
        for (int i=0;i<cells.size();i+=Math.ceilDiv(cells.size(),2000)) {
            var cell=cells.get(i);
            var p=cell.pos().subtract(plan.anchor());
            double x=p.getX()*cos-p.getZ()*sin,z=p.getZ()*cos+p.getX()*sin;
            double y=z*b-p.getY()*a;
            minX=Math.min(x,minX); maxX=Math.max(x,maxX);
            minY=Math.min(y,minY); maxY=Math.max(y,maxY);
            int rgb=cell.state().getMapColor(EmptyBlockView.INSTANCE,BlockPos.ORIGIN).color;
            if (rgb==0) rgb=cell.item()==Items.WATER_BUCKET ? 0x459eea : 0xbad1db;
            dots.add(new Dot(x,y,z*a+p.getY()*b,0xff000000|rgb));
        }
        double cx=(maxX+minX)/2, cy=(maxY+minY)/2;
        double factor=scale*Math.min((w-10)/(maxX-minX+2),(h-10)/(maxY-minY+2));
        size=Math.max(factor,1);
        dots.replaceAll(d->new Dot((d.x-cx)*factor,(d.y-cy)*factor,d.depth,d.color));
        dots.sort(Comparator.comparingDouble(Dot::depth));
    }
    void drag(double dx,double dy) {
        yaw+=dx*.02;
        pitch=Math.clamp(pitch+dy*.02,-1.5,1.5);
        last=null;
    }
    void zoom(double amount) {
        scale=Math.clamp(scale*Math.pow(1.15,amount),.5,5);
        last=null;
    }
    void draw(DrawContext g,Plan plan,int x,int y,int w,int h) {
        if (last!=plan || width!=w || height!=h) project(plan,w,h);
        g.enableScissor(x,y,x+w,y+h);
        for (int i=0;i<w;i+=14) g.fill(x+i,y,x+i+1,y+h,0x0fffffff);
        for (int i=0;i<h;i+=14) g.fill(x,y+i,x+w,y+i+1,0x0fffffff);
        double sin=Math.sin(yaw), cos=Math.cos(yaw), tilt=Math.sin(pitch);
        // Project the three axes towards the viewer. The visible faces meet at the nearest corner.
        double dx=size*cos*Math.copySign(1,sin), dy=size*Math.abs(sin)*tilt;
        double ex=-size*sin*Math.copySign(1,cos), ey=size*Math.abs(cos)*tilt;
        double fy=-size*Math.cos(pitch)*Math.copySign(1,tilt);
        for (var d:dots) {
            double u=x+w*.5+d.x, v=y+h*.5+d.y;
            if (u+size<x || v+size<y || u-size>x+w || v-size>y+h) continue;
            if (size<3) {
                g.fill((int)u,(int)v,(int)u+2,(int)v+2,d.color);
                continue;
            }
            double a=u+(dx+ex)*.5,b=v+(dy+ey+fy)*.5;
            face(g,a,b,dx,dy,ex,ey,ColorHelper.scaleRgb(d.color,1.18f));
            face(g,a,b,dx,dy,0,fy,d.color);
            face(g,a,b,ex,ey,0,fy,ColorHelper.scaleRgb(d.color,.73f));
        }
        g.disableScissor();
    }
    private static void face(DrawContext g,double x,double y,double ax,double ay,double bx,double by,int rgb) {
        double determinant=ax*by-ay*bx;
        if (Math.abs(determinant)<.01) return;
        // The GUI pipeline culls backwards faces. Keep winding consistent after rotation.
        if (determinant<0) {
            face(g,x,y,bx,by,ax,ay,rgb);
            return;
        }
        var transform=new org.joml.Matrix3x2f().set((float)-ax,(float)-ay,(float)-bx,(float)-by,(float)x,(float)y);
        var matrices=g.getMatrices();
        matrices.pushMatrix();
        matrices.mul(transform);
        g.fill(0,0,1,1,rgb);
        matrices.popMatrix();
    }
}
