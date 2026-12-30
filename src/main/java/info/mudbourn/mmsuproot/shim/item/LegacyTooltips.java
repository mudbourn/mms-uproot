package info.mudbourn.mmsuproot.shim.item;

import java.util.AbstractList;
import java.util.List;
import java.util.function.Consumer;

import net.minecraft.network.chat.Component;

public final class LegacyTooltips {
	private LegacyTooltips() { }

	public static List<Component> lines(Consumer<Component> consumer) {
		return new AbstractList<>() {
			private int size;

			@Override
			public Component get(int index) {
				throw new IndexOutOfBoundsException(index);
			}

			@Override
			public int size() {
				return size;
			}

			@Override
			public void add(int index, Component line) {
				consumer.accept(line);
				size++;
			}
		};
	}
}
