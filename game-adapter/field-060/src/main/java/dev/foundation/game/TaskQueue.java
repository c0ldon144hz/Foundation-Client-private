package dev.foundation.game;

import com.google.gson.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.BlockPos;

/**
 * Runs other modules one after another: walk somewhere, dig an area, build the schematic, wait. A step that can't go on
 * pauses the queue with its reason, so a later step never starts from the wrong place.
 */
final class TaskQueue {
    static final int MAX=50;
    enum Kind { WALK, DIG, BUILD, WAIT }
    enum State { IDLE, RUNNING, PAUSED, DONE }
    enum Result { GOING, DONE, STOPPED }
    /** {@code a} is where to walk or the first corner, {@code b} the second corner. */
    record Step(Kind kind,String label,String dim,BlockPos a,BlockPos b,int seconds) {}
    /** Does the actual work. The queue itself only decides what comes next. */
    interface Worker {
        /** Start a step, or go on with one that was halted. Returns what is wrong, or null. */
        String start(Step s,boolean again);
        /** Once a tick. */
        Result look(Step s);
        String why(Step s);
        void halt(Step s);
        /** The queue begins from its first step, and it is over. */
        void open();
        void close();
    }
    private final Worker worker;
    private final List<Step> steps=new ArrayList<>();
    private State state=State.IDLE;
    private int at, gap, rounds;
    private boolean begun, open;
    private String status="Add steps, then press Start", world;

    TaskQueue(Worker worker) { this.worker=worker; }
    List<Step> steps() { return Collections.unmodifiableList(steps); }
    State state() { return state; }
    boolean running() { return state==State.RUNNING; }
    boolean busy() { return running() || state==State.PAUSED; }
    int at() { return at; }
    int rounds() { return rounds; }
    String status() { return status; }
    Step current() { return busy() && at<steps.size() ? steps.get(at) : null; }

    String add(Step s) {
        if (steps.size()>=MAX) return "The queue is full · "+MAX+" steps at most";
        steps.add(s);
        save();
        return "Added "+s.label();
    }
    /** The step being worked on can't be taken out or moved. */
    boolean fixed(int i) { return busy() && i==at; }
    void remove(int i) {
        if (i<0 || i>=steps.size() || fixed(i)) return;
        steps.remove(i);
        if (i<at) at--;
        save();
    }
    void up(int i) {
        if (i<1 || i>=steps.size() || fixed(i) || fixed(i-1)) return;
        Collections.swap(steps,i,i-1);
        save();
    }
    void clear() { empty(); save(); }
    private void empty() { stop("Add steps, then press Start"); steps.clear(); }
    /** Steps belong to one world. In another one they would lead anywhere, so each world gets its own back. */
    void world(String key) {
        if (key==null || key.equals(world)) return;
        if (world!=null) empty();
        world=key;
        if (folder==null || !steps.isEmpty()) return;
        try {
            var file=folder.resolve(Waypoints.fileName(key));
            if (Files.exists(file)) steps.addAll(parse(Files.readString(file)));
        } catch (IOException | RuntimeException ex) { System.err.println("[Foundation] Could not read the task queue: "+ex.getMessage()); }
        if (!steps.isEmpty()) status=steps.size()+(steps.size()==1 ? " step" : " steps")+" from last time";
    }
    /** Where queues are kept, one file per world. Null keeps them in memory only. */
    Path folder;
    private void save() {
        if (folder==null || world==null) return;
        try {
            var file=folder.resolve(Waypoints.fileName(world));
            if (steps.isEmpty()) { Files.deleteIfExists(file); return; }
            Files.createDirectories(folder);
            Files.writeString(file,write(steps));
        } catch (IOException ex) { System.err.println("[Foundation] Could not save the task queue: "+ex.getMessage()); }
    }
    static String write(List<Step> steps) {
        var list=new JsonArray();
        for (var s:steps) {
            var o=new JsonObject();
            o.addProperty("kind",s.kind().name()); o.addProperty("label",s.label()); o.addProperty("dim",s.dim()); o.addProperty("seconds",s.seconds());
            if (s.a()!=null) o.addProperty("a",s.a().asLong());
            if (s.b()!=null) o.addProperty("b",s.b().asLong());
            list.add(o);
        }
        return list.toString();
    }
    /** One bad step doesn't cost the others. */
    static List<Step> parse(String json) {
        var out=new ArrayList<Step>();
        for (var e:JsonParser.parseString(json).getAsJsonArray()) try {
            if (out.size()>=MAX) break;
            var o=e.getAsJsonObject();
            var kind=Kind.valueOf(o.get("kind").getAsString());
            var a=o.has("a") ? BlockPos.fromLong(o.get("a").getAsLong()) : null;
            var b=o.has("b") ? BlockPos.fromLong(o.get("b").getAsLong()) : null;
            String label=o.get("label").getAsString(), dim=o.get("dim").getAsString();
            if (label.length()>80 || dim.length()>200 || a==null && kind!=Kind.BUILD && kind!=Kind.WAIT || b==null && kind==Kind.DIG) continue;
            out.add(new Step(kind,label,dim,a,b,Math.clamp(o.get("seconds").getAsInt(),0,3600)));
        } catch (RuntimeException skipped) { /* keep reading */ }
        return out;
    }

