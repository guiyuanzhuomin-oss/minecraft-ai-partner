package local.aipartner;

import com.google.gson.JsonObject;
import java.util.*;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.*;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.*;

/** Explicit, bounded survival jobs; world changes use vanilla player interactions. */
public final class CompanionWork {
    public static final int MAX_RADIUS=16, MAX_COUNT=64, MAX_TICKS=12000;
    private final CompanionEntity c;
    private CompanionActor actor;
    private BlockPos origin,target;
    private final ArrayDeque<BlockPos> queue=new ArrayDeque<>();
    private String action="",state="idle",reason="",filter="",entityUuid="";
    private int radius,requested,done,ticks,stuck,delay;
    private int harvested,planted,unplanted;
    private float progress;
    private Block block;
    public CompanionWork(CompanionEntity c) { this.c=c; }
    public boolean isActive() { return state.equals("running"); }
    public JsonObject start(ServerPlayer owner,String action,BlockPos target,int radius,int count,String filter,String entityUuid) {
        if(!c.belongsTo(owner)||owner.level()!=c.level()) throw new IllegalArgumentException("伙伴与主人必须在同一维度");
        if(!Set.of("mine","chop","farm","collect","fill_water","fill_lava","feed").contains(action)) throw new IllegalArgumentException("未知工作类型");
        if(radius<1||radius>MAX_RADIUS||count<1||count>MAX_COUNT) throw new IllegalArgumentException("工作半径须为1～16，数量须为1～64");
        if(c.isCarried()) throw new IllegalArgumentException("请先放下伙伴");
        if(target==null && (action.equals("mine")||action.equals("chop")||action.startsWith("fill_"))) throw new IllegalArgumentException("该工作必须明确指定目标方块");
        BlockPos center=target==null?c.blockPosition():target;
        if(!c.level().hasChunkAt(center)||c.distanceToSqr(Vec3.atCenterOf(center))>256) throw new IllegalArgumentException("目标必须已加载且在伙伴16格内");
        BlockState initial=c.level().getBlockState(center);
        if(action.equals("mine")&&!safe(center,"single".equals(filter)||"any".equals(filter))) throw new IllegalArgumentException("目标不可破坏；拆除容器请显式使用 filter=single 或 any");
        if(action.equals("chop")&&!initial.is(BlockTags.LOGS)) throw new IllegalArgumentException("砍树目标必须是原木");
        cancel("开始新工作"); this.action=action; this.origin=center.immutable(); this.target=null; this.radius=radius;requested=count;
        this.filter=filter==null?"":filter;this.entityUuid=entityUuid==null?"":entityUuid;
        done=ticks=stuck=delay=harvested=planted=unplanted=0;progress=0;block=initial.getBlock();queue.clear();fed.clear();skippedItems.clear();
        actor=new CompanionActor(c);c.combat.stop();c.setResting(false);state="running";reason="正在工作";
        if(action.equals("mine")&&this.filter.equals("single")) {queue.add(center);requested=1;}
        else if(action.equals("mine")||action.equals("chop")) connected(center);
        else if(!action.equals("collect")&&!action.equals("feed")) {
            BlockPos.betweenClosed(center.offset(-radius,-radius,-radius),center.offset(radius,radius,radius)).forEach(p->{if(inRange(p)&&candidate(p))queue.add(p.immutable());});
            var sorted=new ArrayList<>(queue); sorted.sort(Comparator.comparingDouble(p->p.distSqr(center))); queue.clear();queue.addAll(sorted);
        }
        return status();
    }
    private boolean inRange(BlockPos p) { return p.distSqr(origin)<=radius*radius && c.level().hasChunkAt(p); }
    private boolean safe(BlockPos p) {
        return safe(p,action.equals("mine")&&(filter.equals("single")||filter.equals("any")));
    }
    private boolean safe(BlockPos p,boolean explicitDemolition) {
        BlockState s=c.level().getBlockState(p);
        return !s.isAir()&&!(s.getBlock() instanceof LiquidBlock)&&(!s.hasBlockEntity()||explicitDemolition)&&s.getDestroySpeed(c.level(),p)>=0;
    }
    private void connected(BlockPos start) {
        Set<BlockPos> seen=new HashSet<>();ArrayDeque<BlockPos> pending=new ArrayDeque<>();pending.add(start);
        while(!pending.isEmpty()&&queue.size()<256) {
            BlockPos p=pending.remove();if(!seen.add(p)||!inRange(p)||!safe(p))continue;
            BlockState s=c.level().getBlockState(p);if(action.equals("chop")?!s.is(BlockTags.LOGS):!filter.equals("any")&&s.getBlock()!=block)continue;
            queue.add(p);for(Direction d:Direction.values())pending.add(p.relative(d));
        }
    }
    private boolean candidate(BlockPos p) {
        BlockState s=c.level().getBlockState(p);
        if(action.startsWith("fill_")) return s.getFluidState().isSource()&&s.getFluidState().is(action.equals("fill_water")?FluidTags.WATER:FluidTags.LAVA)&&!s.hasBlockEntity();
        if(action.equals("farm")) return (!plantOnly()&&s.getBlock() instanceof CropBlock crop&&crop.isMaxAge(s)) || (plantOnly()&&(s.is(Blocks.FARMLAND)||s.is(Blocks.DIRT)||s.is(Blocks.GRASS_BLOCK))&&c.level().getBlockState(p.above()).isAir());
        return safe(p)&&(action.equals("chop")?s.is(BlockTags.LOGS):filter.equals("single")||filter.equals("any")||s.getBlock()==block);
    }
    public boolean tick(ServerPlayer owner) {
        if(!isActive())return false;
        if(owner==null||owner.level()!=c.level()||c.isCarried()||!c.isAlive()){cancel("主人离线、切换维度或伙伴无法工作");return false;}
        if(++ticks>MAX_TICKS){finish("completed","达到10分钟工作上限");return false;}
        if(done>=requested){finish("completed","已完成指定数量");return false;}
        if(delay-->0)return true;
        if(action.equals("collect"))return collect();
        if(action.equals("feed"))return feed();
        if(target==null){while(!queue.isEmpty()){BlockPos p=queue.remove();if(inRange(p)&&candidate(p)){target=p;break;}}if(target==null){finish("completed","范围内没有剩余可工作目标");return false;}}
        if(!inRange(target)||!candidate(target)){next();return true;}
        if(!approach(Vec3.atCenterOf(target),target))return true;
        actor.sync(target);
        if(action.startsWith("fill_")) {
            int slot=find(s->s.is(Items.BUCKET));if(slot<0){finish("failed","背包中没有空桶");return false;}
            if(actor.bucket(target,slot))done++;next();delay=10;
        } else if(action.equals("farm"))farm();
        else {
            int slot=bestTool(c.level().getBlockState(target));
            c.inventory.equipForWork(slot);progress+=actor.progress(target,slot);c.swing(InteractionHand.MAIN_HAND,net.minecraft.world.item.component.SwingAnimation.DEFAULT);
            ((ServerLevel)c.level()).destroyBlockProgress(c.getId(),target,Math.min(9,(int)(progress*10)));
            if(progress>=1){if(actor.destroy(target,slot))done++;next();delay=5;}
        }
        return isActive();
    }
    private int find(Predicate<ItemStack> predicate){for(int i=0;i<36;i++)if(predicate.test(c.inventory.getItem(i)))return i;return -1;}
    private int bestTool(BlockState state){int best=-1;float speed=1;for(int i=0;i<36;i++){ItemStack stack=c.inventory.getItem(i);if(stack.isEmpty()|| (state.requiresCorrectToolForDrops()&&!stack.isCorrectToolForDrops(state)))continue;float candidate=stack.getDestroySpeed(state);if(candidate>speed || best<0&&state.requiresCorrectToolForDrops()){best=i;speed=candidate;}}return best;}
    private boolean approach(Vec3 point,BlockPos p) {
        if(!c.level().noCollision(c,c.getBoundingBox())){if(++stuck>100){next();stuck=0;}return false;}
        if(c.distanceToSqr(point)>9) {
            if(++stuck>400){reason="跳过无法靠近的目标";next();stuck=0;}
            else if(stuck%20==1)c.travel.moveTo(point,1.0);
            return false;
        }
        var hit=c.level().clip(new ClipContext(c.getEyePosition(),point,ClipContext.Block.COLLIDER,ClipContext.Fluid.NONE,c));
        if(hit.getType()!=HitResult.Type.MISS&&!hit.getBlockPos().equals(p)){if(++stuck>100){next();stuck=0;}return false;}
        c.travel.stop();stuck=0;return true;
    }
    public boolean needsMovement() { return isActive()&&stuck>0; }
    private boolean plantOnly() { return filter.equals("plant")||filter.startsWith("plant:"); }
    private Item requestedSeed() {
        String seed=filter.startsWith("plant:")?filter.substring(6):filter;
        return switch(seed) {
            case "wheat","wheat_seeds","minecraft:wheat_seeds" -> Items.WHEAT_SEEDS;
            case "beetroot","beetroot_seeds","minecraft:beetroot_seeds" -> Items.BEETROOT_SEEDS;
            case "carrot","minecraft:carrot" -> Items.CARROT;
            case "potato","minecraft:potato" -> Items.POTATO;
            default -> null;
        };
    }
    private void farm() {
        BlockState s=c.level().getBlockState(target);
        if(s.getBlock() instanceof CropBlock crop&&crop.isMaxAge(s)) {
            Item specified=requestedSeed();
            Item seed=specified!=null?specified:s.is(Blocks.WHEAT)?Items.WHEAT_SEEDS:s.is(Blocks.BEETROOTS)?Items.BEETROOT_SEEDS:s.is(Blocks.CARROTS)?Items.CARROT:s.is(Blocks.POTATOES)?Items.POTATO:null;
            // Loot from this very crop can supply its replanting item. Lack of a seed
            // before harvesting must never prevent the harvest itself.
            if(actor.destroy(target,-1)) {
                harvested++;done++;
                if(!filter.equals("harvest")) {
                    int slot=seed==null?-1:find(i->i.is(seed));
                    if(slot>=0&&actor.useOn(target.below(),slot))planted++;else unplanted++;
                }
            }
            next();delay=10;
        }else if(plantOnly()) {
            if(!s.is(Blocks.FARMLAND)){int hoe=find(i->i.is(Items.WOODEN_HOE)||i.is(Items.STONE_HOE)||i.is(Items.COPPER_HOE)||i.is(Items.IRON_HOE)||i.is(Items.GOLDEN_HOE)||i.is(Items.DIAMOND_HOE)||i.is(Items.NETHERITE_HOE));if(hoe<0){finish("failed","种植需要锄头");return;}actor.useOn(target,hoe);}
            Item specified=requestedSeed();
            int seed=find(i->specified!=null?i.is(specified):i.is(Items.WHEAT_SEEDS)||i.is(Items.BEETROOT_SEEDS)||i.is(Items.CARROT)||i.is(Items.POTATO));
            if(seed<0){finish("failed","种植需要指定作物的种子");return;}if(c.level().getBlockState(target).is(Blocks.FARMLAND)&&actor.useOn(target,seed)){done++;planted++;}next();delay=10;
        }else next();
    }
    private boolean collect() {
        var items=c.level().getEntitiesOfClass(ItemEntity.class,new AABB(origin).inflate(radius),i->i.isAlive()&&!skippedItems.contains(i.getUUID())&&!i.hasPickUpDelay()&&pickupAllowed(i)&&inRange(i.blockPosition())&&(filter.isEmpty()||BuiltInRegistries.ITEM.getKey(i.getItem().getItem()).toString().equals(filter)));
        items.sort(Comparator.comparingDouble(c::distanceToSqr));
        if(items.isEmpty()){finish("completed","范围内没有符合条件的掉落物");return false;}
        ItemEntity item=items.getFirst();if(!approach(item.position(),item.blockPosition())){if(stuck==0)skippedItems.add(item.getUUID());return true;}
        int allowed=Math.min(requested-done,item.getItem().getCount());ItemStack offered=item.getItem().copyWithCount(allowed),left=c.inventory.insert(offered);int taken=allowed-left.getCount();
        if(taken==0){finish("failed","伙伴背包已满");return false;}
        item.getItem().shrink(taken);if(item.getItem().isEmpty())item.discard();done+=taken;delay=5;return true;
    }
    private boolean pickupAllowed(ItemEntity item){UUID reserved=((local.aipartner.mixin.CompanionItemAccess)item).aiPartnerPickupTarget();return reserved==null||reserved.equals(c.ownerId());}
    private final Set<UUID> fed=new HashSet<>(),skippedItems=new HashSet<>();
    private boolean feed() {
        var animals=c.level().getEntitiesOfClass(Animal.class,new AABB(origin).inflate(radius),a->a.isAlive()&&!fed.contains(a.getUUID())&&inRange(a.blockPosition())&&(entityUuid.isEmpty()||a.getUUID().toString().equals(entityUuid))&&(a.isBaby()||a.canFallInLove()));
        animals.sort(Comparator.comparingDouble(c::distanceToSqr));
        if(animals.isEmpty()){finish("completed","范围内没有需要喂食的目标动物");return false;}
        Animal a=animals.getFirst();if(!approach(a.position().add(0,.5,0),a.blockPosition())){if(stuck==0)fed.add(a.getUUID());return true;}
        int slot=find(a::isFood);if(slot<0){finish("failed","背包里没有目标动物的食物");return false;}
        actor.sync(a.blockPosition());int before=c.inventory.getItem(slot).getCount();actor.feed(a,slot);
        if(c.inventory.getItem(slot).getCount()<before)done++;fed.add(a.getUUID());delay=10;return true;
    }
    private void next(){if(target!=null)((ServerLevel)c.level()).destroyBlockProgress(c.getId(),target,-1);target=null;progress=0;}
    public void pause(){if(actor!=null)actor.close();progress=0;if(target!=null)((ServerLevel)c.level()).destroyBlockProgress(c.getId(),target,-1);}
    public void cancel(String why){if(isActive())finish("cancelled",why);}
    private void finish(String s,String why){next();if(actor!=null)actor.close();c.travel.stop();state=s;reason=why+(action.equals("farm")?"；收获"+harvested+"，种植"+planted+"，未补种"+unplanted:"");}
    public JsonObject status(){JsonObject j=new JsonObject();j.addProperty("active",isActive());j.addProperty("state",state);j.addProperty("action",action);j.addProperty("reason",reason);j.addProperty("completed",done);j.addProperty("requested",requested);j.addProperty("radius",radius);j.addProperty("elapsed_ticks",ticks);j.addProperty("max_ticks",MAX_TICKS);if(action.equals("farm")){j.addProperty("harvested",harvested);j.addProperty("planted",planted);j.addProperty("unplanted",unplanted);}if(target!=null){JsonObject p=new JsonObject();p.addProperty("x",target.getX());p.addProperty("y",target.getY());p.addProperty("z",target.getZ());j.add("target",p);}return j;}
}
