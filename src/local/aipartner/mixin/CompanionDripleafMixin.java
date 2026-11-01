package local.aipartner.mixin;

import local.aipartner.CompanionEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.BigDripleafBlock;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(BigDripleafBlock.class)
public abstract class CompanionDripleafMixin {
    @Inject(method="canEntityTilt",at=@At("HEAD"),cancellable=true)
    private static void companionWeightless(BlockPos pos,Entity entity,CallbackInfoReturnable<Boolean> cir) {
        if (entity instanceof CompanionEntity) cir.setReturnValue(false);
    }
}
