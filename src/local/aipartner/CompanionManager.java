package local.aipartner;

import com.google.gson.*;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.*;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.*;
import net.minecraft.world.entity.*;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import org.slf4j.LoggerFactory;
import java.nio.file.*;
import java.io.IOException;
import java.util.*;

/** One explicitly summoned companion per world. Its identity is independent of its current leader. */
public final class CompanionManager {
    public static final ResourceKey<EntityType<?>> KEY = ResourceKey.create(Registries.ENTITY_TYPE, Identifier.parse("ai_partner_bridge:codex"));
    public static final EntityType<CompanionEntity> TYPE = Registry.register(BuiltInRegistries.ENTITY_TYPE, KEY,
        EntityType.Builder.<CompanionEntity>of(CompanionEntity::new, MobCategory.CREATURE).sized(0.6f, 1.8f)
            .eyeHeight(1.62f).fireImmune().noLootTable().clientTrackingRange(10).updateInterval(1).build(KEY));
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private static CompanionEntity live;
    private static Record shared;
    private static Forced forced;
    private static Pending pending;
    private static int retryAfter;
    private record Pending(UUID player, String action) {}
    private static MinecraftServer active;
    private static Path file;
    private static int ticks;
    private static boolean dirty;
    public static boolean allowDedicated;
    private static final class Record { String owner, entity, dimension; double x, y, z; Integer mode; }
    private record Forced(ServerLevel level, int x, int z, int since, boolean owned) { }

