package info.mudbourn.mmsuproot.shim.item;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockBehaviour;

/**
 * A block built without an id, the same way {@link LegacyItemIds} treats an item. 26.3 makes a block's name and loot table from the id in its properties
 * when the block is made; a class of a 1.21.1-era mod gets those of a placeholder (mixin.BlockPropertiesMixin) until the block is registered.
 */
public final class LegacyBlockIds {
	private LegacyBlockIds() { }

	/** The key a block without an id is made under, until it is registered. */
	public static final ResourceKey<Block> PLACEHOLDER = ResourceKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath("mms_uproot", "legacy_block"));

	static void bind(Block block, Identifier id) {
		BlockBehaviour.Properties properties = block.properties().setId(ResourceKey.create(Registries.BLOCK, id));
		block.descriptionId = properties.effectiveDescriptionId();
		block.drops = properties.effectiveDrops();
	}
}
