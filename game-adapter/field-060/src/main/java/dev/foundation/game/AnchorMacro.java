package dev.foundation.game;

import net.minecraft.block.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.mob.HostileEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.projectile.FireballEntity;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.item.ItemPlacementContext;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.*;
import net.minecraft.util.math.*;
import net.minecraft.world.RaycastContext;
import net.minecraft.world.dimension.DimensionTypes;

/** One anchor at a time. Only server block updates advance a pending interaction. */
final class AnchorMacro {
    private enum Action {
        PLACE("Place"), CHARGE("Charge"), COVER("Cover"), DETONATE("Detonate");
        final String label;
        Action(String label) { this.label=label; }
    }
    // Manual plans keep the actual face and point clicked, even after the mouse moves.
    private record Plan(BlockPos pos, BlockHitResult placement, LivingEntity target, double damage, double self, double distance) {}
    private Plan plan;
    private BlockPos cover;
    private ClientWorld level;
    private Action action;
    private int startSlot, selected=-1, switchWait;
    private PlayerEntity switchingPlayer;
    private int waiting, delay, idle, fireCooldown, reportTicks, aimTicks;
    private BlockState confirmed;
    private static final String EMPTY="Target —  ·  Self —";
    String prediction=EMPTY, status="Ready";
    int placed, hits, deflected;

    void reset() {
        placed=hits=deflected=fireCooldown=0;
        clear("Ready",0);
    }
    private void clear(String message,int cooldown) {
        if (switchingPlayer!=null && switchingPlayer.getInventory().getSelectedSlot()==selected)
            switchingPlayer.getInventory().setSelectedSlot(startSlot);
        switchingPlayer=null;
        selected=-1;
        switchWait=0;
        status=message;
        plan=null; cover=null;
        level=null;
        action=null;
        confirmed=null;
        delay=waiting=aimTicks=0;
        idle=cooldown;
        reportTicks=cooldown==0 ? 0 : 50;
        if (cooldown==0) prediction=EMPTY;
    }

    // A predicted placement/charge can be visible locally before the server accepts it.
    // Track both incoming block changes and the final state applied by vanilla on acknowledgement.
    void received(ClientWorld world,BlockPos pos,BlockState state) {
        if (waiting>0 && world==level && plan!=null && (action==Action.COVER ? cover : plan.pos).equals(pos)) confirmed=state;
    }
    private static boolean charged(BlockState state) {
        return state.isOf(Blocks.RESPAWN_ANCHOR) && state.get(RespawnAnchorBlock.CHARGES)>0;
    }
    private boolean awaitingServer() {
        var actual=level.getBlockState(action==Action.COVER ? cover : plan.pos);
        if (action==Action.COVER && confirmed==actual && actual.isOf(Blocks.OBSIDIAN)) {
            waiting=0; confirmed=null; action=Action.DETONATE;
            return false;
        }
        if (confirmed!=null && confirmed==actual) {
            boolean anchor=actual.isOf(Blocks.RESPAWN_ANCHOR);
            if (action==Action.DETONATE && !anchor) {
                hits++;
                clear("Anchor removed",5+delay);
                return true;
            }
            if ((action==Action.PLACE && anchor) || (action==Action.CHARGE && charged(actual))) {
                if (action==Action.PLACE) placed++;
                action=charged(actual) ? Action.DETONATE : Action.CHARGE;
                confirmed=null;
                waiting=aimTicks=0;
                return false;
            }
        }
        if (--waiting<=0) clear(action.label+" unconfirmed",10);
        return true;
    }

