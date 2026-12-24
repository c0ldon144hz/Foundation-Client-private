package dev.foundation.game;

import java.util.*;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.registry.Registries;
import net.minecraft.util.math.*;
import net.minecraft.world.chunk.ChunkStatus;

/**
 * Highlights clusters of storage and redstone below a chosen height, Y 0 by default. Reads only the chunks the client
 * already has, a few sections each tick, and reads a section again as soon as one of its blocks changes.
 */
final class BaseEsp {
    private static final int CELL=8, VISIBLE_LIMIT=2048, EXPIRY=600, SIGNATURES=-1;
    private static final long NANOS=2_000_000L;
    /** A block that counts: {@code weight} points, storage or redstone. */
    record Hit(BlockPos pos,int weight,boolean storage) {}
    record Cluster(List<Hit> hits,BlockBox box,int storage,int redstone,int score) {
        BlockPos center() { return box.getCenter(); }
    }
    record Mark(BlockPos pos,boolean storage,int edges,int faces) {}
    /** A cluster seen for the first time. {@code seq} only ever grows, so a reader can ask what is new to it. */
    record Find(long seq,Cluster cluster) {}
    private record Scan(Object chunk,long tick,List<Hit> hits,boolean generated) {}

    private final Map<BlockPos,Scan> sections=new HashMap<>();
    private final ArrayDeque<BlockPos> queue=new ArrayDeque<>();
    private final Set<BlockPos> dirty=new LinkedHashSet<>();
    private final Map<BlockState,Integer> types=new IdentityHashMap<>();
    private final List<BlockBox> known=new ArrayList<>();
    private final ArrayDeque<Find> finds=new ArrayDeque<>();
    private ClientWorld world;
    private long ticks, seq;
    private int print, rest;
    private boolean stale, swept;
    List<Cluster> clusters=List.of();
    List<Mark> marks=List.of();

    void clear() {
        sections.clear(); queue.clear(); dirty.clear(); known.clear(); finds.clear();
        clusters=List.of(); marks=List.of(); world=null; rest=0; stale=false;
    }
    /** The number of the latest find, to compare {@link Find#seq} with. */
    long seq() { return seq; }
    Collection<Find> finds() { return finds; }

    // ---------------------------------------------------------------- what counts

    private static int storage(String id) {
        if (id.endsWith("shulker_box")) return 5;
        return switch (id) {
            case "ender_chest" -> 4;
            case "chest","trapped_chest","barrel" -> 3;
            case "hopper","dropper","dispenser","crafter","furnace","smoker","blast_furnace","brewing_stand",
                 "iron_block","gold_block","diamond_block","emerald_block","netherite_block" -> 2;
            default -> 0;
        };
    }
    private static int redstone(String id) {
        return switch (id) {
            case "repeater","comparator","observer","piston","sticky_piston","redstone_block","redstone_lamp" -> 2;
            case "redstone_wire","redstone_torch","redstone_wall_torch","lever","target","daylight_detector","note_block" -> 1;
            default -> 0;
        };
    }
    /** Positive: storage points. Zero: nothing. Below -1: redstone points plus one, negated. -1: a generated structure. */
    static int type(String id) {
        int stored=storage(id);
        if (stored>0) return stored;
        int wired=redstone(id);
        if (wired>0) return -wired-1;
        // Only found, or nearly only, in dungeons, trial chambers, ancient cities and strongholds.
        return switch (id) {
            case "spawner","trial_spawner","vault","reinforced_deepslate","cracked_deepslate_bricks","cracked_deepslate_tiles",
                 "chiseled_tuff_bricks","cracked_stone_bricks","end_portal_frame" -> SIGNATURES;
            default -> 0;
        };
    }
    static int weight(int type) { return type>0 ? type : type<SIGNATURES ? -type-1 : 0; }
    private int typeOf(BlockState state) {
        return types.computeIfAbsent(state,s->type(Registries.BLOCK.getId(s.getBlock()).getPath()));
    }
    /** Is this block one that a cluster is made of? Base Hunt never mines one. */
    boolean counts(BlockState state) { return weight(typeOf(state))>0; }

    // ---------------------------------------------------------------- clusters

