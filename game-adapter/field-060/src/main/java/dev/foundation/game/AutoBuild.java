package dev.foundation.game;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.*;
import net.minecraft.block.*;
import net.minecraft.block.enums.BedPart;
import net.minecraft.block.enums.DoubleBlockHalf;
import net.minecraft.block.enums.SlabType;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.item.*;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.state.property.IntProperty;
import net.minecraft.state.property.Properties;
import net.minecraft.state.property.Property;
import net.minecraft.util.*;
import net.minecraft.util.hit.*;
import net.minecraft.util.math.*;
import net.minecraft.world.RaycastContext;
import static dev.foundation.game.Schematic.Cell;

/**
 * Pipelined schematic builder. Each tick it looks at every unfinished block within reach, predicts the exact state a
 * click would produce with the item's own placement logic, and sends up to {@code buildSpeed} placements without
 * waiting for the previous one. Every placement is still confirmed against the server's block update; failures are
 * retried a few times and then skipped instead of stopping the whole build.
 * All input and plan mutations are confined to the client thread.
 */
final class AutoBuild {
    enum Phase { IDLE, RUNNING, PAUSED, COMPLETE }
    private static final byte TODO=0, PENDING=1, DONE=2, SKIPPED=3, WET=4;
    private static final int TIMEOUT=40, MAX_ATTEMPTS=4, MAX_IN_FLIGHT=32, CHECK_BUDGET=6000, STUCK_TICKS=60;
    private static final List<IntProperty> COUNTS=List.of(Properties.CANDLES,Properties.PICKLES,Properties.EGGS,Properties.LAYERS);
    /** Properties the world derives from neighbours or later interactions. Placement cannot choose them. */
    private static final Set<String> DERIVED=Set.of("north","east","south","west","up","down","shape","age","stage",
        "moisture","honey_level","bites","short","extended","occupied","has_record","has_book","unstable","locked","delay",
        "mode","tilt","charges","dusted","hatch","sculk_sensor_phase","bloom","can_summon","shrieking","inverted","eye",
        "berries","signal_fire","drag","triggered","enabled","conditional","thickness","snowy","bottom","distance",
        "persistent","powered","power","in_wall","attached","lit","note","instrument","has_bottle_0","has_bottle_1",
        "has_bottle_2","cracked","natural","tip","creaking_heart_state");
    private static final float[] YAWS={0,90,180,270}, PITCHES={0,89,-89};
    private static final double[] POINTS={.5,.2,.8};

    private record Pending(int index, BlockState want, long sent) {}
    private record Step(BlockState want, Item item, boolean self, boolean bucket) {}
    private record Aim(BlockHitResult hit, float yaw, float pitch) {}
    private static final Step WAIT=new Step(null,null,false,false), BLOCKED=new Step(null,null,false,false);

    private Phase phase=Phase.IDLE;
    private Plan plan;
    private List<Cell> cells=List.of();
    private byte[] marks=new byte[0], attempts=new byte[0];
    private boolean[] fluid=new boolean[0], dependent=new boolean[0];
    private final Long2ObjectOpenHashMap<int[]> sections=new Long2ObjectOpenHashMap<>();
    private final Map<BlockPos,Pending> pending=new HashMap<>();
    private final Map<Item,Boolean> stock=new HashMap<>();
    private final Set<Item> missing=new LinkedHashSet<>();
    private final Map<Property<?>,Boolean> derived=new IdentityHashMap<>();
    private ClientWorld world;
    private ClientPlayerEntity owner;
    private int done, skipped, openSolid, cursor, focus=-1, stuck, walkTicks, homeSlot=-1, creativeSlot=-1;
    /** Last tick each hotbar slot was used, so restocking replaces the material that was needed longest ago. */
    private final long[] usedAt=new long[9];
    /** Cells with no valid click from here, and when to look again. Cleared when you move or a neighbour changes. */
    private final it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap asleep=new it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap();
    private Vec3d sleepEye=Vec3d.ZERO;
    /** Times the builder walked to a cell and still could not place it. */
    private byte[] visits=new byte[0];
    /** Standing spots that turned out not to work for the current block. */
    private final Set<BlockPos> tried=new HashSet<>();
    /** Retry passes over skipped blocks at the end, and the progress when the last one began. */
    private int passes, doneAtPass;
    private static final int MAX_PASSES=3, MAX_RELOCATIONS=4, SLEEP=12, AIM_LIMIT=60, AIM_CHOICES=8;
    private long ticks, runTicks, placedCount;
    private int slide;
    /** The builder switched Creative flight on itself, so it switches it off again at the end. */
    private boolean tookOff;
    /** Spare blocks the walker put down to get somewhere. They are never built against, and are mined away again. */
    private final Set<BlockPos> scaffold=new LinkedHashSet<>();
    private int planTop, lastLayer=Integer.MIN_VALUE;
    private boolean mining;
    /** True while the builder itself is mining, so the game doesn't reset the progress for the attack key being up. */
    boolean mining() { return running() && (mining || walker.mining()); }
    /** Stand still for a moment, for example to eat, and go on afterwards. */
    void idle() { mining=false; walker.idle(); }
    /** Layers open for work now: the lowest unfinished one, and from a pillar the two above it as well. */
    private int layer, layerLimit;
    /** Vanilla rules: the block being aimed at, the click planned for it, and the use cooldown. */
    private int aimIndex=-1, cooldown, settle, aimTicks;
    private Step aimStep;
    private BlockHitResult aimHit;
    private float goalYaw, goalPitch;
    /** Vanilla's right-click repeat delay, in ticks. */
    private static final int USE_COOLDOWN=4;
    static boolean natural() { return FieldTools.settings.natural; }
    static boolean hotbarOnly() { return natural() && !FieldTools.settings.buildRestock; }
    /** Frame-smooth camera used under vanilla rules. Ticked every frame from the world renderer. */
    final Rotator rotator=new Rotator();
    /** How far ahead of the first unfinished block, in plan order, the builder may work. Keeps the sweep orderly. */
    private static final int WINDOW=640;
    /** Plan cell index by position, for the pathfinder's "don't stand where blocks go" rule. */
    private final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap at=new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
    /** The Path Finder, walking (or in Creative flying) to spots from which a block can really be clicked. */
    final Navigator walker=new Navigator(rotator,new Navigator.Host() {
        @Override public RouteSearch.Options options() {
            return new RouteSearch.Options(true,true,false,3,spares(),AutoBuild.this::removable,p->at.get(p)<0 && !doorsteps.contains(p),airborne());
        }
        @Override public boolean building(ItemStack stack) { return surplus(stack.getItem())>0 && climbable(stack); }
        @Override public int slots() { return hotbarOnly() ? 9 : 36; }
        @Override public void placed(BlockPos pos) { scaffold.add(pos); }
    });
    /** Materials from carried shulker boxes, and what that helper needs to see and do here. */
    final BoxRestock boxes=new BoxRestock(this);
    ClientPlayerEntity owner() { return owner; }
    ClientWorld world() { return world; }
    long time() { return ticks; }
    void say(String what) { status=what; }
    /** This tick the builder itself is breaking something, see {@link #mining()}. */
    void mine() { mining=true; }
    boolean planned(BlockPos p) { return at.get(p.asLong())>=0; }
    int swapSlot() { return swapTarget(owner.getInventory()); }
    void restocked() { stock.clear(); asleep.clear(); aimIndex=-1; stuck=0; }
    /** The cell being walked to, where the last walk ended and for which cell, and failed walks in a row. */
    private int bound=-1, lastFor=-1, failures;
    private BlockPos lastAt;
    private long waitUntil;
    /** Cells right in front of the plan's doors. A pillar there would lock the player in or out. */
    private final it.unimi.dsi.fastutil.longs.LongOpenHashSet doorsteps=new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
    private boolean cleaning, reclaim;
    private int cleanTicks, cleanTries, cleanStall, cleanRounds;
    private BlockPos cleanFor;
    /** Spots that looked good enough to clean up from but weren't once the player stood there. */
    private final it.unimi.dsi.fastutil.longs.LongOpenHashSet poorSpots=new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
    private int doorTries;
    private final Set<BlockPos> abandoned=new HashSet<>();
    private String status="Import a schematic to begin";

