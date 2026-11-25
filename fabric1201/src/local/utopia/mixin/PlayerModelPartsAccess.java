package local.utopia.mixin;

import net.minecraft.entity.data.TrackedData;
import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(PlayerEntity.class)
public interface PlayerModelPartsAccess {
    @Accessor(value = "field_7518", remap = false)
    static TrackedData<Byte> partnerModelParts() {
        throw new AssertionError();
    }
}
