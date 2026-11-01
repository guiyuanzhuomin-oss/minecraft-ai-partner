package local.aipartner.mixin;

import local.aipartner.ExplosionProtection;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.ServerExplosion;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import java.util.List;

@Mixin(ServerExplosion.class)
public abstract class ExplosionProtectionMixin {
    @Shadow @Final private ServerLevel level;
    @Shadow @Final private Explosion.BlockInteraction blockInteraction;

    @Inject(method="interactWithBlocks", at=@At("HEAD"), cancellable=true)
    private void protectTerrain(List<BlockPos> positions, CallbackInfo ci) {
        // Wind charges trigger buttons/doors without blast destruction; preserve that interaction.
        if (ExplosionProtection.protectsBlocks(level) && blockInteraction != Explosion.BlockInteraction.TRIGGER_BLOCK) ci.cancel();
    }

    @Inject(method="createFire", at=@At("HEAD"), cancellable=true)
    private void preventBlastFire(List<BlockPos> positions, CallbackInfo ci) {
        if (ExplosionProtection.protectsBlocks(level)) ci.cancel();
    }

    @Inject(method="shouldAffectBlocklikeEntities", at=@At("HEAD"), cancellable=true)
    private void protectDecorations(CallbackInfoReturnable<Boolean> ci) {
        if (ExplosionProtection.protectsBlocks(level)) ci.setReturnValue(false);
    }
}
