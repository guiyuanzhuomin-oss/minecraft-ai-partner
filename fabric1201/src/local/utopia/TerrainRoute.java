package local.utopia;

import java.util.*;
import net.minecraft.entity.EntityPose;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.math.*;

// Fallback for places the standing mob planner cannot represent. Search only loaded terrain.
final class TerrainRoute {
    private record Node(BlockPos pos, int cost, int rank) {}
    private static final List<Direction> SIDES=List.of(Direction.NORTH,Direction.SOUTH,Direction.EAST,Direction.WEST);

    static boolean fits(ServerPlayerEntity bot, Vec3d feet, EntityPose pose) {
        return bot.getWorld().isSpaceEmpty(bot,bot.getDimensions(pose).getBoxAt(feet).contract(.002));
    }
    static boolean low(ServerPlayerEntity bot,Vec3d feet) {
        return !fits(bot,feet,EntityPose.STANDING) && fits(bot,feet,EntityPose.CROUCHING);
    }
    static boolean ladder(ServerPlayerEntity bot,BlockPos at) {
        return bot.getWorld().getBlockState(at).isIn(BlockTags.CLIMBABLE);
    }
    static boolean danger(net.minecraft.world.World world,BlockPos at) {
        var state=world.getBlockState(at);
        return state.isIn(BlockTags.FIRE) || state.isOf(net.minecraft.block.Blocks.CACTUS)
            || state.isOf(net.minecraft.block.Blocks.MAGMA_BLOCK) || state.isOf(net.minecraft.block.Blocks.POWDER_SNOW)
            || state.getBlock() instanceof net.minecraft.block.CampfireBlock
            || state.getFluidState().isIn(net.minecraft.registry.tag.FluidTags.LAVA);
    }
    private static boolean usable(ServerPlayerEntity bot,BlockPos pos) {
        var w=bot.getWorld();
        if(!w.isChunkLoaded(pos) || danger(w,pos) || danger(w,pos.down()) || !fits(bot,Vec3d.ofBottomCenter(pos),EntityPose.CROUCHING)) return false;
        return ladder(bot,pos) || w.getBlockState(pos.down()).isSideSolidFullSquare(w,pos.down(),Direction.UP);
    }
    static Deque<BlockPos> find(ServerPlayerEntity bot,BlockPos goal) {
        var start=bot.getBlockPos();
        var queue=new PriorityQueue<Node>(Comparator.comparingInt(Node::rank).thenComparingInt(n->-n.cost));
        var previous=new HashMap<BlockPos,BlockPos>();
        var costs=new HashMap<BlockPos,Integer>();
        queue.add(new Node(start,0,start.getManhattanDistance(goal)));costs.put(start,0);
        int expanded=0;
        while(!queue.isEmpty() && expanded<384) {
            Node node=queue.remove(); BlockPos pos=node.pos;
            if(node.cost!=costs.get(pos))continue;
            if(pos.equals(goal)){
                Deque<BlockPos> route=new ArrayDeque<>();
                while(!pos.equals(start)){route.addFirst(pos);pos=previous.get(pos);}
                return route;
            }
            expanded++;
            boolean onLadder=ladder(bot,pos);
            var candidates=new ArrayList<BlockPos>(10);
            if(onLadder){candidates.add(pos.up());candidates.add(pos.down());}
            else if(ladder(bot,pos.down()))candidates.add(pos.down());
            for(Direction side:SIDES){
                BlockPos next=pos.offset(side);
                candidates.add(next);
                if(onLadder && fits(bot,Vec3d.ofBottomCenter(pos.up()),EntityPose.CROUCHING)) candidates.add(next.up());
                if(ladder(bot,next.down()) && fits(bot,Vec3d.ofBottomCenter(next),EntityPose.CROUCHING)) candidates.add(next.down());
            }
            for(BlockPos next:candidates) {
                int cost=node.cost+pos.getManhattanDistance(next);
                if(cost>44 || cost>=costs.getOrDefault(next,Integer.MAX_VALUE) || !usable(bot,next)) continue;
                costs.put(next,cost);previous.put(next,pos);
                queue.add(new Node(next,cost,cost+next.getManhattanDistance(goal)));
            }
        }
        return new ArrayDeque<>();
    }
}
