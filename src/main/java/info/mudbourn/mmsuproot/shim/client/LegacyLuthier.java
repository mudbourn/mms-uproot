package info.mudbourn.mmsuproot.shim.client;

import java.lang.reflect.Method;
import java.util.Arrays;

import com.mojang.blaze3d.vertex.PoseStack;
import info.mudbourn.mmsuproot.shim.entity.LegacyRenderStates;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.state.VillagerRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Bards' luthier, whose 1.21.1 hooks were given the villager itself. 26.3 gives models and layers a render state, so the
 * villager of the state being drawn is remembered for the arm pose handler, and the played instrument is drawn by the
 * mod's own renderer from the crossed arms layer (mixin.LuthierInstrumentLayerMixin).
 */
public final class LegacyLuthier {
	private static final Logger LOGGER = LoggerFactory.getLogger("mms_uproot");
	private static final String RENDER_COMMON = "info.mudbourn.mmsrendercommon.client.legacy.";
	private static VillagerRenderState current;
	private static boolean looked;
	private static Method render;
	private static Method bufferSource;
	private static Object itemRenderer;

	private LegacyLuthier() { }

	public static void begin(VillagerRenderState state) {
		current = state;
	}

	public static Entity entity() {
		return LegacyRenderStates.villager(current);
	}

	public static float walkPosition() {
		return current.walkAnimationPos;
	}

	public static float walkSpeed() {
		return current.walkAnimationSpeed;
	}

	/** Whether the mod drew a played instrument, which then replaces the item held in the crossed arms. */
	public static boolean renderInstrument(VillagerRenderState state, EntityModel<?> model, PoseStack poses, SubmitNodeCollector collector, int light) {
		if (!(LegacyRenderStates.villager(state) instanceof LivingEntity villager) || !find()) return false;
		try {
			return (boolean) render.invoke(null, villager, model, itemRenderer, poses, bufferSource.invoke(null, collector), light);
		} catch (ReflectiveOperationException e) {
			LOGGER.error("The luthier's instrument cannot be drawn", e);
			render = null;
			return false;
		}
	}

	private static boolean find() {
		if (looked) return render != null;
		looked = true;
		ClassLoader loader = LegacyLuthier.class.getClassLoader();
		try {
			Class<?> renderer = Class.forName("com.bards.client.LuthierInstrumentRenderer", false, loader);
			bufferSource = Class.forName(RENDER_COMMON + "SubmitBufferSource", false, loader).getMethod("of", SubmitNodeCollector.class);
			itemRenderer = Class.forName(RENDER_COMMON + "HeldItemRenderer", true, loader).getField("INSTANCE").get(null);
			render = Arrays.stream(renderer.getMethods()).filter(method -> method.getName().equals("render")).findFirst().orElse(null);
		} catch (ClassNotFoundException e) {
			return false;
		} catch (ReflectiveOperationException e) {
			LOGGER.error("The luthier's instrument cannot be drawn", e);
		}
		return render != null;
	}
}
