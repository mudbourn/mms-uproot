package info.mudbourn.mmsuproot.map;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.objectweb.asm.Type;

/**
 * A hand-made Mojang rename table, read from a names-only resource: {@code renames.txt} takes 1.21.11 to 26.3,
 * {@code renames-26x.txt} takes the 26.1 and 26.2 builds (already Mojang-named) to 26.3.
 */
public final class Renames {
	/**
	 * One member rename. It applies to {@code owner} and to everything that extends or implements it.
	 * {@code args} (-1 for any) and {@code desc} (null for any) keep unrelated overloads out.
	 */
	private record Rule(String owner, String newName, int args, String desc) { }

	/** A static field read, or an int constant when {@code owner} is null (then {@code name} is the number), pushed as an extra constructor argument at index {@code position}. */
	public record Inserted(int position, String owner, String name, String desc) { }

	/** A constructor whose descriptor changed; calls pass the {@code inserted} fields as the new arguments. */
	public record Ctor(String oldDesc, String newDesc, List<Inserted> inserted) { }

	/**
	 * A constructor whose arguments a static helper converts: the helper takes the old arguments, as {@code helperDesc} declares them,
	 * and returns the new ones as an {@code Object[]}.
	 */
	public record CtorAdapt(String oldDesc, String newDesc, String helperOwner, String helperName, String helperDesc) { }

	/** An override whose 26.3 descriptor differs: {@code owner} is the 26.3 type that declares {@code newDesc}. */
	public record Bridge(String owner, String name, String oldDesc, String newDesc) { }

	/** A class under {@code owner} that declares {@code name desc} also answers the same arguments with the return type {@code ret}. */
	public record RetBridge(String owner, String name, String desc, String ret) { }
	private final List<RetBridge> retBridges = new ArrayList<>();

	/**
	 * A class under {@code owner} that declares {@code oldName oldDesc} (what 1.21.11 called the abstract method) also gets the 26.3
	 * method {@code newName newDesc}, which calls it; {@code helperOwner.helperName} (null for none) converts the result.
	 */
	public record ImplBridge(String owner, String oldName, String oldDesc, String newName, String newDesc, String helperOwner, String helperName) { }
	private final List<ImplBridge> implBridges = new ArrayList<>();

	/**
	 * One parameter's conversion in an {@link ArgBridge} or {@link LambdaAdapt}: {@code to} is a static {@code (new type) old type} helper, or null
	 * for a value that passes as it is; {@code after} (null for none) is a static {@code (new value, converted value)V} helper that runs once the call has returned.
	 */
	public record Conv(String[] to, String[] after) { }

	/**
	 * A class under {@code owner} that declares {@code oldName oldDesc} also gets {@code newName newDesc}, which converts each argument with
	 * {@code conv} (one entry per old parameter; the parameters the old descriptor never had sit together at {@code addedAt} in the new one), calls the old method and runs the
	 * {@code after} helpers. For an override whose parameters changed type, such as a save method that takes a value view in place of an NBT tag.
	 */
	public record ArgBridge(String owner, String oldName, String oldDesc, String newName, String newDesc, List<Conv> conv, int addedAt) { }
	private final List<ArgBridge> argBridges = new ArrayList<>();

	/**
	 * A lambda or method reference for a functional interface under {@code owner} whose method {@code name} was {@code oldDesc} and is {@code newDesc} now:
	 * it is made for the new shape, and runs through a static method of the mod class that converts each argument with {@code conv} (one entry per
	 * parameter, new descriptor order) and calls the old implementation.
	 */
	public record LambdaAdapt(String owner, String name, String oldDesc, String newDesc, List<Conv> conv) { }
	private final List<LambdaAdapt> lambdaAdapts = new ArrayList<>();

	/**
	 * A class whose direct superclass is {@code owner} and that declares no {@code name desc} gets one that returns what
	 * {@code helperOwner.helperName(this, arguments...)} answers. For a method 1.21.1 gave a body that 26.3 left abstract.
	 */
	public record DefaultImpl(String owner, String name, String desc, String helperOwner, String helperName) { }
	private final List<DefaultImpl> defaultImpls = new ArrayList<>();

	public List<DefaultImpl> defaultImpls() {
		return defaultImpls;
	}

	public List<ArgBridge> argBridges() {
		return argBridges;
	}

