package dev.foundation.game;

import java.util.*;
import net.minecraft.block.*;
import net.minecraft.block.entity.SignBlockEntity;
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
    /** Everything the scan needs to know about one block state, worked out once and cached. */
    private record Type(Kind kind, boolean bud, boolean growth, boolean active, boolean signature) {}
    /** A section's last scan: the chunk object it came from and when. Unchanged sections are not read again. */
    private record Scan(Object chunk, long tick) {}
    private static final int MAX_DIRTY=512, DIRTY_PER_TICK=8, VISIBLE_LIMIT=48, EXPIRY=600;
    private static final Type NONE=new Type(null,false,false,false,false), SIGNATURE=new Type(null,false,false,false,true);
    private final Map<BlockState,Type> types=new IdentityHashMap<>();
    /** Amethyst results per section. Base results are worked out from {@link #evidence} across neighboring sections. */
    private final Map<BlockPos,List<Discovery>> results=new HashMap<>();
    /** Base clues per section, kept so a build that crosses a section edge is scored as one. */
    private final Map<BlockPos,Evidence> evidence=new HashMap<>();
    private final Map<BlockPos,Scan> scanned=new HashMap<>();
    private final ArrayDeque<BlockPos> sections=new ArrayDeque<>();
    private final Set<BlockPos> dirty=new LinkedHashSet<>();
    private ClientWorld world;
    private BlockPos center;
    private int idle, refresh, radius, fingerprint, structureVersion;
    private long ticks, extraAt;
    private Map<BlockPos,Evidence> extra;
    private List<Discovery> baseCache;
    private boolean stale=true, sweeping;
    /** Completed sweeps since the world loaded. The sonar effect pulses when this changes. */
    int sweeps;
    List<Discovery> visible=List.of();

    static final class Evidence {
        private final EnumMap<Kind,Integer> counts=new EnumMap<>(Kind.class);
        private int active, total, extraCells;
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
        boolean hasClues() { return total>0; }
        /** Occupied 4 x 4 x 4 cells, including those of sections folded in by {@link #combine}. */
        int spread() { return Long.bitCount(occupied)+extraCells; }
        /**
         * One section's clues plus its neighbors'. A base that straddles a section edge is scored as a whole,
         * instead of falling short of the threshold on each side. The anchor stays in {@code own}.
         */
        static Evidence combine(Evidence own,Collection<Evidence> near) {
            var e=new Evidence();
            e.first=own.first;
            e.example=own.example;
            for (var x:near) e.fold(x);
            e.fold(own);
            return e;
        }
        private void fold(Evidence x) {
            x.counts.forEach((k,n)->counts.merge(k,n,Integer::sum));
            active+=x.active;
            total+=x.total;
            extraCells+=x.spread();
        }
        int score(Mode mode) {
            int stores=count(Kind.Containers), machines=count(Kind.Machinery), wires=count(Kind.Redstone);
            int work=count(Kind.Workstations), growthCount=count(Kind.Growth), rocks=count(Kind.Geode);
            int classic=3*(stores+work+machines)+2*wires+count(Kind.Lights)+Math.min(2,rocks)+Math.min(4,growthCount)+
                3*count(Kind.Markers)+2*(count(Kind.Mobs)+count(Kind.Activity)+count(Kind.Sounds));
            return switch(mode) {
                case CLASSIC -> classic;
                case CHUNK -> classic+Math.min(12,spread())+2*Math.max(0,counts.size()-1);
                case SUS -> 2*counts.size()+Math.min(6,spread())+Math.min(12,stores+machines*2+wires+count(Kind.Markers)+count(Kind.Activity));
                case ACTIVE -> active==0 ? 0 : 4*active+Math.min(8,classic);
                case ANBS -> spread()<2 ? 0 : 2*Math.min(16,spread())+Math.min(12,classic)+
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
        /** The base result these clues add up to, or null when they fall short. */
        Discovery base(Settings s,int sections) {
            int points=score(s.mode);
            if (first==null || counts.size()<s.variety || points<s.threshold) return null;
            StringJoiner details=new StringJoiner("  ");
            counts.forEach((kind,n)->{
                String name=kind.name().toLowerCase(Locale.ROOT);
                if (n==1 && name.endsWith("s")) name=name.substring(0,name.length()-1);
                details.add(n+" "+name);
            });
            String title=s.mode==Mode.CHUNK ? "Chunk "+(first.getX()>>4)+", "+(first.getZ()>>4) : s.mode.title;
            return new Discovery(false,first,example,total,title+" • "+points+" pts",details.toString(),sections,points);
        }
        List<Discovery> finish(Settings s) {
            var found=new ArrayList<Discovery>(2);
            var base=base(s,1);
            if (base!=null) found.add(base);
            found.addAll(crystals(s));
            return found;
        }
        List<Discovery> crystals(Settings s) {
            var found=new ArrayList<Discovery>(1);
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
        // Valuables kept as blocks are storage too.
        if (id.equals("iron_block") || id.equals("gold_block") || id.equals("diamond_block") || id.equals("emerald_block") || id.equals("netherite_block")) return Kind.Containers;
        if (id.endsWith("_bed") || id.endsWith("_anvil")) return Kind.Workstations;
        if (id.endsWith("_sign") || id.endsWith("_banner") || id.endsWith("_head") || id.endsWith("_skull")) return Kind.Markers;
        if (id.endsWith("amethyst_bud") || id.equals("amethyst_cluster")) return Kind.Growth;
        return switch(id) {
            case "hopper","dispenser","dropper","crafter","furnace","smoker","blast_furnace","piston","sticky_piston","observer" -> Kind.Machinery;
            case "redstone_wire","redstone_block","redstone_lamp","comparator","repeater","lever","redstone_torch","redstone_wall_torch","target","daylight_detector","tripwire_hook" -> Kind.Redstone;
            case "amethyst_block","budding_amethyst" -> Kind.Geode;
            case "wheat","beetroots","carrots","potatoes","melon_stem","pumpkin_stem","nether_wart" -> Kind.Growth;
            case "crafting_table","smithing_table","enchanting_table","brewing_stand","anvil","loom","stonecutter","grindstone","beacon",
                 "cartography_table","fletching_table","composter","cauldron","water_cauldron","lava_cauldron","lectern","respawn_anchor",
                 "jukebox","note_block","conduit","scaffolding","chiseled_bookshelf" -> Kind.Workstations;
            case "torch","wall_torch","lantern","soul_lantern","sea_lantern","end_rod","soul_torch","soul_wall_torch" -> Kind.Lights;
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
        return types.computeIfAbsent(state,st->{
            var block=st.getBlock();
            if (block==Blocks.SPAWNER || block==Blocks.TRIAL_SPAWNER || block==Blocks.VAULT) return SIGNATURE;
            String name=Registries.BLOCK.getId(block).getPath();
            var kind=classify(name);
            boolean bud=block==Blocks.BUDDING_AMETHYST, growth=name.endsWith("amethyst_bud") || name.equals("amethyst_cluster");
            if (kind==null && !bud && !growth) return NONE;
            boolean active=st.getOrEmpty(Properties.POWERED).orElse(false) || st.getOrEmpty(Properties.LIT).orElse(false) ||
                st.getOrEmpty(Properties.POWER).orElse(0)>0 || st.getOrEmpty(Properties.AGE_7).orElse(0)>0 ||
                // Beetroots and nether wart grow through AGE_3, not AGE_7.
                st.getOrEmpty(Properties.AGE_3).orElse(0)>0;
            return new Type(kind,bud,growth,active,false);
        });
    }
    void clear() {
        sections.clear();
        results.clear();
        evidence.clear();
        baseCache=null;
        scanned.clear();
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
        var keep=new HashSet<>(pending);
        results.keySet().retainAll(keep);
        evidence.keySet().retainAll(keep);
        scanned.keySet().retainAll(keep);
        dirty.retainAll(keep);
        sections.clear();
        sections.addAll(pending);
        sweeping=true;
        stale=true;
    }
    /**
     * Scan one section. Unless {@code force} is set, a section whose chunk is unchanged since its last scan is skipped:
     * block changes arrive through {@link #dirty}, and entries expire after {@link #EXPIRY} ticks to pick up light.
     * Distance is applied when results are shown, so cached sections stay valid while the player moves.
     */
    private void sample(BlockPos start,boolean force,Settings s) {
        var chunk=world.getChunkManager().getChunk(start.getX()>>4,start.getZ()>>4,ChunkStatus.FULL,false);
        var last=scanned.get(start);
        if (!force && chunk!=null && last!=null && last.chunk()==chunk && ticks-last.tick()<EXPIRY) return;
        stale|=results.remove(start)!=null;
        stale|=evidence.remove(start)!=null;
        if (chunk==null) { scanned.remove(start); return; }
        scanned.put(start,new Scan(chunk,ticks));
        var section=chunk.getSection(world.getSectionIndex(start.getY()));
        if (section.isEmpty() || !section.hasAny(st->type(st)!=NONE)) return;
        var clues=new Evidence();
        var mutable=new BlockPos.Mutable();
        // Blocks inside a structure the world generated (village, trial chambers, dungeon...) are not a player's base.
        var local=s.structures && s.ignoreStructures ? FieldTools.structures.within(
            new BlockBox(start.getX(),start.getY(),start.getZ(),start.getX()+15,start.getY()+15,start.getZ()+15)) : List.<StructureDetector.Site>of();
        for (int i=0;i<4096;i++) {
            int x=i&15,z=(i>>4)&15,y=i>>8;
            var state=section.getBlockState(x,y,z);
            var t=type(state);
            if (t==NONE) continue;
            mutable.set(start.getX()+x,start.getY()+y,start.getZ()+z);
            if (t.signature) { if (s.structures) FieldTools.structures.signature(mutable.toImmutable(),state); continue; }
            var kind=t.kind;
            if (kind!=null) for (var site:local) if (site.box().contains(mutable)) { kind=null; break; }
            int light=(t.growth || t.bud) ? world.getLightLevel(LightType.BLOCK,mutable) : 0;
            clues.add(mutable.toImmutable(),state.getBlock(),kind,t.active,t.bud,t.growth,light,s,0);
            // A sign someone wrote on is a stronger clue than a blank one: count it twice.
            if (kind==Kind.Markers && world.getBlockEntity(mutable) instanceof SignBlockEntity sign && written(sign))
                clues.add(mutable.toImmutable(),state.getBlock(),kind,false,false,false,0,s,0);
        }
        var found=clues.crystals(s);
        if (!found.isEmpty()) { results.put(start,found); stale=true; }
        if (clues.hasClues()) { evidence.put(start,clues); stale=true; }
    }
    static boolean written(SignBlockEntity sign) {
        for (var side:List.of(sign.getFrontText(),sign.getBackText()))
            for (var line:side.getMessages(false)) if (!line.getString().isBlank()) return true;
        return false;
    }
    void tick(MinecraftClient c,Settings s) {
        if (world!=c.world) clear();
        if (c.world!=null) FieldTools.clues.tick(c.world);
        if (c.world==null || c.player==null || (!s.bases && !s.crystals)) {
            if (world!=null) clear();
            return;
        }
        world=c.world;
        ticks++;
        // Scoring settings changed: cached sections no longer describe what the person asked for.
        int print=Objects.hash(s.bases,s.crystals,s.mode,s.method,s.filters,s.threshold,s.variety,s.minimumCells,
            s.structures,s.ignoreStructures,s.mergeRadius,s.range,s.crystalRange);
        if (print!=fingerprint) { fingerprint=print; scanned.clear(); results.clear(); evidence.clear(); extra=null; stale=true; center=null; }
        // The known structures changed: read every section again on the next sweep, keeping current results until then.
        int known=s.structures && s.ignoreStructures ? FieldTools.structures.version : 0;
        if (known!=structureVersion) { structureVersion=known; scanned.clear(); center=null; }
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
            sample(origin,true,s);
        }
        // Cached sections cost almost nothing, so the sweep only counts the ones it actually reads.
        for (int read=0;read<16 && !sections.isEmpty() && System.nanoTime()<end;) {
            var next=sections.remove();
            int before=scanned.size();
            var last=scanned.get(next);
            sample(next,false,s);
            if (scanned.get(next)!=last || scanned.size()!=before) read++;
        }
        if (sweeping && sections.isEmpty()) { sweeping=false; sweeps++; }
        if (stale || ++refresh>=4) {
            boolean changed=stale;
            refresh=0;
            stale=false;
            // Clues from what the server sends while you play: activity, sounds, mobs, item frames and armor stands.
            var structures=FieldTools.structures;
            boolean skip=s.structures && s.ignoreStructures;
            // Entities and live clues change slowly: gather them twice a second. Base scoring is only redone when
            // a section or those clues changed; in between, only the distance filter below runs again.
            boolean recollect=extra==null || ticks-extraAt>=10;
            if (recollect) { extra=FieldTools.clues.collect(world,c.player,s,p->skip && structures.covers(p)); extraAt=ticks; }
            if (recollect || changed || baseCache==null) {
                var merged=new HashMap<>(evidence);
                extra.forEach((k,v)->merged.merge(k,v,(x,y)->Evidence.combine(x,List.of(y))));
                baseCache=bases(merged,s);
            }
            var all=new ArrayList<Discovery>(baseCache);
            results.values().forEach(all::addAll);
            var nearest=all.stream()
                .filter(d->d.crystal || s.baseBand==0 || Math.abs(d.pos.getY()-feet.getY())<=s.baseBand)
                .filter(d->world.isChunkLoaded(d.pos) && eye.distanceTo(Vec3d.ofCenter(d.pos))<=(d.crystal?s.crystalRange:s.range))
                .sorted(Comparator.comparingDouble(d->d.pos.getSquaredDistance(feet))).toList();
            if (s.mode==Mode.CHUNK) {
                var grouped=new ArrayList<>(nearest.stream().filter(d->!d.crystal()).toList());
                grouped.addAll(merge(nearest.stream().filter(Discovery::crystal).toList(),s.mergeRadius));
                grouped.sort(Comparator.comparingDouble(d->d.pos.getSquaredDistance(feet)));
                visible=grouped.stream().limit(VISIBLE_LIMIT).toList();
            } else visible=merge(nearest,s.mergeRadius).stream().limit(VISIBLE_LIMIT).toList();
        }
    }
    /**
     * Base results across section edges. Each section's clues are scored together with its 26 neighbors', and the
     * result is anchored in whichever section of that neighborhood is strongest on its own, so one base gives one result.
     */
    static List<Discovery> bases(Map<BlockPos,Evidence> evidence,Settings s) {
        var out=new ArrayList<Discovery>();
        if (s.mode==Mode.CHUNK) {
            var columns=new TreeMap<BlockPos,List<Evidence>>();
            evidence.forEach((pos,e)->columns.computeIfAbsent(pos.withY(0),k->new ArrayList<>()).add(e));
            for (var column:columns.values()) {
                column.sort(Comparator.<Evidence>comparingInt(e->e.score(s.mode)).reversed().thenComparing(e->e.first));
                var combined=Evidence.combine(column.getFirst(),column.subList(1,column.size()));
                var result=combined.base(s,column.size());
                if (result!=null) out.add(result);
            }
            return out;
        }
        for (var entry:evidence.entrySet()) {
            var key=entry.getKey();
            var own=entry.getValue();
            int score=own.score(s.mode);
            var near=new ArrayList<Evidence>();
            boolean strongest=true;
            for (int dx=-1;dx<=1 && strongest;dx++) for (int dy=-1;dy<=1 && strongest;dy++) for (int dz=-1;dz<=1;dz++) {
                if (dx==0 && dy==0 && dz==0) continue;
                var at=key.add(dx*16,dy*16,dz*16);
                var other=evidence.get(at);
                if (other==null) continue;
                int theirs=other.score(s.mode);
                if (theirs>score || (theirs==score && at.asLong()<key.asLong())) { strongest=false; break; }
                near.add(other);
            }
            if (!strongest) continue;
            var found=Evidence.combine(own,near).base(s,1+near.size());
            if (found!=null) out.add(found);
        }
        return out;
    }
}
