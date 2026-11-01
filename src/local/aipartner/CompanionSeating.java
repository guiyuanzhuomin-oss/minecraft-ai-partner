package local.aipartner;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.Cushion;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** Owner-directed seating. No seat entities, block edits, or movement goals are added. */
public final class CompanionSeating {
    public static final double AIM_RANGE = 10;
    private static final String POSITIONED = "ai_partner_bridge:positioned_seat";
    private CompanionSeating() { }

    public static boolean isPositioned(CompanionEntity companion) {
        return companion.entityTags().contains(POSITIONED) || companion.getVehicle() instanceof Cushion;
    }

    /** Does not change REST itself, so entity mode setters can call this without recursion. */
    public static void clear(CompanionEntity companion) {
        companion.removeTag(POSITIONED);
        if (companion.getVehicle() instanceof Cushion) companion.stopRiding();
    }

    public static void stand(CompanionEntity companion) {
        clear(companion);
        companion.setResting(false);
        companion.getNavigation().stop();
    }

    public static void sitAt(ServerPlayer player, CompanionEntity companion) {
        checkOwner(player, companion);
        Vec3 from = player.getEyePosition();
        Vec3 to = from.add(player.getViewVector(1).scale(AIM_RANGE));
        var block = player.level().clip(new ClipContext(from, to, ClipContext.Block.OUTLINE, ClipContext.Fluid.ANY, player));
        double limit = block.getType() == HitResult.Type.MISS ? AIM_RANGE * AIM_RANGE : from.distanceToSqr(block.getLocation());
        var entity = ProjectileUtil.getEntityHitResult(player, from, to,
            player.getBoundingBox().expandTowards(to.subtract(from)).inflate(1),
            value -> value != companion && value.isAlive() && !value.isSpectator() && value.isPickable(), limit);
        if (entity != null) {
            if (entity.getEntity() instanceof Cushion cushion) sitOnCushion(player, companion, cushion);
            else throw invalid("这个实体不能用作座位，请对准空坐垫或方块表面。");
        } else if (block.getType() == HitResult.Type.BLOCK) {
            sitOnBlock(player, companion, block.getBlockPos());
        } else throw invalid("请对准 10 格内无遮挡的方块表面或空坐垫。");
    }

    public static void sitOnBlock(ServerPlayer player, CompanionEntity companion, BlockPos pos) {
        checkOwner(player, companion);
        var level = player.level();
        if (!level.hasChunkAt(pos)) throw invalid("座位所在区块尚未加载。");
        var state = level.getBlockState(pos);
        if (!state.getFluidState().isEmpty()) throw invalid("不能坐到水或岩浆里。");
        var shape = state.getCollisionShape(level, pos);
        double top = Double.NEGATIVE_INFINITY;
        for (AABB box : shape.toAabbs()) {
            if (box.minX <= 0.5 && box.maxX >= 0.5 && box.minZ <= 0.5 && box.maxZ >= 0.5) top = Math.max(top, box.maxY);
        }
        if (!Double.isFinite(top) || top <= 0) throw invalid("这个方块没有可以坐下的支撑面。");
        Vec3 feet = new Vec3(pos.getX() + 0.5, pos.getY() + top + 0.002, pos.getZ() + 0.5);
        validateDestination(player, companion, feet, null);
        prepare(companion);
        companion.teleportTo(feet.x, feet.y, feet.z);
        finish(player, companion);
    }

    public static void sitOnCushion(ServerPlayer player, CompanionEntity companion, Cushion cushion) {
        checkOwner(player, companion);
        if (cushion.level() != player.level() || !cushion.isAlive() || !cushion.survives()) throw invalid("坐垫已失去支撑。");
        if (!cushion.getPassengers().isEmpty() && !cushion.hasPassenger(companion)) throw invalid("这个坐垫已经有人坐了。");
        Vec3 feet = new Vec3(cushion.getX(), cushion.getBoundingBox().maxY + 0.002, cushion.getZ());
        validateDestination(player, companion, feet, cushion);
        if (companion.getVehicle() == cushion) return;
        prepare(companion);
        if (!companion.startRiding(cushion, true, false)) throw invalid("伙伴无法坐到这个坐垫上。");
        cushion.positionRider(companion);
        finish(player, companion);
        cushion.playSound(SoundEvents.CUSHION_SIT, 1, 1);
    }

    private static void checkOwner(ServerPlayer player, CompanionEntity companion) {
        if (!companion.belongsTo(player)) throw invalid("只能安排自己的伙伴坐下。");
        if (companion.level() != player.level()) throw invalid("请先把伙伴召回到身边。");
        if (companion.isCarried()) throw invalid("请先放下伙伴，再指定座位。");
        if (companion.distanceToSqr(player) > 16 * 16) throw invalid("伙伴需要在你 16 格以内才能指定座位。");
    }

    private static void validateDestination(ServerPlayer player, CompanionEntity companion, Vec3 feet, Entity seat) {
        var level = player.level();
        if (player.getEyePosition().distanceToSqr(feet) > AIM_RANGE * AIM_RANGE) throw invalid("座位超出 10 格范围。");
        if (!level.isInWorldBounds(BlockPos.containing(feet))) throw invalid("座位超出世界范围。");
        double half = companion.getBbWidth() / 2.0;
        AABB room = new AABB(feet.x - half, feet.y, feet.z - half,
            feet.x + half, feet.y + companion.getBbHeight(), feet.z + half).deflate(0.001);
        if (!level.noBlockCollision(companion, room) || !level.noBorderCollision(companion, room)
            || level.containsAnyLiquid(room)) throw invalid("座位空间被方块或液体挡住了。");
        if (!level.getEntities(companion, room, other -> other != seat && other.isAlive()
            && !other.isSpectator() && other.isPickable()).isEmpty()) throw invalid("座位上有其他实体，请换个位置。");
        if (!clearRay(player, player.getEyePosition(), feet.add(0, 0.1, 0))
            || !clearRay(companion, companion.getEyePosition(), feet.add(0, companion.getEyeHeight(), 0))
            || !clearRay(companion, companion.position().add(0, 0.35, 0), feet.add(0, 0.35, 0)))
            throw invalid("你或伙伴与座位之间有遮挡，请换个角度或先把伙伴带近。");
    }

    private static boolean clearRay(Entity source, Vec3 from, Vec3 to) {
        return source.level().clip(new ClipContext(from, to, ClipContext.Block.COLLIDER,
            ClipContext.Fluid.NONE, source)).getType() == HitResult.Type.MISS;
    }

    private static void prepare(CompanionEntity companion) {
        clear(companion);
        companion.combat.stop();
        companion.getNavigation().stop();
        companion.setTarget(null);
    }

    private static void finish(ServerPlayer player, CompanionEntity companion) {
        companion.setResting(true);
        companion.addTag(POSITIONED);
        companion.setDeltaMovement(Vec3.ZERO);
        companion.setYRot(player.getYRot());
        companion.setYHeadRot(player.getYRot());
        companion.setYBodyRot(player.getYRot());
        companion.resetFallDistance();
    }

    /** Drop the ground-seat marker when its supporting block is removed. */
    public static void tick(CompanionEntity companion) {
        if (!isPositioned(companion) || companion.isPassenger() || companion.tickCount % 10 != 0) return;
        var from = companion.position().add(0, 0.05, 0);
        var below = companion.level().clip(new ClipContext(from, from.add(0, -0.2, 0),
            ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, companion));
        if (below.getType() == HitResult.Type.MISS) stand(companion);
    }

    private static IllegalArgumentException invalid(String message) { return new IllegalArgumentException(message); }
}
