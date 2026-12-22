package dev.foundation.game;

import java.util.*;
import net.minecraft.block.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.registry.Registries;
import net.minecraft.state.property.Properties;
import net.minecraft.util.math.*;
import net.minecraft.world.LightType;
import net.minecraft.world.chunk.ChunkStatus;
import static dev.foundation.game.Settings.*;

/**
 * Scans the sections that your client has already loaded. Nothing is requested from the server.
 * A sweep visits nearby 16 x 16 x 16 sections first. Between sweeps the scanner idles, and sections
 * where a block changed are rescanned right away instead of waiting for the next sweep.
 */
final class Finder {
    /**
     * One result. {@code sections} counts how many scanned sections were merged into it and {@code score}
     * is the strongest single-section score (points for bases, cells for amethyst).
     */
    record Discovery(boolean crystal, BlockPos pos, Block icon, int count, String title, String detail,
                     int sections, int score) {
        Discovery(boolean crystal, BlockPos pos, Block icon, int count, String title, String detail) {
            this(crystal,pos,icon,count,title,detail,1,count);
        }
    }
    private record Type(Kind kind, boolean bud, boolean growth) {}
    private static final int MAX_DIRTY=512, DIRTY_PER_TICK=4, VISIBLE_LIMIT=48;
    private final Map<Block,Type> types=new IdentityHashMap<>();
    private final Map<BlockPos,List<Discovery>> results=new HashMap<>();
    private final ArrayDeque<BlockPos> sections=new ArrayDeque<>();
    private final Set<BlockPos> dirty=new LinkedHashSet<>();
    private ClientWorld world;
    private BlockPos center;
    private int idle, refresh, radius;
    private boolean stale=true;
    List<Discovery> visible=List.of();

    static final class Evidence {
        private final EnumMap<Kind,Integer> counts=new EnumMap<>(Kind.class);
        private int active, total;
        private long occupied, geode, buds, growth, lit;
        private Block example, mineral;
        private BlockPos first, crystal;
        void add(BlockPos pos, Block block, Kind kind, boolean powered, boolean bud, boolean growing, int light, Settings s, double d2) {
            int cell=((pos.getX()&15)>>2) | ((pos.getZ()&12)) | ((pos.getY()&12)<<2);
            long mask=1L<<cell;
            if (s.crystals && d2<=s.crystalRange*s.crystalRange && (bud || growing || kind==Kind.Geode)) {
                if (kind==Kind.Geode) geode|=mask;
                if (bud) buds|=mask;
                if (growing) growth|=mask;
                if (light>0 && (bud || growing)) lit|=mask;
                if (crystal==null || growing) { crystal=pos; mineral=block; }
            }
            if (!s.bases || !s.filters.contains(kind) || d2>s.range*s.range) return;
            if (first==null || kind==Kind.Containers) { first=pos; example=block; }
            counts.merge(kind,1,Integer::sum);
            occupied|=mask;
            total++;
            if (powered || growing) active++;
        }
        int count(Kind k) { return counts.getOrDefault(k,0); }
        int score(Mode mode) {
            int stores=count(Kind.Containers), machines=count(Kind.Machinery), wires=count(Kind.Redstone);
            int work=count(Kind.Workstations), growthCount=count(Kind.Growth), rocks=count(Kind.Geode);
            int classic=3*(stores+work+machines)+2*wires+count(Kind.Lights)+Math.min(2,rocks)+Math.min(4,growthCount);
            return switch(mode) {
                case CLASSIC -> classic;
                case SUS -> 2*counts.size()+Math.min(6,Long.bitCount(occupied))+Math.min(12,stores+machines*2+wires);
                case ACTIVE -> active==0 ? 0 : 4*active+Math.min(8,classic);
                case ANBS -> Long.bitCount(occupied)<2 ? 0 : 2*Long.bitCount(occupied)+Math.min(12,classic)+
                        (growthCount>0 && rocks>0 ? 4 : 0);
            };
        }
        int cells(Method method) {
            return Long.bitCount(switch(method) {
                case BYPASS -> buds|growth;
                case LIGHT -> lit;
                case ANBS -> geode!=0 && growth!=0 ? (geode|growth|buds) : 0;
            });
        }
        List<Discovery> finish(Settings s) {
            var found=new ArrayList<Discovery>(2);
            int points=score(s.mode);
            if (first!=null && counts.size()>=s.variety && points>=s.threshold) {
                StringJoiner details=new StringJoiner("  ");
                counts.forEach((kind,n)->{
                    String name=kind.name().toLowerCase(Locale.ROOT);
                    if (n==1 && name.endsWith("s")) name=name.substring(0,name.length()-1);
                    details.add(n+" "+name);
                });
                found.add(new Discovery(false,first,example,total,s.mode.title+" • "+points+" pts",details.toString(),1,points));
            }
            int cells=cells(s.method);
            if (crystal!=null && cells>=s.minimumCells) {
                found.add(new Discovery(true,crystal,mineral,cells,"Amethyst • "+s.method.title,
                    Long.bitCount(geode)+" geode  "+Long.bitCount(buds)+" budding  "+Long.bitCount(growth)+" growth cells",1,cells));
            }
            return found;
        }
    }

