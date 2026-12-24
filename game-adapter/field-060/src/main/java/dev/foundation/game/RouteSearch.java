package dev.foundation.game;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.*;
import java.util.function.LongPredicate;
import net.minecraft.block.*;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.state.property.Properties;
import net.minecraft.util.math.*;
import net.minecraft.world.BlockView;

/**
 * Route search for the Path Finder. Works on real collision shapes, so slabs, stairs, carpets, snow, farmland and low
 * ceilings are judged by their true height. Knows walking, diagonals, jumps, safe drops, swimming, ladders, doors and
 * one block gaps. It can also place carried blocks to bridge a gap or pillar up a wall, mine through blocks, or fly.
 * The search is spread over ticks with {@link #advance}. When the goal is beyond the loaded world or the budget, it
 * gives the route to the closest point found, and the walker carries on from there.
 */
final class RouteSearch {
    enum Kind { WALK, JUMP, DROP, SWIM, CLIMB, LEAP, BRIDGE, PILLAR, LOWER, MINE, DIG, FLY;
        /** A block has to be put down for this move. */
        boolean places() { return this==BRIDGE || this==PILLAR || this==LOWER; }
    }
    /** {@code y} is the exact height of the feet when standing there. */
    record Step(BlockPos pos,double y,Kind kind) {}
    /** {@code blocks} is how many blocks may be placed along one route. */
    record Options(boolean doors,boolean swim,boolean leap,int drop,int blocks,Miner miner,LongPredicate place,boolean fly,boolean wary) {
        Options(boolean doors,boolean swim,boolean leap,int drop,int blocks,Miner miner,LongPredicate place,boolean fly) { this(doors,swim,leap,drop,blocks,miner,place,fly,false); }
        Options(boolean doors,boolean swim,boolean leap,int drop,int blocks) { this(doors,swim,leap,drop,blocks,null,null,false); }
    }
    /** Cost of breaking a block, in walked blocks, or infinity when it must stay. */
    interface Miner { double cost(BlockPos pos,BlockState state); }
    /** Where a route should end. */
    interface Goal {
        /** Rough distance left, in blocks. */
        double distance(BlockPos p);
        /** NaN when the route can't end here, else an extra cost for ending here rather than at a better place. */
        double finish(Step s);
    }
    /** @param goal the target feet cell; its Y is {@link #ANY_Y} to accept any height */
    static Goal at(BlockView world,BlockPos goal,Options options) {
        boolean anyY=goal.getY()==ANY_Y;
        // A target that can't be stood on, such as a wall the crosshair was on, counts as reached from right beside it.
        boolean near=!anyY && Double.isNaN(stand(world,goal,options));
        return new Goal() {
            @Override public double distance(BlockPos p) {
                int dx=Math.abs(p.getX()-goal.getX()), dz=Math.abs(p.getZ()-goal.getZ());
                double flat=Math.max(dx,dz)+.414*Math.min(dx,dz);
                return anyY ? flat : flat+Math.abs(p.getY()-goal.getY())*.5;
            }
            @Override public double finish(Step s) {
                var p=s.pos();
                boolean there=anyY ? p.getX()==goal.getX() && p.getZ()==goal.getZ() : !near ? p.equals(goal) :
                    Math.abs(p.getX()-goal.getX())<=1 && Math.abs(p.getZ()-goal.getZ())<=1 && Math.abs(p.getY()-goal.getY())<=2;
                return there ? 0 : Double.NaN;
            }
        };
    }
    /** A directed edge, used to rule out a move that failed in practice. */
    record Edge(long from,long to) {}
    private static final class Node {
        final Step step;
        Node parent;
        double g;
        int placed;
        boolean closed;
        Node(Step step) { this.step=step; }
    }
    /** {@code end} marks ending the route at this node, queued with what that costs extra. */
    private record Entry(Node node,double f,boolean end) {}
    static final int ANY_Y=Integer.MIN_VALUE;
    private static final double BODY=1.8, STEP=.6, JUMP=1.2, WEIGHT=1.15;

    private final BlockView world;
    private final Options options;
    private final Goal goal;
    private final Set<Edge> banned;
    private final Long2ObjectOpenHashMap<Node> nodes=new Long2ObjectOpenHashMap<>();
    private final PriorityQueue<Entry> open=new PriorityQueue<>(Comparator.comparingDouble(Entry::f));
    private final int budget;
    private int expanded;
    private Node best, found;
    private final double startDistance;
    private boolean finished;

