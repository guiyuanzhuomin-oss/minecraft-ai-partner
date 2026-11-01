package local.aipartner.mixin;

import local.aipartner.CompanionEntity;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** 26.3 rejects server-side riding of non-serializable entities, including players.
 * Only the owner's companion may bypass that check; all other riding stays vanilla. */
@Mixin(Entity.class)
public abstract class EntityCarryMixin {
    @Redirect(method = "startRiding(Lnet/minecraft/world/entity/Entity;ZZ)Z",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/EntityType;canSerialize()Z"))
    private boolean companionMayBeCarried(EntityType<?> type, Entity vehicle, boolean force, boolean emitEvent) {
        return type.canSerialize() || (Object) this instanceof CompanionEntity companion
            && vehicle instanceof Player player && companion.belongsTo(player);
    }
}
