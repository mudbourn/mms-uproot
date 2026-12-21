package info.mudbourn.mmsuproot.probe;

import java.lang.reflect.Method;
import java.util.List;

import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;

/** Leawind's Third Person (with Perspective API). */
final class ModProbes {
	private static final String LEAWIND_PERSPECTIVE = "leawind_third_person.third_person";

	private ModProbes() { }

	static List<Probe> all() {
		return List.of(
			Probe.steps("leawind.third-person-camera-offset", 400, ModProbes::thirdPerson),
			Probe.eyes("leawind.camera-look", "press F5 in game: the camera sits close behind the shoulder, collides with walls and does not jitter while walking"));
	}

	private static String thirdPerson(Probe.Ctx c, int tick) throws Exception {
		Minecraft mc = c.mc;
		if (tick == 1) {
			c.state.put("before", mc.options.getCameraType());
			// a fixed facing, so every run starts the same
			mc.player.setYRot(0.0F);
			mc.player.setXRot(0.0F);
			mc.options.setCameraType(CameraType.THIRD_PERSON_BACK);
			return null;
		}
		if (tick < 120) return null;
		try {
			Class<?> api = Class.forName("io.github.leawind.perspectiveapi.api.PerspectiveAPI", true, ModProbes.class.getClassLoader());
			Method isCurrent = api.getMethod("isCurrent", String.class);
			boolean leawind = (boolean) isCurrent.invoke(null, LEAWIND_PERSPECTIVE);
			Vec3 camera = mc.gameRenderer.mainCamera().position();
			Vec3 eye = mc.player.getEyePosition(1.0F);
			double distance = camera.distanceTo(eye);
			// vanilla puts the camera on the line straight behind the head; a shoulder offset leaves that line
			Vec3 back = mc.player.getViewVector(1.0F).scale(-1.0);
			double cos = camera.subtract(eye).normalize().dot(back);
			double off = Math.toDegrees(Math.acos(Math.max(-1.0, Math.min(1.0, cos))));
			if (mc.options.getCameraType().isFirstPerson()) throw new Probe.Fail("the camera is still first person after setting THIRD_PERSON_BACK");
			if (!leawind) throw new Probe.Fail("Leawind's perspective is not the current one (" + api.getMethod("getCurrent").invoke(null) + ")");
			if (distance < 0.2) throw new Probe.Fail("camera " + camera + " is at the player's eye " + eye + " (distance " + distance + ")");
			// vanilla third person back sits 4 blocks out unless a wall is in the way; Leawind's own distance setting is about 1.1
			// Leawind turns the camera apart from the player's body, so the angle to the player's facing ("off") depends on where each
			// pointed and is information only. The camera must still look back at the player: the eye lies near its own line of sight,
			// off it only by the shoulder offset.
			org.joml.Vector3fc fwd = mc.gameRenderer.mainCamera().forwardVector();
			Vec3 toEye = eye.subtract(camera).normalize();
			double sight = Math.toDegrees(Math.acos(Math.max(-1.0, Math.min(1.0, toEye.x * fwd.x() + toEye.y * fwd.y() + toEye.z * fwd.z()))));
			if (sight > 45.0) throw new Probe.Fail("the camera does not look back at the player: the eye is " + String.format("%.1f", sight) + " degrees off its line of sight");
			if (sight < 0.5) throw new Probe.Fail("the eye lies on the camera's line of sight (" + String.format("%.2f", sight) + " degrees), so no shoulder offset shows");
			return "Leawind perspective current; camera is " + String.format("%.2f", distance) + " blocks from the eye (vanilla: up to 4.00); the eye is "
				+ String.format("%.1f", sight) + " degrees off the camera's line of sight (shoulder offset); " + String.format("%.1f", off) + " degrees off the player's facing (free camera, information only)";
		} finally {
			mc.options.setCameraType((CameraType) c.state.get("before"));
		}
	}
}
