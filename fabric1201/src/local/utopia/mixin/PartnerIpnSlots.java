package local.utopia.mixin;

import local.utopia.PartnerBag;
import net.minecraft.screen.slot.Slot;
import java.util.List;
import java.util.Set;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// IPN 1.10.x's container sort bypasses the disabled-slot hints. Both storage
// sorting and transfers pass here; leave only our explicitly marked pockets.
@Pseudo
@Mixin(targets="org.anti_ad.mc.ipnext.inventory.AreaTypes",remap=false)
abstract class PartnerIpnSlots {
    @Inject(method="fillSlots",at=@At("HEAD"),cancellable=true,remap=false)
    private void partnerStorageOnly(Set<?> types,List<Slot> slots,List<Integer> indices,CallbackInfo ci){
        if(!slots.stream().anyMatch(slot->slot instanceof PartnerBag.StorageSlot))return;
        for(int i=0;i<slots.size();i++)if(slots.get(i) instanceof PartnerBag.StorageSlot)indices.add(i);
        ci.cancel();
    }
}
