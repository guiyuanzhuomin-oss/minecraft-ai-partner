package local.aipartner;

import com.google.gson.*;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.clock.WorldClocks;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** All world access is performed on the server thread; HTTP never touches world objects. */
public final class BridgeMod implements ModInitializer {
    private static BridgeMod instance;
    private static final Logger LOG = LoggerFactory.getLogger("ai_partner_bridge");
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private volatile MinecraftServer game;
    private Config config;
    private HttpServer http;
    private ExecutorService workers;
    private final ArrayDeque<JsonObject> chat = new ArrayDeque<>();
    private long sequence;
    private final AtomicInteger pending = new AtomicInteger();

    private static final class Config {
        int port = 8766;
        String token;
        boolean allowActions = true;
        boolean allowDedicatedServer = false;
    }

    @Override public void onInitialize() {
        instance = this;
        CompanionManager.register();
        ExplosionProtection.register();
        try {
            Path file = FabricLoader.getInstance().getConfigDir().resolve("ai-partner-bridge.json");
            if (Files.exists(file)) {
                config = JSON.fromJson(Files.readString(file), Config.class);
            } else {
                config = new Config();
                byte[] bytes = new byte[32];
                new SecureRandom().nextBytes(bytes);
                config.token = HexFormat.of().formatHex(bytes);
                Files.createDirectories(file.getParent());
                Files.writeString(file, JSON.toJson(config), StandardOpenOption.CREATE_NEW);
            }
            if (config == null || config.port < 1024 || config.port > 65535 || config.token == null || config.token.length() < 32)
                throw new IOException("Invalid bridge configuration");
            CompanionManager.allowDedicated = config.allowDedicatedServer;
            http = HttpServer.create(new InetSocketAddress("127.0.0.1", config.port), 8);
            workers = Executors.newFixedThreadPool(4, r -> {
                Thread t = new Thread(r, "AI-partner-HTTP");
                t.setDaemon(true);
                return t;
            });
            http.setExecutor(workers);
            http.createContext("/api/", this::handle);
            http.start();
            ServerLifecycleEvents.SERVER_STARTED.register(server -> {
                if (server.isDedicatedServer() && !config.allowDedicatedServer) {
                    LOG.warn("Dedicated server bridge disabled in configuration");
                    return;
                }
                synchronized (chat) { chat.clear(); }
                CompanionConversation.start(server);
                game = server;
                LOG.info("AI partner connected to world; localhost:{}", config.port);
            });
            ServerLifecycleEvents.SERVER_STOPPING.register(server -> { if (game == server) game = null; });
            ServerLifecycleEvents.SERVER_STOPPED.register(server -> { if (server.isDedicatedServer()) shutdown(); });
            ServerMessageEvents.CHAT_MESSAGE.register((message, player, bound) -> {
                if (game != null) {
                    String action = "";
                    try { action = CompanionConversation.playerMessage(player, message.signedContent()); }
                    catch (IllegalArgumentException e) { action = "failed: " + e.getMessage(); }
                    recordChat(player.getName().getString(), message.signedContent(), "player", player, action);
                }
            });
            Runtime.getRuntime().addShutdownHook(new Thread(BridgeMod::shutdown, "AI-partner-shutdown"));
            LOG.info("AI partner local API ready at 127.0.0.1:{}; enter a world to connect", config.port);
        } catch (Exception e) {
            if (http != null) http.stop(0);
            if (workers != null) workers.shutdownNow();
            LOG.error("AI partner bridge could not start; gameplay remains available", e);
        }
    }

