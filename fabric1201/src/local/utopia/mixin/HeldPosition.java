package local.utopia.mixin;

import local.utopia.Partner;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Entity.class)
abstract class HeldPosition {
    @Inject(method="method_5865", at=@At("HEAD"), cancellable=true, remap=false)
    private void positionInArms(Entity rider, Entity.PositionUpdater move, CallbackInfo ci) {
        if (!((Object)this instanceof PlayerEntity carrier) || !Partner.held(rider) || rider.getVehicle()!=carrier) return;
        double yaw=Math.toRadians(carrier.bodyYaw);
        move.accept(rider, carrier.getX()-.55*Math.sin(yaw),carrier.getY()+(carrier.isInSneakingPose()?.55:.83),
            carrier.getZ()+.55*Math.cos(yaw));
        ci.cancel();
    }
}