    Phase phase() { return phase; }
    Plan plan() { return plan; }
    boolean running() { return phase==Phase.RUNNING; }
    boolean busy() { return running() || phase==Phase.PAUSED; }
    int confirmed() { return done; }
    int skipped() { return skipped; }
    String status() { return status; }
    int percent() { return cells.isEmpty() ? 0 : (int)(100L*done/cells.size()); }
    /** Confirmed placements per second, measured over the run. */
    double rate() { return runTicks<20 ? 0 : placedCount*20.0/runTicks; }
    /** Estimated seconds left from the pace so far, or -1 until enough time has passed to tell. */
    int etaSeconds() {
        int left=cells.size()-done-skipped;
        double r=rate();
        if (runTicks<60 || r<=0 || left<=0) return -1;
        return (int)Math.min(Integer.MAX_VALUE,Math.ceil(left/r));
    }
    static String clock(int seconds) {
        return seconds>=3600 ? "%d:%02d:%02d".formatted(seconds/3600,seconds/60%60,seconds%60) : "%d:%02d".formatted(seconds/60,seconds%60);
    }
    /** Short progress text such as "120 / 400 · 30% · 48/s · ETA 1:05". */
    String progressText() {
        if (plan==null) return "";
        int eta=etaSeconds();
        String text=done+" / "+cells.size()+"  ·  "+percent()+"%";
        if (running() && rate()>0) text+="  ·  "+Math.round(rate())+"/s";
        if (eta>=0 && running()) text+="  ·  ETA "+clock(eta);
        if (skipped>0) text+="  ·  "+skipped+" skipped";
        return text;
    }
    /** The block the builder is working toward, for the HUD highlight. */
    BlockPos focus() { return busy() && focus>=0 && focus<cells.size() ? cells.get(focus).pos() : null; }
    String missingText() {
        if (missing.isEmpty()) return "";
        var names=new StringJoiner(", ");
        missing.stream().limit(3).forEach(i->names.add(i.getName().getString()));
        return (hotbarOnly() && !plan.creative() ? "Put in hotbar: " : "Need ")+names+(missing.size()>3 ? " +"+(missing.size()-3) : "");
    }

    void replace(Plan next) {
        cancel();
        plan=next;
        index();
        status="Preview only · press Start to build";
    }
    /** Build the per-section index used to find nearby work without scanning the whole plan. */
    private void index() {
        cells=plan==null ? List.of() : plan.cells();
        int n=cells.size();
        marks=new byte[n];
        attempts=new byte[n];
        visits=new byte[n];
        fluid=new boolean[n];
        dependent=new boolean[n];
        sections.clear();
        at.clear();
        doorsteps.clear();
        at.defaultReturnValue(-1);
        var lists=new Long2ObjectOpenHashMap<IntArrayList>();
        planTop=Integer.MIN_VALUE;
        for (int i=0;i<n;i++) {
            var cell=cells.get(i);
            planTop=Math.max(planTop,cell.pos().getY());
            fluid[i]=cell.fluid();
            dependent[i]=dependent(cell.state());
            var p=cell.pos();
            at.put(p.asLong(),i);
            if (RouteSearch.door(cell.state())) for (var d:Direction.Type.HORIZONTAL) doorsteps.add(p.offset(d).asLong());
            lists.computeIfAbsent(ChunkSectionPos.asLong(p.getX()>>4,p.getY()>>4,p.getZ()>>4),k->new IntArrayList()).add(i);
        }
        lists.forEach((k,v)->sections.put((long)k,v.toIntArray()));
        reset();
    }
    private void reset() {
        Arrays.fill(marks,TODO);
        Arrays.fill(attempts,(byte)0);
        Arrays.fill(visits,(byte)0);
        asleep.clear();
        tried.clear();
        barren.clear();
        passes=doneAtPass=0;
        neededAt=-100;
        lastLayer=Integer.MIN_VALUE;
        done=skipped=cursor=0;
        openSolid=0;
        for (boolean f:fluid) if (!f) openSolid++;
        focus=-1;
        ghostAt=0;
        pending.clear();
        missing.clear();
    }
    private void mark(int i,byte m) {
        byte old=marks[i];
        if (old==m) return;
        if (!fluid[i]) {
            if (old==TODO || old==PENDING) openSolid--;
            if (m==TODO || m==PENDING) openSolid++;
        }
        if (old==DONE) done--;
        if (old==SKIPPED) skipped--;
        if (m==DONE) done++;
        if (m==SKIPPED) skipped++;
        marks[i]=m;
    }
    private boolean sleeping(int i) { return asleep.get(i)>ticks; }
    /** A block changed here: its neighbours may have a face to click now. */
    private void wake(BlockPos pos) {
        if (asleep.isEmpty() && barren.isEmpty()) return;
        for (var d:Direction.values()) { int i=at.get(pos.offset(d).asLong()); if (i>=0) { asleep.remove(i); barren.remove(i); } }
    }
    /** Mark everything that already matches the world, so a restarted build carries on where it left off. */
    private void survey() {
        for (int i=0;i<marks.length;i++)
            if (marks[i]==TODO && matches(world.getBlockState(cells.get(i).pos()),cells.get(i).state())) mark(i,DONE);
    }
    /**
     * Before finishing: reopen placed blocks that have since changed, and skipped ones whose spot is free now.
     * Stops when a whole pass made no progress, so a block that can never be placed doesn't keep the build alive.
     */
    private boolean anotherPass() {
        if (passes>=MAX_PASSES || done<=doneAtPass) return false;
        int reopened=0;
        for (int i=0;i<marks.length;i++) {
            var cell=cells.get(i);
            if (dependent[i] || cell.item()==Items.AIR || !world.isChunkLoaded(cell.pos().getX()>>4,cell.pos().getZ()>>4)) continue;
            var actual=world.getBlockState(cell.pos());
            boolean right=matches(actual,cell.state()) || ajar(actual,cell.state());
            if (right && marks[i]==SKIPPED) { mark(i,DONE); continue; }
            if (right || !(actual.isReplaceable() || actual.isOf(cell.state().getBlock()))) continue;
            attempts[i]=visits[i]=0;
            mark(i,TODO);
            reopened++;
        }
        passes++;
        doneAtPass=done;
        if (reopened==0) return false;
        cursor=0;
        asleep.clear();
        status="Retrying "+reopened+" missed blocks";
        return true;
    }
    private void fail(int i) {
        asleep.put(i,ticks+SLEEP);
        mark(i,++attempts[i]>=MAX_ATTEMPTS ? SKIPPED : TODO);
    }

    void disconnect() {
        cancel();
        if (!status.startsWith("Cancelled ·")) status="Disconnected · review anchor before starting";
    }
    void cancel() {
        var left=boxes.standing();
        release();
        boxes.reset();
        scaffold.clear();
        phase=Phase.IDLE;
        if (marks.length>0) reset();
        owner=null;
        world=null;
        runTicks=placedCount=0;
        status=left==null ? "Cancelled" : "Cancelled · your shulker box is still at "+left.toShortString();
    }
    void pause(String why) {
        if (!running()) return;
        boxes.paused(MinecraftClient.getInstance());
        release();
        phase=Phase.PAUSED;
        status=why;
    }
    /** Put skipped blocks back in the queue, for example after clearing an obstruction or restocking. */
    boolean retrySkipped() {
        if (skipped==0 || plan==null || owner==null) return false;
        for (int i=0;i<marks.length;i++) if (marks[i]==SKIPPED) { attempts[i]=visits[i]=0; mark(i,TODO); }
        cursor=passes=0;
        doneAtPass=-1;
        asleep.clear();
        if (phase==Phase.COMPLETE) phase=Phase.PAUSED;
        status="Skipped blocks queued · Resume to retry";
        return true;
    }
    private void release() {
        walker.stop("");
        rotator.stop();
        aimIndex=bound=lastFor=-1;
        cleaning=reclaim=mining=onFoot=false;
        cleanTicks=cleanRounds=failures=0;
        waitUntil=0;
        abandoned.clear();
        poorSpots.clear();
        doorTries=0;
        cleanFor=null;
        settle=0;
        var c=MinecraftClient.getInstance();
        if (owner!=null && owner==c.player && world==c.world) {
            var inv=owner.getInventory();
            if (creativeSlot>=0 && solo(c) && c.interactionManager!=null && !inv.getStack(creativeSlot).isEmpty()) {
                inv.setStack(creativeSlot,ItemStack.EMPTY);
                c.interactionManager.clickCreativeStack(ItemStack.EMPTY,36+creativeSlot);
            }
            if (homeSlot>=0) inv.setSelectedSlot(homeSlot);
            if (tookOff && owner.getAbilities().flying) { owner.getAbilities().flying=false; owner.sendAbilitiesUpdate(); }
        }
        homeSlot=creativeSlot=-1;
        tookOff=false;
    }
    private static boolean solo(MinecraftClient c) {
        return c.player!=null && c.player.isCreative() && c.isInSingleplayer() && c.getServer()!=null && !c.getServer().isRemote();
    }
    void start(MinecraftClient c,boolean resume) {
        if (plan==null || running() || resume!=(phase==Phase.PAUSED)) return;
        if (c.world==null || c.player==null || c.interactionManager==null || !c.player.isAlive() ||
            c.player.hasVehicle()) { status="Return to your player first"; return; }
        if (plan.creative() && !solo(c)) { status="Creative requires a private Creative world"; return; }
        if (resume && (world!=c.world || owner!=c.player)) { cancel(); return; }
        var inv=c.player.getInventory();
        int empty=-1;
        for (int i=0;i<9 && empty<0;i++) if (inv.getStack(i).isEmpty()) empty=i;
        if (plan.creative() && empty<0) { status="Leave one hotbar slot empty"; return; }
        if (!resume) {
            owner=c.player;
            world=c.world;
            reset();
            runTicks=placedCount=0;
            survey();
        }
        FieldTools.navigator.stop("Stopped");
        FieldTools.digger.pause("Paused for AutoBuild");
        homeSlot=inv.getSelectedSlot();
        creativeSlot=plan.creative() ? empty : -1;
        stuck=0;
        phase=Phase.RUNNING;
        status="Building";
    }

