package local.aipartner.client;
import net.minecraft.client.renderer.entity.state.HumanoidRenderState;
// AvatarRenderState is dispatched to the vanilla player renderer in 26.3.
// Keep a mob state so both extraction and submission use PartnerRenderer.
public final class PartnerRenderState extends HumanoidRenderState {
    public boolean resting,groundResting,waving,carried;
}
