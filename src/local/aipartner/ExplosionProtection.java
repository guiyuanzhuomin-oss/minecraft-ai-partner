package local.aipartner;

import com.google.gson.*;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.LoggerFactory;
import java.io.IOException;
import java.nio.file.*;

/** World-local settings; explosions still produce effects, knockback and living damage. */
public final class ExplosionProtection {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private record State(MinecraftServer server, Path file, boolean enabled) { }
    private static volatile State active;

    public static void register() {
        ServerLifecycleEvents.SERVER_STARTING.register(server -> {
            Path file = server.getWorldPath(LevelResource.ROOT).resolve("data/ai_partner_bridge/world-protection.json");
            boolean enabled = false;
            if (Files.exists(file)) {
                try {
                    JsonObject value = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
                    JsonElement setting = value.get("explosion_protection");
                    if (setting == null || !setting.isJsonPrimitive() || !setting.getAsJsonPrimitive().isBoolean())
                        throw new IOException("explosion_protection must be a boolean");
                    enabled = setting.getAsBoolean();
                } catch (Exception e) {
                    // A damaged protection file must not silently expose an already protected world.
                    enabled = true;
                    LoggerFactory.getLogger("ai_partner_bridge").error("Invalid world protection settings; protecting terrain until corrected", e);
                }
            }
            active = new State(server, file, enabled);
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            State state = active;
            if (state != null && state.server == server) active = null;
        });
    }

    public static boolean protectsBlocks(ServerLevel level) {
        State state = active;
        return state != null && state.server == level.getServer() && state.enabled;
    }

    public static void setEnabled(MinecraftServer server, boolean enabled) {
        State state = requireState(server);
        JsonObject settings = new JsonObject();
        settings.addProperty("explosion_protection", enabled);
        try {
            Files.createDirectories(state.file.getParent());
            Path temporary = state.file.resolveSibling(state.file.getFileName() + ".tmp");
            Files.writeString(temporary, JSON.toJson(settings) + "\n");
            try { Files.move(temporary, state.file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException e) { Files.move(temporary, state.file, StandardCopyOption.REPLACE_EXISTING); }
        } catch (IOException e) { throw new IllegalStateException("Could not save explosion protection", e); }
        active = new State(server, state.file, enabled);
    }

    public static JsonObject status(MinecraftServer server) {
        State state = requireState(server);
        JsonObject result = new JsonObject();
        result.addProperty("enabled", state.enabled);
        result.addProperty("scope", "all_dimensions_in_this_world");
        result.addProperty("living_entity_damage", "vanilla");
        result.addProperty("explosion_fire", state.enabled ? "prevented" : "vanilla");
        return result;
    }

    private static State requireState(MinecraftServer server) {
        State state = active;
        if (state == null || state.server != server) throw new IllegalArgumentException("World protection is not ready");
        return state;
    }
}
