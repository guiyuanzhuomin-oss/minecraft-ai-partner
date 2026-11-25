package local.aipartner;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** Remembers visible landmarks and leads the owner at walking pace on the server. */
public final class CompanionGuide {
    private record Place(String id, String dimension, BlockPos pos, String block) {}
    private final CompanionEntity c;
    private final LinkedHashMap<String,Place> places = new LinkedHashMap<>();
    private String lastReported = "";
    private int serial, slice, nextReport;
    private Place destination;
    private String chestName;
    private boolean waiting, atSite;
    private int nextPath, nextCheck, stalledTicks;
    private Vec3 progress;
    private BlockPos pointing;
    private int pointUntil;

    public CompanionGuide(CompanionEntity c) { this.c = c; }
    public boolean active() { return destination != null; }
    private String dimension() { return c.level().dimension().identifier().toString(); }
    private static final Set<String> LANDMARKS = Set.of("ancient_debris","spawner","trial_spawner","vault",
        "chest","trapped_chest","amethyst_cluster");
    private static boolean interesting(String id) {
        return id.endsWith("_ore") || LANDMARKS.contains(id);
    }

    /** Callers have already checked line of sight. Nearby blocks of one vein share an entry. */
    String observe(BlockPos pos) {
        var key = BuiltInRegistries.BLOCK.getKey(c.level().getBlockState(pos).getBlock());
        if (!interesting(key.getPath())) return null;
        String dim = dimension(), block = key.toString();
        if (c.level().getBlockEntity(pos) instanceof ChestBlockEntity chest && chest.getCustomName() != null) return null;
        for (var place : places.values()) {
            if (place.dimension.equals(dim) && place.block.equals(block) && place.pos.distSqr(pos) <= 9
                    && (place.pos.equals(pos) || c.level().hasChunkAt(place.pos) && blockAt(place.pos).equals(block)))
                return place.id;
        }
        String id = "d" + ++serial;
        places.put(id,new Place(id,dim,pos.immutable(),block));
        if (places.size() > 16) {
            var oldest = places.keySet().stream().filter(k -> !k.equals(lastReported)).findFirst().orElseThrow();
            places.remove(oldest);
        }
        return id;
    }

    private String blockAt(BlockPos pos) {
        return BuiltInRegistries.BLOCK.getKey(c.level().getBlockState(pos).getBlock()).toString();
    }

    private void scan(ServerPlayer owner) {
        // One narrow slice at a time; raycast only interesting blocks in already loaded terrain.
        if (c.tickCount % 8 != 0 || c.mode() != CompanionEntity.FOLLOW || c.isPassenger()
                || c.distanceToSqr(owner) > 16 * 16 || !owner.isAlive()) return;
        BlockPos origin = c.blockPosition();
        int dz = (slice++ % 17) - 8;
        for (BlockPos p : BlockPos.betweenClosed(origin.offset(-8,-4,dz),origin.offset(8,4,dz))) {
            if (p.distSqr(origin) > 64 || !c.level().hasChunkAt(p)) continue;
            var state = c.level().getBlockState(p);
            if (state.isAir() || !interesting(BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath())
                    || !CompanionObservation.visible(c,Vec3.atCenterOf(p),p)) continue;
            int previousSerial = serial;
            String id = observe(p);
            if (previousSerial == serial || c.tickCount < nextReport) continue;
            lastReported = id;
            nextReport = c.tickCount + 2400;
            owner.sendSystemMessage(Component.literal("Codex：我发现了").append(state.getBlock().getName())
                .append("。想去的话，跟我说“带我去”。"));
        }
    }

    public JsonArray discoveries() {
        JsonArray list = new JsonArray();
        for (Place place : places.reversed().values()) {
            JsonObject row = new JsonObject();
            row.addProperty("id",place.id); row.addProperty("dimension",place.dimension);
            row.addProperty("block",place.block); row.addProperty("last_reported",place.id.equals(lastReported));
            row.addProperty("x",place.pos.getX()); row.addProperty("y",place.pos.getY()); row.addProperty("z",place.pos.getZ());
            list.add(row);
        }
        return list;
    }

