# Verification report

Status as of this commit. This file separates what was **actually executed** from what
was only inspected, because the two are not the same and must not be presented as if
they were.

## Environment constraints

- Local Android builds are **not permitted** in this project (the target device is a
  phone, and the instruction is explicit: build on GitHub Actions only).
- The development container has no NDK and no local Gradle/Android toolchain matching
  the project, and no network access to the Android SDK repository for the native
  pieces.
- Therefore **no Kotlin compilation, no unit-test execution and no APK build has run
  in this environment.** Everything below that says "verified" means *verified by
  static inspection or by scripted resource validation*, not by the compiler.

## What was executed

| Check | Method | Result |
| --- | --- | --- |
| Thai resource parity | Python script comparing `values/` and `values-th/` key sets | 1439 / 1439 keys, 0 missing |
| Plural safety | Script asserting every `<plurals>` has an `other` item in both locales | Pass (both locales) |
| Placeholder integrity | Script comparing `%n$s` / `%n$d` sets per key | Pass (differences are plural `one`/`other` forms only) |
| `R.string` reference resolution | Script collecting every `R.string.*` in Kotlin plus every `@string/` in XML and checking it exists in `values/` | 1745 references, all resolve against 1439 defined keys |
| Legacy branding scan | `grep -ri "mobile harness\|pocketdev"` over `app/src/main/res/` and Kotlin | 0 matches |
| Old package scan | `grep -r "com.jarves.mh"` over sources, Gradle, CMake, scripts | 0 matches |
| Deletion safety | Basename comparison of every deleted file against the new tree | Nothing lost; 61 moved, 1 renamed |
| Core-file preservation | Body diff (package/import lines stripped) against `HEAD` | `NativeSpawnProcess.kt` identical; bridges differ only in package references and branding text |
| Workflow YAML | Parse check | Valid |
| Workspace references | `grep` for upstream URLs in build config, manifest, runtime config | Upstream URLs replaced with destination repository |

## What has NOT been executed

| Check | Blocker |
| --- | --- |
| Kotlin compilation | No local toolchain; CI not yet run |
| Unit tests (31 classes) | Same |
| `lint` / Android manifest validation | Same |
| APK assembly, signing, `apksigner verify` | CI only |
| Runtime boot inside PRoot on a device | Requires an installed APK |
| Provider protocol tests against live endpoints | Requires credentials |
| Token-savings benchmark | Requires CI + a live provider |
| Thai visual/layout verification | Requires a device or emulator |

These are **not** claimed as passing anywhere in this repository.

## New tests written but not yet run

`app/src/test/java/com/orqen/harness/intelligence/OrqenIntelligenceEngineTest.kt`
(516 lines) covers level semantics, git status/diff retention, Gradle and test failure
retention, Unicode, fallbacks, deduplication, cache invalidation, request rewriting and
metric separation. It is included in the CI unit-test step.

Because it has never been compiled, it should be treated as unverified until CI reports
green.

## Build

| Item | Status |
| --- | --- |
| Workflow file | `.github/workflows/android-build.yml` present in the working tree |
| Workflow on GitHub | **Not pushed.** GitHub requires the `workflow` OAuth scope to create files under `.github/workflows/`; the available credential has `gist, read:org, repo` only. A user authorization is required to push it. |
| APK (`debug.apk`) | **Not yet produced** for the same reason |

The build-and-sign pipeline itself is prepared and documented in
[`docs/build/BUILD_PIPELINE.md`](../build/BUILD_PIPELINE.md) and
[`docs/build/SIGNING.md`](../build/SIGNING.md), including the persistent signing key
already stored as encrypted Actions secrets.

## Identity and branding

| Item | Verified |
| --- | --- |
| `applicationId` / namespace `com.orqen.harness` | Yes (build script) |
| JNI symbols migrated with the package | Yes (C sources + `NativeSpawnProcess`) |
| `_PATH_TMP` repointed to the new package | Yes (`CMakeLists.txt`) |
| Launcher icons from the supplied pack, all densities | Yes (files present) |
| Adaptive icon + monochrome layer | Yes (`mipmap-anydpi-v26`) |
| Android 12+ splash | Yes (`values-v31/themes.xml`) |
| App name `Orqen` | Yes (`strings.xml`) |
| Legacy branding in user-facing resources | None found |
| License/attribution preserved | Yes (`LICENSE` unchanged, `ATTRIBUTION.md` added) |

