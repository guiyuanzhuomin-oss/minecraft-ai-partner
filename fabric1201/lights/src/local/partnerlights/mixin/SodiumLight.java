package local.partnerlights.mixin;

import local.partnerlights.PartnerLights;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.LightType;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// Sodium 0.5's terrain mesh and Iris use this render-only snapshot.
@Pseudo
@Mixin(targets="me.jellysquid.mods.sodium.client.world.WorldSlice",remap=false)
abstract class SodiumLight {
    @Inject(method="method_8314",at=@At("RETURN"),cancellable=true,remap=false)
    private void brighten(LightType type,BlockPos pos,CallbackInfoReturnable<Integer> result) {
        if(type==LightType.BLOCK){
            int local=PartnerLights.sample(pos);
            if(local>result.getReturnValueI())result.setReturnValue(local);
        }
    }
}
