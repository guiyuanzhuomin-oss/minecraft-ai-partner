package local.aipartner.mixin;

import local.aipartner.CompanionEntity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Mob.class)
public abstract class CompanionTargetMixin {
    @Inject(method="setTarget",at=@At("HEAD"),cancellable=true)
    private void ignoreCompanion(LivingEntity target, CallbackInfo ci) {
        if(target instanceof CompanionEntity) ci.cancel();
    }
}