    private static boolean eligible(PlayerEntity p, LivingEntity e, Settings s) {
        if (p==e || !e.isAlive() || e.isRemoved() || e.isSpectator() || p.isTeammate(e)) return false;
        return e instanceof PlayerEntity other ? s.anchorPlayers && !other.isCreative()
            : s.anchorHostiles && e instanceof HostileEntity;
    }
    private static boolean support(BlockState b) {
        return b.isOf(Blocks.BEDROCK) || b.isOf(Blocks.OBSIDIAN);
    }
    private static BlockHitResult trace(MinecraftClient c,BlockPos block,Vec3d point,double reach) {
        var eye=c.player.getEyePos();
        var hit=c.world.raycast(new RaycastContext(eye,point,RaycastContext.ShapeType.OUTLINE,
            RaycastContext.FluidHandling.NONE,c.player));
        if (hit.getType()!=HitResult.Type.BLOCK || !hit.getBlockPos().equals(block) || hit.isInsideBlock()
            || eye.distanceTo(hit.getPos())>reach) return null;
        return hit;
    }
    private static BlockHitResult aimed(MinecraftClient c, BlockPos pos, double reach) {
        if (c.crosshairTarget instanceof EntityHitResult) return null;
        var ray=c.player.raycast(reach,1f,false);
        return ray instanceof BlockHitResult hit && hit.getType()==HitResult.Type.BLOCK &&
            !hit.isInsideBlock() && pos.equals(hit.getBlockPos()) ? hit : null;
    }
    // Only accept solid blast-resistant cover intersecting the path to the player's lower body.
    private boolean protectedByCover(MinecraftClient c) {
        var feet=c.player.getEntityPos().add(0,.35,0);
        var hit=level.raycast(new RaycastContext(feet,Vec3d.ofCenter(plan.pos),
            RaycastContext.ShapeType.COLLIDER,RaycastContext.FluidHandling.NONE,c.player));
        return hit.getType()==HitResult.Type.BLOCK && !hit.getBlockPos().equals(plan.pos)
            && support(level.getBlockState(hit.getBlockPos()));
    }
    private BlockHitResult coverHit(MinecraftClient c,double reach) {
        var feet=c.player.getEntityPos().add(0,.35,0);
        var end=Vec3d.ofCenter(plan.pos);
        double distance=feet.distanceTo(end);
        for(double step=.5;step<distance;step+=.25) {
            var candidate=BlockPos.ofFloored(feet.lerp(end,step/distance));
            if (candidate.equals(plan.pos) || !free(c,candidate)) continue;
            var base=candidate.down();
            if (!level.getBlockState(base).isSideSolidFullSquare(level,base,Direction.UP)) continue;
            var hit=trace(c,base,Vec3d.ofBottomCenter(candidate).add(0,-.001,0),reach);
            if (hit==null || hit.getSide()!=Direction.UP) continue;
            // The new block must not cut off the player's actual aim.
            var eye=c.player.getEyePos();
            var aim=aimed(c,plan.pos,reach);
            if (aim==null || new Box(candidate).raycast(eye,aim.getPos()).isPresent()) continue;
            cover=candidate;
            return hit;
        }
        return null;
    }
    private static boolean free(MinecraftClient c,BlockPos pos) {
        return c.world.isChunkLoaded(pos) && !c.world.isOutOfHeightLimit(pos)
            && c.world.getWorldBorder().contains(pos) && c.world.getBlockState(pos).isReplaceable()
            && c.world.canPlace(Blocks.RESPAWN_ANCHOR.getDefaultState(),pos,ShapeContext.of(c.player));
    }
    static boolean aimedAnchor(MinecraftClient c,BlockHitResult hit) {
        return hit!=null && hit.getType()==HitResult.Type.BLOCK
            && c.world.getBlockState(hit.getBlockPos()).isOf(Blocks.RESPAWN_ANCHOR);
    }
    private static boolean direct(MinecraftClient c,BlockHitResult hit) {
        if (hit==null || hit.getType()!=HitResult.Type.BLOCK) return false;
        var block=c.world.getBlockState(hit.getBlockPos());
        return block.isOf(Blocks.RESPAWN_ANCHOR) || support(block)
            || c.player.getMainHandStack().isOf(Items.RESPAWN_ANCHOR);
    }

