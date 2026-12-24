package dev.foundation.game;

import java.util.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.BlockPos;

/** Says once when Base Finder, Amethyst or Structures turn up something new, and saves it as a waypoint if wanted. */
final class Scout {
    private static final int EVERY=20, KNOWN=512, SAVED=150;
    private record Find(String module,String name,BlockPos pos) {}
    private final Map<String,ArrayDeque<BlockPos>> known=new HashMap<>();
    private Object world;
    private int wait;

    /** True the first time something turns up here. A result often moves a little as more of it is seen: that is not a new one. */
    boolean fresh(String kind,BlockPos pos,int apart) {
        var list=known.computeIfAbsent(kind,k->new ArrayDeque<>());
        for (var p:list) if (p.getSquaredDistance(pos)<=(double)apart*apart) return false;
        list.addLast(pos.toImmutable());
        if (list.size()>KNOWN) list.removeFirst();
        return true;
    }
    void tick(MinecraftClient c,Settings s) {
        if (c.world!=world) { world=c.world; known.clear(); }
        if (c.world==null || c.player==null || ++wait<EVERY) return;
        wait=0;
        var found=new ArrayList<Find>();
        // Remembered even while nobody asks, so switching the notice on doesn't list everything around.
        for (var d:FieldTools.finder.visible)
            if (fresh(d.crystal() ? "geode" : "base",d.pos(),48)) found.add(d.crystal() ? new Find("Amethyst","Geode",d.pos()) : new Find("Base Finder","Base",d.pos()));
        if (s.structures) for (var site:FieldTools.structures.sites)
            if (site.status()!=StructureDetector.Status.POSSIBLE && fresh(StructureDetector.family(site.id()),site.center(),64)) found.add(new Find("Structures",site.name(),site.center()));
        if (found.isEmpty()) return;
        int saved=s.findSave ? save(c,found) : 0;
        if (!s.findAlerts && saved==0) return;
        var feet=c.player.getBlockPos();
        found.sort(Comparator.comparingDouble(f->f.pos().getSquaredDistance(feet)));
        var near=found.getFirst();
        String where=Waypoints.length(Math.sqrt(near.pos().getSquaredDistance(feet)))+" "+Overlay.compass(c.player.getX(),c.player.getZ(),near.pos());
        Notifications.post(Notifications.Kind.INFO,near.module(),near.name()+" · "+where+(found.size()>1 ? " · "+(found.size()-1)+" more" : "")+(saved>0 ? " · saved" : ""));
    }
    private static int save(MinecraftClient c,List<Find> found) {
        var places=FieldTools.waypoints;
        String dim=Waypoints.dimension(c);
        int n=0;
        for (var f:found) {
            // Found again after a restart: it is there already.
            if (places.points().size()>=SAVED || places.has(f.pos(),dim,48)) continue;
            int i=1;
            while (places.named(f.name()+" "+i)) i++;
            if (places.add(f.name()+" "+i,f.pos(),dim).startsWith("Saved")) n++;
        }
        return n;
    }
}
