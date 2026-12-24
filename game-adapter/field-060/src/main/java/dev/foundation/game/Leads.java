package dev.foundation.game;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/**
 * Places worth a visit that are too far off to be loaded. The server sends no blocks from there, so a lead comes from
 * what does arrive: the far signals. They are kept per world, ranked, and Base Hunt walks toward the best one, where the
 * chunks load and Base ESP can look. A lead is never proof of a base.
 */
final class Leads {
    static final int MAX=64, MERGE=96, REACHED=48;
    /** How far along a single bearing to look when nothing says how far off it was. */
    static final int GUESS=600;
    static final class Lead {
        String dim, why;
        double x,z;
        int score;
        /** Set for a bearing: where it was heard from, and which way it pointed. */
        Double fromX, fromZ;
        float yaw;
    }
    private final Path folder;
    private final List<Lead> list=new ArrayList<>();
    private String world;

    Leads(Path folder) { this.folder=folder; }
    List<Lead> all() { return Collections.unmodifiableList(list); }

    /** Follow the world being played. */
    void in(String key) {
        if (Objects.equals(key,world)) return;
        world=key;
        list.clear();
        if (key==null) return;
        var file=folder.resolve(Waypoints.fileName(key));
        if (!Files.exists(file)) return;
        try {
            List<Lead> saved=new Gson().fromJson(Files.readString(file),new TypeToken<List<Lead>>(){}.getType());
            if (saved!=null) for (var lead:saved) if (lead!=null && lead.dim!=null) list.add(lead);
        } catch (IOException | RuntimeException ex) {
            System.err.println("[Foundation] Leads could not be read: "+ex.getMessage());
        }
    }
    static int weight(FarSignals.Kind kind) {
        return switch (kind) { case PORTAL -> 6; case WITHER -> 5; case DRAGON -> 3; case LIGHTNING, THUNDER -> 1; };
    }
    /** Take in a far signal. */
    void heard(String dim,FarSignals.Mark mark) {
        if (mark.pos!=null) { point(dim,mark.pos.x,mark.pos.z,weight(mark.kind),mark.kind.label); return; }
        heard(dim,mark.from.x,mark.from.z,mark.yaw,weight(mark.kind),mark.kind.label);
    }
    /** A direction only. Where it crosses one heard from somewhere else is a far better place to look. */
    void heard(String dim,double fromX,double fromZ,float yaw,int weight,String why) {
        for (var other:List.copyOf(list)) {
            if (!other.dim.equals(dim) || other.fromX==null || Math.hypot(other.fromX-fromX,other.fromZ-fromZ)<MERGE) continue;
            var at=PlayerDetector.cross(other.fromX,other.fromZ,other.yaw,fromX,fromZ,yaw);
            if (at!=null && Math.hypot(at[0]-fromX,at[1]-fromZ)<8000) { point(dim,at[0],at[1],(weight+other.score)*2,"Two bearings cross"); break; }
        }
        double r=Math.toRadians(yaw);
        var lead=new Lead();
        lead.dim=dim; lead.why=why; lead.score=weight; lead.yaw=yaw;
        lead.fromX=fromX; lead.fromZ=fromZ;
        lead.x=fromX-Math.sin(r)*GUESS; lead.z=fromZ+Math.cos(r)*GUESS;
        add(lead);
    }
    /** A known place. Signals close together add up. */
    void point(String dim,double x,double z,int weight,String why) {
        for (var lead:list) if (lead.fromX==null && lead.dim.equals(dim) && Math.hypot(lead.x-x,lead.z-z)<=MERGE) {
            lead.score+=weight; lead.why=why;
            save();
            return;
        }
        var lead=new Lead();
        lead.dim=dim; lead.why=why; lead.score=weight; lead.x=x; lead.z=z;
        add(lead);
    }
    private void add(Lead lead) {
        list.add(lead);
        // The weakest goes first, the oldest of equals.
        while (list.size()>MAX) list.remove(Collections.min(list,Comparator.comparingInt((Lead l)->l.score)));
        save();
    }
    /** The most promising lead here: a strong one is worth a longer walk. */
    Lead best(String dim,double x,double z) {
        Lead best=null;
        double top=0;
        for (var lead:list) {
            if (!lead.dim.equals(dim)) continue;
            double value=lead.score/(1+Math.hypot(lead.x-x,lead.z-z)/2000);
            if (value>top) { top=value; best=lead; }
        }
        return best;
    }
    /** Having been there settles it: what was there is now Base ESP's to report. */
    void visit(String dim,double x,double z) {
        if (list.removeIf(l->l.dim.equals(dim) && Math.hypot(l.x-x,l.z-z)<REACHED)) save();
    }
    void drop(Lead lead) { if (list.remove(lead)) save(); }
    void clear(String dim) { if (list.removeIf(l->l.dim.equals(dim))) save(); }
    private void save() {
        if (world==null) return;
        try {
            Files.createDirectories(folder);
            var tmp=Files.createTempFile(folder,"leads",".tmp");
            Files.writeString(tmp,new Gson().toJson(list));
            Files.move(tmp,folder.resolve(Waypoints.fileName(world)),StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ex) {
            System.err.println("[Foundation] Leads could not be saved: "+ex.getMessage());
        }
    }
}
