# Project structure

Package responsibilities inside the single `app` module.

```
app/
├── build.gradle.kts          namespace com.orqen.harness, compileSdk 36, minSdk 28
├── src/main/
│   ├── AndroidManifest.xml
│   ├── cpp/                  native bridge
│   ├── res/                  resources, 14 string files, th + en complete
│   └── java/com/orqen/harness/
│       ├── MainActivity.kt
│       ├── CrashGuard.kt
│       ├── data/
│       ├── model/
│       ├── network/
│       ├── runtime/
│       ├── intelligence/
│       ├── backup/
│       ├── update/
│       └── ui/
└── src/test/java/com/orqen/harness/   31 test classes
```

## `data/`

| File | Responsibility |
| --- | --- |
| `AppPreferences.kt` | Typed accessors over SharedPreferences: provider profile, selected agent, language, theme, project state, intelligence configuration, backup/restore of settings |
| `ApiKeyVault.kt` | AES-256-GCM encryption with an Android Keystore key; the only place secrets are read or written |

Rules: nothing in `data/` knows about Compose or about HTTP. Secrets never leave the
vault as plaintext except to be placed into a request header or a guest environment
variable.

## `model/`

One file, `Models.kt`, holding the shared vocabulary: `ProviderKind`,
`ProviderProtocol`, `ProviderProfile`, `AgentKind`, `Project`, `ChatSession`,
`ChatMessage`, toolchain descriptors and the derived helpers (`defaultDshApiForProvider`,
`parseCustomProviderHeaders`).

Keeping these in one file is deliberate: they are referenced from every layer and
splitting them would create import churn with no benefit.

## `network/`

| File | Responsibility |
| --- | --- |
| `ProviderApiClient.kt` | Model discovery and connection validation per protocol |
| `LocalNetwork.kt` | Loopback sockets for the gateways |
| `GitHubClient.kt` | Release/runtime metadata lookups |
| `SkillDirectory.kt` | Skill catalogue fetching |
| `ReaCompanionClient.kt` | On-device companion helper |

## `runtime/`

The largest package (27 files). Grouped by concern:

**Execution and process management**
`RuntimeBridge.kt` (environment + launch contract), `NativeSpawnProcess.kt` (JNI),
`RuntimeExecutionService.kt`, `RuntimeSetupService.kt`, `BoundedFileReads.kt`.

**Installation and health**
`RuntimeInstaller.kt`, `RuntimeBundleStorage.kt`, `RuntimeCompatibility.kt`,
`RootfsRepair.kt`.

**Agent drivers**
`AgentDriver.kt`, `ClaudeRuntimeBridge.kt`, `DshRuntimeBridge.kt`,
`AntigravityRuntimeBridge.kt`, `AntigravityAuthController.kt`.

**Protocol gateways**
`LocalFormatGateway.kt`, `OpenRouterRoutingGateway.kt`.

**Project and workspace tooling**
`WorkspaceGit.kt`, `WorkspaceCheckpoints.kt`, `AndroidBuildSupport.kt`,
`AndroidProjectTemplateGenerator.kt`, `AndroidAppInstaller.kt`,
`AndroidAppInstallReceiver.kt`.

**Skills and MCP**
`SkillLibrary.kt`, `AgentSkillSession.kt`, `ManagedMcpServers.kt`,
`McpConnectionTest.kt`.

## `intelligence/`

| File | Responsibility |
| --- | --- |
| `IntelligenceModel.kt` | `OutputLevel`, `AgentRole`, `TaskContext`, `IntelligenceConfig`, `OptimizationResult`, `MetricsSnapshot` |
| `OrqenIntelligence.kt` | Process-wide singleton: config, caches, metrics, shared engine |
| `OrqenIntelligenceEngine.kt` | The orchestrator: classify → process → deduplicate → measure |
| `CommandClassifier.kt` | Maps a tool call to a `CommandKind` |
| `OutputProcessors.kt` | 14 command-aware processors plus the `Out` helpers |
| `ContextIntelligence.kt` | Bounded, session-scoped dedupe and freshness cache |
| `TokenEstimator.kt` | Clearly-labelled estimation, plus `IntelligenceMetrics` |
| `ToolContextOptimizer.kt` | Applies the engine to live Anthropic/OpenAI request bodies |

## `backup/`

`BackupManager`, `BackupCrypto`, `BackupService`: encrypted ZIP export/import of
projects and settings. Secrets are re-encrypted rather than exported in plaintext.

## `update/`

`AppUpdater`-style manifest handling against `APP_UPDATE_MANIFEST_URL`. It reads a
manifest; it does not invent a release that does not exist.

## `ui/`

19 files, dominated by three large screens.

| File | Responsibility |
| --- | --- |
| `MainViewModel.kt` | The single state holder: `AppUiState`, all user actions, runtime orchestration |
| `OrqenApp.kt` | Root scaffold, primary navigation, hooking feature screens together |
| `AgentScreen.kt` | Agent chat surface and provider configuration flow |
| `SettingsScreenModern.kt` | Categorised settings with accordion sections |
| `IntelligenceScreen.kt` | Intelligence engine settings and analytics |
| `TerminalScreen.kt` | Interactive shell |
| `ReaWorkspace.kt` | Project workspace, file tree, editor, web preview entry |
| `SkillsScreen.kt`, `McpServersScreen.kt`, `ProjectChatsSheet.kt` | Secondary surfaces |
| `LocaleHelper.kt` | Applies and persists the selected language |
| `theme/` | Colour, typography, shape tokens |
| `MarkdownText.kt`, `SyntaxHighlighter.kt`, `AndroidBuildText.kt` | Rendering helpers |
| `ModelLabels.kt`, `WorkspaceGitUi.kt`, `BackupRestoreUi.kt`, `RecoveryScreen.kt`, `WhatsNewDialog.kt` | Shared UI fragments |

## `cpp/`

| File | Responsibility |
| --- | --- |
| `pocket_spawn.c` | JNI entry points, fork/exec, fd passing |
| `pocket_launcher.c` | Loader that execs PRoot with the guest environment |
| `executable_carrier.c` | Carrier used to ship an executable payload in memory |
| `CMakeLists.txt` | Targets `pocketspawn`, `proot`, `prootloader`, `talloc`, `android-shmem` |
| `GenerateLoaderInfo.cmake` | Embeds loader metadata |

Native symbols derive from the Kotlin package after the migration:
`Java_com_orqen_harness_runtime_NativeSpawn_*`.

## Resource layout

- 14 string files under `values/`, each mirrored exactly in `values-th/`.
- Legacy upstream locales (`es`, `zh`, `ar`, `hi`, `ru`, `el`) are retained; Thai and
  English are the supported, verified pair.
- Launcher icons come from the supplied brand pack: PNG mipmaps for every density,
  adaptive XML in `mipmap-anydpi-v26`, plus `values-v31` splash attributes.
