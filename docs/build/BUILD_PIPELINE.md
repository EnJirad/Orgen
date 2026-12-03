# Orqen build pipeline

Orqen is built **only on GitHub Actions**. No APK is compiled on the phone or on
a developer laptop; the phone only downloads the finished artifact.

| Item | Value |
| --- | --- |
| Workflow | `.github/workflows/android-build.yml` |
| Runner | `ubuntu-latest` (GitHub-hosted) |
| JDK | Temurin 17 |
| Android SDK | API 36, build-tools 36.0.0 |
| NDK | 28.2.13676358 (falls back to the newest available 28.x) |
| CMake | 3.22.1 |
| Gradle | wrapper (`gradle-8.14-bin`) with caching via `gradle/actions/setup-gradle` |
| Task | `assembleOnlineRelease` |
| Output | `debug.apk` at the repository root, plus `debug.apk.sha256` |

## What the workflow does

1. Checks out the repository **including the `third_party/proot` and
   `third_party/libandroid-shmem` submodules** — the PRoot loader and the
   `android-shmem` shim are compiled from them, so a checkout without
   submodules cannot build the native bridge.
2. Installs JDK 17, the Android SDK, build tools, CMake and the NDK.
3. Restores the release keystore from Actions secrets and **verifies its
   SHA-256 certificate fingerprint** against `docs/build/signing-fingerprint.txt`.
   A mismatch fails the build instead of publishing an APK that cannot update
   an existing install.
4. Builds the unsigned `online` release APK (arm64-v8a, `minSdk` 28,
   `targetSdk` 28 — the proven PRoot execution path).
5. Aligns and signs the APK with `apksigner` using **v1 + v2 + v3** signatures,
   then verifies the signature schemes and the signer certificate.
6. Writes `docs/build/build-info.json` (run number, commit, NDK, size, hash).
7. Uploads the APK as a run artifact **and** commits `debug.apk`,
   `debug.apk.sha256` and `docs/build/build-info.json` back to `main`.

## Downloading the APK on the phone

Open the raw file URL in the phone browser:

```
https://github.com/EnJirad/Orgen/raw/main/debug.apk
```

The repository root copy is refreshed by every successful CI run, so the link
never changes. Each build also appears under the run's **Artifacts** section
(`orqen-debug-apk-<run number>`) and carries a SHA-256 checksum file.

## Version codes

CI passes `-PappVersionCode=$((1000 + run_number))`, so every published build
has a higher `versionCode` than the previous one. Combined with the fixed
signing key, Android installs new builds as in-place updates and keeps app data.

## Why the build is not run locally

The project builds PRoot from source with the NDK, which is slow and
memory-heavy on a phone. The phone is used only to install the finished APK.
