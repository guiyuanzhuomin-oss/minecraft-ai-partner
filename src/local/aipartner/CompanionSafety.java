package local.aipartner;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.*;
import net.minecraft.world.damagesource.*;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;

public final class CompanionSafety {
    private static final ResourceKey<DamageType> MELEE=ResourceKey.create(Registries.DAMAGE_TYPE,Identifier.parse("ai_partner_bridge:companion_melee"));
    private static final ResourceKey<DamageType> ARROW=ResourceKey.create(Registries.DAMAGE_TYPE,Identifier.parse("ai_partner_bridge:companion_arrow"));
    private CompanionSafety() { }
    public static boolean protectedEntity(Entity entity) {
        return entity instanceof Player || entity instanceof CompanionEntity || (entity instanceof TamableAnimal pet && pet.isTame());
    }
    public static boolean fromCompanion(Entity source) {
        return source instanceof CompanionEntity || source instanceof CompanionUseActor || (source instanceof CompanionProjectile shot && shot.partnerProjectile())
            || (source instanceof Projectile shot && shot.getOwner() instanceof CompanionEntity)
            || (source instanceof AreaEffectCloud cloud && cloud.getOwner() instanceof CompanionEntity);
    }
    public static boolean fromCompanion(DamageSource source) {
        return source.is(MELEE) || source.is(ARROW) || fromCompanion(source.getEntity()) || fromCompanion(source.getDirectEntity());
    }
    public static DamageSource damage(Entity direct,Entity owner,boolean arrow) {
        return new DamageSource(direct.level().registryAccess().lookupOrThrow(Registries.DAMAGE_TYPE).getOrThrow(arrow?ARROW:MELEE),direct,owner);
    }
}
