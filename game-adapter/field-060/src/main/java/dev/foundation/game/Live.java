package dev.foundation.game;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.nio.file.Path;
import java.security.ProtectionDomain;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import dev.foundation.game.mixin.BlockItemAccess;
import dev.foundation.game.mixin.LayerFactory;
import dev.foundation.game.mixin.PipelineSnippets;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.client.option.GameOptions;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.render.*;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemPlacementContext;
import net.minecraft.network.packet.s2c.play.PlaySoundS2CPacket;
import net.minecraft.resource.*;
import net.minecraft.resource.featuretoggle.FeatureSet;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;

/**
 * Loads Foundation into a game that is already running. Mixins only apply while classes load, so here the same small
 * calls are added to the loaded classes instead. Names such as method_1590 are Minecraft's stable Fabric names, which is
 * what a normal (not development) game uses. The PvP tools are left out: they need a start with the mod installed.
 */
public final class Live {
    private Live() {}
    /** True once Foundation was loaded this way. */
    static boolean on;
    private static volatile boolean ready;

    // ------------------------------------------------------------------ start

    /** Called by the desktop agent, off the game thread. Either everything is in place afterwards, or nothing is hooked. */
    public static void start(Path jar,Instrumentation tools) throws Exception {
        if (on) return;
        var c=loaded();
        var hooks=new Hooks();
        try { hooks.add(tools); }
        catch (Throwable ex) { hooks.remove(tools); throw ex; }
        var done=new CompletableFuture<Void>();
        c.execute(()->{
            try {
                on=true;
                new FieldTools().onInitializeClient();
                pack(c,jar);
                ready=true;
                c.reloadResources();
                done.complete(null);
            } catch (Throwable ex) { done.completeExceptionally(ex); }
        });
        try { done.get(12,TimeUnit.SECONDS); }
        catch (Exception ex) {
            if (!ready) hooks.remove(tools);
            throw ex;
        }
        System.out.println("[Foundation] Loaded into the running game.");
    }
    private static MinecraftClient loaded() throws InterruptedException {
        for (int i=0;i<150;i++) {
            var c=MinecraftClient.getInstance();
            if (c!=null && c.isFinishedLoading() && c.getOverlay()==null) return c;
            Thread.sleep(100);
        }
        throw new IllegalStateException("Minecraft is still loading. Try again in a moment.");
    }

    // ------------------------------------------------------------------ what mods normally register at start

    /** Adds a key after the options were read, so it works and shows up in Controls. */
    static KeyBinding key(KeyBinding binding) {
        try {
            var field=GameOptions.class.getDeclaredField("field_1839");
            field.setAccessible(true);
            var options=MinecraftClient.getInstance().options;
            var keys=(KeyBinding[])field.get(options);
            keys=Arrays.copyOf(keys,keys.length+1);
            keys[keys.length-1]=binding;
            field.set(options,keys);
            KeyBinding.updateKeysByCode();
            return binding;
        } catch (ReflectiveOperationException ex) { throw new IllegalStateException("Could not add a key",ex); }
    }
    /** Foundation's fonts and artwork, as a fixed resource pack read from its own JAR. */
    private static void pack(MinecraftClient c,Path jar) throws IllegalAccessException {
        var info=new ResourcePackInfo("foundation_live",Text.literal("Foundation Client 1.0"),ResourcePackSource.BUILTIN,Optional.empty());
        var about=new ResourcePackProfile.Metadata(Text.literal("Foundation fonts and artwork"),ResourcePackCompatibility.COMPATIBLE,FeatureSet.empty(),List.of());
        var profile=new ResourcePackProfile(info,new ZipResourcePack.ZipBackedFactory(jar),about,
            new ResourcePackPosition(true,ResourcePackProfile.InsertionPosition.BOTTOM,true));
        var manager=c.getResourcePackManager();
        for (var field:ResourcePackManager.class.getDeclaredFields()) if (field.getType()==Set.class) {
            field.setAccessible(true);
            @SuppressWarnings("unchecked") var old=(Set<ResourcePackProvider>)field.get(manager);
            var all=new LinkedHashSet<ResourcePackProvider>(old);
            all.add(add->add.accept(profile));
            field.set(manager,all);
            manager.scanPacks();
            return;
        }
        throw new IllegalStateException("Could not add Foundation's artwork");
    }

    // ------------------------------------------------------------------ private game members, with or without mixins

