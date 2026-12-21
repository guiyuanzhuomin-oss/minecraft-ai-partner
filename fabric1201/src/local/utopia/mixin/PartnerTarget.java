package local.utopia.mixin;

import local.utopia.Partner;
import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(PlayerEntity.class)
abstract class PartnerTarget {
    // TargetPredicate calls canTakeDamage. Keep invulnerability and the damage veto intact.
    @Inject(method="method_33190",at=@At("HEAD"),cancellable=true,remap=false)
    private void partnerTargetable(CallbackInfoReturnable<Boolean> ci) {
        if(Partner.drawsAggro((PlayerEntity)(Object)this))ci.setReturnValue(true);
    }
}
