package dev.foundation.game;

import java.util.*;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.entity.decoration.ArmorStandEntity;
import net.minecraft.entity.decoration.ItemFrameEntity;
import net.minecraft.entity.passive.*;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.*;
import static dev.foundation.game.Settings.Kind;

/**
 * Base clues from what the server sends the client while you play, beyond the blocks of loaded chunks:
 * <ul>
 * <li><b>Activity</b>: block updates from machinery and redstone that keeps changing (clocks, pistons, lamps).</li>
 * <li><b>Sounds</b>: machine and storage sounds (pistons, chests, dispensers, anvils) with their positions.</li>
 * <li><b>Mobs</b>: tamed or named animals, and animals or villagers kept underground or penned in large numbers.</li>
 * <li>Item frames and armor stands, counted as <b>Markers</b> with signs, banners and heads.</li>
 * </ul>
 * Only data the server already sends is read. Nothing is requested, and nothing hidden by the server is uncovered.
 */
final class PacketClues {
    /** Activity and sounds are remembered this long (ticks). */
    static final int ACTIVITY_WINDOW=600, SOUND_WINDOW=1200, MAX_STAMPS=64, MAX_SECTIONS=2048;
    /** Changes this close to you are probably your own doing, so they don't count. */
    static final int OWN_RADIUS=8;
    private static final Set<String> SOUNDS=Set.of(
        "block.piston.extend","block.piston.contract","block.chest.open","block.chest.close","block.barrel.open",
        "block.barrel.close","block.shulker_box.open","block.shulker_box.close","block.ender_chest.open",
        "block.dispenser.dispense","block.dispenser.fail","block.anvil.use","block.anvil.land","block.smithing_table.use",
        "block.enchantment_table.use","block.brewing_stand.brew","block.grindstone.use","block.crafter.craft",
        "block.beacon.activate","block.beacon.ambient","block.lever.click","block.stone_button.click_on",
        "block.wooden_button.click_on","block.note_block.harp","block.respawn_anchor.charge");

    private final Map<BlockPos,ArrayDeque<Long>> activity=new HashMap<>();
    private final Map<BlockPos,Map<String,Long>> sounds=new HashMap<>();
    private final Map<BlockPos,BlockPos> soundAt=new HashMap<>();
    private final Map<Block,Boolean> machines=new IdentityHashMap<>();
    private ClientWorld world;
    private long ticks;

    void clear() {
        activity.clear();
        sounds.clear();
        soundAt.clear();
        world=null;
    }
    void tick(ClientWorld level) {
        if (level!=world) { clear(); world=level; }
        ticks++;
        if (ticks%100==0) {
            activity.values().forEach(q->prune(q,ticks));
            activity.values().removeIf(ArrayDeque::isEmpty);
            sounds.values().forEach(m->m.values().removeIf(t->ticks-t>SOUND_WINDOW));
            sounds.entrySet().removeIf(e->{ boolean gone=e.getValue().isEmpty(); if (gone) soundAt.remove(e.getKey()); return gone; });
        }
    }
    static BlockPos section(BlockPos pos) { return new BlockPos(pos.getX()&~15,pos.getY()&~15,pos.getZ()&~15); }
    private static boolean near(BlockPos a,BlockPos you) { return you!=null && a.getSquaredDistance(you)<=OWN_RADIUS*OWN_RADIUS; }

    /** A block update from the server. Only machinery and redstone count, and not next to you. */
    void blockUpdate(ClientWorld level,BlockPos pos,BlockState state,BlockPos you) {
        if (level!=world || near(pos,you) || !machine(state.getBlock())) return;
        var key=section(pos);
        if (!activity.containsKey(key) && activity.size()>=MAX_SECTIONS) return;
        var q=activity.computeIfAbsent(key,k->new ArrayDeque<>());
        q.addLast(ticks);
        while (q.size()>MAX_STAMPS) q.removeFirst();
    }
    private boolean machine(Block block) {
        return machines.computeIfAbsent(block,b->{
            if (b==Blocks.MOVING_PISTON || b==Blocks.PISTON_HEAD) return true;
            var kind=Finder.classify(Registries.BLOCK.getId(b).getPath());
            return kind==Kind.Machinery || kind==Kind.Redstone;
        });
    }
    /** A positioned sound from the server. Only machine and storage sounds count, and not next to you. */
    void sound(ClientWorld level,Identifier id,double x,double y,double z,BlockPos you) {
        if (level!=world || !machineSound(id.getPath())) return;
        var pos=BlockPos.ofFloored(x,y,z);
        if (near(pos,you)) return;
        var key=section(pos);
        if (!sounds.containsKey(key) && sounds.size()>=MAX_SECTIONS) return;
        sounds.computeIfAbsent(key,k->new HashMap<>()).put(id.getPath(),ticks);
        soundAt.put(key,pos);
    }
    static boolean machineSound(String path) { return SOUNDS.contains(path); }

