package dev.foundation.game;

import it.unimi.dsi.fastutil.ints.Int2FloatOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;
import java.util.Locale;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.decoration.EndCrystalEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.*;
import net.minecraft.world.Heightmap;
import net.minecraft.world.RaycastContext;
import net.minecraft.world.World;
import static dev.foundation.game.FieldTools.settings;

/**
 * The visual packs: wings, shards and footprints on your character, elytra trails and speed lines, combat sparks and
 * bursts, crystals, weather, aurora and sky tint, and the gliding block highlight. Only you see them.
 * <p>Built to cost next to nothing. Everything lives in fixed arrays that are allocated once, circles come from a table,
 * moving particles are worked out from their start instead of being simulated, whatever is off screen is skipped before
 * any vertex is written, and it all goes out with the other world effects in the same few draw calls. The amount scales
 * with the quality setting, and the FPS guard thins it out further while the frame rate is low.
 */
final class Fx {
    private Fx() {}

    // ------------------------------------------------------------------ tables, camera and budget

    static final int CIRCLE=48;
    static final float[] COS=new float[CIRCLE+1], SIN=new float[CIRCLE+1];
    static { for (int i=0;i<=CIRCLE;i++) { COS[i]=(float)Math.cos(2*Math.PI*i/CIRCLE); SIN[i]=(float)Math.sin(2*Math.PI*i/CIRCLE); } }

    /** Camera position and directions of the frame being drawn. */
    private static double cx, cy, cz;
    private static float fx, fy, fz, rx, rz, ux, uy, uz, cone=-1;
    /** Everything drawn this frame that needs the camera calls this first. */
    static void view(MinecraftClient c,Camera camera) {
        var p=camera.getCameraPos();
        cx=p.x; cy=p.y; cz=p.z;
        float yaw=camera.getYaw()*MathHelper.RADIANS_PER_DEGREE, pitch=camera.getPitch()*MathHelper.RADIANS_PER_DEGREE;
        float cosY=MathHelper.cos(yaw), sinY=MathHelper.sin(yaw), cosP=MathHelper.cos(pitch), sinP=MathHelper.sin(pitch);
        fx=-sinY*cosP; fy=-sinP; fz=cosY*cosP;
        rx=-cosY; rz=-sinY;
        // right × forward
        ux=-rz*fy; uy=rz*fx-rx*fz; uz=rx*fy;
        cone=cone(c.options.getFov().getValue(),c.getWindow().getFramebufferWidth()/(double)Math.max(1,c.getWindow().getFramebufferHeight()));
    }
    /** Cosine of the angle from the middle of the view to its corner, with room for the wider view while sprinting. */
    static float cone(double fov,double aspect) {
        double half=Math.tan(Math.toRadians(Math.min(150,fov*1.25)/2));
        return (float)Math.cos(Math.atan(half*Math.sqrt(1+aspect*aspect)));
    }
    /** Could something of this radius be on screen? Quick, and never wrong about what is. */
    static boolean seen(double x,double y,double z,double radius) {
        double dx=x-cx, dy=y-cy, dz=z-cz, along=dx*fx+dy*fy+dz*fz;
        if (along<-radius) return false;
        double far=dx*dx+dy*dy+dz*dz;
        if (far<=radius*radius*4) return true;
        double need=cone*Math.sqrt(far)-radius*1.5;
        return along>=need;
    }

    private static float guard=1;
    private static long guardAt, settled;
    /** How much of the effects is drawn: 1 is all of it. */
    static float budget=1;
    /** One step of the FPS guard: quickly down while the frame rate is under the limit, slowly back up above it. */
    static float guard(float now,int fps,int limit,float dt) {
        if (limit<=0) return 1;
        if (fps>0 && fps<limit) return Math.max(.1f,now-dt*.35f);
        return fps>limit*1.12f ? Math.min(1,now+dt*.2f) : now;
    }
    static float share(int quality) { return quality<=0 ? .4f : quality==1 ? .7f : 1; }
    private static void budget(MinecraftClient c,Settings s) {
        long now=System.nanoTime();
        float dt=Math.clamp((now-guardAt)/1e9f,0f,.25f);
        guardAt=now;
        // In the background the game slows down on purpose, and a frame rate limit set by the player is no struggle.
        if (c.isWindowFocused() && now>settled) guard=guard(guard,c.getCurrentFps(),Math.min(s.fxGuard,c.options.getMaxFps().getValue()*4/5),dt);
        budget=share(s.fxQuality)*guard*(Ui.lite ? .5f : 1);
    }
    /** {@code full} particles at the highest quality, fewer below that, but always at least one. */
    private static int some(int full) { return Math.max(1,Math.round(full*budget)); }

    /** Average time all world effects take per frame, in microseconds. Shown in the menu. */
    static float cost;
    static void took(long nanos) { cost+=(nanos/1000f-cost)*.05f; }

    /** The effect color: the theme's accent, or the moving rainbow when that is on. */
    static int tint(Settings s,double t,double offset) {
        return s.rainbow ? Flair.color(s,t,offset) : (0xff000000|Ui.ACCENT);
    }
    private static float hash(int i,int salt) {
        int h=i*374761393+salt*668265263;
        h=(h^(h>>>13))*1274126177;
        return ((h^(h>>>16))&0xffffff)/(float)0x1000000;
    }
    static float wrap(double v,float size) { return (float)(v-Math.floor(v/size)*size); }

    // ------------------------------------------------------------------ shapes