    static BlockState placement(BlockItem item,ItemPlacementContext context) {
        if (!on) return ((BlockItemAccess)item).foundation$placementState(context);
        return (BlockState)call(BlockItem.class,"method_7707",new Class<?>[]{ItemPlacementContext.class},item,context);
    }
    static RenderLayer layer(String name,RenderSetup setup) {
        if (!on) return LayerFactory.foundation$of(name,setup);
        return (RenderLayer)call(RenderLayer.class,"method_75940",new Class<?>[]{String.class,RenderSetup.class},null,name,setup);
    }
    static RenderPipeline.Snippet lines() { return on ? snippet("field_56859") : PipelineSnippets.foundation$lines(); }
    static RenderPipeline.Snippet positionColor() { return on ? snippet("field_56860") : PipelineSnippets.foundation$positionColor(); }
    static RenderPipeline.Snippet transforms() { return on ? snippet("field_60125") : PipelineSnippets.foundation$transforms(); }
    private static RenderPipeline.Snippet snippet(String name) {
        try {
            var field=RenderPipelines.class.getDeclaredField(name);
            field.setAccessible(true);
            return (RenderPipeline.Snippet)field.get(null);
        } catch (ReflectiveOperationException ex) { throw new IllegalStateException(name,ex); }
    }
    private static final Map<String,java.lang.reflect.Method> METHODS=new java.util.concurrent.ConcurrentHashMap<>();
    private static Object call(Class<?> owner,String name,Class<?>[] types,Object self,Object... values) {
        try {
            var method=METHODS.get(name);
            if (method==null) {
                method=owner.getDeclaredMethod(name,types);
                method.setAccessible(true);
                METHODS.put(name,method);
            }
            return method.invoke(self,values);
        } catch (ReflectiveOperationException ex) { throw new IllegalStateException(name,ex); }
    }

    // ------------------------------------------------------------------ the calls added to the game, see mixin/Hooks.java

    // Minecraft's compiled methods reuse their argument slots, so arguments are only safe to read at the start.
    // Both pairs below run on the render thread, one after the other.
    private static Camera viewed;
    private static float viewDelta;
    private static Entity viewedEntity;
    private static World viewedWorld;
    private static PlaySoundS2CPacket heard;
    public static void viewing(Camera self,World world,Entity entity,boolean external,boolean inverse,float delta) {
        viewed=ready && (FieldTools.camera.controls(entity) || FieldTools.freeLook.controls(entity)) ? self : null;
        viewedEntity=entity;
        viewedWorld=world;
        viewDelta=delta;
    }
    public static void view() {
        var self=viewed;
        viewed=null;
        if (self==null) return;
        var look=FieldTools.freeLook;
        if (look.controls(viewedEntity)) {
            var from=look.position(viewedWorld,viewDelta);
            call(Camera.class,"method_19325",new Class<?>[]{float.class,float.class},self,look.yaw(),look.pitch());
            call(Camera.class,"method_19327",new Class<?>[]{double.class,double.class,double.class},self,from.x,from.y,from.z);
            return;
        }
        var camera=FieldTools.camera;
        var point=camera.position(viewDelta);
        try {
            if (thirdPerson==null) {
                var field=Camera.class.getDeclaredField("field_18719");
                field.setAccessible(true);
                thirdPerson=field;
            }
            thirdPerson.setBoolean(self,true);
        } catch (ReflectiveOperationException ex) { throw new IllegalStateException(ex); }
        call(Camera.class,"method_19325",new Class<?>[]{float.class,float.class},self,camera.yaw(),camera.pitch());
        call(Camera.class,"method_19327",new Class<?>[]{double.class,double.class,double.class},self,point.x,point.y,point.z);
    }
    private static java.lang.reflect.Field thirdPerson;
    public static boolean look(Entity self,double dx,double dy) {
        if (!ready) return false;
        if (FieldTools.camera.controls(self)) FieldTools.camera.rotate(dx,dy);
        else if (FieldTools.freeLook.controls(self)) FieldTools.freeLook.rotate(dx,dy);
        else return false;
        return true;
    }
    /** FreeCam is flying: the hand is not drawn over the far view. */
    public static boolean flying() { return ready && FieldTools.camera.active(); }
    public static boolean mining() { return ready && FieldTools.builderMining(); }
    public static void received(ClientWorld world,BlockPos pos,BlockState state,int flags) {
        if (ready) FieldTools.update(world,pos,state);
    }
    public static void hearing(ClientPlayNetworkHandler self,PlaySoundS2CPacket packet) {
        // The first call comes from the network thread and only hands the packet over.
        if (ready && MinecraftClient.getInstance().isOnThread()) heard=packet;
    }
    public static void sound() {
        var packet=heard;
        heard=null;
        if (packet!=null) FieldTools.sound(packet.getSound().value().id(),packet.getX(),packet.getY(),packet.getZ());
    }

