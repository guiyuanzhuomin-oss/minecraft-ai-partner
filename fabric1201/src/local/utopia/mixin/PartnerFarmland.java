package local.utopia.mixin;
import local.utopia.Partner;
import net.minecraft.block.*;
import net.minecraft.world.World;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(FarmlandBlock.class)
abstract class PartnerFarmland {
    @Inject(method="method_9554",at=@At("HEAD"),cancellable=true,remap=false)
    private void partnerKeepsFarmland(World w,BlockState s,BlockPos p,Entity e,float fall,CallbackInfo ci){if(Partner.isPartner(e))ci.cancel();}
}
