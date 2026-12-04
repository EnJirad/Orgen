# Cleanup report

This records what was moved, renamed or removed during the rebrand, and why. The
guiding rule was: **nothing functional was deleted**. No working subsystem was
rewritten, and no file was removed purely because it looked unused.

## 1. Identity migration

| Before | After |
| --- | --- |
| `applicationId` / namespace `com.jarves.mh` | `com.orqen.harness` |
| Package path `app/src/main/java/com/jarves/mh` | `app/src/main/java/com/orqen/harness` |
| JNI symbols `Java_com_jarves_mh_runtime_NativeSpawn_*` | `Java_com_orqen_harness_runtime_NativeSpawn_*` |
| Hardcoded `/data/data/com.jarves.mh/cache/` in `CMakeLists.txt` | `/data/data/com.orqen.harness/cache/` |
| `PocketDevApp.kt` | `OrqenApp.kt` |
| `PocketDevApp` composable | `OrqenApp` |
| `PocketTheme*`, `PocketOrange`, `PocketBlue`, `PocketGreen`, `PocketBackground`, `PocketSurface`, `PocketSurfaceVariant`, `PocketOutline` | `OrqenTheme*`, `OrqenEmerald`, `OrqenMint`, `OrqenTeal`, `OrqenBackground`, `OrqenSurface`, `OrqenSurfaceVariant`, `OrqenOutline` |
| Theme `Theme.PocketDev` | `Theme.Orqen` |
| SharedPreferences `pocket_preferences` / `pocket_secrets` | `orqen_preferences` / `orqen_secrets` |
| Keystore alias `pocket-provider-key` | `orqen-provider-key` |
| `mobile-harness-update.json` | `orqen-update.json` |
| `fdroid/com.jarves.mh.yml` | `fdroid/com.orqen.harness.yml` |
| `versionCode 12` / `versionName 1.0.11` | `versionCode 1` / `versionName 1.0.0` |

The preference and Keystore renames are safe because Orqen ships under a new
application ID: there is no installed population whose existing encrypted secrets
would become unreadable. Users migrating from Mobile Harness do a fresh install
anyway, since the package name differs.

**Counts verified:** 61 Kotlin source files were moved (one of them renamed), 29 test
files were moved, and nothing was dropped. `git status` shows 90 deletions against 70
main sources + 30 test sources, and the difference is exactly the 8 new
`intelligence/` files plus `IntelligenceScreen.kt`, `OrqenApp.kt` (renamed) and the new
engine test.

## 2. Removed files

| File | Reason | Verified safe because |
| --- | --- | --- |
| `res/drawable/ic_launcher.xml`, `ic_launcher_background.xml`, `ic_launcher_foreground.xml` | Replaced by the supplied brand PNG mipmaps and adaptive XML | The only references were the two `mipmap-anydpi` files, which were replaced in the same change; `grep` for `@drawable/ic_launcher` afterwards returns nothing |
| `res/mipmap-anydpi/ic_launcher.xml`, `ic_launcher_round.xml` | Legacy (pre-API 26) adaptive stubs | `minSdk` is 28, so `mipmap-anydpi-v26` always applies |
| `assets/readme/*.png` (7 files) + `logo.svg` | Upstream screenshots showing Mobile Harness branding | Documentation-only; README rewritten and no longer references them |

No Kotlin file was deleted. No dependency was removed from `build.gradle.kts`.

## 3. Deletions that were considered and rejected

| Candidate | Why it survived |
| --- | --- |
| `OnDeviceRea.kt`, `ReaCompanionClient.kt`, `ReaWorkspace.kt` | Reachable from the workspace UI; removing them would remove a feature |
| `AndroidBuildSupport.kt`, `AndroidProjectTemplateGenerator.kt` | Used by the Android project workflow |
| `SkillLibrary.kt`, `AgentSkillSession.kt`, `ManagedMcpServers.kt`, `McpConnectionTest.kt` | Backed by live screens and tests |
| `BoundedFileReads.kt` | Guards memory on large file reads; referenced by the workspace |
| Legacy locales `values-es|zh|ar|hi|ru|el` | They still provide a usable translation; removing them would remove functionality. Thai and English are the *supported* pair, the rest are best-effort |
| `third_party/talloc` | Vendored source required by the CMake build |
| `dist/`, `scripts/` | Offline bundle tooling; still part of the release process |

Nothing in this list was removed. Where a subsystem looked redundant, the reference
check came first: JNI bindings, resource references, Gradle task wiring and runtime
scripts were all inspected before any judgement.

## 4. Configuration that had to move with the identity

These were not "duplications removed"; they were single sources of truth that
hardcoded the old identity and would have broken silently:

| Location | Problem if left alone |
| --- | --- |
| `app/src/main/cpp/CMakeLists.txt` (`_PATH_TMP=/data/data/com.jarves.mh/cache/`) | PRoot would use a path that does not exist under the new package, so the guest would fail at startup rather than at build time |
| `data/ApiKeyVault.kt` (`pocket_secrets`, `pocket-provider-key`) | Encrypted credentials would be written under a legacy name; rebranded storage naming |
| `data/AppPreferences.kt`, `ui/LocaleHelper.kt` (`pocket_preferences`) | Settings and the persisted language would live under a legacy name in two different places |
| `fdroid/com.jarves.mh.yml` | F-Droid metadata would not match the application ID |
| `build.gradle.kts` release and privacy URLs | Update checks and the privacy link still pointed at the upstream repository |

The JNI symbol rename is the highest-risk item in this list: a package rename without
updating `pocket_spawn.c` compiles cleanly and fails only when the runtime is first
started. All three symbols were migrated together, and `CMakeLists.txt` and the C
sources were grepped for the old path afterwards.


## 5. What was deliberately *not* restructured

- **Single Gradle module.** Splitting `runtime/` or `intelligence/` into modules would
  add build complexity for no runtime benefit at this size.
- **Agent drivers.** `ClaudeRuntimeBridge`, `DshRuntimeBridge` and
  `AntigravityRuntimeBridge` were left as three separate implementations. They differ
  in authentication, session headers, tool naming and error shapes; a "unified"
  driver would be a rewrite with a high chance of regressing working flows.
- **`Models.kt` as one file.** It is imported by every layer; splitting it now would
  be churn without value.
- **The loopback gateway architecture.** Rewriting prompt assembly would risk prompt
  caching and is explicitly out of scope.

## 6. Remaining known issues

1. `runtime/`, `network/`, `backup/` and `update/` import `ui.AppStrings` for
   localized text. This is a layering violation, documented in
   [`DEPENDENCY_MAP.md`](DEPENDENCY_MAP.md) with the correct future fix.
2. The custom-provider surface is still a single profile (one base URL, one key, one
   protocol). Multiple independent profiles and a Gemini adapter are not implemented;
   see [`docs/providers/CUSTOM_PROVIDER_GUIDE.md`](../providers/CUSTOM_PROVIDER_GUIDE.md).
3. Compilation and instrumented verification require GitHub Actions; see
   [`docs/testing/VERIFICATION_REPORT.md`](../testing/VERIFICATION_REPORT.md).