    /** Called for every block update the server sends. This is the only source of confirmation. */
    void received(ClientWorld level,BlockPos pos,BlockState state) {
        if (level!=world) return;
        wake(pos);
        if (pending.isEmpty()) return;
        var p=pending.remove(pos);
        if (p!=null) resolve(p,state);
    }
    private void resolve(Pending p,BlockState state) {
        var cell=cells.get(p.index());
        if (matches(state,cell.state())) {
            mark(p.index(),DONE);
            placedCount++;
            if (FieldTools.settings.buildFx) WorldFx.burst(cell.pos(),state);
        }
        else if (matches(state,p.want())) { mark(p.index(),TODO); placedCount++; }
        else fail(p.index());
    }
    private void expire() {
        if (pending.isEmpty()) return;
        for (var it=pending.entrySet().iterator();it.hasNext();) {
            var e=it.next();
            if (ticks-e.getValue().sent()<TIMEOUT) continue;
            it.remove();
            // Long after the acknowledgement the client copy equals the server's, so it is safe to read here.
            resolve(e.getValue(),world.getBlockState(e.getKey()));
        }
    }
    private void complete() {
        release();
        phase=Phase.COMPLETE;
        status="Build complete in "+clock((int)(runTicks/20))+(skipped>0 ? " · "+skipped+" skipped" : "")+(scaffold.isEmpty() ? "" : " · "+scaffold.size()+" scaffold blocks left");
        var c=MinecraftClient.getInstance();
        if (c.player!=null) Notifications.post(skipped>0 ? Notifications.Kind.WARNING : Notifications.Kind.SUCCESS,"AutoBuild",status);
        if (c.getSoundManager()!=null) c.getSoundManager().play(net.minecraft.client.sound.PositionedSoundInstance.ui(net.minecraft.sound.SoundEvents.ENTITY_PLAYER_LEVELUP,1f,.6f));
    }

    void tick(MinecraftClient c) {
        if (!busy()) return;
        if (c.world!=world || c.player!=owner || !owner.isAlive() || owner.isRemoved()) { disconnect(); return; }
        ticks++;
        expire();
        if (!running()) return;
        if (c.currentScreen!=null && !boxes.owns(c.currentScreen) || c.isPaused()) { mining=false; if (walker.active()) walker.tick(c); return; }
        
        if (owner.hasVehicle()) { pause("Dismount to keep building"); return; }
        if (hurt(owner.hurtTime,owner.getHealth(),FieldTools.settings.workHealth)) {
            pause("Paused after taking damage");
            Notifications.post(Notifications.Kind.WARNING,"AutoBuild",status);
            return;
        }
        if (plan.creative() && !solo(c)) { pause("Creative requires a private Creative world"); return; }
        if (c.interactionManager==null || c.getNetworkHandler()==null) return;
        runTicks++;
        if (cooldown>0) cooldown--;
        stock.clear();
        missing.clear();
        if (boxes.active()) { mining=false; boxes.tick(c); return; }
        while (cursor<marks.length && (marks[cursor]==DONE || marks[cursor]==SKIPPED)) cursor++;
        if (done+skipped>=cells.size() && pending.isEmpty() && !(walker.active() && !cleaning)) {
            mining=false;
            if (walker.active()) travelling(c);
            else if (!anotherPass() && !cleanUp(c)) complete();
            return;
        }
        if (owner.getEyePos().squaredDistanceTo(sleepEye)>.09) { asleep.clear(); sleepEye=owner.getEyePos(); }
        mining=false;
        if (walker.active()) { travelling(c); return; }
        if (reclaim) { if (!cleanUp(c)) reclaim=false; return; }
        if (ticks<waitUntil) return;
        // Come to rest first. An aim worked out while still sliding misses by the time of the click.
        if (natural() && aimIndex<0 && slide<20 && owner.getVelocity().horizontalLength()>.02) { slide++; return; }
        slide=0;
        boolean working=natural() ? aimAndClick(c) : place(c)>0;
        if (working && !natural()) progressed();
        if (working || !pending.isEmpty()) {
            stuck=0;
            if (!working) status="Waiting for server";
            else if (!natural()) status="Building";
            return;
        }
        moveOn(c);
    }

