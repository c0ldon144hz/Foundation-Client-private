package dev.foundation.game;

import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.vertex.VertexFormat;
import java.util.*;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.*;
import net.minecraft.client.render.model.BakedQuad;
import net.minecraft.client.texture.SpriteAtlasTexture;
import net.minecraft.client.util.BufferAllocator;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.*;
import net.minecraft.util.math.random.Random;
import net.minecraft.world.EmptyBlockView;
import static dev.foundation.game.FieldTools.*;

/**
 * Everything drawn in the 3D world: ghost blocks for AutoBuild and finder results (or highlighted / outlined boxes,
 * per the Box style setting), tracers that stay visible through walls and behind you, light beams over results,
 * a sonar ring on each finder sweep, placement bursts, and the walking route.
 */
final class WorldFx {
    static RenderLayer lines, xrayLines, fill, shine, xrayFill, glow, ghostBlock, xrayBlock;
    static VertexConsumerProvider.Immediate buffers;
    private static final Map<BlockState,List<BakedQuad>> QUADS=new IdentityHashMap<>();
    private static Object models;
    private static long quadsAt;
    private record Burst(BlockPos pos,int color,double start) {}
    private static final ArrayDeque<Burst> BURSTS=new ArrayDeque<>();
    private static double sonarAt=-99;
    private static int lastSweeps=-1;
    private static final int LIGHT=LightmapTextureManager.MAX_LIGHT_COORDINATE, VIOLET=0xffa57dff, AMBER=0xffffc07a;

