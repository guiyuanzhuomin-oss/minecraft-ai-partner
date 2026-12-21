package local.utopia;

import java.util.List;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.screen.PlayerScreenHandler;
import net.minecraft.screen.slot.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.text.Text;

final class PackEquipment {
    static List<Slot> slots(PlayerEntity player) {
        var slots = player.playerScreenHandler.slots;
        return slots.subList(PlayerScreenHandler.OFFHAND_ID + 1, slots.size());
    }

    record Label(Text name, String address) {}

    // The viewer supplies the pack's visual slot definitions only. The actual inventory
    // and all equip/unequip callbacks always belong to the companion.
    static java.util.Map<String,net.minecraft.util.Identifier> playerIcons(PlayerEntity viewer) {
        var icons=new java.util.HashMap<String,net.minecraft.util.Identifier>();
        if(FabricLoader.getInstance().isModLoaded("trinkets"))TrinketsSupport.icons(viewer,icons);
        return icons;
    }
    static String typeKey(String address){return address.split(" · ",2)[0];}

    static Label name(Slot slot, int index) {
        if (FabricLoader.getInstance().isModLoaded("trinkets")) {
            Label label = TrinketsSupport.name(slot);
            if (label != null) return label;
        }
        return new Label(Text.literal("模组槽 " + (index + 1)), "");
    }

    private static class TrinketsSupport {
        static void icons(PlayerEntity viewer,java.util.Map<String,net.minecraft.util.Identifier> icons){
            for(var slot:slots(viewer)){
                if(slot instanceof dev.emi.trinkets.SurvivalTrinketSlot nativeSlot){
                    var type=nativeSlot.getType();
                    icons.put(type.getGroup()+"/"+type.getName(),nativeSlot.getBackgroundIdentifier());
                }
            }
        }
        static Label name(Slot slot) {
            if (!(slot instanceof dev.emi.trinkets.SurvivalTrinketSlot trinket)) return null;
            var type = trinket.getType();
            String address = type.getGroup()+"/"+type.getName();
            String fallback=switch(address) {
                case "head/cosmetic"->"头部时装";case "chest/cosmetic"->"胸部时装";
                case "legs/cosmetic"->"腿部时装";case "feet/cosmetic"->"足部时装";
                case "charm/spell_book"->"法术书";default->type.getName();
            };
            var name = Text.translatableWithFallback("trinkets.slot." + type.getGroup() + "." + type.getName(), fallback);
            if(slot.inventory.size()>1)address+=" · "+(slot.getIndex()+1);
            return new Label(name,address);
        }
    }

    // Preserve the pack slot's equipment predicates, binding rules and callbacks.
    static final class EquipmentInventory implements net.minecraft.inventory.Inventory {
        private Slot target;
        EquipmentInventory(Slot target){this.target=target;}
        public int size(){return 1;}
        public boolean isEmpty(){return !target.hasStack();}
        public ItemStack getStack(int index){return target.getStack();}
        public ItemStack removeStack(int index,int count){return target.takeStack(count);}
        public ItemStack removeStack(int index){var stack=target.getStack();target.setStack(ItemStack.EMPTY);return stack;}
        public void setStack(int index,ItemStack stack){target.setStack(stack);}
        public void markDirty(){target.markDirty();}
        public boolean canPlayerUse(PlayerEntity player){return true;}
        public void clear(){target.setStack(ItemStack.EMPTY);}
    }
    static final class Linked extends Slot {
        private Slot target;
        private final PlayerEntity wearer;
        Linked(Slot target, PlayerEntity wearer, int x, int y) {
            super(new EquipmentInventory(target),0,x,y);
            this.target=target;
            this.wearer=wearer;
        }
        void rebind(Slot replacement) {
            target=replacement;
            ((EquipmentInventory)inventory).target=replacement;
        }
        @Override public boolean canInsert(ItemStack stack) { return target.canInsert(stack); }
        @Override public boolean canTakeItems(PlayerEntity viewer) { return target.canTakeItems(wearer); }
        @Override public ItemStack getStack() { return target.getStack(); }
        @Override public void setStack(ItemStack stack) { target.setStack(stack); }
        @Override public void setStackNoCallbacks(ItemStack stack) { target.setStackNoCallbacks(stack); }
        @Override public ItemStack takeStack(int count) { return target.takeStack(count); }
        @Override public void onTakeItem(PlayerEntity viewer, ItemStack stack) { target.onTakeItem(wearer,stack); }
        @Override public int getMaxItemCount() { return target.getMaxItemCount(); }
        @Override public int getMaxItemCount(ItemStack stack) { return target.getMaxItemCount(stack); }
        @Override public void markDirty() { target.markDirty(); }
    }
}
