package local.utopia.mixin;

import local.utopia.BagStorage;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.nbt.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PlayerEntity.class)
abstract class PlayerExtraBag implements BagStorage.Holder {
    @Unique private BagStorage partnerExtra;
    @Override public BagStorage partnerStorage() {
        if (partnerExtra == null) partnerExtra = new BagStorage();
        return partnerExtra;
    }

    @Inject(method="method_5749", at=@At("TAIL"), remap=false)
    private void readExtra(NbtCompound tag, CallbackInfo ci) {
        if (tag.contains("AiPartnerExtraBag", NbtElement.LIST_TYPE))
            partnerStorage().read(tag.getList("AiPartnerExtraBag", NbtElement.COMPOUND_TYPE));
        else partnerExtra = null;
    }

    @Inject(method="method_5652", at=@At("TAIL"), remap=false)
    private void writeExtra(NbtCompound tag, CallbackInfo ci) {
        if (partnerExtra != null && !partnerExtra.isEmpty()) tag.put("AiPartnerExtraBag", partnerExtra.write());
    }
}