    static Kind classify(String id) {
        if (id.endsWith("shulker_box") || id.endsWith("_chest") || id.endsWith("_shelf") || id.equals("chest") || id.equals("barrel")) return Kind.Containers;
        if (id.endsWith("_bed") || id.endsWith("_anvil")) return Kind.Workstations;
        if (id.endsWith("amethyst_bud") || id.equals("amethyst_cluster")) return Kind.Growth;
        return switch(id) {
            case "hopper","dispenser","dropper","crafter","furnace","smoker","blast_furnace","piston","sticky_piston","observer" -> Kind.Machinery;
            case "redstone_wire","redstone_block","redstone_lamp","comparator","repeater","lever","redstone_torch","redstone_wall_torch","target","daylight_detector","tripwire_hook" -> Kind.Redstone;
            case "amethyst_block","budding_amethyst" -> Kind.Geode;
            case "wheat","beetroots","carrots","potatoes","melon_stem","pumpkin_stem","nether_wart" -> Kind.Growth;
            case "crafting_table","smithing_table","enchanting_table","brewing_stand","anvil","loom","stonecutter","grindstone","beacon" -> Kind.Workstations;
            case "torch","wall_torch","lantern","soul_lantern","sea_lantern","end_rod","soul_torch" -> Kind.Lights;
            default -> null;
        };
    }

    /**
     * Fold results whose anchor blocks lie within {@code radius} blocks of each other into one entry.
     * The input must already be sorted nearest first. The strongest member names the merged entry.
     * A radius of zero turns merging off.
     */
    static List<Discovery> merge(List<Discovery> sorted,int radius) {
        if (radius<=0 || sorted.size()<2) return sorted;
        long limit=(long)radius*radius;
        var merged=new ArrayList<Discovery>(sorted.size());
        for (var next:sorted) {
            int at=-1;
            for (int i=0;i<merged.size();i++) {
                var have=merged.get(i);
                if (have.crystal()==next.crystal() && have.pos().getSquaredDistance(next.pos())<=limit) { at=i; break; }
            }
            if (at<0) merged.add(next);
            else merged.set(at,combine(merged.get(at),next));
        }
        return merged;
    }
    private static Discovery combine(Discovery a,Discovery b) {
        var best=b.score()>a.score() ? b : a;
        return new Discovery(a.crystal(),best.pos(),best.icon(),a.count()+b.count(),best.title(),best.detail(),
            a.sections()+b.sections(),Math.max(a.score(),b.score()));
    }

