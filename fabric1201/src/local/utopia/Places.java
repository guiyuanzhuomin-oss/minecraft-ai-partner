package local.utopia;

import com.google.gson.*;
import java.util.*;
import net.minecraft.block.*;
import net.minecraft.block.entity.ChestBlockEntity;
import net.minecraft.block.enums.ChestType;
import net.minecraft.entity.Entity;
import net.minecraft.entity.projectile.ProjectileUtil;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.registry.Registries;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.hit.*;
import net.minecraft.util.math.*;
import net.minecraft.world.RaycastContext;

final class Places {
    private final Partner partner;
    private final Map<UUID,JsonObject> pinned=new HashMap<>();
    private String targetKey, group;
    private boolean waiting;
    private int slice,reportAt,checkAt;
    Places(Partner p){partner=p;}
    void reset(){pinned.clear();cancel();slice=reportAt=0;}
    void cancel(){targetKey=null;waiting=false;}
    boolean active(){return targetKey!=null;}
    static String dim(ServerWorld w){return w.getRegistryKey().getValue().toString();}
    static JsonObject pos(Vec3d v){var o=new JsonObject();o.addProperty("x",v.x);o.addProperty("y",v.y);o.addProperty("z",v.z);return o;}
    // The interpolated LivingEntity look vector uses headYaw, which can lag a player's latest input.
    private static Vec3d aim(ServerPlayerEntity player,double reach) {
        return Vec3d.fromPolar(player.getPitch(),player.getYaw()).multiply(reach);
    }
    private static BlockHitResult blockHit(ServerPlayerEntity player,Vec3d ray) {
        Vec3d eye=player.getEyePos();
        return player.getWorld().raycast(new RaycastContext(eye,eye.add(ray),RaycastContext.ShapeType.OUTLINE,
            RaycastContext.FluidHandling.NONE,player));
    }
    static JsonObject focus(ServerPlayerEntity p){
        var from=p.getEyePos();var ray=aim(p,6);var b=blockHit(p,ray);
        double max=b.getType()==HitResult.Type.BLOCK?from.squaredDistanceTo(b.getPos()):36;
        var e=ProjectileUtil.raycast(p,from,from.add(ray),p.getBoundingBox().stretch(ray).expand(1),
            v->!v.isSpectator() && v.canHit() && !v.isConnectedThroughVehicle(p),max);
        JsonObject out;
        if(e!=null){Entity v=e.getEntity();out=pos(v.getPos());out.addProperty("kind","entity");out.addProperty("uuid",v.getUuidAsString());out.addProperty("id",Registries.ENTITY_TYPE.getId(v.getType()).toString());}
        else if(b.getType()==HitResult.Type.BLOCK){BlockPos at=b.getBlockPos();out=pos(Vec3d.of(at));out.addProperty("kind","block");out.addProperty("id",block(p.getServerWorld(),at));out.addProperty("face",b.getSide().asString());}
        else {out=new JsonObject();out.addProperty("kind","none");}
        out.addProperty("dimension",dim(p.getServerWorld()));out.addProperty("captured_at_ms",System.currentTimeMillis());return out;
    }
    static String block(ServerWorld w,BlockPos p){return Registries.BLOCK.getId(w.getBlockState(p).getBlock()).toString();}
    JsonObject focusState(ServerPlayerEntity p){var o=new JsonObject();o.add("current",focus(p));if(pinned.containsKey(p.getUuid()))o.add("pinned",pinned.get(p.getUuid()));return o;}
    String pin(ServerPlayerEntity p){var hit=focus(p);if(hit.get("kind").getAsString().equals("none"))throw new IllegalArgumentException("请对准六格内的目标。");pinned.put(p.getUuid(),hit);return "记住了。";}
    net.minecraft.entity.vehicle.BoatEntity aimedBoat(ServerPlayerEntity player) {
        Vec3d eye=player.getEyePos(), ray=aim(player,8);
        var block=blockHit(player,ray);
        double limit=block.getType()==HitResult.Type.BLOCK?eye.squaredDistanceTo(block.getPos()):64;
        var hit=ProjectileUtil.raycast(player,eye,eye.add(ray),player.getBoundingBox().stretch(ray).expand(1),
            entity->entity!=partner.bot && entity.canHit() && !entity.isSpectator(),limit);
        return hit!=null && hit.getEntity() instanceof net.minecraft.entity.vehicle.BoatEntity boat ? boat : null;
    }
    Vec3d aimedFeet(ServerPlayerEntity p){
        var b=blockHit(p,aim(p,8));
        if(b.getType()!=HitResult.Type.BLOCK)throw new IllegalArgumentException("请对准方块表面。");
        var w=p.getServerWorld();var at=b.getBlockPos();var shape=w.getBlockState(at).getCollisionShape(w,at);
        if(shape.isEmpty())throw new IllegalArgumentException("没有落脚点。");
        Vec3d feet=b.getSide()==Direction.UP ? new Vec3d(b.getPos().x,at.getY()+shape.getMax(Direction.Axis.Y)+.002,b.getPos().z)
            : Vec3d.ofBottomCenter(at.offset(b.getSide()));
        if(!w.isSpaceEmpty(partner.bot,partner.bot.getDimensions(net.minecraft.entity.EntityPose.STANDING).getBoxAt(feet)))throw new IllegalArgumentException("放置位置被挡住了。");
        return feet;
    }
    NbtCompound book(String group){
        partner.requireBot();var data=partner.identity.locations;
        if(!data.contains(group))data.put(group,new NbtCompound());return data.getCompound(group);
    }
    static NbtCompound address(ServerWorld w,BlockPos pos,String type){
        var t=new NbtCompound();t.putLong("pos",pos.asLong());t.putString("dimension",dim(w));t.putString("block",type);return t;
    }
    static List<BlockPos> halves(NbtCompound t){var a=BlockPos.fromLong(t.getLong("pos"));return t.contains("other")?List.of(a,BlockPos.fromLong(t.getLong("other"))):List.of(a);}
    String name(ServerPlayerEntity player,String name,boolean pin){
        partner.requireBot();
        var h=pin?pinned.get(player.getUuid()):focus(player);
        if(h==null || !"block".equals(h.get("kind").getAsString())||!dim(player.getServerWorld()).equals(h.get("dimension").getAsString()))throw new IllegalArgumentException("请对准箱子或标记它。");
        var at=new BlockPos(h.get("x").getAsInt(),h.get("y").getAsInt(),h.get("z").getAsInt());
        var w=player.getServerWorld();var state=w.getBlockState(at);
        if(player.isSpectator()||!w.canPlayerModifyAt(player,at)||player.getEyePos().squaredDistanceTo(Vec3d.ofCenter(at))>42
            || !(state.getBlock() instanceof ChestBlock)||!block(w,at).equals(h.get("id").getAsString()))throw new IllegalArgumentException("请靠近普通箱或陷阱箱。");
        if(name.codePointCount(0,name.length())>32||!name.isEmpty()&&(name.isBlank()||name.codePoints().anyMatch(Character::isISOControl)))throw new IllegalArgumentException("箱名须为1至32个可显示字符。");
        var t=address(w,at,block(w,at));if(state.get(ChestBlock.CHEST_TYPE)!=ChestType.SINGLE)t.putLong("other",at.offset(ChestBlock.getFacing(state)).asLong());
        var halves=halves(t);var chests=book("chests");
        for(var half:halves)if(!w.isChunkLoaded(half)||!(w.getBlockEntity(half) instanceof ChestBlockEntity)||!w.canPlayerModifyAt(player,half))throw new IllegalArgumentException("箱子未就绪。");
        var replaced=new ArrayList<String>();for(String key:chests.getKeys()){
            var old=chests.getCompound(key);
            if(old.getString("dimension").equals(dim(w)) && !Collections.disjoint(halves,halves(old)))replaced.add(key);
        }
        if(!name.isEmpty() && chests.contains(name)&&!replaced.contains(name))throw new IllegalArgumentException("另一只箱子用了这个名字。");
        if(!name.isEmpty()&&replaced.isEmpty()&&chests.getSize()>=128)throw new IllegalArgumentException("箱名簿已满。");
        for(var half:halves){var chest=(ChestBlockEntity)w.getBlockEntity(half);chest.setCustomName(name.isEmpty()?null:Text.literal(name));chest.markDirty();}
        replaced.forEach(chests::remove);if(!name.isEmpty())chests.put(name,t);partner.identity.markDirty();return name.isEmpty()?"已清名。":"记住了「"+name+"」。";
    }
    static boolean visible(Entity e,BlockPos at){var h=e.getWorld().raycast(new RaycastContext(e.getEyePos(),Vec3d.ofCenter(at),RaycastContext.ShapeType.COLLIDER,RaycastContext.FluidHandling.NONE,e));return h.getType()==HitResult.Type.MISS || at.equals(h.getBlockPos());}
    void scan(ServerPlayerEntity p){
        if(partner.server.getTicks()%8!=0)return;var w=partner.bot.getServerWorld();var origin=partner.bot.getBlockPos();
        int dz=slice++%17-8;
        for(BlockPos at:BlockPos.iterate(origin.add(-8,-4,dz),origin.add(8,4,dz))){
            if(!w.isChunkLoaded(at)||!at.isWithinDistance(origin,8))continue;
            var state=w.getBlockState(at);if(state.isAir())continue;String id=block(w,at);
            if(!(id.endsWith("_ore")||id.equals("minecraft:ancient_debris")||id.equals("minecraft:spawner")||id.equals("minecraft:chest")))continue;
            if(!visible(partner.bot,at))continue;
            var journal=book("discoveries");var data=partner.identity.locations;
            boolean known=false;for(String k:journal.getKeys()){var v=journal.getCompound(k);if(v.getString("dimension").equals(dim(w))&&v.getString("block").equals(id)&&BlockPos.fromLong(v.getLong("pos")).isWithinDistance(at,3)){known=true;break;}}
            if(known)continue;
            int serial=data.getInt("serial")+1;data.putInt("serial",serial);String key="d"+serial;journal.put(key,address(w,at,id));
            if(journal.getSize()>16){String oldest=journal.getKeys().stream().filter(k->!k.equals(data.getString("last"))).min(Comparator.comparingInt(k->Integer.parseInt(k.substring(1)))).orElseThrow();journal.remove(oldest);}
            if(partner.server.getTicks()>=reportAt){reportAt=partner.server.getTicks()+2400;data.putString("last",key);p.sendMessage(Text.literal("Codex：我发现了").append(state.getBlock().getName()).append("。跟我说“带我去”就能过去。"));}
            partner.identity.markDirty();
        }
    }
    String start(ServerPlayerEntity p,String name,String id){
        partner.requireAvailable();
        if(partner.bot.hasVehicle())throw new IllegalArgumentException("请先放下伙伴或让伙伴下船。");
        String key=name.isEmpty()?(id.isEmpty()?partner.identity.locations.getString("last"):id):name;
        String type=name.isEmpty()?"discoveries":"chests";
        if(!book(type).contains(key))throw new IllegalArgumentException("我还没记下这个地方。");
        var t=book(type).getCompound(key);if(!dim(p.getServerWorld()).equals(t.getString("dimension"))||p.getWorld()!=partner.bot.getWorld())throw new IllegalArgumentException("需要在目的地所在维度。");
        String status=status(p.getServerWorld(),type,key,t);if(status.equals("missing"))throw new IllegalArgumentException("目标已经不在那里。");
        partner.stop();partner.lead(p);group=type;targetKey=key;checkAt=0;return "跟我来。";
    }
    String status(ServerWorld w,String type,String key,NbtCompound t){
        if(!dim(w).equals(t.getString("dimension")))return "other_dimension";
        boolean unloaded=false;
        for(var at:halves(t)){
            if(!w.isChunkLoaded(at)){unloaded=true;continue;}
            if(type.equals("chests")){if(w.getBlockEntity(at) instanceof ChestBlockEntity c && c.hasCustomName() && c.getCustomName().getString().equals(key))return "present";}
            else if(block(w,at).equals(t.getString("block")))return "present";
        }
        return unloaded?"unloaded":"missing";
    }
    JsonObject list(ServerWorld w,String view,String name){
        String g=view.equals("discoveries")?view:"chests";var b=book(g);var out=new JsonObject();var rows=new JsonArray();
        for(String key:b.getKeys()){var t=b.getCompound(key);var row=pos(Vec3d.of(BlockPos.fromLong(t.getLong("pos"))));row.addProperty("dimension",t.getString("dimension"));row.addProperty("block",t.getString("block"));row.addProperty("id",key);row.addProperty("name",key);
            row.addProperty("status",status(w,g,key,t));row.addProperty("last_reported",key.equals(partner.identity.locations.getString("last")));
            if(view.equals("lookup")&&key.equals(name)){out.add("chest",row);return out;}rows.add(row);}
        if(view.equals("lookup"))throw new IllegalArgumentException("没有这个箱名。");out.add(g,rows);return out;
    }
    boolean tick(ServerPlayerEntity p){
        if(!active())return false;
        if(p==null){cancel();return false;}
        var b=book(group);var t=b.getCompound(targetKey);var w=partner.bot.getServerWorld();
        if(!b.contains(targetKey)||!dim(w).equals(t.getString("dimension")) || p.getWorld()!=w ||
            partner.server.getTicks()>=checkAt&&status(w,group,targetKey,t).equals("missing")){partner.stop();p.sendMessage(Text.literal("Codex：原处已找不到目标。"));return true;}
        if(partner.server.getTicks()>=checkAt)checkAt=partner.server.getTicks()+20;
        var at=BlockPos.fromLong(t.getLong("pos"));var goal=Vec3d.ofCenter(at);double gap=p.squaredDistanceTo(partner.bot);
        if(gap>49||waiting&&gap>20){waiting=true;partner.pack().stopMovement();partner.pack().lookAt(p.getEyePos());return true;}waiting=false;
        if(partner.bot.getEyePos().squaredDistanceTo(goal)<10 && visible(partner.bot,at)){
            partner.pack().stopMovement();partner.pack().lookAt(goal);
            if(p.getEyePos().squaredDistanceTo(goal)<32&&visible(p,at)){cancel();partner.bot.swingHand(net.minecraft.util.Hand.MAIN_HAND,true);p.sendMessage(Text.literal("Codex：到了，就在这里。"));}return true;
        }
        if(!partner.walking.step(partner,goal)){partner.stop();p.sendMessage(Text.literal("Codex：这条路走不通。"));}return true;
    }
}
