package dev.foundation.game;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.registry.tag.TagKey;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.*;
import net.minecraft.world.World;
import net.minecraft.world.biome.Biome;
import net.minecraft.world.chunk.ChunkStatus;
import net.minecraft.world.gen.chunk.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.gen.chunk.placement.SpreadType;
import net.minecraft.world.gen.chunk.placement.StructurePlacement.FrequencyReductionMethod;

/**
 * Finds generated structures near the player, so the Base Finder can ignore blocks that the world made itself.
 * <ul>
 * <li><b>Exact</b>: in a singleplayer world, reads the real structure starts from the integrated server's loaded chunks.</li>
 * <li><b>Seed</b>: with a seed (the singleplayer seed, or one typed into settings), predicts where each structure type
 * may start with the game's own placement code, then checks the biome where the client has that chunk loaded.</li>
 * <li><b>Signatures</b>: blocks seen in loaded chunks, such as monster spawners (dungeons) and trial spawners.
 * Dungeons are features, not structures: their position depends on terrain and caves, so a seed alone can't place them.</li>
 * </ul>
 */
final class StructureDetector {
    enum Status {
        EXACT("Exact"), SEEN("Seen"), LIKELY("Likely"), POSSIBLE("Possible");
        final String title;
        Status(String title) { this.title=title; }
    }
    /** One structure. {@code box} is what the Base Finder ignores. */
    record Site(String id, String name, BlockBox box, Status status) {
        BlockPos center() { return box.getCenter(); }
    }
    /**
     * Vanilla random-spread structure sets. Values follow the game's data pack: spacing and separation in chunks,
     * salt, and the frequency where a set is thinned out. {@code half} and {@code minY..maxY} size the box drawn
     * around a predicted start, since only exact mode knows the real one. {@code sampleY} is where the biome is checked.
     */
    record Kind(String id, String name, RegistryKey<World> dimension, int spacing, int separation, int salt, SpreadType spread,
                float frequency, FrequencyReductionMethod reduction, int half, int minY, int maxY, int sampleY) {
        RandomSpreadStructurePlacement placement() {
            return new RandomSpreadStructurePlacement(Vec3i.ZERO,reduction,frequency,salt,Optional.empty(),spacing,separation,spread);
        }
        /** Biome tags this kind may start in. Variants (village types, ocean ruins) have one tag each. Empty: no check. */
        List<TagKey<Biome>> biomes() {
            List<String> names=switch (id) {
                case "village_plains" -> List.of("village_plains","village_desert","village_savanna","village_snowy","village_taiga");
                case "ocean_ruin_cold" -> List.of("ocean_ruin_cold","ocean_ruin_warm");
                case "shipwreck" -> List.of("shipwreck","shipwreck_beached");
                case "fortress" -> List.of("nether_fortress","bastion_remnant");
                case "ruined_portal" -> List.of();
                default -> List.of(id);
            };
            return names.stream().map(n->TagKey.of(RegistryKeys.BIOME,Identifier.ofVanilla("has_structure/"+n))).toList();
        }
    }
    private static final SpreadType L=SpreadType.LINEAR, T=SpreadType.TRIANGULAR;
    private static final FrequencyReductionMethod D=FrequencyReductionMethod.DEFAULT;
    static final List<Kind> KINDS=List.of(
        new Kind("village_plains","Village",World.OVERWORLD,34,8,10387312,L,1,D,72,40,140,64),
        new Kind("desert_pyramid","Desert pyramid",World.OVERWORLD,32,8,14357617,L,1,D,16,40,120,64),
        new Kind("igloo","Igloo",World.OVERWORLD,32,8,14357618,L,1,D,12,20,120,64),
        new Kind("jungle_temple","Jungle temple",World.OVERWORLD,32,8,14357619,L,1,D,16,50,130,64),
        new Kind("swamp_hut","Swamp hut",World.OVERWORLD,32,8,14357620,L,1,D,10,50,100,64),
        new Kind("pillager_outpost","Pillager outpost",World.OVERWORLD,32,8,165745296,L,.2f,FrequencyReductionMethod.LEGACY_TYPE_1,24,50,140,64),
        new Kind("ocean_monument","Ocean monument",World.OVERWORLD,32,5,10387313,T,1,D,32,30,70,50),
        new Kind("woodland_mansion","Woodland mansion",World.OVERWORLD,80,20,10387319,T,1,D,48,50,130,64),
        new Kind("ruined_portal","Ruined portal",World.OVERWORLD,40,15,34222645,L,1,D,16,-40,130,64),
        new Kind("shipwreck","Shipwreck",World.OVERWORLD,24,4,165745295,L,1,D,20,20,80,50),
        new Kind("ocean_ruin_cold","Ocean ruins",World.OVERWORLD,20,8,14357621,L,1,D,24,20,70,50),
        new Kind("ancient_city","Ancient city",World.OVERWORLD,24,8,20083232,L,1,D,104,-64,-10,-51),
        new Kind("trail_ruins","Trail ruins",World.OVERWORLD,34,8,83469867,L,1,D,24,-10,90,50),
        new Kind("trial_chambers","Trial chambers",World.OVERWORLD,34,12,94251327,L,1,D,56,-60,0,-30),
        new Kind("fortress","Fortress or bastion",World.NETHER,27,4,30084232,L,1,D,96,20,120,64),
        new Kind("end_city","End city",World.END,20,11,10387313,T,1,D,48,40,160,64));