    private static net.minecraft.network.packet.s2c.play.EntitySpawnS2CPacket appeared;
    private static net.minecraft.network.packet.s2c.play.WorldEventS2CPacket happened;
    public static void spawning(ClientPlayNetworkHandler self,net.minecraft.network.packet.s2c.play.EntitySpawnS2CPacket packet) {
        if (ready && MinecraftClient.getInstance().isOnThread()) appeared=packet;
    }
    public static void spawned() {
        var packet=appeared;
        appeared=null;
        if (packet!=null) FieldTools.spawned(packet);
    }
    public static void happening(ClientPlayNetworkHandler self,net.minecraft.network.packet.s2c.play.WorldEventS2CPacket packet) {
        if (ready && MinecraftClient.getInstance().isOnThread()) happened=packet;
    }
    public static void happened() {
        var packet=happened;
        happened=null;
        if (packet!=null) FieldTools.worldEvent(packet);
    }

    /** A totem saved someone. The first call comes from the network thread and only hands the packet over. */
    public static void status(ClientPlayNetworkHandler self,net.minecraft.network.packet.s2c.play.EntityStatusS2CPacket packet) {
        var c=MinecraftClient.getInstance();
        if (!ready || !c.isOnThread() || c.world==null || packet.getStatus()!=net.minecraft.entity.EntityStatuses.USE_TOTEM_OF_UNDYING) return;
        var e=packet.getEntity(c.world);
        if (e!=null) FieldTools.totemSeen(e);
    }
    private static boolean wide;
    public static void measuring(GameRenderer self,Camera camera,float delta,boolean world) { wide=world; }
    public static float fov(float normal) { return ready && wide ? FieldTools.zoom(normal) : normal; }
    public static boolean wheel(net.minecraft.client.Mouse self,long window,double sideways,double amount) { return ready && FieldTools.scrolled(window,amount); }
    private static java.lang.reflect.Field[] moved;
    public static void steady(net.minecraft.client.Mouse self,double time) {
        double k=ready ? FieldTools.steady() : 1;
        if (k==1) return;
        try {
            if (moved==null) {
                var fields=new java.lang.reflect.Field[]{net.minecraft.client.Mouse.class.getDeclaredField("field_1789"),net.minecraft.client.Mouse.class.getDeclaredField("field_1787")};
                for (var field:fields) field.setAccessible(true);
                moved=fields;
            }
            for (var field:moved) field.setDouble(self,field.getDouble(self)*k);
        } catch (ReflectiveOperationException ex) { throw new IllegalStateException(ex); }
    }

    /** VALUE passes a float the method is about to return through the call. */
    private enum At { HEAD, TAIL, RETURN, VALUE }
    /** One call to one of the methods above. {@code whole} passes the game method's own object and arguments along. */
    private record Hook(Class<?> owner,String method,At at,String call,boolean cancels,boolean whole) {}
    private static final class Hooks implements ClassFileTransformer {
        private static final List<Hook> ALL=List.of(
            new Hook(Camera.class,"method_19321",At.HEAD,"viewing",false,true),
            new Hook(Camera.class,"method_19321",At.RETURN,"view",false,false),
            new Hook(Entity.class,"method_5872",At.HEAD,"look",true,true),
            new Hook(MinecraftClient.class,"method_1590",At.HEAD,"mining",true,false),
            new Hook(GameRenderer.class,"method_3172",At.HEAD,"flying",true,false),
            new Hook(GameRenderer.class,"method_3196",At.HEAD,"measuring",false,true),
            new Hook(GameRenderer.class,"method_3196",At.VALUE,"fov",false,false),
            new Hook(net.minecraft.client.Mouse.class,"method_1598",At.HEAD,"wheel",true,true),
            new Hook(net.minecraft.client.Mouse.class,"method_1606",At.HEAD,"steady",false,true),
            new Hook(ClientPlayNetworkHandler.class,"method_11148",At.HEAD,"status",false,true),
            new Hook(ClientWorld.class,"method_41928",At.HEAD,"received",false,true),
            new Hook(ClientPlayNetworkHandler.class,"method_11146",At.HEAD,"hearing",false,true),
            new Hook(ClientPlayNetworkHandler.class,"method_11146",At.TAIL,"sound",false,false),
            new Hook(ClientPlayNetworkHandler.class,"method_11112",At.HEAD,"spawning",false,true),
            new Hook(ClientPlayNetworkHandler.class,"method_11112",At.TAIL,"spawned",false,false),
            new Hook(ClientPlayNetworkHandler.class,"method_11098",At.HEAD,"happening",false,true),
            new Hook(ClientPlayNetworkHandler.class,"method_11098",At.TAIL,"happened",false,false));
        private final Set<Hook> placed=Collections.synchronizedSet(new HashSet<>());
        private volatile Throwable problem;