	public List<LambdaAdapt> lambdaAdapts() {
		return lambdaAdapts;
	}

	/** Reads {@code H.to} or {@code -} or {@code H.to!H.after} entries, comma separated. */
	private static List<Conv> convs(String text, String line) {
		List<Conv> out = new ArrayList<>();
		for (String part : text.split(",")) {
			if (part.equals("-")) {
				out.add(new Conv(null, null));
				continue;
			}
			int bang = part.indexOf('!');
			out.add(new Conv(helper(bang < 0 ? part : part.substring(0, bang), line), bang < 0 ? null : helper(part.substring(bang + 1), line)));
		}
		return out;
	}

	public List<ImplBridge> implBridges() {
		return implBridges;
	}

	public List<RetBridge> retBridges() {
		return retBridges;
	}

	/**
	 * Where one old handler parameter gets its value: the new parameter {@code index} (when not negative), the static no-argument
	 * helper {@code helperOwner.helperName} (when set), or else the default, null, 0 or false by the parameter's type.
	 */
	public record Arg(int index, String helperOwner, String helperName) {
		public static Arg param(int index) {
			return new Arg(index, null, null);
		}
	}

	/** A mixin handler (by its mixin class and name) that takes the target's {@code newDesc} parameters, a callback last, and calls the old handler with {@code args}, one per old parameter before its callback. */
	public record Handler(String mixin, String name, String newDesc, List<Arg> args, String[] guard, int[] opSpec, int[] locals) { }

	/** A mixin target (26.3 name) that inherits {@code name} where 1.21.11 declared it as {@code desc}; the superclass declares it as {@code superDesc}. */
	public record Inherited(String target, String name, String desc, String superDesc) { }

	private final Map<String, List<CtorAdapt>> ctorAdapts = new HashMap<>(); // owner (26.3 name) -> adapters
	private final Map<String, String> callDescs = new HashMap<>(); // "owner.name olddesc" -> new desc
	private final Map<String, String[]> callInsts = new HashMap<>(); // "owner.name desc" -> {helper owner, helper name}
	private final List<Bridge> bridges = new ArrayList<>();
	private final List<Inherited> inherited = new ArrayList<>();
	private final Map<String, Handler> handlers = new HashMap<>(); // "mixin class.handler" -> rule
	private final Map<String, String> mixinTargets = new HashMap<>(); // "mixin class old target" -> new target (26.3 names)
	private final Map<String, List<String>> mixinAlso = new HashMap<>(); // mixin class -> classes added to its targets (26.3 names)
	private final Map<String, String> mixinMethods = new HashMap<>(); // "mixin class.handler" -> the method string its injector names (26.3 names)
	private final Map<String, List<Ctor>> ctors = new HashMap<>(); // owner (26.3 name) -> adapters
	private final Map<String, String> classes = new HashMap<>();
	private final List<String[]> packages = new ArrayList<>();
	private final Map<String, List<Rule>> methods = new HashMap<>(); // old name -> rules
	private final Map<String, List<Rule>> fields = new HashMap<>();
	private final Map<String, String> fieldOwners = new HashMap<>();
	private final Map<String, String[]> casts = new HashMap<>(); // class (26.3 name) -> {helper owner, helper name}
	private final Map<String, String[]> invokerParams = new HashMap<>(); // "mixin interface.method" -> {old descriptor, extra parameter types}
	private final Map<String, String[]> instanceTests = new HashMap<>(); // class (26.3 name) -> {helper owner, helper name}
	private final Map<String, String[]> callMoves = new HashMap<>(); // "owner.name desc" (26.3 names) -> {new owner, new name[, new desc]}
	private final Map<String, String> fieldGets = new HashMap<>(); // "owner.name" (26.3 names) -> getter name
	private final Map<String, String> annotationStrings = new HashMap<>(); // text inside a mixin annotation string -> what it becomes
	private final Map<String, Map<String, String>> ldcStrings = new HashMap<>(); // mod class -> a string constant in its code -> what it becomes
	private final Map<String, Map<String, String>> mixinAnnotationStrings = new HashMap<>(); // mixin class -> text inside its annotation strings -> what it becomes
	private final Map<String, String> injectAts = new HashMap<>(); // mixin target string of a call -> the string it becomes
	private final Map<String, String[]> fieldMoves = new HashMap<>(); // "owner.name" (26.3 names) -> {new owner, new name}
	private final Map<String, String[]> fieldSets = new HashMap<>(); // "owner.name" (26.3 names) -> {helper owner or null, helper or setter name}
	private final Set<String> callDrops = new HashSet<>(); // "owner.name desc" (26.3 names)
	private final Set<String> optionals = new HashSet<>(); // "mixin class.handler"
	private final Set<String> typesOnly = new HashSet<>(); // 1.21.11 classes whose class rule is valid for type uses only
	private final Set<String> interfaces = new HashSet<>(); // classes of other mods' libraries that are interfaces now (the game's own are read from the game)
	private final Map<String, String> superSwaps = new HashMap<>(); // mod class -> the class it extends in place of its own superclass
	private final Map<String, String> superDefaults = new HashMap<>(); // superclass (26.3 name) -> the class every mod class that extends it extends instead

