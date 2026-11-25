package local.aipartner;

import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.attributes.*;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.Vec3;
import java.util.EnumSet;
import java.util.UUID;
import net.fabricmc.fabric.api.menu.v1.ExtendedMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.core.BlockPos;

/** A persistent friendly humanoid. The game executes movement independently of model turns. */
public final class CompanionEntity extends PathfinderMob implements ExtendedMenuProvider<Integer> {
    public static final int FOLLOW = 0, STAY = 1, MOVE = 2;
    private static final EntityDataAccessor<String> OWNER = SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<Integer> MODE = SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<String> SPEECH = SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<Boolean> GUARD = SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Integer> RADIUS = SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Boolean> REST = SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Boolean> WAVE = SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Boolean> DEFENDING = SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Boolean> PROACTIVE = SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Boolean> PROTECT_NAMED = SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.BOOLEAN);
    public final CompanionInventory inventory = new CompanionInventory(this);
    public final CompanionCombat combat = new CompanionCombat(this);
    public final CompanionAmbient ambient = new CompanionAmbient(this);
    public final CompanionWork work = new CompanionWork(this);
    public final CompanionInteraction interaction = new CompanionInteraction(this);
    public final CompanionFishing fishing = new CompanionFishing(this);
    public final CompanionRecovery recovery = new CompanionRecovery(this);
    public final CompanionTravel travel = new CompanionTravel(this);
    public final NamedChests chests = new NamedChests();
    public final CompanionGuide guide = new CompanionGuide(this);
    private Vec3 destination;
    private int speechTicks, blockedTicks, waveTicks;
    private BlockPos campfire;
    private boolean acceptingItemEffect;

    public CompanionEntity(EntityType<? extends CompanionEntity> type, Level level) {
        super(type, level);
        setPersistenceRequired();
        setPermanentlyInvulnerable(true);
        setCanPickUpLoot(false);
        getNavigation().setCanOpenDoors(true);
        getNavigation().getNodeEvaluator().setCanPassDoors(true);
        setCustomName(Component.literal("Codex"));
        setCustomNameVisible(true);
        setPathfindingMalus(PathType.LAVA, -1);
        setPathfindingMalus(PathType.FIRE_IN_NEIGHBOR, -1);
        setPathfindingMalus(PathType.FIRE, -1);
    }

    public static AttributeSupplier.Builder attributes() {
        return Mob.createMobAttributes().add(Attributes.MAX_HEALTH, 20)
            .add(Attributes.MOVEMENT_SPEED, 0.3).add(Attributes.FOLLOW_RANGE, 48)
            .add(Attributes.KNOCKBACK_RESISTANCE, 1).add(Attributes.STEP_HEIGHT, 1).add(Attributes.SCALE, 1)
            .add(Attributes.ATTACK_DAMAGE, 2).add(Attributes.ATTACK_SPEED, 4).add(Attributes.ATTACK_KNOCKBACK, 0);
    }

    @Override protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(OWNER, ""); builder.define(MODE, FOLLOW); builder.define(SPEECH, "");
        builder.define(GUARD, true); builder.define(RADIUS, 16); builder.define(REST, false); builder.define(WAVE, false);
        builder.define(DEFENDING,false);
        builder.define(PROACTIVE,true); builder.define(PROTECT_NAMED,true);
    }

    public UUID ownerId() {
        try { return UUID.fromString(entityData.get(OWNER)); } catch (IllegalArgumentException e) { return null; }
    }
    public void setOwner(UUID owner) { entityData.set(OWNER, owner.toString()); }
    public void clearLeader() { entityData.set(OWNER,""); }
    public void followPlayer(ServerPlayer player) {
        if (isCarried() && getVehicle() != player) detach();
        if (!player.getUUID().equals(ownerId())) {
            cancelActivities("跟随对象已切换"); combat.stop(); setOwner(player.getUUID());
        }
    }
    private UUID requester;
    public void requestedBy(ServerPlayer player) { requester = player.getUUID(); }
    private ServerPlayer actorForTick() {
        if (requester != null && level() instanceof ServerLevel level
                && (work.isActive() || interaction.isActive() || fishing.isActive()))
            return level.getServer().getPlayerList().getPlayer(requester);
        return owner();
    }
    public int mode() { return entityData.get(MODE); }
    public void setMode(int mode) {
        if (mode < FOLLOW || mode > MOVE) throw new IllegalArgumentException("Invalid companion mode");
        guide.cancel();
        entityData.set(MODE, mode); travel.stop(); blockedTicks = 0;
        if (mode != STAY) { CompanionSeating.clear(this); entityData.set(REST, false); }
        if (mode != MOVE) destination = null;
    }
    public void walkTo(Vec3 position) { setMode(MOVE); destination = position; travel.moveTo(position, 1); }
    public boolean isCarried() { return getVehicle() instanceof Player; }
    public boolean guardEnabled() { return entityData.get(GUARD); }
    public void setGuardEnabled(boolean value) { entityData.set(GUARD,value); if(!value) combat.stop(); }
    public boolean proactiveGuard() { return entityData.get(PROACTIVE); }
    public void setProactiveGuard(boolean value) { entityData.set(PROACTIVE,value); combat.stop(); }
    public boolean protectNamed() { return entityData.get(PROTECT_NAMED); }
    public void setProtectNamed(boolean value) { entityData.set(PROTECT_NAMED,value); combat.stop(); }
    public int guardRadius() { return entityData.get(RADIUS); }
    public void setGuardRadius(int value) { if(value<4 || value>24) throw new IllegalArgumentException("Guard radius must be 4..24"); entityData.set(RADIUS,value); }
    public boolean isResting() { return entityData.get(REST) && !entityData.get(DEFENDING) && !isCarried(); }
    public void setResting(boolean value) { if(value) setMode(STAY); else CompanionSeating.clear(this); entityData.set(REST,value); travel.stop(); }
    public void cancelActivities(String reason) { guide.cancel(); work.cancel(reason); fishing.cancel(reason); interaction.cancel(reason); }
    public boolean isWaving() { return entityData.get(WAVE); }
    public void wave() { waveTicks=60; entityData.set(WAVE,true); }
    public boolean isThreat(Mob mob, ServerPlayer player) {
        return combat.isThreat(mob, player);
    }
    @Override public net.minecraft.world.item.ItemStack getProjectile(net.minecraft.world.item.ItemStack weapon) { return combat.ammo(weapon); }
    public void openInventory(ServerPlayer player) {
        if(!inventory.stillValid(player)) throw new IllegalArgumentException("伙伴行囊暂时无法打开。");
        interaction.cancel("主人正在整理伙伴背包");
        travel.stop(); player.openMenu(this);
        CompanionManager.holdInventory(player,this);
    }
    @Override public Integer getScreenOpeningData(ServerPlayer player) { return getId(); }
    @Override public Component getDisplayName() { return Component.literal("Codex"); }
    @Override public AbstractContainerMenu createMenu(int id, Inventory playerInventory, Player player) {
        return inventory.stillValid(player) ? new CompanionMenu(id,playerInventory,this,getId()) : null;
    }
    public String speech() { return entityData.get(SPEECH); }
    public void speak(String message) {
        int count = message.codePointCount(0, message.length());
        String line = message.replace('\n', ' ').replace('\r', ' ');
        if (count > 64) line = line.substring(0, line.offsetByCodePoints(0, 64)) + "…";
        entityData.set(SPEECH, line); speechTicks = 200;
    }

    public ServerPlayer owner() {
        if (!(level() instanceof ServerLevel level) || ownerId() == null) return null;
        return level.getServer().getPlayerList().getPlayer(ownerId());
    }

    @Override protected void registerGoals() {
        goalSelector.addGoal(0, new FloatGoal(this));
        goalSelector.addGoal(1, new Goal() {
            { setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK)); }
            @Override public boolean canUse() { return !isCarried() && actorForTick() != null; }
            @Override public boolean requiresUpdateEveryTick() { return true; }
            @Override public void tick() {
                ServerPlayer player = actorForTick();
                if (player == null || player.level() != level()) { cancelActivities("主人不在当前维度"); return; }
                if (travel.isJumping()) return;
                inventory.equipForWork(-1);
                if (owner() != null && owner().level() == level() && guardTick(owner())) { interaction.cancel("优先护卫主人，已停止交互并归还物品"); work.pause(); fishing.cancel("优先护卫主人，钓鱼已停止"); return; }
                if (CompanionManager.viewing(CompanionEntity.this)) { work.pause(); fishing.cancel("正在整理伙伴背包"); travel.stop(); return; }
                if (fishing.tick()) return;
                if (interaction.tick(player)) return;
                if (work.tick(player)) return;
                player = owner();
                if (player == null || player.level() != level()) { travel.stop(); return; }
                if (guide.tick(player)) return;
                if (isResting()) {
                    travel.stop();
                    if(tickCount%100==0) {
                        campfire=null;
                        for(BlockPos pos:BlockPos.betweenClosed(blockPosition().offset(-4,-1,-4),blockPosition().offset(4,1,4))) {
                            var state=level().getBlockState(pos);
                            if(state.getBlock() instanceof CampfireBlock && state.getValue(CampfireBlock.LIT)) { campfire=pos.immutable(); break; }
                        }
                    }
                    if(campfire!=null) getLookControl().setLookAt(campfire.getX()+0.5,campfire.getY()+0.7,campfire.getZ()+0.5,15,15);
                    else getLookControl().setLookAt(player,15,15);
                    return;
                }
                getLookControl().setLookAt(player, 30, 30);
                if (mode() == STAY) { travel.stop(); return; }
                if (mode() == MOVE && destination != null) {
                    if (distanceToSqr(destination) < 1.5) { setMode(STAY); return; }
                    if (tickCount % 10 == 0) travel.moveTo(destination, 1);
                    return;
                }
                double distance = distanceToSqr(player);
                if (distance < 6.25) { travel.stop(); blockedTicks = 0; return; }
                if (tickCount % 10 == 0) {
                    boolean path = travel.moveTo(player.position(), 1.15);
                    blockedTicks = !path || getNavigation().isDone() ? blockedTicks + 10 : 0;
                }
                if (distance > 32 * 32 || blockedTicks >= 100) {
                    CompanionManager.recall(player, CompanionEntity.this);
                    blockedTicks = 0;
                }
            }
        });
    }

    private boolean guardTick(ServerPlayer player) {
        return combat.tick(player);
    }

    /** Custom damage retains provenance for player safety and allows retaliation. */
    @Override public boolean doHurtTarget(ServerLevel level, Entity target) {
        if (CompanionSafety.protectedEntity(target)) return false;
        var weapon=getWeaponItem(); var source=CompanionSafety.damage(this, this, false);
        float damage=EnchantmentHelper.modifyDamage(level,weapon,target,source,(float)getAttributeValue(Attributes.ATTACK_DAMAGE));
        damage+=weapon.getItem().getAttackDamageBonus(target,damage,source);
        var previousMotion=target.getDeltaMovement();
        boolean hit=target.hurtServer(level,source,damage);
        if(hit) {
            causeExtraKnockback(target,getKnockback(target,source),previousMotion,source,damage,true);
            if(target instanceof LivingEntity living) weapon.hurtEnemy(living,this);
            EnchantmentHelper.doPostAttackEffects(level,target,source);
            setLastHurtMob(target); playAttackSound(); inventory.setChanged();
        }
        postPiercingAttack(); return hit;
    }

    @Override public void tick() {
        super.tick();
        if (level().isClientSide()) return;
        interaction.cooldownTick();
        travel.tick(actorForTick());
        ambient.tick();
        CompanionSeating.tick(this);
        recovery.tick(actorForTick());
        if (actorForTick() == null || isCarried()) cancelActivities("主人离线或伙伴被抱起");
        entityData.set(DEFENDING,getTarget()!=null && !isCarried());
        setPermanentlyInvulnerable(true);
        if (getHealth() < getMaxHealth()) setHealth(getMaxHealth());
        setAirSupply(getMaxAirSupply()); clearFire();
        if (speechTicks > 0 && --speechTicks == 0) entityData.set(SPEECH, "");
        if (waveTicks > 0 && --waveTicks == 0) entityData.set(WAVE,false);
        if (isCarried()) { setNoAi(true); setNoGravity(true); getAttribute(Attributes.SCALE).setBaseValue(0.55); }
        else if (isNoAi()) { setNoAi(false); setNoGravity(false); getAttribute(Attributes.SCALE).setBaseValue(1); }
        if (getY() < level().getMinY() - 24) {
            ServerPlayer player = owner();
            if (player != null) CompanionManager.recall(player, this);
        }
    }

    public void carry(ServerPlayer player) {
        if (isCarried() && getVehicle() != player) throw new IllegalArgumentException("伙伴正在被其他玩家抱着。");
        if (isCarried()) return;
        if (player.isPassenger()) throw new IllegalArgumentException("Leave your vehicle before picking up Codex");
        if (distanceToSqr(player) > 16) throw new IllegalArgumentException("Bring Codex within 4 blocks first");
        cancelActivities("伙伴被抱起"); CompanionSeating.clear(this); entityData.set(REST,false);
        combat.stop(); travel.stop();
        if (!startRiding(player, true, false)) throw new IllegalArgumentException("Could not pick up companion");
        setTarget(null); entityData.set(DEFENDING,false);
        setNoAi(true); setNoGravity(true); getAttribute(Attributes.SCALE).setBaseValue(0.55);
        player.positionRider(this);
    }

    public void release(ServerPlayer player) {
        if (isCarried() && getVehicle() != player) throw new IllegalArgumentException("请让抱着伙伴的玩家放下它。");
        if(!isCarried())throw new IllegalArgumentException("你目前没有抱着伙伴");
        Vec3 feet=CompanionPlacement.aimedPosition(player,this);
        detach();teleportTo(feet.x,feet.y,feet.z);setDeltaMovement(Vec3.ZERO);resetFallDistance();
    }

    private void detach() {
        stopRiding();setNoAi(false);setNoGravity(false);getAttribute(Attributes.SCALE).setBaseValue(1);
    }

    /** Disconnect/shutdown/recall have no meaningful crosshair placement request. */
    public void releaseForUnload(ServerPlayer player) {
        if(getVehicle()!=player)return;
        detach();
        CompanionManager.recall(player, this);
    }

    @Override public Vec3 getVehicleAttachmentPoint(Entity vehicle) {
        if (vehicle instanceof net.minecraft.world.entity.decoration.Cushion) return new Vec3(0, 0.625 * getScale(), 0);
        if (vehicle instanceof Player player) {
            double radians = Math.toRadians(player.getYRot());
            Vec3 held = player.position().add(-Math.sin(radians) * 0.75, player.isCrouching() ? 0.35 : 0.55, Math.cos(radians) * 0.75);
            return player.getPassengerRidingPosition(this).subtract(held);
        }
        return super.getVehicleAttachmentPoint(vehicle);
    }

    @Override public void rideTick() {
        super.rideTick();
        if (getVehicle() instanceof Player player) {
            setYRot(player.getYRot()); setYHeadRot(player.getYRot()); setYBodyRot(player.getYRot()); setXRot(0);
        }
    }

    @Override protected InteractionResult mobInteract(Player player, InteractionHand hand) {
        if (hand != InteractionHand.MAIN_HAND) return InteractionResult.PASS;
        if (player instanceof ServerPlayer serverPlayer) {
            try {
                if(player.isShiftKeyDown()) { if (isCarried()) release(serverPlayer); else carry(serverPlayer); }
                else openInventory(serverPlayer);
            } catch (IllegalArgumentException e) { player.sendSystemMessage(Component.literal(e.getMessage())); }
        }
        return InteractionResult.SUCCESS;
    }

    @Override public boolean hurtServer(ServerLevel level, DamageSource source, float amount) { return false; }
    @Override public boolean canBeSeenAsEnemy() { return !isCarried()&&canBeSeenByAnyone(); }
    @Override public boolean isInvulnerableTo(ServerLevel level, DamageSource source) { return true; }
    @Override public void kill(ServerLevel level) { /* This friendly companion cannot be killed. */ }
    @Override public boolean causeFallDamage(double distance, float multiplier, DamageSource source) { return false; }
    @Override public boolean canBeAffected(MobEffectInstance effect) { return acceptingItemEffect && effect.getEffect().value().isBeneficial(); }
    public boolean addItemEffect(MobEffectInstance effect) {
        acceptingItemEffect=true;
        try{return addEffect(new MobEffectInstance(effect));}finally{acceptingItemEffect=false;}
    }
    @Override public boolean isPushable() { return false; }
    @Override public boolean isIgnoringBlockTriggers() { return true; }
    @Override public boolean isSteppingCarefully() { return true; }
    @Override public boolean dampensVibrations() { return true; }
    @Override public boolean removeWhenFarAway(double distance) { return false; }
    @Override public void checkDespawn() { }

    @Override protected void addAdditionalSaveData(ValueOutput output) {
        interaction.cancel("保存伙伴状态，已归还临时交互物品");
        super.addAdditionalSaveData(output);
        interaction.save(output);
        chests.save(output);
        guide.save(output);
        output.putString("CompanionOwner", entityData.get(OWNER)); output.putInt("CompanionMode", mode());
        output.putString("TravelPace", travel.pace());
        output.putBoolean("GuardEnabled",guardEnabled()); output.putInt("GuardRadius",guardRadius());
        output.putInt("CombatVersion",1); output.putBoolean("ProactiveGuard",proactiveGuard()); output.putBoolean("ProtectNamed",protectNamed());
        output.putBoolean("Resting",entityData.get(REST)); inventory.save(output.child("CompanionInventory"));
        if (destination != null) { output.putDouble("TargetX", destination.x); output.putDouble("TargetY", destination.y); output.putDouble("TargetZ", destination.z); }
    }
    @Override protected void readAdditionalSaveData(ValueInput input) {
        super.readAdditionalSaveData(input);
        entityData.set(OWNER, input.getStringOr("CompanionOwner", ""));
        int saved = input.getIntOr("CompanionMode", FOLLOW);
        setMode(saved >= FOLLOW && saved <= MOVE ? saved : FOLLOW);
        String savedPace = input.getStringOr("TravelPace", "auto");
        travel.setPace(java.util.Set.of("auto", "walk", "sprint").contains(savedPace) ? savedPace : "auto");
        setGuardEnabled(input.getBooleanOr("GuardEnabled",true));
        int radius=input.getIntOr("GuardRadius",16);
        if(input.getIntOr("CombatVersion",0)==0 && radius==12) radius=16;
        setGuardRadius(Math.clamp(radius,4,24));
        setProactiveGuard(input.getBooleanOr("ProactiveGuard",true)); setProtectNamed(input.getBooleanOr("ProtectNamed",true));
        entityData.set(REST,input.getBooleanOr("Resting",false)); inventory.load(input.childOrEmpty("CompanionInventory"));
        interaction.load(input);
        chests.load(input);
        guide.load(input);
        if (mode() == MOVE) destination = new Vec3(input.getDoubleOr("TargetX", getX()), input.getDoubleOr("TargetY", getY()), input.getDoubleOr("TargetZ", getZ()));
        setNoAi(false); setNoGravity(false); getAttribute(Attributes.SCALE).setBaseValue(1); setPermanentlyInvulnerable(true);
    }
}
