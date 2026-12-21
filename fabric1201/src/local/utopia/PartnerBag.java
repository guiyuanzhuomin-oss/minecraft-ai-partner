package local.utopia;

import java.util.*;
import net.fabricmc.fabric.api.screenhandler.v1.*;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.screen.slot.*;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.*;
import net.minecraft.inventory.*;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.*;
import net.minecraft.recipe.RecipeType;
import net.minecraft.registry.Registries;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import org.anti_ad.mc.ipn.api.*;

// Optional IPN hints are ignored by the JVM when IPN is absent.
@org.anti_ad.mc.ipn.api.IPNStorageDimensionsHint(x=9,y=12)
@org.anti_ad.mc.ipn.api.IPNSlotsIgnoreForInventoryTypes(value={"local.utopia.PackEquipment$EquipmentInventory"},ignoreCraftingSlots=true)
@IPNGuiHints({@IPNGuiHint(button=IPNButton.SORT,hide=true),@IPNGuiHint(button=IPNButton.SORT_COLUMNS,hide=true),
    @IPNGuiHint(button=IPNButton.SORT_ROWS,hide=true),@IPNGuiHint(button=IPNButton.MOVE_TO_CONTAINER,hide=true),
    @IPNGuiHint(button=IPNButton.MOVE_TO_PLAYER,hide=true),@IPNGuiHint(button=IPNButton.CONTINUOUS_CRAFTING,hide=true),
    @IPNGuiHint(button=IPNButton.PROFILE_SELECTOR,hide=true)})
public final class PartnerBag extends ScreenHandler {
    static final ScreenHandlerType<PartnerBag> TYPE=ScreenHandlerRegistry.registerExtended(
        new Identifier("ai_partner_bridge","companion"),(id,viewer,buf)->new PartnerBag(id,viewer,null,Layout.read(buf),List.of()));
    static final int STORAGE_START=10, STORAGE_END=118, GEAR_START=118, ACCESSORY_START=123;
    static final int WIDTH=476, BASE_HEIGHT=370;
    static void register() {}
    final Layout layout;
    final int viewerStart;
    private final Partner partner;
    private final ServerPlayerEntity subject;
    private final PlayerEntity viewer;
    private List<Slot> nativeSlots;
    private final PropertyDelegate settings;
    private final CraftingInventory input=new CraftingInventory(this,3,3);
    private final CraftingResultInventory result=new CraftingResultInventory();
    private boolean closing,clicking;

    record Layout(List<PackEquipment.Label> labels) {
        static Layout from(List<Slot> slots) {
            var labels=new ArrayList<PackEquipment.Label>();
            for(int i=0;i<slots.size();i++)labels.add(PackEquipment.name(slots.get(i),i));
            return new Layout(labels);
        }
        void write(PacketByteBuf buf) {
            buf.writeCollection(labels,(out,label)->{out.writeText(label.name());out.writeString(label.address());});
        }
        static Layout read(PacketByteBuf buf) {
            return new Layout(buf.readList(in->new PackEquipment.Label(in.readText(),in.readString())));
        }
    }
    int height() {return Math.max(BASE_HEIGHT,186+((layout.labels().size()+4)/5)*18);}

