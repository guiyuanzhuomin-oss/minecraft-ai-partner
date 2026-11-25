package local.utopia.mixin;
import local.utopia.PartnerClient;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.util.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
@Mixin(value=AbstractClientPlayerEntity.class,priority=1200)
abstract class PartnerSkin {
    @Inject(method="method_3117",at=@At("HEAD"),cancellable=true,remap=false)
    private void localTexture(CallbackInfoReturnable<Identifier> ci){
        var skin=PartnerClient.skinFor((AbstractClientPlayerEntity)(Object)this);if(skin!=null)ci.setReturnValue(skin);
    }
    @Inject(method="method_3121",at=@At("HEAD"),cancellable=true,remap=false)
    private void localArms(CallbackInfoReturnable<String> ci){if(PartnerClient.skinFor((AbstractClientPlayerEntity)(Object)this)!=null)ci.setReturnValue("default");}
}
