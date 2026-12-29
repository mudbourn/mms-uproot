package info.mudbourn.mmsuproot.shim.item;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.function.Supplier;

import net.minecraft.core.HolderSet;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.enchantment.Repairable;

/**
 * Spell Engine's ranged weapons as a 1.21.1 mod builds them: the factory and the crossbow were handed the repair ingredient as a
 * {@code Supplier<Ingredient>}; 26.3 takes a tag on the entry and keeps the repair items on the item's properties.
 */
public final class LegacyRanged {
	private LegacyRanged() { }

	/** 1.21.1's {@code RangedWeapon.RangedFactory}; the config is the ranged weapon library's, which Uproot does not compile against. */
	public interface Factory {
		Item create(Item.Properties properties, Object config, Supplier<?> repair);
	}

	/** {@code new RangedWeapon.Entry(id, tier, factory, config, repair, type)}: the 26.3 factory wraps the mod's and no repair tag is passed. */
	public static Object[] entry(Object id, Object tier, Factory factory, Object config, Supplier<?> repair, Object type) {
		return new Object[] {id, tier, adapted(factory, repair), config, null, type};
	}

	/** {@code new CustomCrossbow(properties, config, repair)}: the factory has put the repair items on the properties by now. */
	public static Object[] crossbow(Item.Properties properties, Object config, Supplier<?> repair) {
		return new Object[] {properties, config};
	}

	private static Object adapted(Factory factory, Supplier<?> repair) {
		ClassLoader loader = LegacyRanged.class.getClassLoader();
		Class<?> type;
		try {
			type = Class.forName("net.spell_engine.rpg_series.item.RangedWeapon$RangedFactory", false, loader);
		} catch (ClassNotFoundException e) {
			throw new IllegalStateException("Uproot needs Spell Engine for a ranged weapon", e);
		}
		InvocationHandler handler = (proxy, method, args) -> switch (method.getName()) {
			case "equals" -> proxy == args[0];
			case "hashCode" -> System.identityHashCode(proxy);
			case "toString" -> "ranged factory of " + factory;
			default -> factory.create(repairable((Item.Properties) args[0], repair), args[1], repair);
		};
		return Proxy.newProxyInstance(loader, new Class<?>[] {type}, handler);
	}

	/** The repair items are read once every mod has registered its own, since one may belong to a mod that loads later. */
	private static Item.Properties repairable(Item.Properties properties, Supplier<?> repair) {
		return properties.delayedComponent(DataComponents.REPAIRABLE, registries -> {
			Ingredient ingredient = (Ingredient) repair.get();
			return new Repairable(ingredient == null ? HolderSet.empty() : HolderSet.direct(ingredient.items().toList()));
		});
	}
}
