package local.aipartner.client;

import local.aipartner.CompanionEntity;
import local.aipartner.CompanionManager;
import local.aipartner.CompanionMenu;
import local.aipartner.BridgeMod;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.MenuScreens;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;

public final class PartnerClient implements ClientModInitializer {
    private static KeyMapping menu;
    private static KeyMapping focus;
    private static KeyMapping seat;
    private static KeyMapping stand;
    private static boolean useWasDown;

    @Override public void onInitializeClient() {
        EntityRendererRegistry.register(CompanionManager.TYPE, PartnerRenderer::new);
        CompanionFishingClient.initialize();
        CompanionCaptureClient.initialize();
        CompanionHostLifecycle.initialize();
        MenuScreens.register(CompanionMenu.TYPE,PartnerScreen::new);
        menu = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.ai_partner_bridge.menu", InputConstants.KEY_G, KeyMapping.Category.GAMEPLAY));
        focus = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.ai_partner_bridge.focus", InputConstants.KEY_H, KeyMapping.Category.GAMEPLAY));
        seat = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.ai_partner_bridge.seat", InputConstants.Type.MOUSE, InputConstants.MOUSE_BUTTON_5, KeyMapping.Category.GAMEPLAY));
        stand = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.ai_partner_bridge.stand", InputConstants.Type.MOUSE, InputConstants.MOUSE_BUTTON_4, KeyMapping.Category.GAMEPLAY));
        ClientLifecycleEvents.CLIENT_STARTED.register(client -> {
            // 0.2.0 used the old GLFW value, which means Scroll Lock in 26.3.
            if (menu.saveString().equals("key.keyboard.scroll.lock")) {
                menu.setKey(InputConstants.getKey("key.keyboard.g"));
                KeyMapping.resetMapping();
                client.options.save();
            }
            LocalSkinFallback.load(client);
        });
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> BridgeMod.shutdown());
        ClientTickEvents.START_CLIENT_TICK.register(client -> {
            boolean useDown = client.options.keyUse.isDown();
            boolean usePressed = useDown && !useWasDown;
            useWasDown = useDown;
            boolean menuPressed = false;
            while (menu.consumeClick()) menuPressed = true;
            boolean focusPressed=false;
            while (focus.consumeClick()) focusPressed=true;
            boolean seatPressed=false;
            while (seat.consumeClick()) seatPressed=true;
            boolean standPressed=false;
            while (stand.consumeClick()) standPressed=true;
            if (client.player == null || client.getConnection() == null || client.gui.screen() != null) return;
            // Mouse events enqueue one click on press, never one action per held tick.
            // Consume both queues before checking the screen so UI clicks cannot leak into play.
            if (seatPressed || standPressed) {
                boolean shift = client.player.isShiftKeyDown();
                client.getConnection().sendCommand("伙伴 " + (seatPressed ? (shift ? "carry" : "sit_at") : (shift ? "drop" : "stand")));
                return;
            }
            if(focusPressed) client.getConnection().sendCommand("伙伴 look");
            // Run before vanilla's Quick Actions (also G by default) consumes the press.
            if (menuPressed) {
                if (menu.same(client.options.keyQuickActions)) {
                    while (client.options.keyQuickActions.consumeClick()) { }
                }
                client.getConnection().sendCommand("伙伴 menu");
                return;
            }
            // Drop from any aim direction, including an empty hand pointed at air.
            // A held pickup click must not immediately become a second, drop click.
            if (client.player.isShiftKeyDown() && usePressed
                && client.player.getPassengers().stream().anyMatch(e -> e instanceof CompanionEntity companion && companion.belongsTo(client.player))) {
                while (client.options.keyUse.consumeClick()) { }
                client.options.keyUse.setDown(false);
                client.getConnection().sendCommand("伙伴 drop");
            }
        });
    }
}