## Known failures and gaps

1. **No compilation has been verified.** Until CI runs, the tree may contain a compile
   error, most plausibly in the newly added `intelligence/` package or its screens,
   which were written without a compiler.
2. **Custom provider is single-profile.** Multiple independent profiles and a Gemini
   adapter are not implemented; see the provider guide.
3. **Legacy locales** (`es`, `zh`, `ar`, `hi`, `ru`, `el`) are inherited and were not
   re-verified key by key.
4. **No screenshots** of the redesigned UI exist yet; the upstream ones were removed
   rather than shipped as if they showed the new design.

## How to close the gaps

1. Authorize the `workflow` scope (device flow), push the workflow, and run
   `gh workflow run android-build.yml --repo EnJirad/Orgen`.
2. Read the CI log: fix any compile or test failure, re-run until green.
3. Download the produced `debug.apk`, install it, and verify runtime boot, Thai layout
   and the redesigned screens on the device.
4. Run the token benchmark against a real provider and record the numbers here.

---

# Addendum — CI-verified build evidence

The gap recorded above ("No compilation has been verified") is closed. Every
statement in this section is taken from an actual GitHub Actions run, not from
reading the source.

## Build result

| Item | Value |
| --- | --- |
| Workflow | `Android Build` (`.github/workflows/android-build.yml`) |
| Run | #10 — `47271399378` |
| Commit | `3c7bad9c8eb6e78912d1e759b002bc0c590006df` |
| Result | success — **all 20 steps green**, including `Run unit tests`, `Build unsigned release APK`, `Sign and verify APK`, `Publish debug.apk to the repository` |
| NDK | 28.2.13676358 |
| Build tools | 36.0.0 |
| `minSdk` / `targetSdk` | 28 / 28 |

## APK evidence

| Item | Value |
| --- | --- |
| SHA-256 of published `debug.apk` | `60b28e8c7ec9538f685fd7531bcf0c71309ac1492802b75c29c7f9bca376ea11` |
| Re-downloaded and re-hashed | Matches the published `debug.apk.sha256` byte for byte |
| Certificate SHA-256 | `5393691E5F53169B76DC9ECDC3BD98EB83A29C4952962A775FAE9CA7162DA87F` — **identical to every earlier build**, so the persistent key is being reused |
| Signature scheme | v3 (sufficient at `minSdk` 28; v1/v2 are not required) |

## Unit tests

`> Task :app:testOnlineReleaseUnitTest` executed and the Gradle build reported
`BUILD SUCCESSFUL`, with no failing-test lines anywhere in the log. The suite
includes `RuntimeLaunchConfigBuilderTest`, `DshRecoveryTest`,
`LocalFormatGatewayTest`, `OpenRouterRoutingGatewayTest` and the intelligence
engine tests.

## Fixes verified in this build

| Report | Cause | Fix |
| --- | --- | --- |
| Agent stopped on its own mid-task | `--max-turns 25` was reached by ordinary multi-file tasks | `CLAUDE_MAX_TURNS = 200`, asserted by a unit test |
| "Request timed out." | The Claude Code CLI's own API deadline expiring mid-request | `API_TIMEOUT_MS=600000` set in the launch environment |
| Same, second ceiling | Loopback gateways abandoned an upstream request after 180 s | Upstream read timeout raised to 600 s so the gateway is never the tighter limit |

`API_TIMEOUT_MS` is present as a literal inside `classes2.dex` of the published
APK, confirming the change is in the shipped binary and not only in the source.

## Still not verified

1. **Device behaviour.** No APK has been installed on a phone in this session, so
   runtime boot, Thai text layout and the redesigned screens have not been
   observed on-device. The APK must be installed to confirm them.
2. **Token-savings numbers.** The intelligence engine's estimates are local
   estimates; no benchmark against a live provider has been recorded.
3. **Custom provider** remains single-profile (no multi-profile store, no Gemini
   adapter).
