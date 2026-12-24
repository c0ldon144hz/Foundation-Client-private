package dev.foundation.game;

import io.netty.buffer.Unpooled;
import java.util.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.waypoint.TrackedWaypoint;
import net.minecraft.world.waypoint.Waypoint;

/**
 * Player Detector. Puts together everything the server tells the client about where other players are: the players
 * it has loaded, at any height, and the locator bar, which reaches much farther. The bar gives an exact block for
 * players in view distance, their chunk beyond it, and past 332 blocks (height counts toward them) only a direction. Two directions taken from
 * places far enough apart cross where the player is. Whoever drops out stays for a while where last seen.
 *
 * <p>A player who sneaks, is invisible or wears a head is left off the locator bar by the server, and a server can
 * turn the bar off altogether. Then only loaded players are found.
 */
final class PlayerDetector {
    /** How much is known, best first. */
    enum Fix {
        SEEN(""), EXACT(""), AREA("within a chunk"), ESTIMATE("rough estimate"), DIRECTION("direction only"), LAST("last seen");
        final String note;
        Fix(String note) { this.note=note; }
    }
    static final class Track {
        final UUID id;
        String name="Unknown";
        Fix fix;
        /** Null when only the direction is known. */
        Vec3d pos;
        boolean height;
        /** The game yaw from you to them. */
        float yaw;
        long updated;
        private final ArrayDeque<double[]> bearings=new ArrayDeque<>();
        private Track(UUID id) { this.id=id; }
        boolean live() { return fix!=Fix.LAST; }
    }
    private final Map<UUID,Track> tracks=new HashMap<>();
    private Object world;
    private long ticks, announced=-100;
    /** Nearest first, players known only by direction after the rest. */
    List<Track> list=List.of();
    /** Players in the tab list that nothing places. */
    int hidden;

    void clear() { tracks.clear(); list=List.of(); hidden=0; world=null; ticks=0; announced=-100; }