    /** Blocks in touching 8 x 8 x 8 cells belong together. Clusters under {@code min} points are dropped. */
    static List<Cluster> cluster(Collection<Hit> hits,int min) {
        var cells=new HashMap<BlockPos,List<Hit>>();
        for (var h:hits) cells.computeIfAbsent(new BlockPos(Math.floorDiv(h.pos().getX(),CELL),Math.floorDiv(h.pos().getY(),CELL),
            Math.floorDiv(h.pos().getZ(),CELL)),k->new ArrayList<>()).add(h);
        var out=new ArrayList<Cluster>();
        while (!cells.isEmpty()) {
            var open=new ArrayDeque<BlockPos>();
            var group=new ArrayList<Hit>();
            var first=cells.keySet().iterator().next();
            group.addAll(cells.remove(first));
            open.add(first);
            while (!open.isEmpty()) {
                var at=open.remove();
                for (int x=-1;x<=1;x++) for (int y=-1;y<=1;y++) for (int z=-1;z<=1;z++) {
                    var next=at.add(x,y,z);
                    var more=cells.remove(next);
                    if (more!=null) { group.addAll(more); open.add(next); }
                }
            }
            int stored=0, wired=0, score=0;
            BlockBox box=null;
            for (var h:group) {
                if (h.storage()) stored++; else wired++;
                score+=h.weight();
                box=box==null ? new BlockBox(h.pos()) : BlockBox.encompass(List.of(box,new BlockBox(h.pos()))).orElse(box);
            }
            if (score>=min) out.add(new Cluster(List.copyOf(group),box,stored,wired,score));
        }
        return out;
    }

    // ---------------------------------------------------------------- scanning

