package local.aipartner.mixin;

import local.aipartner.CompanionAmbient;
import local.aipartner.CompanionEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(DoorBlock.class)
public abstract class CompanionDoorInteractionMixin {
    @Inject(method="useWithoutItem",at=@At("HEAD"))
    private void companionYieldToPlayer(BlockState state,Level level,BlockPos pos,Player player,BlockHitResult hit,CallbackInfoReturnable<InteractionResult> cir) {
        CompanionAmbient.doorTouched(level,pos,state);
    }
    @Inject(method="setOpen",at=@At("HEAD"))
    private void companionYieldToOther(Entity entity,Level level,BlockState state,BlockPos pos,boolean open,CallbackInfo ci) {
        if (!(entity instanceof CompanionEntity)) CompanionAmbient.doorTouched(level,pos,state);
    }
}
