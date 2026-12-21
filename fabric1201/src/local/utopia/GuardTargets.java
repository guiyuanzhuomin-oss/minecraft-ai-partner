package local.utopia;

import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.Ownable;
import net.minecraft.entity.SpawnGroup;
import net.minecraft.entity.Tameable;
import net.minecraft.entity.ai.brain.MemoryModuleType;
import net.minecraft.entity.boss.dragon.EnderDragonEntity;
import net.minecraft.entity.boss.dragon.phase.AbstractSittingPhase;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.mob.Monster;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

final class GuardTargets {
    private GuardTargets() {}

    static boolean friendly(LivingEntity entity, PlayerEntity leader, PlayerEntity partner) {
        if (entity instanceof PlayerEntity || entity.isTeammate(leader) || entity.isTeammate(partner)) return true;
        if (entity instanceof Tameable pet) {
            var owner = pet.getOwnerUuid();
            if (leader.getUuid().equals(owner) || partner.getUuid().equals(owner)) return true;
        }
        if (entity instanceof Ownable summon) {
            var owner = summon.getOwner();
            return owner == leader || owner == partner;
        }
        return false;
    }

    static boolean monster(LivingEntity entity) {
        return entity instanceof Monster || entity.getType().getSpawnGroup() == SpawnGroup.MONSTER;
    }

    static void intercept(LivingEntity entity,PlayerEntity leader,PlayerEntity partner,boolean protectNamed) {
        if(!(entity instanceof MobEntity mob) || protectNamed && mob.hasCustomName())return;
        var brain=mob.getBrain();
        var type=MemoryModuleType.ATTACK_TARGET;
        boolean direct=mob.getTarget()==leader;
        boolean remembered=brain.hasMemoryModuleWithValue(type,leader);
        if(!direct && !remembered || friendly(mob,leader,partner) || !mob.canTarget(partner) || !mob.canSee(partner))return;
        long expiry=remembered?brain.getMemoryExpiry(type):0;
        if(direct)mob.setTarget(partner);
        if(remembered)brain.remember(type,partner,expiry);
    }

    static boolean threatens(LivingEntity entity, PlayerEntity player) {
        if (entity instanceof MobEntity mob && mob.getTarget() == player) return true;
        if (player.getAttacker() == entity && player.age - player.getLastAttackedTime() <= 100) return true;
        var memory = entity.getBrain().getOptionalMemory(MemoryModuleType.ATTACK_TARGET);
        return memory != null && memory.orElse(null) == player;
    }

    record Hit(Entity entity, Vec3d aim, boolean visible, boolean inReach, boolean acceptsArrows) {
        boolean melee() { return visible && inReach; }
    }

    static Hit hit(PlayerEntity partner, LivingEntity target) {
        if (!(target instanceof EnderDragonEntity dragon)) {
            return new Hit(target, target.getEyePos(), partner.canSee(target),
                partner.squaredDistanceTo(target) < 10, true);
        }
        Vec3d eye = partner.getEyePos();
        boolean acceptsArrows = !(dragon.getPhaseManager().getCurrent() instanceof AbstractSittingPhase);
        Hit best = null;
        int bestRank = Integer.MAX_VALUE;
        double bestDistance = Double.POSITIVE_INFINITY;
        for (var part : dragon.getBodyParts()) {
            Box box = part.getBoundingBox();
            Vec3d point = new Vec3d(MathHelper.clamp(eye.x, box.minX, box.maxX),
                MathHelper.clamp(eye.y, box.minY, box.maxY), MathHelper.clamp(eye.z, box.minZ, box.maxZ))
                .lerp(box.getCenter(), .04);
            double distance = eye.squaredDistanceTo(point);
            var trace = new RaycastContext(eye, point, RaycastContext.ShapeType.COLLIDER,
                RaycastContext.FluidHandling.NONE, partner);
            boolean visible = partner.getWorld().raycast(trace).getType() == HitResult.Type.MISS;
            boolean inReach = distance <= 9;
            int rank = visible ? (inReach ? 0 : 2) : 4;
            if (part != dragon.head) rank++;
            if (rank < bestRank || (rank == bestRank && distance < bestDistance)) {
                bestRank = rank;
                bestDistance = distance;
                best = new Hit(part, point, visible, inReach, acceptsArrows);
                if (rank == 0) break;
            }
        }
        return best;
    }
}
