package local.utopia.mixin;
import net.minecraft.entity.projectile.FishingBobberEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
@Mixin(FishingBobberEntity.class)
public interface FishingAccess {
    @Accessor(value="field_23232",remap=false) boolean partnerFishBiting();
}
