package local.aipartner.client;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelPart;
public final class PartnerModel extends HumanoidModel<PartnerRenderState> {
    public PartnerModel(ModelPart root) { super(root); }
    @Override public void setupAnim(PartnerRenderState state) { super.setupAnim(state); pose(this,state); }
    public static void pose(HumanoidModel<PartnerRenderState> model,PartnerRenderState state) {
        if(state.groundResting) model.root().y=10;
        if(state.waving) { model.rightArm.xRot=-2.5f; model.rightArm.zRot=-0.35f+(float)Math.sin(state.ageInTicks*0.55)*0.25f; }
        if(state.carried) {
            float swing=(float)Math.sin(state.ageInTicks*0.25)*0.12f;
            model.rightLeg.xRot+=swing; model.leftLeg.xRot-=swing;
        }
    }
    public static final class Armor extends HumanoidModel<PartnerRenderState> {
        public Armor(ModelPart root) { super(root); }
        @Override public void setupAnim(PartnerRenderState state) { super.setupAnim(state); pose(this,state); }
    }
}
