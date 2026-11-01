package local.aipartner;

import com.google.gson.JsonObject;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;

/** A six-block visible target plus an explicit, timestamped snapshot for split-screen chat. */
public final class FocusContext {
    private static final Map<UUID,JsonObject> PINNED=new HashMap<>();
    public static void clear() { PINNED.clear(); }
    public static void remove(UUID id) { PINNED.remove(id); }
    public static JsonObject current(ServerPlayer player) {
        var from=player.getEyePosition(); var to=from.add(player.getViewVector(1).scale(6));
        var block=player.level().clip(new ClipContext(from,to,ClipContext.Block.OUTLINE,ClipContext.Fluid.NONE,player));
        double limit=block.getType()==HitResult.Type.BLOCK ? from.distanceToSqr(block.getLocation()) : 36;
        var hit=ProjectileUtil.getEntityHitResult(player,from,to,player.getBoundingBox().expandTowards(to.subtract(from)).inflate(1),
            e->e.isAlive() && !e.isSpectator() && e.isPickable() && e.getVehicle()!=player,limit);
        JsonObject result=new JsonObject();
        result.addProperty("captured_at_ms",System.currentTimeMillis());
        result.addProperty("dimension",player.level().dimension().identifier().toString());
        if(hit!=null) {
            var entity=hit.getEntity(); result.addProperty("kind","entity");
            result.addProperty("id",BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString());
            result.addProperty("name",entity.getName().getString()); result.addProperty("uuid",entity.getUUID().toString());
            result.addProperty("x",entity.getX()); result.addProperty("y",entity.getY()); result.addProperty("z",entity.getZ());
            if(entity instanceof LivingEntity living) { result.addProperty("health",living.getHealth()); result.addProperty("max_health",living.getMaxHealth()); }
            if(entity instanceof Mob mob) result.addProperty("targeting_player",mob.getTarget()==player);
        } else if(block.getType()==HitResult.Type.BLOCK) {
            var pos=block.getBlockPos(); var state=player.level().getBlockState(pos);
            result.addProperty("kind","block"); result.addProperty("id",BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
            result.addProperty("name",state.getBlock().getName().getString());
            result.addProperty("x",pos.getX()); result.addProperty("y",pos.getY()); result.addProperty("z",pos.getZ());
            result.addProperty("state",state.toString());
        } else result.addProperty("kind","none");
        return result;
    }
    public static void pin(ServerPlayer player) {
        JsonObject value=current(player);
        if(value.get("kind").getAsString().equals("none")) {
            player.sendSystemMessage(Component.literal("请对准 6 格内的方块或生物，再按 H。")); return;
        }
        PINNED.put(player.getUUID(),value);
        player.sendSystemMessage(Component.literal("已记住："+value.get("name").getAsString()+"。在 Codex 里问我吧。"));
    }
    public static JsonObject state(ServerPlayer player) {
        JsonObject result=new JsonObject(); result.add("current",current(player));
        var pinned=PINNED.get(player.getUUID());
        if(pinned!=null) {
            var copy=pinned.deepCopy(); copy.addProperty("age_seconds",(System.currentTimeMillis()-copy.get("captured_at_ms").getAsLong())/1000);
            result.add("pinned",copy);
        }
        return result;
    }
}
