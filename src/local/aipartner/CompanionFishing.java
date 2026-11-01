package local.aipartner;

import com.mojang.authlib.GameProfile;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** A bounded local job using vanilla fishing physics, bite timers and fishing loot.
 * The task owner calls tick once per server tick, ahead of following/resting/combat. */
public final class CompanionFishing {
    public static final int MAX_CAST_DISTANCE=12, MAX_CATCHES=64, MAX_TICKS=20*60*10;
    // Client initializer installs a constructor for an unregistered presentation-only player.
    public static Function<CompanionEntity,Player> clientActorFactory=c->null;
    private final CompanionEntity c;
    private FishingHook hook;
    private FakePlayer actor;
    private BlockPos water;
    private ItemStack rod=ItemStack.EMPTY;
    private int catches, requested, elapsed, castAge, recastDelay, rodSlot=-1;
    private String state="idle", reason="";

    public CompanionFishing(CompanionEntity companion) { c=companion; }
    public boolean isActive() { return active(); }
    public boolean active() { return state.equals("running"); }
    public FishingHook hook() { return hook; }

    public static GameProfile profile(CompanionEntity companion) {
        return new GameProfile(UUID.nameUUIDFromBytes(("ai-partner-fishing:"+companion.getUUID()).getBytes(StandardCharsets.UTF_8)),"[CodexFishing]");
    }

    public void start(BlockPos position,int maxCatches) {
        if(!(c.level() instanceof ServerLevel level)) throw new IllegalArgumentException("钓鱼需要服务端存档。");
        if(c.isCarried()) throw new IllegalArgumentException("请先放下伙伴再钓鱼。");
        if(maxCatches<1 || maxCatches>MAX_CATCHES) throw new IllegalArgumentException("一次钓鱼数量须为 1～64。");
        if(!level.hasChunkAt(position) || !level.getFluidState(position).is(FluidTags.WATER)) throw new IllegalArgumentException("目标必须是已加载的水面。");
        if(c.distanceToSqr(Vec3.atCenterOf(position))>MAX_CAST_DISTANCE*MAX_CAST_DISTANCE) throw new IllegalArgumentException("水面超过 12 格，请先让伙伴靠近岸边。");
        int slot=findRod();
        if(slot<0) throw new IllegalArgumentException("伙伴背包里没有钓鱼竿。");
        if(!hasCapacity()) throw new IllegalArgumentException("伙伴背包已满，请先腾出空间。");
        cancel("开始新的钓鱼任务");
        water=position.immutable(); requested=maxCatches; catches=0; elapsed=0; castAge=0; recastDelay=0;
        rodSlot=slot; rod=c.inventory.getItem(slot);
        c.combat.stop(); c.inventory.equipForWork(slot); c.getNavigation().stop();
        actor=FakePlayer.get(level,profile(c)); actor.setGameMode(GameType.SURVIVAL);
        actor.setHealth(actor.getMaxHealth()); actor.setPermanentlyInvulnerable(true);
        actor.getAbilities().instabuild=false; syncActor();
        state="running"; reason="等待鱼咬钩";
        try { cast(); } catch(IllegalArgumentException e) { finish("failed",e.getMessage()); throw e; }
    }

    private int findRod() {
        int selected=27+c.inventory.selected();
        if(c.inventory.getItem(selected).is(Items.FISHING_ROD)) return selected;
        for(int slot=27;slot<36;slot++) if(c.inventory.getItem(slot).is(Items.FISHING_ROD)) return slot;
        for(int slot=0;slot<27;slot++) if(c.inventory.getItem(slot).is(Items.FISHING_ROD)) return slot;
        return -1;
    }

    private boolean hasCapacity() {
        for(int slot=0;slot<36;slot++) {
            ItemStack item=c.inventory.getItem(slot);
            if(item.isEmpty() || item.getCount()<Math.min(item.getMaxStackSize(),c.inventory.getMaxStackSize())) return true;
        }
        return false;
    }

    private void syncActor() {
        actor.setPos(c.position()); actor.setYRot(c.getYRot()); actor.setXRot(c.getXRot());
        actor.setItemInHand(InteractionHand.MAIN_HAND,rod);
        actor.setItemInHand(InteractionHand.OFF_HAND,ItemStack.EMPTY);
    }

    private Vec3 hand() { return c.position().add(0,c.isResting()?0.9:1.4,0); }