    void start() {
        if (running()) return;
        if (steps.isEmpty()) { status="Add a step first"; return; }
        if (state!=State.PAUSED) { at=rounds=0; begun=false; }
        if (!open) { open=true; worker.open(); }
        state=State.RUNNING;
        gap=0;
        status="Starting";
        if (!begun) return;
        // It may have been finished by hand in the meantime.
        if (worker.look(steps.get(at))==Result.DONE) { next(false); return; }
        String wrong=worker.start(steps.get(at),true);
        if (wrong!=null) fail(wrong); else status=steps.get(at).label();
    }
    void pause(String why) {
        if (!running()) return;
        if (begun) worker.halt(steps.get(at));
        fail(why);
    }
    private void fail(String why) { state=State.PAUSED; status=why; }
    void stop(String why) {
        if (running() && begun) worker.halt(steps.get(at));
        state=State.IDLE;
        at=0;
        begun=false;
        status=why;
        shut();
    }
    private void shut() { if (open) { open=false; worker.close(); } }
    /** Leave out the step that is stuck and go on with the one after it. */
    void skip(boolean repeat) {
        if (state!=State.PAUSED) return;
        state=State.RUNNING;
        next(repeat);
    }
    void tick(boolean repeat) {
        if (!running()) return;
        if (gap>0) { gap--; return; }
        var s=steps.get(at);
        if (!begun) {
            String wrong=worker.start(s,false);
            if (wrong!=null) { fail(wrong); return; }
            begun=true;
            status=s.label();
            return;
        }
        switch (worker.look(s)) {
            case GOING -> { }
            case DONE -> next(repeat);
            case STOPPED -> fail(worker.why(s));
        }
    }
    private void next(boolean repeat) {
        begun=false;
        gap=10;
        if (++at<steps.size()) return;
        at=0;
        rounds++;
        if (repeat) { gap=40; return; }
        state=State.DONE;
        status="All steps done";
        shut();
    }

    // ---------------------------------------------------------------- the modules behind the steps

    static final class Modules implements Worker {
        private int waiting;
        private Settings kept;
        int waiting() { return waiting; }
        private static MinecraftClient c() { return MinecraftClient.getInstance(); }
        /** The destination and corners the player had chosen come back afterwards. */
        @Override public void open() { kept=new Settings(); kept.copyFrom(FieldTools.settings); }
        @Override public void close() {
            if (kept==null) return;
            FieldTools.settings.placesFrom(kept);
            kept=null;
        }
        @Override public String start(Step s,boolean again) {
            var c=c();
            if (c.player==null || c.world==null) return "Join a world first";
            if (!s.dim().isEmpty() && !s.dim().equals(Waypoints.dimension(c))) return s.label()+" is in the "+Waypoints.title(s.dim());
            var set=FieldTools.settings;
            switch (s.kind()) {
                case WALK -> {
                    set.navX=s.a().getX(); set.navY=s.a().getY(); set.navZ=s.a().getZ(); set.navSet=true;
                    FieldTools.navigator.start(c);
                    if (!FieldTools.navigator.active()) return FieldTools.navigator.status();
                }
                case DIG -> {
                    set.digCorner(s.a(),true);
                    set.digCorner(s.b(),false);
                    if (!again || FieldTools.digger.phase()!=AutoDig.Phase.PAUSED) FieldTools.digger.cancel("Ready");
                    FieldTools.digger.start(c);
                    if (!FieldTools.digger.running()) return FieldTools.digger.status();
                }
                case BUILD -> {
                    if (FieldTools.builder.plan()==null) return "Import a schematic first";
                    FieldTools.builder.start(c,FieldTools.builder.phase()==AutoBuild.Phase.PAUSED);
                    if (!FieldTools.builder.running()) return FieldTools.builder.status();
                }
                case WAIT -> { if (!again) waiting=s.seconds()*20; }
            }
            return null;
        }
        @Override public Result look(Step s) {
            return switch (s.kind()) {
                case WALK -> FieldTools.navigator.active() ? Result.GOING : FieldTools.navigator.outcome()==Navigator.Outcome.ARRIVED ? Result.DONE : Result.STOPPED;
                case DIG -> FieldTools.digger.running() ? Result.GOING : FieldTools.digger.phase()==AutoDig.Phase.DONE ? Result.DONE : Result.STOPPED;
                case BUILD -> FieldTools.builder.running() ? Result.GOING : FieldTools.builder.phase()==AutoBuild.Phase.COMPLETE ? Result.DONE : Result.STOPPED;
                case WAIT -> --waiting<=0 ? Result.DONE : Result.GOING;
            };
        }
        @Override public String why(Step s) {
            return switch (s.kind()) {
                case WALK -> FieldTools.navigator.status();
                case DIG -> FieldTools.digger.status();
                case BUILD -> FieldTools.builder.status();
                case WAIT -> "Paused";
            };
        }
        @Override public void halt(Step s) {
            switch (s.kind()) {
                case WALK -> FieldTools.navigator.stop("Paused");
                case DIG -> FieldTools.digger.pause("Paused");
                case BUILD -> FieldTools.builder.pause("Paused");
                case WAIT -> { }
            }
        }
    }
}