    private static VertexConsumer solid, light;
    private static MatrixStack.Entry at;
    private static void quad(VertexConsumer b,double x0,double y0,double z0,int c0,double x1,double y1,double z1,int c1,double x2,double y2,double z2,int c2,double x3,double y3,double z3,int c3) {
        b.vertex(at,(float)(x0-cx),(float)(y0-cy),(float)(z0-cz)).color(c0);
        b.vertex(at,(float)(x1-cx),(float)(y1-cy),(float)(z1-cz)).color(c1);
        b.vertex(at,(float)(x2-cx),(float)(y2-cy),(float)(z2-cz)).color(c2);
        b.vertex(at,(float)(x3-cx),(float)(y3-cy),(float)(z3-cz)).color(c3);
    }
    /** A small diamond facing the camera. */
    private static void mote(VertexConsumer b,double x,double y,double z,float w,float h,int color) {
        quad(b,x+ux*h,y+uy*h,z+uz*h,color,x+rx*w,y,z+rz*w,color,x-ux*h,y-uy*h,z-uz*h,color,x-rx*w,y,z-rz*w,color);
    }
    /** A small light at a point, for {@link Flair}. Skipped when it is off screen. */
    static void spot(double x,double y,double z,float size,int color) { if (seen(x,y,z,.2)) mote(light,x,y,z,size,size,color); }
    /** A line of light from one point to another, always turned toward the camera, fading to its tail. */
    private static void streak(VertexConsumer b,double x0,double y0,double z0,double x1,double y1,double z1,float width,int head,int tail) {
        double dx=x1-x0, dy=y1-y0, dz=z1-z0, ex=x0-cx, ey=y0-cy, ez=z0-cz;
        double wx=dy*ez-dz*ey, wy=dz*ex-dx*ez, wz=dx*ey-dy*ex, l=Math.sqrt(wx*wx+wy*wy+wz*wz);
        if (l<1e-7) return;
        wx*=width/l; wy*=width/l; wz*=width/l;
        quad(b,x0+wx,y0+wy,z0+wz,head,x0-wx,y0-wy,z0-wz,head,x1-wx,y1-wy,z1-wz,tail,x1+wx,y1+wy,z1+wz,tail);
    }
    /** A flat ring on the ground: bright on its line, fading out to both sides. */
    private static void ring(VertexConsumer b,double x,double y,double z,float r,float thick,int color) {
        int clear=color&0xffffff, step=r<2 ? 2 : 1;
        float in=Math.max(0,r-thick), out=r+thick*.4f;
        for (int i=0;i<CIRCLE;i+=step) {
            float c0=COS[i], s0=SIN[i], c1=COS[i+step], s1=SIN[i+step];
            quad(b,x+c0*in,y,z+s0*in,clear,x+c1*in,y,z+s1*in,clear,x+c1*r,y,z+s1*r,color,x+c0*r,y,z+s0*r,color);
            quad(b,x+c0*r,y,z+s0*r,color,x+c1*r,y,z+s1*r,color,x+c1*out,y,z+s1*out,clear,x+c0*out,y,z+s0*out,clear);
        }
    }

    // ------------------------------------------------------------------ particles

    private static final int MAX=512;
    private static final byte SPARK=0, SHARD=1;
    private static final double[] PX=new double[MAX], PY=new double[MAX], PZ=new double[MAX], BORN=new double[MAX];
    private static final float[] VX=new float[MAX], VY=new float[MAX], VZ=new float[MAX], PULL=new float[MAX], SIZE=new float[MAX], LIFE=new float[MAX];
    private static final int[] TINT=new int[MAX];
    private static final byte[] KIND=new byte[MAX];
    private static int slot;
    private static double busyUntil;
    private static double now() { return System.nanoTime()/1e9; }
    /** The oldest one makes way when the pool is full, so a crowded fight can never pile up work. */
    private static void spawn(byte kind,double x,double y,double z,double vx,double vy,double vz,float pull,float size,float life,int color) {
        int i=slot;
        slot=(slot+1)%MAX;
        double t=now();
        KIND[i]=kind; PX[i]=x; PY[i]=y; PZ[i]=z; BORN[i]=t;
        VX[i]=(float)vx; VY[i]=(float)vy; VZ[i]=(float)vz;
        PULL[i]=pull; SIZE[i]=size; LIFE[i]=life; TINT[i]=color;
        busyUntil=Math.max(busyUntil,t+life);
    }
    /** Particles in the air right now. */
    static int alive() {
        double t=now();
        int n=0;
        for (int i=0;i<MAX;i++) if (LIFE[i]>0 && t-BORN[i]<LIFE[i]) n++;
        return n;
    }
    private static final float DRAG=2.4f;
    private static void particles(double t) {
        if (t>busyUntil) return;
        for (int i=0;i<MAX;i++) {
            float life=LIFE[i];
            if (life<=0) continue;
            float age=(float)(t-BORN[i]);
            if (age>=life) { LIFE[i]=0; continue; }
            // Slowed by the air: the way covered so far follows straight from the age.
            float e=(float)Math.exp(-DRAG*age), way=(1-e)/DRAG;
            double x=PX[i]+VX[i]*way, y=PY[i]+VY[i]*way-PULL[i]*age*age*.5, z=PZ[i]+VZ[i]*way;
            if (!seen(x,y,z,.6)) continue;
            float left=1-age/life;
            int color=Ui.alpha(TINT[i],(int)(255*Math.min(1,left*1.6f)));
            if (KIND[i]==SPARK) {
                double dx=VX[i]*e, dy=VY[i]*e-PULL[i]*age, dz=VZ[i]*e, k=.055;
                streak(solid,x,y,z,x-dx*k,y-dy*k,z-dz*k,SIZE[i]*(.5f+.6f*left),color,color&0xffffff);
            } else {
                float w=SIZE[i]*left*Math.abs(COS[(int)(age*70+i)%CIRCLE])+.004f;
                mote(solid,x,y,z,w,SIZE[i]*left*1.5f,color);
            }
        }
    }

    /** Things that happen at one place for a moment: 0 pop, 1 souls, 2 burst, 3 bolt. */
    private static final int MOMENTS=16;
    private static final double[] MX=new double[MOMENTS], MY=new double[MOMENTS], MZ=new double[MOMENTS], MAT=new double[MOMENTS];
    private static final int[] MKIND=new int[MOMENTS], MTINT=new int[MOMENTS];
    static { java.util.Arrays.fill(MAT,-99); }
    private static int moment;
    private static void moment(int kind,double x,double y,double z,int color) {
        int i=moment;
        moment=(moment+1)%MOMENTS;
        MKIND[i]=kind; MX[i]=x; MY[i]=y; MZ[i]=z; MTINT[i]=color; MAT[i]=now();
    }
    private static void moments(double t) {
        for (int i=0;i<MOMENTS;i++) {
            double age=t-MAT[i], life=MKIND[i]==3 ? .45 : .8;
            if (age>=life || !seen(MX[i],MY[i]+1,MZ[i],4)) continue;
            float left=(float)(1-age/life), out=1-left*left*left;
            int color=Ui.alpha(MTINT[i],(int)(230*left));
            ring(solid,MX[i],MY[i]+.06,MZ[i],.2f+out*(MKIND[i]==0 ? 2.6f : 1.8f),.35f,color);
            if (MKIND[i]==0) ring(solid,MX[i],MY[i]+1,MZ[i],.2f+out*1.7f,.25f,Ui.alpha(MTINT[i],(int)(150*left)));
            if (MKIND[i]==3) {
                // A jagged bolt that jumps to a new shape a few times while it fades.
                int shape=(int)(age*18);
                double x=MX[i], y=MY[i], z=MZ[i];
                for (int k=0;k<9;k++) {
                    double nx=MX[i]+(hash(k+i*31,shape)-.5)*(.5+k*.22), ny=y+1.7, nz=MZ[i]+(hash(k+i*31,shape+77)-.5)*(.5+k*.22);
                    streak(solid,x,y,z,nx,ny,nz,.1f,color,color);
                    streak(light,x,y,z,nx,ny,nz,.03f,Ui.alpha(0xffffffff,(int)(255*left)),Ui.alpha(0xffffffff,(int)(255*left)));
                    x=nx; y=ny; z=nz;
                }
            }
        }
    }

