package info.mudbourn.mmsuproot.map;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * What the running Minecraft contains. It tells the remapper whether a name still exists and lets
 * the access widener and mixin checks skip or report names that vanished.
 */
public final class GameClasses {
	private static final Logger LOGGER = LoggerFactory.getLogger("mms-uproot");
	private static final Info ABSENT = new Info(null, List.of(), Set.of(), Set.of(), false, Set.of(), Map.of(), Map.of());

	/** Members of one class, as {@code name} and {@code name+desc} strings. */
	public record Info(String superName, List<String> interfaces, Set<String> fields, Set<String> methods, boolean isInterface, Set<String> privateFields,
			Map<String, Integer> methodAccess, Map<String, Integer> fieldAccess) {
		public boolean hasField(String name, String desc) { return fields.contains(name + ":" + desc); }
		public boolean hasMethod(String name, String desc) { return methods.contains(name + desc); }
		public boolean hasFieldNamed(String name) { return fields.stream().anyMatch(f -> f.startsWith(name + ":")); }
		public boolean hasMethodNamed(String name) { return methods.stream().anyMatch(m -> m.startsWith(name + "(")); }
		/** Access flags of a method declared by this class, or -1. */
		public int methodFlags(String name, String desc) { return methodAccess.getOrDefault(name + desc, -1); }
		/** Access flags of a field declared by this class, or -1. */
		public int fieldFlags(String name, String desc) { return fieldAccess.getOrDefault(name + ":" + desc, -1); }
	}

	private static final int CACHE_MAGIC = 0x4D4D5343; // "MMSC"
	private static final int CACHE_FORMAT = 1;

	/** A jar that holds indexed classes. Opened once and kept: on a dedicated server the target class loader cannot see the game yet. A cached index opens it only when a class is read that the cache lacks. */
	private static final class Jar {
		private final Path path;
		private ZipFile zip;

		Jar(Path path, ZipFile zip) {
			this.path = path;
			this.zip = zip;
		}

		synchronized ZipFile open() throws IOException {
			if (zip == null) zip = new ZipFile(path.toFile());
			return zip;
		}
	}

	/** One class path entry as the cache saw it, and the classes it contributed to the index (empty when it holds no Minecraft). */
	private record JarKey(String path, long size, long mtime) { }

	private final ClassLoader loader;
	private final Set<String> names = new HashSet<>();
	private final Map<String, Jar> origin = new HashMap<>();
	private final Path cacheFile;
	private final String cacheVersion;
	private List<JarKey> keys = List.of();
	/** Per class path entry, in order: the class names it added to the index in zip order. */
	private final List<List<String>> perJar = new ArrayList<>();
	private final AtomicInteger fresh = new AtomicInteger();
	private boolean cacheHit;
	private final Map<String, List<String>> bySimpleName = new HashMap<>();
	private final Map<String, Info> infos = new ConcurrentHashMap<>();
	/** Answers of the class loader, for when no jar could be indexed: asked once per name, since every lookup walks the class path. */
	private final Map<String, Boolean> fallback = new ConcurrentHashMap<>();

	public GameClasses(ClassLoader loader, Collection<Path> classPath) {
		this(loader, classPath, null, null);
	}

