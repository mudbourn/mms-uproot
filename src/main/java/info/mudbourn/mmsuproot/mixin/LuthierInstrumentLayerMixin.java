package info.mudbourn.mmsuproot.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import info.mudbourn.mmsuproot.shim.client.LegacyLuthier;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.layers.CrossedArmsItemLayer;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.entity.state.HoldingEntityRenderState;
import net.minecraft.client.renderer.entity.state.VillagerRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Lets Bards draw a luthier's played instrument in place of the item in the crossed arms. */
@Mixin(CrossedArmsItemLayer.class)
public abstract class LuthierInstrumentLayerMixin {
	@Inject(method = "submit(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/client/renderer/entity/state/HoldingEntityRenderState;FF)V",
			at = @At("HEAD"), cancellable = true)
	private void mms_uproot$playedInstrument(PoseStack poses, SubmitNodeCollector collector, int light, HoldingEntityRenderState state, float yaw, float pitch, CallbackInfo ci) {
		if (state instanceof VillagerRenderState villager
				&& LegacyLuthier.renderInstrument(villager, ((RenderLayer<?, ?>) (Object) this).getParentModel(), poses, collector, light)) {
			ci.cancel();
		}
	}
}
