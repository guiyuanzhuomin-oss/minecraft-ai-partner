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
    private final Set<UUID> fed=new HashSet<>();
    private int requested, completed, remaining, radius, until, hot=-1, borrowed=-1, previous=-1, holdUntil, nextCast;
    private boolean work;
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
    JsonObject status(boolean job){var o=new JsonObject();o.addProperty("active",active()&&work==job);
        if(work!=job){o.addProperty("state","idle");return o;}o.addProperty("state",state);o.addProperty("action",action);
        o.addProperty("completed",completed);o.addProperty("requested",requested);o.addProperty("catches",completed);o.addProperty("reason",reason);return o;}
    void cancel(){if(active())finish("cancelled","已中断。");}
    private void finish(String status,String message){
        boolean closing=state.equals("menu_open");state=status;reason=message;
        if(p.bot!=null){
            if(closing && p.bot.currentScreenHandler!=p.bot.playerScreenHandler)p.bot.closeHandledScreen();
            if(p.bot.isUsingItem())p.bot.stopUsingItem();
            if(action.equals("fish")&&p.bot.fishHook!=null)p.bot.fishHook.discard();
            releaseHand();p.pack().stopAll();p.walking.reset();
        }
        queue.clear();fed.clear();holdUntil=0;
    }
    private void releaseHand(){
        var inv=p.bot.getInventory();
        if(borrowed>=0){ItemStack tmp=inv.getStack(hot);inv.setStack(hot,inv.getStack(borrowed));inv.setStack(borrowed,tmp);}
        if(previous>=0)inv.selectedSlot=previous;previous=hot=borrowed=-1;inv.markDirty();
    }
    private int find(Predicate<ItemStack> check){
        var inv=p.bot.getInventory();for(int i=0;i<36;i++)if(check.test(inv.getStack(i)))return i;return -1;
    }
    private void hand(int slot){
        if(slot<0)slot=find(ItemStack::isEmpty);
        if(slot<0)throw new IllegalArgumentException("行囊已满，无法腾出空手。");
        var inv=p.bot.getInventory();previous=inv.selectedSlot;hot=slot<9?slot:previous;
        if(slot>=9){borrowed=slot;ItemStack original=inv.getStack(hot);inv.setStack(hot,inv.getStack(slot));inv.setStack(slot,original);}
        inv.selectedSlot=hot;inv.markDirty();
    }
    private boolean candidate(BlockPos pos){
        var s=p.bot.getWorld().getBlockState(pos);
        return switch(action){
            case "chop" -> s.isIn(BlockTags.LOGS);
            case "mine" -> !s.isAir()&&s.getHardness(p.bot.getWorld(),pos)>=0&&(filter.equals("any")||filter.equals("single")&&pos.equals(origin)||s.getBlock()==p.bot.getWorld().getBlockState(origin).getBlock());
            case "farm" -> s.getBlock() instanceof CropBlock crop && crop.isMature(s) || s.isOf(Blocks.FARMLAND)&&p.bot.getWorld().getBlockState(pos.up()).isAir()&&!filter.equals("harvest");
            default -> false;
        };
    }
    JsonObject start(ServerPlayerEntity player,JsonObject a,boolean job){
        p.requireBot();String op=string(a,"action","");if(op.equals("cancel")){cancel();return status(job);}
        if(p.bot.hasVehicle()||p.bot.getWorld()!=player.getWorld())throw new IllegalArgumentException("请放下伙伴，并留在同一维度。");
        if(!(job?Set.of("mine","chop","farm","collect","feed","fish","fill_water","fill_lava"):Set.of("block","place","entity","air")).contains(op))throw new IllegalArgumentException("未知操作。");
        UUID targetEntity=a.has("entity_uuid")?UUID.fromString(a.get("entity_uuid").getAsString()):null;
        if(op.equals("entity")&&targetEntity==null)throw new IllegalArgumentException("请指定实体。");
        var pos=(!a.has("x")&&Set.of("collect","feed","entity","air").contains(op))?p.bot.getBlockPos():coords(a);
        if(!p.bot.getWorld().isChunkLoaded(pos)||!pos.isWithinDistance(p.bot.getBlockPos(),32))throw new IllegalArgumentException("请选择伙伴附近已加载的目标。");
        cancel();p.endCombat();p.places.cancel();p.destination=null;args=a.deepCopy();action=op;work=job;caller=player.getUuid();
        origin=pos;target=pos;entity=targetEntity;completed=0;requested=integer(a,"count",1,1,64);remaining=requested;
        radius=integer(a,"radius",6,1,16);filter=string(a,"filter","");state="running";reason="";until=p.server.getTicks()+(op.equals("fish")?7200*requested:1200);holdUntil=nextCast=0;
        try {
            if(job&&Set.of("chop","mine","farm").contains(op)){
                if(filter.equals("single")){if(candidate(pos))queue.add(pos);}
                else for(BlockPos at:BlockPos.iterateOutwards(pos,radius,radius,radius))
                    if(at.isWithinDistance(pos,radius+.01)&&p.bot.getWorld().isChunkLoaded(at)&&candidate(at))queue.add(at.toImmutable());
            }else if(!job)hand(integer(a,"slot",-1,-1,35));
        }catch(RuntimeException ex){finish("failed",ex.getMessage());throw ex;}
        return status(job);
    }
    private boolean approach(Vec3d point,double range){
        if(p.bot.getEyePos().squaredDistanceTo(point)<range*range){p.pack().stopMovement();return true;}
        if(!p.walking.step(p,point))throw new IllegalArgumentException("无法接近目标。");return false;
    }
    private void count(){
        completed++;remaining--;releaseHand();
        if(remaining<=0)finish("completed","已完成。");
    }
    private void itemAction(){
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
            if(e==null){finish(completed>0?"completed":"failed","附近没有更多目标。");return;}
            if(!approach(e.getPos().add(0,.5,0),collect?2.1:3.5))return;
            if(collect && e instanceof ItemEntity i){int n=i.getStack().getCount();i.onPlayerCollision(b);int taken=i.isRemoved()?n:n-i.getStack().getCount();if(taken<=0)throw new IllegalArgumentException("背包已满或掉落物暂不可拾取。");completed+=taken;if(completed>=requested)finish("completed","已拾取。");}
            else if(e instanceof AnimalEntity a){int slot=find(a::isBreedingItem);fed.add(a.getUuid());if(slot>=0){hand(slot);if(b.interact(a,Hand.MAIN_HAND).isAccepted())count();else releaseHand();}}
            return;
        }
        if(action.startsWith("fill_")){
            if(!approach(Vec3d.ofCenter(target),4.5))return;int slot=find(s->s.isOf(Items.BUCKET));if(slot<0)throw new IllegalArgumentException("需要空桶。");
            var fluid=w.getFluidState(target);if(!fluid.isStill()||!fluid.isIn(action.equals("fill_water")?net.minecraft.registry.tag.FluidTags.WATER:net.minecraft.registry.tag.FluidTags.LAVA))throw new IllegalArgumentException("目标不是所需液源。");
            hand(slot);p.pack().lookAt(Vec3d.ofCenter(target));
            if(!b.interactionManager.interactItem(b,w,b.getMainHandStack(),Hand.MAIN_HAND).isAccepted())throw new IllegalArgumentException("取液失败。");
            count();return;
        }
        if(queue.isEmpty()){finish(completed>0?"completed":"failed","范围内的目标已处理。");return;}
        target=queue.peek();var stateNow=w.getBlockState(target);
        if(stateNow.isAir()){queue.remove();return;}
        if(!approach(Vec3d.ofCenter(target),4.4))return;
        if(!Places.visible(b,target)||!w.canPlayerModifyAt(b,target)){queue.remove();return;}
        p.pack().lookAt(Vec3d.ofCenter(target));
        if(action.equals("farm")){
            var soil=stateNow.getBlock() instanceof CropBlock?target.down():target;var crop=stateNow.getBlock();
            boolean harvested=crop instanceof CropBlock grown && grown.isMature(stateNow) && b.interactionManager.tryBreakBlock(target);
            boolean planted=false;
            if(!filter.equals("harvest")&&w.getBlockState(soil.up()).isAir()){
                String seed=filter.replace("plant:","");
                int slot=find(s->s.getItem() instanceof BlockItem bi && bi.getBlock() instanceof CropBlock &&
                    (seed.isEmpty()||seed.equals("plant")?!(crop instanceof CropBlock)||bi.getBlock()==crop:Registries.ITEM.getId(s.getItem()).toString().equals(seed)));
                if(slot>=0){hand(slot);planted=b.interactionManager.interactBlock(b,w,b.getMainHandStack(),Hand.MAIN_HAND,new BlockHitResult(Vec3d.ofBottomCenter(soil.up()),Direction.UP,soil,false)).isAccepted();}
            }
            queue.remove();if(harvested||planted)count();return;
        }
        if(hot<0){int best=b.getInventory().selectedSlot;float speed=0;
            for(int i=0;i<36;i++){float v=b.getInventory().getStack(i).getMiningSpeedMultiplier(stateNow);if(v>speed){speed=v;best=i;}}
            hand(best);float delta=stateNow.calcBlockBreakingDelta(b,w,target);if(delta<=0){queue.remove();releaseHand();return;}nextCast=now+(int)Math.ceil(1/delta);}
        if(now<nextCast)return;
        queue.remove();if(b.interactionManager.tryBreakBlock(target))count();else releaseHand();
    }
    boolean tick(){
        if(!active())return false;
        try{
            var callerPlayer=p.server.getPlayerManager().getPlayer(caller);
            if(callerPlayer==null||callerPlayer.getWorld()!=p.bot.getWorld()||p.server.getTicks()>until)throw new IllegalArgumentException("任务超时或请求者离开。");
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
