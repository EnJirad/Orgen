# Dependency map

Measured from the actual `import com.enjirad.orqen.*` statements in each package.

## Package-level edges

```
            ┌──────────────────────────────────────────┐
            │                    ui/                   │
            │  79→runtime  63→model  21→network        │
            │  14→ui 9→backup 5→data 4→intelligence    │
            │  2→update                                │
            └───────┬───────────┬──────────┬───────────┘
                    │           │          │
      ┌─────────────▼──┐  ┌─────▼─────┐ ┌──▼────────┐
      │    runtime/    │  │  backup/  │ │ update/   │
      │ 43→model       │  │ 2→data    │ │ 1→ui      │
      │ 12→ui          │  │ 1→ui      │ └───────────┘
      │ 4→intelligence │  └───────────┘
      │ 3→network      │
      │ 3→data         │
      └───────┬────────┘
              │
   ┌──────────▼───────────┐   ┌──────────────┐   ┌───────────────┐
   │     network/         │   │    data/     │   │ intelligence/ │
   │ 2→ui 1→model         │   │ 13→model     │   │ (no internal  │
   │                      │   │ 3→intelligence│  │  deps at all) │
   └──────────────────────┘   └──────────────┘   └───────────────┘
                                     │
                              ┌──────▼──────┐
                              │   model/    │  (leaf: depends on nothing)
                              └─────────────┘
```

## Verified facts

- `model/` is a true leaf: zero internal imports.
- `intelligence/` is a true leaf: it imports only `org.json` and the Kotlin/Java
  standard library. This is deliberate — the engine must be usable from a provider
  gateway, a unit test or a future worker thread without dragging in Android types.
- `data/` depends on `model/` (13 edges) and `intelligence/` (3 edges, for
  `IntelligenceConfig` persistence).
- `runtime/` depends on `model/`, `network/`, `data/`, `intelligence/`.
- `ui/` depends on everything, as expected for the top layer.

## Known upward edges

Three packages reach *up* into `ui/`:

| Consumer | Imported from `ui` | Why |
| --- | --- | --- |
| `runtime/` | `AppStrings` (×14) | Drivers must render user-facing status text in the selected language |
| `runtime/` | `localizedTitle`, `localizedLabel` | Provider/model labels |
| `network/`, `backup/`, `update/` | `AppStrings` | Progress and error messages |

This is a real layering violation, kept on purpose. `AppStrings` is a thin wrapper
around `Context.getString`, so the alternative — threading a string resolver through
every driver and installer — would touch a dozen working call sites for no behavioural
gain. It is recorded here rather than hidden.

If this is ever cleaned up, the correct move is to introduce a
`localization/StringResolver` interface owned by `model/`, implemented in `ui/`, and
injected at the few construction points that already receive a `Context`.

## Cycles

No package-level cycle exists at compile time. Two behavioural cycles are worth
knowing about:

1. `MainViewModel` (ui) calls `RuntimeBridge` (runtime) which calls back into
   `MainViewModel`-owned callbacks for streaming. This is a normal
   observer relationship, not a dependency cycle.
2. `OrqenIntelligence.config` is written by `AppPreferences` and read by the engine.
   The engine itself has no setter path back into preferences, so there is no cycle.

## Native boundary

```
Kotlin  NativeSpawnProcess  ──JNI──▶  pocket_spawn.c  ──fork/exec──▶  prootloader
                                                                          │
                                                                     proot (GPL-2.0)
                                                                          │
                                                                   talloc, android-shmem
```

The JNI symbol names are derived from the Kotlin package
(`Java_com_enjirad_orqen_runtime_NativeSpawn_*`). Renaming the package without updating
`pocket_spawn.c` would break native lookup at runtime, not at compile time, so the
three symbols were migrated together and are listed in the cleanup report.

## Build-time dependencies

| Dependency | Version | Source |
| --- | --- | --- |
| Android Gradle Plugin | 8.13.2 | declared in build script |
| Kotlin | 2.2.21 | declared in build script |
| compileSdk / targetSdk | 36 / 28 | `build.gradle.kts` |
| minSdk | 28 | `build.gradle.kts` |
| NDK | 28.2.13676358 | CI installs it; overridable with `-PorqenNdkVersion` |
| CMake | 3.22.1 | CI installs it |
| Build tools | 36.0.0 | CI installs it |
| `third_party/proot` | git submodule | termux/proot |
| `third_party/libandroid-shmem` | git submodule | termux/libandroid-shmem |
| `third_party/talloc` | vendored source | LGPL-3.0 |
