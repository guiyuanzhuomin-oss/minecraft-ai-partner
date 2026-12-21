package local.utopia.mixin;

import local.utopia.*;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(PlayerInventory.class)
abstract class BagOverflow {
    @Inject(method="method_7367", at=@At("RETURN"), cancellable=true, remap=false)
    private void storeOverflow(int slot, ItemStack stack, CallbackInfoReturnable<Boolean> result) {
        var owner = ((PlayerInventory)(Object)this).player;
        if (stack.isEmpty() || !Partner.isPartner(owner)) return;
        var extra = ((BagStorage.Holder)owner).partnerStorage();
        int count = stack.getCount();
        stack.setCount(extra.addStack(stack).getCount());
        if (stack.getCount() < count) result.setReturnValue(true);
    }
    @Inject(method="method_7398", at=@At("HEAD"), cancellable=true, remap=false)
    private void offerOverflow(ItemStack stack, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        var inventory=(PlayerInventory)(Object)this;
        if(!Partner.isPartner(inventory.player))return;
        inventory.insertStack(stack);
        if(!stack.isEmpty())inventory.player.dropItem(stack,false);
        ci.cancel();
    }
}
