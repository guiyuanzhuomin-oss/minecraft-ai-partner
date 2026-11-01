package local.aipartner;

import net.minecraft.core.NonNullList;
import net.minecraft.world.Container;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

/** 27 storage slots, 9 selectable hand slots, four armor slots and offhand.
 * Equipment slots reference the entity's real equipment; no duplicate item store. */
public final class CompanionInventory implements Container {
    public static final int SIZE = 41;
    public static final EquipmentSlot[] GEAR = {EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET, EquipmentSlot.OFFHAND};
    private final CompanionEntity owner;
    private final NonNullList<ItemStack> items = NonNullList.withSize(36, ItemStack.EMPTY);
    private int selected;
    private int combatSlot = -1;
    private int workSlot = -1;

    public CompanionInventory(CompanionEntity owner) { this.owner = owner; }
    public int selected() { return selected; }
    public void select(int index) {
        if (index < 0 || index > 8) throw new IllegalArgumentException("Hotbar slot must be 1..9");
        selected = index; setChanged();
    }
    @Override public int getContainerSize() { return SIZE; }
    @Override public ItemStack getItem(int slot) {
        if (slot < 0 || slot >= SIZE) return ItemStack.EMPTY;
        return slot < 36 ? items.get(slot) : owner.getItemBySlot(GEAR[slot - 36]);
    }
    @Override public void setItem(int slot, ItemStack item) {
        if (slot < 0 || slot >= SIZE) return;
        if (slot < 36) items.set(slot, item); else owner.setItemSlot(GEAR[slot-36], item);
        setChanged();
    }
    @Override public ItemStack removeItem(int slot, int count) {
        ItemStack current = getItem(slot);
        if (current.isEmpty() || count <= 0) return ItemStack.EMPTY;
        ItemStack removed = current.split(count);
        if (current.isEmpty()) setItem(slot, ItemStack.EMPTY); else setChanged();
        return removed;
    }
    @Override public ItemStack removeItemNoUpdate(int slot) {
        ItemStack old = getItem(slot); setItem(slot, ItemStack.EMPTY); return old;
    }
    public void equipForCombat(int index) {
        if (combatSlot != index) { owner.stopUsingItem(); combatSlot = index; setChanged(); }
    }
    public int activeSlot() { return combatSlot < 0 ? selected : combatSlot; }
    public int workSlot() { return workSlot; }
    public void equipForWork(int absoluteSlot) {
        if (absoluteSlot < -1 || absoluteSlot >= 36) throw new IllegalArgumentException("Work slot must be -1 or 0..35");
        if (workSlot != absoluteSlot) { owner.stopUsingItem(); workSlot=absoluteSlot; setChanged(); }
    }
    /** Inserts into storage/hotbar only. The argument is never mutated; caller owns the remainder. */
    public ItemStack insert(ItemStack incoming) {
        if (incoming.isEmpty()) return ItemStack.EMPTY;
        ItemStack remaining = incoming.copy();
        for (int i=0; i<36 && !remaining.isEmpty(); i++) {
            ItemStack present = items.get(i);
            if (present.isEmpty() || !ItemStack.isSameItemSameComponents(present, remaining)) continue;
            int count = Math.min(remaining.getCount(), Math.min(getMaxStackSize(), present.getMaxStackSize()) - present.getCount());
            if (count > 0) { present.grow(count); remaining.shrink(count); }
        }
        for (int i=0; i<36 && !remaining.isEmpty(); i++) {
            if (!items.get(i).isEmpty()) continue;
            int count = Math.min(remaining.getCount(), Math.min(getMaxStackSize(), remaining.getMaxStackSize()));
            items.set(i, remaining.copyWithCount(count)); remaining.shrink(count);
        }
        setChanged();
        return remaining.isEmpty() ? ItemStack.EMPTY : remaining;
    }
    /** Pure capacity check for a whole stack, suitable before consuming world resources. */
    public boolean canFit(ItemStack incoming) {
        if (incoming.isEmpty()) return true;
        int needed=incoming.getCount();
        for (int i=0; i<36; i++) {
            ItemStack present = items.get(i);
            if (present.isEmpty()) needed-=Math.min(getMaxStackSize(),incoming.getMaxStackSize());
            else if (ItemStack.isSameItemSameComponents(present,incoming))
                needed-=Math.max(0,Math.min(getMaxStackSize(),present.getMaxStackSize())-present.getCount());
            if (needed<=0) return true;
        }
        return false;
    }
    @Override public void setChanged() { owner.setItemSlot(EquipmentSlot.MAINHAND, items.get(workSlot >= 0 ? workSlot : 27 + activeSlot())); }
    @Override public boolean stillValid(Player player) { return owner.belongsTo(player) && !owner.isRemoved() && owner.level() == player.level() && owner.distanceToSqr(player) <= 64; }
    @Override public boolean isEmpty() { for (int i=0;i<SIZE;i++) if (!getItem(i).isEmpty()) return false; return true; }
    @Override public void clearContent() { for (int i=0;i<SIZE;i++) setItem(i, ItemStack.EMPTY); }
    public void save(ValueOutput output) { ContainerHelper.saveAllItems(output, items); output.putInt("Selected", selected); }
    public void load(ValueInput input) {
        ContainerHelper.loadAllItems(input, items);
        selected = Math.clamp(input.getIntOr("Selected", 0), 0, 8); setChanged();
    }
}