    // ------------------------------------------------------------------ combat: what happened

    private static final Int2FloatOpenHashMap HEALTH=new Int2FloatOpenHashMap();
    private static final Int2LongOpenHashMap STRUCK=new Int2LongOpenHashMap();
    static { HEALTH.defaultReturnValue(Float.NaN); STRUCK.defaultReturnValue(-10_000); }
    private static long ticks, crystalStruck=-10_000;
    private static final EndCrystalEntity[] CRYSTALS=new EndCrystalEntity[24];
    private static int crystals;
    private static Object world;

    /** You are about to hit something. Only looks: the hit itself is not touched. */
    static void struck(ClientPlayerEntity you,Entity target) {
        var s=settings;
        if (target instanceof EndCrystalEntity) { crystalStruck=ticks; return; }
        if (!(target instanceof LivingEntity e)) return;
        if (STRUCK.size()>128) STRUCK.clear();
        STRUCK.put(e.getId(),ticks);
        if (!s.hitFx || !s.sparks) return;
        boolean crit=you.fallDistance>0 && !you.isOnGround() && !you.isClimbing() && !you.isTouchingWater() && !you.isSprinting() && you.getAttackCooldownProgress(.5f)>.9f;
        double h=e.getHeight()*.6, dx=you.getX()-e.getX(), dz=you.getZ()-e.getZ(), l=Math.max(.01,Math.hypot(dx,dz));
        double x=e.getX()+dx/l*e.getWidth()*.5, y=e.getY()+h, z=e.getZ()+dz/l*e.getWidth()*.5;
        burst(x,y,z,some(crit ? 26 : 13),crit ? 7.5f : 5f,crit ? .034f : .024f,crit ? .55f : .38f,crit ? 0xffffd27a : tint(s,now(),0));
    }
    private static void burst(double x,double y,double z,int n,float speed,float size,float life,int color) {
        var r=java.util.concurrent.ThreadLocalRandom.current();
        for (int i=0;i<n;i++) {
            double up=r.nextDouble(-.7,1), a=r.nextDouble(Math.PI*2), flat=Math.sqrt(Math.max(0,1-up*up)), v=speed*r.nextDouble(.45,1);
            spawn(SPARK,x,y,z,Math.cos(a)*flat*v,up*v,Math.sin(a)*flat*v,5,size,life*(float)r.nextDouble(.6,1),r.nextInt(4)==0 ? Ui.mix(color,0xffffffff,.6f) : color);
        }
    }
    /** A totem saved someone in view. */
    static void popped(Entity e) {
        if (!settings.hitFx || !settings.popFx || !(e instanceof PlayerEntity)) return;
        var you=MinecraftClient.getInstance().player;
        if (you==null || e.squaredDistanceTo(you)>48*48) return;
        var r=java.util.concurrent.ThreadLocalRandom.current();
        moment(0,e.getX(),e.getY(),e.getZ(),0xffffd36b);
        for (int i=some(46);i>0;i--) {
            double a=r.nextDouble(Math.PI*2), v=r.nextDouble(1.5,5.5);
            spawn(SHARD,e.getX(),e.getY()+r.nextDouble(.4,1.6),e.getZ(),Math.cos(a)*v,r.nextDouble(.5,6),Math.sin(a)*v,4,.07f,(float)r.nextDouble(.7,1.5),
                switch (i%3) { case 0 -> 0xffffd36b; case 1 -> 0xff8ff0a4; default -> tint(settings,now(),i*.02); });
        }
    }
    private static void killed(LivingEntity e,Settings s) {
        int color=tint(s,now(),0);
        double x=e.getX(), y=e.getY(), z=e.getZ();
        moment(s.killStyle+1,x,y,z,color);
        var r=java.util.concurrent.ThreadLocalRandom.current();
        if (s.killStyle==0) for (int i=some(30);i>0;i--) {
            double a=r.nextDouble(Math.PI*2), d=r.nextDouble(.15,.7);
            spawn(SHARD,x+Math.cos(a)*d,y+r.nextDouble(0,.6),z+Math.sin(a)*d,Math.cos(a)*.3,r.nextDouble(2.5,6),Math.sin(a)*.3,-.4f,.06f,(float)r.nextDouble(.8,1.5),Ui.mix(color,0xffffffff,(float)r.nextDouble(.6)));
        }
        else burst(x,y+e.getHeight()*.5,z,some(s.killStyle==1 ? 44 : 22),8,.03f,.7f,color);
    }

    private static final int NUMBERS=24;
    private static final double[] NX=new double[NUMBERS], NY=new double[NUMBERS], NZ=new double[NUMBERS], NAT=new double[NUMBERS];
    private static final String[] NTEXT=new String[NUMBERS];
    private static final boolean[] NBIG=new boolean[NUMBERS];
    static { java.util.Arrays.fill(NAT,-99); }
    private static int number;
    static String amount(float damage) {
        return damage>=9.95f || Math.abs(damage-Math.round(damage))<.05f ? String.valueOf(Math.round(damage)) : String.format(Locale.ROOT,"%.1f",damage);
    }
    private static void number(LivingEntity e,float damage) {
        int i=number;
        number=(number+1)%NUMBERS;
        double side=(hash(i,(int)ticks)-.5)*.7;
        NX[i]=e.getX()+rx*side; NY[i]=e.getY()+e.getHeight()*.85; NZ[i]=e.getZ()+rz*side;
        NAT[i]=now(); NTEXT[i]=amount(damage); NBIG[i]=damage>=8;
    }
    /** Was this one hit by you, or by a crystal you just set off? */
    private static boolean mine(int id) { return ticks-STRUCK.get(id)<=100 || ticks-crystalStruck<=10; }

    /** Once a client tick: health changes, crystals in view and the landing spot. */
    static void tick(MinecraftClient c,Settings s) {
        ticks++;
        if (c.world!=world) reset(c.world);
        crystals=0;
        if (c.world==null || c.player==null) return;
        boolean health=s.hitFx && (s.damage || s.killFx);
        if (health || s.crystalFx) {
            if (ticks%600==0) HEALTH.clear();
            for (var e:c.world.getEntities()) {
                if (e instanceof EndCrystalEntity k) { if (s.crystalFx && crystals<CRYSTALS.length && k.squaredDistanceTo(c.player)<48*48) CRYSTALS[crystals++]=k; continue; }
                if (!health || e==c.player || !(e instanceof LivingEntity living) || living.squaredDistanceTo(c.player)>32*32) continue;
                float hp=living.getHealth()+living.getAbsorptionAmount(), was=HEALTH.put(living.getId(),hp);
                if (!(was-hp>.05f) || !mine(living.getId())) continue;
                if (s.damage) number(living,was-hp);
                if (s.killFx && living.getHealth()<=0) killed(living,s);
            }
        } else if (!HEALTH.isEmpty()) HEALTH.clear();
        for (int i=crystals;i<CRYSTALS.length && CRYSTALS[i]!=null;i++) CRYSTALS[i]=null;
        gliding(c,s);
        if (s.footprints) step(c.player);
    }
    private static void reset(Object now) {
        world=now;
        // Every world loads with a few slow seconds. They say nothing about the frame rate to come.
        guard=1;
        settled=System.nanoTime()+8_000_000_000L;
        HEALTH.clear(); STRUCK.clear();
        java.util.Arrays.fill(LIFE,0);
        java.util.Arrays.fill(MAT,-99); java.util.Arrays.fill(NAT,-99); java.util.Arrays.fill(PRINTAT,-99);
        java.util.Arrays.fill(CRYSTALS,null);
        tips=0; land=null; highlightAt=0;
    }

