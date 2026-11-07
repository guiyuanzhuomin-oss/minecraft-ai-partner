package local.aipartner;

import java.util.*;
import local.aipartner.mixin.ProjectileWeaponAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.*;
import net.minecraft.world.item.component.ChargedProjectiles;
import net.minecraft.world.phys.Vec3;

/** Local server AI, independent of chat turns. All ranges are bounded around the owner. */
public final class CompanionCombat {
    public static final int THREAT_RANGE = 32;
    private final CompanionEntity c;
    private final Map<UUID, Long> threats = new HashMap<>(), unreachable = new HashMap<>();
    private int cooldown, charging, stalled;
    private double lastDistance = Double.MAX_VALUE;
    private UUID lastTarget;
    public CompanionCombat(CompanionEntity c) { this.c=c; }
    private long now() { return c.level().getGameTime(); }
    private static String id(Entity entity) { return BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).getPath(); }

    public boolean targetsOwner(Mob mob, ServerPlayer p) {
        var memory=mob.getBrain().getMemoryInternal(MemoryModuleType.ATTACK_TARGET);
        return mob.getTarget()==p || (memory!=null && memory.orElse(null)==p)
            || (mob instanceof NeutralMob neutral && neutral.isAngryAt(p,p.level()));
    }
    public boolean isThreat(Mob mob, ServerPlayer p) {
        if(!mob.isAlive() || mob.level()!=c.level() || CompanionSafety.protectedEntity(mob)
            || (c.protectNamed() && mob.hasCustomName()) || mob.isLeashed()
            || mob.distanceToSqr(p)>THREAT_RANGE*THREAT_RANGE) return false;
        var memory=mob.getBrain().getMemoryInternal(MemoryModuleType.ATTACK_TARGET);
        if(targetsOwner(mob,p) || mob.getTarget()==c || memory!=null&&memory.orElse(null)==c || threats.getOrDefault(mob.getUUID(),0L)>now()) return true;
        // Piglins and neutral monsters must actually be angry. Entity category MONSTER is too broad.
        boolean hostile=(mob instanceof Enemy || mob instanceof EnderDragon)
            && !(mob instanceof NeutralMob) && !id(mob).equals("piglin");
        return c.proactiveGuard() && hostile && mob.distanceToSqr(p)<=c.guardRadius()*c.guardRadius();
    }
    private void remember(Entity source,ServerPlayer p) {
        if(source instanceof Mob mob && mob.isAlive() && mob.distanceToSqr(p)<=THREAT_RANGE*THREAT_RANGE)
            threats.put(mob.getUUID(),now()+100);
    }
    private void observe(ServerPlayer p) {
        threats.values().removeIf(t->t<=now()); unreachable.values().removeIf(t->t<=now());
        if(p.getLastHurtByMob()!=null && p.tickCount-p.getLastHurtByMobTimestamp()<100) remember(p.getLastHurtByMob(),p);
        for(Entity entity:c.level().getEntities(p,p.getBoundingBox().inflate(8),e->e instanceof Projectile || e instanceof AreaEffectCloud)) {
            if(entity instanceof Projectile shot && shot.getDeltaMovement().dot(p.getEyePosition().subtract(shot.position()))>0)
                remember(shot.getOwner(),p);
            if(entity instanceof AreaEffectCloud cloud) remember(cloud.getOwner(),p);
        }
    }
    private double score(Mob mob,ServerPlayer p) {
        return mob.distanceToSqr(p);
    }
    public int pursuitRadius() { return Math.min(8,c.guardRadius()); }
    public boolean needsMovement() { return stalled>0; }
    public void stop() {
        c.setTarget(null); c.stopUsingItem(); c.inventory.equipForCombat(-1); c.travel.stop();
        charging=0; stalled=0; lastTarget=null; lastDistance=Double.MAX_VALUE;
    }
    private void stopIfActive() {
        // An idle guard must not cancel the path of following or a local work order.
        if(c.getTarget()!=null || lastTarget!=null || charging>0) stop();
    }
    public ItemStack ammo(ItemStack weapon) {
        if(!(weapon.getItem() instanceof BowItem || weapon.getItem() instanceof CrossbowItem)) return ItemStack.EMPTY;
        for(int i=0;i<36;i++) { var item=c.inventory.getItem(i); if(item.getItem() instanceof ArrowItem) return item; }
        var offhand=c.getOffhandItem(); return offhand.getItem() instanceof ArrowItem ? offhand : ItemStack.EMPTY;
    }
    private boolean ranged(ItemStack item) {
        if(!(item.getItem() instanceof BowItem || item.getItem() instanceof CrossbowItem)) return false;
        var charged=item.getOrDefault(DataComponents.CHARGED_PROJECTILES,ChargedProjectiles.EMPTY);
        // Rockets have explosion/terrain side effects and are intentionally not fired by the companion.
        if(charged.contains(Items.FIREWORK_ROCKET)) return false;
        return !charged.isEmpty() || !ammo(item).isEmpty();
    }
    private int rangedSlot() {
        int preferred=c.inventory.selected();
        if(ranged(c.inventory.getItem(27+preferred))) return preferred;
        for(int i=0;i<9;i++) if(ranged(c.inventory.getItem(27+i))) return i;
        return -1;
    }
    private int meleeSlot() {
        int preferred=c.inventory.selected();
        var bestItem=c.inventory.getItem(27+preferred);
        int best=preferred;
        // Only actual weapon/tool slots are selected; never consume or move stored items.
        if(bestItem.is(net.minecraft.tags.ItemTags.SWORDS) || bestItem.is(net.minecraft.tags.ItemTags.AXES)) return best;
        for(int i=0;i<9;i++) { var item=c.inventory.getItem(27+i); if(item.is(net.minecraft.tags.ItemTags.SWORDS) || item.is(net.minecraft.tags.ItemTags.AXES)) return i; }
        if(bestItem.getItem() instanceof ProjectileWeaponItem) for(int i=0;i<9;i++) if(c.inventory.getItem(27+i).isEmpty()) return i;
        return best;
    }
    private Entity aimEntity(Mob target) { return target instanceof EnderDragon dragon ? dragon.head : target; }
    private void aim(Entity target,float speed) {
        Vec3 point=target.position().add(0,target.getBbHeight()*0.5,0);
        double distance=c.position().distanceTo(point);
        point=point.add(target.getDeltaMovement().scale(Math.min(10,distance/speed)));
        Vec3 delta=point.subtract(c.getEyePosition().add(0,-0.1,0));
        // Solve the low trajectory with vanilla air drag and gravity. Fixed angular
        // compensation overshoots short mobs and undershoots distant flying targets.
        double low=.05,high=40;
        for(int i=0;i<18;i++) {
            double t=(low+high)/2, travel=(1-Math.pow(.99,t))/.01;
            double rise=delta.y+5*(t-travel);
            double needed=(delta.x*delta.x+delta.z*delta.z+rise*rise)/(travel*travel);
            if(needed>speed*speed) low=t; else high=t;
        }
        double travel=(1-Math.pow(.99,high))/.01;
        double horizontal=Math.sqrt(delta.x*delta.x+delta.z*delta.z);
        double rise=delta.y+5*(high-travel);
        c.setYRot((float)(Math.toDegrees(Math.atan2(delta.z,delta.x))-90));
        c.setYHeadRot(c.getYRot()); c.setXRot((float)-Math.toDegrees(Math.atan2(rise,horizontal)));
    }
    public boolean tick(ServerPlayer p) {
        if(cooldown>0) cooldown--;
        if(!c.guardEnabled() || c.isCarried() || !p.isAlive() || p.isSpectator() || p.containerMenu instanceof CompanionMenu) { stopIfActive(); return false; }
        if(c.getTarget()!=null && c.distanceToSqr(p)>Math.pow(pursuitRadius()+2,2)) {
            stop(); CompanionManager.recall(p,c); return false;
        }
        if(c.distanceToSqr(p)>Math.pow(c.guardRadius()+4,2)) { stopIfActive(); return false; }
        if(c.tickCount%4==0) {
            observe(p);
            Mob best=null; double priority=Double.MAX_VALUE;
            for(Mob mob:c.level().getEntitiesOfClass(Mob.class,p.getBoundingBox().inflate(THREAT_RANGE))) {
                if(targetsOwner(mob,p)) remember(mob,p);
                if(!isThreat(mob,p) || unreachable.containsKey(mob.getUUID())) continue;
                double score=score(mob,p);
                if(score<priority) { best=mob; priority=score; }
            }
            c.setTarget(best);
        }
        if(!(c.getTarget() instanceof Mob target) || !isThreat(target,p)) { stopIfActive(); return false; }
        if(!target.getUUID().equals(lastTarget)) { c.stopUsingItem(); charging=0; stalled=0; lastDistance=Double.MAX_VALUE; lastTarget=target.getUUID(); }
        Entity aim=aimEntity(target);
        c.getLookControl().setLookAt(aim,60,60);
        double distance=c.distanceToSqr(aim);
        boolean sight=c.hasLineOfSight(aim), close=aim instanceof LivingEntity living ? c.isWithinMeleeAttackRange(living) : c.getBoundingBox().inflate(1.5).intersects(aim.getBoundingBox());
        boolean arrowImmune=id(target).equals("enderman") || (target instanceof EnderDragon dragon && dragon.getPhaseManager().getCurrentPhase().isSitting());
        int slot=close || arrowImmune ? -1 : rangedSlot();
        if(slot>=0 && sight && distance<=THREAT_RANGE*THREAT_RANGE) {
            c.travel.stop(); c.inventory.equipForCombat(slot); stalled=0;
            if(cooldown>0) return true;
            var weapon=c.getMainHandItem(); boolean crossbow=weapon.getItem() instanceof CrossbowItem;
            if(!c.isUsingItem()) { c.startUsingItem(InteractionHand.MAIN_HAND); charging=0; }
            int duration=crossbow?Math.max(5,CrossbowItem.getChargeDuration(weapon,c)):20;
            if(++charging<duration && !(crossbow && CrossbowItem.isCharged(weapon))) return true;
            aim(aim,crossbow?3.15f:3.0f);
            if(crossbow) {
                if(!CrossbowItem.isCharged(weapon)) weapon.set(DataComponents.CHARGED_PROJECTILES,ChargedProjectiles.ofNonEmpty(ProjectileWeaponAccess.partnerDraw(weapon,ammo(weapon),c)));
                // Null target uses the same aimed rotation as the bow (including dragon head).
                ((CrossbowItem)weapon.getItem()).performShooting(c.level(),c,InteractionHand.MAIN_HAND,weapon,3.15f,0.5f,null);
            } else {
                var arrows=ProjectileWeaponAccess.partnerDraw(weapon,ammo(weapon),c);
                ((ProjectileWeaponAccess)weapon.getItem()).partnerShoot((ServerLevel)c.level(),c,InteractionHand.MAIN_HAND,weapon,arrows,3.0f,0.5f,true,target);
                c.playSound(SoundEvents.ARROW_SHOOT,1,1);
            }
            c.stopUsingItem(); charging=0; cooldown=2; c.inventory.setChanged(); return true;
        }
        c.stopUsingItem(); charging=0; c.inventory.equipForCombat(meleeSlot());
        if(!close && target.distanceToSqr(p)>pursuitRadius()*pursuitRadius()) {stop();return false;}
        if(close && sight) {
            c.travel.stop(); stalled=0;
            if(cooldown==0 && target.getInvulnerableTime()<=10) {
                c.swingForAttack(InteractionHand.MAIN_HAND); c.doHurtTarget((ServerLevel)c.level(),aim);
                cooldown=Math.clamp((int)Math.ceil(20/Math.max(.1,c.getAttributeValue(Attributes.ATTACK_SPEED)*1.5)),6,20);
            }
        } else if(c.tickCount%4==0) {
            // Do not walk beyond the owner's guard circle to chase an airborne archer.
            if(target.distanceToSqr(p)<=pursuitRadius()*pursuitRadius()) c.travel.moveTo(aim.position(),1.25);
            else c.travel.stop();
            stalled=distance<lastDistance-.25 ? 0 : stalled+4; lastDistance=distance;
            if(stalled>=60) { unreachable.put(target.getUUID(),now()+80); stop(); return false; }
        }
        return true;
    }
}
