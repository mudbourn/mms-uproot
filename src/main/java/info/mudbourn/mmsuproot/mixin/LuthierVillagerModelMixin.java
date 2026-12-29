package info.mudbourn.mmsuproot.mixin;

import info.mudbourn.mmsuproot.shim.client.LegacyLuthier;
import net.minecraft.client.model.npc.VillagerModel;
import net.minecraft.client.renderer.entity.state.VillagerRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Notes the state being posed before Bards' arm pose handler asks for its villager. */
@Mixin(VillagerModel.class)
public abstract class LuthierVillagerModelMixin {
	@Inject(method = "setupAnim(Lnet/minecraft/client/renderer/entity/state/VillagerRenderState;)V", at = @At("HEAD"))
	private void mms_uproot$beginPose(VillagerRenderState state, CallbackInfo ci) {
		LegacyLuthier.begin(state);
	}
}
