package local.aipartner;

import net.fabricmc.fabric.api.menu.v1.ExtendedMenuType;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.*;
import net.minecraft.world.item.ItemStack;

public final class CompanionMenu extends AbstractContainerMenu {
    public static final MenuType<CompanionMenu> TYPE = Registry.register(BuiltInRegistries.MENU,
        Identifier.parse("ai_partner_bridge:companion"), new ExtendedMenuType<CompanionMenu,Integer>(CompanionMenu::client, ByteBufCodecs.VAR_INT));
    private final CompanionEntity companion;
    private final Container inventory;
    private final ContainerData data;
    public final int entityId;
    public static void register() { }
    private static CompanionMenu client(int id, Inventory player, int entityId) {
        return new CompanionMenu(id, player, null, entityId);
    }
    public CompanionMenu(int id, Inventory player, CompanionEntity companion, int entityId) {
        super(TYPE, id); this.companion=companion; this.entityId=entityId;
        inventory=companion == null ? new SimpleContainer(CompanionInventory.SIZE) : companion.inventory;
        data=companion == null ? new SimpleContainerData(7) : new ContainerData() {
            public int get(int n) { return switch(n) { case 0 -> companion.guardEnabled()?1:0; case 1 -> companion.guardRadius(); case 2 -> companion.inventory.selected(); case 3 -> companion.isResting()?1:0; case 4 -> companion.isCarried()?1:0; case 5 -> companion.proactiveGuard()?1:0; case 6 -> companion.protectNamed()?1:0; default -> 0; }; }
            public void set(int n, int value) { }
            public int getCount() { return 7; }
        };
        for (int i=0;i<27;i++) addSlot(new Slot(inventory,i,8+(i%9)*18,50+(i/9)*18));
        for (int i=0;i<9;i++) addSlot(new Slot(inventory,27+i,8+i*18,112));
        for (int i=0;i<5;i++) {
            final int gear=i;
            addSlot(new Slot(inventory,36+i,8+i*34,24) {
                @Override public boolean mayPlace(ItemStack stack) {
                    if (gear==4) return true;
                    var eq=stack.get(DataComponents.EQUIPPABLE);
                    return eq != null && eq.slot()==CompanionInventory.GEAR[gear];
                }
                @Override public int getMaxStackSize() { return gear==4 ? super.getMaxStackSize() : 1; }
            });
        }
        addStandardInventorySlots(player,8,148);
        addDataSlots(data);
    }
    public int setting(int index) { return data.get(index); }
    public boolean views(CompanionEntity entity) { return companion==entity; }
    @Override public boolean stillValid(Player player) { return companion == null || inventory.stillValid(player); }
    @Override public boolean clickMenuButton(Player player, int id) {
        if (companion==null || !(player instanceof ServerPlayer owner) || !stillValid(player)) return false;
        if (id>=20 && id<=28) { companion.inventory.select(id-20); broadcastChanges(); return true; }
        try { switch (id) {
            case 0 -> companion.setGuardEnabled(!companion.guardEnabled());
            case 1 -> companion.setGuardRadius(switch(companion.guardRadius()) { case 8->12; case 12->16; case 16->24; default->8; });
            case 2 -> CompanionManager.control(owner,"follow",null);
            case 3 -> companion.setMode(CompanionEntity.STAY);
            case 4 -> companion.setResting(!companion.isResting());
            case 5 -> companion.wave();
            case 6 -> { if(companion.isCarried()) companion.release(owner); else companion.carry(owner); }
            case 7 -> CompanionManager.control(owner,"come",null);
            case 8 -> companion.setProactiveGuard(!companion.proactiveGuard());
            case 9 -> companion.setProtectNamed(!companion.protectNamed());
            default -> { return false; }
        } } catch(IllegalArgumentException e) { player.sendSystemMessage(net.minecraft.network.chat.Component.literal(e.getMessage())); return false; }
        broadcastChanges(); return true;
    }
    @Override public ItemStack quickMoveStack(Player player, int index) {
        if (index<0 || index>=slots.size() || !stillValid(player)) return ItemStack.EMPTY;
        Slot slot=slots.get(index); if(!slot.hasItem()) return ItemStack.EMPTY;
        ItemStack stack=slot.getItem(), before=stack.copy();
        if(index<41) { if(!moveItemStackTo(stack,41,slots.size(),true)) return ItemStack.EMPTY; }
        else {
            boolean equipped=false;
            for(int i=36;i<40;i++) if(!slots.get(i).hasItem() && slots.get(i).mayPlace(stack)) {
                equipped=moveItemStackTo(stack,i,i+1,false); if(equipped) break;
            }
            if(!equipped && !moveItemStackTo(stack,0,36,false)) return ItemStack.EMPTY;
        }
        if(stack.isEmpty()) slot.setByPlayer(ItemStack.EMPTY); else slot.setChanged();
        inventory.setChanged(); slot.onTake(player,stack); return before;
    }
}
