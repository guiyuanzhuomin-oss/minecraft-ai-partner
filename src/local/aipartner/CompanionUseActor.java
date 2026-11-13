package local.aipartner;

import com.google.gson.*;
import com.mojang.authlib.GameProfile;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.*;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.*;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignTextSlot;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.Vec3;

/** Unregistered survival player. Inventory is lent only during a synchronous server operation. */
public final class CompanionUseActor extends FakePlayer {
    public final CompanionEntity companion;
    private int selected=-1, menuSerial;
    private ItemStack parked=ItemStack.EMPTY;
    private boolean borrowed;
    private String title="", unsupported="";

    public CompanionUseActor(CompanionEntity c) {
        super((ServerLevel)c.level(),new GameProfile(UUID.nameUUIDFromBytes(("companion-use:"+c.getUUID()).getBytes(StandardCharsets.UTF_8)),"[Codex]"));
        companion=c;setGameMode(GameType.SURVIVAL);getAbilities().instabuild=false;
    }
    private int sourceSlot(int i) { return selected<0?i:i==0?selected:i==selected?0:i; }
    public void sync(float yaw,float pitch,boolean sneaking) {
        setPos(companion.position());setOnGround(companion.onGround());setYRot(yaw);setXRot(pitch);setShiftKeyDown(sneaking);
    }
    public void select(int slot) { selected=slot; }
    public <T> T withInventory(Supplier<T> operation) {
        if(borrowed)throw new IllegalStateException("Nested companion inventory lease");
        borrowed=true;
        try {
            getInventory().clearContent();getInventory().setSelectedSlot(0);
            for(int i=0;i<36;i++)getInventory().setItem(i,companion.inventory.getItem(sourceSlot(i)));
            for(int i=0;i<5;i++)setItemSlot(CompanionInventory.GEAR[i],companion.inventory.getItem(36+i));
            if(selected<0){parked=getMainHandItem();setItemInHand(InteractionHand.MAIN_HAND,ItemStack.EMPTY);}
            companion.inventory.equipForWork(selected);
            return operation.get();
        } finally {
            ItemStack extra=selected<0?getMainHandItem():ItemStack.EMPTY;
            if(selected<0)setItemInHand(InteractionHand.MAIN_HAND,parked);
            for(int i=0;i<36;i++)companion.inventory.setItem(sourceSlot(i),getInventory().getItem(i));
            for(int i=0;i<5;i++)companion.inventory.setItem(36+i,getItemBySlot(CompanionInventory.GEAR[i]));
            getInventory().clearContent();parked=ItemStack.EMPTY;borrowed=false;
            if(!extra.isEmpty())giveBack(extra);
        }
    }
    private void giveBack(ItemStack stack) {
        ItemStack left=companion.inventory.insert(stack);
        if(!left.isEmpty())companion.spawnAtLocation((ServerLevel)companion.level(),left);
    }
    public void tickUse() {
        if(isUsingItem()) {
            if(getItemInHand(getUsedItemHand())!=getUseItem())stopUsingItem();
            else updateUsingItem(getUseItem());
        }
    }
    // The visible companion owns consumable effects. Harmful effects remain blocked by its invulnerability.
    @Override public boolean addEffect(MobEffectInstance effect,Entity source) {return companion.addItemEffect(effect);}
    @Override public boolean removeAllEffects() {return companion.removeAllEffects();}
    @Override public boolean canEat(boolean alwaysEdible) {return true;}
    public void saveUseState(ValueOutput output) {
        getEnderChestInventory().storeAsSlots(output.list("EnderItems",ItemStackWithSlot.CODEC));
        output.putInt("XpLevel",experienceLevel);output.putInt("XpTotal",totalExperience);output.putFloat("XpProgress",experienceProgress);
        getFoodData().addAdditionalSaveData(output);
    }
    public void loadUseState(ValueInput input) {
        getEnderChestInventory().fromSlots(input.listOrEmpty("EnderItems",ItemStackWithSlot.CODEC));
        experienceLevel=input.getIntOr("XpLevel",0);totalExperience=input.getIntOr("XpTotal",0);experienceProgress=input.getFloatOr("XpProgress",0);
        getFoodData().readAdditionalSaveData(input);
    }
    public boolean hasMenu() { return containerMenu!=inventoryMenu; }
    public int menuId() { return menuSerial; }
    public String unsupported() { return unsupported; }
    public void clearFeedback() { unsupported=""; }
    @Override public OptionalInt openMenu(MenuProvider provider) {
        if(provider==null)return OptionalInt.empty();
        closeContainer();
        AbstractContainerMenu menu=provider.createMenu(++menuSerial,getInventory(),this);
        if(menu==null)return OptionalInt.empty();
        containerMenu=menu;title=provider.getDisplayName().getString();
        menu.broadcastChanges();return OptionalInt.of(menuSerial);
    }
    @Override public void openHorseInventory(AbstractHorse horse,Container inventory) {
        closeContainer();
        containerMenu=new HorseInventoryMenu(++menuSerial,getInventory(),inventory,horse,horse.getInventoryColumns());
        title=horse.getName().getString();
    }
    @Override public void closeContainer() {
        if(containerMenu!=null && containerMenu!=inventoryMenu){containerMenu.removed(this);containerMenu=inventoryMenu;}
    }
    @Override public boolean startRiding(Entity entity,boolean force,boolean emitEvent) {
        return companion.startRiding(entity,force,emitEvent);
    }
    @Override public void openTextEdit(SignBlockEntity sign,SignTextSlot slot) {
        unsupported="已放置或交互告示牌；文字编辑需要单独的客户端编辑接口";
        sign.setAllowedPlayerEditor(null);
    }
    @Override public void openItemGui(ItemStack item,InteractionHand hand) {
        unsupported="物品请求了客户端阅读/编辑界面；此接口不代填文字";
    }
    public void end() {
        withInventory(()->{stopUsingItem();closeContainer();return null;});
        companion.inventory.equipForWork(-1);
    }
    public JsonObject menuState() {
        JsonObject j=new JsonObject();j.addProperty("open",hasMenu());if(!hasMenu())return j;
        j.addProperty("menu_id",menuSerial);j.addProperty("title",title);j.addProperty("kind",containerMenu.getClass().getSimpleName());
        j.addProperty("experience_level",experienceLevel);j.add("cursor",stack(containerMenu.getCarried()));
        JsonArray slots=new JsonArray();
        for(int i=0;i<containerMenu.slots.size();i++) {
            Slot s=containerMenu.slots.get(i);JsonObject value=stack(s.getItem());value.addProperty("slot",i);
            value.addProperty("active",s.isActive());value.addProperty("can_take",s.mayPickup(this));
            if(s.container==getInventory())value.addProperty("companion_slot",sourceSlot(s.getContainerSlot()));
            slots.add(value);
        }
        j.add("slots",slots);
        if(containerMenu instanceof MerchantMenu merchant) {
            JsonArray offers=new JsonArray();int index=0;
            for(var offer:merchant.getOffers()) {
                JsonObject o=new JsonObject();o.addProperty("index",index++);o.add("cost_a",stack(offer.getCostA()));
                o.add("cost_b",stack(offer.getCostB()));o.add("result",stack(offer.getResult()));o.addProperty("out_of_stock",offer.isOutOfStock());offers.add(o);
            }
            j.add("offers",offers);
        }
        if(containerMenu instanceof EnchantmentMenu enchant) {
            JsonArray options=new JsonArray();for(int i=0;i<3;i++){JsonObject o=new JsonObject();o.addProperty("button",i);o.addProperty("level_cost",enchant.costs[i]);o.addProperty("enchantment_id",enchant.enchantClue[i]);o.addProperty("enchantment_level",enchant.levelClue[i]);options.add(o);}j.add("enchantments",options);
        }
        return j;
    }
    public static JsonObject stack(ItemStack s) {
        JsonObject j=new JsonObject();j.addProperty("item",BuiltInRegistries.ITEM.getKey(s.getItem()).toString());j.addProperty("count",s.getCount());
        if(!s.isEmpty()){j.addProperty("name",s.getHoverName().getString());if(s.isDamageableItem()){j.addProperty("damage",s.getDamageValue());j.addProperty("max_damage",s.getMaxDamage());}}
        return j;
    }
}