    // ------------------------------------------------------------------ on your character

    private static void wings(ClientPlayerEntity you,double x,double y,double z,double t,float delta,Settings s) {
        float yaw=MathHelper.lerpAngleDegrees(delta,you.lastBodyYaw,you.bodyYaw)*MathHelper.RADIANS_PER_DEGREE;
        float sin=MathHelper.sin(yaw), cos=MathHelper.cos(yaw), bx=sin, bz=-cos, sx=-cos, sz=-sin;
        double speed=Math.hypot(you.getX()-you.lastX,you.getZ()-you.lastZ);
        // A slow breath while standing, quicker beats while moving or in the air.
        boolean air=!you.isOnGround();
        double beat=Motion.reduced ? 0 : Math.sin(t*(air ? 9 : 2.2+speed*8))*(air ? 16 : 6);
        double ax=x+bx*.2, ay=y+(you.isSneaking() ? 1.05 : 1.32), az=z+bz*.2;
        for (int side=-1;side<=1;side+=2) for (int k=0;k<6;k++) {
            double a=Math.toRadians(24+k*21+beat*(1-k*.08)), up=Math.cos(a), flat=Math.sin(a)*side;
            double dx=sx*flat*.93+bx*.36, dy=up, dz=sz*flat*.93+bz*.36;
            // The direction the feather's width runs in: along the wing, across the feather.
            double nx=sx*up*side*.93, ny=-Math.sin(a), nz=sz*up*side*.93;
            double len=1.42-Math.abs(k-1.2)*.17, mid=len*.58, w=.1;
            int color=Flair.color(s,t,k*.05), root=Ui.alpha(color,150), body=Ui.alpha(color,205), tip=Ui.alpha(Ui.mix(color,0xffffffff,.55f),45);
            quad(solid,ax,ay,az,root,ax+dx*mid+nx*w,ay+dy*mid+ny*w,az+dz*mid+nz*w,body,ax+dx*len,ay+dy*len,az+dz*len,tip,ax+dx*mid-nx*w,ay+dy*mid-ny*w,az+dz*mid-nz*w,body);
            streak(light,ax,ay,az,ax+dx*len,ay+dy*len,az+dz*len,.018f,Ui.alpha(color,70),Ui.alpha(color,60));
        }
    }
    private static void shards(double x,double y,double z,double t,Settings s) {
        int n=5;
        double turn=Motion.reduced ? 0 : t;
        for (int i=0;i<n;i++) {
            double a=turn*1.1+i*Math.PI*2/n, px=x+Math.cos(a)*.95, py=y+1.05+Math.sin(turn*1.7+i*1.9)*.22, pz=z+Math.sin(a)*.95;
            if (!seen(px,py,pz,.3)) continue;
            int color=Flair.color(s,t,i/(double)n);
            // Two pyramids, base to base: eight sides, each a quad with two corners at the tip.
            float w=.065f, h=.16f, spin=(float)(turn*2+i);
            float c0=MathHelper.cos(spin)*w, s0=MathHelper.sin(spin)*w;
            for (int f=0;f<4;f++) {
                float ax=f==0 ? c0 : f==1 ? -s0 : f==2 ? -c0 : s0, az=f==0 ? s0 : f==1 ? c0 : f==2 ? -s0 : -c0;
                float bx=-az, bz=ax;
                int lit=Ui.alpha(Ui.mix(color,0xffffffff,f%2==0 ? .45f : .1f),225), dim=Ui.alpha(Ui.mix(color,0xff000000,f%2==0 ? .15f : .4f),225);
                quad(solid,px+ax,py,pz+az,lit,px+bx,py,pz+bz,lit,px,py+h,pz,lit,px,py+h,pz,lit);
                quad(solid,px+ax,py,pz+az,dim,px+bx,py,pz+bz,dim,px,py-h,pz,dim,px,py-h,pz,dim);
            }
            mote(light,px,py,pz,.2f,.2f,Ui.alpha(color,40));
        }
    }
    private static final int PRINTS=48;
    private static final double PRINT_LIFE=7;
    private static final double[] PRINTX=new double[PRINTS], PRINTY=new double[PRINTS], PRINTZ=new double[PRINTS], PRINTAT=new double[PRINTS];
    private static final float[] PRINTYAW=new float[PRINTS];
    static { java.util.Arrays.fill(PRINTAT,-99); }
    private static int print;
    private static double printX, printZ;
    private static void step(ClientPlayerEntity you) {
        double dx=you.getX()-printX, dz=you.getZ()-printZ, far=dx*dx+dz*dz;
        if (far<.75*.75 || !you.isOnGround() || you.isTouchingWater() || you.hasVehicle()) return;
        printX=you.getX(); printZ=you.getZ();
        if (far>16) return;
        int i=print;
        print=(print+1)%PRINTS;
        float yaw=(float)Math.atan2(-dx,dz);
        double side=(i&1)==0 ? .14 : -.14;
        PRINTX[i]=you.getX()-Math.cos(yaw)*side; PRINTY[i]=you.getY()+.025; PRINTZ[i]=you.getZ()-Math.sin(yaw)*side;
        PRINTYAW[i]=yaw; PRINTAT[i]=now();
    }
    private static void footprints(double t,Settings s) {
        for (int i=0;i<PRINTS;i++) {
            double age=t-PRINTAT[i];
            if (age>=PRINT_LIFE || !seen(PRINTX[i],PRINTY[i],PRINTZ[i],.4)) continue;
            int color=Ui.alpha(Flair.color(s,t,i*.03),(int)(190*(1-age/PRINT_LIFE)));
            double sin=Math.sin(PRINTYAW[i]), cos=Math.cos(PRINTYAW[i]), x=PRINTX[i], y=PRINTY[i], z=PRINTZ[i];
            // Sole and heel.
            pad(x,y,z,sin,cos,-.02,.15,.062,color);
            pad(x,y,z,sin,cos,-.15,-.05,.05,color);
        }
    }
    private static void pad(double x,double y,double z,double sin,double cos,double from,double to,double w,int color) {
        double fx0=-sin*from, fz0=cos*from, fx1=-sin*to, fz1=cos*to, wx=cos*w, wz=sin*w;
        quad(solid,x+fx0-wx,y,z+fz0-wz,color,x+fx0+wx,y,z+fz0+wz,color,x+fx1+wx,y,z+fz1+wz,color,x+fx1-wx,y,z+fz1-wz,color);
    }