    /** Hit, and low enough on health to stop working. */
    static boolean hurt(int hurtTime,float health,int limit) { return hurtTime>0 && (limit>=20 || health<=limit); }
    /** Creative builds are done from the air: from the ground, the top of a two block wall is already out of sight. */
    private boolean airborne() { return !onFoot && owner.getAbilities().allowFlying && flies(); }
    /** There was no way by air, as from inside a closed house: take the next trip on foot, through the door. */
    private boolean onFoot;
    private boolean flies() { return owner.getAbilities().flying || plan.creative() && owner.getAbilities().allowFlying; }
    private boolean open(int i) { return marks[i]==TODO || marks[i]==WET; }
    /** One tick on the way to a block. Vanilla rules need a steady view, so only fast mode places while passing by. */
    private void travelling(MinecraftClient c) {
        if (!cleaning && walker.strolling()) {
            if (!natural() && place(c)>0) progressed();
            if (!open(bound)) { walker.stop(""); return; }
        }
        walker.tick(c);
        if (walker.active()) { if (!cleaning) status=walker.status(); return; }
        asleep.clear();
        stuck=slide=0;
        switch (walker.outcome()) {
            case ARRIVED -> { onFoot=false; failures=0; lastFor=bound; lastAt=feet(); }
            case TOOK_OVER -> pause("Movement taken over · Resume when ready");
            case STOPPED -> pause("Walking was interrupted · Resume when ready");
            case NO_WAY -> {
                if (cleaning) { abandoned.addAll(scaffold); abandoned.add(cleanFor); return; }
                if (airborne()) {
                    onFoot=true;
                    visits[bound]--;
                    owner.getAbilities().flying=false;
                    owner.sendAbilitiesUpdate();
                    return;
                }
                boolean walked=onFoot;
                onFoot=false;
                if (walked || spares()>=8) mark(bound,SKIPPED);
                // Out of blocks to climb on: fetch back the ones standing around, or wait for more.
                else if (!scaffold.isEmpty() && !abandoned.containsAll(scaffold)) { reclaim=true; cleanTicks=0; }
                else if (spares()==0 && boxes.spareBlock()!=null && boxes.begin(boxes.spareBlock())) visits[bound]--;
                else if (spares()==0 && cells.get(bound).pos().getY()+.2>owner.getEyeY()) {
                    visits[bound]--;
                    waitUntil=ticks+40;
                    status="Carry spare blocks, such as dirt, to build higher";
                } else mark(bound,SKIPPED);
            }
            default -> { if (++failures>3) { failures=0; pause("Stuck on the way to the next block · move and resume"); } }
        }
    }
    /** A block went down: this spot works, so forget the other ones tried for it. */
    private void progressed() {
        lastFor=-1;
        tried.clear();
    }
    /** Cells that no click could place right for now, whatever the angle, and when to look again. */
    private final it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap barren=new it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap();
    /**
     * Some neighbour could give the block its planned state. A sideways log, for one, needs something at its end, so
     * there is no use in going there before that stands.
     */
    private boolean ready(int i) {
        if (!supported(i)) return false;
        if (barren.get(i)>ticks) return false;
        var cell=cells.get(i);
        var pos=cell.pos();
        if (marks[i]==WET || !world.isChunkLoaded(pos.getX()>>4,pos.getZ()>>4)) return true;
        var step=step(i,cell,world.getBlockState(pos),openSolid==0);
        if (step==WAIT || step==BLOCKED || step.bucket() || step.self() || !(step.item() instanceof BlockItem b)) return true;
        var item=b;
        var stack=new ItemStack(step.item());
        float yaw=owner.getYaw(), pitch=owner.getPitch();
        // The player's own body in the way doesn't count: it can step aside.
        var body=owner.getBoundingBox();
        owner.setBoundingBox(body.offset(0,4096,0));
        try {
            for (var side:Direction.values()) {
                var support=pos.offset(side);
                var held=world.getBlockState(support);
                if (held.isReplaceable() || interactive(held) || scaffold.contains(support) || held.getOutlineShape(world,support).isEmpty()) continue;
                var face=side.getOpposite();
                var normal=Vec3d.of(face.getVector());
                var plane=Vec3d.ofCenter(support).add(normal.multiply(.5));
                var axes=tangents(face);
                for (double a:POINTS) for (double v:POINTS) {
                    var hit=new BlockHitResult(plane.add(axes[0].multiply(a-.5)).add(axes[1].multiply(v-.5)),face,support,false);
                    for (float y:YAWS) for (float p:PITCHES) if (fits(item,stack,hit,pos,step.want(),y,p)) return true;
                    if (step.want().contains(Properties.ROTATION)) return true;
                }
            }
        } finally { owner.setYaw(yaw); owner.setPitch(pitch); owner.setBoundingBox(body); }
        barren.put(i,ticks+60);
        return false;
    }
    /** Something to click against exists next to the cell. Unloaded neighbours count, since they can't be judged yet. */
    private boolean supported(int i) {
        if (marks[i]==WET) return true;
        var pos=cells.get(i).pos();
        if (!world.isChunkLoaded(pos.getX()>>4,pos.getZ()>>4) || !world.getBlockState(pos).isReplaceable()) return true;
        for (var d:Direction.values()) {
            var s=world.getBlockState(pos.offset(d));
            if (!s.isReplaceable() && !interactive(s) && !scaffold.contains(pos.offset(d))) return true;
        }
        return false;
    }
    /**
     * Vanilla rules: choose one block, turn the camera to it, and click once the real crosshair rests on the planned
     * face and the use cooldown has passed. The rotation reaches the server with the normal movement packet a tick
     * before the click, and the click uses the game's own crosshair hit. Returns true while there is work in hand.
     */
    private boolean aimAndClick(MinecraftClient c) {
        if (aimIndex>=0 && !aimValid()) aimIndex=-1;
        if (aimIndex<0) {
            if (!chooseAim(c)) return false;
            settle=aimTicks=0;
            rotator.look(goalYaw,goalPitch);
        }
        // The view never came to rest, for example because the mouse keeps moving. Try something else.
        if (++aimTicks>AIM_LIMIT) { fail(aimIndex); aimIndex=-1; return true; }
        if (!rotator.settled() && !onTarget()) { settle=0; status="Aiming"; return true; }
        // Hold still for a tick so the final rotation is sent before the click, then respect the use cooldown.
        if (++settle<2 || cooldown>0) { status="Building"; return true; }
        click(c);
        // Start turning to the next block in the same tick; the use cooldown still spaces out the clicks.
        if (aimIndex<0 && chooseAim(c)) { settle=aimTicks=0; rotator.look(goalYaw,goalPitch); }
        return true;
    }
    /** The crosshair already rests on the planned face and a click there would place the planned block. */
    private boolean onTarget() {
        if (!(owner.raycast(owner.getBlockInteractionRange(),1f,false) instanceof BlockHitResult hit) || hit.getType()!=HitResult.Type.BLOCK ||
            !hit.getBlockPos().equals(aimHit.getBlockPos()) || hit.getSide()!=aimHit.getSide()) return false;
        return aimStep.bucket() || owner.getMainHandStack().isOf(aimStep.item()) &&
            fits((BlockItem)aimStep.item(),owner.getMainHandStack(),hit,cells.get(aimIndex).pos(),aimStep.want(),owner.getYaw(),owner.getPitch());
    }
    private boolean aimValid() {
        if (marks[aimIndex]!=TODO && marks[aimIndex]!=WET) return false;
        var cell=cells.get(aimIndex);
        var actual=world.getBlockState(cell.pos());
        if (matches(actual,cell.state())) { mark(aimIndex,DONE); return false; }
        var support=world.getBlockState(aimHit.getBlockPos());
        return !support.isAir() && owner.getEyePos().distanceTo(aimHit.getPos())<=owner.getBlockInteractionRange()-.05;
    }
    /**
     * Pick the next click: of the first few possible ones in the lowest open layer, the one that needs the least
     * camera movement and no change of item. Turning takes most of the time under vanilla rules.
     */
    private boolean chooseAim(MinecraftClient c) {
        var eye=owner.getEyePos();
        double reach=owner.getBlockInteractionRange();
        boolean wetPhase=openSolid==0;
        var list=candidates(eye,reach,wetPhase);
        int[] checks={CHECK_BUDGET};
        float yaw=owner.getYaw(), pitch=owner.getPitch();
        var held=owner.getMainHandStack().getItem();
        int best=-1, found=0, layer=0;
        double bestCost=Double.MAX_VALUE;
        Step bestStep=null;
        Aim bestAim=null;
        for (int k=0;k<list.size() && checks[0]>0 && found<AIM_CHOICES;k++) {
            int i=list.getInt(k);
            if (sleeping(i)) continue;
            var cell=cells.get(i);
            var pos=cell.pos();
            if (found>0 && pos.getY()!=layer) continue;
            var actual=world.getBlockState(pos);
            if (matches(actual,cell.state())) { mark(i,DONE); continue; }
            if (dependent[i]) continue;
            var step=step(i,cell,actual,wetPhase);
            if (step==WAIT) continue;
            if (step==BLOCKED || step.item()==Items.AIR) { mark(i,SKIPPED); continue; }
            if (!available(step.item())) { lack(step.item()); continue; }
            if (!step.bucket() && !step.want().getCollisionShape(world,pos).isEmpty() &&
                owner.getBoundingBox().intersects(new Box(pos))) continue;
            Aim aim;
            try { aim=find(cell,step,eye,reach,checks,true); }
            finally { owner.setYaw(yaw); owner.setPitch(pitch); }
            if (aim==null) { if (checks[0]>0) asleep.put(i,ticks+SLEEP); continue; }
            if (found++==0) layer=pos.getY();
            double cost=aimCost(yaw,pitch,aim.yaw(),aim.pitch(),step.item()==held);
            if (cost<bestCost) { bestCost=cost; best=i; bestStep=step; bestAim=aim; }
        }
        if (best<0) return false;
        if (!select(c,bestStep.item())) { missing.add(bestStep.item()); return false; }
        aimIndex=focus=best;
        aimStep=bestStep;
        aimHit=bestAim.hit();
        goalYaw=bestAim.yaw();
        goalPitch=bestAim.pitch();
        return true;
    }
    /** Degrees of camera movement, plus a little for switching items. */
    static double aimCost(float yaw,float pitch,float toYaw,float toPitch,boolean sameItem) {
        return Math.hypot(MathHelper.wrapDegrees(toYaw-yaw),toPitch-pitch)+(sameItem ? 0 : 12);
    }
    private void click(MinecraftClient c) {
        int i=aimIndex;
        var step=aimStep;
        aimIndex=-1;
        var cell=cells.get(i);
        double reach=owner.getBlockInteractionRange();
        // The game's own crosshair ray, from the current camera rotation.
        if (!(owner.raycast(reach,1f,false) instanceof BlockHitResult hit) || hit.getType()!=HitResult.Type.BLOCK ||
            !hit.getBlockPos().equals(aimHit.getBlockPos()) || hit.getSide()!=aimHit.getSide()) { fail(i); return; }
        if (!select(c,step.item())) { missing.add(step.item()); return; }
        if (!step.bucket()) {
            var item=(BlockItem)step.item();
            if (!fits(item,owner.getMainHandStack(),hit,cell.pos(),step.want(),owner.getYaw(),owner.getPitch())) { fail(i); return; }
        }
        var result=step.bucket() ? c.interactionManager.interactItem(owner,Hand.MAIN_HAND)
                                 : c.interactionManager.interactBlock(owner,Hand.MAIN_HAND,hit);
        cooldown=USE_COOLDOWN;
        if (!result.isAccepted()) { fail(i); return; }
        owner.swingHand(Hand.MAIN_HAND);
        progressed();
        pending.put(cell.pos(),new Pending(i,step.want(),ticks));
        mark(i,PENDING);
        stock.remove(step.item());
        wake(cell.pos());
        status="Building";
    }
    /** Place up to the configured number of blocks within reach. Returns how many were sent. */
    private int place(MinecraftClient c) {
        if (pending.size()>=MAX_IN_FLIGHT) return 0;
        var eye=owner.getEyePos();
        double reach=owner.getBlockInteractionRange();
        boolean wetPhase=openSolid==0;
        var list=candidates(eye,reach,wetPhase);
        int budget=Math.min(FieldTools.settings.buildSpeed,MAX_IN_FLIGHT-pending.size());
        int[] checks={CHECK_BUDGET};
        int placed=0;
        float yaw=owner.getYaw(), pitch=owner.getPitch();
        for (int k=0;k<list.size() && placed<budget && checks[0]>0;k++) {
            int i=list.getInt(k);
            if (sleeping(i)) continue;
            var cell=cells.get(i);
            var pos=cell.pos();
            var actual=world.getBlockState(pos);
            if (matches(actual,cell.state())) { mark(i,DONE); continue; }
            if (dependent[i]) continue;
            var step=step(i,cell,actual,wetPhase);
            if (step==WAIT) continue;
            if (step==BLOCKED) { mark(i,SKIPPED); continue; }
            if (step.item()==Items.AIR) { mark(i,SKIPPED); continue; }
            if (!available(step.item())) { lack(step.item()); continue; }
            if (!step.bucket() && !step.want().getCollisionShape(world,pos).isEmpty() &&
                owner.getBoundingBox().intersects(new Box(pos))) continue;
            Aim aim;
            try { aim=find(cell,step,eye,reach,checks,false); }
            finally { owner.setYaw(yaw); owner.setPitch(pitch); }
            // No valid click yet. Often a support is still missing; the stuck timer decides when to give up.
            if (aim==null) { if (checks[0]>0) asleep.put(i,ticks+SLEEP); continue; }
            if (!select(c,step.item())) { missing.add(step.item()); continue; }
            focus=i;
            owner.setYaw(aim.yaw());
            owner.setPitch(aim.pitch());
            c.getNetworkHandler().sendPacket(new PlayerMoveC2SPacket.LookAndOnGround(aim.yaw(),aim.pitch(),owner.isOnGround(),owner.horizontalCollision));
            var result=step.bucket() ? c.interactionManager.interactItem(owner,Hand.MAIN_HAND)
                                     : c.interactionManager.interactBlock(owner,Hand.MAIN_HAND,aim.hit());
            yaw=aim.yaw();
            pitch=aim.pitch();
            if (!result.isAccepted()) { fail(i); continue; }
            owner.swingHand(Hand.MAIN_HAND);
            pending.put(pos,new Pending(i,step.want(),ticks));
            mark(i,PENDING);
            stock.remove(step.item());
            wake(pos);
            placed++;
        }
        return placed;
    }

