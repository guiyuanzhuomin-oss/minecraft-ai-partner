package local.aipartner.mixin;
import java.util.List;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.*;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;
@Mixin(ProjectileWeaponItem.class)
public interface ProjectileWeaponAccess {
    @Invoker("draw") static List<ItemStack> partnerDraw(ItemStack weapon,ItemStack ammo,LivingEntity shooter) { throw new AssertionError(); }
    @Invoker("shoot") void partnerShoot(ServerLevel level,LivingEntity shooter,InteractionHand hand,ItemStack weapon,List<ItemStack> ammo,float speed,float spread,boolean critical,LivingEntity target);
}