    // ------------------------------------------------------------------ elytra

    private static final int TIPS=84;
    private static final double TIP_LIFE=1.5;
    /** Both wingtips, six numbers a point, and when each was passed. */
    private static final double[] TIP=new double[TIPS*6], TIPAT=new double[TIPS];
    private static int tips, tipNext;
    /** Where the glide would touch down on its present course, or null. */
    static Vec3d land;
    /** Free height under the player while gliding, or -1 when that isn't known. */
    static int height=-1;
    static int rockets;
    private static void gliding(MinecraftClient c,Settings s) {
        var you=c.player;
        if (!you.isGliding() || !s.elytraFx || !s.landing && !s.flightHud) { land=null; height=-1; return; }
        if (s.flightHud) {
            var at=you.getBlockPos();
            height=c.world.isChunkLoaded(at.getX()>>4,at.getZ()>>4) ? Math.max(0,(int)you.getY()-c.world.getTopY(Heightmap.Type.MOTION_BLOCKING,at.getX(),at.getZ())) : -1;
            if (ticks%10==0) {
                int n=0;
                for (int i=0;i<36;i++) { var st=you.getInventory().getStack(i); if (st.isOf(net.minecraft.item.Items.FIREWORK_ROCKET)) n+=st.getCount(); }
                var off=you.getOffHandStack();
                rockets=n+(off.isOf(net.minecraft.item.Items.FIREWORK_ROCKET) ? off.getCount() : 0);
            }
        }
        if (!s.landing) { land=null; return; }
        // The Path Finder knows where it means to set down. By hand, it is wherever the course meets the ground.
        var planned=FieldTools.navigator.touchdown();
        if (planned!=null) { land=planned; return; }
        if (ticks%2!=0) return;
        var from=you.getEntityPos();
        var v=you.getVelocity();
        if (v.lengthSquared()<.01) { land=null; return; }
        var hit=c.world.raycast(new RaycastContext(from,from.add(v.normalize().multiply(160)),RaycastContext.ShapeType.COLLIDER,RaycastContext.FluidHandling.ANY,you));
        land=hit.getType()==HitResult.Type.BLOCK ? hit.getPos() : null;
    }
    private static void tips(ClientPlayerEntity you,double x,double y,double z,double t,Settings s) {
        if (you.isGliding()) {
            var v=you.getVelocity();
            double flat=Math.hypot(v.x,v.z);
            if (flat>.05) {
                double sx=-v.z/flat, sz=v.x/flat;
                int last=Math.floorMod(tipNext-1,TIPS);
                double lx=(TIP[last*6]+TIP[last*6+3])/2, ly=TIP[last*6+1], lz=(TIP[last*6+2]+TIP[last*6+5])/2;
                double moved=(x-lx)*(x-lx)+(y+.35-ly)*(y+.35-ly)+(z-lz)*(z-lz);
                if (tips>0 && moved>400) tips=0;
                if (tips==0 || moved>.45*.45) {
                    int i=tipNext*6;
                    TIP[i]=x+sx*1.25; TIP[i+1]=y+.35; TIP[i+2]=z+sz*1.25; TIP[i+3]=x-sx*1.25; TIP[i+4]=y+.35; TIP[i+5]=z-sz*1.25;
                    TIPAT[tipNext]=t;
                    tipNext=(tipNext+1)%TIPS;
                    tips=Math.min(TIPS,tips+1);
                }
            }
        }
        while (tips>0 && t-TIPAT[Math.floorMod(tipNext-tips,TIPS)]>TIP_LIFE) tips--;
        for (int k=1;k<tips;k++) {
            int a=Math.floorMod(tipNext-k,TIPS), b=Math.floorMod(tipNext-k-1,TIPS);
            float fa=(float)Math.max(0,1-(t-TIPAT[a])/TIP_LIFE), fb=(float)Math.max(0,1-(t-TIPAT[b])/TIP_LIFE);
            if (fa<=0) break;
            int color=tint(s,t,k*.012), ca=Ui.alpha(color,(int)(210*fa)), cb=Ui.alpha(color,(int)(210*fb));
            for (int side=0;side<6;side+=3) {
                double ax=TIP[a*6+side], ay=TIP[a*6+side+1], az=TIP[a*6+side+2];
                if (!seen(ax,ay,az,1.5)) continue;
                streak(solid,ax,ay,az,TIP[b*6+side],TIP[b*6+side+1],TIP[b*6+side+2],.05f*fa+.012f,ca,cb);
            }
        }
    }
    /** Air rushing past, only once it is really fast. Streaks have fixed places in the world, so they pass by for free. */
    private static void rush(ClientPlayerEntity you,double t) {
        var v=you.getVelocity();
        double speed=v.length();
        if (!you.isGliding() || speed<.85 || Motion.reduced) return;
        float strength=(float)Math.min(1,(speed-.85)/.9);
        double k=1.1+speed*.9;
        for (int i=some(46);i>0;i--) {
            double x=cx+wrap(hash(i,1)*18-cx,18)-9, y=cy+wrap(hash(i,2)*18-cy,18)-9, z=cz+wrap(hash(i,3)*18-cz,18)-9;
            double dx=x-cx, dy=y-cy, dz=z-cz, d=Math.sqrt(dx*dx+dy*dy+dz*dz);
            if (d<2.2 || d>9 || !seen(x,y,z,1.5)) continue;
            int color=Ui.alpha(0xffffffff,(int)(105*strength*Math.min(1,(9-d)/3)));
            streak(solid,x,y,z,x-v.x*k,y-v.y*k,z-v.z*k,.011f,color,color&0xffffff);
        }
    }
    private static void landing(double t,Settings s) {
        var p=land;
        if (p==null || !seen(p.x,p.y,p.z,8)) return;
        double d=Math.sqrt((p.x-cx)*(p.x-cx)+(p.y-cy)*(p.y-cy)+(p.z-cz)*(p.z-cz));
        // Grows with distance, so it stays readable from high up.
        float r=(float)Math.clamp(d*.035,1.1,6), beat=Motion.reduced ? .5f : (float)(t*.8%1);
        int color=tint(s,t,0);
        ring(solid,p.x,p.y+.12,p.z,r,r*.28f,Ui.alpha(color,235));
        ring(solid,p.x,p.y+.12,p.z,r*(1.7f-.7f*beat),r*.14f,Ui.alpha(color,(int)(200*beat)));
        streak(solid,p.x,p.y,p.z,p.x,p.y+r*5,p.z,r*.07f,Ui.alpha(color,190),color&0xffffff);
    }

