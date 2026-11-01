package local.aipartner.mixin;

import local.aipartner.client.LocalSkinFallback;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.world.entity.player.PlayerSkin;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(AbstractClientPlayer.class)
public abstract class LocalPlayerSkinMixin {
    @Inject(method = "getSkin", at = @At("RETURN"), cancellable = true)
    private void restoreCachedSkin(CallbackInfoReturnable<PlayerSkin> result) {
        result.setReturnValue(LocalSkinFallback.resolve((AbstractClientPlayer) (Object) this, result.getReturnValue()));
    }
}
