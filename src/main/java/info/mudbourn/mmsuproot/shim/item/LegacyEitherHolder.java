package info.mudbourn.mmsuproot.shim.item;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.JukeboxSong;

/** 1.21.1's {@code EitherHolder} as jukebox items make it: a song named by key before the song registry is read. */
public record LegacyEitherHolder(ResourceKey<JukeboxSong> key) {
}
