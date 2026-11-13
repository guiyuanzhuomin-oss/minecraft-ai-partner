package local.aipartner.mixin;
import local.aipartner.*;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.storage.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;
@Mixin(Projectile.class)
public abstract class CompanionProjectileMixin implements CompanionProjectile {
    @Unique private boolean partnerShot;
    @ModifyVariable(method="setOwner(Lnet/minecraft/world/entity/Entity;)V",at=@At("HEAD"),argsOnly=true)
    private Entity visibleCompanionOwner(Entity owner) { return owner instanceof CompanionUseActor actor ? actor.companion : owner; }
    @Override public boolean partnerProjectile() { return partnerShot; }
    @Inject(method="setOwner(Lnet/minecraft/world/entity/Entity;)V",at=@At("HEAD"))
    private void markOwner(Entity owner,CallbackInfo ci) { if(owner instanceof CompanionEntity || owner instanceof CompanionUseActor) partnerShot=true; }
    @Inject(method="addAdditionalSaveData",at=@At("TAIL"))
    private void save(ValueOutput output,CallbackInfo ci) { if(partnerShot) output.putBoolean("CompanionSafeProjectile",true); }
    @Inject(method="readAdditionalSaveData",at=@At("TAIL"))
    private void load(ValueInput input,CallbackInfo ci) { partnerShot=input.getBooleanOr("CompanionSafeProjectile",false); }
    @Inject(method="canHitEntity",at=@At("HEAD"),cancellable=true)
    private void skipFriends(Entity target,CallbackInfoReturnable<Boolean> cir) {
        if(CompanionSafety.fromCompanion((Entity)(Object)this) && CompanionSafety.protectedEntity(target)) cir.setReturnValue(false);
    }
}