    public void start(ServerPlayer owner, String name, String id) {
        if (c.isCarried()) throw new IllegalArgumentException("先把我放下来，我才能带路。");
        if (!id.isEmpty() && !name.isEmpty()) throw new IllegalArgumentException("一次请选择一个目的地。");
        Place place;
        if (!name.isEmpty()) {
            JsonObject address = c.chests.lookup(owner.level(),name);
            String status = address.get("status").getAsString();
            if (status.equals("missing")) throw new IllegalArgumentException("原处已经没有这个名字的箱子了。");
            BlockPos pos = new BlockPos(address.get("x").getAsInt(),address.get("y").getAsInt(),address.get("z").getAsInt());
            place = new Place("",address.get("dimension").getAsString(),pos,"");
        } else {
            if (id.isEmpty()) id = lastReported.isEmpty() && !places.isEmpty() ? places.lastEntry().getKey() : lastReported;
            place = places.get(id);
            if (place == null) throw new IllegalArgumentException("我还没记下这个发现。");
        }
        if (!dimension().equals(place.dimension)) throw new IllegalArgumentException("目的地在另一个维度。");
        if (name.isEmpty() && c.level().hasChunkAt(place.pos) && !blockAt(place.pos).equals(place.block))
            throw new IllegalArgumentException("我上次发现的东西已经不在那里了。");
        c.followPlayer(owner);
        c.cancelActivities("开始带路");
        c.setMode(CompanionEntity.FOLLOW);
        chestName = name;
        destination = place;
        nextPath = nextCheck = 0;
        resetProgress();
    }

    public JsonObject status() {
        JsonObject result = new JsonObject();
        result.addProperty("active",active());
        if (active()) {
            result.addProperty("state",waiting ? "waiting_for_owner" : "leading");
            if (chestName.isEmpty()) result.addProperty("discovery_id",destination.id);
            else result.addProperty("chest",chestName);
        }
        return result;
    }
    public void cancel() {
        if (active()) c.travel.stop();
        destination = null; waiting = false; atSite = false; pointing = null;
    }
    private void resetProgress() { progress = c.position(); stalledTicks = 0; }
    private void tell(ServerPlayer owner,String message) {
        c.speak(message);
        owner.sendSystemMessage(Component.literal("Codex：" + message));
    }
    private void stop(ServerPlayer owner,String message) { cancel(); tell(owner,message); }
    private void look(BlockPos p) { c.getLookControl().setLookAt(p.getX()+.5,p.getY()+.5,p.getZ()+.5,35,35); }
    private boolean visibleFrom(Vec3 eye,BlockPos p) {
        var hit = c.level().clip(new ClipContext(eye,Vec3.atCenterOf(p),ClipContext.Block.COLLIDER,ClipContext.Fluid.NONE,c));
        return hit.getType() == HitResult.Type.MISS || hit.getBlockPos().equals(p);
    }
    private boolean canStand(BlockPos p) {
        var level = c.level();
        return level.isInsideBuildHeight(p.above()) && level.hasChunkAt(p)
            && level.getBlockState(p.below()).entityCanStandOn(level,p.below(),c)
            && level.getFluidState(p).isEmpty() && level.getFluidState(p.below()).isEmpty()
            && level.noCollision(c,c.getBoundingBox().move(Vec3.atBottomCenterOf(p).subtract(c.position())));
    }

    private boolean route(BlockPos target) {
        var center = Vec3.atCenterOf(target);
        boolean finalLeg = c.distanceToSqr(center) <= 24 * 24;
        BlockPos around = finalLeg ? target : BlockPos.containing(c.position().add(center.subtract(c.position()).normalize().scale(16)));
        Set<BlockPos> goals = new HashSet<>();
        int vertical = finalLeg ? 2 : 5;
        for (BlockPos p : BlockPos.betweenClosed(around.offset(-2,-vertical,-2),around.offset(2,vertical,2))) {
            if (!canStand(p)) continue;
            Vec3 eye = Vec3.atBottomCenterOf(p).add(0,c.getEyeHeight(),0);
            if (!finalLeg || eye.distanceToSqr(center) <= 9 && visibleFrom(eye,target)) goals.add(p.immutable());
        }
        if (goals.isEmpty()) return false;
        var path = c.getNavigation().createPath(goals,0);
        return path != null && path.canReach() && c.getNavigation().moveTo(path,.9);
    }

