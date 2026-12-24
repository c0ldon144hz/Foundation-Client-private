package dev.foundation.game;

import java.util.*;
import java.util.regex.Pattern;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.GameMode;

/**
 * Vanish Detector: players who are around without being plainly there. Spectator mode is told to everyone in the tab
 * list. Vanish plugins differ, and show up only by what they leave behind: a tab entry kept but unlisted, a player in
 * the world with no entry, or an entry taken away with no leave message.
 *
 * <p>A plugin that sends nothing at all about a vanished player, and fakes the leave message, cannot be told from
 * them leaving.
 */
final class VanishDetector {
    enum Why {
        SPECTATOR("spectator"), UNLISTED("unlisted"), UNTABBED("no tab entry"),
        QUIET("left quietly");
        final String note;
        Why(String note) { this.note=note; }
    }
    record Found(UUID id,String name,Why why) {}
    private static final class Gone {
        final String name;
        final boolean spectator;
        final long at;
        Gone(String name,boolean spectator,long at) { this.name=name; this.spectator=spectator; this.at=at; }
    }
    /** Ticks a leave message has to arrive in, and how long a quiet leaver stays on the list. */
    private static final int GRACE=60, KEEP=6000;
    List<Found> list=List.of();
    /** Where each player was when your game last had them, and when. A server stops sending spectators, so this is where they switched. */
    private record Place(Vec3d pos,long at) {}
    private final Map<UUID,Place> places=new HashMap<>();
    private Object world;
    /** Where a player was last, or null if your game never had them. */
    Vec3d last(UUID id) { var place=places.get(id); return place==null ? null : place.pos(); }
    private final Map<UUID,Gone> listed=new HashMap<>(), leaving=new HashMap<>(), quiet=new HashMap<>();
    private final ArrayDeque<Map.Entry<Long,String>> messages=new ArrayDeque<>();
    private Set<UUID> reported=new HashSet<>();
    private Object connection;
    /** Whether this server says who joins and leaves. Without that, silence means nothing. */
    private boolean announces, primed;
    private long ticks;

    void clear() {
        list=List.of(); listed.clear(); leaving.clear(); quiet.clear(); messages.clear(); reported=new HashSet<>();
        places.clear(); world=null; connection=null; announces=primed=false; ticks=0;
    }

    /** A line the server put in chat. */
    void message(String text) {
        if (connection==null) return;
        messages.addLast(Map.entry(ticks,text));
        while (messages.size()>60) messages.removeFirst();
    }

    private boolean said(String name,long since) {
        var whole=Pattern.compile("(?<![A-Za-z0-9_])"+Pattern.quote(name)+"(?![A-Za-z0-9_])");
        return messages.stream().anyMatch(m->m.getKey()>=since && whole.matcher(m.getValue()).find());
    }
    /** Server characters are given version 2 ids, real accounts 4, and offline-mode ones 3. */
    static boolean person(UUID id,String name) { return id.version()!=2 && name.matches("[A-Za-z0-9_.*]{2,17}"); }

    void tick(MinecraftClient c,Settings s) {
        var net=c.getNetworkHandler();
        if (!s.vanishDetector || net==null || c.world==null || c.player==null) { if (connection!=null) clear(); return; }
        if (connection!=net) { clear(); connection=net; }
        ticks++;
        if (world!=c.world) { places.clear(); world=c.world; }
        // Every tick, so the place is the newest there is when they stop being sent.
        for (var other:c.world.getPlayers()) if (other!=c.player) places.put(other.getUuid(),new Place(other.getEntityPos(),ticks));
        if (ticks%5!=1) return;
        places.values().removeIf(place->ticks-place.at()>KEEP);
        var me=c.player.getUuid();
        var shown=new HashSet<UUID>();
        for (var e:net.getListedPlayerListEntries()) shown.add(e.getProfile().id());
        var out=new LinkedHashMap<UUID,Found>();
        var now=new HashMap<UUID,Gone>();
        for (PlayerListEntry e:net.getPlayerList()) {
            var id=e.getProfile().id();
            var name=e.getProfile().name();
            if (id.equals(me) || !person(id,name)) continue;
            boolean spectator=e.getGameMode()==GameMode.SPECTATOR;
            now.put(id,new Gone(name,spectator,ticks));
            // Seen joining with a message: this server announces comings and goings.
            if (primed && !listed.containsKey(id) && !leaving.containsKey(id) && said(name,ticks-GRACE)) announces=true;
            if (spectator) out.put(id,new Found(id,name,Why.SPECTATOR));
            else if (!shown.contains(id)) out.put(id,new Found(id,name,Why.UNLISTED));
        }
        for (var other:c.world.getPlayers()) {
            var id=other.getUuid();
            var name=other.getName().getString();
            if (other!=c.player && net.getPlayerListEntry(id)==null && person(id,name)) out.put(id,new Found(id,name,Why.UNTABBED));
        }
        if (primed) {
            var left=listed.entrySet().stream().filter(e->!now.containsKey(e.getKey())).toList();
            // Many at once is the server moving or clearing its list, not someone vanishing.
            if (left.size()<=4) for (var e:left) leaving.put(e.getKey(),new Gone(e.getValue().name,e.getValue().spectator,ticks));
        }
        for (var it=leaving.entrySet().iterator();it.hasNext();) {
            var e=it.next();
            var g=e.getValue();
            if (now.containsKey(e.getKey())) it.remove();
            else if (said(g.name,g.at-GRACE)) { announces=true; it.remove(); }
            else if (ticks-g.at>=GRACE) {
                if (announces || g.spectator) quiet.put(e.getKey(),new Gone(g.name,g.spectator,ticks));
                it.remove();
            }
        }
        quiet.entrySet().removeIf(e->now.containsKey(e.getKey()) || ticks-e.getValue().at>KEEP);
        quiet.forEach((id,g)->out.putIfAbsent(id,new Found(id,g.name,Why.QUIET)));
        listed.clear();
        listed.putAll(now);
        primed=true;
        list=out.values().stream().sorted(Comparator.comparing(Found::why).thenComparing(Found::name)).toList();
        var fresh=list.stream().filter(f->!reported.contains(f.id())).toList();
        reported=new HashSet<>(out.keySet());
        if (!fresh.isEmpty() && s.vanishAlerts) {
            var f=fresh.getFirst();
            Notifications.post(Notifications.Kind.WARNING,"Vanish Detector",f.name()+" "+f.why().note+(fresh.size()>1 ? " · "+(fresh.size()-1)+" more" : ""));
            if (c.getSoundManager()!=null) c.getSoundManager().play(PositionedSoundInstance.ui(SoundEvents.BLOCK_NOTE_BLOCK_PLING,0.7f));
        }
    }
}
