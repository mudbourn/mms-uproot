package info.mudbourn.mmsuproot.shim.item;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderOwner;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.JukeboxPlayable;
import net.minecraft.world.item.JukeboxSong;

/**
 * 1.21.1 put a song into the jukebox component by key. 26.3's component holds a bound holder, which items get from
 * {@code Item.Properties.jukeboxPlayable} once registries are read, so the key is carried there in an unbound holder.
 */
public final class LegacyJukebox {
	private static final HolderOwner<JukeboxSong> UNBOUND = new HolderOwner<>() { };

	private LegacyJukebox() { }

	/** {@code new JukeboxPlayable(EitherHolder, boolean)}; the flag only chose the tooltip. */
	public static Object[] playableArgs(LegacyEitherHolder song, boolean showInTooltip) {
		return new Object[] {Holder.Reference.createStandAlone(UNBOUND, song.key())};
	}

	/** {@code Item.Properties.component}, sending a song known only by key the delayed way. */
	public static <T> Item.Properties component(Item.Properties properties, DataComponentType<T> type, T value) {
		if (type == DataComponents.JUKEBOX_PLAYABLE && value instanceof JukeboxPlayable playable
				&& playable.song() instanceof Holder.Reference<JukeboxSong> song && !song.isBound()) {
			return properties.jukeboxPlayable(song.key());
		}
		return properties.component(type, value);
	}
}
