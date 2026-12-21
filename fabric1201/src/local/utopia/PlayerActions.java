package local.utopia;

import com.google.gson.*;
import java.util.*;
import java.util.function.Predicate;
import net.minecraft.block.*;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.passive.AnimalEntity;
import net.minecraft.item.*;
import net.minecraft.registry.Registries;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.*;
import net.minecraft.util.hit.*;
import net.minecraft.util.math.*;
import net.minecraft.world.RaycastContext;

final class PlayerActions {
    private final Partner p;
    private String action="", state="idle", reason="", filter="";
    private UUID caller, entity;
    private BlockPos origin, target;
    private JsonObject args=new JsonObject();
    private final ArrayDeque<BlockPos> queue=new ArrayDeque<>();
    private final Map<BlockPos,BlockState> planned=new HashMap<>();
    private net.minecraft.server.world.ServerWorld jobWorld;
    private int skipped,harvested,planted,unplanted;
    private final Set<UUID> fed=new HashSet<>();
    private int requested, completed, remaining, radius, until, hot=-1, borrowed=-1, previous=-1, holdUntil, nextCast;
    private boolean work;
    private BlockState miningState;
    private String pause="";
    private int pausedAt;
    PlayerActions(Partner partner){p=partner;}
    static String string(JsonObject a,String key,String def){return a.has(key)?a.get(key).getAsString():def;}
    static int integer(JsonObject a,String key,int def,int lo,int hi){
        if(!a.has(key))return def;double n=a.get(key).getAsDouble();
        if(!Double.isFinite(n)||n!=Math.rint(n)||n<lo||n>hi)throw new IllegalArgumentException("无效参数 "+key);return (int)n;
    }
    static BlockPos coords(JsonObject a){if(!a.has("x")||!a.has("y")||!a.has("z"))throw new IllegalArgumentException("请提供完整坐标。");
        return new BlockPos(integer(a,"x",0,-30000000,30000000),integer(a,"y",0,-2048,2048),integer(a,"z",0,-30000000,30000000));}
    static JsonObject stack(ItemStack s){var o=new JsonObject();o.addProperty("item",Registries.ITEM.getId(s.getItem()).toString());o.addProperty("count",s.getCount());o.addProperty("name",s.getName().getString());return o;}
    boolean active(){return state.equals("running")||state.equals("menu_open");}
    boolean stationaryFishing(){return active() && action.equals("fish");}
    boolean canPauseForGuard(){return !state.equals("menu_open");}
    void pauseForGuard(){pause("paused_guard");}
    void pauseForBag(){
        if(!active())return;
        // A single use can already have spent its item or opened a container. Never replay it.
        if(!work){
            p.bot.clearActiveItem();
            finish("cancelled","行囊已打开，结束单次交互。");
            return;
        }
        pause("paused_bag");
    }
    private void pause(String cause){
        if(!active())return;
        if(!pause.isEmpty()){pause=cause;return;}
        pause=cause;pausedAt=p.server.getTicks();
        p.bot.clearActiveItem();if(p.bot.fishHook!=null)p.bot.fishHook.discard();
        releaseHand();holdUntil=nextCast=0;miningState=null;p.idleMovement();p.walking.reset();
    }
    private void resume(){
        if(pause.isEmpty())return;
        until+=p.server.getTicks()-pausedAt;pause="";
    }
    JsonObject status(boolean job){var o=new JsonObject();o.addProperty("active",active()&&work==job);
        if(work!=job){o.addProperty("state","idle");return o;}o.addProperty("state",pause.isEmpty()?state:pause);o.addProperty("action",action);
        o.addProperty("skipped",skipped);
        if(action.equals("farm")){
            o.addProperty("harvested",harvested);o.addProperty("planted",planted);o.addProperty("unplanted",unplanted);
        }
        o.addProperty("completed",completed);o.addProperty("requested",requested);o.addProperty("catches",completed);o.addProperty("reason",reason);return o;}
    void cancel(){if(active())finish("cancelled","已中断。");}
    private void finish(String status,String message){
        boolean closing=state.equals("menu_open");state=status;reason=message;
        if(action.equals("farm"))reason+=" 收获 "+harvested+"，种植 "+planted+"，未补种 "+unplanted+"。";
        if(skipped>0)reason+=" 跳过 "+skipped+" 个已变化、不可达或不可操作的目标。";
        if(p.bot!=null){
            if(closing && p.bot.currentScreenHandler!=p.bot.playerScreenHandler)p.bot.closeHandledScreen();
            if(p.bot.isUsingItem())p.bot.stopUsingItem();
            if(action.equals("fish")&&p.bot.fishHook!=null)p.bot.fishHook.discard();
            releaseHand();p.pack().stopAll();p.idleMovement();p.walking.reset();
        }
        queue.clear();planned.clear();jobWorld=null;fed.clear();holdUntil=0;miningState=null;nextCast=0;pause="";
    }
    private void releaseHand(){
        var inv=p.bot.getInventory();
        if(borrowed>=0){ItemStack tmp=inv.getStack(hot);inv.setStack(hot,p.stack(borrowed));p.put(borrowed,tmp);}
        if(previous>=0)inv.selectedSlot=previous;previous=hot=borrowed=-1;inv.markDirty();
    }
    private int find(Predicate<ItemStack> check){
        for(int i=0;i<BagStorage.END;i++)if((i<36 || i>=BagStorage.FIRST) && check.test(p.stack(i)))return i;
        return -1;
    }
    private void hand(int slot){
        if(slot<0)slot=find(ItemStack::isEmpty);
        if(slot<0)throw new IllegalArgumentException("行囊已满，无法腾出空手。");
        var inv=p.bot.getInventory();previous=inv.selectedSlot;hot=slot<9?slot:previous;
        if(slot>=9){borrowed=slot;ItemStack original=inv.getStack(hot);inv.setStack(hot,p.stack(slot));p.put(slot,original);}
        inv.selectedSlot=hot;inv.markDirty();
    }
    void invalidate(net.minecraft.server.world.ServerWorld world,BlockPos at){
        if(world==jobWorld && !planned.isEmpty())planned.remove(at);
    }
    private boolean plantOnly(){return filter.equals("plant")||filter.startsWith("plant:");}
    private boolean candidate(BlockPos pos,BlockState s){
        var w=jobWorld;
        return switch(action){
            case "chop" -> s.isIn(BlockTags.LOGS) && !s.hasBlockEntity() && s.getHardness(w,pos)>=0;
            case "mine" -> !s.isAir() && !(s.getBlock() instanceof FluidBlock) && s.getHardness(w,pos)>=0
                && (!s.hasBlockEntity() || filter.equals("single") || filter.equals("any"));
            case "farm" -> plantOnly() ? s.isOf(Blocks.FARMLAND) && w.getBlockState(pos.up()).isAir()
                : s.getBlock() instanceof CropBlock crop && crop.isMature(s);
            default -> false;
        };
    }
    private boolean plan(BlockPos at,Block required){
        if(!at.isWithinDistance(origin,radius+.01)||!jobWorld.isChunkLoaded(at))return false;
        var state=jobWorld.getBlockState(at);
        if(required!=null && !state.isOf(required) || !candidate(at,state))return false;
        var pos=at.toImmutable();
        planned.put(pos,state);queue.add(pos);return true;
    }
    private void planBlocks(){
        if(filter.equals("single")){plan(origin,null);return;}
        if(action.equals("mine") && !filter.equals("any")){
            var required=jobWorld.getBlockState(origin).getBlock();
            var seen=new HashSet<BlockPos>();
            var frontier=new ArrayDeque<BlockPos>();frontier.add(origin);
            while(!frontier.isEmpty() && queue.size()<256){
                var at=frontier.remove();
                if(!seen.add(at)||!plan(at,required))continue;
                for(var side:Direction.values())frontier.add(at.offset(side));
            }
            return;
        }
        for(var at:BlockPos.iterateOutwards(origin,radius,radius,radius))plan(at,null);
    }
    private boolean stillPlanned(){
        var original=planned.get(target);
        if(original==null || !jobWorld.isChunkLoaded(target))return false;
        var current=jobWorld.getBlockState(target);
        return current.isOf(original.getBlock()) && candidate(target,current) && jobWorld.canPlayerModifyAt(p.bot,target);
    }
    private void skipTarget(){
        planned.remove(queue.remove());skipped++;releaseHand();miningState=null;nextCast=0;
    }
    JsonObject start(ServerPlayerEntity player,JsonObject a,boolean job){
        p.requireBot();String op=string(a,"action","");if(op.equals("cancel")){cancel();return status(job);}
        p.requireAvailable();
        boolean boatFishing=op.equals("fish") && p.bot.getVehicle() instanceof net.minecraft.entity.vehicle.BoatEntity;
        if(p.bot.hasVehicle()&&!boatFishing||p.bot.getWorld()!=player.getWorld())throw new IllegalArgumentException("请放下伙伴，并留在同一维度。");
        if(!(job?Set.of("mine","chop","farm","collect","feed","fish","fill_water","fill_lava"):Set.of("block","place","entity","air")).contains(op))throw new IllegalArgumentException("未知操作。");
        UUID targetEntity=a.has("entity_uuid")?UUID.fromString(a.get("entity_uuid").getAsString()):null;
        if(op.equals("entity")&&targetEntity==null)throw new IllegalArgumentException("请指定实体。");
        var pos=(!a.has("x")&&Set.of("collect","feed","entity","air").contains(op))?p.bot.getBlockPos():coords(a);
        if(!p.bot.getWorld().isChunkLoaded(pos)||!pos.isWithinDistance(p.bot.getBlockPos(),32))throw new IllegalArgumentException("请选择伙伴附近已加载的目标。");
        int count=integer(a,"count",1,1,64), range=integer(a,"radius",6,1,16), slot=integer(a,"slot",-1,-1,BagStorage.END-1);
        if(!job && slot>=36 && slot<BagStorage.FIRST)throw new IllegalArgumentException("请选择背包物品格。");
        integer(a,"hold_ticks",40,1,1200);
        for(String axis:List.of("hit_x","hit_y","hit_z","yaw","pitch"))if(a.has(axis)) {
            double n=a.get(axis).getAsDouble();
            if(!Double.isFinite(n) || axis.startsWith("hit_") && (n<0||n>1) || axis.equals("pitch") && Math.abs(n)>90)
                throw new IllegalArgumentException("无效参数 "+axis);
        }
        if(!job && Direction.byName(string(a,"face","up"))==null)throw new IllegalArgumentException("未知方块面。");
        cancel();p.endCombat();p.places.cancel();p.destination=null;p.walking.reset();p.idleMovement();
        if(!op.equals("fish"))p.sitting=false;
        args=a.deepCopy();action=op;work=job;caller=player.getUuid();
        jobWorld=p.bot.getServerWorld();skipped=harvested=planted=unplanted=0;
        origin=pos;target=pos;entity=targetEntity;completed=0;requested=count;remaining=requested;
        radius=range;filter=string(a,"filter","");state="running";reason="";until=p.server.getTicks()+(op.equals("fish")?7200*requested:1200);holdUntil=nextCast=0;miningState=null;
        try {
            if(job&&Set.of("chop","mine","farm").contains(op)){
                planBlocks();
            }else if(!job){
                hand(slot);
            }
        }catch(RuntimeException ex){finish("failed",ex.getMessage());throw ex;}
        return status(job);
    }
    private boolean approach(Vec3d point,double range){
        if(p.bot.getEyePos().squaredDistanceTo(point)<range*range){p.idleMovement();return true;}
        if(p.sitting || p.bot.hasVehicle())throw new IllegalArgumentException("坐着够不到目标，请选择近处的水面或先站起。");
        if(!p.walking.step(p,point))throw new IllegalArgumentException("无法接近目标。");return false;
    }
    private void count(){
        completed++;remaining--;releaseHand();miningState=null;
        if(remaining<=0)finish("completed","已完成。");
    }
    private void itemAction(){
        if(hot<0)hand(integer(args,"slot",-1,-1,BagStorage.END-1));
        var bot=p.bot;var w=bot.getServerWorld();Entity e=entity==null?null:w.getEntity(entity);
        Direction face=Direction.byName(string(args,"face","up"));if(face==null)throw new IllegalArgumentException("未知方块面。");
        Vec3d hit=Vec3d.of(target).add(args.has("hit_x")?args.get("hit_x").getAsDouble():.5,args.has("hit_y")?args.get("hit_y").getAsDouble():.5,args.has("hit_z")?args.get("hit_z").getAsDouble():.5);
        hit=switch(face.getAxis()){case X->new Vec3d(target.getX()+(face==Direction.EAST?1:0),hit.y,hit.z);case Y->new Vec3d(hit.x,target.getY()+(face==Direction.UP?1:0),hit.z);case Z->new Vec3d(hit.x,hit.y,target.getZ()+(face==Direction.SOUTH?1:0));};
        if(action.equals("entity")&&(e==null||!e.isAlive()))throw new IllegalArgumentException("实体已经离开。");
        Vec3d point=e==null?hit:e.getBoundingBox().getCenter();
        if(!action.equals("air")){
            if(!approach(point,4.5))return;
            if(e!=null?!bot.canSee(e):!Places.visible(bot,target))throw new IllegalArgumentException("目标被遮挡。");
            p.pack().lookAt(point);
        }
        if(args.has("yaw")&&args.has("pitch"))p.pack().look(args.get("yaw").getAsFloat(),args.get("pitch").getAsFloat());
        p.pack().setSneaking(string(args,"sneak","off").equals("on"));
        ActionResult r;
        if(action.equals("air"))r=bot.interactionManager.interactItem(bot,w,bot.getMainHandStack(),Hand.MAIN_HAND);
        else if(action.equals("entity"))r=bot.interact(e,Hand.MAIN_HAND);
        else {
            if(!w.canPlayerModifyAt(bot,target))throw new IllegalArgumentException("伙伴没有该位置的权限。");
            r=bot.interactionManager.interactBlock(bot,w,bot.getMainHandStack(),Hand.MAIN_HAND,new BlockHitResult(hit,face,target,false));
        }
        if(!r.isAccepted())throw new IllegalArgumentException("物品或目标未接受这次交互。");
        bot.swingHand(Hand.MAIN_HAND,true);
        if(bot.currentScreenHandler!=bot.playerScreenHandler){state="menu_open";until=p.server.getTicks()+2400;return;}
        if(bot.isUsingItem()){holdUntil=p.server.getTicks()+integer(args,"hold_ticks",40,1,1200);return;}
        completed=1;finish("completed","已交互。");
    }
    private void job(){
        var b=p.bot;var w=b.getServerWorld();int now=p.server.getTicks();
        if(action.equals("fish")){
            if(now<nextCast)return;
            if(hot<0){int slot=find(s->s.isOf(Items.FISHING_ROD));if(slot<0)throw new IllegalArgumentException("需要鱼竿。");hand(slot);}
            if(b.fishHook!=null){
                if(b.fishHook.getHookedEntity()==null&&!((local.utopia.mixin.FishingAccess)b.fishHook).partnerFishBiting())return;
                b.interactionManager.interactItem(b,w,b.getMainHandStack(),Hand.MAIN_HAND);count();nextCast=now+25;return;
            }
            if(!w.getFluidState(target).isIn(net.minecraft.registry.tag.FluidTags.WATER))throw new IllegalArgumentException("目标需要是水面。");
            if(!approach(Vec3d.ofCenter(target),12))return;p.pack().lookAt(Vec3d.ofCenter(target));b.interactionManager.interactItem(b,w,b.getMainHandStack(),Hand.MAIN_HAND);nextCast=now+20;return;
        }
        if(now%3!=0)return;
        if(action.equals("collect")||action.equals("feed")){
            boolean collect=action.equals("collect");Entity e=entity==null?null:w.getEntity(entity);
            if(entity==null){var area=new Box(origin).expand(radius);
                e=collect?w.getEntitiesByClass(ItemEntity.class,area,i->i.isAlive()&&!i.cannotPickup()&&(filter.isEmpty()||Registries.ITEM.getId(i.getStack().getItem()).toString().equals(filter))).stream().min(Comparator.comparingDouble(b::squaredDistanceTo)).orElse(null):
                    w.getEntitiesByClass(AnimalEntity.class,area,a->a.isAlive()&&!fed.contains(a.getUuid())).stream().min(Comparator.comparingDouble(b::squaredDistanceTo)).orElse(null);}
            if(e==null || !collect && fed.contains(e.getUuid())){finish(completed>0?"completed":"failed","附近没有更多目标。");return;}
            if(!approach(e.getPos().add(0,.5,0),collect?2.1:3.5))return;
            if(collect && e instanceof ItemEntity i){int n=i.getStack().getCount();i.onPlayerCollision(b);int taken=i.isRemoved()?n:n-i.getStack().getCount();if(taken<=0)throw new IllegalArgumentException("背包已满或掉落物暂不可拾取。");completed+=taken;if(completed>=requested)finish("completed","已拾取。");}
            else if(e instanceof AnimalEntity a){int slot=find(a::isBreedingItem);fed.add(a.getUuid());if(slot>=0){hand(slot);if(b.interact(a,Hand.MAIN_HAND).isAccepted())count();else releaseHand();}}
            return;
        }
        if(action.startsWith("fill_")){
            if(!approach(Vec3d.ofCenter(target),4.5))return;int slot=find(s->s.isOf(Items.BUCKET));if(slot<0)throw new IllegalArgumentException("需要空桶。");
            var fluid=w.getFluidState(target);if(!fluid.isStill()||!fluid.isIn(action.equals("fill_water")?net.minecraft.registry.tag.FluidTags.WATER:net.minecraft.registry.tag.FluidTags.LAVA))throw new IllegalArgumentException("目标不是所需液源。");
            if(!Places.visible(b,target))throw new IllegalArgumentException("液源被遮挡。");
            Item filled=action.equals("fill_water")?Items.WATER_BUCKET:Items.LAVA_BUCKET;
            int before=b.getInventory().count(filled)+p.extra().count(filled);
            hand(slot);p.pack().lookAt(Vec3d.ofCenter(target));
            if(!b.interactionManager.interactItem(b,w,b.getMainHandStack(),Hand.MAIN_HAND).isAccepted())throw new IllegalArgumentException("取液失败。");
            if(b.getInventory().count(filled)+p.extra().count(filled)<=before)throw new IllegalArgumentException("没有收集到指定液体。");
            count();return;
        }
        if(queue.isEmpty()){finish(completed>0?"completed":"failed",completed>0?"没有更多可操作目标。":"未找到可操作目标。");return;}
        target=queue.peek();
        if(!stillPlanned()){skipTarget();return;}
        var stateNow=w.getBlockState(target);
        if(miningState!=null && miningState!=stateNow){releaseHand();miningState=null;nextCast=0;}
        if(!approach(Vec3d.ofCenter(target),4.4))return;
        if(!Places.visible(b,target)){skipTarget();return;}
        p.pack().lookAt(Vec3d.ofCenter(target));
        if(action.equals("farm")){
            var soil=plantOnly()?target:target.down();var crop=stateNow.getBlock();
            if(!plantOnly()){
                if(!stillPlanned() || !b.interactionManager.tryBreakBlock(target)){skipTarget();return;}
                harvested++;
            }
            boolean placed=false;
            if(!filter.equals("harvest") && w.getBlockState(soil.up()).isAir()
                && w.canPlayerModifyAt(b,soil) && w.canPlayerModifyAt(b,soil.up())){
                String seed=filter.startsWith("plant:")?filter.substring(6):filter;
                int slot=find(s->s.getItem() instanceof BlockItem bi && bi.getBlock() instanceof CropBlock &&
                    (seed.isEmpty()||seed.equals("plant")?!(crop instanceof CropBlock)||bi.getBlock()==crop:Registries.ITEM.getId(s.getItem()).toString().equals(seed)));
                if(slot>=0){
                    hand(slot);
                    var expected=((BlockItem)b.getMainHandStack().getItem()).getBlock();
                    b.interactionManager.interactBlock(b,w,b.getMainHandStack(),Hand.MAIN_HAND,new BlockHitResult(Vec3d.ofBottomCenter(soil.up()),Direction.UP,soil,false));
                    placed=w.getBlockState(soil.up()).isOf(expected);
                    if(placed)planted++;
                }
            }
            if(!placed && !filter.equals("harvest")){
                unplanted++;
                if(plantOnly()){finish("failed","播种失败，请检查种子和耕地。");return;}
            }
            planned.remove(queue.remove());count();return;
        }
        if(hot<0){int best=b.getInventory().selectedSlot;float speed=0;
            for(int i=0;i<BagStorage.END;i++){
                if(i>=36 && i<BagStorage.FIRST)continue;
                float v=p.stack(i).getMiningSpeedMultiplier(stateNow);if(v>speed){speed=v;best=i;}
            }
            hand(best);float delta=stateNow.calcBlockBreakingDelta(b,w,target);if(delta<=0){skipTarget();return;}miningState=stateNow;nextCast=now+(int)Math.ceil(1/delta);}
        if(now<nextCast)return;
        if(!stillPlanned() || !b.interactionManager.tryBreakBlock(target)){skipTarget();return;}
        planned.remove(queue.remove());count();
    }
    boolean tick(){
        if(!active())return false;
        resume();
        try{
            var callerPlayer=p.server.getPlayerManager().getPlayer(caller);
            if(callerPlayer==null||callerPlayer.getWorld()!=jobWorld||p.bot.getWorld()!=jobWorld||p.server.getTicks()>until)throw new IllegalArgumentException("任务超时、维度改变或请求者离开。");
            if(state.equals("menu_open")){if(p.bot.currentScreenHandler==p.bot.playerScreenHandler||!p.bot.currentScreenHandler.canUse(p.bot))finish("completed","菜单已关闭。");return true;}
            if(holdUntil>0){if(!p.bot.isUsingItem()||p.server.getTicks()>=holdUntil){p.bot.stopUsingItem();completed=1;finish("completed","使用结束。");}}
            else if(work)job();else itemAction();
        }catch(RuntimeException e){finish("failed",e.getMessage()==null?"交互失败。":e.getMessage());}
        return true;
    }
    JsonObject menu(JsonObject a){
        p.requireBot();var h=p.bot.currentScreenHandler;if(!state.equals("menu_open")||h==p.bot.playerScreenHandler)throw new IllegalArgumentException("没有打开的容器。");
        String op=string(a,"action","inspect");if(!op.equals("inspect")&&integer(a,"menu_id",-1,0,Integer.MAX_VALUE)!=h.syncId)throw new IllegalArgumentException("菜单已变更。");
        switch(op){
            case "close" -> finish("completed","已关闭菜单。");
            case "click" -> {int slot=integer(a,"slot",-1,-999,h.slots.size()-1);if(slot<0 && slot!=-999)throw new IllegalArgumentException("无效槽位。");h.onSlotClick(slot,integer(a,"button",0,0,8),SlotActionType.valueOf(string(a,"click","pickup").toUpperCase(Locale.ROOT)),p.bot);}
            case "button" -> h.onButtonClick(p.bot,integer(a,"button",0,0,1024));
            case "trade" -> {if(!(h instanceof net.minecraft.screen.MerchantScreenHandler shop))throw new IllegalArgumentException("不是交易菜单。");int n=integer(a,"button",0,0,shop.getRecipes().size()-1);shop.setRecipeIndex(n);shop.switchTo(n);}
            case "rename" -> {if(!(h instanceof net.minecraft.screen.AnvilScreenHandler anvil))throw new IllegalArgumentException("不是铁砧。");anvil.setNewItemName(string(a,"text",""));}
            case "inspect" -> {}
            default -> throw new IllegalArgumentException("未知菜单动作。");
        }
        h.sendContentUpdates();until=p.server.getTicks()+2400;var o=new JsonObject();o.addProperty("menu_id",h.syncId);o.addProperty("open",state.equals("menu_open"));var entries=new JsonArray();
        for(var s:h.slots){var v=stack(s.getStack());v.addProperty("slot",s.id);if(s.inventory==p.bot.getInventory())v.addProperty("companion_slot",s.getIndex());entries.add(v);}
        o.add("slots",entries);o.add("cursor",stack(h.getCursorStack()));return o;
    }
}
