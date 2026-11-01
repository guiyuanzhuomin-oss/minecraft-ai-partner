package local.aipartner.client;

import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.NativeImage;
import java.nio.file.Files;
import java.util.UUID;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.core.ClientAsset;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.PlayerModelType;
import net.minecraft.world.entity.player.PlayerSkin;
import org.slf4j.LoggerFactory;

/** Optional per-account local backup, used only while vanilla returns a default skin. */
public final class LocalSkinFallback {
    private static UUID owner;
    private static ClientAsset.Texture texture;
    private static PlayerModelType model;

    public static void load(Minecraft client) {
        var config = FabricLoader.getInstance().getConfigDir();
        var file = config.resolve("ai-partner-local-skin.json");
        var png = config.resolve("ai-partner-local-skin.png");
        if (!Files.isRegularFile(file) || !Files.isRegularFile(png)) return;
        try {
            var settings = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
            UUID id = UUID.fromString(settings.get("uuid").getAsString());
            var shape = PlayerModelType.byLegacyServicesName(settings.get("model").getAsString());
            NativeImage image;
            try (var stream = Files.newInputStream(png)) { image = NativeImage.read(stream); }
            if (image.getWidth() != 64 || image.getHeight() != 64) {
                image.close();
                throw new IllegalArgumentException("Expected a 64x64 skin");
            }
            var location = Identifier.parse("ai_partner_bridge:local_player_skin");
            texture = new ClientAsset.ResourceTexture(location);
            client.getTextureManager().register(texture.texturePath(), new DynamicTexture(() -> "AI partner cached player skin", image));
            owner = id; model = shape;
            LoggerFactory.getLogger("ai_partner_bridge").info("Local player skin backup ready");
        } catch (Exception e) {
            LoggerFactory.getLogger("ai_partner_bridge").warn("Could not load local player skin backup", e);
        }
    }

    public static PlayerSkin resolve(AbstractClientPlayer player, PlayerSkin original) {
        if (owner == null || !owner.equals(player.getUUID()) || texture == null) return original;
        if (!original.body().equals(DefaultPlayerSkin.get(player.getUUID()).body())) return original;
        return new PlayerSkin(texture, original.cape(), original.elytra(), model, false);
    }
}