	/**
	 * As above, with a cache file: when the class path entries (path, size, modified time) and {@code version} match what the file
	 * recorded, the index and the class members read by earlier runs come from it instead of the jars. A file that does not match
	 * or cannot be read is replaced by {@link #saveCache()}.
	 */
	public GameClasses(ClassLoader loader, Collection<Path> classPath, Path cacheFile, String version) {
		this.loader = loader;
		this.cacheFile = cacheFile;
		this.cacheVersion = version;
		long t0 = System.nanoTime();
		List<Path> candidates = new ArrayList<>();
		List<JarKey> found = new ArrayList<>();
		Set<Path> seen = new java.util.LinkedHashSet<>();
		for (Path p : classPath) {
			if (!Files.isRegularFile(p) || !seen.add(p.toAbsolutePath().normalize())) continue; // one jar listed twice must not make every name ambiguous
			candidates.add(p);
			found.add(keyOf(p));
		}
		this.keys = found;
		if (cacheFile != null && version != null && loadCache(candidates, found)) {
			cacheHit = true;
			LOGGER.info("Indexed {} Minecraft classes from the cache ({} ms)", names.size(), (System.nanoTime() - t0) / 1_000_000);
			return;
		}
		names.clear();
		origin.clear();
		bySimpleName.clear();
		infos.clear();
		perJar.clear();
		for (Path p : candidates) {
			List<String> added = new ArrayList<>();
			perJar.add(added);
			ZipFile zip = null;
			try {
				zip = new ZipFile(p.toFile());
				// a dev launch splits the game into a common jar and a client-only jar, and both hold Minecraft classes
				if (zip.getEntry("net/minecraft/world/level/Level.class") == null && zip.getEntry("net/minecraft/client/Minecraft.class") == null) {
					zip.close();
					continue;
				}
				// kept open on purpose: Info reads of the indexed classes come from these files for the life of the game, and the process end closes them
				final Jar open = new Jar(p, zip);
				LOGGER.info("Indexing Minecraft classes from {}", p.getFileName());
				zip.stream().map(ZipEntry::getName).filter(n -> n.startsWith("net/minecraft/") && n.endsWith(".class")).forEach(n -> {
					String cls = n.substring(0, n.length() - 6);
					if (!names.add(cls)) return; // a second jar holding the same class must neither replace its origin nor make its name ambiguous
					origin.put(cls, open);
					added.add(cls);
					if (cls.indexOf('$') < 0) bySimpleName.computeIfAbsent(cls.substring(cls.lastIndexOf('/') + 1), k -> new ArrayList<>()).add(cls);
				});
			} catch (IOException e) {
				LOGGER.warn("Could not index {}", p, e);
				if (zip != null) {
					try { zip.close(); } catch (IOException ignored) { }
				}
			}
		}
		LOGGER.info("Indexed {} Minecraft classes ({} ms)", names.size(), (System.nanoTime() - t0) / 1_000_000);
	}

	private static JarKey keyOf(Path p) {
		try {
			return new JarKey(p.toAbsolutePath().normalize().toString(), Files.size(p), Files.getLastModifiedTime(p).toMillis());
		} catch (IOException e) {
			return new JarKey(p.toAbsolutePath().normalize().toString(), -1, -1);
		}
	}