    // Power 5, with a sampled line of sight and armor/toughness reduction. The anchor
    // itself vanishes before the blast, so a ray ending on it counts as exposed.
    private static double estimate(ClientWorld world,BlockPos pos,LivingEntity entity) {
        if (entity instanceof PlayerEntity p && p.isCreative()) return 0;
        Vec3d center=Vec3d.ofCenter(pos);
        double falloff=1-entity.getEntityPos().distanceTo(center)/10;
        if (falloff<=0) return 0;
        Box box=entity.getBoundingBox();
        int visible=0;
        for (int i=0;i<9;i++) {
            Vec3d sample=i==8 ? box.getCenter() : new Vec3d(
                MathHelper.lerp((i&1)==0?.1:.9,box.minX,box.maxX),
                MathHelper.lerp((i&2)==0?.1:.9,box.minY,box.maxY),
                MathHelper.lerp((i&4)==0?.1:.9,box.minZ,box.maxZ));
            var hit=world.raycast(new RaycastContext(sample,center,RaycastContext.ShapeType.COLLIDER,
                RaycastContext.FluidHandling.NONE,entity));
            if (hit.getType()==HitResult.Type.MISS || hit.getBlockPos().equals(pos)) visible++;
        }
        if (visible==0) return 0;
        double impact=falloff*visible/9.0;
        double raw=Math.floor(35*(impact*impact+impact)+1);
        double armor=entity.getArmor(), toughness=entity.getAttributeValue(EntityAttributes.ARMOR_TOUGHNESS);
        double reduction=Math.min(20,Math.max(.2*armor,armor-raw/(2+toughness/4)));
        return raw*(1-reduction/25);
    }

    private boolean start(MinecraftClient c,Settings s,BlockHitResult click,double reach) {
        var p=c.player;
        prediction=EMPTY;
        boolean manual=direct(c,click);
        if (!manual) { clear("Aim at a block",5); return false; }
        startSlot=p.getInventory().getSelectedSlot();
        if (manual && (p.getEyePos().distanceTo(click.getPos())>reach || click.isInsideBlock())) {
            clear("Beyond reach ("+reach+"m)",5);
            return true;
        }
        if (aimedAnchor(c,click)) {
            var pos=click.getBlockPos();
            action=charged(c.world.getBlockState(pos)) ? Action.DETONATE : Action.CHARGE;
            plan=new Plan(pos,null,null,0,0,0);
        } else {
            if (!equipped(p)) {
                clear(slot(p,Items.RESPAWN_ANCHOR)<0 ? "Need anchor in hotbar" : "Need glowstone block",5);
                return manual;
            }

            var stack=p.getInventory().getStack(slot(p,Items.RESPAWN_ANCHOR));
            var ctx=new ItemPlacementContext(p,Hand.MAIN_HAND,stack,click);
            var pos=ctx.getBlockPos().toImmutable();
            if (!ctx.canPlace() || !free(c,pos)) {
                clear("Placement blocked",5);
                return true;
            }
            plan=new Plan(pos,click,null,0,0,0);
            action=Action.PLACE;
        }
        level=c.world;
        reportTicks=idle=0;
        return true;
    }

    private boolean deflect(MinecraftClient c,Settings s) {
        if (fireCooldown>0) { fireCooldown--; return false; }
        var p=c.player;
        FireballEntity threat=null;
        for (var fire:c.world.getEntitiesByClass(FireballEntity.class,p.getBoundingBox().expand(6),
                f->f.isAlive() && f.getOwner()!=p && p.canInteractWithEntity(f,0) && p.canSee(f))) {
            var v=fire.getVelocity();
            var delta=p.getBoundingBox().getCenter().subtract(fire.getBoundingBox().getCenter());
            double approach=v.dotProduct(delta);
            if (approach<=0 || delta.subtract(v.multiply(approach/v.lengthSquared())).lengthSquared()>2.25) continue;
            if (threat==null || p.squaredDistanceTo(fire)<p.squaredDistanceTo(threat)) threat=fire;
        }
        if (threat==null) return false;
        status="Deflecting fireball";
        if (!(c.crosshairTarget instanceof EntityHitResult hit) || hit.getEntity()!=threat) return false;
        {
            c.interactionManager.attackEntity(p,threat);
            if (s.anchorSwing) p.swingHand(Hand.MAIN_HAND);
            deflected++;
            fireCooldown=2;
        }
        return true;
    }

