package local.aipartner.mixin;

import local.aipartner.CompanionEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.FarmlandBlock;
import net.minecraft.world.level.block.TurtleEggBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin({FarmlandBlock.class,TurtleEggBlock.class})
public abstract class CompanionTrampleMixin {
    @Inject(method="fallOn",at=@At("HEAD"),cancellable=true)
    private void companionGentleLanding(Level level,BlockState state,BlockPos pos,Entity entity,double distance,CallbackInfo ci) {
        if (entity instanceof CompanionEntity) ci.cancel();
    }
}