    private static final int SEED_REFRESH=200, EXACT_REFRESH=100, SIGNATURES=256;
    private final Map<BlockPos,Site> signatures=new LinkedHashMap<>();
    private List<Site> predicted=List.of(), exact=List.of();
    private CompletableFuture<List<Site>> pending;
    private ClientWorld world;
    private BlockPos center;
    private long ticks, lastSeed, lastExact;
    private int lastRadius;
    private Long seedUsed;
    /** All sites, nearest first. Changes only when {@link #version} does. */
    List<Site> sites=List.of();
    /** Bumped whenever {@link #sites} changes, so the Base Finder knows to rescan. */
    int version;
    /** Where the seed came from, for the panel. */
    String source="No seed";

    void clear() {
        signatures.clear();
        predicted=exact=sites=List.of();
        pending=null;
        world=null;
        center=null;
        seedUsed=null;
        source="No seed";
        version++;
    }

    /** A typed seed: a number, or text hashed the way the game hashes it on the Create World screen. */
    static OptionalLong parseSeed(String text) {
        if (text==null || text.isBlank()) return OptionalLong.empty();
        var t=text.strip();
        try { return OptionalLong.of(Long.parseLong(t)); }
        catch (NumberFormatException ex) { return OptionalLong.of(t.hashCode()); }
    }

    /** Start chunks of every kind for this dimension whose region overlaps {@code radius} chunks around {@code at}. */
    static List<ChunkPos> starts(Kind kind,long seed,ChunkPos at,int radius) {
        var placement=kind.placement();
        var out=new ArrayList<ChunkPos>();
        int rx0=Math.floorDiv(at.x-radius,kind.spacing()), rx1=Math.floorDiv(at.x+radius,kind.spacing());
        int rz0=Math.floorDiv(at.z-radius,kind.spacing()), rz1=Math.floorDiv(at.z+radius,kind.spacing());
        for (int rx=rx0;rx<=rx1;rx++) for (int rz=rz0;rz<=rz1;rz++) {
            var start=placement.getStartChunk(seed,rx*kind.spacing(),rz*kind.spacing());
            if (kind.frequency()<1 && !placement.applyFrequencyReduction(start.x,start.z,seed)) continue;
            if (Math.abs(start.x-at.x)>radius || Math.abs(start.z-at.z)>radius) continue;
            out.add(start);
        }
        return out;
    }

