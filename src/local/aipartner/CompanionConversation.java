package local.aipartner;

import com.google.gson.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.Supplier;

/** Server-thread ordered conversation inputs and idempotent mutations. No chat text is code. */
public final class CompanionConversation {
    private static volatile String session = "", world = "";
    private static final Map<UUID,Long> epochs = new HashMap<>();
    private record Receipt(String operation, JsonObject args, JsonObject result) {}
    private static final LinkedHashMap<String,Receipt> receipts = new LinkedHashMap<>();
    private CompanionConversation() {}
    public static void start(MinecraftServer server) {
        session = UUID.randomUUID().toString();
        try {
            String root = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().toString().toLowerCase(Locale.ROOT);
            world = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(root.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) { throw new IllegalStateException("Cannot identify world",e); }
        epochs.clear(); receipts.clear();
    }
    public static String sessionId() { return session; }
    public static String worldId() { return world; }
    public static JsonObject state() { JsonObject j=new JsonObject(); j.addProperty("session_id",session);j.addProperty("world_id",world);return j; }
    public static long epoch(ServerPlayer p) { return epochs.getOrDefault(p.getUUID(),0L); }
    public static boolean isOwner(ServerPlayer p) {
        var s=p.level().getServer(); var profile=s.getSingleplayerProfile();
        return s.isSingleplayer() && profile!=null && profile.id().equals(p.getUUID());
    }
    public static String urgentAction(String text) {
        String t=text.strip().replaceFirst("(?iu)^@(伙伴|Codex)\\s*[:：,，]?\\s*","").strip();
        t=t.replaceFirst("[。！!？?]+$","").strip();
        return switch(t.toLowerCase(Locale.ROOT)) {
            case "stop","停下","停止" -> "stay";
            case "回来" -> "come";
            case "跟我", "跟着我", "跟我走", "follow me" -> "follow";
            case "带我去" -> "guide";
            case "别攻击","别打了" -> "guard_off";
            default -> "";
        };
    }
    /** Called once for every real player chat, never for companion/system output. */
    public static String playerMessage(ServerPlayer p,String text) {
        epochs.put(p.getUUID(),epoch(p)+1);

        String action=urgentAction(text);
        if(action.equals("guide")) {
            CompanionPlaces.announce(p,"guide","");
            return action;
        }
        if(!action.isEmpty()) {
            // cancel before mode change; casual messages intentionally leave local work alone.
            CompanionManager.control(p,action,null);
            if(action.equals("come")) CompanionManager.control(p,"follow",null);
        }
        return action;
    }
    public static JsonObject mutate(ServerPlayer p,String operation,JsonObject args,Supplier<JsonObject> action) {
        boolean guarded=args.has("expected_epoch")||args.has("session_id")||args.has("request_id");
        if(!guarded)return action.get();
        if(!args.has("expected_epoch")||!args.has("session_id")||!args.has("request_id"))throw new IllegalArgumentException("Conversation guard requires expected_epoch, session_id and request_id");
        String supplied=str(args,"session_id"), id=str(args,"request_id");
        if(!session.equals(supplied))throw new IllegalArgumentException("stale_session: world session changed");
        if(id.isBlank()||id.length()>200)throw new IllegalArgumentException("request_id must contain 1..200 characters");
        JsonElement e=args.get("expected_epoch");
        if(!e.isJsonPrimitive()||!e.getAsJsonPrimitive().isNumber())throw new IllegalArgumentException("expected_epoch must be a nonnegative integer");
        double n=e.getAsDouble();
        if(!Double.isFinite(n)||n<0||n!=Math.rint(n)||n>Long.MAX_VALUE)throw new IllegalArgumentException("expected_epoch must be a nonnegative integer");
        if(e.getAsLong()!=epoch(p))throw new IllegalArgumentException("stale_epoch: player sent a newer message");
        if(!isOwner(p))throw new IllegalArgumentException("Conversation requests require the singleplayer owner");
        String key=p.getUUID()+":"+id;
        Receipt cached=receipts.get(key);
        if(cached!=null) {
            if(!cached.operation.equals(operation)||!cached.args.equals(args))throw new IllegalArgumentException("request_id already used for different arguments");
            JsonObject copy=cached.result.deepCopy();copy.addProperty("deduplicated",true);return copy;
        }
        JsonObject result=action.get();
        // Commands may partially mutate the world even if their final branch fails.
        if(operation.equals("execute_command")||operation.equals("companion_menu")||!result.has("ok")||result.get("ok").getAsBoolean()) {
            receipts.put(key,new Receipt(operation,args.deepCopy(),result.deepCopy()));
            while(receipts.size()>256)receipts.remove(receipts.keySet().iterator().next());
        }
        return result;
    }
    private static String str(JsonObject args,String k) {
        var v=args.get(k);if(!v.isJsonPrimitive()||!v.getAsJsonPrimitive().isString())throw new IllegalArgumentException(k+" must be a string");return v.getAsString();
    }
}
