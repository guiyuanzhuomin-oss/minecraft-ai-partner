package local.aipartner.mixin;

import local.aipartner.CompanionEntity;
import net.minecraft.client.renderer.entity.FishingHookRenderer;
import net.minecraft.client.renderer.entity.state.FishingHookRenderState;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(FishingHookRenderer.class)
public abstract class CompanionFishingRendererMixin {
    @Inject(method="extractRenderState(Lnet/minecraft/world/entity/projectile/FishingHook;Lnet/minecraft/client/renderer/entity/state/FishingHookRenderState;F)V",at=@At("TAIL"))
    private void companionLine(FishingHook hook,FishingHookRenderState state,float partial,CallbackInfo ci) {
        if(!(hook.getOwner() instanceof CompanionEntity c)) return;
        double angle=Math.toRadians(c.yBodyRot);
        Vec3 hand=c.getPosition(partial).add(-Math.sin(angle)*.35+Math.cos(angle)*.3,
            c.isResting()?.72:1.22,Math.cos(angle)*.35+Math.sin(angle)*.3);
        state.lineOriginOffset=hand.subtract(hook.getPosition(partial).add(0,.25,0));
    }
}
