package info.mudbourn.mmsuproot.data;

import java.util.List;
import java.util.Map;

public final class OldLoot {
	static final List<String> FOLDERS = List.of(
		"loot_table",
		"item_modifier",
		"predicate");

	private OldLoot() { }

	public static boolean readsFrom(String path) {
		return path.endsWith(".json") && FOLDERS.stream().anyMatch(folder -> path.startsWith(folder + "/"));
	}

	public static boolean matches(Object root) {
		Object first = root instanceof List<?> list && !list.isEmpty() ? list.get(0) : root;
		if (first instanceof Map<?, ?> m && !m.containsKey("type") && (m.get("function") instanceof String || m.get("condition") instanceof String)) return true;
		return listsOldLoot(root);
	}

	private static boolean listsOldLoot(Object value) {
		if (value instanceof List<?> list) return list.stream().anyMatch(OldLoot::listsOldLoot);
		if (!(value instanceof Map<?, ?> m)) return false;
		boolean conditions = keyed(
			m.get("conditions"),
			"condition");
		boolean functions = keyed(
			m.get("functions"),
			"function");
		return conditions || functions || m.values().stream().anyMatch(OldLoot::listsOldLoot);
	}

	static boolean keyed(Object o, String key) {
		return o instanceof List<?> list
			&& !list.isEmpty()
			&& list.stream().allMatch(x -> x instanceof Map<?, ?> m && m.containsKey(key));
	}
}
