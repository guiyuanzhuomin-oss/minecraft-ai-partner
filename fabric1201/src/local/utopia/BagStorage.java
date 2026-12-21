package local.utopia;

import net.minecraft.inventory.SimpleInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtList;

// Native inventory slots 36..40 remain reserved for armour and the off hand.
public final class BagStorage extends SimpleInventory {
    public static final int FIRST = 41, SIZE = 72, END = FIRST + SIZE;
    public interface Holder { BagStorage partnerStorage(); }
    public BagStorage() { super(SIZE); }

    public void read(NbtList list) {
        clear();
        for (int i = 0; i < list.size(); i++) {
            NbtCompound entry = list.getCompound(i);
            int index = entry.getByte("Slot") & 255;
            if (index < SIZE) setStack(index, ItemStack.fromNbt(entry));
        }
    }

    public NbtList write() {
        var result = new NbtList();
        for (int i = 0; i < size(); i++) {
            if (getStack(i).isEmpty()) continue;
            var entry = getStack(i).writeNbt(new NbtCompound());
            entry.putByte("Slot", (byte)i);
            result.add(entry);
        }
        return result;
    }
}