    // ------------------------------------------------------------------ crystals

    private static void crystals(double t,float delta,Settings s) {
        double turn=Motion.reduced ? 0 : t*s.crystalSpin/100, cosT=Math.cos(turn), sinT=Math.sin(turn);
        float size=Live.on ? 1 : s.crystalSize/100f;
        for (int i=0;i<crystals;i++) {
            var e=CRYSTALS[i];
            if (e==null || e.isRemoved()) continue;
            var p=e.getLerpedPos(delta);
            if (!seen(p.x,p.y+1,p.z,2)) continue;
            double y=p.y+size;
            int color=s.rainbow ? Flair.color(s,t,i*.13) : s.crystalTint;
            for (int k=0;k<3;k++) {
                // Three thin loops of light around it, each tilted its own way.
                double tilt=k*Math.PI/3+turn*.4, ct=Math.cos(tilt), st=Math.sin(tilt), r=(.95+.06*Math.sin(t*2+k))*size;
                double ox=0, oy=0, oz=0;
                for (int q=0;q<=CIRCLE;q+=4) {
                    double a=COS[q]*r, b=SIN[q]*r, qx=p.x+a*cosT-b*ct*sinT, qy=y+b*st, qz=p.z+a*sinT+b*ct*cosT;
                    if (q>0) streak(solid,ox,oy,oz,qx,qy,qz,.024f*size,Ui.alpha(color,235),Ui.alpha(color,235));
                    ox=qx; oy=qy; oz=qz;
                }
            }
            mote(light,p.x,y,p.z,.85f*size,.85f*size,Ui.alpha(color,46));
            ring(solid,p.x,p.y+.05,p.z,.8f*size,.5f*size,Ui.alpha(color,130));
        }
    }
    /** For the crystal renderer: how big, and how quickly it turns. */
    public static float crystalScale() { return settings.crystalFx && !FieldTools.sessionStopped ? settings.crystalSize/100f : 1; }
    public static float crystalTurn() { return settings.crystalFx && !FieldTools.sessionStopped ? settings.crystalSpin/100f : 1; }

    // ------------------------------------------------------------------ surroundings

    static final String[] WEATHER={"Off","Petals","Snow","Embers","Stardust"};
    private static final int[] FALLING={0,0xffffb3d1,0xffffffff,0xffff8b3d,0xffffe9a8};
    private static void weather(MinecraftClient c,double t,Settings s) {
        int kind=s.weather, n=some(Math.round(4.4f*s.weatherAmount));
        boolean roof=c.world.getDimension().hasCeiling(), up=kind==3, still=kind==4;
        float fall=kind==2 ? 1.5f : up ? -.9f : still ? .12f : .8f;
        double time=Motion.reduced ? t*.4 : t;
        for (int i=0;i<n;i++) {
            float h=hash(i,5), sway=SIN[(int)(wrap(time*(4+h*5)+i*7,CIRCLE))];
            double x=cx+wrap(hash(i,1)*26+time*(still ? .1 : .45)+sway*.35-cx,26)-13;
            double y=cy+wrap(hash(i,2)*16-time*fall*(.7+h*.6)-cy,16)-7;
            double z=cz+wrap(hash(i,3)*26+time*.2*(h-.3)-cz,26)-13;
            if (!seen(x,y,z,.2)) continue;
            // Nothing falls through a roof.
            if (!roof && y<c.world.getTopY(Heightmap.Type.MOTION_BLOCKING,MathHelper.floor(x),MathHelper.floor(z))) continue;
            double d=Math.sqrt((x-cx)*(x-cx)+(y-cy)*(y-cy)+(z-cz)*(z-cz));
            float near=(float)Math.clamp(Math.min((d-.7)/1.5,(12.5-d)/4),0,1);
            if (near<=0) continue;
            float twinkle=up || still ? .55f+.45f*SIN[(int)wrap(time*9*(.6+h)+i*11,CIRCLE)] : 1;
            int color=Ui.alpha(kind==1 && (i&3)==0 ? 0xffffd9e6 : FALLING[kind],(int)(215*near*Math.max(.1f,twinkle)));
            float size=kind==1 ? .075f : kind==2 ? .05f : .042f;
            if (kind==1) mote(solid,x,y,z,size*(.25f+.75f*Math.abs(COS[(int)wrap(time*8*(.5+h)+i*5,CIRCLE)])),size*1.25f,color);
            else mote(up || still ? light : solid,x,y,z,size*(.7f+h*.6f),size*(.7f+h*.6f),color);
        }
    }
    /** 0 by day, 1 in the middle of the night, easing over dusk and dawn. */
    static float night(long time) {
        float now=Math.floorMod(time,24000L);
        return Math.clamp(Math.min((now-12600)/1200,(23400-now)/1200),0f,1f);
    }
    private static float reach(MinecraftClient c) {
        // Behind all terrain, in front of what the game stops drawing.
        return Math.min(c.gameRenderer.getFarPlaneDistance()*.8f,Math.max(220,c.options.getClampedViewDistance()*16*1.6f));
    }
    private static void aurora(MinecraftClient c,double t) {
        float dark=c.world.getRegistryKey()==World.END ? .8f : c.world.getDimension().hasSkyLight() ? night(c.world.getTimeOfDay())*(1-c.world.getRainGradient(1)) : 0;
        if (dark<=.01f) return;
        double r=reach(c)*.72, time=Motion.reduced ? 0 : t*.12;
        int seg=budget<.4f ? 16 : 30;
        for (int band=0;band<3;band++) {
            double span=1.9, start=-1.2+band*.75, ox=0, oz=0, oy=0, ot=0;
            int low=0;
            for (int i=0;i<=seg;i++) {
                double u=i/(double)seg, a=start+u*span+Math.sin(u*5+time*3+band*2)*.09;
                double d=r*(.8+band*.09+.05*Math.sin(u*9-time*4+band)), x=cx+Math.cos(a)*d, z=cz-Math.abs(Math.sin(a+.35))*d*.9-r*.12;
                double y=cy+r*(.34+band*.07+.035*Math.sin(u*7+time*5)), top=y+r*(.2+.07*Math.sin(u*13+time*7+band));
                float edge=(float)Math.sin(u*Math.PI), shimmer=.62f+.38f*(float)Math.sin(u*31+time*22+band*3);
                int color=Ui.alpha(Ui.mix(band==1 ? 0xff5cf0c0 : 0xff54e8a0,0xff8f6bff,(float)(.25+.5*u)),(int)(205*dark*edge*shimmer));
                if (i>0 && seen((x+ox)/2,(y+top)/2,(z+oz)/2,r*.3)) quad(light,ox,oy,oz,low,x,y,z,color,x,top,z,color&0xffffff,ox,ot,oz,low&0xffffff);
                ox=x; oz=z; oy=y; ot=top; low=color;
            }
        }
    }
    /** A wash of color over the sky, strongest at the horizon. Terrain is nearer, so it stays as it is. */
    private static void sky(MinecraftClient c,Settings s) {
        double r=reach(c);
        int horizon=Ui.alpha(s.skyColor,(int)(2.55f*s.skyStrength)), high=Ui.alpha(Ui.mix(s.skyColor,0xff000000,.25f),(int)(1.4f*s.skyStrength));
        for (int i=0;i<CIRCLE;i+=4) {
            float c0=COS[i], s0=SIN[i], c1=COS[i+4], s1=SIN[i+4];
            quad(solid,cx+c0*r,cy-r*.12,cz+s0*r,horizon,cx+c1*r,cy-r*.12,cz+s1*r,horizon,cx+c1*r*.86,cy+r*.45,cz+s1*r*.86,high,cx+c0*r*.86,cy+r*.45,cz+s0*r*.86,high);
            quad(solid,cx+c0*r*.86,cy+r*.45,cz+s0*r*.86,high,cx+c1*r*.86,cy+r*.45,cz+s1*r*.86,high,cx,cy+r*.8,cz,high,cx,cy+r*.8,cz,high);
        }
    }

