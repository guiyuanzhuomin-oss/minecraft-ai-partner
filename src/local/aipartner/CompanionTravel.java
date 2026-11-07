package local.aipartner;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Local locomotion. Vanilla navigation handles walking; short verified arcs bridge gaps. */
public final class CompanionTravel {
    private static final double JUMP_POWER = .42;
    private static final double AIR_DRAG = .91;
    private final CompanionEntity companion;
    private Vec3 destination;
    private int requestedAt, flightTicks, jumps, nextPlan;
    private double walkingSpeed = 1;
    private String pace = "auto";

    private record Jump(Vec3 landing, Vec3 velocity) { }

    public CompanionTravel(CompanionEntity companion) { this.companion = companion; }
    public boolean isJumping() { return flightTicks > 0; }

    public void setPace(String value) {
        if (!java.util.Set.of("auto", "walk", "sprint").contains(value))
            throw new IllegalArgumentException("速度须为auto、walk或sprint");
        pace = value;
    }
    public String pace() { return pace; }

    public boolean moveTo(Vec3 target, double speed) {
        destination = target;
        requestedAt = companion.tickCount;
        walkingSpeed = speed;
        if (isJumping()) return true;
        return companion.getNavigation().moveTo(target.x, target.y, target.z, speed);
    }

    public void stop() {
        destination = null;
        flightTicks = 0;
        companion.setSprinting(false);
        companion.getNavigation().stop();
    }

    public void jump() {
        if (!companion.onGround() || companion.isPassenger() || companion.isInWater()
                || companion.isResting() || !clear(companion.position().add(0, 1.3, 0)))
            throw new IllegalArgumentException("伙伴需要站稳并有足够的头顶空间才能跳跃");
        launch(new Vec3(0, JUMP_POWER, 0));
    }

    public void tick(ServerPlayer owner) {
        if (owner == null || owner.level() != companion.level() || !owner.isAlive()
                || companion.isPassenger() || companion.isResting()
                || owner.containerMenu instanceof CompanionMenu) {
            stop();
            return;
        }
        if (isJumping()) {
            companion.getNavigation().stop();
            companion.getMoveControl().setWait();
            companion.setSpeed(0);
            if (++flightTicks > 24 || companion.onGround() && flightTicks > 2) {
                flightTicks = 0;
                requestedAt = companion.tickCount;
            }
            return;
        }
        if (destination == null || companion.tickCount - requestedAt > 24) {
            companion.setSprinting(false);
            return;
        }
        double distance = companion.position().distanceToSqr(destination);
        boolean sprint = pace.equals("sprint") || pace.equals("auto")
                && distance > (companion.getTarget() == null ? 25 : 9);
        sprint = sprint && !companion.isInWater();
        if (companion.isSprinting() != sprint) companion.setSprinting(sprint);
        companion.getNavigation().setSpeedModifier(walkingSpeed * (sprint ? 1.2 : 1));
        if (!companion.onGround() || companion.isInWater() || companion.isInLava()
                || distance < 2.25 || companion.tickCount < nextPlan) return;
        nextPlan = companion.tickCount + 5;

        Vec3 direction = destination.subtract(companion.position()).multiply(1, 0, 1).normalize();
        Vec3 ahead = companion.position().add(direction.scale(.9));
        // An ordinary clear path keeps the original door handling and route choice.
        if (clear(ahead) && supported(ahead) && !companion.horizontalCollision) return;
        var path = companion.getNavigation().getPath();
        if (path != null && path.canReach() && !path.isDone()) {
            Vec3 step = path.getNextEntityPos(companion).subtract(companion.position());
            if (step.horizontalDistanceSqr() > .1 && step.normalize().dot(direction) < .4) return;
        }
        Jump best = null;
        double bestScore = distance - .5;
        BlockPos start = companion.blockPosition();
        for (BlockPos block : BlockPos.betweenClosed(start.offset(-4, -2, -4), start.offset(4, 1, 4))) {
            Vec3 landing = Vec3.atBottomCenterOf(block);
            Vec3 delta = landing.subtract(companion.position());
            double horizontal = delta.horizontalDistance();
            double score = landing.distanceToSqr(destination);
            if (horizontal < 1 || horizontal > 3.6 || score >= bestScore
                    || delta.multiply(1, 0, 1).normalize().dot(direction) < .35
                    || !clear(landing) || !supported(landing)) continue;
            Jump candidate = plan(landing);
            if (candidate != null) { best = candidate; bestScore = score; }
        }
        if (best != null) launch(best.velocity());
    }

    private AABB body(Vec3 feet) {
        double halfWidth = companion.getBbWidth() / 2;
        return new AABB(feet.x - halfWidth, feet.y + .002, feet.z - halfWidth,
                feet.x + halfWidth, feet.y + companion.getBbHeight(), feet.z + halfWidth);
    }

    private boolean clear(Vec3 feet) {
        AABB box = body(feet);
        for (BlockPos p : BlockPos.betweenClosed(BlockPos.containing(box.minX, box.minY, box.minZ),
                BlockPos.containing(box.maxX, box.maxY, box.maxZ))) {
            if (!companion.level().hasChunkAt(p) || !companion.level().isInWorldBounds(p)) return false;
        }
        return companion.level().noBlockCollision(companion, box)
                && companion.level().noBorderCollision(companion, box)
                && !companion.level().containsAnyLiquid(box);
    }

    private boolean supported(Vec3 feet) {
        AABB sole = body(feet).setMaxY(feet.y + .01).move(0, -.08, 0);
        return !companion.level().noBlockCollision(companion, sole)
                && companion.level().getFluidState(BlockPos.containing(feet.add(0, -.1, 0))).isEmpty();
    }

    private Jump plan(Vec3 landing) {
        Vec3 start = companion.position();
        double height = 0, vertical = JUMP_POWER;
        int duration = 0;
        for (int tick = 1; tick <= 18; tick++) {
            height += vertical;
            if (vertical < 0 && height <= landing.y - start.y) { duration = tick; break; }
            vertical = (vertical - .08) * .98;
        }
        if (duration == 0) return null;
        double travel = (1 - Math.pow(AIR_DRAG, duration)) / (1 - AIR_DRAG);
        Vec3 velocity = new Vec3((landing.x - start.x) / travel, JUMP_POWER, (landing.z - start.z) / travel);
        if (velocity.horizontalDistance() > .5) return null;
        Vec3 point = start, motion = velocity;
        for (int tick = 1; tick <= duration; tick++) {
            Vec3 next = point.add(motion);
            if (tick == duration) next = new Vec3(next.x, landing.y, next.z);
            // Sweep at half ticks too, so thin walls and low ceilings reject the arc.
            if (!clear(point.lerp(next, .5)) || !clear(next)) return null;
            point = next;
            motion = new Vec3(motion.x * AIR_DRAG, (motion.y - .08) * .98, motion.z * AIR_DRAG);
        }
        return new Jump(landing, velocity);
    }

    private void launch(Vec3 velocity) {
        companion.getNavigation().stop();
        companion.getMoveControl().setWait();
        companion.setSpeed(0);
        companion.jumpFromGround();
        companion.setDeltaMovement(velocity);
        companion.setOnGround(false);
        flightTicks = 1;
        jumps++;
    }

    public JsonObject status() {
        JsonObject result = new JsonObject();
        result.addProperty("pace", pace);
        result.addProperty("sprinting", companion.isSprinting());
        result.addProperty("jumping", isJumping());
        result.addProperty("jumps", jumps);
        return result;
    }
}
