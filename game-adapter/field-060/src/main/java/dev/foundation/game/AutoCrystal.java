package dev.foundation.game;

import java.util.concurrent.ThreadLocalRandom;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.decoration.EndCrystalEntity;
import net.minecraft.entity.mob.HostileEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Items;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.*;
import net.minecraft.util.math.*;
import net.minecraft.world.RaycastContext;

/** Client tick controller. Uses ordinary hotbar selection, visible supports and vanilla interaction ranges. */
final class AutoCrystal {
    int placements, hits, pairs, deaths, pause, placeWait, hitWait;
    private int pairWindow, lastHit=-1, idle;
    private LivingEntity target;
    private long bobStart;
    private BlockPos pending;
    private int pendingTicks,retryTicks;
    private EndCrystalEntity tracking;
    boolean capturing;
    String status="Ready";

    void reset() {
        placements=hits=pairs=deaths=0;
        suspend();
    }
    private void suspend() {
        capturing=false;
        target=null;
        lastHit=-1;
        tracking=null;
        pending=null;
        pendingTicks=idle=pairWindow=pause=placeWait=hitWait=0;
        bobStart=0;
        status="Paused";
    }
    static int delay(int ticks,int spread) {
        return ticks+ThreadLocalRandom.current().nextInt(spread+1);
    }
    static boolean damageReady(boolean sync,int hurtTime) {
        return !sync || hurtTime<=0;
    }
    /** Round trip in ticks, so a slow answer isn't taken for a failed click. */
    static int lagTicks(int latencyMs) {
        return Math.clamp((latencyMs+49)/50,0,20);
    }
    private static int lag(MinecraftClient c) {
        var network=c.getNetworkHandler();
        var entry=network==null ? null : network.getPlayerListEntry(c.player.getUuid());
        return entry==null ? 0 : lagTicks(entry.getLatency());
    }
    double bob(Settings s) {
        if (!s.autoCrystal || !s.headBob || s.crystalMode!=Settings.CrystalMode.SILENT || bobStart==0) return 0;
        double phase=(System.nanoTime()-bobStart)/200_000_000.0;
        return phase>=1?0:.035*Math.sin(phase*Math.PI);
    }
    private void acted(Settings s) {
        if (s.headBob && s.crystalMode==Settings.CrystalMode.SILENT) bobStart=System.nanoTime();
    }
    private static boolean valid(PlayerEntity self,LivingEntity other,Settings s) {
        if (other==self || !other.isAlive() || other.isRemoved() || other.isSpectator() ||
            self.isTeammate(other) || self.squaredDistanceTo(other)>s.combatRange*s.combatRange) return false;
        return other instanceof PlayerEntity p ? s.targetPlayers && !p.isCreative() :
            s.targetHostiles && other instanceof HostileEntity;
    }
    private LivingEntity nearest(MinecraftClient c,Settings s) {
        var player=c.player;
        LivingEntity best=null;
        for (var other:c.world.getEntitiesByClass(LivingEntity.class,player.getBoundingBox().expand(s.combatRange),
                e->valid(player,e,s))) {
            if ((best==null || player.squaredDistanceTo(other)<player.squaredDistanceTo(best)) && player.canSee(other)) best=other;
        }
        return best;
    }
    // ANBS+ favors separation from the player. This is a distance heuristic, not a damage guarantee.
    private double cost(Vec3d pos,PlayerEntity self,Settings s) {
        double distance=target.squaredDistanceTo(pos);
        if (distance>16) return Double.POSITIVE_INFINITY;
        if (s.crystalMode!=Settings.CrystalMode.ANBS) return distance;
        double own=self.squaredDistanceTo(pos);
        if (own<=distance) return Double.POSITIVE_INFINITY;
        return distance-.22*own;
    }
    private EndCrystalEntity attackable(MinecraftClient c,Settings s) {
        EndCrystalEntity best=null;
        double score=Double.POSITIVE_INFINITY;
        for (var entity:c.world.getEntitiesByClass(EndCrystalEntity.class,target.getBoundingBox().expand(4),
                e->e.isAlive() && e.getId()!=lastHit && c.player.canInteractWithEntity(e,0) && c.player.canSee(e))) {
            double value=cost(entity.getEntityPos(),c.player,s);
            if (value<score) { best=entity; score=value; }
            if (entity==tracking && value<Double.POSITIVE_INFINITY) return tracking;
        }
        return best;
    }
    private BlockHitResult support(MinecraftClient c,Settings s) {
        var self=c.player;
        var eye=self.getEyePos();
        double reach=self.getBlockInteractionRange(), score=Double.POSITIVE_INFINITY;
        BlockHitResult best=null;
        var origin=target.getBlockPos();
        for (var base:BlockPos.iterate(origin.add(-4,-2,-4),origin.add(4,1,4))) {
            if (!c.world.isChunkLoaded(base) || !c.world.getWorldBorder().contains(base)) continue;
            var state=c.world.getBlockState(base);
            if (!state.isOf(Blocks.OBSIDIAN) && !state.isOf(Blocks.BEDROCK)) continue;
            var above=base.up();
            var center=Vec3d.ofBottomCenter(above);
            double value=cost(center,self,s);
            if (value>=score || eye.distanceTo(center)>reach || !c.world.isAir(above) ||
                !c.world.getOtherEntities(null,new Box(above).stretch(0,1,0)).isEmpty()) continue;
            var ray=c.world.raycast(new RaycastContext(eye,center.add(0,-.02,0),RaycastContext.ShapeType.OUTLINE,
                RaycastContext.FluidHandling.NONE,self));
            if (ray.getType()!=HitResult.Type.BLOCK || !ray.getBlockPos().equals(base)) continue;
            best=ray; score=value;
        }
        return best;
    }
    private static BlockHitResult aimedBase(MinecraftClient c) {
        var ray=c.player.raycast(c.player.getBlockInteractionRange(),1f,false);
        if (!(ray instanceof BlockHitResult hit) || hit.getType()!=HitResult.Type.BLOCK
            || c.player.getEyePos().distanceTo(hit.getPos())>c.player.getBlockInteractionRange()) return null;
        var pos=hit.getBlockPos();
        if (!c.world.getWorldBorder().contains(pos) || !c.world.isChunkLoaded(pos)) return null;
        var state=c.world.getBlockState(pos);
        return state.isOf(Blocks.OBSIDIAN) || state.isOf(Blocks.BEDROCK) ? hit : null;
    }
    private static EndCrystalEntity aimedCrystal(MinecraftClient c,BlockHitResult base) {
        if (c.crosshairTarget instanceof EntityHitResult hit && hit.getEntity() instanceof EndCrystalEntity crystal)
            return crystal.isAlive() && !crystal.isRemoved() ? crystal : null;
        if (base==null) return null;
        var pos=base.getBlockPos().up();
        for (var crystal:c.world.getEntitiesByClass(EndCrystalEntity.class,new Box(pos),e->e.getBlockPos().equals(pos)))
            return crystal;
        return null;
    }
    private void place(MinecraftClient c,Settings s,BlockHitResult aimed) {
        Hand hand=Hand.MAIN_HAND;
        var hit=aimed!=null ? aimed : support(c,s);
        if (hit==null) { status="No clear support"; return; }
        if (aimed!=null) {
            var above=hit.getBlockPos().up();
            if (!c.world.isAir(above) || !c.world.getOtherEntities(null,new Box(above).stretch(0,1,0)).isEmpty()) {
                status="Support occupied";
                return;
            }
        }

        var result=c.interactionManager.interactBlock(c.player,hand,hit);
        placeWait=delay(s.placeDelay,s.jitter);
        if (!result.isAccepted()) { status="Placement refused"; return; }
        c.player.swingHand(hand);
        pending=hit.getBlockPos().up();
        pendingTicks=Math.max(4,placeWait+1)+lag(c);
        acted(s);
        status="Placing";
    }
    void tick(MinecraftClient c,Settings s,boolean blocked,boolean right,boolean useIsRight) {
        capturing=false;
        if (!s.autoCrystal) { suspend(); return; }
        if (!c.player.getMainHandStack().isOf(Items.END_CRYSTAL)) {
            suspend();
            status="Hold an end crystal";
            return;
        }
        if (blocked) {
            tracking=null;
            status="Paused"; bobStart=0; pairWindow=0;
            if (s.crystalHoldRmb && !right) { target=null; idle=0; }
            return;
        }
        if (placeWait>0) placeWait--;
        if (hitWait>0) hitWait--;
        if (pairWindow>0) pairWindow--;
        if (pending!=null) {
            if (!c.world.getEntitiesByClass(EndCrystalEntity.class,new Box(pending).expand(.1),
                    e->e.isAlive() && e.getBlockPos().equals(pending)).isEmpty()) {
                placements++; pending=null;
            } else if (--pendingTicks<=0) pending=null;
        }
        if (target!=null && target.isDead()) {
            deaths++;
            if (s.pauseKill) pause=s.killDelay;
            target=null;
            pairWindow=0;
        }
        if (!s.pauseKill) pause=0;
        if (!s.doubleTap) pairWindow=0;
        if (s.crystalHoldRmb && !right) {
            target=null;
            tracking=null;
            idle=pairWindow=0;
            bobStart=0;
            if (pause>0) pause--;
            status="Hold RMB";
            return;
        }
        // Suppress vanilla use only while crystal controls own the same mouse button.
        capturing=useIsRight && (s.autoPlace || s.autoHit);
        if (pause>0) { status="Target down • "+pause--+"t"; return; }
        if (idle>0) { idle--; return; }
        if (lastHit!=-1 && c.world.getEntityById(lastHit) instanceof EndCrystalEntity old && old.isAlive()
            && ++retryTicks>=6+lag(c)) { lastHit=-1; retryTicks=0; }
        if (target==null || !valid(c.player,target,s) || !c.player.canSee(target)) {
            target=nearest(c,s);
            pairWindow=0;
        }
        BlockHitResult aimed=null;
        EndCrystalEntity direct=null;
        if (right && s.crystalMode!=Settings.CrystalMode.ANBS) {
            aimed=aimedBase(c);
            direct=aimedCrystal(c,aimed);
            // Knockback can shift the support ray while a visible crystal is counting down.
            if (direct==null && tracking!=null && tracking.isAlive() && !tracking.isRemoved()
                && c.player.canInteractWithEntity(tracking,0) && c.player.canSee(tracking)
                && c.player.getRotationVec(1).dotProduct(tracking.getBoundingBox().getCenter()
                    .subtract(c.player.getEyePos()).normalize())>.75) direct=tracking;
        }
        if (target==null) {
            // Classic and Silent also work by aim when there is no nearby combat target.

            if ((aimed==null || !s.autoPlace) && (direct==null || !s.autoHit)) {
                capturing=false;
                status=right && s.crystalMode!=Settings.CrystalMode.ANBS ? "Aim at support or crystal" : "Scanning";
                if (!right) idle=3;
                return;
            }
        }
        if (s.autoHit) {
            var entity=direct!=null || aimed!=null || target==null ? direct : attackable(c,s);
            if (entity!=null && entity==direct && (!entity.isAlive() || entity.getId()==lastHit ||
                    !c.player.canInteractWithEntity(entity,0) || !c.player.canSee(entity))) {
                status="Waiting for reachable crystal";
                return;
            }
            if (entity==null) tracking=null;
            if (entity!=null) {
                // Time each distinct crystal from first sight, including the first hit of a pair.
                if (tracking!=entity) {
                    tracking=entity;
                    hitWait=delay(s.hitDelay,s.jitter);
                }
                if (hitWait>0) { status="Break in "+hitWait+"t"; return; }
                if (direct==null && target!=null && !damageReady(s.syncDamage,target.hurtTime)) {
                    status="Damage sync";
                    return;
                }
                tracking=null;
                c.interactionManager.attackEntity(c.player,entity);
                c.player.swingHand(Hand.MAIN_HAND);
                hits++; retryTicks=0; lastHit=entity.getId();
                boolean follow=s.doubleTap && pairWindow>0;
                if (follow) pairs++;
                if (s.doubleTap && !follow) {
                    pairWindow=20;
                    placeWait=Math.min(placeWait,1);
                } else {
                    pairWindow=0;
                }
                status=follow?"Double tap":"Hit";
                acted(s);
                return;
            }
        }
        if (s.autoPlace && placeWait==0 && pending==null && (target!=null || aimed!=null)) place(c,s,aimed);
        else status=pending!=null?"Waiting for crystal":hitWait>0?"Hit delay "+hitWait+"t":"Tracking";
    }
}
