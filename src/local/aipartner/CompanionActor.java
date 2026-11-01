package local.aipartner;

import com.mojang.authlib.GameProfile;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.HashSet;
import java.util.Set;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.AABB;

/** An unregistered survival actor. A borrowed stack has exactly one owner after reconciliation. */
public final class CompanionActor {
    private final CompanionEntity c;
    private final FakePlayer player;
    public CompanionActor(CompanionEntity c) {
        this.c=c;
        player=FakePlayer.get((ServerLevel)c.level(),new GameProfile(UUID.nameUUIDFromBytes(("companion-work:"+c.getUUID()).getBytes(StandardCharsets.UTF_8)),"[CompanionWork]"));
        player.setGameMode(GameType.SURVIVAL); player.getAbilities().instabuild=false;
        player.getInventory().clearContent();
    }
    public FakePlayer player() { return player; }
    public void sync(BlockPos target) {
        player.setPos(c.position());player.setOnGround(c.onGround());
        Vec3 d=Vec3.atCenterOf(target).subtract(player.getEyePosition());
        player.setYRot((float)(Math.toDegrees(Math.atan2(d.z,d.x))-90));
        player.setXRot((float)-Math.toDegrees(Math.atan2(d.y,d.horizontalDistance())));
        c.getLookControl().setLookAt(Vec3.atCenterOf(target));
    }
    private void borrow(int slot) {
        player.getInventory().clearContent();
        c.inventory.equipForWork(slot);
        player.setItemInHand(InteractionHand.MAIN_HAND,slot<0?ItemStack.EMPTY:c.inventory.getItem(slot));
    }
    private void reconcile(int slot) {
        ItemStack hand=player.getMainHandItem();
        player.setItemInHand(InteractionHand.MAIN_HAND,ItemStack.EMPTY);
        if(slot>=0) c.inventory.setItem(slot,hand);
        else give(hand);
        for(int i=0;i<player.getInventory().getContainerSize();i++) {
            ItemStack output=player.getInventory().removeItemNoUpdate(i);
            give(output);
        }
        c.inventory.setChanged();
    }
    private void give(ItemStack stack) {
        if(stack.isEmpty()) return;
        ItemStack left=c.inventory.insert(stack);
        if(!left.isEmpty()) c.spawnAtLocation((ServerLevel)c.level(),left);
    }
    public float progress(BlockPos pos,int slot) {
        borrow(slot);
        try { return c.level().getBlockState(pos).getDestroyProgress(player,c.level(),pos); }
        finally { reconcile(slot); }
    }
    public boolean destroy(BlockPos pos,int slot) {
        borrow(slot);
        AABB area=new AABB(pos).inflate(.5);
        Set<UUID> existing=new HashSet<>();
        for(ItemEntity item:c.level().getEntitiesOfClass(ItemEntity.class,area))existing.add(item.getUUID());
        boolean destroyed;
        try { destroyed=player.gameMode.destroyBlock(pos); }
        finally { reconcile(slot); }
        if(destroyed) for(ItemEntity item:c.level().getEntitiesOfClass(ItemEntity.class,area)) {
                if(existing.contains(item.getUUID())||!item.isAlive())continue;
                ItemStack remaining=c.inventory.insert(item.getItem());
                if(remaining.isEmpty())item.discard();else item.setItem(remaining);
        }
        return destroyed;
    }
    public boolean useOn(BlockPos pos,int slot) {
        borrow(slot);
        try { return player.getMainHandItem().useOn(new UseOnContext(player,InteractionHand.MAIN_HAND,new BlockHitResult(Vec3.atCenterOf(pos).add(0,.5,0),Direction.UP,pos,false))).consumesAction(); }
        finally { reconcile(slot); }
    }
    public boolean bucket(BlockPos pos,int slot) {
        sync(pos); borrow(slot);
        try { return player.gameMode.useItem(player,c.level(),player.getMainHandItem(),InteractionHand.MAIN_HAND).consumesAction(); }
        finally { reconcile(slot); }
    }
    public boolean feed(Animal animal,int slot) {
        borrow(slot);
        try { return animal.mobInteract(player,InteractionHand.MAIN_HAND).consumesAction(); }
        finally { reconcile(slot); }
    }
    public void close() { player.getInventory().clearContent(); c.inventory.equipForWork(-1); }
}