    /**
     * Open cells close enough to reach, in plan order. The plan is a serpentine sweep, layer by layer, so following
     * its order keeps the build moving along one continuous path. Only cells inside a window just ahead of the first
     * unfinished one count, so the builder never jumps ahead to unrelated parts that happen to be in reach.
     */
    private IntArrayList candidates(Vec3d eye,double reach,boolean wetPhase) {
        var list=new IntArrayList();
        int end=windowEnd();
        double limit=(reach+.9)*(reach+.9);
        int r=(int)Math.ceil(reach)+1;
        int x=MathHelper.floor(eye.x), y=MathHelper.floor(eye.y), z=MathHelper.floor(eye.z);
        for (int sx=(x-r)>>4;sx<=(x+r)>>4;sx++) for (int sy=(y-r)>>4;sy<=(y+r)>>4;sy++) for (int sz=(z-r)>>4;sz<=(z+r)>>4;sz++) {
            int[] indexes=sections.get(ChunkSectionPos.asLong(sx,sy,sz));
            if (indexes==null) continue;
            for (int i:indexes) {
                byte m=marks[i];
                if (i>=end || (m!=TODO && !(m==WET && wetPhase))) continue;
                var p=cells.get(i).pos();
                if (p.getY()>layerLimit || distance(p,eye)>limit) continue;
                // Don't cover a block below that still has to go in.
                if (p.getY()>layer) { int b=at.get(p.down().asLong()); if (b>=0 && open(b) && !dependent[b]) continue; }
                list.add(i);
            }
        }
        it.unimi.dsi.fastutil.ints.IntArrays.quickSort(list.elements(),0,list.size());
        return list;
    }
    /** End of the working window: {@link #WINDOW} open cells past the cursor, counted in plan order. */
    private int windowEnd() {
        boolean wetPhase=openSolid==0;
        int open=0, i=cursor;
        for (;i<marks.length && open<WINDOW;i++) {
            byte m=marks[i];
            if (m==TODO || m==PENDING || (m==WET && wetPhase)) open++;
        }
        layer=layerLimit=Integer.MAX_VALUE;
        for (int j=cursor;j<i;j++) {
            if (!open(j) || dependent[j] || ((fluid[j] || marks[j]==WET) && !wetPhase)) continue;
            if (!obtainable(cells.get(j).item()) || !ready(j)) continue;
            layer=cells.get(j).pos().getY();
            layerLimit=layer+(onPillar() ? 2 : 0);
            break;
        }
        return i;
    }
    private static double distance(BlockPos p,Vec3d eye) {
        double dx=p.getX()+.5-eye.x, dy=p.getY()+.5-eye.y, dz=p.getZ()+.5-eye.z;
        return dx*dx+dy*dy+dz*dz;
    }

    /** What to place next at a cell, given what the world holds there now. */
    private Step step(int i,Cell cell,BlockState actual,boolean wetPhase) {
        var goal=cell.state();
        if (cell.fluid()) {
            if (!wetPhase) return WAIT;
            return actual.isReplaceable() ? new Step(goal,cell.item(),false,true) : BLOCKED;
        }
        var dry=cell.wet() ? goal.with(Properties.WATERLOGGED,false) : goal;
        if (cell.wet() && matches(actual,dry)) {
            if (!wetPhase) { mark(i,WET); return WAIT; }
            return new Step(goal,Items.WATER_BUCKET,true,true);
        }
        var block=dry.getBlock();
        for (var count:COUNTS) {
            if (!dry.contains(count)) continue;
            if (actual.isOf(block) && actual.get(count)<dry.get(count))
                return new Step(actual.with(count,actual.get(count)+1),cell.item(),true,false);
            return actual.isReplaceable() ? new Step(dry.with(count,1),cell.item(),false,false) : BLOCKED;
        }
        if (dry.contains(Properties.SLAB_TYPE) && dry.get(Properties.SLAB_TYPE)==SlabType.DOUBLE) {
            if (actual.isOf(block) && actual.get(Properties.SLAB_TYPE)!=SlabType.DOUBLE) return new Step(dry,cell.item(),true,false);
            return actual.isReplaceable() ? new Step(dry.with(Properties.SLAB_TYPE,SlabType.BOTTOM),cell.item(),false,false) : BLOCKED;
        }
        return actual.isReplaceable() ? new Step(dry,cell.item(),false,false) : BLOCKED;
    }

    /**
     * Search support faces, hit points and look directions for a click whose predicted result matches the step.
     * The prediction uses the item's own placement code, so what is checked here is what the server will place.
     */
    private Aim find(Cell cell,Step step,Vec3d eye,double reach,int[] checks,boolean natural) {
        var pos=cell.pos();
        var stack=new ItemStack(step.item());
        var item=step.item() instanceof BlockItem b ? b : null;
        if (!step.bucket() && item==null) return null;
        // Under vanilla rules the face must be in plain sight and the look direction is simply "at the hit point".
        boolean strict=natural || FieldTools.settings.strictAim || step.bucket();
        boolean turns=!natural && hasDirection(step.want());
        for (var side:Direction.values()) {
            BlockPos support;
            Direction face;
            if (step.self()) { support=pos; face=side; }
            else {
                support=pos.offset(side);
                face=side.getOpposite();
                if (!scaffold.isEmpty() && scaffold.contains(support)) continue;
                var held=world.getBlockState(support);
                if (held.isAir() || held.isReplaceable() || held.getBlock() instanceof FluidBlock || interactive(held)) continue;
                if (step.bucket() && held.getBlock() instanceof FluidFillable) continue;
                if (held.getOutlineShape(world,support).isEmpty()) continue;
            }
            var normal=Vec3d.of(face.getVector());
            var plane=Vec3d.ofCenter(support).add(normal.multiply(.5));
            if (eye.subtract(plane).dotProduct(normal)<=0) continue;
            var axes=tangents(face);
            for (double u:POINTS) for (double v:POINTS) {
                if (--checks[0]<=0) return null;
                var point=plane.add(axes[0].multiply(u-.5)).add(axes[1].multiply(v-.5));
                BlockHitResult hit;
                var ray=world.raycast(new RaycastContext(eye,point.subtract(normal.multiply(.05)),
                    RaycastContext.ShapeType.OUTLINE,RaycastContext.FluidHandling.NONE,owner));
                if (ray.getType()==HitResult.Type.BLOCK && ray.getBlockPos().equals(support) && ray.getSide()==face) hit=ray;
                else if (strict) continue;
                else hit=new BlockHitResult(point,face,support,false);
                if (eye.distanceTo(hit.getPos())>reach-.05) continue;
                float yaw=yaw(eye,hit.getPos()), pitch=pitch(eye,hit.getPos());
                if (step.bucket()) return new Aim(hit,yaw,pitch);
                if (fits(item,stack,hit,pos,step.want(),yaw,pitch)) return new Aim(hit,yaw,pitch);
                if (!turns) continue;
                // Facing comes from the look direction: try the cardinal and vertical views, and 16-way rotations.
                for (float y:YAWS) for (float p:PITCHES) {
                    if (--checks[0]<=0) return null;
                    if (fits(item,stack,hit,pos,step.want(),y,p)) return new Aim(hit,y,p);
                }
                if (step.want().contains(Properties.ROTATION)) for (int r=0;r<16;r++) {
                    if (--checks[0]<=0) return null;
                    if (fits(item,stack,hit,pos,step.want(),r*22.5f,0)) return new Aim(hit,r*22.5f,0);
                }
            }
        }
        return null;
    }
    private boolean fits(BlockItem item,ItemStack stack,BlockHitResult hit,BlockPos pos,BlockState want,float yaw,float pitch) {
        owner.setYaw(yaw);
        owner.setPitch(pitch);
        var context=new ItemPlacementContext(owner,Hand.MAIN_HAND,stack,hit);
        if (!context.getBlockPos().equals(pos)) return false;
        var predicted=Live.placement(item,context);
        return predicted!=null && matches(predicted,want);
    }
    private static boolean hasDirection(BlockState state) {
        for (var p:state.getProperties()) {
            String n=p.getName();
            if (n.equals("facing") || n.equals("rotation") || n.equals("axis") || n.equals("orientation") || n.equals("hinge")) return true;
        }
        return false;
    }
    private static Vec3d[] tangents(Direction face) {
        return switch (face.getAxis()) {
            case X -> new Vec3d[]{new Vec3d(0,0,1),new Vec3d(0,1,0)};
            case Y -> new Vec3d[]{new Vec3d(1,0,0),new Vec3d(0,0,1)};
            case Z -> new Vec3d[]{new Vec3d(1,0,0),new Vec3d(0,1,0)};
        };
    }
    private static float yaw(Vec3d from,Vec3d to) {
        var d=to.subtract(from);
        return (float)Math.toDegrees(Math.atan2(-d.x,d.z));
    }
    private static float pitch(Vec3d from,Vec3d to) {
        var d=to.subtract(from);
        return (float)-Math.toDegrees(Math.atan2(d.y,d.horizontalLength()));
    }