    private static Identifier id(String path) { return Identifier.of("foundation_game",path); }
    private static void init() {
        if (buffers!=null) return;
        var linePipe=RenderPipeline.builder(Live.lines()).withLocation(id("pipeline/xray_lines"))
            .withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST).withDepthWrite(false).build();
        var fillPipe=fillPipeline("pipeline/ghost_fill",BlendFunction.TRANSLUCENT,false);
        var xrayFillPipe=fillPipeline("pipeline/xray_fill",BlendFunction.TRANSLUCENT,true);
        var glowPipe=fillPipeline("pipeline/glow",BlendFunction.LIGHTNING,true);
        var shinePipe=fillPipeline("pipeline/shine",BlendFunction.LIGHTNING,false);
        var blockPipe=blockPipeline("pipeline/ghost_block",false);
        var xrayBlockPipe=blockPipeline("pipeline/xray_block",true);
        lines=RenderLayers.lines();
        xrayLines=Live.layer("foundation_xray_lines",
            RenderSetup.builder(linePipe).layeringTransform(LayeringTransform.VIEW_OFFSET_Z_LAYERING).build());
        fill=Live.layer("foundation_fill",RenderSetup.builder(fillPipe).translucent().build());
        xrayFill=Live.layer("foundation_xray_fill",RenderSetup.builder(xrayFillPipe).translucent().build());
        glow=Live.layer("foundation_glow",RenderSetup.builder(glowPipe).translucent().build());
        // Added light like the glow, but hidden behind terrain: what the effects in Fx are made of.
        shine=Live.layer("foundation_shine",RenderSetup.builder(shinePipe).translucent().build());
        ghostBlock=blockLayer("foundation_ghost_block",blockPipe);
        xrayBlock=blockLayer("foundation_xray_block",xrayBlockPipe);
        // Draw order: depth-tested translucency first, then everything that shows through walls on top.
        var map=new LinkedHashMap<RenderLayer,BufferAllocator>();
        for (var layer:List.of(ghostBlock,fill,shine,lines,xrayBlock,xrayFill,glow,xrayLines))
            map.put(layer,new BufferAllocator(Math.max(1<<16,layer.getExpectedBufferSize())));
        buffers=VertexConsumerProvider.immediate(map,new BufferAllocator(1<<16));
    }
    private static RenderPipeline fillPipeline(String name,BlendFunction blend,boolean xray) {
        var b=RenderPipeline.builder(Live.positionColor()).withLocation(id(name))
            .withVertexFormat(VertexFormats.POSITION_COLOR,VertexFormat.DrawMode.QUADS)
            .withBlend(blend).withCull(false).withDepthWrite(false);
        if (xray) b.withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST);
        return b.build();
    }
    private static RenderPipeline blockPipeline(String name,boolean xray) {
        var b=RenderPipeline.builder(Live.transforms()).withLocation(id(name))
            .withVertexShader("core/rendertype_translucent_moving_block").withFragmentShader("core/rendertype_translucent_moving_block")
            .withSampler("Sampler0").withSampler("Sampler2").withBlend(BlendFunction.TRANSLUCENT)
            .withVertexFormat(VertexFormats.POSITION_COLOR_TEXTURE_LIGHT_NORMAL,VertexFormat.DrawMode.QUADS)
            .withDepthWrite(false);
        if (xray) b.withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST);
        return b.build();
    }
    private static RenderLayer blockLayer(String name,RenderPipeline pipe) {
        return Live.layer(name,RenderSetup.builder(pipe).useLightmap()
            .texture("Sampler0",SpriteAtlasTexture.BLOCK_ATLAS_TEXTURE,RenderLayers.BLOCK_SAMPLER).translucent().build());
    }

    static void burst(BlockPos pos,BlockState state) {
        int rgb=state.getMapColor(EmptyBlockView.INSTANCE,BlockPos.ORIGIN).color;
        int color=0xff000000|Ui.mix(0xff000000|rgb,VIOLET,.45f);
        BURSTS.addLast(new Burst(pos,color,now()));
        while (BURSTS.size()>64) BURSTS.removeFirst();
    }
    private static double now() { return System.nanoTime()/1e9; }

    /** World render callback, once per frame. */
    static void render(WorldRenderContext context) {
        builder.rotator.frame();
        var c=MinecraftClient.getInstance();
        if (c.world==null || c.player==null) return;
        init();
        long began=System.nanoTime();
        var s=settings;
        var camera=c.gameRenderer.getCamera();
        var cam=camera.getCameraPos();
        var m=context.matrices();
        double t=now();
        float strength=s.ghostOpacity/100f;
        Fx.begin(c,camera,m,t);
        var feet=c.player.getBlockPos();

        // AutoBuild: blocks still to place, the next block, and the walking route.
        if (Overlay.preview && builder.plan()!=null && builder.phase()!=AutoBuild.Phase.COMPLETE) {
            for (var cell:builder.ghost(feet,40,1200)) {
                var at=cell.pos();
                if (!Fx.seen(at.getX()+.5,at.getY()+.5,at.getZ()+.5,1)) continue;
                // A slow wave travels up the build so the ghosts feel alive.
                float wave=.82f+.18f*(float)Math.sin(t*2.6-cell.pos().getY()*.55);
                mark(c,m,cam,cell.pos(),cell.state(),0xffb9a3ff,strength*wave,false);
            }
            var focus=builder.focus();
            if (focus!=null) {
                float pulse=.6f+.4f*(float)Math.sin(t*6);
                box(m,cam,new Box(focus).expand(.02),Ui.alpha(AMBER,(int)(255*pulse)),2.5f,xrayLines);
            }
            var route=builder.route();
            for (int i=0;i+1<route.size();i++) {
                var a=route.get(i); var b=route.get(i+1);
                float fade=1-(float)i/Math.max(1,route.size());
                line(m,cam,a.getX()+.5,a.getY()+.06,a.getZ()+.5,b.getX()+.5,b.getY()+.06,b.getZ()+.5,
                    Ui.alpha(VIOLET,(int)(200*fade)),Ui.alpha(VIOLET,(int)(200*fade)),2f,lines);
            }
        }

        if (s.blockEsp) for (var mark:esp.marks) {
            var pos=mark.pos();
            if (pos.getSquaredDistance(feet)>s.espRange*s.espRange) continue;
            if (s.espTracers) tracer(m,cam,camera,pos,mark.color());
            if (!Fx.seen(pos.getX()+.5,pos.getY()+.5,pos.getZ()+.5,.9)) continue;
            // Blocks side by side are drawn as one shape: only its outer edges and sides.
            if (s.espFill) sides(m,cam,pos,mark.faces(),Ui.alpha(mark.color(),44));
            edges(m,cam,pos,mark.edges(),mark.color());
        }
        if (s.storageEsp) for (var mark:storageEsp.marks) {
            var at=mark.box().getCenter();
            if (s.storageTracers) tracer(m,cam,camera,at,mark.type().color);
            if (!Fx.seen(at.x,at.y,at.z,1)) continue;
            if (s.storageFill) cube(m,cam,mark.box(),Ui.alpha(mark.type().color,40),xrayFill);
            box(m,cam,mark.box(),mark.type().color,1.8f,xrayLines);
        }
        if (s.spawnerEsp) for (var mark:spawnerEsp.marks) {
            var at=Vec3d.ofCenter(mark.pos());
            if (s.spawnerTracers) tracer(m,cam,camera,at,s.spawnerColor);
            if (!Fx.seen(at.x,at.y,at.z,1.5)) continue;
            cube(m,cam,new Box(mark.pos()),Ui.alpha(s.spawnerColor,60),xrayFill);
            box(m,cam,new Box(mark.pos()).expand(.02),s.spawnerColor,2.5f,xrayLines);
        }
        if (s.playerDetector) players(c,m,cam,camera,t,s);
        // Far signals: a pillar where lightning struck; otherwise a line from where you stood, toward what was heard.
        if (s.playerDetector) for (var mark:signals.marks) {
            if (mark.pos!=null) {
                double d=Math.hypot(mark.pos.x-cam.x,mark.pos.z-cam.z);
                pillar(m,cam,BlockPos.ofFloored(mark.pos),AMBER,t,d,c.gameRenderer.getFarPlaneDistance()*.6);
                continue;
            }
            double r=Math.toRadians(mark.yaw), x=mark.from.x, y=mark.from.y+.2, z=mark.from.z;
            line(m,cam,x,y,z,x-Math.sin(r)*256,y,z+Math.cos(r)*256,Ui.alpha(AMBER,220),Ui.alpha(AMBER,30),2.5f,xrayLines);
        }
        if (s.vanishDetector && s.vanishBoxes) vanished(c,m,cam);
        // Entity ESP: a box round each one where it is this frame, and lines to the living.
        if (s.entityEsp) {
            float delta=c.getRenderTickCounter().getTickProgress(false);
            for (var seen:EntityEsp.list(c,s)) {
                var e=seen.entity();
                var shape=e.getBoundingBox().offset(e.getLerpedPos(delta).subtract(e.getEntityPos()));
                var mid=shape.getCenter();
                int color=EntityEsp.color(s,seen.kind());
                boolean living=seen.kind()!=EntityEsp.Kind.ITEM && seen.kind()!=EntityEsp.Kind.OTHER;
                if (s.entityTracers && living) tracer(m,cam,camera,mid,color);
                if (!Fx.seen(mid.x,mid.y,mid.z,shape.getAverageSideLength()+.5)) continue;
                box(m,cam,shape,color,1.8f,xrayLines);
                if (living) cube(m,cam,shape,Ui.alpha(color,36),xrayFill);
            }
        }
        // Base ESP: every block of a cluster, a frame around the whole of it and a line to it.
        if (s.baseEsp) {
            for (var mark:baseEsp.marks) {
                var pos=mark.pos();
                if (!Fx.seen(pos.getX()+.5,pos.getY()+.5,pos.getZ()+.5,.9)) continue;
                int color=mark.storage() ? s.baseEspStorage : s.baseEspWire;
                sides(m,cam,pos,mark.faces(),Ui.alpha(color,44));
                edges(m,cam,pos,mark.edges(),color);
            }
            int shown=0;
            for (var k:baseEsp.clusters) {
                if (shown++>=48) break;
                var b=k.box();
                int color=k.storage()>=k.redstone() ? s.baseEspStorage : s.baseEspWire;
                box(m,cam,new Box(b.getMinX(),b.getMinY(),b.getMinZ(),b.getMaxX()+1,b.getMaxY()+1,b.getMaxZ()+1).expand(.3),Ui.alpha(color,190),1.5f,xrayLines);
                if (s.baseEspTracers) tracer(m,cam,camera,k.center(),color);
            }
        }
        if (s.navShow && hunt.active()) {
            var way=hunt.walker.remaining();
            for (int i=0;i+1<Math.min(way.size(),120);i++) {
                var a=way.get(i); var b=way.get(i+1);
                line(m,cam,a.pos().getX()+.5,a.y()+.08,a.pos().getZ()+.5,b.pos().getX()+.5,b.y()+.08,b.pos().getZ()+.5,Ui.alpha(AMBER,200),Ui.alpha(AMBER,200),3f,xrayLines);
            }
        }
        // Finder results: marks, tracers and beams. All of these show through terrain.
        boolean scanning=s.bases || s.crystals;
        if (scanning && s.sonar && finder.sweeps!=lastSweeps) {
            if (lastSweeps>=0 && t-sonarAt>6) sonarAt=t;
            lastSweeps=finder.sweeps;
        }
        double sonarRadius=-1;
        if (t-sonarAt<1.8) {
            double p=(t-sonarAt)/1.8;
            sonarRadius=Math.max(s.bases ? s.range : 0,s.crystals ? s.crystalRange : 0)*(1-Math.pow(1-p,3));
            float a=(float)Math.pow(1-p,1.4);
            ring(m,cam,c.player.getX(),c.player.getY()+.08,c.player.getZ(),sonarRadius,Ui.alpha(VIOLET,(int)(230*a)));
            ring(m,cam,c.player.getX(),c.player.getY()+.08,c.player.getZ(),sonarRadius*.86,Ui.alpha(VIOLET,(int)(90*a)));
        }
        for (var d:finder.visible) {
            int color=d.crystal() ? s.crystalColor : s.baseColor;
            var pos=d.pos();
            boolean pinged=sonarRadius>0 && Math.abs(Math.hypot(pos.getX()+.5-c.player.getX(),pos.getZ()+.5-c.player.getZ())-sonarRadius)<2.5;
            if (s.outlines && Fx.seen(pos.getX()+.5,pos.getY()+.5,pos.getZ()+.5,1)) mark(c,m,cam,pos,c.world.getBlockState(pos),color,Math.min(1,strength+(pinged ? .45f : .15f)),true);
            if (s.outlines && !d.crystal() && s.mode==Settings.Mode.CHUNK) {
                int x=pos.getX()&~15,z=pos.getZ()&~15;
                box(m,cam,new Box(x,pos.getY(),z,x+16,pos.getY()+1,z+16),Ui.alpha(color,175),1.5f,xrayLines);
            }
            if (d.crystal() ? s.tracers : s.baseTracers) tracer(m,cam,camera,pos,color);
            if (s.beams) beam(m,cam,pos,color,t,pinged);
        }

        // Structure Detector: an outline per structure, faint when it is only a prediction.
        if (s.structures && s.structureMarks) {
            int shown=0;
            for (var site:structures.sites) {
                if (shown++>=24) break;
                var b=site.box();
                double wx=(b.getMaxX()-b.getMinX()+1)/2.0, wy=(b.getMaxY()-b.getMinY()+1)/2.0, wz=(b.getMaxZ()-b.getMinZ()+1)/2.0;
                if (!Fx.seen(b.getMinX()+wx,b.getMinY()+wy,b.getMinZ()+wz,Math.sqrt(wx*wx+wy*wy+wz*wz))) continue;
                int a=switch (site.status()) { case EXACT, SEEN -> 220; case LIKELY -> 150; case POSSIBLE -> 70; };
                box(m,cam,new Box(b.getMinX(),b.getMinY(),b.getMinZ(),b.getMaxX()+1,b.getMaxY()+1,b.getMaxZ()+1),
                    Ui.alpha(s.structureColor,a),site.status()==StructureDetector.Status.POSSIBLE ? 1.5f : 2.5f,xrayLines);
            }
        }

        // Auto Dig: the chosen area, its corners, and the block being worked on.
        if (s.digShow && digger.phase()!=AutoDig.Phase.DONE) {
            var area=AutoDig.area(s);
            if (area!=null) box(m,cam,area.expand(.01),Ui.alpha(Ui.ACCENT_HI,digger.running() ? 130 : 220),2f,xrayLines);
            if (s.digASet) box(m,cam,new Box(new BlockPos(s.digAX,s.digAY,s.digAZ)).expand(.02),Ui.alpha(AMBER,230),2.5f,xrayLines);
            if (s.digBSet) box(m,cam,new Box(new BlockPos(s.digBX,s.digBY,s.digBZ)).expand(.02),Ui.alpha(Ui.GOOD,230),2.5f,xrayLines);
            if (digger.focus()!=null) box(m,cam,new Box(digger.focus()).expand(.01),Ui.alpha(AMBER,255),2.5f,xrayLines);
        }
        // Path Finder: the way ahead, with the places where it will bridge or pillar in amber.
        if (s.navShow && navigator.active()) {
            var way=navigator.remaining();
            for (int i=0;i+1<Math.min(way.size(),240);i++) {
                var a=way.get(i); var b=way.get(i+1);
                if (!Fx.seen(a.pos().getX()+.5,a.y(),a.pos().getZ()+.5,2.5)) continue;
                boolean places=b.kind().places();
                boolean digs=b.kind()==RouteSearch.Kind.MINE || b.kind()==RouteSearch.Kind.DIG;
                int color=Ui.alpha(places || digs ? AMBER : Ui.ACCENT_HI,(int)(235-150f*i/240));
                line(m,cam,a.pos().getX()+.5,a.y()+.08,a.pos().getZ()+.5,b.pos().getX()+.5,b.y()+.08,b.pos().getZ()+.5,color,color,3f,xrayLines);
                if (places) box(m,cam,new Box(b.pos().down()).expand(.002),Ui.alpha(AMBER,150),2f,xrayLines);
            }
        }

        if (s.waypoints) {
            double far=c.gameRenderer.getFarPlaneDistance()*.6;
            for (var p:waypoints.drawn(feet,Waypoints.dimension(c),s)) {
                double d=Math.hypot(p.x+.5-cam.x,p.z+.5-cam.z);
                if (s.wayBeams) pillar(m,cam,p.pos(),p.color,t,d,far);
                if (d<96) box(m,cam,new Box(p.pos()).expand(.01),Ui.alpha(p.color,190),2f,xrayLines);
            }
        }
        Flair.render(c,m,cam,t);
        Fx.render(c,m,cam,t);

        // Placement bursts.
        for (var it=BURSTS.iterator();it.hasNext();) {
            var b=it.next();
            double p=(t-b.start())/.5;
            if (p>=1) { it.remove(); continue; }
            float a=(float)(1-p);
            double grow=.02+.32*(1-Math.pow(1-p,3));
            box(m,cam,new Box(b.pos()).expand(grow),Ui.alpha(b.color(),(int)(255*a)),2f,xrayLines);
            cube(m,cam,new Box(b.pos()).expand(grow*.5),Ui.alpha(b.color(),(int)(120*a*a)),glow);
        }
        buffers.draw();
        Fx.took(System.nanoTime()-began);
    }

    /** Player Detector: a column from the bottom of the world to well above you, a box where the height is known, and a line. */
    private static void players(MinecraftClient c,MatrixStack m,Vec3d cam,Camera camera,double t,Settings s) {
        double far=c.gameRenderer.getFarPlaneDistance()*.6;
        for (var track:detector.list) {
            int color=track.live() ? s.detectorColor : Ui.alpha(s.detectorColor,120);
            if (track.pos==null) {
                double r=Math.toRadians(track.yaw);
                if (s.detectorTracers) tracer(m,cam,camera,cam.add(-Math.sin(r)*64,0,Math.cos(r)*64),color);
                continue;
            }
            var at=track.pos;
            double d=Math.hypot(at.x-cam.x,at.z-cam.z), k=d>far ? far/d : 1;
            if (s.detectorBeams) {
                // Drawn nearer and thinner when it stands past what the game renders, so it looks the same.
                double x=(at.x-cam.x)*k, z=(at.z-cam.z)*k, low=((track.height ? at.y : c.world.getBottomY())-cam.y)*k,
                    high=(Math.max(c.world.getTopYInclusive(),cam.y+60)-cam.y)*k, w=Math.max(.25,d*.004)*k;
                var column=new Box(cam.x+x-w,cam.y+low,cam.z+z-w,cam.x+x+w,cam.y+high,cam.z+z+w);
                cube(m,cam,column,Ui.alpha(color,track.live() ? 95 : 45),xrayFill);
                box(m,cam,column,Ui.alpha(color,track.live() ? 230 : 110),2f,xrayLines);
            }
            if (track.height && d<=far) {
                var body=new Box(at.x-.4,at.y,at.z-.4,at.x+.4,at.y+1.9,at.z+.4);
                cube(m,cam,body,Ui.alpha(color,110),xrayFill);
                box(m,cam,body,color,3f,xrayLines);
            }
            if (s.detectorTracers) {
                var to=new Vec3d(cam.x+(at.x-cam.x)*k,track.height ? cam.y+(at.y+1-cam.y)*k : cam.y,cam.z+(at.z-cam.z)*k);
                tracer(m,cam,camera,to,color);
            }
        }
    }
    /** Vanish Detector: a box round each one while your game has them, and a fainter one where they were last. */
    private static void vanished(MinecraftClient c,MatrixStack m,Vec3d cam) {
        float delta=c.getRenderTickCounter().getTickProgress(false);
        for (var found:vanish.list) {
            var seen=c.world.getPlayerByUuid(found.id());
            var at=seen!=null ? seen.getLerpedPos(delta) : vanish.last(found.id());
            if (at==null) continue;
            var body=new Box(at.x-.4,at.y,at.z-.4,at.x+.4,at.y+1.9,at.z+.4);
            cube(m,cam,body,Ui.alpha(0xffffb02e,seen!=null ? 90 : 30),xrayFill);
            box(m,cam,body,Ui.alpha(0xffffb02e,seen!=null ? 255 : 150),3f,xrayLines);
        }
    }
    /** Mark a block in the configured style. {@code xray} marks show through terrain. */
    private static void mark(MinecraftClient c,MatrixStack m,Vec3d cam,BlockPos pos,BlockState state,int color,float strength,boolean xray) {
        var shape=state.getOutlineShape(EmptyBlockView.INSTANCE,BlockPos.ORIGIN);
        var bounds=(shape.isEmpty() ? new Box(0,0,0,1,1,1) : shape.getBoundingBox()).offset(pos);
        int edge=Ui.alpha(color,(int)Math.min(255,140+170*strength));
        switch (settings.boxStyle) {
            case GHOST -> {
                if (!model(c,m,cam,pos,state,color,strength,xray ? xrayBlock : ghostBlock))
                    cube(m,cam,bounds,Ui.alpha(color,(int)(200*strength)),xray ? xrayFill : fill);
                box(m,cam,bounds.expand(.002),Ui.alpha(color,(int)(90*strength+30)),1.5f,xray ? xrayLines : lines);
            }
            case HIGHLIGHT -> {
                cube(m,cam,bounds.expand(.003),Ui.alpha(color,(int)(150*strength)),xray ? xrayFill : fill);
                box(m,cam,bounds.expand(.004),edge,2.5f,xray ? xrayLines : lines);
            }
            case OUTLINE -> box(m,cam,bounds.expand(.002),edge,2f,xray ? xrayLines : lines);
        }
    }
    /** Draw the block's real model, see-through and tinted. False when the block has no model (fluids, air). */
    private static boolean model(MinecraftClient c,MatrixStack m,Vec3d cam,BlockPos pos,BlockState state,int tint,float alpha,RenderLayer layer) {
        var quads=quads(c,state);
        if (quads.isEmpty()) return false;
        var buffer=buffers.getBuffer(layer);
        m.push();
        m.translate(pos.getX()-cam.x,pos.getY()-cam.y,pos.getZ()-cam.z);
        var entry=m.peek();
        float tr=((tint>>16)&255)/255f, tg=((tint>>8)&255)/255f, tb=(tint&255)/255f;
        for (var quad:quads) {
            float r=1, g=1, b=1;
            if (quad.hasTint()) {
                int col=c.getBlockColors().getColor(state,c.world,pos,quad.tintIndex());
                if (col!=-1) { r=((col>>16)&255)/255f; g=((col>>8)&255)/255f; b=(col&255)/255f; }
            }
            float shade=switch (quad.face()) { case UP -> 1f; case DOWN -> .55f; case NORTH, SOUTH -> .82f; default -> .68f; };
            // Lean the color a little toward the accent so ghosts read as "not real yet".
            r=shade*(r*.75f+tr*.25f); g=shade*(g*.75f+tg*.25f); b=shade*(b*.75f+tb*.25f);
            buffer.quad(entry,quad,r,g,b,Math.clamp(alpha,0,1),LIGHT,OverlayTexture.DEFAULT_UV);
        }
        m.pop();
        return true;
    }
    private static List<BakedQuad> quads(MinecraftClient c,BlockState state) {
        var manager=c.getBlockRenderManager();
        long now=System.nanoTime();
        // Resource reloads replace models; drop the cache then, and every half minute just in case.
        if (manager.getModels()!=models || now-quadsAt>30_000_000_000L) { QUADS.clear(); models=manager.getModels(); quadsAt=now; }
        return QUADS.computeIfAbsent(state,st->{
            if (st.isAir() || st.isOf(Blocks.WATER) || st.isOf(Blocks.LAVA)) return List.of();
            var out=new ArrayList<BakedQuad>();
            for (var part:manager.getModel(st).getParts(Random.create(42L))) {
                for (var dir:Direction.values()) out.addAll(part.getQuads(dir));
                out.addAll(part.getQuads(null));
            }
            return out;
        });
    }
    /** Dotted-free tracer from just in front of the camera to the block, fading in toward the target. */
    private static void tracer(MatrixStack m,Vec3d cam,Camera camera,BlockPos pos,int color) { tracer(m,cam,camera,Vec3d.ofCenter(pos),color); }
    private static void tracer(MatrixStack m,Vec3d cam,Camera camera,Vec3d to,int color) {
        var forward=Vec3d.fromPolar(camera.getPitch(),camera.getYaw()).multiply(1.5);
        line(m,cam,cam.x+forward.x,cam.y+forward.y,cam.z+forward.z,to.x,to.y,to.z,Ui.alpha(color,70),Ui.alpha(color,255),2.5f,xrayLines);
    }
    /** A slowly turning column of additive light rising from a result. */
    private static void beam(MatrixStack m,Vec3d cam,BlockPos pos,int color,double t,boolean pinged) {
        var buffer=buffers.getBuffer(glow);
        var e=m.peek();
        double x=pos.getX()+.5-cam.x, z=pos.getZ()+.5-cam.z, y0=pos.getY()+.5-cam.y, y1=y0+90;
        float boost=pinged ? 1.8f : 1f;
        for (int layer=0;layer<2;layer++) {
            double w=layer==0 ? .09 : .38;
            int a=(int)Math.min(255,(layer==0 ? 150 : 46)*boost);
            int bottom=Ui.alpha(color,a), top=Ui.alpha(color,0);
            double spin=t*(layer==0 ? .7 : -.4);
            for (int k=0;k<4;k++) {
                double a0=spin+k*Math.PI/2, a1=a0+Math.PI/2;
                float x0=(float)(x+Math.cos(a0)*w), z0=(float)(z+Math.sin(a0)*w), x1=(float)(x+Math.cos(a1)*w), z1=(float)(z+Math.sin(a1)*w);
                buffer.vertex(e,x0,(float)y0,z0).color(bottom);
                buffer.vertex(e,x1,(float)y0,z1).color(bottom);
                buffer.vertex(e,x1,(float)y1,z1).color(top);
                buffer.vertex(e,x0,(float)y1,z0).color(top);
            }
        }
    }
    /**
     * Waypoint beam. Beyond the edge of what the game draws it is pulled in along the line of sight and shrunk to
     * match, so it looks the same as if it stood out there. It also never gets thinner than a hair.
     */
    private static void pillar(MatrixStack m,Vec3d cam,BlockPos pos,int color,double t,double d,double far) {
        // Plain translucency keeps its color against a bright sky, where added light just turns white.
        var buffer=buffers.getBuffer(xrayFill);
        var e=m.peek();
        double k=d>far ? far/d : 1;
        double x=(pos.getX()+.5-cam.x)*k, z=(pos.getZ()+.5-cam.z)*k, y0=(pos.getY()-cam.y)*k, y1=y0+Math.max(96,d*.7)*k;
        // Standing in it, it would cover the whole view.
        float near=(float)Math.clamp((d-1.2)/5,0,1);
        if (near<=0) return;
        for (int layer=0;layer<2;layer++) {
            double w=(layer==0 ? Math.max(.1,d*.0012) : Math.max(.34,d*.0042))*k;
            int bottom=Ui.alpha(color,(int)((layer==0 ? 225 : 95)*near)), top=Ui.alpha(color,0);
            double spin=t*(layer==0 ? .5 : -.3);
            for (int q=0;q<4;q++) {
                double a0=spin+q*Math.PI/2, a1=a0+Math.PI/2;
                float x0=(float)(x+Math.cos(a0)*w), z0=(float)(z+Math.sin(a0)*w), x1=(float)(x+Math.cos(a1)*w), z1=(float)(z+Math.sin(a1)*w);
                buffer.vertex(e,x0,(float)y0,z0).color(bottom);
                buffer.vertex(e,x1,(float)y0,z1).color(bottom);
                buffer.vertex(e,x1,(float)y1,z1).color(top);
                buffer.vertex(e,x0,(float)y1,z0).color(top);
            }
        }
    }
    private static void ring(MatrixStack m,Vec3d cam,double cx,double y,double cz,double radius,int color) {
        int segments=Math.clamp((int)(radius*3),24,160);
        for (int i=0;i<segments;i++) {
            double a0=2*Math.PI*i/segments, a1=2*Math.PI*(i+1)/segments;
            line(m,cam,cx+Math.cos(a0)*radius,y,cz+Math.sin(a0)*radius,cx+Math.cos(a1)*radius,y,cz+Math.sin(a1)*radius,color,color,2f,xrayLines);
        }
    }
    static void box(MatrixStack m,Vec3d cam,Box b,int color,float width,RenderLayer layer) {
        var buffer=buffers.getBuffer(layer);
        var e=m.peek();
        float x0=(float)(b.minX-cam.x), y0=(float)(b.minY-cam.y), z0=(float)(b.minZ-cam.z);
        float x1=(float)(b.maxX-cam.x), y1=(float)(b.maxY-cam.y), z1=(float)(b.maxZ-cam.z);
        for (int i=0;i<12;i++) edge(buffer,e,i,x0,y0,z0,x1,y1,z1,color,width);
    }
    /** One of a box's twelve edges: four along x, then y, then z. {@link BlockEsp} numbers them the same way. */
    private static void edge(VertexConsumer buffer,MatrixStack.Entry e,int i,float x0,float y0,float z0,float x1,float y1,float z1,int color,float width) {
        boolean a=(i&2)!=0, b=(i&1)!=0;
        switch (i>>2) {
            case 0 -> { float y=a ? y1 : y0, z=b ? z1 : z0; segment(buffer,e,x0,y,z,x1,y,z,1,0,0,color,width); }
            case 1 -> { float x=a ? x1 : x0, z=b ? z1 : z0; segment(buffer,e,x,y0,z,x,y1,z,0,1,0,color,width); }
            default -> { float x=a ? x1 : x0, y=b ? y1 : y0; segment(buffer,e,x,y,z0,x,y,z1,0,0,1,color,width); }
        }
    }
    private static void segment(VertexConsumer buffer,MatrixStack.Entry e,float ax,float ay,float az,float bx,float by,float bz,float nx,float ny,float nz,int color,float width) {
        buffer.vertex(e,ax,ay,az).color(color).normal(e,nx,ny,nz).lineWidth(width);
        buffer.vertex(e,bx,by,bz).color(color).normal(e,nx,ny,nz).lineWidth(width);
    }
    private static void edges(MatrixStack m,Vec3d cam,BlockPos p,int mask,int color) {
        if (mask==0) return;
        var buffer=buffers.getBuffer(xrayLines);
        var e=m.peek();
        float x=(float)(p.getX()-cam.x), y=(float)(p.getY()-cam.y), z=(float)(p.getZ()-cam.z), o=.003f;
        for (int i=0;i<12;i++) if ((mask>>i&1)!=0) edge(buffer,e,i,x-o,y-o,z-o,x+1+o,y+1+o,z+1+o,color,1.8f);
    }
    private static void sides(MatrixStack m,Vec3d cam,BlockPos p,int mask,int color) {
        if (mask==0) return;
        var buffer=buffers.getBuffer(xrayFill);
        var e=m.peek();
        float x=(float)(p.getX()-cam.x), y=(float)(p.getY()-cam.y), z=(float)(p.getZ()-cam.z);
        for (int i=0;i<6;i++) if ((mask>>i&1)!=0) side(buffer,e,i,x,y,z,x+1,y+1,z+1,color);
    }
    static void line(MatrixStack m,Vec3d cam,double x1,double y1,double z1,double x2,double y2,double z2,int c1,int c2,float width,RenderLayer layer) {
        var buffer=buffers.getBuffer(layer);
        var e=m.peek();
        float ax=(float)(x1-cam.x), ay=(float)(y1-cam.y), az=(float)(z1-cam.z);
        float bx=(float)(x2-cam.x), by=(float)(y2-cam.y), bz=(float)(z2-cam.z);
        float nx=bx-ax, ny=by-ay, nz=bz-az, len=(float)Math.sqrt(nx*nx+ny*ny+nz*nz);
        if (len<1e-5f) return;
        nx/=len; ny/=len; nz/=len;
        buffer.vertex(e,ax,ay,az).color(c1).normal(e,nx,ny,nz).lineWidth(width);
        buffer.vertex(e,bx,by,bz).color(c2).normal(e,nx,ny,nz).lineWidth(width);
    }
    static void cube(MatrixStack m,Vec3d cam,Box b,int color,RenderLayer layer) {
        var buffer=buffers.getBuffer(layer);
        var e=m.peek();
        float x0=(float)(b.minX-cam.x), y0=(float)(b.minY-cam.y), z0=(float)(b.minZ-cam.z);
        float x1=(float)(b.maxX-cam.x), y1=(float)(b.maxY-cam.y), z1=(float)(b.maxZ-cam.z);
        for (int i=0;i<6;i++) side(buffer,e,i,x0,y0,z0,x1,y1,z1,color);
    }
    /** One side of a box: west, east, bottom, top, north, south. */
    private static void side(VertexConsumer b,MatrixStack.Entry e,int i,float x0,float y0,float z0,float x1,float y1,float z1,int color) {
        switch (i) {
            case 0, 1 -> { float x=i==0 ? x0 : x1; b.vertex(e,x,y0,z0).color(color); b.vertex(e,x,y0,z1).color(color); b.vertex(e,x,y1,z1).color(color); b.vertex(e,x,y1,z0).color(color); }
            case 2, 3 -> { float y=i==2 ? y0 : y1; b.vertex(e,x0,y,z0).color(color); b.vertex(e,x1,y,z0).color(color); b.vertex(e,x1,y,z1).color(color); b.vertex(e,x0,y,z1).color(color); }
            default -> { float z=i==4 ? z0 : z1; b.vertex(e,x0,y0,z).color(color); b.vertex(e,x0,y1,z).color(color); b.vertex(e,x1,y1,z).color(color); b.vertex(e,x1,y0,z).color(color); }
        }
    }
}