    public static void register() {
        CompanionMenu.register();
        FabricDefaultAttributeRegistry.register(TYPE, CompanionEntity.attributes());
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            if (server.isDedicatedServer() && !allowDedicated) return;
            active = server; live = null; shared = null; pending = null; forced = null; retryAfter = 0;
            FocusContext.clear(); ticks = 0; dirty = false;
            Path directory = server.getWorldPath(LevelResource.ROOT).resolve("data/ai_partner_bridge");
            file = directory.resolve("shared-companion.json");
            try {
                if (Files.exists(file)) {
                    shared = Objects.requireNonNull(JSON.fromJson(Files.readString(file), Record.class));
                    UUID.fromString(shared.entity);
                } else if (Files.exists(directory.resolve("companions.json"))) {
                    Record[] old = JSON.fromJson(Files.readString(directory.resolve("companions.json")),Record[].class);
                    var host = server.getSingleplayerProfile();
                    if (old != null) shared = Arrays.stream(old).min(Comparator
                        .comparing((Record r) -> host == null || !host.id().toString().equals(r.owner))
                        .thenComparing(r -> r.entity)).orElse(null);
                    if (shared != null) { UUID.fromString(shared.entity); dirty = true; save(); }
                }
            } catch (Exception e) { throw new IllegalStateException("Cannot read shared companion identity",e); }
            for (ServerLevel level : server.getAllLevels()) for (Entity entity : level.getAllEntities()) if (entity instanceof CompanionEntity companion) loaded(companion);
        });
        ServerEntityEvents.ENTITY_LOAD.register((entity, level) -> { if (active == level.getServer() && entity instanceof CompanionEntity companion) loaded(companion); });
        ServerEntityEvents.ENTITY_UNLOAD.register((entity, level) -> {
            if (entity == live && entity instanceof CompanionEntity companion) {
                companion.interaction.cancel("伙伴区块卸载"); remember(companion); live = null;
            }
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (active != server || ++ticks % 20 != 0) return;
            if (pending != null) {
                ServerPlayer caller = server.getPlayerList().getPlayer(pending.player);
                if (caller == null) pending = null;
                else if (resolve(caller,false) != null) control(caller,pending.action,null);
            }
            if (shared != null && shared.owner != null && shared.mode != null && shared.mode == CompanionEntity.FOLLOW) {
                ServerPlayer leader = server.getPlayerList().getPlayer(UUID.fromString(shared.owner));
                if (leader != null && leader.isAlive()) {
                    var c = resolve(leader,false);
                    if (c != null && (c.level() != leader.level() || c.distanceToSqr(leader) > 32*32)) recall(leader,c);
                }
            }
            if (live != null && !live.isRemoved()) { remember(live); releaseLoading(false); }
            if (forced != null && ticks - forced.since >= 200 && !viewing(live)) {
                releaseLoading(true); retryAfter = ticks + 100;
            }
            if (ticks % 100 == 0 && dirty) save();
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            if (active != server) return;
            var player = handler.player; FocusContext.remove(player.getUUID());
            if (live != null && live.getVehicle() == player) live.releaseForUnload(player);
            if (pending != null && pending.player.equals(player.getUUID())) pending = null;
            if (live != null) remember(live);
            if (dirty) save();
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            if (active != server) return;
            if (live != null) {
                if (live.getVehicle() instanceof ServerPlayer carrier) live.releaseForUnload(carrier);
                remember(live);
            }
            if (dirty) save();
            releaseLoading(true); active = null; live = null; pending = null;
        });
        CommandRegistrationCallback.EVENT.register((dispatcher, access, selection) -> {
            for (String name : List.of("伙伴", "partner")) {
                var root = Commands.literal(name).executes(context -> {
                    context.getSource().getPlayerOrException().sendSystemMessage(Component.literal("Codex：输入 /伙伴 follow 或说“跟我”邀请伙伴。右键或 G 打开共享行囊。"));
                    return 1;
                });
                root.then(Commands.literal("look").executes(context->{ FocusContext.pin(context.getSource().getPlayerOrException()); return 1; }));
                for (String action : List.of("follow", "stay", "come", "carry", "drop", "menu", "sit", "sit_at", "stand", "cancel", "wave", "guard_on", "guard_off")) {
                    root.then(Commands.literal(action).executes(context -> {
                        ServerPlayer player = context.getSource().getPlayerOrException();
                        try {
                            if (control(player, action, null) == null) {
                                player.sendSystemMessage(Component.literal(action.equals("menu")?"正在加载伙伴，完成后会自动打开行囊。":"正在加载你的伙伴，加载完成后会自动召回。"));
                                return 1;
                            }
                            player.sendSystemMessage(Component.literal(switch (action) {
                                case "follow" -> "Codex 会跟着你。"; case "stay" -> "Codex 会留在这里。";
                                case "come" -> "Codex 来到你身边。"; case "carry" -> "你抱起了 Codex。"; case "drop" -> "你放下了 Codex。";
                                case "sit", "sit_at" -> "Codex 坐下来陪你。"; case "stand" -> "Codex 站起来了。"; case "wave" -> "Codex 向你挥手。";
                                case "cancel" -> "已停止伙伴的工作。";
                                case "guard_on" -> "Codex 开始守护你。"; case "guard_off" -> "已关闭护卫。"; default -> "Codex 的行囊已打开。";
                            })); return 1;
                        } catch (IllegalArgumentException e) { player.sendSystemMessage(Component.literal(e.getMessage())); return 0; }
                    }));
                }
                CompanionPlaces.register(root);
                dispatcher.register(root);
            }
        });
    }

    private static void loaded(CompanionEntity c) {
        if (shared != null && !shared.entity.equals(c.getUUID().toString())) {
            // Preserve legacy companions and their inventories in the world, parked at their old location.
            c.setMode(CompanionEntity.STAY); c.clearLeader(); return;
        }
        live = c; remember(c); retryAfter = 0;
    }

    static boolean viewing(CompanionEntity c) {
        return c != null && active != null && active.getPlayerList().getPlayers().stream()
            .anyMatch(p -> p.containerMenu instanceof CompanionMenu menu && menu.views(c));
    }

    public static void holdInventory(ServerPlayer player,CompanionEntity c) {
        if (c == live && player.containerMenu instanceof CompanionMenu menu && menu.views(c))
            keepLoaded((ServerLevel)c.level(),c.chunkPosition().x(),c.chunkPosition().z());
    }
    private static void keepLoaded(ServerLevel level,int cx,int cz) {
        if (forced != null && forced.level == level && forced.x == cx && forced.z == cz) return;
        releaseLoading(true);
        boolean owned = !level.getForceLoadedChunks().contains(ChunkPos.pack(cx,cz));
        forced = new Forced(level,cx,cz,ticks,owned);
        if (owned) level.setChunkForced(cx,cz,true);
    }
    private static void releaseLoading(boolean force) {
        if (forced == null || !force && viewing(live)) return;
        if (forced.owned) forced.level.setChunkForced(forced.x,forced.z,false);
        forced = null;
    }

    /** Explicit creation only. Background ticks, chat replies and status reads use resolve(false). */
    public static CompanionEntity ensure(ServerPlayer player) { return resolve(player,true); }
    private static CompanionEntity resolve(ServerPlayer player,boolean create) {
        if (active != player.level().getServer()) throw new IllegalArgumentException("伙伴在这个世界未启用。");
        if (live != null && !live.isRemoved()) return live;
        if (shared != null) {
            if (ticks < retryAfter) return null;
            for (ServerLevel level : active.getAllLevels()) if (level.dimension().identifier().toString().equals(shared.dimension)) {
                if (level.getEntity(UUID.fromString(shared.entity)) instanceof CompanionEntity found) { loaded(found); return live; }
                int cx = ((int)Math.floor(shared.x)) >> 4, cz = ((int)Math.floor(shared.z)) >> 4;
                keepLoaded(level,cx,cz); level.getChunk(cx,cz); break;
            }
            return live;
        }
        if (!create) return null;
        CompanionEntity companion = TYPE.create(player.level(), EntitySpawnReason.COMMAND);
        if (companion == null) throw new IllegalArgumentException("Could not create Codex");
        companion.setOwner(player.getUUID());
        Vec3 pos = safePosition(player);
        companion.setPos(pos); companion.setYRot(player.getYRot());
        if (!player.level().addFreshEntity(companion)) throw new IllegalArgumentException("Could not add Codex to world");
        live = companion; remember(companion); save();
        return companion;
    }

    public static CompanionEntity control(ServerPlayer player, String action, Vec3 target) {
        boolean summon = action.equals("follow") || action.equals("come");
        CompanionEntity companion = resolve(player,summon);
        if (companion == null) {
            if (shared == null) throw new IllegalArgumentException("这个世界还没有伙伴，请先输入 /伙伴 follow。");
            if (action.equals("come") || action.equals("follow") || action.equals("menu")) { pending = new Pending(player.getUUID(),action); return null; }
            throw new IllegalArgumentException("伙伴正在加载，请稍候；可用 /伙伴 come 在加载后自动召回。");
        }
        pending = null;
        if (Set.of("follow", "stay", "come", "sit", "sit_at", "stand", "move_to", "cancel").contains(action)) companion.cancelActivities("收到新的伙伴控制指令");
        switch (action) {
            case "follow" -> {
                companion.followPlayer(player);
                companion.setMode(CompanionEntity.FOLLOW);
                if (companion.level() != player.level() || companion.distanceToSqr(player) > 32 * 32) recall(player, companion);
            }
            case "stay" -> companion.setMode(CompanionEntity.STAY);
            case "come" -> { companion.followPlayer(player); companion.setMode(CompanionEntity.FOLLOW); recall(player,companion); }
            case "carry" -> companion.carry(player);
            case "drop" -> companion.release(player);
            case "menu" -> companion.openInventory(player);
            case "sit" -> companion.setResting(true);
            case "sit_at" -> CompanionSeating.sitAt(player, companion);
            case "stand" -> CompanionSeating.stand(companion);
            case "cancel" -> { }
            case "wave" -> companion.wave();
            case "guard_on" -> companion.setGuardEnabled(true);
            case "guard_off" -> companion.setGuardEnabled(false);
            case "configure" -> { }
            case "move_to" -> {
                if (companion.isCarried()) throw new IllegalArgumentException("Put Codex down first");
                if (target == null || companion.distanceToSqr(target) > 64 * 64) throw new IllegalArgumentException("Destination must be within 64 blocks of Codex");
                companion.walkTo(target);
            }
            default -> throw new IllegalArgumentException("Unknown companion action");
        }
        CompanionEntity current = live;
        if (current != null && !current.isRemoved()) { remember(current); releaseLoading(false); }
        save(); return current != null ? current : companion;
    }

    public static void recall(ServerPlayer player, CompanionEntity companion) {
        if (companion.isCarried()) return;
        companion.cancelActivities("伙伴已召回"); CompanionSeating.clear(companion);
        Vec3 position = safePosition(player);
        player.level().getChunk(BlockPos.containing(position).getX() >> 4, BlockPos.containing(position).getZ() >> 4);
        companion.travel.stop();
        if (companion.level() != player.level()) {
            if (!companion.teleportTo(player.level(), position.x, position.y, position.z, Set.of(), player.getYRot(), 0, false)) return;
        } else companion.teleportTo(position.x, position.y, position.z);
        CompanionEntity current = live;
        if (current != null && !current.isRemoved()) {
            current.setDeltaMovement(Vec3.ZERO); current.resetFallDistance(); remember(current);
        }
    }

    private static Vec3 safePosition(ServerPlayer player) {
        ServerLevel level = player.level();
        BlockPos origin = player.blockPosition();
        for (int radius = 2; radius <= 4; radius++) {
            for (int dx = -radius; dx <= radius; dx++) for (int dz = -radius; dz <= radius; dz++) {
                if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) continue;
                for (int dy = 1; dy >= -2; dy--) {
                    BlockPos pos = origin.offset(dx, dy, dz);
                    if (!level.isInsideBuildHeight(pos.above()) || !level.hasChunkAt(pos)) continue;
                    if (!level.getBlockState(pos.below()).isSolid() || !level.getFluidState(pos.below()).isEmpty()) continue;
                    if (!level.getBlockState(pos).getCollisionShape(level, pos).isEmpty() || !level.getBlockState(pos.above()).getCollisionShape(level, pos.above()).isEmpty()) continue;
                    if (!level.getFluidState(pos).isEmpty() || !level.getFluidState(pos.above()).isEmpty()) continue;
                    Vec3 result = Vec3.atBottomCenterOf(pos);
                    if (level.noCollision(new net.minecraft.world.phys.AABB(result.x - 0.3, result.y, result.z - 0.3, result.x + 0.3, result.y + 1.8, result.z + 0.3))) return result;
                }
            }
        }
        return player.position();
    }

    public static JsonObject state(ServerPlayer player) { return state(player,false); }
    public static JsonObject state(ServerPlayer player, boolean brief) {
        CompanionEntity companion = live;
        JsonObject result = new JsonObject(); result.addProperty("available", companion != null && !companion.isRemoved());
        result.addProperty("loading", forced != null);
        if (pending != null) result.addProperty("pending_action",pending.action);
        if (companion == null || companion.isRemoved()) return result;
        result.addProperty("uuid", companion.getUUID().toString()); if (companion.owner() != null) { result.addProperty("leader",companion.owner().getName().getString()); result.addProperty("owner",companion.owner().getName().getString()); }
        result.addProperty("mode", switch (companion.mode()) { case CompanionEntity.STAY -> "stay"; case CompanionEntity.MOVE -> "move_to"; default -> "follow"; });
        result.addProperty("carried", companion.isCarried()); result.addProperty("invincible", companion.isInvulnerable()); result.addProperty("health", companion.getHealth());
        result.addProperty("scale", companion.getScale()); result.addProperty("dimension", companion.level().dimension().identifier().toString());
        result.addProperty("proactive_guard",companion.proactiveGuard()); result.addProperty("protect_named",companion.protectNamed()); result.addProperty("active_hotbar",companion.inventory.activeSlot()+1);
        result.addProperty("guard_enabled",companion.guardEnabled()); result.addProperty("guard_radius",companion.guardRadius());
        result.addProperty("pursuit_radius",companion.combat.pursuitRadius());
        result.addProperty("recovery_count",companion.recovery.count());result.addProperty("last_recovery_reason",companion.recovery.reason());
        result.addProperty("resting",companion.isResting()); result.addProperty("waving",companion.isWaving());
        result.addProperty("selected_hotbar",companion.inventory.selected()+1);
        result.addProperty("work_slot",companion.inventory.workSlot());
        result.addProperty("positioned_seat",CompanionSeating.isPositioned(companion));
        result.add("work",companion.work.status()); result.add("fishing",companion.fishing.status());
        result.add("interaction",companion.interaction.status());
        result.add("travel",companion.travel.status());
        result.add("guide",companion.guide.status());
        var target=companion.getTarget();
        if(target!=null) { result.addProperty("guard_target",target.getUUID().toString()); result.addProperty("guard_target_name",target.getName().getString()); }
        result.addProperty("x",companion.getX()); result.addProperty("y",companion.getY()); result.addProperty("z",companion.getZ());
        if (brief) return result;
        JsonArray items=new JsonArray();
        for(int i=0;i<CompanionInventory.SIZE;i++) {
            var stack=companion.inventory.getItem(i); if(stack.isEmpty()) continue;
            JsonObject item=new JsonObject(); item.addProperty("slot",i); item.addProperty("count",stack.getCount());
            item.addProperty("item",BuiltInRegistries.ITEM.getKey(stack.getItem()).toString()); item.addProperty("name",stack.getHoverName().getString()); items.add(item);
        }
        result.add("inventory",items);
        result.addProperty("x", companion.getX()); result.addProperty("y", companion.getY()); result.addProperty("z", companion.getZ()); result.addProperty("speech", companion.speech());
        return result;
    }

    public static CompanionEntity existing(ServerPlayer player) {
        CompanionEntity c=live;
        if(c==null || c.isRemoved() || c.level()!=player.level()) throw new IllegalArgumentException("伙伴尚未加载到当前维度，请先召回伙伴。");
        return c;
    }

    public static void say(ServerPlayer player, String message) {
        CompanionEntity companion = live;
        if (companion != null) { companion.speak(message); companion.getLookControl().setLookAt(player, 30, 30); }
    }

    private static void remember(CompanionEntity companion) {
        if (companion.isRemoved() && companion.getRemovalReason() != Entity.RemovalReason.UNLOADED_TO_CHUNK) return;
        if (shared != null && !shared.entity.equals(companion.getUUID().toString())) return;
        String leader = companion.ownerId() == null ? null : companion.ownerId().toString();
        Record record = shared;
        String dimension = companion.level().dimension().identifier().toString();
        if (record != null && record.entity.equals(companion.getUUID().toString()) && record.dimension.equals(dimension)
            && record.x == companion.getX() && record.y == companion.getY() && record.z == companion.getZ()
            && Objects.equals(record.owner,leader) && Objects.equals(record.mode, companion.mode())) return;
        record = new Record(); record.owner = leader; record.entity = companion.getUUID().toString(); record.dimension = dimension;
        record.x = companion.getX(); record.y = companion.getY(); record.z = companion.getZ(); record.mode = companion.mode(); shared = record; dirty = true;
    }

    private static void save() {
        if (file == null) return;
        try {
            Files.createDirectories(file.getParent());
            Path temp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(temp, JSON.toJson(shared));
            try { Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
            catch (AtomicMoveNotSupportedException e) { Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING); }
            dirty = false;
        } catch (IOException e) { LoggerFactory.getLogger("ai_partner_bridge").error("Could not save companion index", e); }
    }
}
