package local.utopia;

import net.fabricmc.fabric.api.screenhandler.v1.ScreenHandlerRegistry;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.inventory.Inventory;
import net.minecraft.inventory.SimpleInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.*;
import net.minecraft.screen.slot.Slot;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;

public final class PartnerBag extends ScreenHandler {
    static final ScreenHandlerType<PartnerBag> TYPE = ScreenHandlerRegistry.registerSimple(
        new Identifier("ai_partner_bridge", "companion"), PartnerBag::new);
    static void register() {}
    private final Partner partner;
    private final ServerPlayerEntity subject;
    private final PropertyDelegate settings;
    private static final int SETTINGS = 8;
    private static final int PARTNER_SLOTS = 41;

    private PartnerBag(int id, PlayerInventory viewer) { this(id, viewer, null); }

    PartnerBag(int id, PlayerInventory viewer, Partner partner) {
        super(TYPE, id);
        this.partner = partner;
        subject = partner == null ? null : partner.bot;
        Inventory items = subject == null ? new SimpleInventory(PARTNER_SLOTS) : subject.getInventory();
        for (int i = 0; i < 27; i++) addSlot(new Slot(items, 9+i, 8+i%9*18, 50+i/9*18));
        for (int i = 0; i < 9; i++) addSlot(new Slot(items, i, 8+i*18, 112));
        // PlayerInventory stores boots first. The screen shows helmet first.
        for (int i = 0; i < 5; i++) {
            int index = i == 4 ? 40 : 39-i;
            addSlot(new Slot(items, index, 8+i*34, 24) {
                @Override public boolean canInsert(ItemStack stack) {
                    if (index == 40) return true;
                    EquipmentSlot gear = LivingEntity.getPreferredEquipmentSlot(stack);
                    return gear.getType() == EquipmentSlot.Type.ARMOR && gear.getEntitySlotId() == index-36;
                }
                @Override public int getMaxItemCount() { return index == 40 ? super.getMaxItemCount() : 1; }
            });
        }
        for (int i=0; i<27; i++) addSlot(new Slot(viewer, i+9, 8+i%9*18, 152+i/9*18));
        for (int i=0; i<9; i++) addSlot(new Slot(viewer, i, 8+i*18, 210));
        settings = partner == null ? new ArrayPropertyDelegate(SETTINGS) : new PropertyDelegate() {
            public int size() { return SETTINGS; }
            public void set(int key, int value) {}
            public int get(int key) {
                return switch (key) {
                    case 0 -> partner.identity.guard ? 1 : 0;
                    case 1 -> partner.identity.radius;
                    case 2 -> subject.getInventory().selectedSlot;
                    case 3 -> partner.sitting || subject.getVehicle() instanceof net.minecraft.entity.vehicle.BoatEntity ? 1 : 0;
                    case 4 -> subject.getVehicle() instanceof PlayerEntity ? 1 : 0;
                    case 5 -> partner.identity.proactive ? 1 : 0;
                    case 6 -> partner.identity.protectNamed ? 1 : 0;
                    case 7 -> partner.manualSneak ? 1 : 0;
                    default -> 0;
                };
            }
        };
        addProperties(settings);
    }
    int setting(int index) { return settings.get(index); }
    boolean views(ServerPlayerEntity entity) { return subject == entity; }
    @Override public boolean canUse(PlayerEntity viewer) {
        return partner == null || subject == partner.bot && !subject.isRemoved() && !viewer.isSpectator();
    }
    @Override public boolean onButtonClick(PlayerEntity viewer, int button) {
        if (!(viewer instanceof ServerPlayerEntity player) || partner == null || !canUse(viewer)) return false;
        try {
            if (button >= 20 && button < 29) subject.getInventory().selectedSlot = button-20;
            else switch (button) {
                case 0 -> partner.control(player, partner.identity.guard ? "guard_off" : "guard_on");
                case 1 -> partner.setRadius(switch (partner.identity.radius) { case 8 -> 12; case 12 -> 16; case 16 -> 24; default -> 8; });
                case 2 -> partner.control(player, "follow");
                case 3 -> partner.control(player, "stay");
                case 4 -> partner.control(player, setting(3)==1 ? "stand" : "sit");
                case 5 -> partner.control(player, "wave");
                case 6 -> partner.control(player, setting(4)==1 ? "drop" : "carry");
                case 7 -> partner.control(player, "come");
                case 8 -> partner.guardOptions(!partner.identity.proactive, partner.identity.protectNamed);
                case 9 -> partner.guardOptions(partner.identity.proactive, !partner.identity.protectNamed);
                case 10 -> partner.control(player, partner.manualSneak ? "unsneak" : "sneak");
                default -> { return false; }
            }
        } catch (IllegalArgumentException ex) {
            player.sendMessage(Text.literal(ex.getMessage()));
            return false;
        }
        sendContentUpdates();
        return true;
    }
    @Override public ItemStack quickMove(PlayerEntity player, int index) {
        if (!canUse(player) || index<0 || index>=slots.size()) return ItemStack.EMPTY;
        Slot source = slots.get(index);
        if (!source.hasStack() || !source.canTakeItems(player)) return ItemStack.EMPTY;
        ItemStack stack=source.getStack(), before=stack.copy();
        if (index < PARTNER_SLOTS) {
            if (!insertItem(stack, PARTNER_SLOTS, slots.size(), true)) return ItemStack.EMPTY;
        } else if (!insertItem(stack, 36, 40, false) && !insertItem(stack, 0, 36, false)) return ItemStack.EMPTY;
        if (stack.isEmpty()) source.setStack(ItemStack.EMPTY);
        else source.markDirty();
        source.onTakeItem(player, stack);
        return before;
    }
}