    private static int slot(PlayerEntity p,Item item) {
        var inv=p.getInventory();
        for (int i=0;i<9;i++) {
            int n=(inv.getSelectedSlot()+i)%9;
            var stack=inv.getStack(n);
            if (item==null ? !stack.isOf(Items.GLOWSTONE) : stack.isOf(item)) return n;
        }
        return -1;
    }

    private void interact(MinecraftClient c,Settings s,BlockHitResult hit) {
        var p=c.player;
        var inv=p.getInventory();
        int next=action==Action.DETONATE ? (s.explodeSlot==0 ? startSlot : s.explodeSlot-1) : slot(p,switch(action) {
            case COVER -> Items.OBSIDIAN;
            case PLACE -> Items.RESPAWN_ANCHOR;
            case CHARGE -> Items.GLOWSTONE;
            case DETONATE -> null;
        });
        if (next<0) {
            clear(switch(action) {
                case COVER -> "Safe Anchor needs obsidian";
                case PLACE -> "Need anchor in hotbar";
                case CHARGE -> "Need glowstone block";
                case DETONATE -> "Need non-glowstone slot";
            },5);
            return;
        }
        if (action==Action.DETONATE && inv.getStack(next).isOf(Items.GLOWSTONE)) {
            clear("Explode slot has glowstone",5);
            return;
        }
        if (inv.getSelectedSlot()!=next) {
            switchingPlayer=p;
            selected=next;
            inv.setSelectedSlot(next);
            // Leave a full client tick for normal selected-slot synchronization before use.
            switchWait=s.anchorSwitchDelay;
            status=action==Action.COVER ? "Selecting obsidian" : action==Action.CHARGE ? "Selecting glowstone" : "Selecting explode slot";
            return;
        }
        if (switchWait>0) { switchWait--; return; }
        if (action==Action.PLACE || action==Action.COVER) {
            var ctx=new ItemPlacementContext(p,Hand.MAIN_HAND,p.getMainHandStack(),hit);
            if (!ctx.canPlace() || !ctx.getBlockPos().equals(action==Action.COVER ? cover : plan.pos)) {
                clear("Placement changed",5);
                return;
            }
        }
        confirmed=null;
        var result=c.interactionManager.interactBlock(p,Hand.MAIN_HAND,hit);
        // Some render optimizers temporarily replace a charged anchor on use.
        // Still require the server removal before counting a hit.
        if (!result.isAccepted() && !(action==Action.DETONATE &&
            !level.getBlockState(plan.pos).isOf(Blocks.RESPAWN_ANCHOR))) {
            clear(action.label+" refused",8);
            return;
        }
        if (s.anchorSwing) p.swingHand(Hand.MAIN_HAND);
        waiting=60;
        delay=AutoCrystal.delay(action==Action.CHARGE && !s.anchorInstant ? s.anchorDelay : 0,s.anchorJitter);
        status=switch(action) {
            case COVER -> "Placing cover";
            case PLACE -> "Placing";
            case CHARGE -> "Charging";
            case DETONATE -> "Detonating";
        };
    }

    static boolean equipped(PlayerEntity p) {
        return slot(p,Items.RESPAWN_ANCHOR)>=0 && slot(p,Items.GLOWSTONE)>=0;
    }

    boolean cycling() { return plan!=null; }

