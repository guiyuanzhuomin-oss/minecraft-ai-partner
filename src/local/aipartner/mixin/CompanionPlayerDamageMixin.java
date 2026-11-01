package local.aipartner.mixin;
import local.aipartner.CompanionSafety;
import net.minecraft.server.level.*;
import net.minecraft.world.damagesource.DamageSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
@Mixin(ServerPlayer.class)
public abstract class CompanionPlayerDamageMixin {
    @Inject(method="hurtServer",at=@At("HEAD"),cancellable=true)
    private void noFriendlyDamage(ServerLevel level,DamageSource source,float amount,CallbackInfoReturnable<Boolean> cir) {
        if(CompanionSafety.fromCompanion(source)) cir.setReturnValue(false);
    }
}
