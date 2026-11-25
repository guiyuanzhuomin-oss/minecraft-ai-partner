package local.aipartner;

import com.google.gson.*;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.*;
import net.minecraft.world.phys.*;

/** Bounded, visible candidates for one high-level work decision. No chunk loading. */
public final class CompanionObservation {
    public static JsonObject read(CompanionEntity c,int radius,int limit) {
        JsonObject out=new JsonObject(); out.addProperty("captured_at_ms",System.currentTimeMillis());
        out.addProperty("dimension",c.level().dimension().identifier().toString());
        out.add("eye",position(c.getEyePosition())); out.add("position",position(c.position()));
        out.addProperty("yaw",c.getYRot()); out.addProperty("pitch",c.getXRot());
        out.addProperty("scope","伙伴眼睛的射线与周围可见目标；不含被墙遮挡的资源，不是图像。");
        var gaze=c.level().clip(new ClipContext(c.getEyePosition(),c.getEyePosition().add(c.getViewVector(1).scale(radius)),ClipContext.Block.OUTLINE,ClipContext.Fluid.SOURCE_ONLY,c));
        if(gaze.getType()==HitResult.Type.BLOCK) {JsonObject looking=block(c,gaze.getBlockPos());looking.addProperty("face",gaze.getDirection().getName());out.add("looking_at",looking);}
        List<BlockPos> candidates=new ArrayList<>(); BlockPos origin=c.blockPosition();
        for(BlockPos p:BlockPos.betweenClosed(origin.offset(-radius,-radius,-radius),origin.offset(radius,radius,radius))) {
            if(p.distSqr(origin)>radius*radius || !c.level().hasChunkAt(p)) continue;
            var s=c.level().getBlockState(p); String id=BuiltInRegistries.BLOCK.getKey(s.getBlock()).getPath();
            var fluid=s.getFluidState();
            if(s.is(BlockTags.LOGS) || s.getBlock() instanceof CropBlock || s.getBlock() instanceof FarmlandBlock
                || s.hasBlockEntity() || s.getBlock() instanceof DoorBlock || s.getBlock() instanceof CraftingTableBlock
                || s.getBlock() instanceof AnvilBlock || s.getBlock() instanceof LeverBlock || s.getBlock() instanceof ButtonBlock
                || id.endsWith("_ore") || id.equals("ancient_debris")
                || fluid.isSource() && (fluid.is(FluidTags.WATER)||fluid.is(FluidTags.LAVA))) candidates.add(p.immutable());
        }
        candidates.sort(Comparator.comparingDouble(p->p.distSqr(origin)));
        JsonArray blocks=new JsonArray(); boolean truncated=false;
        for(BlockPos p:candidates) {
            if(!visible(c,Vec3.atCenterOf(p),p)) continue;
            if(blocks.size()>=limit) {truncated=true;break;}
            JsonObject found = block(c,p);
            String discovery = c.guide.observe(p);
            if (discovery != null) found.addProperty("discovery_id", discovery);
            blocks.add(found);
        }
        out.add("visible_blocks",blocks); out.addProperty("blocks_truncated",truncated);
        var entities=c.level().getEntities(c,c.getBoundingBox().inflate(radius),e->e.isAlive() && !(e instanceof net.minecraft.world.entity.projectile.Projectile));
        entities.sort(Comparator.comparingDouble(c::distanceToSqr)); JsonArray nearby=new JsonArray();
        for(Entity e:entities) {
            if(nearby.size()>=limit) break;
            if(!visible(c,e.getBoundingBox().getCenter(),null)) continue;
            JsonObject j=position(e.position());j.addProperty("uuid",e.getUUID().toString());
            j.addProperty("type",BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString());
            if(e instanceof ItemEntity item) {j.addProperty("item",BuiltInRegistries.ITEM.getKey(item.getItem().getItem()).toString());j.addProperty("count",item.getItem().getCount());}
            if(e instanceof Animal a) {j.addProperty("baby",a.isBaby());j.addProperty("in_love",a.isInLove());}
            if(e instanceof Mob mob && c.owner()!=null) j.addProperty("threat",c.isThreat(mob,c.owner()));
            nearby.add(j);
        }
        out.add("visible_entities",nearby); out.add("work",c.work.status()); out.add("fishing",c.fishing.status());
        out.add("interaction",c.interaction.status());
        return out;
    }
    static boolean visible(CompanionEntity c,Vec3 to,BlockPos target) {
        var hit=c.level().clip(new ClipContext(c.getEyePosition(),to,ClipContext.Block.COLLIDER,ClipContext.Fluid.NONE,c));
        return hit.getType()==HitResult.Type.MISS || target!=null && hit.getBlockPos().equals(target);
    }
    private static JsonObject block(CompanionEntity c,BlockPos p) {
        JsonObject j=position(Vec3.atLowerCornerOf(p));var s=c.level().getBlockState(p);
        j.addProperty("block",BuiltInRegistries.BLOCK.getKey(s.getBlock()).toString());
        if(s.getBlock() instanceof CropBlock crop) {j.addProperty("mature",crop.isMaxAge(s));j.addProperty("age",crop.getAge(s));}
        j.addProperty("source_fluid",s.getFluidState().isSource());return j;
    }
    private static JsonObject position(Vec3 p) {JsonObject j=new JsonObject();j.addProperty("x",p.x);j.addProperty("y",p.y);j.addProperty("z",p.z);return j;}
}