    /** Start once per press. A release is never a cancellation or another action. */
    boolean tick(MinecraftClient c,Settings s,boolean blocked,boolean clicked,BlockHitResult click) {
        if (!s.anchorMacro || blocked) { clear("Paused",0); return false; }
        var p=c.player;
        var inv=p.getInventory();
        if (plan==null && !p.getMainHandStack().isOf(Items.RESPAWN_ANCHOR)) {
            clear("Hold a respawn anchor",0);
            return false;
        }
        if (plan!=null) {
            var original=inv.getStack(startSlot);
            boolean consumed=(action!=Action.PLACE || waiting>0) && original.isEmpty();
            if (inv.getSelectedSlot()!=(selected<0 ? startSlot : selected)
                || (!original.isOf(Items.RESPAWN_ANCHOR) && !consumed)) {
                clear("Hotbar changed",5);
                return false;
            }
        }
        double reach=Math.min(s.anchorReach,p.getBlockInteractionRange());
        if (plan!=null && !(action==Action.DETONATE && waiting>0)) {
            boolean placing=action==Action.PLACE && !c.world.getBlockState(plan.pos).isOf(Blocks.RESPAWN_ANCHOR);
            if (aimed(c,placing ? plan.placement.getBlockPos() : plan.pos,reach)==null) {
                clear("Looked away",5); return true;
            }
        }
        if (plan==null && s.anchorDeflect && !clicked && waiting==0 && deflect(c,s)) return true;
        if (plan==null && !clicked) {
            if (idle>0) idle--;
            if (reportTicks>0) reportTicks--;
            if (s.anchorClickRmb) {
                if (reportTicks==0) clear("Click RMB",0);
                return false;
            }
            if (idle>0) return false;
        }
        // Custom arenas can have their own world key while using a vanilla dimension type.
        if (c.world.getDimensionEntry().matchesKey(DimensionTypes.THE_NETHER)) {
            clear("Nether: anchors set spawn",5);
            return false;
        }
        if (waiting>0 && awaitingServer()) return true;
        if (p.isSneaking() || p.getOffHandStack().isOf(Items.GLOWSTONE)) {
            clear(p.isSneaking() ? "Release sneak" : "Move offhand glowstone",5);
            return false;
        }
        if (plan==null) {
            if (!s.anchorClickRmb && c.crosshairTarget instanceof BlockHitResult aimed) click=aimed;
            boolean claimed=start(c,s,click,reach);
            if (plan==null) return claimed;
        }
        var pos=plan.pos;
        var target=plan.target;
        if (level!=c.world || !level.isChunkLoaded(pos) || !level.getWorldBorder().contains(pos)
            || (target!=null && !eligible(p,target,s))) {
            clear("Target unavailable",4);
            return true;
        }
        BlockHitResult hit;
        if (action==Action.PLACE) {
            var original=plan.placement;
            var base=original.getBlockPos();
            if (!free(c,pos) || (target!=null && !support(level.getBlockState(base)))) {
                clear("Placement blocked",4);
                return true;
            }
            hit=aimed(c,base,reach);
            if (hit!=null && hit.getSide()!=original.getSide()) hit=null;
        } else {
            var state=level.getBlockState(pos);
            if (!state.isOf(Blocks.RESPAWN_ANCHOR)) { clear("Anchor no longer there",4); return true; }
            if (charged(state)) action=Action.DETONATE;
            else if (action==Action.DETONATE || action==Action.COVER) { clear("Anchor lost charge",4); return true; }
            hit=aimed(c,pos,reach);
            if (hit==null) { clear("Looked away",5); return true; }
            if (s.safeAnchor && action==Action.DETONATE && !protectedByCover(c)) {
                if (cover!=null && level.getBlockState(cover).isOf(Blocks.OBSIDIAN)) {
                    clear("Cover no longer protects you",5); return true;
                }
                hit=coverHit(c,reach);
                if (hit==null) { clear("No clear cover position",5); return true; }
                action=Action.COVER;
            }
        }
        if (hit==null) { clear(action.label+" out of reach",4); return true; }
        double damage=target==null ? 0 : estimate(level,pos,target), self=estimate(level,pos,p);
        prediction=(target==null ? "Aimed" : "Target ~"+Math.round(damage)+" HP")+"  ·  Self ~"+Math.round(self)+" HP";
        if ((!s.safeAnchor || action==Action.DETONATE) && self>s.anchorMax) { clear("Self limit "+s.anchorMax+" HP",4); return true; }
        if (target!=null && damage<s.anchorMin) { clear("Below "+s.anchorMin+" HP damage",4); return true; }
        if (delay>0) { status=action.label+" in "+delay--+"t"; return true; }
        interact(c,s,hit);
        return true;
    }
}
