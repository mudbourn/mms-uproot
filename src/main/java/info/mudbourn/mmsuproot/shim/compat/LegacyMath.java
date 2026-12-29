package info.mudbourn.mmsuproot.shim.compat;

import net.minecraft.util.Mth;

/** {@code Mth} calls whose argument type changed. */
public final class LegacyMath {
	private LegacyMath() { }

	public static float cos(float angle) {
		return Mth.cos(angle);
	}
}