    public static synchronized void shutdown() {
        if (instance == null) return;
        instance.game = null;
        if (instance.http != null) { instance.http.stop(0); instance.http = null; }
        if (instance.workers != null) { instance.workers.shutdownNow(); instance.workers = null; }
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            byte[] supplied = (auth == null ? "" : auth).getBytes(StandardCharsets.UTF_8);
            byte[] expected = ("Bearer " + config.token).getBytes(StandardCharsets.UTF_8);
            if (!MessageDigest.isEqual(supplied, expected)) { respond(exchange, 401, error("Authentication required")); return; }
            if (!exchange.getRequestMethod().equals("POST")) { respond(exchange, 405, error("Use POST")); return; }
            byte[] body = exchange.getRequestBody().readNBytes(262145);
            if (body.length > 262144) { respond(exchange, 413, error("Request too large")); return; }
            JsonElement parsed = JsonParser.parseString(new String(body, StandardCharsets.UTF_8));
            if (!parsed.isJsonObject()) throw new IllegalArgumentException("Expected a JSON object");
            JsonObject args = parsed.getAsJsonObject();
            String operation = exchange.getRequestURI().getPath().substring("/api/".length());
            if (operation.equals("status")) {
                JsonObject status = new JsonObject();
                status.addProperty("ok", true);
                CompanionConversation.state().entrySet().forEach(e -> status.add(e.getKey(),e.getValue()));
                status.addProperty("bridge_version", "0.11.0");
                status.addProperty("minecraft_version", "26.3");
                status.addProperty("world_connected", game != null);
                status.addProperty("allow_actions", config.allowActions);
                status.addProperty("note", game == null ? "Enter a singleplayer world" : "World available; use get_state");
                respond(exchange, 200, status);
                return;
            }
            MinecraftServer server = game;
            if (server == null) { respond(exchange, 409, error("No world connected. Enter a singleplayer world.")); return; }
            if (pending.incrementAndGet() > 8) {
                pending.decrementAndGet();
                respond(exchange, 429, error("Bridge busy"));
                return;
            }
            CompletableFuture<JsonObject> future = new CompletableFuture<>();
            try {
                server.execute(() -> {
                    // A request timed out during pause must never execute later after unpausing.
                    synchronized (future) {
                        if (future.isDone()) return;
                        try {
                            if (game != server) throw new IllegalArgumentException("World changed; retry");
                            future.complete(dispatch(server, operation, args));
                        } catch (Exception e) { future.completeExceptionally(e); }
                    }
                });
                try { respond(exchange, 200, future.get(8, TimeUnit.SECONDS)); }
                catch (TimeoutException e) {
                    synchronized (future) {
                        if (!future.isDone()) future.completeExceptionally(e);
                    }
                    respond(exchange, 504, error("World did not respond in time. Unpause Minecraft and retry; do not retry an action blindly."));
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause();
                    if (cause instanceof IllegalArgumentException) respond(exchange, 400, error(cause.getMessage()));
                    else { LOG.warn("Bridge operation failed: {}", operation, cause); respond(exchange, 500, error("Game operation failed; see latest.log")); }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    synchronized (future) { future.cancel(false); }
                    respond(exchange, 503, error("Bridge interrupted"));
                }
            } finally { pending.decrementAndGet(); }
        } catch (IllegalArgumentException | JsonParseException e) {
            respond(exchange, 400, error("Invalid request: " + e.getMessage()));
        } finally { exchange.close(); }
    }

    private JsonObject dispatch(MinecraftServer server, String op, JsonObject args) {
        if ((args.has("expected_epoch") || args.has("session_id") || args.has("request_id")) && Set.of("say", "set_time", "set_weather", "teleport", "give_item", "companion_control", "companion_task", "execute_command", "companion_motion", "companion_interact", "companion_menu", "companion_places", "set_explosion_protection").contains(op))
            return CompanionConversation.mutate(selectPlayer(server,args),op,args,() -> dispatchUnchecked(server,op,args));
        return dispatchUnchecked(server,op,args);
    }

    private JsonObject dispatchUnchecked(MinecraftServer server, String op, JsonObject args) {
        Set<String> mutations = Set.of("say", "set_time", "set_weather", "teleport", "give_item", "companion_control", "companion_task", "execute_command", "companion_motion", "companion_interact", "companion_menu", "companion_places", "set_explosion_protection");
        if (mutations.contains(op) && !config.allowActions) throw new IllegalArgumentException("Actions disabled in bridge configuration");
        JsonObject result = new JsonObject();
        result.addProperty("ok", true);
        CompanionConversation.state().entrySet().forEach(e -> result.add(e.getKey(),e.getValue()));
        if (op.equals("get_state")) {
            JsonArray players = new JsonArray();
            for (ServerPlayer player : server.getPlayerList().getPlayers()) players.add(playerState(player));
            result.add("players", players);
            JsonArray worlds = new JsonArray();
            for (ServerLevel level : server.getAllLevels()) {
                JsonObject world = new JsonObject();
                world.addProperty("dimension", level.dimension().identifier().toString());
                world.addProperty("clock_ticks", level.getDefaultClockTime());
                world.addProperty("raining", level.isRaining());
                world.addProperty("thundering", level.isThundering());
                worlds.add(world);
            }
            result.add("worlds", worlds);
            result.add("explosion_protection", ExplosionProtection.status(server));
            return result;
        }
        if (op.equals("set_explosion_protection")) {
            String action = string(args, "action", "");
            if (!Set.of("on", "off").contains(action)) throw new IllegalArgumentException("action must be on or off");
            ExplosionProtection.setEnabled(server, action.equals("on"));
            result.add("explosion_protection", ExplosionProtection.status(server));
            return result;
        }
        if (op.equals("get_chat")) {
            long after = args.has("after_sequence") ? args.get("after_sequence").getAsLong() : 0;
            JsonArray messages = new JsonArray();
            synchronized (chat) {
                for (JsonObject message : chat) if (message.get("sequence").getAsLong() > after) messages.add(message.deepCopy());
                result.addProperty("latest_sequence", sequence);
            }
            result.add("messages", messages);
            return result;
        }
        if (op.equals("set_time")) {
            long ticks = integer(args, "ticks", 0, 0, Integer.MAX_VALUE);
            var clock = server.registryAccess().lookupOrThrow(Registries.WORLD_CLOCK).getOrThrow(WorldClocks.OVERWORLD);
            server.clockManager().setTotalTicks(clock, ticks);
            server.forceGameTimeSynchronization();
            result.addProperty("overworld_clock_ticks", ticks);
            return result;
        }
        if (op.equals("set_weather")) {
            String weather = string(args, "weather", "clear");
            if (!Set.of("clear", "rain", "thunder").contains(weather)) throw new IllegalArgumentException("weather must be clear, rain or thunder");
            int ticks = integer(args, "duration_seconds", 600, 1, 86400) * 20;
            server.setWeatherParameters(weather.equals("clear") ? ticks : 0, weather.equals("clear") ? 0 : ticks, !weather.equals("clear"), weather.equals("thunder"));
            result.addProperty("weather", weather);
            result.addProperty("duration_seconds", ticks / 20);
            return result;
        }
        if (!Set.of("get_inventory", "inspect_nearby", "say", "teleport", "give_item", "companion_status", "companion_control", "companion_observe", "companion_task", "get_focus", "companion_capture", "execute_command", "companion_motion", "companion_interact", "companion_menu", "companion_places", "companion_atlas").contains(op)) throw new IllegalArgumentException("Unknown operation");
        ServerPlayer player = selectPlayer(server, args);
        result.addProperty("player", player.getName().getString());
        result.addProperty("conversation_epoch", CompanionConversation.epoch(player));
        switch (op) {
            case "companion_atlas" -> result.add("places",CompanionPlaces.read(player,string(args,"view","discoveries"),string(args,"name","")));
            case "companion_places" -> result.addProperty("message",CompanionPlaces.change(player,string(args,"action",""),
                string(args,"name",""),string(args,"source","current"),string(args,"discovery_id","")));
            case "companion_interact" -> result.add("interaction",CompanionManager.existing(player).interaction.start(player,args));
            case "companion_menu" -> {
                try {result.add("menu",CompanionManager.existing(player).interaction.menu(args));}
                catch(Exception e){result.addProperty("ok",false);result.addProperty("error",e.getMessage());}
            }
            case "execute_command" -> {
                JsonObject executed = CompanionCommands.execute(player, string(args,"command",""), string(args,"actor","player"));
                executed.entrySet().forEach(entry -> result.add(entry.getKey(),entry.getValue()));
            }
            case "companion_motion" -> {
                CompanionEntity companion = CompanionManager.existing(player);
                String action = string(args,"action","");
                if (action.equals("jump")) {
                    companion.cancelActivities("主人要求跳跃");
                    companion.combat.stop();
                    companion.setResting(false);
                    companion.travel.jump();
                } else companion.travel.setPace(action);
                result.add("travel",companion.travel.status());
            }
            case "companion_capture" -> {
                if (!CompanionConversation.isOwner(player)) throw new IllegalArgumentException("Capture requires the local singleplayer owner");
                result.add("capture", CompanionVision.capture(player));
            }
            case "get_focus" -> result.add("focus",FocusContext.state(player));
            case "companion_status" -> result.add("companion", CompanionManager.state(player,args.has("brief") && args.get("brief").getAsBoolean()));
            case "companion_observe" -> {
                var c=CompanionManager.existing(player);
                result.add("observation",CompanionObservation.read(c,integer(args,"radius",8,1,16),integer(args,"limit",32,1,64)));
                result.add("companion",CompanionManager.state(player));
            }
            case "companion_task" -> {
                var c=CompanionManager.existing(player); String action=string(args,"action","");
                if(!Set.of("mine","chop","farm","collect","fill_water","fill_lava","fish","feed","cancel").contains(action)) throw new IllegalArgumentException("Unknown work action");
                if(action.equals("cancel")) {c.cancelActivities("主人取消任务"); result.add("companion",CompanionManager.state(player)); break;}
                if(c.isCarried()) throw new IllegalArgumentException("请先放下伙伴。");
                BlockPos target=null;
                if(args.has("x") || args.has("y") || args.has("z")) target=new BlockPos(integer(args,"x",0,-29999984,29999984),integer(args,"y",0,-2048,2048),integer(args,"z",0,-29999984,29999984));
                if(target!=null && !(args.has("x") && args.has("y") && args.has("z"))) throw new IllegalArgumentException("坐标必须同时包含 x、y、z。");
                if(target==null && !Set.of("feed","collect").contains(action)) throw new IllegalArgumentException("请先观察伙伴周围或读取 H 标记，再提供明确目标坐标。");
                if(target==null) target=c.blockPosition();
                if(!c.level().hasChunkAt(target) || !c.level().isInsideBuildHeight(target) || c.distanceToSqr(net.minecraft.world.phys.Vec3.atCenterOf(target))>32*32) throw new IllegalArgumentException("目标必须位于伙伴 32 格内的已加载区域。");
                int radius=integer(args,"radius",6,1,16),count=integer(args,"count",1,1,64);
                c.cancelActivities("收到新任务"); c.requestedBy(player);
                if(action.equals("fish")) {c.fishing.start(target,count); result.add("task",c.fishing.status());}
                else result.add("task",c.work.start(player,action,target,radius,count,string(args,"filter",""),string(args,"entity_uuid","")));
            }
            case "companion_control" -> {
                String action = string(args, "action", "");
                net.minecraft.world.phys.Vec3 target = null;
                if (action.equals("move_to")) target = new net.minecraft.world.phys.Vec3(number(args, "x", -29999984, 29999984), number(args, "y", -2048, 2048), number(args, "z", -29999984, 29999984));
                Integer guardRadius=args.has("guard_radius") ? integer(args,"guard_radius",12,4,24) : null;
                Integer hotbar=args.has("hotbar_slot") ? integer(args,"hotbar_slot",1,1,9) : null;
                CompanionEntity companion = CompanionManager.control(player, action, target);
                result.addProperty("pending", companion == null);
                if (companion != null && guardRadius != null) companion.setGuardRadius(guardRadius);
                if (companion != null && hotbar != null) companion.inventory.select(hotbar-1);
                result.add("companion", CompanionManager.state(player));
            }
            case "get_inventory" -> {
                JsonArray items = new JsonArray();
                Inventory inventory = player.getInventory();
                for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
                    ItemStack stack = inventory.getItem(slot);
                    if (!stack.isEmpty()) { JsonObject item = itemState(stack); item.addProperty("slot", slot); items.add(item); }
                }
                result.add("items", items);
            }
            case "inspect_nearby" -> inspectNearby(player, args, result);
            case "say" -> {
                String message = string(args, "message", "");
                if (message.isBlank() || message.length() > 2000) throw new IllegalArgumentException("message must contain 1..2000 characters");
                player.sendSystemMessage(Component.literal("[Codex] " + message));
                CompanionManager.say(player, message);
                recordChat("Codex", message, "companion", player, "");
                result.addProperty("response_to_epoch", CompanionConversation.epoch(player));
                if(args.has("request_id")) result.add("request_id",args.get("request_id").deepCopy());
                result.addProperty("sent", true);
            }
            case "give_item" -> {
                Identifier id = Identifier.parse(string(args, "item", ""));
                if (!BuiltInRegistries.ITEM.containsKey(id)) throw new IllegalArgumentException("Unknown item: " + id);
                Item item = BuiltInRegistries.ITEM.getValue(id);
                int requested = integer(args, "count", 1, 1, 2304);
                ItemStack stack = new ItemStack(item, requested);
                if (stack.isEmpty()) throw new IllegalArgumentException("Cannot give an empty item");
                player.getInventory().add(stack);
                player.containerMenu.broadcastChanges();
                result.addProperty("item", id.toString());
                result.addProperty("inserted", requested - stack.getCount());
                result.addProperty("not_inserted", stack.getCount());
            }
            case "teleport" -> {
                double x = number(args, "x", -29999984, 29999984);
                double y = number(args, "y", -2048, 2048);
                double z = number(args, "z", -29999984, 29999984);
                ServerLevel target = player.level();
                String dimension = string(args, "dimension", target.dimension().identifier().toString());
                boolean found = false;
                for (ServerLevel level : server.getAllLevels()) if (level.dimension().identifier().toString().equals(dimension)) { target = level; found = true; break; }
                if (!found) throw new IllegalArgumentException("Unknown dimension");
                BlockPos pos = BlockPos.containing(x, y, z);
                if (!target.isInsideBuildHeight(pos) || !target.getWorldBorder().isWithinBounds(pos)) throw new IllegalArgumentException("Destination outside world bounds");
                boolean moved = player.teleportTo(target, x, y, z, Set.of(), player.getYRot(), player.getXRot(), false);
                if (!moved) throw new IllegalArgumentException("Teleport refused by the game");
                player.fallDistance = 0;
                result.add("state", playerState(player));
            }
        }
        return result;
    }

    private ServerPlayer selectPlayer(MinecraftServer server, JsonObject args) {
        String name = string(args, "player", "");
        List<ServerPlayer> players = server.getPlayerList().getPlayers();
        if (!name.isEmpty()) {
            for (ServerPlayer player : players) if (player.getName().getString().equalsIgnoreCase(name)) return player;
            throw new IllegalArgumentException("Player not found: " + name);
        }
        if (args.has("expected_epoch") && name.isEmpty()) for (var p:players) if (CompanionConversation.isOwner(p)) return p;
        if (players.size() != 1) throw new IllegalArgumentException(players.isEmpty() ? "No player has entered the world" : "Multiple players connected; specify player name");
        return players.getFirst();
    }

    private JsonObject playerState(ServerPlayer player) {
        JsonObject result = position(player);
        result.addProperty("name", player.getName().getString());
        result.addProperty("uuid", player.getUUID().toString());
        result.addProperty("conversation_epoch", CompanionConversation.epoch(player));
        result.addProperty("conversation_owner", CompanionConversation.isOwner(player));
        result.addProperty("dimension", player.level().dimension().identifier().toString());
        result.addProperty("game_mode", player.gameMode().getName());
        result.addProperty("health", player.getHealth());
        result.addProperty("food", player.getFoodData().getFoodLevel());
        result.addProperty("yaw", player.getYRot());
        result.addProperty("pitch", player.getXRot());
        result.addProperty("experience_level", player.experienceLevel);
        result.addProperty("biome", player.level().getBiome(player.blockPosition()).unwrapKey().map(k -> k.identifier().toString()).orElse("unknown"));
        result.add("main_hand", itemState(player.getMainHandItem()));
        result.add("focus",FocusContext.state(player));
        var from = player.getEyePosition();
        var hit = player.level().clip(new ClipContext(from, from.add(player.getViewVector(1).scale(6)), ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
        if (hit.getType() == HitResult.Type.BLOCK) {
            JsonObject block = blockState(player.level(), hit.getBlockPos());
            result.add("looking_at_block", block);
        }
        return result;
    }

    private void inspectNearby(ServerPlayer player, JsonObject args, JsonObject result) {
        int radius = integer(args, "radius", 4, 1, 8);
        int limit = integer(args, "block_limit", 128, 1, 256);
        ServerLevel level = player.level();
        JsonArray entities = new JsonArray();
        for (Entity entity : level.getEntities(player, player.getBoundingBox().inflate(radius * 2), Entity::isAlive)) {
            if (entities.size() == 64) break;
            JsonObject entry = position(entity);
            entry.addProperty("type", BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString());
            entry.addProperty("name", entity.getName().getString());
            entry.addProperty("uuid", entity.getUUID().toString());
            entities.add(entry);
        }
        JsonArray blocks = new JsonArray();
        Map<String, Integer> counts = new TreeMap<>();
        BlockPos center = player.blockPosition();
        int skipped = 0;
        // Nearest shell first: a bounded result still describes the blocks closest to the player.
        for (int shell = 0; shell <= radius; shell++) {
            for (int dx = -shell; dx <= shell; dx++) for (int dy = -shell; dy <= shell; dy++) for (int dz = -shell; dz <= shell; dz++) {
                if (Math.max(Math.abs(dx), Math.max(Math.abs(dy), Math.abs(dz))) != shell) continue;
                BlockPos pos = center.offset(dx, dy, dz);
                if (!level.isInsideBuildHeight(pos) || !level.hasChunkAt(pos)) { skipped++; continue; }
                var state = level.getBlockState(pos);
                if (state.isAir()) continue;
                String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
                counts.merge(id, 1, Integer::sum);
                if (blocks.size() < limit) blocks.add(blockState(level, pos));
            }
        }
        result.addProperty("dimension", level.dimension().identifier().toString());
        result.addProperty("block_radius", radius);
        result.addProperty("entity_radius", radius * 2);
        result.addProperty("skipped_unloaded_or_out_of_bounds", skipped);
        result.add("entities", entities);
        result.add("blocks", blocks);
        result.add("block_counts", JSON.toJsonTree(counts));
        result.addProperty("blocks_truncated", counts.values().stream().mapToInt(Integer::intValue).sum() > blocks.size());
    }

    private JsonObject blockState(ServerLevel level, BlockPos pos) {
        JsonObject block = new JsonObject();
        block.addProperty("x", pos.getX()); block.addProperty("y", pos.getY()); block.addProperty("z", pos.getZ());
        block.addProperty("block", BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).getBlock()).toString());
        return block;
    }

    private JsonObject position(Entity entity) {
        JsonObject result = new JsonObject();
        result.addProperty("x", entity.getX()); result.addProperty("y", entity.getY()); result.addProperty("z", entity.getZ());
        return result;
    }

    private JsonObject itemState(ItemStack stack) {
        JsonObject result = new JsonObject();
        result.addProperty("item", BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
        result.addProperty("count", stack.getCount());
        result.addProperty("name", stack.getDisplayName().getString());
        return result;
    }

    private void recordChat(String sender, String text, String source, ServerPlayer player, String localAction) {
        synchronized (chat) {
            JsonObject entry = new JsonObject();
            entry.addProperty("sequence", ++sequence);
            CompanionConversation.state().entrySet().forEach(e -> entry.add(e.getKey(),e.getValue()));
            entry.addProperty("sender_uuid", source.equals("player") ? player.getUUID().toString() : "");
            entry.addProperty("owner_uuid", player.getUUID().toString());
            entry.addProperty("epoch", CompanionConversation.epoch(player));
            entry.addProperty("conversation_input", source.equals("player") && CompanionConversation.isOwner(player));
            if(!localAction.isEmpty())entry.addProperty("local_action",localAction);
            entry.addProperty("timestamp_ms", System.currentTimeMillis());
            entry.addProperty("sender", sender); entry.addProperty("text", text); entry.addProperty("source", source);
            chat.addLast(entry);
            while (chat.size() > 100) chat.removeFirst();
        }
    }

    private static String string(JsonObject args, String key, String fallback) {
        if (!args.has(key)) return fallback;
        JsonElement value = args.get(key);
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) throw new IllegalArgumentException(key + " must be a string");
        return value.getAsString();
    }

    private static int integer(JsonObject args, String key, int fallback, int min, int max) {
        if (!args.has(key)) return fallback;
        double value = number(args, key, min, max);
        if (value != Math.rint(value)) throw new IllegalArgumentException(key + " must be an integer");
        return (int) value;
    }

    private static double number(JsonObject args, String key, double min, double max) {
        if (!args.has(key) || !args.get(key).isJsonPrimitive() || !args.getAsJsonPrimitive(key).isNumber()) throw new IllegalArgumentException("Missing numeric " + key);
        double value = args.get(key).getAsDouble();
        if (!Double.isFinite(value) || value < min || value > max) throw new IllegalArgumentException(key + " is outside allowed bounds");
        return value;
    }

    private static JsonObject error(String message) {
        JsonObject result = new JsonObject(); result.addProperty("ok", false); result.addProperty("error", message); return result;
    }

    private static void respond(HttpExchange exchange, int status, JsonObject body) throws IOException {
        byte[] bytes = JSON.toJson(body).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }
}
