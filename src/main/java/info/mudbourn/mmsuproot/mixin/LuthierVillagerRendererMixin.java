package info.mudbourn.mmsuproot.mixin;

import info.mudbourn.mmsuproot.shim.entity.LegacyRenderStates;
import net.minecraft.client.renderer.entity.VillagerRenderer;
import net.minecraft.client.renderer.entity.state.VillagerRenderState;
import net.minecraft.world.entity.npc.villager.Villager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Remembers which villager a render state is of. See {@link info.mudbourn.mmsuproot.shim.client.LegacyLuthier}. */
@Mixin(VillagerRenderer.class)
public abstract class LuthierVillagerRendererMixin {
	@Inject(method = "extractRenderState(Lnet/minecraft/world/entity/npc/villager/Villager;Lnet/minecraft/client/renderer/entity/state/VillagerRenderState;F)V", at = @At("TAIL"))
	private void mms_uproot$keepVillager(Villager villager, VillagerRenderState state, float partialTick, CallbackInfo ci) {
		LegacyRenderStates.setVillager(state, villager);
	}
}
