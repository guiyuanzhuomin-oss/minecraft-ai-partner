package local.utopia.mixin;
import net.minecraft.entity.Entity;
import local.utopia.Partner;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
@Mixin(Entity.class)
abstract class PartnerStep {
    @Inject(method="method_5696",at=@At("HEAD"),cancellable=true,remap=false)
    private void partnerAvoidsPlates(CallbackInfoReturnable<Boolean> ci){if(Partner.isPartner((Entity)(Object)this))ci.setReturnValue(true);}
}
