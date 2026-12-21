package local.utopia.mixin;

import local.utopia.Partner;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.entity.PlayerEntityRenderer;
import net.minecraft.client.util.math.MatrixStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PlayerEntityRenderer.class)
abstract class HeldRenderer {
    @Inject(method="method_4213",at=@At("HEAD"),cancellable=true,remap=false)
    private void hideNameInBag(CallbackInfo ci) {
        if(local.utopia.PartnerBagScreen.previewing())ci.cancel();
    }
    @Inject(method="method_4217",at=@At("TAIL"),remap=false)
    private void scaleHeldPartner(AbstractClientPlayerEntity player, MatrixStack poses,float delta, CallbackInfo ci) {
        if (Partner.held(player)) poses.scale(.48f,.48f,.48f);
    }
}