	/** The tables of a mod built for the 1.21.1 era: the 1.21.11 rules, then the rules for what changed between 1.21.1 and 1.21.11. */
	public static final String[] RULES_1211_ERA = {"/uproot/renames.txt", "/uproot/renames-1211.txt"};

	public static Renames load() {
		return load("/uproot/renames.txt");
	}

	/** Reads the table in the class path resource {@code resource}; a missing one gives an empty table. */
	public static Renames load(String resource) {
		try (InputStream in = Renames.class.getResourceAsStream(resource)) {
			if (in == null) return new Renames();
			return parse(new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8)));
		} catch (IOException e) {
			throw new RuntimeException("Could not read the rename table " + resource, e);
		}
	}

	/** Reads the tables in the class path resources {@code resources}, in order, into one: later rules add to earlier ones. A missing one adds nothing. */
	public static Renames load(String... resources) {
		Renames r = new Renames();
		for (String resource : resources) {
			try (InputStream in = Renames.class.getResourceAsStream(resource)) {
				if (in != null) parse(new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8)), r);
			} catch (IOException e) {
				throw new RuntimeException("Could not read the rename table " + resource, e);
			}
		}
		return r;
	}

	/** Reads a table from text in the {@code renames.txt} format. */
	public static Renames parse(BufferedReader reader) throws IOException {
		return parse(reader, new Renames());
	}

	private static Renames parse(BufferedReader reader, Renames r) throws IOException {
		String line;
		while ((line = reader.readLine()) != null) {
			line = line.strip();
			if (line.isEmpty() || line.charAt(0) == '#') continue;
			String[] p = line.split("\\s+");
			switch (p[0]) {
			case "class" -> r.classes.put(p[1], p[2]);
			case "package" -> r.packages.add(new String[] {p[1] + "/", p[2] + "/"});
			case "method" -> r.methods.computeIfAbsent(p[2], k -> new ArrayList<>()).add(rule(p));
			case "field" -> r.fields.computeIfAbsent(p[2], k -> new ArrayList<>()).add(rule(p));
			case "ctor" -> r.ctors.computeIfAbsent(p[1], k -> new ArrayList<>()).add(ctor(p, line));
			case "fieldowner" -> r.fieldOwners.put(p[1], p[2]);
			case "castadapt" -> {
				int dot = p[2].lastIndexOf('.');
				r.casts.put(p[1], new String[] {p[2].substring(0, dot), p[2].substring(dot + 1)});
			}
			case "instanceadapt" -> {
				int dot = p[2].lastIndexOf('.');
				r.instanceTests.put(p[1], new String[] {p[2].substring(0, dot), p[2].substring(dot + 1)});
			}
			case "invokerparam" -> r.invokerParams.put(p[1] + "." + p[2], new String[] {p[3], p[4]});
			case "callmove" -> r.callMoves.put(p[1] + "." + p[2] + " " + p[3], p.length > 6 ? new String[] {p[4], p[5], p[6]} : new String[] {p[4], p[5]});
			case "fieldmove" -> r.fieldMoves.put(p[1] + "." + p[2], new String[] {p[3], p[4]});
			case "fieldget" -> r.fieldGets.put(p[1] + "." + p[2], p[3]);
			case "fieldset" -> {
				int dot = p[3].lastIndexOf('.');
				r.fieldSets.put(p[1] + "." + p[2], dot < 0 ? new String[] {null, p[3]} : helper(p[3], line));
			}
			case "optional" -> r.optionals.add(p[1] + "." + p[2]);
			case "typesonly" -> r.typesOnly.add(p[1]);
			case "interface" -> r.interfaces.add(p[1]);
			case "super" -> r.superSwaps.put(p[1], p[2]);
			case "superdefault" -> r.superDefaults.put(p[1], p[2]);
			case "calldrop" -> r.callDrops.add(p[1] + "." + p[2] + " " + p[3]);
			case "retbridge" -> {
				if (p.length != 5) throw new IllegalStateException("Bad retbridge rule: " + line);
				r.retBridges.add(new RetBridge(p[1], p[2], p[3], p[4]));
			}
			case "implbridge" -> {
				if (p.length != 6 && p.length != 7) throw new IllegalStateException("Bad implbridge rule: " + line);
				String[] h = p.length == 7 ? helper(p[6], line) : new String[] {null, null};
				r.implBridges.add(new ImplBridge(p[1], p[2], p[3], p[4], p[5], h[0], h[1]));
			}
			case "argbridge" -> {
				if (p.length != 7 && p.length != 8) throw new IllegalStateException("Bad argbridge rule: " + line);
				List<Conv> conv = convs(p[6], line);
				if (conv.size() != Type.getArgumentTypes(p[3]).length) throw new IllegalStateException("An argbridge wants one conversion per old parameter: " + line);
				r.argBridges.add(new ArgBridge(p[1], p[2], p[3], p[4], p[5], conv, p.length == 8 ? Integer.parseInt(p[7]) : 0));
			}
			case "defaultimpl" -> {
				if (p.length != 5) throw new IllegalStateException("Bad defaultimpl rule: " + line);
				String[] h = helper(p[4], line);
				r.defaultImpls.add(new DefaultImpl(p[1], p[2], p[3], h[0], h[1]));
			}
			case "lambdaadapt" -> {
				if (p.length != 6) throw new IllegalStateException("Bad lambdaadapt rule: " + line);
				List<Conv> conv = convs(p[5], line);
				if (conv.size() != Type.getArgumentTypes(p[4]).length || Type.getArgumentTypes(p[3]).length != conv.size()) throw new IllegalStateException("A lambdaadapt wants one conversion per parameter, and as many parameters old and new: " + line);
				r.lambdaAdapts.add(new LambdaAdapt(p[1], p[2], p[3], p[4], conv));
			}
			case "ldc" -> {
				if (p.length != 4) throw new IllegalStateException("Bad ldc rule: " + line);
				r.ldcStrings.computeIfAbsent(p[1], k -> new HashMap<>()).put(p[2], p[3]);
			}
			case "annotation" -> {
				if (p.length != 3) throw new IllegalStateException("Bad annotation rule: " + line);
				r.annotationStrings.put(p[1], p[2]);
			}
			case "mixinannotation" -> {
				if (p.length != 4) throw new IllegalStateException("Bad mixinannotation rule: " + line);
				r.mixinAnnotationStrings.computeIfAbsent(p[1], k -> new HashMap<>()).put(p[2], p[3]);
			}
			case "injectat" -> {
				if (p.length != 7) throw new IllegalStateException("Bad injectat rule: " + line);
				r.injectAts.put("L" + p[1] + ";" + p[2] + p[3], "L" + p[4] + ";" + p[5] + p[6]);
			}
			case "calldesc" -> r.callDescs.put(p[1] + "." + p[2] + " " + p[3], p[4]);
			case "callinst" -> r.callInsts.put(p[1] + "." + p[2] + " " + p[3], helper(p[4], line));
			case "bridge" -> r.bridges.add(bridge(p, line));
			case "handler" -> {
				Handler h = handler(p, line);
				r.handlers.put(h.mixin() + "." + h.name(), h);
			}
			case "mixinmethod" -> {
				if (p.length != 4) throw new IllegalStateException("Bad mixinmethod rule: " + line);
				r.mixinMethods.put(p[1] + "." + p[2], p[3]);
			}
			case "mixintarget" -> {
				if (p.length != 4) throw new IllegalStateException("Bad mixintarget rule: " + line);
				r.mixinTargets.put(p[1] + " " + p[2], p[3]);
			}
			case "mixinalso" -> {
				if (p.length != 3) throw new IllegalStateException("Bad mixinalso rule: " + line);
				r.mixinAlso.computeIfAbsent(p[1], k -> new ArrayList<>()).add(p[2]);
			}
			case "inherited" -> {
				if (p.length != 4 && p.length != 5) throw new IllegalStateException("Bad inherited rule: " + line);
				r.inherited.add(new Inherited(p[1], p[2], p[3], p.length == 5 ? p[4] : p[3]));
			}
			case "ctoradapt" -> {
				String[] h = helper(p[4], line);
				String helperDesc = p.length > 5 ? p[5] : Type.getMethodDescriptor(Type.getType(Object[].class), Type.getArgumentTypes(p[2]));
				r.ctorAdapts.computeIfAbsent(p[1], k -> new ArrayList<>()).add(new CtorAdapt(p[2], p[3], h[0], h[1], helperDesc));
			}
			default -> { }
			}
		}
		return r;
	}

	/** Applies class and package renames to a Mojang internal name. Returns the input when none applies. */
	public String cls(String name) {
		String exact = classes.get(name);
		if (exact != null) return exact;
		int dollar = name.indexOf('$');
		String outer = dollar < 0 ? name : name.substring(0, dollar);
		String suffix = dollar < 0 ? "" : name.substring(dollar);
		String renamed = classes.get(outer);
		if (renamed != null) return renamed + suffix;
		for (String[] p : packages) {
			if (outer.startsWith(p[0])) return p[1] + outer.substring(p[0].length()) + suffix;
		}
		return name;
	}

	/**
	 * Reads {@code ctor OWNER OLDDESC NEWDESC POS=FOWNER.FIELD:FDESC...}. Only the shapes the remapper can
	 * emit are accepted: one inserted field of one slot, placed last or just before a one-slot last argument.
	 */
	private static Ctor ctor(String[] p, String line) {
		if (p.length != 5 || !p[2].startsWith("(") || !p[3].startsWith("(")) throw new IllegalStateException("Bad ctor rule: " + line);
		Matcher k = Pattern.compile("(\\d+)=#(-?\\d+)").matcher(p[4]);
		if (k.matches()) {
			int at = Integer.parseInt(k.group(1));
			if (at != Type.getArgumentTypes(p[2]).length || Type.getArgumentTypes(p[3]).length != at + 1) throw new IllegalStateException("An int constant goes last: " + line);
			return new Ctor(p[2], p[3], List.of(new Inserted(at, null, k.group(2), "I")));
		}
		Matcher m = Pattern.compile("(\\d+)=([\\w/$]+)\\.(\\w+):(L[\\w/$]+;)").matcher(p[4]);
		if (!m.matches()) throw new IllegalStateException("Unsupported ctor insertion (one object-typed static field only): " + line);
		int pos = Integer.parseInt(m.group(1));
		Type[] old = Type.getArgumentTypes(p[2]);
		Type[] now = Type.getArgumentTypes(p[3]);
		boolean last = pos == old.length;
		boolean beforeLast = pos == old.length - 1 && old[pos].getSize() == 1;
		if (now.length != old.length + 1 || !(last || beforeLast)) throw new IllegalStateException("Unsupported ctor shape: " + line);
		return new Ctor(p[2], p[3], List.of(new Inserted(pos, m.group(2), m.group(3), m.group(4))));
	}

	/** The adapter for {@code invokespecial owner.<init>desc}, both in 26.3 names, or null. */
	public Ctor ctor(String owner, String desc) {
		List<Ctor> list = ctors.get(owner);
		if (list == null) return null;
		for (Ctor c : list) if (c.oldDesc.equals(desc)) return c;
		return null;
	}

	/** Splits {@code pkg/Class.method} into {class, method}. */
	private static String[] helper(String ref, String line) {
		int dot = ref.lastIndexOf('.');
		if (dot <= 0 || dot == ref.length() - 1) throw new IllegalStateException("Bad helper reference (want pkg/Class.method): " + line);
		return new String[] {ref.substring(0, dot), ref.substring(dot + 1)};
	}

	/** Reads {@code bridge OWNER NAME OLDDESC NEWDESC}: the new descriptor keeps the old parameters first and may add more after them. */
	private static Bridge bridge(String[] p, String line) {
		if (p.length != 5 || !p[3].startsWith("(") || !p[4].startsWith("(")) throw new IllegalStateException("Bad bridge rule: " + line);
		Type[] old = Type.getArgumentTypes(p[3]);
		Type[] now = Type.getArgumentTypes(p[4]);
		if (now.length < old.length || !Type.getReturnType(p[3]).equals(Type.getReturnType(p[4]))) throw new IllegalStateException("A bridge keeps the return type and only adds parameters at the end: " + line);
		for (int i = 0; i < old.length; i++) {
			if (old[i].getSort() != now[i].getSort() || (old[i].getSort() < Type.ARRAY && !old[i].equals(now[i]))) throw new IllegalStateException("A bridge may only narrow object parameters: " + line);
		}
		return new Bridge(p[1], p[2], p[3], p[4]);
	}

	/**
	 * Reads {@code handler MIXIN NAME NEWDESC ARGMAP}. NEWDESC lists the target's parameters and then the callback; ARGMAP has one
	 * comma-separated entry per old parameter before the old callback: a new parameter index, or null or false for the default of the
	 * parameter's type (null, 0 or false), or {@code pkg/Helper.method} for a static no-argument helper that returns the value.
	 */
	private static Handler handler(String[] p, String line) {
		// an optional sixth field, if=pkg/Helper.method: a static boolean method of the target's parameters that says whether the handler runs
		if (p.length < 5 || p.length > 8 || !p[3].startsWith("(")) throw new IllegalStateException("Bad handler rule: " + line);
		String[] guard = null;
		int[] opSpec = null;
		int[] locals = null;
		for (int i = 5; i < p.length; i++) {
			if (p[i].startsWith("if=")) guard = helper(p[i].substring(3), line);
			else if (p[i].startsWith("locals=")) {
				// one entry per local variable the old handler captured after its callback: the index of the new parameter, or null
				String[] parts = p[i].substring(7).split(",");
				locals = new int[parts.length];
				for (int k = 0; k < parts.length; k++) locals[k] = parts[k].equals("null") ? -1 : Integer.parseInt(parts[k]);
			}
			else if (p[i].startsWith("op=")) {
				String[] parts = p[i].substring(3).split(",");
				opSpec = new int[parts.length];
				for (int k = 0; k < parts.length; k++) opSpec[k] = parts[k].startsWith("c") ? -Integer.parseInt(parts[k].substring(1)) - 1 : Integer.parseInt(parts[k]);
			} else throw new IllegalStateException("Bad handler rule: " + line);
		}
		List<Arg> args = new ArrayList<>();
		if (!p[4].equals("-")) {
			for (String entry : p[4].split(",")) {
				if (entry.matches("\\d+")) args.add(Arg.param(Integer.parseInt(entry)));
				else if (entry.equals("null") || entry.equals("false")) args.add(new Arg(-1, null, null));
				else {
					String[] h = helper(entry, line);
					args.add(new Arg(-1, h[0], h[1]));
				}
			}
		}
		return new Handler(p[1], p[2], p[3], args, guard, opSpec, locals);
	}

	/** The {@code handler} rule for the handler method {@code name} of the mixin class {@code mixin}, or null. */
	public Handler handler(String mixin, String name) {
		return handlers.isEmpty() ? null : handlers.get(mixin + "." + name);
	}

	/** The method string (name and descriptor, 26.3 names) the {@code mixinmethod} rule gives the injector {@code handler} of {@code mixin}, or null. */
	public String mixinMethod(String mixin, String handler) {
		return mixinMethods.isEmpty() ? null : mixinMethods.get(mixin + "." + handler);
	}

	/** The classes a mixin class's {@code mixintarget} rules replace, old to new (26.3 names); empty for most classes. */
	public Map<String, String> mixinTargetsOf(String mixin) {
		if (mixinTargets.isEmpty()) return Map.of();
		Map<String, String> out = new HashMap<>();
		String prefix = mixin + " ";
		for (Map.Entry<String, String> e : mixinTargets.entrySet()) if (e.getKey().startsWith(prefix)) out.put(e.getKey().substring(prefix.length()), e.getValue());
		return out;
	}

	/** The classes a {@code mixinalso} rule adds to the targets of a mixin class (26.3 names); empty for most classes. */
	public List<String> mixinAlsoTargets(String mixin) {
		return mixinAlso.isEmpty() ? List.of() : mixinAlso.getOrDefault(mixin, List.of());
	}

	/** The 26.3 class a mixin class targets in place of {@code oldTarget} (see the {@code mixintarget} rule), or null. */
	public String mixinTarget(String mixin, String oldTarget) {
		return mixinTargets.isEmpty() ? null : mixinTargets.get(mixin + " " + oldTarget);
	}

	/** The adapter for {@code invokespecial owner.<init>desc}, both in 26.3 names, or null. */
	public CtorAdapt ctorAdapt(String owner, String desc) {
		List<CtorAdapt> list = ctorAdapts.get(owner);
		if (list == null) return null;
		for (CtorAdapt c : list) if (c.oldDesc.equals(desc)) return c;
		return null;
	}

	/** The call descriptor to use for a virtual call of {@code owner.name desc} (26.3 names), or null. */
	public String callDesc(String owner, String name, String desc) {
		return callDescs.get(owner + "." + name + " " + desc);
	}

	/** The static helper {owner, name} an instance call of {@code owner.name desc} goes to, or null. */
	public String[] callInst(String owner, String name, String desc) {
		return callInsts.get(owner + "." + name + " " + desc);
	}

	/** Whether a call descriptor or instance redirect is named {@code name}, so callers can skip the hierarchy walk. */
	public boolean hasCallRule(String name) {
		for (String key : callDescs.keySet()) if (key.substring(key.indexOf('.') + 1).startsWith(name + " ")) return true;
		for (String key : callInsts.keySet()) if (key.substring(key.indexOf('.') + 1).startsWith(name + " ")) return true;
		return false;
	}

	public List<Inherited> inherited() {
		return inherited;
	}

	public List<Bridge> bridges() {
		return bridges;
	}

	private static Rule rule(String[] p) {
		int args = -1;
		String desc = null;
		if (p.length > 4) {
			if (p[4].startsWith("(")) desc = p[4];
			else args = Integer.parseInt(p[4]);
		}
		return new Rule(p[1], p[3], args, desc);
	}

	public boolean hasMethod(String name) {
		return methods.containsKey(name);
	}

	public boolean hasField(String name) {
		return fields.containsKey(name);
	}

	/**
	 * The new name of a method. {@code ancestors} are the 26.3 names of the owner and everything it
	 * extends or implements, or null when the owner is unknown (then only {@code *} rules apply).
	 * {@code args} is the argument count (-1 unknown) and {@code mojangDesc} the descriptor in 1.21.11 names (or null).
	 */
	public String method(Collection<String> ancestors, String name, int args, String mojangDesc) {
		return pick(methods.get(name), ancestors, name, args, mojangDesc);
	}

	public String field(Collection<String> ancestors, String name) {
		return pick(fields.get(name), ancestors, name, -1, null);
	}

	private String pick(List<Rule> rules, Collection<String> ancestors, String name, int args, String desc) {
		if (rules == null) return name;
		String wildcard = null;
		for (Rule r : rules) {
			if (r.args >= 0 && args >= 0 && r.args != args) continue;
			if (r.desc != null && desc != null && !r.desc.equals(desc)) continue;
			if (r.owner.equals("*")) wildcard = r.newName;
			else if (ancestors != null && ancestors.contains(cls(r.owner))) return r.newName;
		}
		return wildcard != null ? wildcard : name;
	}

	/** The class that now holds the static constants of {@code owner}, or null. */
	public String fieldOwner(String owner) {
		return fieldOwners.get(owner);
	}

	/** Where a static field read now goes, as {new owner, new name}, or null. Owner and name are 26.3 names. */
	public String[] fieldMove(String owner, String name) {
		return fieldMoves.get(owner + "." + name);
	}

	/** Where a static call now goes, as {new owner, new name} with the same descriptor, or null. All 26.3 names. */
	/** {helper owner, helper name} for a checkcast to the class, or null. */
	public String[] castAdapt(String cls) {
		return casts.get(cls);
	}

	/** {old descriptor, extra parameter types} of an {@code invokerparam} rule for the mixin interface method, or null. */
	public String[] invokerParam(String mixinClass, String method) {
		return invokerParams.get(mixinClass + "." + method);
	}

	/** {helper owner, helper name} for an instanceof test of the class, or null. */
	public String[] instanceAdapt(String cls) {
		return instanceTests.get(cls);
	}

	public String[] callMove(String owner, String name, String desc) {
		return callMoves.get(owner + "." + name + " " + desc);
	}

	/** The no-argument method that a read of the field {@code owner.name} (26.3 names) goes to now, or null. */
	public String fieldGet(String owner, String name) {
		return fieldGets.get(owner + "." + name);
	}

	/** Whether any field read or write rule is named {@code name}, so callers can skip the hierarchy walk. */
	public boolean hasFieldRule(String name) {
		for (String key : fieldGets.keySet()) if (key.substring(key.indexOf('.') + 1).equals(name)) return true;
		for (String key : fieldSets.keySet()) if (key.substring(key.indexOf('.') + 1).equals(name)) return true;
		return false;
	}

	/** {helper owner or null, helper or setter name} for a write of the field {@code owner.name} (26.3 names), or null. */
	public String[] fieldSet(String owner, String name) {
		return fieldSets.get(owner + "." + name);
	}

	/** The classes the call rules ({@code callinst}, {@code callmove}) send calls to. */
	public Set<String> helperOwners() {
		Set<String> out = new java.util.TreeSet<>();
		for (String[] h : callInsts.values()) out.add(h[0]);
		for (String[] h : callMoves.values()) out.add(h[0]);
		return out;
	}

	/** Whether any class rule holds for types only. */
	public boolean hasTypesOnly() {
		return !typesOnly.isEmpty();
	}

	/** Whether an {@code interface} rule says the class, a library class that was a class in 1.21.11, is an interface now. */
	public boolean isInterface(String name) {
		return !interfaces.isEmpty() && interfaces.contains(name);
	}

	/** Whether the class rule for the 1.21.11 class {@code mojangName} holds for types and signatures only (see the {@code typesonly} rule). */
	public boolean typesOnly(String mojangName) {
		return !typesOnly.isEmpty() && typesOnly.contains(mojangName);
	}

	/** The class a mod class extends in place of its own superclass, or null (see the {@code super} rule). */
	public String superSwap(String modClass) {
		return superSwaps.get(modClass);
	}

	/** The class every mod class whose direct superclass is {@code superClass} (26.3 name) extends instead, or null (see the {@code superdefault} rule). */
	public String superDefault(String superClass) {
		return superDefaults.isEmpty() ? null : superDefaults.get(superClass);
	}

	/** Whether the injector handler {@code method} of the mixin class is allowed to find no target even in strict mode. */
	public boolean optional(String mixinClass, String method) {
		return optionals.contains(mixinClass + "." + method);
	}

	/** Whether the call {@code owner.name desc} (26.3 names) is dropped. */
	public boolean callDrop(String owner, String name, String desc) {
		return !callDrops.isEmpty() && callDrops.contains(owner + "." + name + " " + desc);
	}

	/** Every {@code calldrop} rule as {@code owner.name desc} (26.3 names). */
	public Set<String> callDrops() {
		return Set.copyOf(callDrops);
	}

	/** Whether any call drop is named {@code name}, so callers can skip the hierarchy walk. */
	public boolean hasCallDrop(String name) {
		for (String key : callDrops) if (key.substring(key.indexOf('.') + 1).startsWith(name + " ")) return true;
		return false;
	}

	/** The {@code mixinannotation} rules of one mixin class: text inside its annotation strings, and what it becomes there. Empty for most classes. */
	public Map<String, String> mixinAnnotationStrings(String mixin) {
		return mixinAnnotationStrings.getOrDefault(mixin, Map.of());
	}

	/** String constants of one mod class that a rule replaces whole (a registry id the class registers under, say). */
	public Map<String, String> ldcStrings(String owner) {
		return ldcStrings.getOrDefault(owner, Map.of());
	}

	/** The mixin {@code @At} target strings that are retargeted, from the 26.3 form of the 1.21.11 target to the new one. */
	public Map<String, String> annotationStrings() {
		return annotationStrings;
	}

	public Map<String, String> injectAts() {
		return injectAts;
	}

	/** Whether any call redirect is named {@code name}, so callers can skip the hierarchy walk. */
	public boolean hasCallMove(String name) {
		for (String key : callMoves.keySet()) if (key.substring(key.indexOf('.') + 1).startsWith(name + " ")) return true;
		return false;
	}
}
