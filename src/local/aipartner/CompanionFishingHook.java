package local.aipartner;

import net.minecraft.world.entity.player.Player;

/** Implemented on vanilla FishingHook; no additional entity type or fake world player. */
public interface CompanionFishingHook {
    void partnerBind(CompanionEntity companion, Player actor);
    boolean partnerBiting();
    boolean partnerOverflow();
}
