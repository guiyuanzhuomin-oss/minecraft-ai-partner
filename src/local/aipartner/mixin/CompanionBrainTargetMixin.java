package local.aipartner.mixin;

import java.util.Optional;
import local.aipartner.CompanionEntity;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Brain.class)
public abstract class CompanionBrainTargetMixin {
    @Inject(method="setMemory(Lnet/minecraft/world/entity/ai/memory/MemoryModuleType;Ljava/lang/Object;)V",at=@At("HEAD"),cancellable=true)
    private void ignoreCompanion(MemoryModuleType<?> key,Object target,CallbackInfo ci) {
        if(key==MemoryModuleType.ATTACK_TARGET && target instanceof CompanionEntity) ci.cancel();
    }
    @Inject(method="setMemory(Lnet/minecraft/world/entity/ai/memory/MemoryModuleType;Ljava/util/Optional;)V",at=@At("HEAD"),cancellable=true)
    private void ignoreOptionalCompanion(MemoryModuleType<?> key,Optional<?> target,CallbackInfo ci) {
        if(key==MemoryModuleType.ATTACK_TARGET && target.orElse(null) instanceof CompanionEntity) ci.cancel();
    }
    @Inject(method="setMemoryWithExpiry",at=@At("HEAD"),cancellable=true)
    private void ignoreTemporaryCompanion(MemoryModuleType<?> key,Object target,long ticks,CallbackInfo ci) {
        if(key==MemoryModuleType.ATTACK_TARGET && target instanceof CompanionEntity) ci.cancel();
    }
}