    void tick(MinecraftClient c,Settings s) {
        if (!s.playerDetector || c.world==null || c.player==null || c.getNetworkHandler()==null) { if (world!=null) clear(); return; }
        if (world!=c.world) { clear(); world=c.world; }
        ticks++;
        var me=c.player;
        var here=me.getEntityPos();
        var live=new HashSet<UUID>();
        var fresh=new ArrayList<Track>();
        for (var other:c.world.getPlayers()) {
            if (other==me || other.isRemoved()) continue;
            var t=track(other.getUuid(),fresh);
            t.name=other.getName().getString();
            t.fix=Fix.SEEN;
            t.pos=other.getEntityPos();
            t.height=true;
            t.updated=ticks;
            t.bearings.clear();
            live.add(t.id);
        }
        c.getNetworkHandler().getWaypointHandler().forEachWaypoint(me,w->{
            var id=w.getSource().left().orElse(null);
            if (id==null || id.equals(me.getUuid()) || live.contains(id)) return;
            var entry=c.getNetworkHandler().getPlayerListEntry(id);
            // The bar can carry mobs and map markers too; only players belong here.
            if (entry==null) return;
            var t=track(id,fresh);
            t.name=entry.getProfile().name();
            if (read(t,w,here)) { t.updated=ticks; live.add(id); }
        });
        for (var it=tracks.values().iterator();it.hasNext();) {
            var t=it.next();
            if (!live.contains(t.id)) {
                if (t.pos==null || ticks-t.updated>s.detectorKeep*20L) { it.remove(); continue; }
                t.fix=Fix.LAST;
            }
            if (t.pos!=null) t.yaw=yaw(here.x,here.z,t.pos.x,t.pos.z);
        }
        var out=new ArrayList<>(tracks.values());
        out.sort(Comparator.comparingDouble(t->t.pos==null ? Double.MAX_VALUE : t.pos.squaredDistanceTo(here)));
        list=List.copyOf(out);
        hidden=(int)c.getNetworkHandler().getPlayerList().stream()
            .filter(e->!e.getProfile().id().equals(me.getUuid()) && !live.contains(e.getProfile().id())).count();
        if (!fresh.isEmpty() && s.detectorAlerts && ticks-announced>20) {
            announced=ticks;
            var t=fresh.getFirst();
            Notifications.post(Notifications.Kind.WARNING,"Player detected",t.name+(fresh.size()>1 ? " and "+(fresh.size()-1)+" more" : ""));
            if (c.getSoundManager()!=null) c.getSoundManager().play(PositionedSoundInstance.ui(SoundEvents.BLOCK_NOTE_BLOCK_PLING,1.6f));
        }
    }
    private Track track(UUID id,List<Track> fresh) {
        var t=tracks.get(id);
        if (t==null) { t=new Track(id); tracks.put(id,t); fresh.add(t); }
        return t;
    }
    /** Read what a locator bar entry says. Its fields are private, so it is written out the way the server sends it. */
    private boolean read(Track t,TrackedWaypoint w,Vec3d here) {
        var buf=new PacketByteBuf(Unpooled.buffer());
        try {
            w.writeBuf(buf);
            // Who it is (an id or a name), how it looks, then what kind of fix.
            if (buf.readBoolean()) buf.readUuid(); else buf.readString();
            Waypoint.Config.PACKET_CODEC.decode(buf);
            switch (buf.readVarInt()) {
                case 1 -> {
                    int x=buf.readVarInt(), y=buf.readVarInt(), z=buf.readVarInt();
                    t.fix=Fix.EXACT; t.pos=new Vec3d(x+.5,y,z+.5); t.height=true; t.bearings.clear();
                }
                case 2 -> {
                    int x=buf.readVarInt(), z=buf.readVarInt();
                    t.fix=Fix.AREA; t.pos=new Vec3d((x<<4)+8,here.y,(z<<4)+8); t.height=false; t.bearings.clear();
                }
                case 3 -> bearing(t,here,(float)Math.toDegrees(buf.readFloat()));
                default -> { return false; }
            }
            return true;
        } finally {
            buf.release();
        }
    }
    private void bearing(Track t,Vec3d here,float yaw) {
        var last=t.bearings.peekLast();
        // The server sends a new angle only when it has changed, so only a change is a new measurement.
        if (last==null || last[2]!=yaw) {
            t.bearings.addLast(new double[]{here.x,here.z,yaw,ticks});
            while (t.bearings.size()>40) t.bearings.removeFirst();
        }
        while (t.bearings.size()>1 && ticks-t.bearings.peekFirst()[3]>1200) t.bearings.removeFirst();
        var newest=t.bearings.peekLast();
        for (var old:t.bearings) {
            var at=cross(old[0],old[1],(float)old[2],newest[0],newest[1],(float)newest[2]);
            if (at==null) continue;
            t.fix=Fix.ESTIMATE; t.pos=new Vec3d(at[0],here.y,at[1]); t.height=false;
            return;
        }
        t.fix=Fix.DIRECTION; t.pos=null; t.height=false; t.yaw=yaw;
    }
    static float yaw(double fromX,double fromZ,double toX,double toZ) { return (float)Math.toDegrees(Math.atan2(fromX-toX,toZ-fromZ)); }
    /**
     * Where the lines of two bearings meet, as x and z. Null when they were taken too close together or point too
     * nearly the same way to say, or meet behind either of the two places.
     */
    static double[] cross(double ax,double az,float aYaw,double bx,double bz,float bYaw) {
        if (Math.hypot(bx-ax,bz-az)<32) return null;
        double ar=Math.toRadians(aYaw), br=Math.toRadians(bYaw);
        double adx=-Math.sin(ar), adz=Math.cos(ar), bdx=-Math.sin(br), bdz=Math.cos(br);
        double turn=adx*bdz-adz*bdx;
        if (Math.abs(turn)<Math.sin(Math.toRadians(4))) return null;
        double along=((bx-ax)*bdz-(bz-az)*bdx)/turn, back=((bx-ax)*adz-(bz-az)*adx)/turn;
        return along>0 && back>0 ? new double[]{ax+adx*along,az+adz*along} : null;
    }
    /** "212 m, 350 below", or the direction when that is all there is. */
    static String where(Track t,Vec3d here) {
        String compass=Overlay.compass(0,0,net.minecraft.util.math.BlockPos.ofFloored(
            -Math.sin(Math.toRadians(t.yaw))*1000,0,Math.cos(Math.toRadians(t.yaw))*1000));
        if (t.pos==null) return compass+" · over 332 m";
        double flat=Math.hypot(t.pos.x-here.x,t.pos.z-here.z);
        String far=(t.fix==Fix.ESTIMATE ? "~" : "")+Waypoints.length(flat)+" "+compass;
        if (!t.height) return far;
        int dy=(int)Math.round(t.pos.y-here.y);
        return far+" · Y "+(int)Math.floor(t.pos.y)+(Math.abs(dy)<3 ? " level" : dy<0 ? " "+-dy+" below" : " "+dy+" above");
    }
}