    private Type type(BlockState state) {
        return types.computeIfAbsent(state.getBlock(),block->{
            String name=Registries.BLOCK.getId(block).getPath();
            return new Type(classify(name),block==Blocks.BUDDING_AMETHYST,name.endsWith("amethyst_bud") || name.equals("amethyst_cluster"));
        });
    }
    void clear() {
        sections.clear();
        results.clear();
        dirty.clear();
        visible=List.of();
        center=null;
        world=null;
        idle=refresh=0;
        stale=true;
    }
    /** Called for every block update the client receives. The enclosing section is rescanned soon. */
    void dirty(ClientWorld level,BlockPos pos) {
        if (level!=world || center==null || dirty.size()>=MAX_DIRTY) return;
        var origin=new BlockPos(pos.getX()&~15,pos.getY()&~15,pos.getZ()&~15);
        if (origin.add(8,8,8).getSquaredDistance(center)<=(radius+24)*(radius+24)) dirty.add(origin);
    }
    private void queue(BlockPos origin, int range) {
        center=origin;
        radius=range;
        var pending=new ArrayList<BlockPos>();
        int n=1+range/16;
        var base=new BlockPos(origin.getX()&~15,origin.getY()&~15,origin.getZ()&~15);
        for (int x=-n;x<=n;x++) for (int z=-n;z<=n;z++) for (int y=-n;y<=n;y++) {
            var start=base.add(x*16,y*16,z*16);
            if (!world.isOutOfHeightLimit(start) && start.add(8,8,8).getSquaredDistance(origin)<=(range+15)*(range+15)) pending.add(start);
        }
        pending.sort(Comparator.comparingDouble(p->p.getSquaredDistance(origin)));
        results.keySet().retainAll(new HashSet<>(pending));
        dirty.retainAll(new HashSet<>(pending));
        sections.clear();
        sections.addAll(pending);
        stale=true;
    }
    private void sample(BlockPos start, Vec3d eye,Settings s) {
        stale|=results.remove(start)!=null;
        var chunk=world.getChunkManager().getChunk(start.getX()>>4,start.getZ()>>4,ChunkStatus.FULL,false);
        if (chunk==null) return;
        var section=chunk.getSection(world.getSectionIndex(start.getY()));
        if (section.isEmpty() || !section.hasAny(st->type(st).kind!=null)) return;
        var evidence=new Evidence();
        for (int i=0;i<4096;i++) {
            int x=i&15,z=(i>>4)&15,y=i>>8;
            var state=section.getBlockState(x,y,z);
            if (state.isAir()) continue;
            var t=type(state);
            if (t.kind==null) continue;
            var pos=start.add(x,y,z);
            boolean active=state.getOrEmpty(Properties.POWERED).orElse(false) ||
                state.getOrEmpty(Properties.LIT).orElse(false) || state.getOrEmpty(Properties.POWER).orElse(0)>0 ||
                state.getOrEmpty(Properties.AGE_7).orElse(0)>0;
            int light=(t.growth || t.bud) ? world.getLightLevel(LightType.BLOCK,pos) : 0;
            evidence.add(pos,state.getBlock(),t.kind,active,t.bud,t.growth,light,s,eye.squaredDistanceTo(Vec3d.ofCenter(pos)));
        }
        var found=evidence.finish(s);
        if (!found.isEmpty()) { results.put(start,found); stale=true; }
    }
    void tick(MinecraftClient c,Settings s) {
        if (world!=c.world) clear();
        if (c.world==null || c.player==null || (!s.bases && !s.crystals)) return;
        world=c.world;
        var eye=c.player.getEyePos();
        var feet=c.player.getBlockPos();
        int range=Math.max(s.bases?s.range:0,s.crystals?s.crystalRange:0);
        // Start a sweep when the person has moved, the range changed, or the idle wait is over.
        boolean moved=center==null || radius!=range || center.getSquaredDistance(feet)>256;
        if (moved || (sections.isEmpty() && ++idle>=s.rescan*20)) {
            queue(feet,range);
            idle=0;
        }
        long end=System.nanoTime()+s.load.nanos;
        int fresh=0;
        for (var it=dirty.iterator();it.hasNext() && fresh<DIRTY_PER_TICK && System.nanoTime()<end;fresh++) {
            var origin=it.next();
            it.remove();
            sample(origin,eye,s);
        }
        for (int i=0;i<16 && !sections.isEmpty() && System.nanoTime()<end;i++) sample(sections.remove(),eye,s);
        if (stale || ++refresh>=4) {
            refresh=0;
            stale=false;
            var nearest=results.values().stream().flatMap(List::stream)
                .filter(d->world.isChunkLoaded(d.pos) && eye.distanceTo(Vec3d.ofCenter(d.pos))<=(d.crystal?s.crystalRange:s.range))
                .sorted(Comparator.comparingDouble(d->d.pos.getSquaredDistance(feet))).toList();
            visible=merge(nearest,s.mergeRadius).stream().limit(VISIBLE_LIMIT).toList();
        }
    }
}