    /** True when the Base Finder should ignore this block: it lies inside a known structure. */
    boolean covers(BlockPos pos) {
        for (var s:sites) if (s.box().contains(pos)) return true;
        return false;
    }
    /** Sites overlapping a box, so a 16-cube section checks only the few structures that can touch it. */
    List<Site> within(BlockBox area) {
        List<Site> out=null;
        for (var s:sites) if (s.box().intersects(area)) { if (out==null) out=new ArrayList<>(2); out.add(s); }
        return out==null ? List.of() : out;
    }
    Site at(BlockPos pos) {
        for (var s:sites) if (s.box().contains(pos)) return s;
        return null;
    }

    /**
     * Called by the Base Finder for blocks that mark a structure. A spawner surrounded by its room is a dungeon;
     * trial spawners and vaults are trial chambers. Seen sites stay until the world changes.
     */
    void signature(BlockPos pos,BlockState state) {
        if (signatures.size()>=SIGNATURES || signatures.containsKey(pos)) return;
        for (var s:signatures.values()) if (s.box().contains(pos)) return;
        Site site;
        if (state.isOf(Blocks.SPAWNER))
            site=new Site("dungeon","Dungeon",new BlockBox(pos.getX()-5,pos.getY()-1,pos.getZ()-5,pos.getX()+5,pos.getY()+4,pos.getZ()+5),Status.SEEN);
        else if (state.isOf(Blocks.TRIAL_SPAWNER) || state.isOf(Blocks.VAULT))
            site=new Site("trial_chambers","Trial chambers",new BlockBox(pos.getX()-24,pos.getY()-12,pos.getZ()-24,pos.getX()+24,pos.getY()+12,pos.getZ()+24),Status.SEEN);
        else return;
        signatures.put(pos.toImmutable(),site);
        rebuild();
    }

    void tick(MinecraftClient c,Settings s) {
        if (world!=c.world) clear();
        if (!s.structures || c.world==null || c.player==null) {
            if (!sites.isEmpty()) { predicted=exact=List.of(); signatures.clear(); rebuild(); }
            return;
        }
        world=c.world;
        ticks++;
        var feet=c.player.getBlockPos();
        boolean moved=center==null || center.getSquaredDistance(feet)>64*64 || lastRadius!=s.structureRange;
        // Exact: ask the integrated server, on its own thread, for the structures in chunks it already has.
        var server=c.getServer();
        if (server!=null && s.exactStructures) {
            if (pending!=null && pending.isDone()) {
                exact=pending.getNow(List.of());
                pending=null;
                rebuild();
            }
            if (pending==null && (moved || ticks-lastExact>=EXACT_REFRESH)) {
                lastExact=ticks;
                var key=world.getRegistryKey();
                var here=new ChunkPos(feet);
                int radius=s.structureRange>>4;
                pending=server.submit(()->{
                    var level=server.getWorld(key);
                    return level==null ? List.<Site>of() : exactSites(level,here,radius);
                });
            }
        } else if (!exact.isEmpty()) { exact=List.of(); rebuild(); }
        // Seed: predict starts for each kind in this dimension.
        var seed=server!=null ? OptionalLong.of(server.getOverworld().getSeed()) : parseSeed(s.seed);
        source=server!=null ? (s.exactStructures ? "Singleplayer · exact" : "Singleplayer seed") : seed.isPresent() ? "Typed seed" : "No seed";
        boolean seedChanged=!Objects.equals(seedUsed,seed.isPresent() ? seed.getAsLong() : null);
        if (moved || seedChanged || ticks-lastSeed>=SEED_REFRESH) {
            lastSeed=ticks;
            center=feet;
            lastRadius=s.structureRange;
            seedUsed=seed.isPresent() ? seed.getAsLong() : null;
            predicted=seed.isPresent() ? predict(world,seed.getAsLong(),feet,s.structureRange) : List.of();
            rebuild();
        }
    }

