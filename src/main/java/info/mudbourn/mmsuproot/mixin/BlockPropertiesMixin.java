package info.mudbourn.mmsuproot.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import info.mudbourn.mmsuproot.shim.item.LegacyBlockIds;
import info.mudbourn.mmsuproot.shim.item.LegacyClasses;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockBehaviour;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Answers with a placeholder key when a class of a mod built for 1.21.1 makes a block without an id (see {@link LegacyBlockIds}). */
@Mixin(BlockBehaviour.Properties.class)
public abstract class BlockPropertiesMixin {
	@ModifyExpressionValue(method = {"effectiveDrops", "effectiveDescriptionId"},
			at = @At(value = "FIELD", target = "Lnet/minecraft/world/level/block/state/BlockBehaviour$Properties;id:Lnet/minecraft/resources/ResourceKey;"))
	private ResourceKey<Block> mms_uproot$placeholderId(ResourceKey<Block> id) {
		return id == null && LegacyClasses.onStack() ? LegacyBlockIds.PLACEHOLDER : id;
	}
}