    private static void prune(ArrayDeque<Long> q,long now) {
        while (!q.isEmpty() && now-q.peekFirst()>ACTIVITY_WINDOW) q.removeFirst();
    }
    /**
     * Activity clues for one section: one per six changes in the window, at most eight, and only when the changes are
     * spread over at least five seconds. A single burst, like a door or a piston you walked past once, is not a machine.
     */
    static int activityClues(Collection<Long> stamps,long now) {
        long first=Long.MAX_VALUE, last=Long.MIN_VALUE;
        int n=0;
        for (long t:stamps) if (now-t<=ACTIVITY_WINDOW) { n++; first=Math.min(first,t); last=Math.max(last,t); }
        if (n<6 || last-first<100) return 0;
        return Math.min(8,n/6);
    }
    /** Sound clues: one per different machine or storage sound heard from a section recently, at most six. */
    static int soundClues(Map<String,Long> heard,long now) {
        int n=0;
        for (long t:heard.values()) if (now-t<=SOUND_WINDOW) n++;
        return Math.min(6,n);
    }
    /**
     * Mob clues for a section: tamed and named animals count one each. Herds count only when they look kept:
     * four or more animals or three or more villagers underground, or ten or more animals in one section anywhere.
     */
    static int mobClues(int keptOrNamed,int animals,int villagers,boolean underground) {
        int n=keptOrNamed;
        if (underground && animals>=4) n+=Math.min(4,animals/2);
        else if (animals>=10) n+=Math.min(4,animals/4);
        if (underground && villagers>=3) n+=Math.min(4,villagers/2);
        return Math.min(8,n);
    }

    /**
     * Clues per section, ready to fold into the Base Finder's own. {@code skip} drops clues inside known structures.
     * Turned-off kinds are dropped by the Finder's own filters when added.
     */
    Map<BlockPos,Finder.Evidence> collect(ClientWorld level,PlayerEntity you,Settings s,java.util.function.Predicate<BlockPos> skip) {
        var out=new HashMap<BlockPos,Finder.Evidence>();
        if (level==null || you==null || level!=world) return out;
        long range2=(long)s.range*s.range;
        var eye=you.getBlockPos();
        if (s.filters.contains(Kind.Activity)) for (var e:activity.entrySet()) {
            int n=activityClues(e.getValue(),ticks);
            var at=e.getKey().add(8,8,8);
            if (n==0 || at.getSquaredDistance(eye)>range2 || skip.test(at)) continue;
            var ev=out.computeIfAbsent(e.getKey(),k->new Finder.Evidence());
            for (int i=0;i<n;i++) ev.add(at,Blocks.OBSERVER,Kind.Activity,true,false,false,0,s,0);
        }
        if (s.filters.contains(Kind.Sounds)) for (var e:sounds.entrySet()) {
            int n=soundClues(e.getValue(),ticks);
            var at=soundAt.getOrDefault(e.getKey(),e.getKey());
            if (n==0 || at.getSquaredDistance(eye)>range2 || skip.test(at)) continue;
            var ev=out.computeIfAbsent(e.getKey(),k->new Finder.Evidence());
            for (int i=0;i<n;i++) ev.add(at,Blocks.NOTE_BLOCK,Kind.Sounds,true,false,false,0,s,0);
        }
        boolean markers=s.filters.contains(Kind.Markers), mobs=s.filters.contains(Kind.Mobs);
        if (!markers && !mobs) return out;
        // Per section: [kept or named, animals, villagers], and one position to anchor the clue.
        var herds=new HashMap<BlockPos,int[]>();
        var anchor=new HashMap<BlockPos,BlockPos>();
        for (Entity e:level.getEntities()) {
            if (e==you || e instanceof PlayerEntity) continue;
            var pos=e.getBlockPos();
            if (pos.getSquaredDistance(eye)>range2 || skip.test(pos)) continue;
            var key=section(pos);
            if (e instanceof ItemFrameEntity || e instanceof ArmorStandEntity) {
                if (markers) out.computeIfAbsent(key,k->new Finder.Evidence()).add(pos,Blocks.OAK_SIGN,Kind.Markers,false,false,false,0,s,0);
                continue;
            }
            if (!mobs) continue;
            boolean kept=e.hasCustomName() || (e instanceof TameableEntity t && t.isTamed()) || (e instanceof AbstractHorseEntity h && h.isTame());
            boolean animal=e instanceof AnimalEntity, villager=e instanceof VillagerEntity;
            if (!kept && !animal && !villager) continue;
            var h=herds.computeIfAbsent(key,k->new int[3]);
            if (kept) h[0]++; else if (villager) h[2]++; else h[1]++;
            anchor.putIfAbsent(key,pos);
        }
        for (var e:herds.entrySet()) {
            var key=e.getKey();
            var h=e.getValue();
            int n=mobClues(h[0],h[1],h[2],key.getY()+8<40);
            if (n==0) continue;
            var ev=out.computeIfAbsent(key,k->new Finder.Evidence());
            for (int i=0;i<n;i++) ev.add(anchor.get(key),Blocks.HAY_BLOCK,Kind.Mobs,false,false,false,0,s,0);
        }
        return out;
    }
}
