package net.minecraft.client.gui.screens;
import net.minecraft.client.gui.screens.inventory.MenuAccess;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MenuType;
/** Compile-only signatures of members made public by Fabric's menu API.
 * Never packaged or placed on the game's runtime classpath. */
public class MenuScreens {
    public interface ScreenConstructor<T extends AbstractContainerMenu,U extends Screen & MenuAccess<T>> {
        U create(T menu,Inventory inventory,Component title);
    }
    public static <T extends AbstractContainerMenu,U extends Screen & MenuAccess<T>> void register(MenuType<T> type,ScreenConstructor<T,U> factory) {
        throw new UnsupportedOperationException("Compile-only Fabric access-widened API");
    }
}