    RouteSearch(BlockView world,Step start,Goal goal,Options options,Set<Edge> banned,int budget) {
        this.world=world;
        this.options=options;
        this.goal=goal;
        this.banned=banned;
        this.budget=budget;
        var first=new Node(start);
        nodes.put(start.pos().asLong(),first);
        startDistance=goal.distance(start.pos());
        best=first;
        open.add(new Entry(first,startDistance,false));
    }
    boolean finished() { return finished; }
    boolean complete() { return found!=null; }
    /** True when every place that can be reached was looked at, so a longer search would find nothing more. */
    boolean exhausted() { return finished && found==null && expanded<budget; }
    /** How many blocks closer to the goal the route ends than it starts. */
    double gain() { return startDistance-goal.distance(best.step.pos()); }
    /** Distance from the start to the goal. */
    double span() { return startDistance; }
    int expanded() { return expanded; }

    /** Expand up to {@code count} places, or fewer when that would hold up the game. True once the search has ended. */
    boolean advance(int count) {
        long until=System.nanoTime()+8_000_000L;
        while (!finished && count-->0 && ((count&15)!=0 || System.nanoTime()<until)) {
            var entry=open.poll();
            if (entry==null || expanded>=budget) { finished=true; break; }
            var node=entry.node();
            if (entry.end()) { found=best=node; finished=true; break; }
            if (node.closed || nodes.get(node.step.pos().asLong())!=node) { count++; continue; }
            node.closed=true;
            expanded++;
            double end=goal.finish(node.step);
            if (end==0) { found=best=node; finished=true; break; }
            if (end>0) open.add(new Entry(node,node.g+end,true));
            if (goal.distance(node.step.pos())<goal.distance(best.step.pos())-.01) best=node;
            moves(world,node.step,options,(to,cost)->{
                if (!banned.isEmpty() && banned.contains(new Edge(node.step.pos().asLong(),to.pos().asLong()))) return;
                int placed=node.placed+(to.kind().places() ? 1 : 0);
                if (placed>options.blocks()) return;
                double g=node.g+cost;
                var known=nodes.get(to.pos().asLong());
                if (known!=null && (known.closed || known.g<=g)) return;
                // The way a place is entered is part of its step, so a better way in replaces the entry.
                var next=new Node(to);
                next.parent=node;
                next.g=g;
                next.placed=placed;
                nodes.put(to.pos().asLong(),next);
                open.add(new Entry(next,g+goal.distance(to.pos())*WEIGHT,false));
            });
        }
        return finished;
    }
    /** The route from the start to the goal or to the closest point found, start included. */
    List<Step> route() {
        var out=new ArrayList<Step>();
        for (var n=best;n!=null;n=n.parent) out.add(n.step);
        Collections.reverse(out);
        return out;
    }

    // ---------------------------------------------------------------- the world as the player's body sees it

    static boolean water(BlockView w,BlockPos p) { return w.getFluidState(p).isIn(FluidTags.WATER); }
    static boolean climbable(BlockView w,BlockPos p) { return w.getBlockState(p).isIn(BlockTags.CLIMBABLE); }
    static boolean hazard(BlockState s) {
        return s.isOf(Blocks.LAVA) || s.isIn(BlockTags.FIRE) || s.isOf(Blocks.CACTUS) || s.isOf(Blocks.SWEET_BERRY_BUSH) ||
            s.isOf(Blocks.POWDER_SNOW) || s.isOf(Blocks.COBWEB) || s.isOf(Blocks.WITHER_ROSE) || s.isIn(BlockTags.CAMPFIRES) ||
            s.isOf(Blocks.MAGMA_BLOCK) || s.isOf(Blocks.POINTED_DRIPSTONE) || s.isOf(Blocks.NETHER_PORTAL) || s.isOf(Blocks.END_PORTAL);
    }
    /** A door or gate that a bare hand can open. */
    static boolean door(BlockState s) {
        return s.getBlock() instanceof DoorBlock d && d.getBlockSetType().canOpenByHand() || s.getBlock() instanceof FenceGateBlock;
    }
    static boolean isOpen(BlockState s) { return s.getOrEmpty(Properties.OPEN).orElse(true); }
    private static Direction.Axis doorAxis(BlockState s) { return s.get(Properties.HORIZONTAL_FACING).getAxis(); }

