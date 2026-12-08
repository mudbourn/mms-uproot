# CLAUDE.md

## What this is

mms-uproot is a Fabric compatibility layer for the MMS pack. It rewrites the
original, unmodified jars of mods with no 26.3 build (1.21.11, 26.1 or 26.2
builds) in memory at load time so they run on Minecraft 26.3. It never
redistributes them, and nothing from a target mod lives in this repo beyond
names.

Oh The Biomes We've Gone and CorgiLib were the first target. Nether Descent,
Bura, Mob AI Tweaks and Furnish must also stay supported.

## Build and run

Minecraft 26.3, Fabric loader 0.20.1, Fabric API 0.165.0+26.3, Loom
1.19-SNAPSHOT, Java 25. The version is `mod_version` in `gradle.properties`.

- `./gradlew compileJava` checks the build. `./gradlew build` makes the jar.
- `runUprootServer` runs a dedicated server on `run-server/mods`.
- `runUprootClient` runs a client on `run-client/mods`.
- `uprootProbe` runs the dev client in `run/` that the probe harness drives
  (`info.mudbourn.mmsuproot.probe`), in a fresh world with a fixed seed.
- Each run first writes `config/fabric_loader_dependencies.json` for the mods
  in its folder, because Loader checks dependencies before any mod code runs.

## Layout

`src/main/java/info/mudbourn/mmsuproot/`:

- `boot/`: pre-launch entry, mod source detection (`ModSource`), mixin audit
  and error handling, the report.
- `remap/` and `map/`: the 1.21.11 intermediary remapper and the name tables.
- `disable/`: rules that switch off parts of a mod that cannot be bridged.
- `shim/`, `mixin/`: replacements for removed 26.3 API and hooks into 26.3.
- `data/`: data file conversion (features, structures, legacy formats).
- `probe/`, `tool/`: the probe harness and tools such as IntersectTool.

`src/main/resources/uproot/` holds the rule files. Each explains its format in
its header: `renames.txt` (1.21.11 to 26.3), `renames-1211.txt` (1.21.1 era),
`renames-26x.txt` (26.1/26.2 to 26.3), `disable.txt`, `dead-hooks.txt`,
`aliases.txt`, `fabric-api-aliases.txt`, `intersect-*.txt`.

`research/` is gitignored: the plan (`plan/`), the reference mapper
(`tools/uproot-map/`), `refdata/` jars, `STATUS.md` and `PLAYTEST.md`.

## Rules aimed at old builds

When a target mod gets a native 26.3 build, remove every rule in
`disable.txt` and the rename tables aimed at its old build. A `stub` rule
empties every method body, and left on a native 26.3 jar it once returned a
null interpolation handler and crashed MMSLive01 (fixed in 1.0.3). The same
goes for MMS mods: their 26.3 builds are native and need no rules.

## Releases

`.github/workflows/` holds the thin caller for the release engine in
mms-pack. Keep it identical to mms-pack's `_caller-template.yml`. A new
uproot build reaches the pack through Server Testing like any other mod.

## Never make the server thread wait on chunks

Rewritten code and shims run on the server thread like any mod. The full rule
is in `~/.claude/mms-repo-rules.md`: never load a chunk synchronously on the
server thread; read possibly unloaded positions through
`getChunkSource().getChunkNow` and treat null as not loaded.