	/** Fills the index from the cache file; false (with the index left to be rebuilt) when it is missing, stale or damaged. */
	private boolean loadCache(List<Path> candidates, List<JarKey> found) {
		if (!Files.isRegularFile(cacheFile)) return false;
		try (DataInputStream in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(Files.newInputStream(cacheFile), 1 << 16), 1 << 16))) {
			if (in.readInt() != CACHE_MAGIC || in.readInt() != CACHE_FORMAT || !in.readUTF().equals(cacheVersion)) return false;
			int count = in.readInt();
			if (count != found.size()) return false;
			List<List<String>> lists = new ArrayList<>();
			for (int i = 0; i < count; i++) {
				JarKey key = new JarKey(in.readUTF(), in.readLong(), in.readLong());
				if (!key.equals(found.get(i))) return false;
				int n = in.readInt();
				List<String> added = new ArrayList<>(n);
				for (int j = 0; j < n; j++) added.add(in.readUTF());
				lists.add(added);
			}
			Map<String, Info> loaded = new HashMap<>();
			int infoCount = in.readInt();
			for (int i = 0; i < infoCount; i++) {
				String name = in.readUTF();
				String superName = in.readBoolean() ? in.readUTF() : null;
				int itfCount = in.readInt();
				List<String> itf = new ArrayList<>(itfCount);
				for (int j = 0; j < itfCount; j++) itf.add(in.readUTF());
				boolean isInterface = in.readBoolean();
				Map<String, Integer> fieldAccess = new HashMap<>();
				Set<String> privateFields = new HashSet<>();
				int fc = in.readInt();
				for (int j = 0; j < fc; j++) {
					String key = in.readUTF();
					int access = in.readInt();
					fieldAccess.put(key, access);
					if ((access & Opcodes.ACC_PRIVATE) != 0) privateFields.add(key);
				}
				Map<String, Integer> methodAccess = new HashMap<>();
				int mc = in.readInt();
				for (int j = 0; j < mc; j++) methodAccess.put(in.readUTF(), in.readInt());
				loaded.put(name, new Info(superName, List.copyOf(itf), new HashSet<>(fieldAccess.keySet()), new HashSet<>(methodAccess.keySet()), isInterface, privateFields, methodAccess, fieldAccess));
			}
			if (in.readInt() != CACHE_MAGIC) return false; // a cut-off file

			for (int i = 0; i < count; i++) {
				List<String> added = lists.get(i);
				if (added.isEmpty()) continue;
				Jar jar = new Jar(candidates.get(i), null);
				for (String cls : added) {
					names.add(cls);
					origin.put(cls, jar);
					if (cls.indexOf('$') < 0) bySimpleName.computeIfAbsent(cls.substring(cls.lastIndexOf('/') + 1), k -> new ArrayList<>()).add(cls);
				}
			}
			perJar.addAll(lists);
			loaded.forEach((k, v) -> { if (names.contains(k)) infos.put(k, v); });
			return !names.isEmpty();
		} catch (IOException | RuntimeException e) {
			names.clear();
			origin.clear();
			bySimpleName.clear();
			infos.clear();
			perJar.clear();
			return false;
		}
	}

	/**
	 * Writes the index and every class member list read so far, when that is more than the cache already held. Call it once the
	 * pre-launch work is done. A failure is ignored: the next start builds the index again.
	 */
	public synchronized void saveCache() {
		if (cacheFile == null || cacheVersion == null || names.isEmpty() || (cacheHit && fresh.get() == 0)) return;
		long t0 = System.nanoTime();
		Path tmp = cacheFile.resolveSibling(cacheFile.getFileName() + ".tmp");
		try {
			Files.createDirectories(cacheFile.toAbsolutePath().getParent());
			int written = 0;
			try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(Files.newOutputStream(tmp), 1 << 16), 1 << 16))) {
				out.writeInt(CACHE_MAGIC);
				out.writeInt(CACHE_FORMAT);
				out.writeUTF(cacheVersion);
				out.writeInt(keys.size());
				for (int i = 0; i < keys.size(); i++) {
					JarKey key = keys.get(i);
					out.writeUTF(key.path());
					out.writeLong(key.size());
					out.writeLong(key.mtime());
					List<String> added = i < perJar.size() ? perJar.get(i) : List.of();
					out.writeInt(added.size());
					for (String cls : added) out.writeUTF(cls);
				}
				List<Map.Entry<String, Info>> entries = new ArrayList<>();
				for (Map.Entry<String, Info> e : infos.entrySet()) {
					if (e.getValue() != ABSENT && origin.containsKey(e.getKey())) entries.add(e);
				}
				out.writeInt(entries.size());
				for (Map.Entry<String, Info> e : entries) {
					Info info = e.getValue();
					out.writeUTF(e.getKey());
					out.writeBoolean(info.superName() != null);
					if (info.superName() != null) out.writeUTF(info.superName());
					out.writeInt(info.interfaces().size());
					for (String i : info.interfaces()) out.writeUTF(i);
					out.writeBoolean(info.isInterface());
					out.writeInt(info.fieldAccess().size());
					for (Map.Entry<String, Integer> f : info.fieldAccess().entrySet()) {
						out.writeUTF(f.getKey());
						out.writeInt(f.getValue());
					}
					out.writeInt(info.methodAccess().size());
					for (Map.Entry<String, Integer> m : info.methodAccess().entrySet()) {
						out.writeUTF(m.getKey());
						out.writeInt(m.getValue());
					}
					written++;
				}
				out.writeInt(CACHE_MAGIC);
			}
			try {
				Files.move(tmp, cacheFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			} catch (IOException e) {
				Files.move(tmp, cacheFile, StandardCopyOption.REPLACE_EXISTING);
			}
			LOGGER.info("Saved the Minecraft class cache: {} classes, {} with members ({} ms)", names.size(), written, (System.nanoTime() - t0) / 1_000_000);
		} catch (IOException | RuntimeException e) {
			LOGGER.debug("Could not write the Minecraft class cache", e);
			try { Files.deleteIfExists(tmp); } catch (IOException ignored) { }
		}
	}

	public boolean has(String internalName) {
		if (names.contains(internalName)) return true;
		return names.isEmpty() && fallback.computeIfAbsent(internalName, n -> loader.getResource(n + ".class") != null);
	}

	/** The one class that kept {@code simpleName} but changed package, or null when unclear. */
	public String uniqueBySimpleName(String simpleName) {
		List<String> hits = bySimpleName.get(simpleName);
		return hits != null && hits.size() == 1 ? hits.get(0) : null;
	}

	/**
	 * As {@link #uniqueBySimpleName}, and when several classes carry the name, the one in the package that shares the most with
	 * {@code oldName}'s package, as long as it shares the area under net/minecraft (three segments) and no other class ties.
	 */
	public String uniqueNear(String oldName) {
		String simple = oldName.substring(oldName.lastIndexOf('/') + 1);
		List<String> hits = bySimpleName.get(simple);
		if (hits == null) return null;
		if (hits.size() == 1) return hits.get(0);
		String[] old = oldName.split("/");
		String best = null;
		int bestShared = 0;
		boolean tie = false;
		for (String hit : hits) {
			String[] parts = hit.split("/");
			int shared = 0;
			while (shared < parts.length - 1 && shared < old.length - 1 && parts[shared].equals(old[shared])) shared++;
			if (shared > bestShared) {
				best = hit;
				bestShared = shared;
				tie = false;
			} else if (shared == bestShared) {
				tie = true;
			}
		}
		return bestShared >= 3 && !tie ? best : null;
	}

	public int size() {
		return names.size();
	}

	public boolean indexed() {
		return !names.isEmpty();
	}

	public Optional<Info> info(String internalName) {
		Info info = infos.computeIfAbsent(internalName, this::read);
		return info == ABSENT ? Optional.empty() : Optional.of(info);
	}

	private static InputStream zipStream(Jar jar, String name) throws IOException {
		ZipFile zip = jar.open();
		ZipEntry entry = zip.getEntry(name + ".class");
		return entry == null ? null : zip.getInputStream(entry);
	}

	private Info read(String name) {
		Jar jar = origin.get(name);
		try (InputStream in = jar != null ? zipStream(jar, name) : loader.getResourceAsStream(name + ".class")) {
			if (in == null) return ABSENT;
			ClassReader reader = new ClassReader(in);
			Set<String> fields = new HashSet<>();
			Set<String> methods = new HashSet<>();
			Set<String> privateFields = new HashSet<>();
			Map<String, Integer> methodAccess = new HashMap<>();
			Map<String, Integer> fieldAccess = new HashMap<>();
			boolean itfFlag = (reader.getAccess() & Opcodes.ACC_INTERFACE) != 0;
			reader.accept(new ClassVisitor(Opcodes.ASM9) {
				@Override
				public FieldVisitor visitField(int access, String n, String desc, String sig, Object value) {
					fields.add(n + ":" + desc);
					fieldAccess.put(n + ":" + desc, access);
					if ((access & Opcodes.ACC_PRIVATE) != 0) privateFields.add(n + ":" + desc);
					return null;
				}

				@Override
				public MethodVisitor visitMethod(int access, String n, String desc, String sig, String[] ex) {
					methods.add(n + desc);
					methodAccess.put(n + desc, access);
					return null;
				}
			}, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
			String[] itf = reader.getInterfaces();
			if (jar != null) fresh.incrementAndGet();
			return new Info(reader.getSuperName(), List.of(itf), fields, methods, itfFlag, privateFields, methodAccess, fieldAccess);
		} catch (IOException e) {
			return ABSENT;
		}
	}

	/** Whether a Minecraft class is an interface in the running game; false for a class or a name the game lacks. */
	public boolean isInterface(String internalName) {
		return internalName.charAt(0) != '[' && names.contains(internalName) && info(internalName).map(Info::isInterface).orElse(false);
	}

	/**
	 * Whether a game-side type is an interface, also for Mojang's library classes outside the index (renderpearl, blaze3d, DFU):
	 * TRUE or FALSE, or null when the type is not the game's or cannot be read.
	 */
	public Boolean gameKind(String internalName) {
		if (internalName.charAt(0) == '[') return null;
		if (!names.contains(internalName) && !internalName.startsWith("com/mojang/")) return null;
		return info(internalName).map(Info::isInterface).orElse(null);
	}

	/** Whether a Minecraft class is a plain class (not an interface) in the running game. */
	public boolean isClass(String internalName) {
		return internalName.charAt(0) != '[' && names.contains(internalName) && info(internalName).map(i -> !i.isInterface()).orElse(false);
	}

	/** Finds a field by name and descriptor on a class or anything it extends or implements. */
	public boolean findField(String owner, String name, String desc) {
		return walk(owner, new HashSet<>(), i -> desc == null ? i.hasFieldNamed(name) : i.hasField(name, desc));
	}

	/** Whether the field is found on the class or something it extends and is private there, so the caller cannot read it. */
	public boolean isPrivateField(String owner, String name, String desc) {
		String key = name + ":" + desc;
		for (String c = owner; c != null; ) {
			Info info = info(c).orElse(null);
			if (info == null) return false;
			if (info.fields().contains(key)) return info.privateFields().contains(key);
			c = info.superName();
		}
		return false;
	}

	/**
	 * The class on or above {@code owner} (superclasses first, then interfaces) that declares the method, or null.
	 * The first hit wins, as a call would resolve it.
	 */
	public String declaringMethod(String owner, String name, String desc) {
		return declaring(owner, new HashSet<>(), i -> i.hasMethod(name, desc), name + desc, false);
	}

	/** As {@link #declaringMethod} for a field. */
	public String declaringField(String owner, String name, String desc) {
		return declaring(owner, new HashSet<>(), i -> i.hasField(name, desc), name + ":" + desc, true);
	}

	private String declaring(String owner, Set<String> seen, java.util.function.Predicate<Info> test, String key, boolean field) {
		if (owner == null || !seen.add(owner)) return null;
		Info info = info(owner).orElse(null);
		if (info == null) return null;
		if (test.test(info)) return owner;
		String up = declaring(info.superName(), seen, test, key, field);
		if (up != null) return up;
		for (String i : info.interfaces()) {
			up = declaring(i, seen, test, key, field);
			if (up != null) return up;
		}
		return null;
	}

	public boolean findMethod(String owner, String name, String desc) {
		return walk(owner, new HashSet<>(), i -> desc == null ? i.hasMethodNamed(name) : i.hasMethod(name, desc));
	}

	private boolean walk(String owner, Set<String> seen, java.util.function.Predicate<Info> test) {
		if (owner == null || !seen.add(owner)) return false;
		Info info = info(owner).orElse(null);
		if (info == null) return false;
		if (test.test(info)) return true;
		if (walk(info.superName(), seen, test)) return true;
		for (String i : info.interfaces()) if (walk(i, seen, test)) return true;
		return false;
	}
}