    static void open(ServerPlayerEntity player,Partner partner,int ignoredPage) {
        var nativeSlots=List.copyOf(PackEquipment.slots(partner.bot));var layout=Layout.from(nativeSlots);
        player.openHandledScreen(new ExtendedScreenHandlerFactory(){
            public Text getDisplayName(){return Text.literal("伙伴行囊");}
            public void writeScreenOpeningData(ServerPlayerEntity user,PacketByteBuf buf){layout.write(buf);}
            public ScreenHandler createMenu(int id,PlayerInventory inv,PlayerEntity user){return new PartnerBag(id,inv,partner,layout,nativeSlots);}
        });
    }
    // Identifies the 108 ordinary storage slots to optional inventory integrations.
    public static final class StorageSlot extends Slot {
        StorageSlot(Inventory inventory,int index,int x,int y){super(inventory,index,x,y);}
    }
    // One inventory identity is important: IPN must not confuse the other player's pockets with the viewer's.
    private static final class StorageInventory implements Inventory {
        private final PlayerInventory ordinary;
        private final BagStorage extra;
        StorageInventory(Partner partner){ordinary=partner.bot.getInventory();extra=partner.extra();}
        static int address(int index){return index<27?index+9:index<99?index+14:index-99;}
        public int size(){return 108;}
        public boolean isEmpty(){for(int i=0;i<size();i++)if(!getStack(i).isEmpty())return false;return true;}
        public ItemStack getStack(int i){int slot=address(i);return slot<41?ordinary.getStack(slot):extra.getStack(slot-41);}
        public ItemStack removeStack(int i,int count){var stack=getStack(i).split(count);markDirty();return stack;}
        public ItemStack removeStack(int i){var stack=getStack(i);setStack(i,ItemStack.EMPTY);return stack;}
        public void setStack(int i,ItemStack stack){int slot=address(i);if(slot<41)ordinary.setStack(slot,stack);else extra.setStack(slot-41,stack);markDirty();}
        public void markDirty(){ordinary.markDirty();extra.markDirty();}
        public boolean canPlayerUse(PlayerEntity player){return true;}
        public void clear(){for(int i=0;i<size();i++)setStack(i,ItemStack.EMPTY);}
    }
    private PartnerBag(int id,PlayerInventory inv,Partner partner,Layout layout,List<Slot> nativeSlots) {
        super(TYPE,id);this.partner=partner;this.layout=layout;this.nativeSlots=nativeSlots;viewer=inv.player;
        subject=partner==null?null:partner.bot;
        addSlot(new CraftingResultSlot(viewer,input,result,0,442,61));
        for(int i=0;i<9;i++)addSlot(new Slot(input,i,326+i%3*18,43+i/3*18));
        Inventory storage=partner==null?new SimpleInventory(108):new StorageInventory(partner);
        for(int i=0;i<108;i++)addSlot(new StorageSlot(storage,i,128+i%9*18,42+i/9*18));
        var mirror=new SimpleInventory(5+layout.labels().size());
        for(int i=0;i<5;i++) {
            final int gear=i;
            Slot target=subject!=null?subject.playerScreenHandler.getSlot(i==4?45:5+i):new Slot(mirror,i,0,0){
                public boolean canInsert(ItemStack stack){var type=LivingEntity.getPreferredEquipmentSlot(stack);return gear==4 || type.getType()==EquipmentSlot.Type.ARMOR && type.getEntitySlotId()==3-gear;}
                public int getMaxItemCount(){return gear==4?64:1;}
            };
            addSlot(new PackEquipment.Linked(target,subject==null?viewer:subject,12,53+i*21));
        }
        for(int i=0;i<layout.labels().size();i++) {
            Slot target=subject==null?new Slot(mirror,i+5,0,0):nativeSlots.get(i);
            addSlot(new PackEquipment.Linked(target,subject==null?viewer:subject,12+i%5*19,180+i/5*18));
        }
        viewerStart=slots.size();
        for(int i=0;i<27;i++)addSlot(new Slot(inv,i+9,128+i%9*18,282+i/9*18));
        for(int i=0;i<9;i++)addSlot(new Slot(inv,i,128+i*18,340));
        final int count=12;
        settings=partner==null?new ArrayPropertyDelegate(count):new PropertyDelegate(){
            public int size(){return count;}
            public void set(int key,int value){}
            public int get(int key){return switch(key){
                case 0->partner.identity.guard?1:0;case 1->partner.identity.radius;case 2->subject.getInventory().selectedSlot;
                case 3->partner.sitting||subject.getVehicle() instanceof net.minecraft.entity.vehicle.BoatEntity?1:0;
                case 4->subject.getVehicle() instanceof PlayerEntity?1:0;case 5->partner.identity.proactive?1:0;
                case 6->partner.identity.protectNamed?1:0;case 7->partner.manualSneak?1:0;
                case 8->Math.round(subject.getHealth());case 9->partner.activity.ordinal();case 10->subject.getHungerManager().getFoodLevel();
                case 11->partner.identity.attract?1:0;default->0;
            };}
        };
        addProperties(settings);
    }
    int setting(int index){return settings.get(index);}
    boolean views(ServerPlayerEntity entity){return subject==entity;}
    @Override public boolean canUse(PlayerEntity player){return partner==null || subject==partner.bot&&!subject.isRemoved()&&!player.isSpectator();}
    private boolean needsReopen(){
        if(subject==null)return false;
        var current=PackEquipment.slots(subject);
        if(nativeSlots.equals(current))return false;
        // Trinkets may recreate its Slot objects without changing any of their addresses.
        // Rebind in place to keep our syncId, dragged ingredients and cursor intact.
        if(!layout.equals(Layout.from(current)))return true;
        nativeSlots=List.copyOf(current);
        for(int i=0;i<nativeSlots.size();i++)
            ((PackEquipment.Linked)getSlot(ACCESSORY_START+i)).rebind(nativeSlots.get(i));
        return false;
    }
    @Override public void sendContentUpdates(){
        if(closing || clicking)return;
        if(viewer instanceof ServerPlayerEntity player && player.currentScreenHandler==this && canUse(player)&&needsReopen()) {reopen(player);return;}
        super.sendContentUpdates();
    }
    private void reopen(ServerPlayerEntity player){
        var cursor=getCursorStack();setCursorStack(ItemStack.EMPTY);closing=true;
        var ingredients=new ArrayList<ItemStack>();for(int i=0;i<9;i++)ingredients.add(input.removeStack(i));
        try {
            open(player,partner,0);
            if(player.currentScreenHandler instanceof PartnerBag bag && bag!=this){
                for(int i=0;i<9;i++)bag.input.setStack(i,ingredients.get(i));ingredients.clear();
                bag.setCursorStack(cursor);cursor=ItemStack.EMPTY;bag.onContentChanged(bag.input);bag.sendContentUpdates();
            }
        }finally{for(var stack:ingredients)returnIngredient(player,stack);if(!cursor.isEmpty())player.getInventory().offerOrDrop(cursor);}
    }
    @Override public void onSlotClick(int slot,int button,SlotActionType type,PlayerEntity user){
        if(closing || !canUse(user))return;
        // The 3x3 grid is at fixed indices even when the equipment list grows or shrinks.
        // Finish a normal grid click first. Never apply shifted equipment IDs from the old layout.
        if(needsReopen() && !(slot>0 && slot<STORAGE_START && type==SlotActionType.PICKUP))return;
        clicking=true;
        try{super.onSlotClick(slot,button,type,user);}
        finally{clicking=false;}
    }
    @Override public boolean onButtonClick(PlayerEntity user,int button){
        if(!(user instanceof ServerPlayerEntity player)||partner==null||!canUse(player))return false;
        try{
            partner.bridge.localControl(player);
            if(button>=20&&button<29)subject.getInventory().selectedSlot=button-20;
            else switch(button){
                case 0->partner.control(player,partner.identity.guard?"guard_off":"guard_on");
                case 1->partner.setRadius(switch(partner.identity.radius){case 8->12;case 12->16;case 16->24;default->8;});
                case 2->partner.control(player,"follow");case 3->partner.control(player,"stay");
                case 4->partner.control(player,setting(3)==1?"stand":"sit");case 5->partner.control(player,"wave");
                case 6->partner.control(player,setting(4)==1?"drop":"carry");case 7->partner.control(player,"come");
                case 8->partner.guardOptions(!partner.identity.proactive,partner.identity.protectNamed);
                case 9->partner.guardOptions(partner.identity.proactive,!partner.identity.protectNamed);
                case 10->partner.control(player,partner.manualSneak?"unsneak":"sneak");
                case 11->{partner.identity.attract=!partner.identity.attract;partner.identity.markDirty();partner.nextThreatScan=0;}
                case 50->sortStorage();
                case 51->{for(int i=viewerStart;i<slots.size();i++)quickMove(player,i);}
                case 52->{for(int i=STORAGE_START;i<STORAGE_END;i++)quickMove(player,i);}
                default->{return false;}
            }
        }catch(IllegalArgumentException ex){player.sendMessage(Text.literal(ex.getMessage()));return false;}
        sendContentUpdates();return true;
    }
    // Used only without IPN. With IPN installed, its own rules, locked slots and transfers are used.
    private void sortStorage(){
        var stacks=new ArrayList<ItemStack>();
        for(int i=STORAGE_START;i<STORAGE_END;i++){if(getSlot(i).hasStack())stacks.add(getSlot(i).getStack().copy());getSlot(i).setStack(ItemStack.EMPTY);}
        stacks.sort(Comparator.comparing((ItemStack s)->Registries.ITEM.getId(s.getItem()).toString()).thenComparing(s->String.valueOf(s.getNbt())));
        for(var stack:stacks)insertItem(stack,STORAGE_START,STORAGE_END,false);
    }
    @Override public ItemStack quickMove(PlayerEntity player,int index){
        if(!canUse(player)||index<0||index>=slots.size())return ItemStack.EMPTY;
        Slot source=getSlot(index);if(!source.hasStack()||!source.canTakeItems(player))return ItemStack.EMPTY;
        var stack=source.getStack();var before=stack.copy();
        if(index==0){
            if(!insertItem(stack,STORAGE_START,STORAGE_END,false))return ItemStack.EMPTY;
            source.onQuickTransfer(stack,before);
        }else if(index<STORAGE_START || index>=viewerStart)insertItem(stack,STORAGE_START,STORAGE_END,false);
        else insertItem(stack,viewerStart,slots.size(),false);
        if(stack.getCount()==before.getCount())return ItemStack.EMPTY;
        if(stack.isEmpty())source.setStack(ItemStack.EMPTY);else source.markDirty();
        source.onTakeItem(player,stack);
        if(index==0&&!stack.isEmpty())returnIngredient(player,stack);
        return before;
    }
    @Override public boolean canInsertIntoSlot(ItemStack stack,Slot slot){return slot.inventory!=result&&super.canInsertIntoSlot(stack,slot);}
    @Override public void onContentChanged(Inventory inventory){
        if(closing || !(viewer instanceof ServerPlayerEntity player))return;
        var world=player.getServerWorld();ItemStack output=ItemStack.EMPTY;
        var match=world.getRecipeManager().getFirstMatch(RecipeType.CRAFTING,input,world);
        if(match.isPresent()&&result.shouldCraftRecipe(world,player,match.get())){
            var crafted=match.get().craft(input,world.getRegistryManager());if(crafted.isItemEnabled(world.getEnabledFeatures()))output=crafted;
        }
        result.setStack(0,output);setPreviousTrackedSlot(0,output);
        player.networkHandler.sendPacket(new net.minecraft.network.packet.s2c.play.ScreenHandlerSlotUpdateS2CPacket(syncId,nextRevision(),0,output));
    }
    private void returnIngredient(PlayerEntity player,ItemStack stack){
        if(partner!=null&&subject==partner.bot&&!subject.isRemoved())partner.store(stack,0);
        if(!stack.isEmpty())player.getInventory().offerOrDrop(stack);
    }
    @Override public void onClosed(PlayerEntity player){
        closing=true;super.onClosed(player);
        if(!player.getWorld().isClient)for(int i=0;i<9;i++)returnIngredient(player,input.removeStack(i));
    }
}
