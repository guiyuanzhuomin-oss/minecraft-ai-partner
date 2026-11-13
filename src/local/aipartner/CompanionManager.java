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

/** Owns one companion per player and a persistent index, including companions in unloaded chunks. */
public final class CompanionManager {
    public static final ResourceKey<EntityType<?>> KEY = ResourceKey.create(Registries.ENTITY_TYPE, Identifier.parse("ai_partner_bridge:codex"));
    public static final EntityType<CompanionEntity> TYPE = Registry.register(BuiltInRegistries.ENTITY_TYPE, KEY,
        EntityType.Builder.<CompanionEntity>of(CompanionEntity::new, MobCategory.CREATURE).sized(0.6f, 1.8f)
            .eyeHeight(1.62f).fireImmune().noLootTable().clientTrackingRange(10).updateInterval(1).build(KEY));
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Map<UUID, CompanionEntity> LIVE = new HashMap<>();
    private static final Map<UUID, Record> INDEX = new HashMap<>();
    private static final Map<UUID, Integer> RETRY_AFTER = new HashMap<>();
    private static final Map<UUID, String> PENDING = new HashMap<>();
    private static final Map<UUID, Forced> FORCED = new HashMap<>();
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
            active = server; LIVE.clear(); INDEX.clear(); RETRY_AFTER.clear(); PENDING.clear(); FORCED.clear(); FocusContext.clear(); ticks = 0;
            file = server.getWorldPath(LevelResource.ROOT).resolve("data/ai_partner_bridge/companions.json");
            if (Files.exists(file)) {
                try {
                    Record[] records = JSON.fromJson(Files.readString(file), Record[].class);
                    if (records != null) for (Record record : records) INDEX.put(UUID.fromString(record.owner), record);
                } catch (Exception e) { throw new IllegalStateException("Cannot read companion index; refusing to create duplicates", e); }
            }
            for (ServerLevel level : server.getAllLevels()) for (Entity entity : level.getAllEntities()) if (entity instanceof CompanionEntity companion) loaded(companion);
        });
        ServerEntityEvents.ENTITY_LOAD.register((entity, level) -> { if (active == level.getServer() && entity instanceof CompanionEntity companion) loaded(companion); });
        ServerEntityEvents.ENTITY_UNLOAD.register((entity, level) -> {
            if (entity instanceof CompanionEntity companion && companion.ownerId() != null && LIVE.get(companion.ownerId()) == companion) {
                companion.interaction.cancel("伙伴区块卸载");
                remember(companion); LIVE.remove(companion.ownerId());
            }
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (active != server) return;
            ticks++;
            if (ticks % 20 == 0) {
                for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                    if (!player.isAlive()) continue;
                    UUID owner = player.getUUID();
                    Record record = INDEX.get(owner);
                    // A parked companion stays in its saved chunk until explicitly requested.
                    if (!LIVE.containsKey(owner) && record != null && record.mode != null
                        && record.mode != CompanionEntity.FOLLOW && !FORCED.containsKey(owner) && !PENDING.containsKey(owner)) continue;
                    CompanionEntity companion = ensure(player);
                    if (companion != null) {
                        String action = PENDING.remove(owner);
                        if (action != null) companion = control(player, action, null);
                        if (companion.mode() == CompanionEntity.FOLLOW
                            && (companion.level() != player.level() || companion.distanceToSqr(player) > 32 * 32)) recall(player, companion);
                        companion = LIVE.get(owner); // Cross-dimension teleport creates a new Java entity instance.
                        if (companion != null && !companion.isRemoved()) {
                            remember(companion);
                            if (companion.mode() != CompanionEntity.FOLLOW
                                || companion.level() == player.level() && companion.distanceToSqr(player) <= 32 * 32) releaseLoading(owner);
                        }
                    }
                }
                for (var entry : List.copyOf(FORCED.entrySet())) if (ticks - entry.getValue().since >= 200 && !inventoryKeepsLoaded(entry.getKey(),entry.getValue())) {
                    releaseLoading(entry.getKey()); RETRY_AFTER.put(entry.getKey(), ticks + 100);
                    LoggerFactory.getLogger("ai_partner_bridge").warn("Companion recovery still waiting for {}; preserving saved entity and inventory", entry.getKey());
                }
            }
            if (ticks % 100 == 0 && dirty) save();
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            if (active != server) return;
            ServerPlayer player = handler.player;
            FocusContext.remove(player.getUUID());
            CompanionEntity companion = LIVE.get(player.getUUID());
            if (companion != null && companion.isCarried()) companion.releaseForUnload(player);
            if (companion != null) remember(companion);
            PENDING.remove(player.getUUID()); RETRY_AFTER.remove(player.getUUID()); releaseLoading(player.getUUID(),true);
            if (dirty) save();
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            if (active != server) return;
            for (CompanionEntity companion : List.copyOf(LIVE.values())) {
                ServerPlayer owner = companion.owner();
                if (companion.isCarried() && owner != null) companion.releaseForUnload(owner);
                remember(companion);
            }
            save();
            for (UUID owner : List.copyOf(FORCED.keySet())) releaseLoading(owner,true);
            FORCED.clear(); active = null;
        });
        CommandRegistrationCallback.EVENT.register((dispatcher, access, selection) -> {
            for (String name : List.of("伙伴", "partner")) {
                var root = Commands.literal(name).executes(context -> {
                    context.getSource().getPlayerOrException().sendSystemMessage(Component.literal("Codex：右键打开菜单，蹲下右键抱起/放下，G 打开伙伴菜单。"));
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
                dispatcher.register(root);
            }
        });
    }

    private static void loaded(CompanionEntity companion) {
        UUID owner = companion.ownerId();
        if (owner == null) return;
        Record expected = INDEX.get(owner);
        CompanionEntity existing = LIVE.get(owner);
        if (expected != null && !expected.entity.equals(companion.getUUID().toString()) || existing != null && existing != companion && !existing.isRemoved() && !existing.getUUID().equals(companion.getUUID())) {
            companion.discard(); return;
        }
        if (existing != null && existing != companion && !existing.isRemoved()) existing.discard();
        LIVE.put(owner, companion); remember(companion);
        // Keep the source chunk loaded until the server tick has recalled the entity.
        // Loading callbacks run while entity storage is still registering the entity.
        RETRY_AFTER.remove(owner);
    }

    private static boolean inventoryKeepsLoaded(UUID owner,Forced forced) {
        ServerPlayer player=active==null?null:active.getPlayerList().getPlayer(owner);
        CompanionEntity companion=LIVE.get(owner);
        return player!=null&&player.isAlive()&&companion!=null&&!companion.isRemoved()
            &&player.containerMenu instanceof CompanionMenu menu&&menu.views(companion)
            &&companion.level()==forced.level&&companion.chunkPosition().x()==forced.x
            &&companion.chunkPosition().z()==forced.z;
    }

    public static void holdInventory(ServerPlayer player,CompanionEntity companion) {
        if(!(player.containerMenu instanceof CompanionMenu menu)||!menu.views(companion)||!companion.belongsTo(player))return;
        keepLoaded(player.getUUID(),(ServerLevel)companion.level(),companion.chunkPosition().x(),companion.chunkPosition().z());
    }

    private static void keepLoaded(UUID owner,ServerLevel level,int cx,int cz) {
        Forced previous=FORCED.get(owner);
        if(previous!=null&&previous.level==level&&previous.x==cx&&previous.z==cz)return;
        releaseLoading(owner,true);
        boolean shared=FORCED.values().stream().anyMatch(f->f.level==level&&f.x==cx&&f.z==cz&&f.owned);
        boolean owned=shared||!level.getForceLoadedChunks().contains(ChunkPos.pack(cx,cz));
        FORCED.put(owner,new Forced(level,cx,cz,ticks,owned));
        if(owned)level.setChunkForced(cx,cz,true);
    }

    private static void releaseLoading(UUID owner) { releaseLoading(owner,false); }
    private static void releaseLoading(UUID owner,boolean force) {
        Forced pending=FORCED.get(owner);
        if(!force&&pending!=null&&inventoryKeepsLoaded(owner,pending))return;
        Forced forced = FORCED.remove(owner);
        if (forced == null || !forced.owned) return;
        boolean shared = FORCED.values().stream().anyMatch(f -> f.level == forced.level && f.x == forced.x && f.z == forced.z);
        if (!shared) forced.level.setChunkForced(forced.x, forced.z, false);
    }

    public static CompanionEntity ensure(ServerPlayer player) {
        if (active != player.level().getServer()) throw new IllegalArgumentException("Companion is not enabled for this world");
        UUID owner = player.getUUID();
        CompanionEntity companion = LIVE.get(owner);
        if (companion != null && !companion.isRemoved()) return companion;
        Record record = INDEX.get(owner);
        if (record != null) {
            for (ServerLevel level : active.getAllLevels()) {
                Entity known = level.getEntity(UUID.fromString(record.entity));
                if (known instanceof CompanionEntity found) { loaded(found); return found; }
            }
            if (ticks < RETRY_AFTER.getOrDefault(owner, 0)) return null;
            for (ServerLevel level : active.getAllLevels()) if (level.dimension().identifier().toString().equals(record.dimension)) {
                int cx = (int) Math.floor(record.x / 16), cz = (int) Math.floor(record.z / 16);
                keepLoaded(owner,level,cx,cz);
                level.getChunk(cx, cz);
                CompanionEntity restored = LIVE.get(owner);
                return restored != null && !restored.isRemoved() ? restored : null;
            }
            // Never replace a saved entity with an empty one just because loading is slow.
            return null;
        }
        companion = TYPE.create(player.level(), EntitySpawnReason.COMMAND);
        if (companion == null) throw new IllegalArgumentException("Could not create Codex");
        companion.setOwner(owner);
        Vec3 pos = safePosition(player);
        companion.setPos(pos); companion.setYRot(player.getYRot());
        if (!player.level().addFreshEntity(companion)) throw new IllegalArgumentException("Could not add Codex to world");
        LIVE.put(owner, companion); remember(companion); save();
        return companion;
    }

    public static CompanionEntity control(ServerPlayer player, String action, Vec3 target) {
        CompanionEntity companion = ensure(player);
        if (companion == null) {
            if (action.equals("come") || action.equals("follow") || action.equals("menu")) { PENDING.put(player.getUUID(), action); return null; }
            throw new IllegalArgumentException("伙伴正在加载，请稍候；可用 /伙伴 come 在加载后自动召回。");
        }
        PENDING.remove(player.getUUID());
        if (Set.of("follow", "stay", "come", "sit", "sit_at", "stand", "move_to", "cancel").contains(action)) companion.cancelActivities("收到新的伙伴控制指令");
        switch (action) {
            case "follow" -> {
                companion.setMode(CompanionEntity.FOLLOW);
                if (companion.level() != player.level() || companion.distanceToSqr(player) > 32 * 32) recall(player, companion);
            }
            case "stay" -> companion.setMode(CompanionEntity.STAY);
            case "come" -> { if (companion.isCarried()) companion.releaseForUnload(player); else recall(player, companion); }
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
        CompanionEntity current = LIVE.get(player.getUUID());
        if (current != null && !current.isRemoved()) { remember(current); releaseLoading(player.getUUID()); }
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
        CompanionEntity current = LIVE.get(player.getUUID());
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

    public static JsonObject state(ServerPlayer player) {
        CompanionEntity companion = LIVE.get(player.getUUID());
        JsonObject result = new JsonObject(); result.addProperty("available", companion != null && !companion.isRemoved());
        result.addProperty("loading", FORCED.containsKey(player.getUUID()));
        if (PENDING.containsKey(player.getUUID())) result.addProperty("pending_action", PENDING.get(player.getUUID()));
        if (companion == null || companion.isRemoved()) return result;
        result.addProperty("uuid", companion.getUUID().toString()); result.addProperty("owner", player.getName().getString());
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
        var target=companion.getTarget();
        if(target!=null) { result.addProperty("guard_target",target.getUUID().toString()); result.addProperty("guard_target_name",target.getName().getString()); }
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
        CompanionEntity c=LIVE.get(player.getUUID());
        if(c==null || c.isRemoved() || c.level()!=player.level()) throw new IllegalArgumentException("伙伴尚未加载到当前维度，请先召回伙伴。");
        return c;
    }

    public static void say(ServerPlayer player, String message) {
        CompanionEntity companion = ensure(player);
        if (companion != null) { companion.speak(message); companion.getLookControl().setLookAt(player, 30, 30); }
    }

    private static void remember(CompanionEntity companion) {
        if (companion.isRemoved() && companion.getRemovalReason() != Entity.RemovalReason.UNLOADED_TO_CHUNK) return;
        UUID owner = companion.ownerId(); if (owner == null) return;
        Record record = INDEX.get(owner);
        String dimension = companion.level().dimension().identifier().toString();
        if (record != null && record.entity.equals(companion.getUUID().toString()) && record.dimension.equals(dimension)
            && record.x == companion.getX() && record.y == companion.getY() && record.z == companion.getZ()
            && Objects.equals(record.mode, companion.mode())) return;
        record = new Record(); record.owner = owner.toString(); record.entity = companion.getUUID().toString(); record.dimension = dimension;
        record.x = companion.getX(); record.y = companion.getY(); record.z = companion.getZ(); record.mode = companion.mode(); INDEX.put(owner, record); dirty = true;
    }

    private static void save() {
        if (file == null) return;
        try {
            Files.createDirectories(file.getParent());
            Path temp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(temp, JSON.toJson(INDEX.values()));
            try { Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
            catch (AtomicMoveNotSupportedException e) { Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING); }
            dirty = false;
        } catch (IOException e) { LoggerFactory.getLogger("ai_partner_bridge").error("Could not save companion index", e); }
    }
}
