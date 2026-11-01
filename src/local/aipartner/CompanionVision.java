package local.aipartner;

import com.google.gson.JsonObject;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/** Client-free entry point: dedicated servers never load framebuffer classes. */
public final class CompanionVision {
    @FunctionalInterface public interface Provider {
        JsonObject capture(MinecraftServer server, UUID owner);
    }
    private static volatile Provider provider = (server, owner) -> {
        throw new IllegalStateException("Player framebuffer capture is unavailable on this server");
    };
    private CompanionVision() {}
    public static void install(Provider value) { provider = java.util.Objects.requireNonNull(value); }
    /** Invoke on the server thread; the provider never reads a ServerPlayer on the client. */
    public static JsonObject capture(ServerPlayer owner) {
        MinecraftServer server = owner.level().getServer();
        if (!server.isSameThread()) throw new IllegalStateException("Capture must be requested on the server thread");
        return provider.capture(server, owner.getUUID());
    }
}