    /** Nothing solid or harmful in the middle of a column between two heights, where a 0.6 wide body passes. */
    static boolean clear(BlockView w,int x,double from,double to,int z,Options o) {
        var p=new BlockPos.Mutable();
        for (int y=MathHelper.floor(from+1e-4);y<=MathHelper.floor(to-1e-4);y++) {
            var s=w.getBlockState(p.set(x,y,z));
            if (s.isAir()) continue;
            if (hazard(s) || s.getFluidState().isIn(FluidTags.LAVA)) return false;
            if (door(s)) { if (o.doors() || isOpen(s)) continue; return false; }
            var shape=s.getCollisionShape(w,p);
            if (shape.isEmpty()) continue;
            for (var b:shape.getBoundingBoxes())
                if (b.maxX>.2 && b.minX<.8 && b.maxZ>.2 && b.minZ<.8 && y+b.maxY>from+1e-4 && y+b.minY<to-1e-4) return false;
        }
        return true;
    }
    /** Height of the feet when the player is in this cell, or NaN when they can't be: no floor, no room, or harmful. */
    static double stand(BlockView w,BlockPos p,Options o) {
        int x=p.getX(), y=p.getY(), z=p.getZ();
        var here=w.getBlockState(p);
        if (hazard(here) || here.getFluidState().isIn(FluidTags.LAVA)) return Double.NaN;
        if (water(w,p)) return o.swim() && clear(w,x,y,y+BODY,z,o) ? y : Double.NaN;
        if (climbable(w,p)) return clear(w,x,y+.2,y+BODY,z,o) ? y : Double.NaN;
        double feet=Double.NaN;
        if (!door(here)) {
            var inside=here.getCollisionShape(w,p);
            if (!inside.isEmpty()) {
                double top=inside.getMax(Direction.Axis.Y);
                if (top>=1) return Double.NaN;
                feet=y+top;
            }
        }
        if (Double.isNaN(feet)) {
            var under=p.down();
            var floor=w.getBlockState(under);
            if (hazard(floor) || door(floor)) return Double.NaN;
            var shape=floor.getCollisionShape(w,under);
            if (shape.isEmpty() || Math.abs(shape.getMax(Direction.Axis.Y)-1)>1e-4) return Double.NaN;
            feet=y;
        }
        return clear(w,x,feet,feet+BODY,z,o) ? feet : Double.NaN;
    }
    interface Move { void to(Step step,double cost); }
    /** Every move possible from a place, with its cost in roughly tenths of a walking block per tick. */
    static void moves(BlockView w,Step from,Options o,Move out) {
        if (o.fly()) { flights(w,from,o,out); return; }
        if (o.wary()) {
            var all=out;
            out=(step,cost)->{ if (safe(w,from,step,o)) all.to(step,cost); };
        }
        var p=from.pos();
        int x=p.getX(), y=p.getY(), z=p.getZ();
        double feet=from.y();
        boolean wet=water(w,p), ladder=climbable(w,p);
        var own=w.getBlockState(p);
        boolean inDoor=door(own);
        for (int dx=-1;dx<=1;dx++) for (int dz=-1;dz<=1;dz++) {
            if (dx==0 && dz==0) continue;
            boolean diagonal=dx!=0 && dz!=0;
            if (inDoor && (diagonal || doorAxis(own)!=(dx!=0 ? Direction.Axis.X : Direction.Axis.Z))) continue;
            boolean landed=false;
            for (int dy=1;dy>=-Math.max(o.drop()+1,1);dy--) {
                var to=new BlockPos(x+dx,y+dy,z+dz);
                double s=stand(w,to,o);
                if (Double.isNaN(s)) {
                    // Falling further needs an open column all the way down.
                    if (dy<=0 && !clear(w,x+dx,y+dy,feet+BODY,z+dz,o)) break;
                    continue;
                }
                double rise=s-feet;
                if (rise>JUMP) continue;
                boolean toWet=water(w,to);
                if (-rise>o.drop()+.01 && !toWet) break;
                var target=w.getBlockState(to);
                boolean toDoor=door(target);
                if (toDoor && (diagonal || doorAxis(target)!=(dx!=0 ? Direction.Axis.X : Direction.Axis.Z))) break;
                if (diagonal) {
                    if (Math.abs(rise)>STEP || ladder || climbable(w,to)) break;
                    double low=Math.max(s,feet);
                    if (doorAt(w,x+dx,y,z) || doorAt(w,x,y,z+dz) || !clear(w,x+dx,low,low+BODY,z,o) || !clear(w,x,low,low+BODY,z+dz,o)) break;
                }
                Kind kind;
                double cost=diagonal ? 1.414 : 1;
                if (rise>STEP) {
                    // Room for the head while going up. Out of water only from its surface.
                    if (!clear(w,x,feet,s+BODY,z,o) || wet && water(w,p.up())) break;
                    kind=ladder ? Kind.CLIMB : wet ? Kind.SWIM : Kind.JUMP;
                    cost+=wet ? 2 : 1;
                } else if (rise<-STEP) {
                    if (!clear(w,x+dx,s,feet+BODY,z+dz,o)) break;
                    kind=Kind.DROP;
                    cost+=.25*-rise;
                } else kind=wet || toWet ? Kind.SWIM : Kind.WALK;
                if (toWet) cost+=water(w,to.up()) ? 4 : 1.5;
                if (toDoor && !isOpen(target)) cost+=2;
                out.to(new Step(to,s,kind),cost+danger(w,to));
                landed=true;
                break;
            }
            // Too deep to drop: lean out, put a block against the wall further down, and drop onto that.
            if (o.blocks()>0 && !landed && !diagonal && !wet && !ladder && !inDoor) for (int deep=3;deep>=1;deep--) {
                var ledge=new BlockPos(x+dx,y-deep,z+dz);
                var on=ledge.up();
                if (feet-on.getY()>o.drop() || feet-on.getY()<.9) continue;
                if (!w.getBlockState(ledge).isReplaceable() || !mayPlace(o,ledge) || hold(w,ledge,Direction.fromVector(dx,0,dz,Direction.NORTH))==null) continue;
                if (!clear(w,ledge.getX(),on.getY(),feet+BODY,ledge.getZ(),o) || water(w,on)) continue;
                out.to(new Step(on,on.getY(),Kind.LOWER),9+danger(w,on));
                break;
            }
            // A gap: jump over it when nothing at all is there to stand on.
            if (o.leap() && !landed && !diagonal && !wet && !ladder && !inDoor && feet==y) {
                var to=new BlockPos(x+2*dx,y,z+2*dz);
                double s=stand(w,to,o);
                if (s==feet && !water(w,to) && !climbable(w,to) && !doorAt(w,to.getX(),y,to.getZ()) &&
                    clear(w,x,feet,feet+3.1,z,o) && clear(w,x+dx,feet,feet+3.1,z+dz,o) && clear(w,to.getX(),feet,feet+3.1,to.getZ(),o))
                    out.to(new Step(to,s,Kind.LEAP),5+danger(w,to));
            }
        }
        var up=p.up();
        var down=p.down();
        // Place blocks: against the side of the one stood on, or underneath while jumping. Only where no other way is cheaper.
        if (o.blocks()>0 && !wet && !ladder && !inDoor && feet==y && (from.kind().places() || solid(w,down))) {
            for (var d:Direction.Type.HORIZONTAL) {
                var to=p.offset(d);
                var floor=w.getBlockState(to.down());
                if (!floor.isReplaceable() || !mayPlace(o,to.down()) || door(w.getBlockState(to)) || water(w,to) || !clear(w,to.getX(),feet,feet+BODY,to.getZ(),o)) continue;
                out.to(new Step(to,feet,Kind.BRIDGE),7);
            }
            if (own.isReplaceable() && mayPlace(o,p) && clear(w,x,feet,feet+BODY+1.3,z,o)) out.to(new Step(up,feet+1,Kind.PILLAR),9);
        }
        if (o.miner()!=null && !wet && !ladder) tunnels(w,from,o,out);
        if (ladder && climbable(w,up) || wet && water(w,up)) {
            double s=stand(w,up,o);
            if (!Double.isNaN(s)) out.to(new Step(up,s,ladder ? Kind.CLIMB : Kind.SWIM),ladder ? 1.8 : 1.2);
        }
        if (climbable(w,down) || wet && water(w,down)) {
            double s=stand(w,down,o);
            if (!Double.isNaN(s)) out.to(new Step(down,s,climbable(w,down) ? Kind.CLIMB : Kind.SWIM),water(w,down) ? 3 : 1.5);
        }
    }
    private static boolean lava(BlockView w,BlockPos p) {
        var fluid=w.getFluidState(p).getFluid();
        return fluid==net.minecraft.fluid.Fluids.LAVA || fluid==net.minecraft.fluid.Fluids.FLOWING_LAVA;
    }
    /** Lava in the ring of blocks round a body here: beside it, up to two under the feet or just over the head. */
    static boolean lavaBeside(BlockView w,BlockPos p) {
        var at=new BlockPos.Mutable();
        for (int x=-1;x<=1;x++) for (int z=-1;z<=1;z++) for (int y=-2;y<=2;y++)
            if (lava(w,at.set(p.getX()+x,p.getY()+y,p.getZ()+z))) return true;
        return false;
    }
    /** A wary walker never steps up to lava, and never opens a block with lava within two of it. */
    private static boolean safe(BlockView w,Step from,Step to,Options o) {
        // Already beside it, any way out must stay possible.
        if (lavaBeside(w,to.pos()) && !lavaBeside(w,from.pos())) return false;
        if (to.kind()==Kind.MINE || to.kind()==Kind.DIG) for (var cell:obstacles(w,from,to,o))
            for (var near:BlockPos.iterate(cell.add(-2,-2,-2),cell.add(2,2,2)))
                if (near.getManhattanDistance(cell)<=2 && lava(w,near)) return false;
        return true;
    }
    private static boolean mayPlace(Options o,BlockPos p) { return o.place()==null || o.place().test(p.asLong()); }
    /** Feet height while flying through a cell: just off its floor, as touching the ground ends the flight. */
    static final double HOVER=.12;
    static boolean airy(BlockView w,BlockPos p,Options o) {
        return clear(w,p.getX(),p.getY(),p.getY()+BODY+HOVER,p.getZ(),o) && !door(w.getBlockState(p)) && !door(w.getBlockState(p.up())) && !water(w,p);
    }
    private static void flights(BlockView w,Step from,Options o,Move out) {
        var p=from.pos();
        for (int dx=-1;dx<=1;dx++) for (int dz=-1;dz<=1;dz++) {
            if (dx==0 && dz==0) continue;
            var to=p.add(dx,0,dz);
            if (!airy(w,to,o) || dx!=0 && dz!=0 && !(airy(w,p.add(dx,0,0),o) && airy(w,p.add(0,0,dz),o))) continue;
            out.to(new Step(to,to.getY()+HOVER,Kind.FLY),dx!=0 && dz!=0 ? 1.414 : 1);
        }
        for (int dy=-1;dy<=1;dy+=2) {
            var to=p.up(dy);
            if (airy(w,to,o)) out.to(new Step(to,to.getY()+HOVER,Kind.FLY),1);
        }
    }

