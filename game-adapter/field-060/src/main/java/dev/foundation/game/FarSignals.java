package dev.foundation.game;

import java.util.*;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

/**
 * Far signals, part of Player Detector: rare things the server tells you about from a long way off. They hint that
 * someone is out there, but never say who.
 * <ul>
 * <li><b>Lightning</b>: a bolt the game has loaded gives its exact place. It only strikes where the world is being
 * simulated, often because a player is there.</li>
 * <li><b>Thunder</b>: some server software sends the thunder itself to players too far off to load the bolt, possibly
 * moved closer, so only its direction is used. A vanilla server sends none.</li>
 * <li><b>World events</b>: a Wither spawning, an End portal opening and the dragon dying are sent to everyone in the
 * dimension, moved to 32 blocks from you toward where they happened.</li>
 * </ul>
 * A direction only holds for the place you stood when it arrived, so that place is kept with it.
 */
final class FarSignals {
    static final int MAX=32, AREA=64, PAIRED=40;
    /** World event ids. */
    static final int WITHER=1023, DRAGON=1028, PORTAL=1038;
    enum Kind {
        LIGHTNING("Lightning"), THUNDER("Thunder"), WITHER("Wither spawned"), PORTAL("End portal opened"), DRAGON("Dragon died");
        final String label;
        Kind(String label) { this.label=label; }
    }
    static final class Mark {
        final Kind kind;
        /** Null when only the direction is known. */
        Vec3d pos;
        /** Where you stood when it arrived. */
        final Vec3d from;
        /** The game yaw from {@link #from} toward it. */
        float yaw;
        int count=1;
        long at;
        private Mark(Kind kind,Vec3d pos,Vec3d from,float yaw,long at) { this.kind=kind; this.pos=pos; this.from=from; this.yaw=yaw; this.at=at; }
    }
    /** Newest last. */
    final List<Mark> marks=new ArrayList<>();
    private Object world;
    private long ticks;

    void clear() { marks.clear(); world=null; }
    /** Called before anything is added or aged: what another world said does not count here. */
    void in(Object level) {
        if (level!=world) { marks.clear(); world=level; }
    }
    void tick(Object level,long keep) {
        in(level);
        ticks++;
        marks.removeIf(m->ticks-m.at>keep);
    }
    /** A bolt at a known place. True when it is the first from that area. */
    boolean lightning(Vec3d at,Vec3d here) {
        float yaw=PlayerDetector.yaw(here.x,here.z,at.x,at.z);
        // Its own thunder may have arrived first; the exact place replaces that.
        marks.removeIf(m->m.kind==Kind.THUNDER && ticks-m.at<=PAIRED && Math.abs(MathHelper.wrapDegrees(m.yaw-yaw))<10);
        for (var m:marks) if (m.kind==Kind.LIGHTNING && Math.hypot(m.pos.x-at.x,m.pos.z-at.z)<=AREA) {
            m.pos=at; m.count++; m.at=ticks;
            return false;
        }
        add(new Mark(Kind.LIGHTNING,at,here,yaw,ticks));
        return true;
    }
    /** Thunder sent by the server. The place in it may not be the real one. True when it is a new direction. */
    boolean thunder(double x,double z,Vec3d here) {
        if (Math.hypot(x-here.x,z-here.z)<2) return false;
        float yaw=PlayerDetector.yaw(here.x,here.z,x,z);
        for (var m:marks) {
            if (m.kind==Kind.LIGHTNING && ticks-m.at<=PAIRED &&
                Math.abs(MathHelper.wrapDegrees(PlayerDetector.yaw(here.x,here.z,m.pos.x,m.pos.z)-yaw))<10) return false;
            if (m.kind==Kind.THUNDER && m.from.distanceTo(here)<16 && Math.abs(MathHelper.wrapDegrees(m.yaw-yaw))<5) {
                m.count++; m.at=ticks;
                return false;
            }
        }
        add(new Mark(Kind.THUNDER,null,here,yaw,ticks));
        return true;
    }
    /** A world event sent to everyone. Null when it is not one of these, or says nothing about where. */
    Mark event(int id,double x,double z,Vec3d here) {
        var kind=switch (id) { case WITHER -> Kind.WITHER; case DRAGON -> Kind.DRAGON; case PORTAL -> Kind.PORTAL; default -> null; };
        // From another dimension it arrives at your own position.
        if (kind==null || Math.hypot(x-here.x,z-here.z)<2) return null;
        // Up to 32 blocks away it is the real place; farther off it is only toward it.
        double flat=Math.hypot(x-here.x,z-here.z);
        var mark=new Mark(kind,flat<24 ? new Vec3d(x,here.y,z) : null,here,PlayerDetector.yaw(here.x,here.z,x,z),ticks);
        add(mark);
        return mark;
    }
    private void add(Mark mark) {
        marks.add(mark);
        while (marks.size()>MAX) marks.removeFirst();
    }
}
