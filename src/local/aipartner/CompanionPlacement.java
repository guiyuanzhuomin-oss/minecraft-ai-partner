package local.aipartner;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** Plan a precise, supported drop before detaching the carried companion. */
public final class CompanionPlacement {
    public static final double RANGE=10;
    private CompanionPlacement() { }
    public static Vec3 aimedPosition(ServerPlayer player,CompanionEntity c) {
        if(player.level()!=c.level())throw new IllegalArgumentException("伙伴与你不在同一维度");
        // The movement packet's yaw/pitch is the crosshair. LivingEntity's view
        // interpolation uses head yaw, which can lag behind a quick player turn.
        Vec3 from=player.getEyePosition(),to=from.add(player.getLookAngle().scale(RANGE));
        var hit=player.level().clip(new ClipContext(from,to,ClipContext.Block.COLLIDER,ClipContext.Fluid.NONE,player));
        if(hit.getType()!=HitResult.Type.BLOCK)throw new IllegalArgumentException("请对准10格内有落脚面的方块再放下伙伴");
        double width=c.getBbWidth()/c.getScale(),height=c.getBbHeight()/c.getScale();
        Vec3 feet=hit.getLocation().add(0,.002,0);
        if(hit.getDirection()==Direction.DOWN)throw new IllegalArgumentException("方块底面没有落脚位置，请对准地面或方块上表面");
        if(hit.getDirection()!=Direction.UP) {
            Vec3 outside=hit.getLocation().add(Vec3.atLowerCornerOf(hit.getDirection().getUnitVec3i()).scale(width/2+.02));
            var floor=player.level().clip(new ClipContext(outside.add(0,.05,0),outside.add(0,-3,0),ClipContext.Block.COLLIDER,ClipContext.Fluid.NONE,player));
            if(floor.getType()!=HitResult.Type.BLOCK||floor.getDirection()!=Direction.UP)
                throw new IllegalArgumentException("准星方块旁没有可站立的地面，伙伴仍抱在手中");
            feet=new Vec3(outside.x,floor.getLocation().y+.002,outside.z);
        }
        BlockPos pos=BlockPos.containing(feet);
        AABB room=new AABB(feet.x-width/2,feet.y,feet.z-width/2,feet.x+width/2,feet.y+height,feet.z+width/2).deflate(.001);
        if(!player.level().hasChunkAt(pos)||!player.level().isInWorldBounds(pos)
            ||!player.level().noBlockCollision(c,room)||!player.level().noBorderCollision(c,room)
            ||player.level().containsAnyLiquid(room)
            ||!player.level().getEntities(c,room,e->e.isAlive()&&!e.isSpectator()&&e.isPickable()).isEmpty())
            throw new IllegalArgumentException("准星位置容不下正常体型的伙伴，请换一个落脚位置");
        return feet;
    }
}
