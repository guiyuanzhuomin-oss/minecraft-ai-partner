package local.aipartner.mixin;

import local.aipartner.CompanionEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.RedStoneOreBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(RedStoneOreBlock.class)
public abstract class CompanionRedstoneOreMixin {
    @Inject(method="stepOn",at=@At("HEAD"),cancellable=true)
    private void companionDoesNotActivateOre(Level level,BlockPos pos,BlockState state,Entity entity,CallbackInfo ci) {
        if (entity instanceof CompanionEntity) ci.cancel();
    }
}