    // ---------------------------------------------------------------- mining

    /** The cells a body passes through on a mining move that still have something solid in them, from the top down. */
    static List<BlockPos> obstacles(BlockView w,Step from,Step to,Options o) {
        var out=new ArrayList<BlockPos>();
        var p=from.pos();
        var t=to.pos();
        if (to.kind()==Kind.DIG) { if (!open(w,t,o)) out.add(t); return out; }
        for (int y=t.getY()+1;y>p.getY()+1;y--) if (!open(w,p.withY(y),o)) out.add(p.withY(y));
        for (int y=Math.max(t.getY(),p.getY())+1;y>=t.getY();y--) if (!open(w,t.withY(y),o)) out.add(t.withY(y));
        return out;
    }
    private static boolean open(BlockView w,BlockPos p,Options o) { return clear(w,p.getX(),p.getY(),p.getY()+1,p.getZ(),o); }
    /** Cost of clearing the way for a mining move, or infinity when some of it has to stay or would let something in. */
    private static double clearing(BlockView w,List<BlockPos> cells,Options o) {
        double cost=0;
        for (var b:cells) {
            var s=w.getBlockState(b);
            if (hazard(s) || !s.getFluidState().isEmpty() || door(s)) return Double.POSITIVE_INFINITY;
            if (w.getBlockState(b.up()).getBlock() instanceof FallingBlock) return Double.POSITIVE_INFINITY;
            for (var d:Direction.values()) if (d!=Direction.DOWN && !w.getFluidState(b.offset(d)).isEmpty()) return Double.POSITIVE_INFINITY;
            cost+=o.miner().cost(b,s);
            if (cost>1e6) return Double.POSITIVE_INFINITY;
        }
        return cost;
    }
    /** A whole, harmless floor to step on after mining. */
    private static boolean floor(BlockView w,BlockPos p) {
        var s=w.getBlockState(p);
        if (hazard(s) || door(s)) return false;
        var shape=s.getCollisionShape(w,p);
        return !shape.isEmpty() && Math.abs(shape.getMax(Direction.Axis.Y)-1)<1e-4;
    }
    /** Mine a way ahead: level, one up or one down like stairs, through a wall with a drop behind it, or straight down. */
    private static void tunnels(BlockView w,Step from,Options o,Move out) {
        var p=from.pos();
        boolean dug=from.kind()==Kind.MINE || from.kind()==Kind.DIG;
        var own=w.getBlockState(p);
        for (var d:Direction.Type.HORIZONTAL) for (int dy=1;dy>=-1;dy--) {
            // Out of a doorway only straight through it.
            if (door(own) && (dy!=0 || doorAxis(own)!=d.getAxis())) continue;
            var t=p.offset(d).up(dy);
            if (doorAt(w,t.getX(),t.getY(),t.getZ()) || doorAt(w,t.getX(),t.getY()+1,t.getZ())) continue;
            var land=t;
            if (!floor(w,t.down())) {
                // Nothing to stand on behind it: fine when a safe drop ends on firm ground.
                if (dy!=0) continue;
                while (p.getY()-land.getY()<o.drop() && !floor(w,land.down()) && open(w,land.down(),o)) land=land.down();
                if (land==t || !floor(w,land.down()) || water(w,land)) continue;
            }
            if (land.getY()+1-from.y()>JUMP+1 || land.getY()-from.y()>JUMP) continue;
            var step=new Step(land,land.getY(),Kind.MINE);
            var cells=obstacles(w,from,step,o);
            if (cells.isEmpty() && !dug) continue;
            double cost=clearing(w,cells,o);
            if (cost<1e6) out.to(step,1+cost+(dy>0 ? 1 : 0)+danger(w,land));
        }
        var below=p.down();
        if (from.y()==p.getY() && !door(own) && floor(w,below.down())) {
            double cost=clearing(w,List.of(below),o);
            if (cost<1e6) out.to(new Step(below,below.getY(),Kind.DIG),1+cost);
        }
    }
    /** The side a block in this cell can be placed against by someone leaning out over it in direction {@code out}. */
    static Direction hold(BlockView w,BlockPos cell,Direction out) {
        for (var d:List.of(out,out.rotateYClockwise(),out.rotateYCounterclockwise(),out.getOpposite())) if (solid(w,cell.offset(d))) return d;
        return null;
    }
    private static boolean solid(BlockView w,BlockPos p) {
        var s=w.getBlockState(p);
        return s.isFullCube(w,p) && !AutoBuild.interactive(s);
    }
    private static boolean doorAt(BlockView w,int x,int y,int z) { return door(w.getBlockState(new BlockPos(x,y,z))); }
    /** Extra cost beside lava, fire and other harmful blocks, so routes keep a block away where there is room. */
    private static double danger(BlockView w,BlockPos p) {
        return risky(w,p) ? 3 : 0;
    }
    static boolean risky(BlockView w,BlockPos p) {
        for (var d:Direction.Type.HORIZONTAL) {
            var n=p.offset(d);
            if (hazard(w.getBlockState(n)) || hazard(w.getBlockState(n.down()))) return true;
        }
        return false;
    }
    /** A drop of more than three blocks right beside this place. */
    static boolean ledge(BlockView w,BlockPos p,Options o) {
        for (var d:Direction.Type.HORIZONTAL) if (clear(w,p.getX()+d.getOffsetX(),p.getY()-3,p.getY()+1,p.getZ()+d.getOffsetZ(),o)) return true;
        return false;
    }
    /** Is this move still possible? Asked while walking, since the world may have changed since the search. */
    static boolean valid(BlockView w,Step from,Step to,Options o) {
        boolean[] ok={false};
        moves(w,from,o,(s,cost)->ok[0]|=s.pos().equals(to.pos()));
        return ok[0];
    }
}