    /** Carried, or in a carried shulker box. A layer waits for what can be fetched instead of being built over. */
    private boolean obtainable(Item item) { return available(item) || boxes.has(item); }
    private void lack(Item item) { if (!boxes.has(item)) missing.add(item); }
    private boolean available(Item item) {
        return stock.computeIfAbsent(item,i->{
            if (plan.creative()) return true;
            var inv=owner.getInventory();
            // With restocking off, vanilla rules use only what is already in the hotbar.
            int slots=hotbarOnly() ? 9 : 36;
            for (int s=0;s<slots;s++) if (usable(inv.getStack(s),i)) return true;
            return false;
        });
    }
    /** A shulker box with something in it is never used up as a building block. */
    private static boolean usable(ItemStack stack,Item item) { return stack.isOf(item) && !BoxRestock.filled(stack); }
    /** Put the item in the main hand: from the hotbar, from the inventory with a swap, or in Creative from nowhere. */
    private boolean select(MinecraftClient c,Item item) {
        var inv=owner.getInventory();
        for (int s=0;s<9;s++) if (usable(inv.getStack(s),item)) { inv.setSelectedSlot(s); usedAt[s]=ticks; return true; }
        if (plan.creative()) {
            if (creativeSlot<0) return false;
            var stack=new ItemStack(item);
            inv.setStack(creativeSlot,stack);
            c.interactionManager.clickCreativeStack(stack,36+creativeSlot);
            inv.setSelectedSlot(creativeSlot);
            return true;
        }
        if (hotbarOnly()) return false;
        for (int s=9;s<36;s++) {
            if (!usable(inv.getStack(s),item)) continue;
            int target=swapTarget(inv);
            c.interactionManager.clickSlot(owner.playerScreenHandler.syncId,s,target,SlotActionType.SWAP,owner);
            inv.setSelectedSlot(target);
            usedAt[target]=ticks;
            return inv.getStack(target).isOf(item);
        }
        return false;
    }
    private int swapTarget(net.minecraft.entity.player.PlayerInventory inv) {
        var needed=plan.packing().counts().keySet();
        boolean[] empty=new boolean[9], material=new boolean[9];
        for (int s=0;s<9;s++) {
            var stack=inv.getStack(s);
            empty[s]=stack.isEmpty();
            material[s]=needed.contains(stack.getItem()) || Navigator.plain(world,stack);
        }
        return swapTarget(empty,material,usedAt);
    }
    /**
     * Hotbar slot to restock into: an empty one, else the building material used longest ago. Tools, food and weapons
     * stay put unless the hotbar holds nothing else, and then only the last slot is used.
     */
    static int swapTarget(boolean[] empty,boolean[] material,long[] used) {
        int best=-1;
        for (int s=0;s<9;s++) {
            if (empty[s]) return s;
            if (material[s] && (best<0 || used[s]<used[best])) best=s;
        }
        return best<0 ? 8 : best;
    }

