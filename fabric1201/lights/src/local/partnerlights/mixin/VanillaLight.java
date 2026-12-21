package local.partnerlights.mixin;

import local.partnerlights.PartnerLights;
import net.minecraft.block.BlockState;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.BlockRenderView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(WorldRenderer.class)
abstract class VanillaLight {
    @Inject(method="method_23793",at=@At("RETURN"),cancellable=true,remap=false)
    private static void brighten(BlockRenderView view,BlockState state,BlockPos pos,CallbackInfoReturnable<Integer> result) {
        int local=PartnerLights.sample(pos)<<4;
        int packed=result.getReturnValueI();
        if(local>(packed&0xff))result.setReturnValue((packed&~0xff)|local);
    }
}
