package local.utopia.mixin;

import local.utopia.Partner;
import net.minecraft.block.BlockState;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerWorld.class)
abstract class WorkBlockChange {
    // Catch even a break followed by replacement with the same material between two work ticks.
    @Inject(method="method_19282",at=@At("HEAD"),remap=false)
    private void invalidateWork(BlockPos at,BlockState oldState,BlockState newState,CallbackInfo ci){
        if(!newState.isOf(oldState.getBlock()))Partner.changedBlock((ServerWorld)(Object)this,at);
    }
}