    /** Nothing was placeable: go to the next block, wait for the player, or skip what can never be placed. */
    private void moveOn(MinecraftClient c) {
        var eye=owner.getEyePos();
        double reach=reach();
        boolean wetPhase=openSolid==0;
        // Finish what is in reach before leaving it behind. Otherwise the next unfinished block along the planned sweep.
        int far=-1, near=-1, seen=0, floating=0, boxed=-1;
        for (int i=cursor;i<marks.length && seen<4096;i++) {
            byte m=marks[i];
            if (m==DONE || m==SKIPPED || m==PENDING || (m==WET && !wetPhase) || dependent[i] || (fluid[i] && !wetPhase)) continue;
            var cell=cells.get(i);
            // Already right, for example from an earlier run: no need to walk there.
            if (matches(world.getBlockState(cell.pos()),cell.state())) { mark(i,DONE); continue; }
            seen++;
            if (!available(cell.item())) {
                if (!boxes.has(cell.item())) missing.add(cell.item());
                else if (boxed<0 && ready(i)) boxed=i;
                continue;
            }
            if (!ready(i)) { floating++; continue; }
            // Only the lowest open layer is worked on, so going anywhere for a higher one would be for nothing.
            if (far>=0 && cell.pos().getY()>cells.get(far).pos().getY()) break;
            if (distance(cell.pos(),eye)<=reach*reach) { near=i; break; }
            if (far<0) far=i;
        }
        if (seen==0) {
            // Only blocks that appear on their own are left (door tops, bed heads, flowing water). Settle them.
            for (int i=cursor;i<marks.length;i++) {
                if (marks[i]!=TODO || !dependent[i]) continue;
                var cell=cells.get(i);
                var have=world.getBlockState(cell.pos());
                mark(i,matches(have,cell.state()) || ajar(have,cell.state()) ? DONE : SKIPPED);
            }
            return;
        }
        int next=near>=0 ? near : far;
        // Use up what is carried on this layer first, then get the rest of it out of the shulker boxes.
        if (boxed>=0 && (next<0 || cells.get(next).pos().getY()>cells.get(boxed).pos().getY())) {
            focus=boxed;
            if (boxes.begin(cells.get(boxed).item())) return;
            status="Free an inventory slot to use the shulker boxes";
            waitUntil=ticks+20;
            return;
        }
        if (next<0) {
            if (!missing.isEmpty()) { status=missingText(); return; }
            // Nothing left has a block to attach to. Set it aside; the retry pass looks again.
            if (floating>0 && ++stuck>=20) {
                stuck=0;
                for (int i=cursor;i<marks.length;i++) if (open(i) && !dependent[i] && !ready(i)) mark(i,SKIPPED);
            }
            status="Nothing to attach the next blocks to";
            return;
        }
        focus=next;
        if (!FieldTools.settings.autoWalk) {
            status=!missing.isEmpty() ? missingText() : near>=0 ? "Looking for a valid placement" : "Move closer to the highlighted block";
            if (near>=0 && ++stuck>=STUCK_TICKS) {
                // Every block in reach has had its chance. Skip them so the rest of the build can continue.
                stuck=0;
                for (int i:candidates(eye,reach-.9,wetPhase)) if (!dependent[i] && supported(i)) mark(i,SKIPPED);
            }
            return;
        }
        int y=cells.get(next).pos().getY();
        if (y>lastLayer) {
            int from=lastLayer;
            lastLayer=y;
            if (from!=Integer.MIN_VALUE) { retryLayers(from-1,y-1); return; }
        }
        // Give pending neighbours a moment before leaving this spot.
        if (++stuck<3) return;
        stuck=0;
        travel(c,next);
    }
    /** The planned route to the current stop, for the preview in the world. */
    List<BlockPos> route() { return walker.remaining().stream().map(RouteSearch.Step::pos).toList(); }
    /** Send the walker to a place from which this block can be placed. */
    private void travel(MinecraftClient c,int i) {
        var now=step(i,cells.get(i),world.getBlockState(cells.get(i).pos()),openSolid==0);
        if (now==BLOCKED || now!=WAIT && now.item()==Items.AIR) { mark(i,SKIPPED); return; }
        // Came here for this very block and it still didn't work, so this spot is no good after all.
        if (lastFor==i && feet().equals(lastAt)) tried.add(lastAt);
        else if (lastFor!=i) tried.clear();
        if (++visits[i]>6) { mark(i,SKIPPED); return; }
        cleaning=false;
        bound=i;
        if (airborne() && !owner.getAbilities().flying) tookOff=true;
        walker.begin(c,spotFor(i));
        status="Finding a way";
    }
    /**
     * Route goal for a block: any place where the same search as the real click finds a valid one. Places outside the
     * build are preferred, so walls don't close around the player, and so are places not at the very end of reach.
     */
    private RouteSearch.Goal spotFor(int i) {
        var pos=cells.get(i).pos();
        var middle=Vec3d.ofCenter(pos);
        double height=owner.getStandingEyeHeight(), reach=reach();
        boolean flying=airborne();
        // Other blocks of this layer around here: a place that also reaches those saves walking.
        var others=new ArrayList<Vec3d>();
        for (int j=cursor;j<marks.length && others.size()<200;j++) {
            var p=cells.get(j).pos();
            if (p.getY()>pos.getY()) break;
            if (open(j) && !dependent[j] && p.getSquaredDistance(pos)<64) others.add(Vec3d.ofCenter(p));
        }
        int plenty=Math.min(12,others.size());
        return new RouteSearch.Goal() {
            @Override public double distance(BlockPos p) {
                double away=Math.sqrt(p.toBottomCenterPos().add(0,height,0).squaredDistanceTo(middle));
                return Math.max(0,away-reach+.5)+Math.max(0,pos.getY()-1-p.getY())*1.5;
            }
            @Override public double finish(RouteSearch.Step s) {
                var p=s.pos();
                if (occupied(p.asLong()) || tried.contains(p) || !aimable(i,s)) return Double.NaN;
                var eye=p.toBottomCenterPos().add(0,height,0);
                double away=eye.distanceTo(middle);
                int serves=0;
                for (var o:others) if (o.squaredDistanceTo(eye)<(reach-.3)*(reach-.3)) serves++;
                double lonely=plenty==0 ? 0 : 6*(1-Math.min(1,serves/(double)plenty));
                return lonely+(occupied(p.up().asLong()) ? 4 : 0)+(away>reach-.6 ? 1 : 0)+(flying || outside(p) ? 0 : 3);
            }
        };
    }
    private BlockPos feet() { return BlockPos.ofFloored(owner.getX(),owner.getY()+.1,owner.getZ()); }
    double reach() { return owner.getBlockInteractionRange(); }
    private boolean onPillar() { return !scaffold.isEmpty() && scaffold.contains(feet().down()); }
    /** Would a click from this standing spot place the block exactly as planned? */
    private boolean aimable(int i,RouteSearch.Step at) {
        var cell=cells.get(i);
        var pos=cell.pos();
        var stand=at.pos();
        var eye=new Vec3d(stand.getX()+.5,at.y()+owner.getStandingEyeHeight(),stand.getZ()+.5);
        double reach=reach();
        if (distance(pos,eye)>(reach+.9)*(reach+.9)) return false;
        var step=step(i,cell,world.getBlockState(pos),openSolid==0);
        if (step==WAIT || step==BLOCKED || step.item()==Items.AIR) return false;
        if (!step.bucket() && (pos.equals(stand) || pos.equals(stand.up())) && !step.want().getCollisionShape(world,pos).isEmpty()) return false;
        float yaw=owner.getYaw(), pitch=owner.getPitch();
        // Judged as if standing there, not from where the player is now.
        var body=owner.getBoundingBox();
        owner.setBoundingBox(body.offset(0,4096,0));
        try { return find(cell,step,eye,reach-.15,new int[]{CHECK_BUDGET},natural())!=null; }
        finally { owner.setYaw(yaw); owner.setPitch(pitch); owner.setBoundingBox(body); }
    }
    /** No part of the plan is above or below this spot. */
    private boolean outside(BlockPos from) {
        for (int y=from.getY()-1;y<=planTop;y++) if (at.get(BlockPos.asLong(from.getX(),y,from.getZ()))>=0) return false;
        return true;
    }
    /** Blocks that had no valid click while their layer went up may have one now that their neighbours stand. */
    private void retryLayers(int from,int to) {
        for (int i=0;i<marks.length;i++) {
            int y=cells.get(i).pos().getY();
            if (y>to) break;
            if (marks[i]!=SKIPPED || y<from || dependent[i] || !supported(i)) continue;
            attempts[i]=visits[i]=0;
            mark(i,TODO);
            cursor=Math.min(cursor,i);
        }
    }

    // ---------------------------------------------------------------- spare blocks to climb and bridge with

