<div align="center">

  <img src="assets/brand/png/logo/orqen-lockup-horizontal-on-dark-1700.png" alt="Orqen" width="360" />

  ### *The autonomous AI development workspace for Android.*

  **Run coding agents, edit projects, execute real Linux commands, and preview live web servers — entirely on your phone.**

  <br />

  [![Android 9+](https://img.shields.io/badge/Android-9%2B-3DDC84?style=flat-square&logo=android&logoColor=white)](#requirements)
  [![ARM64](https://img.shields.io/badge/CPU-ARM64-10B981?style=flat-square)](#requirements)
  [![MIT License](https://img.shields.io/badge/License-MIT-6EE7B7?style=flat-square&logo=opensourceinitiative&logoColor=white)](LICENSE)

  <br />

  [**Download the latest APK**](https://github.com/EnJirad/Orgen/raw/main/debug.apk) &nbsp;•&nbsp;
  [**Architecture**](docs/architecture/OVERVIEW.md) &nbsp;•&nbsp;
  [**Build from source**](#build-from-source) &nbsp;•&nbsp;
  [**Custom providers**](docs/providers/CUSTOM_PROVIDER_GUIDE.md)

</div>

---

Orqen turns an Android phone into a self-contained development machine. A hardened
ARM64 Ubuntu environment runs behind a native process bridge, three coding agents
drive it, and Orqen's own intelligence engine keeps the context sent to a model
small without hiding the facts the model needs.

## What Orqen does

- **Three agent drivers, kept as they were designed.** Claude Code, DeepSeek Harness
  and Antigravity each keep their own protocol, authentication and tool surface.
- **A real Linux runtime.** An Ubuntu PRoot rootfs runs through a C/C++ JNI spawn
  bridge with foreground services, checkpointing and health checks.
- **Projects, files, terminal and web preview.** Browse and edit a project, run
  commands, and open a local dev server in an in-app browser.
- **Providers and models.** Built-in providers plus a custom endpoint that speaks
  Anthropic Messages or OpenAI-style wire formats.
- **Orqen Intelligence Engine.** Command-aware tool-output processing, context
  deduplication, freshness detection and honest token accounting
  ([design](docs/intelligence/ORQEN_INTELLIGENCE_ENGINE.md)).
- **Thai and English**, both complete, switchable and persisted.

## Requirements

| Item | Requirement |
| --- | --- |
| Android | 9.0 (API 28) or newer |
| CPU | ARM64 (`arm64-v8a`) |
| Storage | ~2 GB free for the runtime and toolchains |
| Network | Needed for online builds, runtime download and model APIs |

## Install

1. Download [`debug.apk`](https://github.com/EnJirad/Orgen/raw/main/debug.apk).
2. Allow installation from your browser or file manager when prompted.
3. Open Orqen and finish the setup wizard.

Every published APK is signed with the **same persistent release key**, so a newer
build installs straight over an older one with no uninstall and no data loss. The
certificate is recorded in [`docs/build/SIGNING.md`](docs/build/SIGNING.md).

## Build from source

Orqen is built on GitHub Actions, never on the phone.

- Workflow: [`.github/workflows/android-build.yml`](.github/workflows/android-build.yml)
- Pipeline and signing policy: [`docs/build/BUILD_PIPELINE.md`](docs/build/BUILD_PIPELINE.md)

```bash
gh workflow run android-build.yml --repo EnJirad/Orgen
```

The workflow checks out the repository with its native submodules, installs JDK 17,
Android SDK 36, build-tools 36.0.0, NDK 28.2.13676358 and CMake 3.22.1, builds
`assembleOnlineRelease`, signs it, verifies the certificate fingerprint, and commits
the result as `debug.apk` at the repository root.

Local builds are possible for development if you have the same toolchain:

```bash
./gradlew assembleOnlineRelease
```

## Project layout

```
app/src/main/java/com/enjirad/orqen/
├── data/          preferences and the Keystore-backed credential vault
├── model/         providers, agents, projects, sessions, messages
├── network/       provider API client and helpers
├── runtime/       PRoot runtime, JNI bridge, agent drivers, gateways
├── intelligence/  Orqen Intelligence Engine
├── backup/        encrypted backup and restore
├── update/        in-app update manifest handling
├── ui/            Jetpack Compose screens, theme and view model
├── MainActivity.kt
└── CrashGuard.kt
app/src/main/cpp/  JNI spawn bridge, PRoot launcher, talloc, shmem
```

Full detail: [`docs/architecture/PROJECT_STRUCTURE.md`](docs/architecture/PROJECT_STRUCTURE.md).

## Documentation

| Document | Contents |
| --- | --- |
| [Architecture overview](docs/architecture/OVERVIEW.md) | Layers, runtime, data flow |
| [Project structure](docs/architecture/PROJECT_STRUCTURE.md) | Package responsibilities |
| [Dependency map](docs/architecture/DEPENDENCY_MAP.md) | Who depends on what |
| [Cleanup report](docs/architecture/CLEANUP_REPORT.md) | What moved, what was removed and why |
| [Preserved core systems](docs/architecture/PRESERVED_CORE_SYSTEMS.md) | Functionality kept intact |
| [Intelligence engine](docs/intelligence/ORQEN_INTELLIGENCE_ENGINE.md) | Optimization design and measurement |
| [Branding guide](docs/branding/BRANDING_GUIDE.md) | Logo, colour, type and voice |
| [Thai localization](docs/localization/THAI_LOCALIZATION.md) | Language coverage and rules |
| [Custom providers](docs/providers/CUSTOM_PROVIDER_GUIDE.md) | Endpoint, protocol and capability setup |
| [Verification report](docs/testing/VERIFICATION_REPORT.md) | What was tested and what was not |

## Privacy

Orqen runs everything on-device. Conversations, files, credentials and command
output stay on the phone, except for the requests you deliberately send to a model
provider. API keys are encrypted with an Android Keystore AES-256-GCM key and never
written to plain settings files.

## License and attribution

Orqen is released under the [MIT License](LICENSE).

Orqen is a derivative work based on the open-source **Mobile Harness** project by
[techjarves](https://github.com/techjarves/Mobile-Harness). The original MIT
copyright notice is preserved in [`LICENSE`](LICENSE); additional attribution for
bundled third-party components is recorded in [`ATTRIBUTION.md`](ATTRIBUTION.md).

<div align="center">
  <sub>Orqen — built for developers who happen to be away from a desk.</sub>
</div>
