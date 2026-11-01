package local.aipartner;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import local.aipartner.mixin.CompanionItemAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.AABB;

/** Local tick work: contact pickup and doors along the existing navigation path. */
public final class CompanionAmbient {
    private final CompanionEntity companion;
    private final Map<BlockPos, OpenedDoor> opened = new HashMap<>();
    private static final Map<CompanionAmbient, Boolean> ACTIVE = new WeakHashMap<>();
    private record OpenedDoor(ServerLevel level, BlockState state, long time) {}

    public CompanionAmbient(CompanionEntity companion) { this.companion=companion; }

    public void tick() {
        if (!(companion.level() instanceof ServerLevel level) || !companion.isAlive()) return;
        pickupTouched();
        if (companion.tickCount % 4 != 0) return;
        closePassedDoors(level);
        if (companion.isCarried() || companion.isResting()) return;
        var path=companion.getNavigation().getPath();
        if (path == null || path.isDone()) return;
        for (int i=Math.max(0,path.getNextNodeIndex()-1); i<Math.min(path.getNodeCount(),path.getNextNodeIndex()+2); i++) {
            BlockPos pos=path.getNodePos(i);
            if (companion.distanceToSqr(pos.getX()+0.5,pos.getY(),pos.getZ()+0.5)>6.25) continue;
            openPathDoor(level,pos);
            openPathDoor(level,pos.above());
        }
    }

    /** Deliberately no navigation, target, or radius attraction. */
    public void pickupTouched() {
        if (!(companion.level() instanceof ServerLevel level)) return;
        for (ItemEntity item:level.getEntitiesOfClass(ItemEntity.class,companion.getBoundingBox().inflate(0.05))) {
            if (!mayPickUp(item)) continue;
            ItemStack original=item.getItem();
            ItemStack remaining=companion.inventory.insert(original);
            int accepted=original.getCount()-remaining.getCount();
            if (accepted<=0) continue;
            companion.onItemPickup(item);
            companion.take(item,accepted);
            if (remaining.isEmpty()) item.discard(); else item.setItem(remaining);
        }
    }

    public boolean mayPickUp(ItemEntity item) {
        if (!item.isAlive() || item.hasPickUpDelay() || item.getItem().isEmpty()) return false;
        UUID reserved=((CompanionItemAccess)item).aiPartnerPickupTarget();
        return reserved==null || reserved.equals(companion.ownerId());
    }

    private static BlockPos lower(BlockState state,BlockPos pos) {
        return state.getValue(DoorBlock.HALF)==DoubleBlockHalf.UPPER ? pos.below() : pos;
    }

    /** Only ordinary wooden doors without adjacent redstone controls are eligible. */
    public static boolean ordinaryDoor(Level level,BlockPos pos,BlockState state) {
        if (!DoorBlock.isWoodenDoor(state) || state.getValue(DoorBlock.POWERED)) return false;
        pos=lower(state,pos);
        if (level.hasNeighborSignal(pos) || level.hasNeighborSignal(pos.above())) return false;
        for (BlockPos nearby:BlockPos.betweenClosed(pos.offset(-1,-1,-1),pos.offset(1,2,1))) {
            if (level.getBlockState(nearby).isSignalSource()) return false;
        }
        return true;
    }

    private void openPathDoor(ServerLevel level,BlockPos candidate) {
        BlockState state=level.getBlockState(candidate);
        if (!(state.getBlock() instanceof DoorBlock door) || state.getValue(DoorBlock.OPEN)
                || !ordinaryDoor(level,candidate,state)) return;
        BlockPos pos=lower(state,candidate).immutable();
        state=level.getBlockState(pos);
        door.setOpen(companion,level,state,pos,true);
        opened.put(pos,new OpenedDoor(level,level.getBlockState(pos),level.getGameTime()));
        ACTIVE.put(this,Boolean.TRUE);
    }

    private void closePassedDoors(ServerLevel currentLevel) {
        var iterator=opened.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry=iterator.next(); BlockPos pos=entry.getKey(); OpenedDoor record=entry.getValue();
            ServerLevel level=record.level();
            // Never load chunks just to operate a door.
            if (!level.hasChunkAt(pos)) { iterator.remove(); continue; }
            BlockState state=level.getBlockState(pos);
            if (!state.equals(record.state()) || !ordinaryDoor(level,pos,state)) { iterator.remove(); continue; }
            if (level.getGameTime()-record.time()<12) continue;
            AABB doorway=new AABB(pos).expandTowards(0,1,0).inflate(0.35,0.1,0.35);
            boolean occupied=!level.getEntities((Entity)null,doorway,e->e.isAlive() && !e.isSpectator() && !(e instanceof ItemEntity)).isEmpty();
            if (occupied) continue;
            if (level==currentLevel && companion.distanceToSqr(pos.getX()+0.5,pos.getY(),pos.getZ()+0.5)<4) continue;
            ((DoorBlock)state.getBlock()).setOpen(companion,level,state,pos,false);
            iterator.remove();
        }
        if (opened.isEmpty()) ACTIVE.remove(this);
    }

    /** A player's interaction transfers ownership, so their chosen door state is preserved. */
    public static void doorTouched(Level level,BlockPos pos,BlockState state) {
        if (level.isClientSide() || !(state.getBlock() instanceof DoorBlock)) return;
        BlockPos base=lower(state,pos);
        for (CompanionAmbient ambient:ACTIVE.keySet()) {
            OpenedDoor record=ambient.opened.get(base);
            if (record!=null && record.level()==level) ambient.opened.remove(base);
        }
    }
}
