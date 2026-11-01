package local.aipartner.client;

import local.aipartner.CompanionFishing;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.RemotePlayer;

/** This proxy is never added to ClientLevel or the player list. */
public final class CompanionFishingClient {
    private CompanionFishingClient() { }
    public static void initialize() {
        CompanionFishing.clientActorFactory=c->new RemotePlayer((ClientLevel)c.level(),CompanionFishing.profile(c));
    }
}
