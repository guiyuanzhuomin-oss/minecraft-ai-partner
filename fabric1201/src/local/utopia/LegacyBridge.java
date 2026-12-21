package local.utopia;
import com.google.gson.*;
import com.sun.net.httpserver.*;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.entity.*;
import net.minecraft.registry.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.command.CommandOutput;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.*;
import net.minecraft.util.math.*;
import org.slf4j.LoggerFactory;

final class LegacyBridge {
    private static final org.slf4j.Logger LOG=LoggerFactory.getLogger("ai_partner_bridge");
    private static final Gson JSON=new Gson();
    private static class Config { int port=8767;String token=UUID.randomUUID().toString()+UUID.randomUUID();boolean allowActions=true,allowDedicatedServer=false; }
    private final Partner p;
    private Config config;
    private HttpServer http;
    private ExecutorService workers;
    private volatile MinecraftServer game;
    private volatile String session="",world="";
    private int sequence;
    private final AtomicInteger pending=new AtomicInteger();
    private final ArrayDeque<JsonObject> chat=new ArrayDeque<>();
    private final Map<UUID,Integer> epochs=new HashMap<>();
    private record Receipt(String operation,JsonObject args,JsonObject result){}
    private final LinkedHashMap<String,Receipt> receipts=new LinkedHashMap<>();
    private boolean dispatching;
    LegacyBridge(Partner p){this.p=p;}
    void open(MinecraftServer s){
        try{
            Path file=FabricLoader.getInstance().getConfigDir().resolve("ai-partner-bridge.json");
            if(Files.exists(file))config=JSON.fromJson(Files.readString(file),Config.class);
            else {config=new Config();Files.writeString(file,JSON.toJson(config),StandardOpenOption.CREATE_NEW);}
            if(s.isDedicated()&&!config.allowDedicatedServer)return;
            if(config.token==null||config.token.length()<32||config.port<1024||config.port>65535)throw new IOException("Invalid bridge config");
            session=UUID.randomUUID().toString();world=UUID.nameUUIDFromBytes(s.getSavePath(WorldSavePath.ROOT).toAbsolutePath().normalize().toString().getBytes(StandardCharsets.UTF_8)).toString();
            game=s;sequence=0;epochs.clear();chat.clear();receipts.clear();
            http=HttpServer.create(new InetSocketAddress("127.0.0.1",config.port),8);
            workers=Executors.newFixedThreadPool(3);http.setExecutor(workers);http.createContext("/api/",this::handle);http.start();
        }catch(Exception e){close();LOG.error("Could not start local companion bridge",e);}
    }
    void close(){game=null;if(http!=null){http.stop(0);http=null;}if(workers!=null){workers.shutdownNow();workers=null;}}
    void record(ServerPlayerEntity player,String text,String local){
        if(game==null)return;epochs.merge(player.getUuid(),1,Integer::sum);addChat(player,text,local,true);
    }
    void localControl(ServerPlayerEntity player) {
        if(!dispatching)record(player,"[手动操作伙伴]","manual");
    }
    private void addChat(ServerPlayerEntity player,String text,String local,boolean input){
        var o=new JsonObject();o.addProperty("sequence",++sequence);o.addProperty("epoch",epochs.getOrDefault(player.getUuid(),0));
        o.addProperty("sender_uuid",input?player.getUuidAsString():"");o.addProperty("sender",input?player.getGameProfile().getName():"Codex");
        o.addProperty("source",input?"player":"companion");o.addProperty("text",text);o.addProperty("timestamp_ms",System.currentTimeMillis());
        o.addProperty("conversation_input",input&&game.isHost(player.getGameProfile()));if(!local.isEmpty())o.addProperty("local_action",local);
        chat.add(o);while(chat.size()>100)chat.removeFirst();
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
                status.addProperty("session_id",session);
                status.addProperty("bridge_version", FabricLoader.getInstance().getModContainer("ai_partner_bridge").orElseThrow().getMetadata().getVersion().getFriendlyString());
                status.addProperty("minecraft_version", "1.20.1");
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


    private static final Set<String> READ=Set.of("get_chat","get_state","get_focus","companion_status","get_inventory","companion_atlas","companion_observe","inspect_nearby","companion_capture");
    private JsonObject dispatch(MinecraftServer server,String op,JsonObject a) {
        dispatching=true;
        try {return dispatchAction(server,op,a);}
        finally {dispatching=false;}
    }
    private JsonObject dispatchAction(MinecraftServer server,String op,JsonObject a) {
        var out=new JsonObject();out.addProperty("ok",true);out.addProperty("session_id",session);out.addProperty("world_id",world);
        var players=server.getPlayerManager().getPlayerList().stream().filter(e->!(e instanceof carpet.patches.EntityPlayerMPFake)).toList();
        if(op.equals("get_state")){var rows=new JsonArray();for(var pl:players)rows.add(playerState(pl));out.add("players",rows);
            var worlds=new JsonArray();for(var w:server.getWorlds()){var row=new JsonObject();row.addProperty("dimension",Places.dim(w));row.addProperty("clock_ticks",w.getTimeOfDay());worlds.add(row);}out.add("worlds",worlds);out.addProperty("minecraft_version","1.20.1");return out;}
        if(op.equals("get_chat")){var rows=new JsonArray();long after=a.has("after_sequence")?a.get("after_sequence").getAsLong():0;for(var m:chat)if(m.get("sequence").getAsLong()>after)rows.add(m);out.add("messages",rows);out.addProperty("latest_sequence",sequence);return out;}
        boolean guarded=a.has("session_id")||a.has("expected_epoch")||a.has("request_id");
        String name=string(a,"player","");
        var player=players.stream().filter(e->name.isEmpty()?(players.size()==1||guarded&&server.isHost(e.getGameProfile())):e.getGameProfile().getName().equalsIgnoreCase(name)).findFirst().orElseThrow(()->new IllegalArgumentException("请指定在线玩家。"));
        int epoch=epochs.getOrDefault(player.getUuid(),0);String key="";
        if(guarded){
            if(!session.equals(string(a,"session_id",""))||integer(a,"expected_epoch",-1,0,Integer.MAX_VALUE)!=epoch||!server.isHost(player.getGameProfile()))throw new IllegalArgumentException("stale_epoch: 回合已改变。");
            String id=string(a,"request_id","");if(id.isBlank()||id.length()>200)throw new IllegalArgumentException("无效请求编号。");key=player.getUuid()+":"+id;
            var old=receipts.get(key);if(old!=null){if(!old.operation.equals(op)||!old.args.equals(a))throw new IllegalArgumentException("编号已用于另一动作。");return old.result.deepCopy();}
        }
        if(!READ.contains(op)&&!config.allowActions)throw new IllegalArgumentException("游戏桥接操作已关闭。");
        out.addProperty("conversation_epoch",epoch);out.addProperty("player",player.getGameProfile().getName());
        String act=string(a,"action","");
        switch(op){
            case "companion_status" -> out.add("companion",status(a.has("brief")&&a.get("brief").getAsBoolean()));
            case "get_focus" -> out.add("focus",p.places.focusState(player));
            case "get_inventory" -> out.add("items",inventory(player));
            case "companion_control" -> {
                if(act.equals("move_to")){p.requireAvailable();if(p.bot.hasVehicle())throw new IllegalArgumentException("请先放下伙伴或下船。");Vec3d goal=new Vec3d(number(a,"x",-30000000,30000000),number(a,"y",-2048,2048),number(a,"z",-30000000,30000000));if(p.bot.squaredDistanceTo(goal)>4096 || !p.bot.getWorld().isChunkLoaded(BlockPos.ofFloored(goal)))throw new IllegalArgumentException("目的地限64格内已加载区域。");p.stop();p.destination=goal;}
                else if(!act.equals("configure"))out.addProperty("message",p.control(player,act));else p.requireBot();
                if(a.has("hotbar_slot")){int slot=integer(a,"hotbar_slot",1,1,9)-1;p.endCombat();p.actions.cancel();p.bot.getInventory().selectedSlot=slot;}
                if(a.has("guard_radius"))p.setRadius(integer(a,"guard_radius",16,4,24));
                out.add("companion",status(true));
            }
            case "say" -> {String msg=string(a,"message","");if(msg.isBlank()||msg.length()>2000)throw new IllegalArgumentException("发言长度无效。");player.sendMessage(Text.literal("[Codex] "+msg));
                addChat(player,msg,"",false);out.addProperty("sent",true);}
            case "companion_motion" -> {p.requireBot();if(act.equals("jump"))p.pack().start(carpet.helpers.EntityPlayerActionPack.ActionType.JUMP,carpet.helpers.EntityPlayerActionPack.Action.once());
                else if(Set.of("walk","sprint","auto").contains(act))p.walking.pace=act;else throw new IllegalArgumentException("未知速度。");out.addProperty("pace",p.walking.pace);}
            case "companion_task","companion_interact" -> out.add(op.equals("companion_task")?"task":"interaction",p.actions.start(player,a,op.equals("companion_task")));
            case "companion_menu" -> out.add("menu",p.actions.menu(a));
            case "companion_places" -> {String n=string(a,"name","");String message=switch(act){
                case "guide" -> p.places.start(player,n,string(a,"discovery_id",""));
                case "name","clear" -> {if(act.equals("name")&&n.isBlank())throw new IllegalArgumentException("请提供箱名。");yield p.places.name(player,act.equals("clear")?"":n,string(a,"source","current").equals("pinned"));}
                case "forget" -> {var b=p.places.book("chests");if(!b.contains(n))throw new IllegalArgumentException("无该箱名。");b.remove(n);p.identity.markDirty();yield "已忘记。";}
                default -> throw new IllegalArgumentException("未知地点操作。");};out.addProperty("message",message);}
            case "companion_atlas" -> out.add("places",p.places.list(player.getServerWorld(),string(a,"view","discoveries"),string(a,"name","")));
            case "companion_observe","inspect_nearby" -> {
                var e=player;if(op.equals("companion_observe")){p.requireBot();e=p.bot;}
                int radius=integer(a,"radius",8,1,16),limit=integer(a,"limit",32,1,64);
                var data=new JsonObject();data.add("position",Places.pos(e.getPos()));data.add("looking_at",Places.focus(e));var blocks=new JsonArray();var nearby=new JsonArray();
                for(BlockPos at:BlockPos.iterateOutwards(e.getBlockPos(),radius,radius,radius)){
                    if(!at.isWithinDistance(e.getBlockPos(),radius)||!e.getWorld().isChunkLoaded(at))continue;
                    var st=e.getWorld().getBlockState(at);if(st.isAir()||!(st.hasBlockEntity()||st.getBlock() instanceof net.minecraft.block.CropBlock||st.getBlock() instanceof net.minecraft.block.FarmlandBlock||st.isIn(net.minecraft.registry.tag.BlockTags.LOGS)||!st.getFluidState().isEmpty()||Places.block(e.getServerWorld(),at).endsWith("_ore"))||!Places.visible(e,at))continue;
                    var row=Places.pos(Vec3d.of(at));row.addProperty("block",Places.block(e.getServerWorld(),at));blocks.add(row);if(blocks.size()>=limit)break;}
                for(var other:e.getWorld().getOtherEntities(e,e.getBoundingBox().expand(radius))){if(!e.canSee(other))continue;var row=Places.pos(other.getPos());row.addProperty("type",Registries.ENTITY_TYPE.getId(other.getType()).toString());row.addProperty("uuid",other.getUuidAsString());nearby.add(row);if(nearby.size()>=limit)break;}
                data.add("visible_entities",nearby);data.add("visible_blocks",blocks);out.add("observation",data);
            }
            case "companion_capture" -> {if(!server.isHost(player.getGameProfile())||capture==null)throw new IllegalArgumentException("没有本机玩家画面。");out.add("capture",capture.apply(player.getUuid()));}
            case "execute_command" -> {
                String line=string(a,"command","").strip();if(line.startsWith("/"))line=line.substring(1);
                if(line.isBlank()||line.length()>32767||line.contains("\n")||line.contains("\r"))throw new IllegalArgumentException("请提供一条游戏指令。");
                var actor=player;if("companion".equals(string(a,"actor","player"))){p.requireBot();actor=p.bot;}
                var messages=new JsonArray();var source=actor.getCommandSource().withOutput(new CommandOutput(){
                    public void sendMessage(Text t){if(messages.size()<16)messages.add(t.getString().substring(0,Math.min(256,t.getString().length())));}
                    public boolean shouldReceiveFeedback(){return true;}public boolean shouldTrackOutput(){return true;}public boolean shouldBroadcastConsoleToOps(){return false;}
                });
                if(server.isHost(player.getGameProfile()))source=source.withLevel(4);
                int value=server.getCommandManager().executeWithPrefix(source,line);out.addProperty("result",value);out.add("messages",messages);
            }
            default -> throw new IllegalArgumentException("此版本未实现操作："+op);
        }
        if(guarded&&!READ.contains(op)){
            receipts.put(key,new Receipt(op,a.deepCopy(),out.deepCopy()));if(receipts.size()>256)receipts.remove(receipts.keySet().iterator().next());
        }
        return out;
    }
    static java.util.function.Function<UUID,JsonObject> capture;
    private JsonObject playerState(ServerPlayerEntity e){
        var o=Places.pos(e.getPos());o.addProperty("name",e.getGameProfile().getName());o.addProperty("uuid",e.getUuidAsString());o.addProperty("health",e.getHealth());
        o.addProperty("food",e.getHungerManager().getFoodLevel());o.addProperty("dimension",Places.dim(e.getServerWorld()));o.addProperty("game_mode",e.interactionManager.getGameMode().getName());
        o.addProperty("conversation_epoch",epochs.getOrDefault(e.getUuid(),0));o.addProperty("conversation_owner",game.isHost(e.getGameProfile()));o.add("main_hand",PlayerActions.stack(e.getMainHandStack()));return o;
    }
    private JsonArray inventory(ServerPlayerEntity e){
        var items=new JsonArray();
        int size=e==p.bot?BagStorage.END:e.getInventory().size();
        for(int i=0;i<size;i++){
            var st=e==p.bot?p.stack(i):e.getInventory().getStack(i);
            if(st.isEmpty())continue;
            var item=PlayerActions.stack(st);item.addProperty("slot",i);items.add(item);
        }
        return items;
    }
    private JsonObject status(boolean brief){
        var o=p.bot==null?new JsonObject():Places.pos(p.bot.getPos());o.addProperty("available",p.bot!=null);if(p.bot==null)return o;
        o.addProperty("uuid",p.bot.getUuidAsString());o.addProperty("name",p.bot.getGameProfile().getName());o.addProperty("mode",p.following?"follow":"stay");o.addProperty("carried",Partner.held(p.bot));
        if(p.leader()!=null)o.addProperty("leader",p.leader().getGameProfile().getName());o.addProperty("resting",p.sitting);o.addProperty("invincible",p.bot.isInvulnerable());o.addProperty("guard_enabled",p.identity.guard);
        o.addProperty("guard_radius",p.identity.radius);o.addProperty("proactive_guard",p.identity.proactive);o.addProperty("protect_named",p.identity.protectNamed);
        o.addProperty("attract_aggro",p.identity.attract);
        o.addProperty("sneaking",p.bot.isSneaking());o.addProperty("active_hotbar",p.bot.getInventory().selectedSlot+1);
        o.addProperty("in_boat",p.bot.getVehicle() instanceof net.minecraft.entity.vehicle.BoatEntity);
        o.addProperty("activity",p.activity.name().toLowerCase(Locale.ROOT));o.addProperty("movement_reason",p.movementReason);
        o.addProperty("dimension",Places.dim(p.bot.getServerWorld()));o.add("work",p.actions.status(true));o.add("interaction",p.actions.status(false));var g=new JsonObject();g.addProperty("active",p.places.active());o.add("guide",g);
        if(!brief){
            o.add("inventory",inventory(p.bot));var gear=new JsonArray();var slots=PackEquipment.slots(p.bot);
            for(int i=0;i<slots.size();i++) {
                var slot=slots.get(i);if(slot.getStack().isEmpty())continue;
                var item=PlayerActions.stack(slot.getStack());var label=PackEquipment.name(slot,i);
                item.addProperty("name",label.name().getString());item.addProperty("address",label.address());
                item.addProperty("equipment_slot",i);gear.add(item);
            }
            o.add("equipment",gear);
        }
        return o;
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