        private static Class<?>[] owners() { return ALL.stream().map(Hook::owner).distinct().toArray(Class<?>[]::new); }
        void add(Instrumentation tools) throws Exception {
            tools.addTransformer(this,true);
            tools.retransformClasses(owners());
            if (problem!=null || placed.size()!=ALL.size()) throw new IllegalStateException("This game's code differs from Minecraft 1.21.11",problem);
        }
        void remove(Instrumentation tools) {
            if (!tools.removeTransformer(this)) return;
            try { tools.retransformClasses(owners()); }
            catch (Throwable ex) { System.err.println("[Foundation] Could not undo every hook: "+ex); }
        }
        @Override public byte[] transform(ClassLoader loader,String name,Class<?> type,ProtectionDomain domain,byte[] bytes) {
            if (type==null) return null;
            var hooks=ALL.stream().filter(h->h.owner()==type).toList();
            if (hooks.isEmpty()) return null;
            try {
                var node=new ClassNode();
                new ClassReader(bytes).accept(node,0);
                for (var hook:hooks) for (var method:node.methods) if (method.name.equals(hook.method())) { place(node,method,hook); placed.add(hook); }
                var out=new ClassWriter(ClassWriter.COMPUTE_MAXS);
                node.accept(out);
                return out.toByteArray();
            } catch (Throwable ex) { problem=ex; return null; }
        }
        private static void place(ClassNode owner,MethodNode method,Hook hook) {
            if (hook.at()==At.HEAD) { method.instructions.insert(code(owner,method,hook)); return; }
            if (hook.at()==At.VALUE) {
                for (var step:method.instructions.toArray()) if (step.getOpcode()==Opcodes.FRETURN)
                    method.instructions.insertBefore(step,new MethodInsnNode(Opcodes.INVOKESTATIC,Type.getInternalName(Live.class),hook.call(),"(F)F",false));
                return;
            }
            var ends=new ArrayList<AbstractInsnNode>();
            for (var step:method.instructions) if (step.getOpcode()==Opcodes.RETURN) ends.add(step);
            for (var end:hook.at()==At.TAIL ? ends.subList(ends.size()-1,ends.size()) : ends)
                method.instructions.insertBefore(end,code(owner,method,hook));
        }
        private static InsnList code(ClassNode owner,MethodNode method,Hook hook) {
            var code=new InsnList();
            var types=new StringBuilder("(");
            if (hook.whole()) {
                types.append('L').append(owner.name).append(';');
                code.add(new VarInsnNode(Opcodes.ALOAD,0));
                int slot=1;
                for (var type:Type.getArgumentTypes(method.desc)) {
                    code.add(new VarInsnNode(type.getOpcode(Opcodes.ILOAD),slot));
                    slot+=type.getSize();
                    types.append(type.getDescriptor());
                }
            }
            code.add(new MethodInsnNode(Opcodes.INVOKESTATIC,Type.getInternalName(Live.class),hook.call(),types+")"+(hook.cancels() ? "Z" : "V"),false));
            if (hook.cancels()) {
                var go=new LabelNode();
                code.add(new JumpInsnNode(Opcodes.IFEQ,go));
                if (Type.getReturnType(method.desc)==Type.BOOLEAN_TYPE) { code.add(new InsnNode(Opcodes.ICONST_0)); code.add(new InsnNode(Opcodes.IRETURN)); }
                else code.add(new InsnNode(Opcodes.RETURN));
                code.add(go);
                code.add(new FrameNode(Opcodes.F_SAME,0,null,0,null));
                code.add(new InsnNode(Opcodes.NOP));
            }
            return code;
        }
    }
}