    /** Called for every block update the client receives. */
    void changed(ClientWorld level,BlockPos pos) {
        if (level!=world || dirty.size()>=512) return;
        var origin=new BlockPos(pos.getX()&~15,pos.getY()&~15,pos.getZ()&~15);
        if (sections.containsKey(origin)) dirty.add(origin);
    }
    void tick(MinecraftClient c,Settings s) {
        if (!s.baseEsp || c.world==null || c.player==null) {
            if (world!=null) clear();
            return;
        }
        if (world!=c.world) { clear(); world=c.world; }
        ticks++;
        int now=Objects.hash(s.baseEspRange,s.baseEspY,s.baseEspMin,s.baseEspSkip,s.structures && s.ignoreStructures);
        if (now!=print) { print=now; sections.clear(); queue.clear(); dirty.clear(); rest=0; stale=true; }
        if (queue.isEmpty() && --rest<=0) begin(c,s);
        long end=System.nanoTime()+NANOS;
        for (var it=dirty.iterator();it.hasNext() && System.nanoTime()<end;) {
            var origin=it.next();
            it.remove();
            read(origin,s,true);
        }
        while (!queue.isEmpty() && System.nanoTime()<end) read(queue.remove(),s,false);
        if (stale && (ticks%5==0 || queue.isEmpty())) rebuild(c,s);
        // A sweep that ends with nothing new to draw may still have finds to report.
        else if (swept && queue.isEmpty()) rebuild(c,s);
        swept=!queue.isEmpty();
    }
    private void begin(MinecraftClient c,Settings s) {
        rest=20;
        var at=c.player.getChunkPos();
        int bottom=world.getBottomY()&~15, top=Math.min(s.baseEspY-1,world.getTopYInclusive())&~15;
        var all=new ArrayList<BlockPos>();
        for (int x=-s.baseEspRange;x<=s.baseEspRange;x++) for (int z=-s.baseEspRange;z<=s.baseEspRange;z++)
            for (int y=bottom;y<=top;y+=16) all.add(new BlockPos((at.x+x)<<4,y,(at.z+z)<<4));
        var feet=c.player.getBlockPos();
        all.sort(Comparator.comparingDouble(p->p.add(8,8,8).getSquaredDistance(feet)));
        stale|=sections.keySet().removeIf(p->Math.abs((p.getX()>>4)-at.x)>s.baseEspRange || Math.abs((p.getZ()>>4)-at.z)>s.baseEspRange);
        queue.addAll(all);
    }
    private void read(BlockPos origin,Settings s,boolean force) {
        var chunk=world.getChunkManager().getChunk(origin.getX()>>4,origin.getZ()>>4,ChunkStatus.FULL,false);
        var last=sections.get(origin);
        if (chunk==null) { if (sections.remove(origin)!=null) stale=true; return; }
        if (!force && last!=null && last.chunk()==chunk && ticks-last.tick()<EXPIRY) return;
        var section=chunk.getSection(world.getSectionIndex(origin.getY()));
        var hits=new ArrayList<Hit>();
        boolean generated=false;
        if (!section.isEmpty() && section.hasAny(st->typeOf(st)!=0)) {
            for (int i=0;i<4096;i++) {
                int x=i&15, z=(i>>4)&15, y=i>>8;
                int type=typeOf(section.getBlockState(x,y,z));
                if (type==0) continue;
                if (type==SIGNATURES) generated=true;
                else if (origin.getY()+y<s.baseEspY)
                    hits.add(new Hit(new BlockPos(origin.getX()+x,origin.getY()+y,origin.getZ()+z),weight(type),type>0));
            }
        }
        sections.put(origin,new Scan(chunk,ticks,hits,generated));
        if (last==null ? !hits.isEmpty() || generated : !last.hits().equals(hits) || last.generated()!=generated) stale=true;
    }
    private void rebuild(MinecraftClient c,Settings s) {
        stale=false;
        var generated=new ArrayList<BlockPos>();
        if (s.baseEspSkip) sections.forEach((p,scan)->{ if (scan.generated()) generated.add(p); });
        var sites=s.structures && s.ignoreStructures ? FieldTools.structures.sites : List.<StructureDetector.Site>of();
        var hits=new ArrayList<Hit>();
        sections.forEach((p,scan)->{
            if (scan.hits().isEmpty()) return;
            // Loot in the sections around a spawner or the like belongs to that structure.
            for (var g:generated) if (Math.abs(g.getX()-p.getX())<=16 && Math.abs(g.getZ()-p.getZ())<=16 && Math.abs(g.getY()-p.getY())<=16) return;
            for (var h:scan.hits()) if (sites.stream().noneMatch(site->site.box().contains(h.pos()))) hits.add(h);
        });
        var feet=c.player.getBlockPos();
        var found=new ArrayList<>(cluster(hits,s.baseEspMin));
        found.sort(Comparator.comparingDouble(k->k.center().getSquaredDistance(feet)));
        clusters=List.copyOf(found);
        var drawn=new HashMap<BlockPos,Boolean>();
        for (var k:clusters) for (var h:k.hits()) if (drawn.size()<VISIBLE_LIMIT) drawn.put(h.pos(),h.storage());
        var out=new ArrayList<Mark>(drawn.size());
        drawn.forEach((p,stored)->{
            BlockEsp.Same same=(x,y,z)->stored.equals(drawn.get(new BlockPos(x,y,z)));
            out.add(new Mark(p,stored,BlockEsp.edges(p.getX(),p.getY(),p.getZ(),same),BlockEsp.faces(p.getX(),p.getY(),p.getZ(),same)));
        });
        marks=List.copyOf(out);
        var fresh=new ArrayList<Cluster>();
        for (var k:clusters) if (queue.isEmpty() && remember(known,k.box())) {
            fresh.add(k);
            finds.addLast(new Find(++seq,k));
            while (finds.size()>64) finds.removeFirst();
        }
        if (!fresh.isEmpty() && s.baseEspAlerts) {
            var near=fresh.getFirst();
            Notifications.post(Notifications.Kind.INFO,"Base ESP",describe(near)+" at "+near.center().toShortString()+
                (fresh.size()>1 ? " · "+(fresh.size()-1)+" more" : ""));
        }
    }
    static String describe(Cluster k) { return k.storage()+" storage, "+k.redstone()+" redstone"; }
    /** True when this box is nowhere near one seen before. A cluster that grows as chunks arrive stays the same one. */
    static boolean remember(List<BlockBox> known,BlockBox box) {
        var reach=box.expand(16);
        for (int i=0;i<known.size();i++) if (reach.intersects(known.get(i))) {
            known.set(i,BlockBox.encompass(List.of(known.get(i),box)).orElse(box));
            return false;
        }
        known.add(box);
        return true;
    }
}