    private final Map<Item,Integer> needed=new HashMap<>();
    private long neededAt=-100;
    /** How many of this item are carried beyond what the build still takes. */
    int surplus(Item item) {
        if (item==Items.AIR) return 0;
        if (ticks-neededAt>=20) {
            neededAt=ticks;
            needed.clear();
            for (int i=0;i<marks.length;i++) if (marks[i]==TODO || marks[i]==SKIPPED) needed.merge(cells.get(i).item(),1,Integer::sum);
        }
        int have=-needed.getOrDefault(item,0);
        for (int s=0;s<(hotbarOnly() ? 9 : 36);s++) if (owner.getInventory().getStack(s).isOf(item)) have+=owner.getInventory().getStack(s).getCount();
        return have;
    }
    /** Plain blocks that can also be taken away again in a moment: stone only with a pickaxe at hand. */
    boolean climbable(ItemStack stack) {
        return Navigator.plain(world,stack) && Navigator.removal(owner,world,stack,hotbarOnly() ? 9 : 36)<=65;
    }
    int spares() {
        if (plan.creative()) return 0;
        int n=0;
        var seen=new HashSet<Item>();
        for (int s=0;s<(hotbarOnly() ? 9 : 36);s++) {
            var stack=owner.getInventory().getStack(s);
            if (seen.add(stack.getItem()) && climbable(stack)) n+=Math.max(0,surplus(stack.getItem()));
        }
        return n;
    }
    /** Only its own pillars and bridges may be mined: never the build, and never the world around it. */
    private double removable(BlockPos pos,BlockState state) { return scaffold.contains(pos) ? .4 : Double.POSITIVE_INFINITY; }
    /** A door or gate that only has to be opened or closed by hand to match the plan. */
    private boolean ajar(BlockState have,BlockState want) {
        return have.getBlock()==want.getBlock() && RouteSearch.door(want) && want.contains(Properties.OPEN) &&
            have.get(Properties.OPEN)!=want.get(Properties.OPEN) && matches(have.with(Properties.OPEN,want.get(Properties.OPEN)),want);
    }
    /** Doors that were walked through and left the wrong way. */
    private List<BlockPos> doorsToSet() {
        var out=new ArrayList<BlockPos>();
        for (int i=0;i<marks.length;i++) {
            var cell=cells.get(i);
            if (!dependent[i] && cell.state().contains(Properties.OPEN) && ajar(world.getBlockState(cell.pos()),cell.state())) out.add(cell.pos());
        }
        return out;
    }
    /** Take the pillars and bridges away again, each from its top, nearest first. False when there is nothing more to do. */
    private boolean cleanUp(MinecraftClient c) {
        scaffold.removeIf(p->world.isChunkLoaded(p.getX()>>4,p.getZ()>>4) && world.getBlockState(p).isReplaceable());
        if (!FieldTools.settings.autoWalk || ++cleanTicks>2400) { cleaning=false; return false; }
        var order=new ArrayList<>(scaffold);
        order.removeAll(abandoned);
        order.removeIf(p->scaffold.contains(p.up()));
        var from=feet();
        order.sort(Comparator.comparingDouble((BlockPos p)->p.getSquaredDistance(from)));
        // Doors last, as removing pillars may need them.
        boolean doors=order.isEmpty() && !reclaim;
        if (doors) { order.addAll(doorsToSet()); order.removeAll(abandoned); }
        if (order.isEmpty()) {
            // What couldn't be reached before may be reachable now that the rest is gone. Look again a couple of times.
            if (!reclaim && !abandoned.isEmpty() && cleanRounds++<2) { abandoned.clear(); poorSpots.clear(); cleanTries=doorTries=0; return true; }
            cleaning=false;
            return false;
        }
        cleaning=true;
        status=doors ? "Closing doors" : "Removing pillars";
        var eye=owner.getEyePos();
        for (var p:order) {
            if (!takeable(feet(),p) || !visible(eye,p)) continue;
            var middle=heart(p);
            boolean under=p.equals(feet().down());
            float yaw=under ? owner.getYaw() : yaw(eye,middle), pitch=under ? 90 : pitch(eye,middle);
            if (natural()) rotator.look(yaw,pitch); else { owner.setYaw(yaw); owner.setPitch(pitch); }
            if (!(owner.raycast(reach(),1f,false) instanceof BlockHitResult hit) || hit.getType()!=HitResult.Type.BLOCK || !hit.getBlockPos().equals(p)) {
                // The view never gets there, for example because something moved in between.
                if (++cleanStall>60) { cleanStall=0; abandoned.add(p); }
                return true;
            }
            cleanStall=0;
            if (doors) {
                if (cooldown>0) return true;
                if (++doorTries>6) { abandoned.add(p); doorTries=0; return true; }
                c.interactionManager.interactBlock(owner,Hand.MAIN_HAND,hit);
                owner.swingHand(Hand.MAIN_HAND);
                cooldown=10;
                return true;
            }
            if (!owner.isOnGround()) return true;
            Navigator.holdTool(c,owner,world,world.getBlockState(p),hotbarOnly() ? 9 : 36);
            mining=true;
            if (c.interactionManager.updateBlockBreakingProgress(p,hit.getSide())) owner.swingHand(Hand.MAIN_HAND);
            return true;
        }
        var p=order.getFirst();
        if (!p.equals(cleanFor)) { cleanFor=p; cleanTries=0; poorSpots.clear(); }
        // Standing here nothing could be reached, so the next walk has to end somewhere else.
        else poorSpots.add(feet().asLong());
        if (++cleanTries>8) { abandoned.add(p); return true; }
        double height=owner.getStandingEyeHeight();
        bound=-1;
        walker.begin(c,new RouteSearch.Goal() {
            @Override public double distance(BlockPos q) {
                double best=Double.MAX_VALUE;
                for (var p:order) best=Math.min(best,q.getSquaredDistance(p));
                return Math.max(0,Math.sqrt(best)-3);
            }
            @Override public double finish(RouteSearch.Step s) {
                if (poorSpots.contains(s.pos().asLong())) return Double.NaN;
                var view=new Vec3d(s.pos().getX()+.5,s.y()+height,s.pos().getZ()+.5);
                for (var p:order) if (takeable(s.pos(),p) && visible(view,p)) return 0;
                return Double.NaN;
            }
        });
        return true;
    }
    /** Breaking it from here neither undermines the player's own pillar nor ends in a long fall. */
    private boolean takeable(BlockPos feet,BlockPos p) {
        if (p.getX()!=feet.getX() || p.getZ()!=feet.getZ() || p.getY()>=feet.getY()) {
            // From up on the build it may be the only way down, so come down along it first.
            if (!scaffold.contains(p) || feet.getY()<=p.getY()) return true;
            int base=p.getY();
            while (p.getY()-base<64 && (scaffold.contains(p.withY(base-1)) || world.getBlockState(p.withY(base-1)).isReplaceable())) base--;
            return feet.getY()-base<=3;
        }
        if (p.getY()!=feet.getY()-1) return false;
        for (int y=1;y<=3;y++) if (!world.getBlockState(p.down(y)).getCollisionShape(world,p.down(y)).isEmpty()) return true;
        return false;
    }
    /** The middle of what can be clicked there, which for a door is its thin panel. */
    private Vec3d heart(BlockPos p) {
        var shape=world.getBlockState(p).getOutlineShape(world,p);
        return shape.isEmpty() ? Vec3d.ofCenter(p) : shape.getBoundingBox().getCenter().add(p.getX(),p.getY(),p.getZ());
    }
    private boolean visible(Vec3d eye,BlockPos p) {
        var middle=heart(p);
        if (eye.distanceTo(middle)>reach()-.2) return false;
        var ray=world.raycast(new RaycastContext(eye,middle,RaycastContext.ShapeType.OUTLINE,RaycastContext.FluidHandling.NONE,owner));
        return ray.getType()==HitResult.Type.BLOCK && ray.getBlockPos().equals(p);
    }
    /** The closest of the eight movement key directions, as (forward+1)*4+(left+1). Positive angles are to the right. */
    static int keys(float turn) {
        int octant=Math.floorMod(Math.round(turn/45),8);
        int forward=octant==0 || octant==1 || octant==7 ? 1 : octant==2 || octant==6 ? 0 : -1;
        int side=octant==0 || octant==4 ? 0 : octant<4 ? -1 : 1;
        return (forward+1)*4+side+1;
    }

    /** True where an unfinished plan block with a collision shape still has to go: don't stand there. */
    private boolean occupied(long pos) {
        int i=at.get(pos);
        if (i<0 || marks[i]==DONE || marks[i]==SKIPPED || fluid[i]) return false;
        var cell=cells.get(i);
        return !cell.state().getCollisionShape(world,cell.pos()).isEmpty();
    }

    /** Cells near a point that still differ from the plan, for the ghost preview. */
    List<Cell> ghost(BlockPos around,int radius,int limit) {
        if (plan==null || world==null && MinecraftClient.getInstance().world==null) return List.of();
        long now=System.nanoTime();
        if (now-ghostAt<250_000_000L && around.equals(ghostAround)) return ghostCache;
        ghostAt=now;
        ghostAround=around;
        ghostCache=scanGhost(around,radius,limit);
        return ghostCache;
    }
    private List<Cell> ghostCache=List.of();
    private BlockPos ghostAround;
    private long ghostAt;
    private List<Cell> scanGhost(BlockPos around,int radius,int limit) {
        var level=world!=null ? world : MinecraftClient.getInstance().world;
        var out=new ArrayList<Cell>();
        int r=radius>>4;
        int cx=around.getX()>>4, cy=around.getY()>>4, cz=around.getZ()>>4;
        long limit2=(long)radius*radius;
        for (int sy=cy-r;sy<=cy+r;sy++) for (int sx=cx-r;sx<=cx+r;sx++) for (int sz=cz-r;sz<=cz+r;sz++) {
            int[] indexes=sections.get(ChunkSectionPos.asLong(sx,sy,sz));
            if (indexes==null) continue;
            for (int i:indexes) {
                if (marks[i]==DONE || marks[i]==SKIPPED) continue;
                var cell=cells.get(i);
                if (cell.pos().getSquaredDistance(around)>limit2 || matches(level.getBlockState(cell.pos()),cell.state())) continue;
                out.add(cell);
                if (out.size()>=limit) return out;
            }
        }
        return out;
    }

    /** Same block, and every property that placement controls agrees. Neighbour-driven shapes are ignored. */
    boolean matches(BlockState have,BlockState want) {
        if (have==want) return true;
        if (have.getBlock()!=want.getBlock()) return false;
        for (var p:want.getProperties()) {
            if (derived.computeIfAbsent(p,q->q==Properties.CHEST_TYPE || DERIVED.contains(q.getName()))) continue;
            if (!have.get(p).equals(want.get(p))) return false;
        }
        return true;
    }
    /** Parts that appear when their base is placed: door and plant tops, bed heads, piston heads, flowing fluid. */
    static boolean dependent(BlockState s) {
        return s.getOrEmpty(Properties.DOUBLE_BLOCK_HALF).orElse(null)==DoubleBlockHalf.UPPER ||
            s.getOrEmpty(Properties.BED_PART).orElse(null)==BedPart.HEAD ||
            s.getBlock() instanceof PistonHeadBlock || s.isOf(Blocks.MOVING_PISTON) ||
            (s.getBlock() instanceof FluidBlock && s.get(FluidBlock.LEVEL)!=0);
    }
    /** Blocks that react to a click instead of accepting a placement against them. */
    static boolean interactive(BlockState s) {
        var b=s.getBlock();
        return b instanceof BlockWithEntity || b instanceof DoorBlock || b instanceof TrapdoorBlock ||
            b instanceof FenceGateBlock || b instanceof ButtonBlock || b instanceof LeverBlock ||
            b instanceof AbstractRedstoneGateBlock || b instanceof CraftingTableBlock || b instanceof AnvilBlock ||
            b instanceof NoteBlock || b instanceof CakeBlock || b instanceof StonecutterBlock || b instanceof GrindstoneBlock ||
            b instanceof LoomBlock || b instanceof CartographyTableBlock || b instanceof ComposterBlock ||
            b instanceof AbstractCauldronBlock || b instanceof FlowerPotBlock || b instanceof RespawnAnchorBlock ||
            b instanceof RedstoneWireBlock || b instanceof DragonEggBlock || b instanceof SweetBerryBushBlock ||
            b instanceof CaveVines || b instanceof AbstractCandleBlock || b instanceof CandleCakeBlock;
    }
}
