package local.aipartner;

import com.google.gson.*;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.inventory.*;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.*;

/** One finite right-click/held-use operation, executed locally while the model is idle. */
public final class CompanionInteraction {
    private final CompanionEntity c;
    private CompanionUseActor actor;
    private String action="",state="idle",reason="";
    private BlockPos block;
    private Direction face;
    private Vec3 hit;
    private UUID entityId;
    private int slot,ticks,holdTicks,usedTicks,menuIdle;
    private float yaw,pitch;
    private boolean aimFixed,sneaking,moving;
    public CompanionInteraction(CompanionEntity c) {this.c=c;}
    public boolean isActive() {return Set.of("approaching","using","menu_open").contains(state);}
    public boolean needsMovement() {return isActive()&&moving;}
    public void cooldownTick() {if(actor!=null)actor.getCooldowns().tick();}
    private CompanionUseActor actor() {if(actor==null)actor=new CompanionUseActor(c);return actor;}

    public JsonObject start(ServerPlayer owner,JsonObject args) {
        if(owner.level()!=c.level()||c.isCarried())throw new IllegalArgumentException("请先放下同一维度的伙伴");
        if(owner.containerMenu instanceof CompanionMenu)throw new IllegalArgumentException("请先关闭伙伴行囊，再安排交互");
        String requested=text(args,"action","block");
        if(!Set.of("place","block","entity","air").contains(requested))throw new IllegalArgumentException("action须为place/block/entity/air");
        int chosen=integer(args,"slot",-1,-1,35);
        if((requested.equals("place")||requested.equals("air"))&&chosen<0)throw new IllegalArgumentException("放置或使用物品须指定伙伴背包槽位");
        if(chosen>=0&&c.inventory.getItem(chosen).isEmpty())throw new IllegalArgumentException("该伙伴背包槽位为空");
        if(chosen>=0&&c.inventory.getItem(chosen).is(Items.FISHING_ROD))throw new IllegalArgumentException("鱼竿请使用companion_task的fish（支持坐钓）");
        int hold=integer(args,"hold_ticks",40,1,1200);
        boolean fixed=args.has("yaw")||args.has("pitch");
        if(fixed&&!(args.has("yaw")&&args.has("pitch")))throw new IllegalArgumentException("yaw/pitch须同时提供");
        float y=(float)number(args,"yaw",c.getYRot(),-360,360),p=(float)number(args,"pitch",c.getXRot(),-90,90);
        String sneak=text(args,"sneak","off");if(!Set.of("on","off").contains(sneak))throw new IllegalArgumentException("sneak须为on/off");
        BlockPos target=null;Direction side=null;Vec3 point=null;UUID id=null;
        if(requested.equals("place")||requested.equals("block")) {
            for(String key:List.of("x","y","z"))if(!args.has(key))throw new IllegalArgumentException("方块交互须提供完整坐标");
            target=new BlockPos(integer(args,"x",0,-29999984,29999984),integer(args,"y",0,-2048,2048),integer(args,"z",0,-29999984,29999984));
            try{side=Direction.valueOf(text(args,"face","up").toUpperCase(Locale.ROOT));}catch(Exception e){throw new IllegalArgumentException("无效方块面");}
            double hx=number(args,"hit_x",.5,0,1),hy=number(args,"hit_y",.5,0,1),hz=number(args,"hit_z",.5,0,1);
            point=Vec3.atLowerCornerOf(target).add(side.getAxis()==Direction.Axis.X?(side==Direction.EAST?1:0):hx,
                side.getAxis()==Direction.Axis.Y?(side==Direction.UP?1:0):hy,side.getAxis()==Direction.Axis.Z?(side==Direction.SOUTH?1:0):hz);
            if(!loaded(target)||c.distanceToSqr(point)>32*32)throw new IllegalArgumentException("目标须在伙伴32格内已加载区域");
        } else if(requested.equals("entity")) {
            try{id=UUID.fromString(text(args,"entity_uuid",""));}catch(Exception e){throw new IllegalArgumentException("需要观察到的实体UUID");}
            Entity entity=((ServerLevel)c.level()).getEntity(id);
            if(entity==null||!entity.isAlive()||entity==c||c.distanceToSqr(entity)>32*32)throw new IllegalArgumentException("目标实体不存在或超出32格");
        }
        c.cancelActivities("收到新的物品交互");c.requestedBy(owner);c.combat.stop();c.setResting(false);c.travel.stop();
        action=requested;slot=chosen;holdTicks=hold;aimFixed=fixed;yaw=y;pitch=p;sneaking=sneak.equals("on");
        block=target;face=side;hit=point;entityId=id;ticks=usedTicks=menuIdle=0;moving=false;
        actor().select(slot);actor.clearFeedback();state="approaching";reason="正在靠近并使用背包物品";
        return status();
    }
    private boolean loaded(BlockPos p){return c.level().hasChunkAt(p)&&c.level().isInsideBuildHeight(p);}
    private Entity entity(){return entityId==null?null:((ServerLevel)c.level()).getEntity(entityId);}
    private Vec3 point(Entity e){return e==null?hit:e.getBoundingBox().getCenter();}
    private boolean visible(Vec3 eye,Vec3 point) {
        Vec3 end=block==null?point:point.subtract(Vec3.atLowerCornerOf(face.getUnitVec3i()).scale(.001));
        var trace=c.level().clip(new ClipContext(eye,end,ClipContext.Block.OUTLINE,ClipContext.Fluid.SOURCE_ONLY,c));
        return trace.getType()==HitResult.Type.MISS||block!=null&&trace.getBlockPos().equals(block)&&trace.getDirection()==face;
    }
    private boolean reachable(Vec3 eye,Vec3 point){return eye.distanceToSqr(point)<(block==null?3.0*3.0:4.5*4.5)&&visible(eye,point);}
    private void approach(Vec3 point) {
        moving=true;
        if(ticks%20!=1)return;
        // Choose a reachable stance, including the requested face, instead of walking into the target block.
        Vec3 best=null;double distance=Double.MAX_VALUE;
        BlockPos origin=BlockPos.containing(point);
        for(BlockPos pos:BlockPos.betweenClosed(origin.offset(-4,-2,-4),origin.offset(4,2,4))) {
            if(!loaded(pos)||!c.level().getBlockState(pos.below()).isCollisionShapeFullBlock(c.level(),pos.below()))continue;
            Vec3 feet=Vec3.atBottomCenterOf(pos),eye=feet.add(0,c.getEyeHeight(),0);
            if(!reachable(eye,point)||!c.level().noCollision(c,c.getBoundingBox().move(feet.subtract(c.position()))))continue;
            double d=c.distanceToSqr(feet);if(d<distance){best=feet;distance=d;}
        }
        if(best!=null)c.travel.moveTo(best,1.0);
    }
    private void orient(Vec3 point) {
        if(!aimFixed&&point!=null) {
            Vec3 d=point.subtract(c.getEyePosition());yaw=(float)(Math.toDegrees(Math.atan2(d.z,d.x))-90);pitch=(float)-Math.toDegrees(Math.atan2(d.y,d.horizontalDistance()));
        }
        c.setYRot(yaw);c.setYHeadRot(yaw);c.setXRot(pitch);actor.sync(yaw,pitch,sneaking);
    }
    public boolean tick(ServerPlayer owner) {
        if(!isActive())return false;
        if(owner==null||owner.level()!=c.level()||!c.isAlive()||c.isCarried()){cancel("伙伴暂时无法交互");return false;}
        try {
            if(state.equals("menu_open")) {
                actor.sync(yaw,pitch,sneaking);
                boolean valid=actor.withInventory(()->actor.hasMenu()&&actor.containerMenu.stillValid(actor));
                if(!valid||++menuIdle>2400){finish("completed",valid?"菜单闲置两分钟，已关闭并归还物品":"菜单已失效，归还物品");return false;}
                c.travel.stop();return true;
            }
            if(++ticks>600+holdTicks){finish("failed","无法在限定时间内接近并使用目标");return false;}
            Entity e=entity();
            if(entityId!=null&&(e==null||!e.isAlive())){finish("failed","目标实体已离开");return false;}
            if(block!=null&&!loaded(block)){finish("failed","目标区块已卸载");return false;}
            Vec3 point=point(e);
            if(state.equals("approaching")&&point!=null&&!reachable(c.getEyePosition(),point)){approach(point);return true;}
            moving=false;c.travel.stop();orient(point);
            if(state.equals("using")) {
                boolean continuing=actor.withInventory(()->{actor.tickUse();if(actor.isUsingItem()&&++usedTicks>=holdTicks)actor.releaseUsingItem();return actor.isUsingItem();});
                if(!continuing)finish("completed","已完成使用并按原版结算物品");
                return isActive();
            }
            if(slot>=0&&c.inventory.getItem(slot).isEmpty()){finish("failed","所选物品已用完或被移走");return false;}
            InteractionResult result=actor.withInventory(()->{
                if(e!=null){InteractionResult r=actor.interactOn(e,InteractionHand.MAIN_HAND,e.getBoundingBox().getCenter().subtract(e.position()));if(e instanceof TamableAnimal pet&&pet.isOwnedBy(actor))pet.setOwner(owner);return r;}
                if(block!=null) {
                    BlockHitResult target=new BlockHitResult(hit,face,block,false);
                    InteractionResult used=action.equals("place")?actor.getMainHandItem().useOn(new UseOnContext(actor,InteractionHand.MAIN_HAND,target)):
                        actor.gameMode.useItemOn(actor,c.level(),actor.getMainHandItem(),InteractionHand.MAIN_HAND,target);
                    if(used!=InteractionResult.PASS)return used;
                }
                return actor.gameMode.useItem(actor,c.level(),actor.getMainHandItem(),InteractionHand.MAIN_HAND);
            });
            c.swing(InteractionHand.MAIN_HAND,SwingAnimation.DEFAULT);
            if(actor.hasMenu()) {slot=0;actor.select(0);state="menu_open";reason="已打开原版菜单，可查看并操作槽位";}
            else if(actor.isUsingItem()){state="using";reason="正在持续使用物品";}
            else finish(result.consumesAction()?"completed":"failed",result.consumesAction()?"原版交互已执行":"原版没有接受这次交互：检查物品、朝向、放置空间或使用条件");
            return isActive();
        } catch(Exception error) {finish("failed","交互失败："+error.getClass().getSimpleName()+": "+error.getMessage());return false;}
    }
    public JsonObject menu(JsonObject args) {
        String operation=text(args,"action","inspect");
        if(!Set.of("inspect","click","button","trade","rename","close").contains(operation))throw new IllegalArgumentException("未知菜单操作");
        if(actor==null||!state.equals("menu_open"))throw new IllegalArgumentException("伙伴没有打开的菜单；先对目标进行交互");
        if(!operation.equals("inspect")&&integer(args,"menu_id",-1,0,Integer.MAX_VALUE)!=actor.menuId())throw new IllegalArgumentException("menu_id已过期，请重新查看菜单");
        actor.sync(yaw,pitch,sneaking);menuIdle=0;
        return actor.withInventory(()->{
            if(!actor.hasMenu()||!actor.containerMenu.stillValid(actor))throw new IllegalArgumentException("菜单已失效");
            AbstractContainerMenu menu=actor.containerMenu;
            switch(operation) {
                case "click" -> {
                    int target=integer(args,"slot",-1,-999,menu.slots.size()-1),button=integer(args,"button",0,0,40);
                    if(target<0&&target!=-999)throw new IllegalArgumentException("无效菜单槽位");
                    String click=text(args,"click","pickup");
                    if(!Set.of("pickup","quick_move","swap","throw","pickup_all").contains(click))throw new IllegalArgumentException("不支持该点击类型");
                    if(click.equals("swap")?button>8&&button!=40:button>1)throw new IllegalArgumentException("无效点击按键");
                    menu.clicked(target,button,ContainerInput.valueOf(click.toUpperCase(Locale.ROOT)),actor);
                }
                case "button" -> {if(!menu.clickMenuButton(actor,integer(args,"button",0,0,1024)))throw new IllegalArgumentException("菜单未接受这个按钮");}
                case "trade" -> {
                    if(!(menu instanceof MerchantMenu merchant))throw new IllegalArgumentException("当前不是交易菜单");
                    int index=integer(args,"button",0,0,merchant.getOffers().size()-1);merchant.setSelectionHint(index);merchant.tryMoveItems(index);
                }
                case "rename" -> {if(!(menu instanceof AnvilMenu anvil))throw new IllegalArgumentException("当前不是铁砧");String name=text(args,"text","");if(name.length()>50)throw new IllegalArgumentException("名称最多50字符");anvil.setItemName(name);}
                case "close" -> {actor.closeContainer();state="completed";reason="已关闭菜单并归还光标/制作栏物品";c.inventory.equipForWork(-1);}
            }
            menu.broadcastChanges();return actor.menuState();
        });
    }
    public void cancel(String why){if(isActive())finish("cancelled",why);}
    public void save(ValueOutput output){if(actor!=null){output.putBoolean("HasUseActor",true);actor.saveUseState(output.child("CompanionUse"));}}
    public void load(ValueInput input){if(input.getBooleanOr("HasUseActor",false))actor().loadUseState(input.childOrEmpty("CompanionUse"));}
    private void finish(String result,String why) {
        state=result;moving=false;reason=why;
        if(actor!=null){if(!actor.unsupported().isEmpty())reason+="；"+actor.unsupported();actor.end();}
        c.travel.stop();
    }
    public JsonObject status(){JsonObject j=new JsonObject();j.addProperty("active",isActive());j.addProperty("state",state);j.addProperty("action",action);j.addProperty("reason",reason);j.addProperty("slot",slot);j.addProperty("elapsed_ticks",ticks);if(state.equals("menu_open")&&actor!=null)j.addProperty("menu_id",actor.menuId());return j;}
    public static String text(JsonObject args,String key,String fallback){if(!args.has(key))return fallback;var v=args.get(key);if(!v.isJsonPrimitive()||!v.getAsJsonPrimitive().isString())throw new IllegalArgumentException(key+"必须为字符串");return v.getAsString();}
    public static int integer(JsonObject args,String key,int fallback,int min,int max){double v=number(args,key,fallback,min,max);if(v!=Math.rint(v))throw new IllegalArgumentException(key+"必须为整数");return (int)v;}
    public static double number(JsonObject args,String key,double fallback,double min,double max){if(!args.has(key))return fallback;var p=args.get(key);if(!p.isJsonPrimitive()||!p.getAsJsonPrimitive().isNumber())throw new IllegalArgumentException(key+"必须为数字");double v=p.getAsDouble();if(!Double.isFinite(v)||v<min||v>max)throw new IllegalArgumentException(key+"超出范围");return v;}
}