    // ------------------------------------------------------------------ block highlight

    private static final double[] BOX=new double[6], WANT=new double[6];
    private static float shown, mined;
    private static long highlightAt;
    /** Replaces the game's thin outline while it is on. */
    static boolean highlighting() {
        return settings.blockGlide && !FieldTools.sessionStopped && FieldTools.worldFxWorks();
    }
    private static void highlight(MinecraftClient c,MatrixStack m,Vec3d cam,Settings s) {
        long now=System.nanoTime();
        float dt=Math.clamp((now-highlightAt)/1e9f,0f,.1f);
        boolean fresh=highlightAt==0 || now-highlightAt>300_000_000L;
        highlightAt=now;
        boolean on=!c.options.hudHidden && c.crosshairTarget instanceof BlockHitResult hit && hit.getType()==HitResult.Type.BLOCK;
        if (on) {
            var pos=((BlockHitResult)c.crosshairTarget).getBlockPos();
            var shape=c.world.getBlockState(pos).getOutlineShape(c.world,pos);
            if (shape.isEmpty()) on=false;
            else {
                for (int i=0;i<3;i++) {
                    var axis=Direction.Axis.VALUES[i];
                    int base=axis.choose(pos.getX(),pos.getY(),pos.getZ());
                    WANT[i]=base+shape.getMin(axis); WANT[i+3]=base+shape.getMax(axis);
                }
                // Glide to a block near by, appear right away at one further off.
                boolean jump=fresh || shown<.05f || Motion.reduced || Math.abs(WANT[0]-BOX[0])+Math.abs(WANT[1]-BOX[1])+Math.abs(WANT[2]-BOX[2])>6;
                double k=jump ? 1 : 1-Math.exp(-dt*24);
                for (int i=0;i<6;i++) BOX[i]+=(WANT[i]-BOX[i])*k;
            }
        }
        shown+=((on ? 1 : 0)-shown)*(1-(float)Math.exp(-dt*16));
        if (shown<.03f) return;
        int stage=c.interactionManager==null || !c.interactionManager.isBreakingBlock() ? -1 : c.interactionManager.getBlockBreakingProgress();
        float want=stage<0 ? 0 : Math.min(1,(stage+1)/10f);
        mined=want<=0 ? 0 : mined+(want-mined)*(1-(float)Math.exp(-dt*14));
        int color=s.rainbow ? Flair.color(s,now/1e9,0) : s.highlightColor;
        var box=new Box(BOX[0],BOX[1],BOX[2],BOX[3],BOX[4],BOX[5]).expand(.003);
        WorldFx.box(m,cam,box,Ui.alpha(color,(int)(235*shown)),2.2f,WorldFx.lines);
        WorldFx.cube(m,cam,box,Ui.alpha(color,(int)(26*shown)),WorldFx.fill);
        // Fills from the bottom up while the block is being mined.
        if (mined>.01f) WorldFx.cube(m,cam,new Box(box.minX,box.minY,box.minZ,box.maxX,box.minY+(box.maxY-box.minY)*mined,box.maxZ).expand(.001),Ui.alpha(color,(int)(95*shown)),WorldFx.fill);
    }

    // ------------------------------------------------------------------ the frame

    /** Before anything else is drawn: the view, the budget, and what lies behind everything. */
    static void begin(MinecraftClient c,Camera camera,MatrixStack m,double t) {
        var s=settings;
        view(c,camera);
        budget(c,s);
        solid=WorldFx.buffers.getBuffer(WorldFx.fill);
        light=WorldFx.buffers.getBuffer(WorldFx.shine);
        at=m.peek();
        if (!s.ambience) return;
        if (s.skyTint) sky(c,s);
        if (s.aurora) aurora(c,t);
        if (s.weather>0) weather(c,t,s);
    }
    static void render(MinecraftClient c,MatrixStack m,Vec3d cam,double t) {
        var s=settings;
        var you=c.player;
        float delta=c.getRenderTickCounter().getTickProgress(false);
        double x=MathHelper.lerp(delta,you.lastX,you.getX()), y=MathHelper.lerp(delta,you.lastY,you.getY()), z=MathHelper.lerp(delta,you.lastZ,you.getZ());
        boolean outside=!you.isInvisible() && (!c.options.getPerspective().isFirstPerson() || FieldTools.camera.active());
        if (outside && s.wings && !you.isGliding() && !you.isSwimming()) wings(you,x,y,z,t,delta,s);
        if (s.shards && !you.isInvisible()) shards(x,y,z,t,s);
        if (s.footprints) footprints(t,s);
        if (s.elytraFx && s.tips) tips(you,x,y,z,t,s); else tips=0;
        if (s.elytraFx && s.speedLines) rush(you,t);
        if (s.elytraFx && s.landing) landing(t,s);
        if (s.crystalFx) crystals(t,delta,s);
        if (s.blockGlide) highlight(c,m,cam,s);
        particles(t);
        moments(t);
        solid=light=null;
        at=null;
    }

    // ------------------------------------------------------------------ on the screen