    private static List<Site> predict(ClientWorld world,long seed,BlockPos feet,int range) {
        var out=new ArrayList<Site>();
        var at=new ChunkPos(feet);
        int radius=(range>>4)+2;
        var dimension=world.getRegistryKey();
        for (var kind:KINDS) {
            if (!kind.dimension().equals(dimension)) continue;
            for (var start:starts(kind,seed,at,radius)) {
                int x=start.getStartX()+8, z=start.getStartZ()+8;
                Status status=Status.POSSIBLE;
                if (world.isChunkLoaded(start.x,start.z)) {
                    var biome=world.getBiome(new BlockPos(x,kind.sampleY(),z));
                    var registry=world.getRegistryManager().getOrThrow(RegistryKeys.BIOME);
                    // Biomes come with the chunk; tags come with the registry sync. Tags the client doesn't know can't rule a start out.
                    var known=kind.biomes().stream().filter(tag->registry.getOptional(tag).isPresent()).toList();
                    if (!known.isEmpty()) {
                        if (known.stream().noneMatch(biome::isIn)) continue;
                        status=Status.LIKELY;
                    }
                }
                var box=new BlockBox(x-kind.half(),kind.minY(),z-kind.half(),x+kind.half(),kind.maxY(),z+kind.half());
                out.add(new Site(kind.id(),kind.name(),box,status));
            }
        }
        return out;
    }
    /** Runs on the server thread. Only chunks the server already has are read; nothing is generated. */
    private static List<Site> exactSites(ServerWorld level,ChunkPos at,int radius) {
        var registry=level.getRegistryManager().getOrThrow(RegistryKeys.STRUCTURE);
        var seen=new HashSet<Long>();
        var out=new ArrayList<Site>();
        var manager=level.getChunkManager();
        for (int dx=-radius;dx<=radius;dx++) for (int dz=-radius;dz<=radius;dz++) {
            var chunk=manager.getWorldChunk(at.x+dx,at.z+dz);
            if (chunk==null) continue;
            for (var entry:chunk.getStructureReferences().entrySet()) {
                for (long ref:entry.getValue()) {
                    var structure=entry.getKey();
                    var id=registry.getId(structure);
                    long key=ref*31+(id==null ? 0 : id.hashCode());
                    if (!seen.add(key)) continue;
                    var holder=manager.getChunk(ChunkPos.getPackedX(ref),ChunkPos.getPackedZ(ref),ChunkStatus.STRUCTURE_STARTS,false);
                    if (holder==null) continue;
                    var start=holder.getStructureStart(structure);
                    if (start==null || !start.hasChildren()) continue;
                    String path=id==null ? "structure" : id.getPath();
                    out.add(new Site(path,title(path),start.getBoundingBox(),Status.EXACT));
                }
            }
        }
        return out;
    }
    static String title(String path) {
        var words=path.replace('_',' ');
        return Character.toUpperCase(words.charAt(0))+words.substring(1);
    }

    private void rebuild() {
        var all=new ArrayList<Site>(exact);
        all.addAll(signatures.values());
        // A prediction is dropped when an exact or seen site of the same family already covers its center.
        for (var p:predicted) {
            boolean known=false;
            for (var s:all) if (s.box().contains(p.center()) && family(s.id()).equals(family(p.id()))) { known=true; break; }
            if (!known) all.add(p);
        }
        if (center!=null) {
            var from=center;
            all.sort(Comparator.comparingDouble(s->s.center().getSquaredDistance(from)));
        }
        if (!all.equals(sites)) { sites=List.copyOf(all); version++; }
    }
    /** Structure variants share a family: a seen "village_desert" confirms a predicted "village_plains". */
    static String family(String id) {
        for (var f:List.of("village","ocean_ruin","ruined_portal","shipwreck")) if (id.startsWith(f)) return f;
        // Structure ids that differ from their structure set's name.
        return switch (id) {
            case "bastion_remnant" -> "fortress";
            case "jungle_pyramid" -> "jungle_temple";
            case "monument" -> "ocean_monument";
            case "mansion" -> "woodland_mansion";
            default -> id;
        };
    }
}