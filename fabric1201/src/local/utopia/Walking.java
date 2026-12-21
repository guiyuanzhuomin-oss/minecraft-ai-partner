package local.utopia;

import carpet.helpers.EntityPlayerActionPack.*;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.ai.pathing.Path;
import net.minecraft.entity.mob.ZombieEntity;
import net.minecraft.util.math.*;

// The unspawned humanoid supplies vanilla's pathfinder. The registered player supplies all movement.
final class Walking {
    String pace="auto";
    private ZombieEntity planner;
    private Path path;
    private java.util.Deque<BlockPos> terrain=new java.util.ArrayDeque<>();
    private int nextTerrainPlan;
    private Vec3d goal, lastPosition;
    private int planAt, lastProgress, lastStep=-1;
    void reset() { path=null;terrain.clear();nextTerrainPlan=0;goal=null;lastPosition=null;planAt=0;lastStep=-1; }
    void dispose() { reset();planner=null; }
    boolean step(Partner partner, Vec3d dest) {
        var bot=partner.bot; int now=partner.server.getTicks();
        // Waiting, aiming and menus are not failed movement attempts.
        if(lastStep<0 || now-lastStep>5 || goal!=null && goal.squaredDistanceTo(dest)>9) {
            lastPosition=bot.getPos();lastProgress=now;
            path=null;terrain.clear();planAt=0;
        }
        lastStep=now;
        if(planner==null || planner.getWorld()!=bot.getWorld()) {
            planner=EntityType.ZOMBIE.create(bot.getWorld());
            if(planner==null)return false;
            planner.getNavigation().getNodeMaker().setCanOpenDoors(true);
            planner.getNavigation().getNodeMaker().setCanEnterOpenDoors(true);
        }
        if(lastPosition==null || bot.getPos().subtract(lastPosition).horizontalLengthSquared()>.25
            || (bot.isClimbing() || bot.isOnGround()) && Math.abs(bot.getY()-lastPosition.y)>.75) {
            lastPosition=bot.getPos();lastProgress=now;
        }
        if(now-lastProgress>80){partner.idleMovement();reset();return false;}
        if(goal!=null && goal.squaredDistanceTo(dest)>3){terrain.clear();nextTerrainPlan=0;}
        if(terrain.isEmpty() && now>=planAt && (path==null || path.isFinished() || goal==null || goal.squaredDistanceTo(dest)>3 || now-lastProgress>18)){
            planner.refreshPositionAndAngles(bot.getX(),bot.getY(),bot.getZ(),bot.getYaw(),0);
            planner.setOnGround(bot.isOnGround());goal=dest;
            path=planner.getNavigation().findPathTo(BlockPos.ofFloored(dest),0);planAt=now+8;
            if(now>=nextTerrainPlan && (path==null || !path.reachesTarget() || now-lastProgress>18)) {
                terrain=TerrainRoute.find(bot,BlockPos.ofFloored(dest));
                nextTerrainPlan=now+30;
            }
        }
        Vec3d next=dest;
        while(!terrain.isEmpty()){
            Vec3d feet=Vec3d.ofBottomCenter(terrain.peekFirst());
            Vec3d diff=feet.subtract(bot.getPos());
            if(diff.horizontalLengthSquared()>.18 || Math.abs(diff.y)>.24)break;
            terrain.removeFirst();
        }
        if(!terrain.isEmpty())next=Vec3d.ofBottomCenter(terrain.peekFirst());
        else if(path!=null) {
            while(!path.isFinished()) {
                next=Vec3d.ofBottomCenter(path.getCurrentNodePos());
                if(next.subtract(bot.getPos()).horizontalLengthSquared()>.29 || next.y-bot.getY()>.6)break;
                path.next();
            }
            if(path.isFinished())next=dest;
        }
        var delta=next.subtract(bot.getPos());
        Vec3d horizontal=new Vec3d(delta.x,0,delta.z);
        if(horizontal.lengthSquared()<.04 && Math.abs(delta.y)<.4) {
            partner.idleMovement();return true;
        }
        openDoor(partner,bot.getBlockPos().add((int)Math.signum(delta.x),0,(int)Math.signum(delta.z)));
        boolean climb=TerrainRoute.ladder(bot,bot.getBlockPos());
        if(climb && (Math.abs(delta.y)>.22 || dest.y>bot.getY()+.45 && horizontal.lengthSquared()<.2)){
            partner.pack().stopMovement();
            double vertical=delta.y<-.22?-.14:.18;
            // Hold the ladder until the feet clear the edge of the landing.
            Vec3d center=Vec3d.ofBottomCenter(bot.getBlockPos()).subtract(bot.getPos());
            boolean exit=vertical>0 && !TerrainRoute.ladder(bot,BlockPos.ofFloored(next)) && delta.y<.24;
            Vec3d drift=exit?horizontal:center;
            bot.setVelocity(MathHelper.clamp(drift.x,-.08,.08),vertical,MathHelper.clamp(drift.z,-.08,.08));
            bot.fallDistance=0;
            return true;
        }
        Vec3d dir=horizontal.normalize();
        boolean crouch=partner.manualSneak || TerrainRoute.low(bot,bot.getPos())
            || TerrainRoute.low(bot,bot.getPos().add(dir.multiply(.42)));
        partner.pack().setSprinting(!crouch && (pace.equals("sprint")||pace.equals("auto")&&bot.squaredDistanceTo(dest)>36));
        partner.pack().setSneaking(crouch);
        partner.pack().look((float)(Math.toDegrees(Math.atan2(delta.z,delta.x))-90),0);
        partner.pack().setForward(1);
        if(!crouch && ((delta.y>.45 || bot.horizontalCollision) && bot.isOnGround() || bot.isTouchingWater()))
            partner.pack().start(ActionType.JUMP,Action.once());
        return true;
    }

    private void openDoor(Partner partner,BlockPos ahead) {
        var bot=partner.bot;
        for(BlockPos at:java.util.List.of(bot.getBlockPos(),ahead)) {
            var state=bot.getWorld().getBlockState(at);
            if(state.getBlock() instanceof net.minecraft.block.DoorBlock door
                && state.isIn(net.minecraft.registry.tag.BlockTags.WOODEN_DOORS) && !state.get(net.minecraft.block.DoorBlock.OPEN)
                && bot.getWorld().canPlayerModifyAt(bot,at))door.setOpen(bot,bot.getWorld(),state,at,true);
        }
    }
}
