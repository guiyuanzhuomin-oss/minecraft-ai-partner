package local.aipartner.mixin;

import java.util.List;
import local.aipartner.CompanionEntity;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundSetPassengersPacket;
import net.minecraft.server.level.ServerEntity;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Vanilla excludes the vehicle's own client from passenger updates. Include an
 * owner when their companion is picked up OR removed, including automatic drops. */
@Mixin(ServerEntity.class)
public abstract class CompanionPassengerSyncMixin {
    @Shadow @Final private Entity entity;
    @Shadow private List<Entity> lastPassengers;

    @Redirect(method = "sendChanges", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/server/level/ServerEntity$Synchronizer;sendToTrackingPlayers(Lnet/minecraft/network/protocol/Packet;)V"))
    private void includeCompanionOwner(ServerEntity.Synchronizer sync, Packet<? super ClientGamePacketListener> packet) {
        if (packet instanceof ClientboundSetPassengersPacket && entity instanceof ServerPlayer player
            && (hasCompanion(entity.getPassengers(), player) || hasCompanion(lastPassengers, player))) {
            sync.sendToTrackingPlayersAndSelf(packet);
        } else sync.sendToTrackingPlayers(packet);
    }

    private static boolean hasCompanion(List<Entity> entities, ServerPlayer player) {
        return entities.stream().anyMatch(e -> e instanceof CompanionEntity c && c.belongsTo(player));
    }
}