    private void cast() {
        Vec3 origin=hand(), target=Vec3.atBottomCenterOf(water).add(0,0.55,0), delta=target.subtract(origin);
        c.setYRot((float)(Math.toDegrees(Math.atan2(delta.z,delta.x))-90));
        c.setYHeadRot(c.getYRot()); c.setYBodyRot(c.getYRot());
        c.setXRot((float)-Math.toDegrees(Math.atan2(delta.y,delta.horizontalDistance())));
        syncActor();
        int flight=16; double drag=.92, gravity=.029999999329447746;
        double travel=(1-Math.pow(drag,flight))/(1-drag);
        Vec3 velocity=new Vec3(delta.x/travel,(delta.y+gravity*(flight-drag*travel)/(1-drag))/travel,delta.z/travel);
        // Reject blocked trajectories before creating a bobber. Never fish through walls.
        Vec3 point=origin,motion=velocity;
        for(int i=0;i<flight;i++) {
            motion=motion.add(0,-gravity,0); Vec3 next=point.add(motion);
            var hit=c.level().clip(new ClipContext(point,next,ClipContext.Block.COLLIDER,ClipContext.Fluid.NONE,c));
            if(hit.getType()!=HitResult.Type.MISS) throw new IllegalArgumentException("抛竿路线被方块挡住，请换一处可见水面。");
            point=next; motion=motion.scale(drag);
        }
        ServerLevel level=(ServerLevel)c.level();
        int luck=EnchantmentHelper.getFishingLuckBonus(level,rod,actor);
        int lure=(int)(20*EnchantmentHelper.getFishingTimeReduction(level,rod,actor));
        hook=new FishingHook(actor,level,luck,lure);
        ((CompanionFishingHook)hook).partnerBind(c,actor);
        hook.setPos(origin); hook.setDeltaMovement(velocity);
        if(!level.addFreshEntity(hook)) { hook.discard(); hook=null; throw new IllegalArgumentException("鱼漂生成失败。"); }
        castAge=0; c.swingForAttack(InteractionHand.MAIN_HAND); c.playSound(SoundEvents.FISHING_BOBBER_THROW,.6f,1);
    }

    /** Returns true while this job owns the companion's movement; no model polling needed. */
    public boolean tick() {
        if(!active()) return false;
        if(c.isRemoved() || !c.isAlive() || c.isCarried() || actor==null || actor.level()!=c.level()) {
            finish("cancelled","伙伴被抱起、卸载或切换了维度"); return false;
        }
        if(++elapsed>MAX_TICKS) { finish("completed","已达到本次 10 分钟上限"); return false; }
        if(!c.level().hasChunkAt(water) || !c.level().getFluidState(water).is(FluidTags.WATER)) {
            finish("failed","目标水面已消失或卸载"); return false;
        }
        if(c.distanceToSqr(Vec3.atCenterOf(water))>MAX_CAST_DISTANCE*MAX_CAST_DISTANCE) {
            finish("cancelled","伙伴离开了钓鱼位置"); return false;
        }
        if(rod.isEmpty() || rodSlot<0 || c.inventory.getItem(rodSlot)!=rod || !rod.is(Items.FISHING_ROD)) {
            finish("completed","钓鱼竿已损坏或被取走"); return false;
        }
        if(!hasCapacity()) { finish("completed","伙伴背包已满"); return false; }
        c.getNavigation().stop(); c.setTarget(null); c.inventory.equipForWork(rodSlot);
        c.getLookControl().setLookAt(water.getX()+.5,water.getY()+.6,water.getZ()+.5,30,30); syncActor();
        if(hook==null) {
            if(recastDelay-->0) return true;
            try { cast(); } catch(IllegalArgumentException e) { finish("failed",e.getMessage()); }
            return active();
        }
        if(hook.isRemoved()) { hook=null; finish("failed","鱼漂失效，请重新选择水面"); return false; }
        ++castAge;
        if(((CompanionFishingHook)hook).partnerBiting()) {
            FishingHook retrieved=hook;
            int damage=retrieved.retrieve(rod); hook=null;
            if(damage>0) {
                rod.hurtAndBreak(damage,c,EquipmentSlot.MAINHAND); c.inventory.setChanged(); catches++;
                c.swingForAttack(InteractionHand.MAIN_HAND); c.playSound(SoundEvents.FISHING_BOBBER_RETRIEVE,.6f,1);
            }
            if(((CompanionFishingHook)retrieved).partnerOverflow()) { finish("completed","背包已满，剩余渔获已放在脚边"); return false; }
            if(catches>=requested) { finish("completed","已完成指定钓鱼数量"); return false; }
            recastDelay=20;
        } else if(castAge>100 && !hook.isInWater()) {
            finish("failed","鱼漂未落在水中，请换一个落点"); return false;
        }
        return true;
    }

    public void cancel() { cancel("任务已取消"); }
    public void cancel(String why) { if(active() || hook!=null) finish("cancelled",why); }
    private void finish(String result,String why) {
        if(hook!=null) { hook.discard(); hook=null; }
        if(actor!=null) { actor.fishing=null; actor.setItemInHand(InteractionHand.MAIN_HAND,ItemStack.EMPTY); }
        if(rodSlot>=0) c.inventory.equipForWork(-1);
        actor=null; rod=ItemStack.EMPTY;
        rodSlot=-1; state=result; reason=why;
    }
    public com.google.gson.JsonObject status() {
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("state",state); result.put("reason",reason); result.put("catches",catches);
        result.put("requested",requested); result.put("elapsed_ticks",elapsed);
        result.put("max_ticks",MAX_TICKS); result.put("active",active());
        if(water!=null) result.put("water",Map.of("x",water.getX(),"y",water.getY(),"z",water.getZ()));
        if(hook!=null && !hook.isRemoved()) { result.put("bobber_id",hook.getId()); result.put("open_water",hook.isOpenWaterFishing()); }
        return new com.google.gson.Gson().toJsonTree(result).getAsJsonObject();
    }
}
