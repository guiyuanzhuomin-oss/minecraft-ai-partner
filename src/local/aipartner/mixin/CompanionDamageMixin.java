package local.aipartner.mixin;
import local.aipartner.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.*;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffectInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
@Mixin(LivingEntity.class)
public abstract class CompanionDamageMixin {
    @Inject(method="hurtServer",at=@At("HEAD"),cancellable=true)
    private void noFriendlyDamage(ServerLevel level,DamageSource source,float amount,CallbackInfoReturnable<Boolean> cir) {
        if(CompanionSafety.protectedEntity((Entity)(Object)this) && CompanionSafety.fromCompanion(source)) cir.setReturnValue(false);
    }
    @Inject(method="addEffect(Lnet/minecraft/world/effect/MobEffectInstance;Lnet/minecraft/world/entity/Entity;)Z",at=@At("HEAD"),cancellable=true)
    private void noFriendlyEffect(MobEffectInstance effect,Entity source,CallbackInfoReturnable<Boolean> cir) {
        if(CompanionSafety.protectedEntity((Entity)(Object)this) && CompanionSafety.fromCompanion(source)) cir.setReturnValue(false);
    }
}