    /** Damage numbers and the low-health pulse, under the HUD. */
    static void overlay(MinecraftClient c,DrawContext g,int w,int h) {
        var s=settings;
        if (s.pulse) pulse(c,g,w,h,s);
        if (s.hitFx && s.damage) numbers(c,g,w,h);
    }
    private static void numbers(MinecraftClient c,DrawContext g,int w,int h) {
        double t=now();
        var tr=c.textRenderer;
        var m=g.getMatrices();
        for (int i=0;i<NUMBERS;i++) {
            float age=(float)((t-NAT[i])/1.05);
            if (age>=1 || NTEXT[i]==null) continue;
            var at=Overlay.onScreen(c,new Vec3d(NX[i],NY[i]+(Motion.reduced ? 0 : .75*Motion.easeOutCubic(age)),NZ[i]),w,h);
            if (at==null) continue;
            // Pops in a little too big, then settles.
            float k=(NBIG[i] ? 1.55f : 1.15f)*(Motion.reduced ? 1 : 1+.5f*(1-Math.min(1,age*7)));
            int color=Ui.alpha(NBIG[i] ? 0xffffb454 : 0xffffffff,(int)(255*Math.min(1,(1-age)*2.4f)));
            m.pushMatrix();
            m.translate(at[0],at[1]);
            m.scale(k,k);
            int half=Ui.width(tr,NTEXT[i],Ui.STRONG)/2;
            Ui.text(g,tr,NTEXT[i],Ui.STRONG,-half+1,-3,Ui.alpha(0xff000000,(color>>>24)*2/3));
            Ui.text(g,tr,NTEXT[i],Ui.STRONG,-half,-4,color);
            m.popMatrix();
        }
    }
    /** How strongly the edges glow: nothing above the limit, full at half a heart. */
    static float danger(float health,int limit) { return health<=0 || health>limit ? 0 : Math.clamp(1.15f-health/(limit+1f),.25f,1f); }
    private static void pulse(MinecraftClient c,DrawContext g,int w,int h,Settings s) {
        if (c.player.isCreative() || c.player.isSpectator()) return;
        float danger=danger(c.player.getHealth(),s.pulseAt);
        if (danger<=0) return;
        double t=now()*(1.1+danger);
        // Two quick beats and a rest, like a heart.
        double p=t%1, beat=Math.max(Math.exp(-Math.pow((p-.12)*11,2)),.7*Math.exp(-Math.pow((p-.34)*11,2)));
        int color=Ui.alpha(0xffff2f4d,(int)(150*danger*(Motion.reduced ? .6 : .35+.65*beat))), clear=color&0xffffff;
        int d=Math.max(18,h/5), side=Math.max(18,w/9);
        g.fillGradient(0,0,w,d,color,clear);
        g.fillGradient(0,h-d,w,h,clear,color);
        Ui.hgrad(g,0,0,side,h,color,clear);
        var m=g.getMatrices();
        m.pushMatrix();
        m.translate(w,h);
        m.rotate((float)Math.PI);
        Ui.hgrad(g,0,0,side,h,color,clear);
        m.popMatrix();
    }
    static final String[] CROSSES={"Cross","Dot","Circle","Corners"};
    /** Your own crosshair in place of the game's. False when the game should draw its own. */
    static boolean crosshair(MinecraftClient c,DrawContext g) {
        var s=settings;
        if (FieldTools.sessionStopped || !s.crosshair || c.player==null || c.options.hudHidden || !c.options.getPerspective().isFirstPerson() || c.player.isSpectator()) return false;
        var m=g.getMatrices();
        m.pushMatrix();
        m.translate(g.getScaledWindowWidth()/2f,g.getScaledWindowHeight()/2f);
        // Half pixels, for thinner lines.
        m.scale(.5f,.5f);
        // Opens while the weapon recovers and closes when it is ready again.
        float ready=c.player.getAttackCooldownProgress(c.getRenderTickCounter().getTickProgress(false));
        int len=s.crossSize*2, gap=s.crossGap*2+(s.crossMoves && !Motion.reduced ? Math.round((1-ready)*8) : 0);
        int color=s.rainbow ? Flair.color(s,now(),0) : s.crossColor;
        cross(g,s.crossStyle,len,gap,1,0xa0000000);
        cross(g,s.crossStyle,len,gap,0,color);
        m.popMatrix();
        return true;
    }
    private static void cross(DrawContext g,int style,int len,int gap,int edge,int color) {
        switch (style) {
            case 0 -> {
                g.fill(-gap-len-edge,-1-edge,-gap+edge,1+edge,color);
                g.fill(gap-edge,-1-edge,gap+len+edge,1+edge,color);
                g.fill(-1-edge,-gap-len-edge,1+edge,-gap+edge,color);
                g.fill(-1-edge,gap-edge,1+edge,gap+len+edge,color);
            }
            case 1 -> { int r=Math.max(1,len/4); g.fill(-r-edge,-r-edge,r+edge,r+edge,color); }
            case 2 -> {
                int r=Math.max(4,len/2+gap);
                for (int i=0;i<CIRCLE;i+=r<10 ? 2 : 1) { int x=Math.round(COS[i]*r), y=Math.round(SIN[i]*r); g.fill(x-1-edge,y-1-edge,x+1+edge,y+1+edge,color); }
                g.fill(-1-edge,-1-edge,1+edge,1+edge,color);
            }
            default -> {
                int r=gap+len, l=Math.max(3,len);
                for (int sx=-1;sx<=1;sx+=2) for (int sy=-1;sy<=1;sy+=2) {
                    int x=sx*r, y=sy*r;
                    g.fill(Math.min(x,x-sx*l)-edge,y-1-edge,Math.max(x,x-sx*l)+edge,y+1+edge,color);
                    g.fill(x-1-edge,Math.min(y,y-sy*l)-edge,x+1+edge,Math.max(y,y-sy*l)+edge,color);
                }
                g.fill(-1-edge,-1-edge,1+edge,1+edge,color);
            }
        }
    }

    // ------------------------------------------------------------------ zoom

    private static float zoom;
    private static long zoomAt;
    /** The field of view while the zoom key is held, eased in and out. */
    static float fov(float normal) {
        long now=System.nanoTime();
        float dt=Math.clamp((now-zoomAt)/1e9f,0f,.1f);
        zoomAt=now;
        var c=MinecraftClient.getInstance();
        boolean held=settings.zoom && !FieldTools.sessionStopped && c.currentScreen==null && Shortcuts.held(Shortcuts.ZOOM);
        if (Motion.reduced) zoom=held ? 1 : 0;
        else zoom+=((held ? 1 : 0)-zoom)*(1-(float)Math.exp(-dt*14));
        if (zoom<.002f) { zoom=0; if (!held) wheel=1; }
        return normal/magnify();
    }
    /** The wheel zooms further in or out for as long as the key is held. */
    private static float wheel=1;
    static float level(int chosen,float wheel) { return Math.clamp(chosen*wheel,1.5f,30f); }
    static boolean wheel(double amount) {
        if (zoom<=0 || !settings.zoom || !Shortcuts.held(Shortcuts.ZOOM)) return false;
        wheel=Math.clamp(wheel*(amount>0 ? 1.15f : 1/1.15f),.15f,15f);
        return true;
    }
    private static float magnify() { return zoom<=0 ? 1 : 1+(level(settings.zoomLevel,wheel)-1)*zoom; }
    /** Mouse movement while zoomed in, so aiming stays as fine as the view. */
    static double steady() { return 1/magnify(); }
}
