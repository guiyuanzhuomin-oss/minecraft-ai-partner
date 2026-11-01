package local.aipartner.mixin;
import local.aipartner.*;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.damagesource.*;
import net.minecraft.world.phys.EntityHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(AbstractArrow.class)
public abstract class CompanionArrowMixin {
    @Inject(method="onHitEntity",at=@At("HEAD"),cancellable=true)
    private void noFriendlyHit(EntityHitResult hit,CallbackInfo ci) {
        if(CompanionSafety.fromCompanion((Entity)(Object)this) && CompanionSafety.protectedEntity(hit.getEntity())) ci.cancel();
    }
    @Redirect(method="onHitEntity",at=@At(value="INVOKE",target="Lnet/minecraft/world/damagesource/DamageSources;arrow(Lnet/minecraft/world/entity/projectile/arrow/AbstractArrow;Lnet/minecraft/world/entity/Entity;)Lnet/minecraft/world/damagesource/DamageSource;"))
    private DamageSource noAngerArrow(DamageSources sources,AbstractArrow arrow,Entity owner) {
        return CompanionSafety.fromCompanion(arrow)?CompanionSafety.damage(arrow,owner,true):sources.arrow(arrow,owner);
    }
}