    public boolean tick(ServerPlayer owner) {
        if (!active()) {
            if (pointing != null && c.tickCount < pointUntil && c.distanceToSqr(owner) <= 25) {
                look(pointing); return true;
            }
            pointing = null;
            scan(owner);
            return false;
        }
        BlockPos target = destination.pos;
        boolean nearArrival = c.getEyePosition().distanceToSqr(Vec3.atCenterOf(target)) <= 9
            && owner.getEyePosition().distanceToSqr(Vec3.atCenterOf(target)) <= 30.25;
        if ((c.tickCount >= nextCheck || nearArrival) && c.level().hasChunkAt(target)) {
            nextCheck = c.tickCount + 20;
            if (!chestName.isEmpty()) {
                try {
                    var address = c.chests.lookup(owner.level(),chestName);
                    if (!address.get("status").getAsString().equals("present")) throw new IllegalArgumentException();
                    target = new BlockPos(address.get("x").getAsInt(),address.get("y").getAsInt(),address.get("z").getAsInt());
                    destination = new Place("",dimension(),target,"");
                } catch (IllegalArgumentException e) { stop(owner,"原处已经找不到那个箱子了。"); return true; }
            } else if (!blockAt(target).equals(destination.block)) {
                stop(owner,"我发现的东西已经不在那里了。"); return true;
            }
        }
        double apart = c.distanceToSqr(owner);
        if (apart > 49 || waiting && apart > 20.25) {
            if (!waiting) { c.wave(); c.speak("我在这里等你。"); }
            waiting = true; c.travel.stop(); c.getLookControl().setLookAt(owner,35,35);
            nextPath = c.tickCount + 1; resetProgress(); return true;
        }
        if (waiting) { waiting = false; nextPath = 0; }
        Vec3 center = Vec3.atCenterOf(target);
        if (c.getEyePosition().distanceToSqr(center) <= 9 && visibleFrom(c.getEyePosition(),target)) {
            c.travel.stop(); look(target); resetProgress();
            if (owner.getEyePosition().distanceToSqr(center) <= 30.25 && visibleFrom(owner.getEyePosition(),target)) {
                String title = chestName.isEmpty() ? "我看到的地方" : "「" + chestName + "」";
                stop(owner,"到了，这里就是" + title + "。"); c.wave(); pointing = target; pointUntil = c.tickCount + 60;
            } else if (!atSite) { c.speak("就在这边，过来看看。"); atSite = true; }
            return true;
        }
        atSite = false;
        if (c.position().distanceToSqr(progress) > .49) resetProgress();
        else if (++stalledTicks > 100) { stop(owner,"这条路走不通了，我们换个入口吧。"); return true; }
        if (c.tickCount >= nextPath) {
            nextPath = c.tickCount + 20;
            if (!route(target)) stop(owner,"我找不到能走过去的路，我们靠近一点再试吧。");
        }
        return true;
    }

    public void save(ValueOutput output) {
        output.putString("LastReportedPlace",lastReported); output.putInt("PlaceSerial",serial);
        var list = output.childrenList("SeenPlaces");
        for (Place p : places.values()) {
            var row = list.addChild(); row.putString("Id",p.id); row.putString("Dimension",p.dimension);
            row.putString("Block",p.block); row.putLong("Pos",p.pos.asLong());
        }
    }
    public void load(ValueInput input) {
        places.clear(); serial = input.getIntOr("PlaceSerial",0);
        for (var row : input.childrenListOrEmpty("SeenPlaces")) {
            var place = new Place(row.getStringOr("Id",""),row.getStringOr("Dimension",""),
                BlockPos.of(row.getLongOr("Pos",0)),row.getStringOr("Block",""));
            if (!place.id.isEmpty() && !place.dimension.isEmpty() && !place.block.isEmpty()) places.put(place.id,place);
            if (places.size() == 16) break;
        }
        String last = input.getStringOr("LastReportedPlace","");
        lastReported = places.containsKey(last) ? last : "";
    }
}
