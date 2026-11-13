package local.aipartner.client;

import local.aipartner.CompanionEntity;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.HumanoidMobRenderer;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.client.renderer.entity.ArmorModelSet;
import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.world.entity.HumanoidArm;

public final class PartnerRenderer extends HumanoidMobRenderer<CompanionEntity, PartnerRenderState, PartnerModel> {
    private static final Identifier SKIN = new net.minecraft.core.ClientAsset.ResourceTexture(Identifier.withDefaultNamespace("entity/player/wide/steve")).texturePath();
    public PartnerRenderer(EntityRendererProvider.Context context) {
        super(context, new PartnerModel(context.bakeLayer(ModelLayers.PLAYER)), 0.35f);
        addLayer(new HumanoidArmorLayer<>(this, ArmorModelSet.bake(ModelLayers.PLAYER_ARMOR,context.getModelSet(),PartnerModel.Armor::new),context.getEquipmentRenderer()));
    }
    @Override public PartnerRenderState createRenderState() { return new PartnerRenderState(); }
    @Override protected HumanoidModel.ArmPose getArmPose(CompanionEntity entity,HumanoidArm arm) {
        if(arm==entity.getMainArm()) {
            if(entity.isUsingItem() && entity.getMainHandItem().getItem() instanceof net.minecraft.world.item.BowItem) return HumanoidModel.ArmPose.BOW_AND_ARROW;
            if(entity.getMainHandItem().getItem() instanceof net.minecraft.world.item.CrossbowItem) {
                if(entity.isUsingItem()) return HumanoidModel.ArmPose.CROSSBOW_CHARGE;
                if(net.minecraft.world.item.CrossbowItem.isCharged(entity.getMainHandItem())) return HumanoidModel.ArmPose.CROSSBOW_HOLD;
            }
        }
        var vanilla=super.getArmPose(entity,arm);
        return vanilla!=HumanoidModel.ArmPose.EMPTY || entity.getItemHeldByArm(arm).isEmpty() ? vanilla : HumanoidModel.ArmPose.ITEM;
    }
    @Override public Identifier getTextureLocation(PartnerRenderState state) { return SKIN; }
    @Override protected boolean shouldShowName(CompanionEntity entity, double distance) { return distance < 64 * 64; }
    @Override public void extractRenderState(CompanionEntity entity, PartnerRenderState state, float partial) {
        super.extractRenderState(entity, state, partial);
        state.hasRedOverlay = false;
        state.resting=entity.isResting(); state.waving=entity.isWaving(); state.carried=entity.isCarried();
        state.groundResting=state.resting && !entity.isPassenger();
        if(state.resting) { state.isPassenger=true; state.walkAnimationSpeed=0; }
        if (!entity.speech().isEmpty()) state.nameTag = Component.literal("Codex：" + entity.speech());
    }
}
