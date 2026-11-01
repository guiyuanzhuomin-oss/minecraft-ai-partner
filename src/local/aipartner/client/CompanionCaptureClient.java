package local.aipartner.client;

import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.NativeImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import local.aipartner.CompanionVision;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.server.MinecraftServer;

/** Reads Minecraft's completed framebuffer, including the active shader/resource packs. */
public final class CompanionCaptureClient {
    private static final AtomicBoolean busy = new AtomicBoolean();
    private static Frame frame;
    private record Frame(Object level, UUID owner, JsonObject metadata) {}
    private CompanionCaptureClient() {}

    public static void initialize() {
        LevelRenderEvents.END_MAIN.register(context -> {
            Minecraft c = Minecraft.getInstance();
            if (c.level == null || c.player == null || c.getCameraEntity() != c.player) { frame = null; return; }
            var camera = c.gameRenderer.mainCamera();
            JsonObject data = new JsonObject();
            data.addProperty("captured_at_ms", System.currentTimeMillis());
            data.addProperty("view", "player");
            data.addProperty("camera_mode", c.options.getCameraType().name().toLowerCase(java.util.Locale.ROOT));
            data.addProperty("dimension", c.level.dimension().identifier().toString());
            JsonObject pos = new JsonObject();
            pos.addProperty("x", camera.position().x); pos.addProperty("y", camera.position().y); pos.addProperty("z", camera.position().z);
            data.add("position", pos);
            data.addProperty("yaw", camera.yRot()); data.addProperty("pitch", camera.xRot());
            frame = new Frame(c.level, c.player.getUUID(), data);
        });
        CompanionVision.install(CompanionCaptureClient::capture);
    }

    private static JsonObject capture(MinecraftServer server, UUID owner) {
        Minecraft c = Minecraft.getInstance();
        // Never wait on the rendering thread: the GPU readback callback needs it to progress.
        if (c.isSameThread()) throw new IllegalStateException("Cannot block the rendering thread for capture");
        if (!busy.compareAndSet(false, true)) throw new IllegalStateException("A framebuffer capture is already pending");
        CompletableFuture<JsonObject> result = new CompletableFuture<>();
        c.execute(() -> {
            try {
                if (result.isDone()) return;
                if (c.getSingleplayerServer() != server || c.player == null || c.level == null || !c.player.getUUID().equals(owner))
                    throw new IllegalStateException("Capture requires the local singleplayer owner");
                Frame rendered = frame;
                if (c.gui.screen() != null || c.getCameraEntity() != c.player || rendered == null || rendered.level != c.level
                    || !rendered.owner.equals(owner) || System.currentTimeMillis()-rendered.metadata.get("captured_at_ms").getAsLong()>2000)
                    throw new IllegalStateException("No recent rendered player view is available");
                // Client tasks run before the next render. This is the previous completed frame,
                // with its END_MAIN camera/time snapshot, rather than the next tick's player pose.
                Screenshot.takeScreenshot(c.gameRenderer.mainRenderTarget(), image -> save(c, rendered, image, result));
            } catch (Throwable e) { result.completeExceptionally(e); }
        });
        try { return result.get(4, TimeUnit.SECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException("Capture interrupted", e); }
        catch (Exception e) { throw new IllegalStateException("Capture failed: " + e.getMessage(), e); }
        finally { result.cancel(false); busy.set(false); }
    }

    private static void save(Minecraft c, Frame rendered, NativeImage image, CompletableFuture<JsonObject> result) {
        try (image) {
            if (result.isDone()) return;
            int width = Math.min(960, image.getWidth());
            int height = Math.max(1, (int)Math.round(image.getHeight() * (double)width / image.getWidth()));
            Path dir = c.gameDirectory.toPath().resolve("config/ai-partner-frames");
            Files.createDirectories(dir);
            Path path = dir.resolve("frame-" + rendered.metadata.get("captured_at_ms").getAsLong() + "-" + UUID.randomUUID() + ".png");
            try (NativeImage scaled = new NativeImage(width, height, false)) {
                image.resizeSubRectTo(0, 0, image.getWidth(), image.getHeight(), scaled);
                scaled.writeToFile(path);
            }
            try (var files = Files.list(dir)) {
                var older = files.filter(p -> p.getFileName().toString().matches("frame-[0-9]+-[0-9a-f-]+\\.png"))
                    .sorted(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed()).skip(16).toList();
                for (Path old : older) Files.deleteIfExists(old);
            }
            JsonObject data = rendered.metadata.deepCopy();
            data.addProperty("path", path.toAbsolutePath().toString());
            data.addProperty("width", width); data.addProperty("height", height);
            if (!result.complete(data)) Files.deleteIfExists(path);
        } catch (Throwable e) { result.completeExceptionally(e); }
    }
}
