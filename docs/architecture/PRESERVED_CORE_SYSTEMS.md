# Preserved core systems

The rebuild was explicitly forbidden from replacing working systems. This document
records what was preserved, how that was verified, and where the evidence lives.

## Verification method

For each core file, the pre-migration version (`git show HEAD:app/src/main/java/com/jarves/mh/...`)
was compared with the current file after stripping `package` and `import` lines.

- `runtime/NativeSpawnProcess.kt` — **byte-identical** body. The JNI bridge is untouched.
- `runtime/ClaudeRuntimeBridge.kt` — changes are fully-qualified
  `com.jarves.mh.model.*` → `com.enjirad.orqen.model.*` references and rebranded
  prompt text only.
- `runtime/DshRuntimeBridge.kt` — same, package references plus two branding
  mentions in comments and the embedded system prompt.
- `runtime/LocalFormatGateway.kt`, `runtime/OpenRouterRoutingGateway.kt` — carry the
  intentional intelligence-engine integration (see below); their translation logic is
  unchanged.

## 1. Claude Code integration — preserved

`ClaudeRuntimeBridge` still launches the CLI inside the guest, builds the environment,
passes custom headers through `ANTHROPIC_CUSTOM_HEADERS`, and handles its own session
identity. No protocol change.

## 2. DeepSeek Harness integration — preserved

`DshRuntimeBridge` keeps its custom-route format (`DshRoute`, `dshApi` selection:
`anthropic-messages`, `openai-completions`, `openai-responses`) and the
`x-opencode-session` header behaviour.

## 3. Antigravity CLI integration — preserved

`AntigravityRuntimeBridge` and `AntigravityAuthController` keep the licence-picker
automation and the "answer once, count only clustered failed launches" fix
(`AntigravitySignInFixesTest` still covers it).

## 4. Ubuntu PRoot runtime — preserved

`third_party/proot` submodule, the loader, `RuntimeInstaller`, `RootfsRepair`,
`RuntimeCompatibility` and the foreground services are untouched. The only change in
the native layer is the application-identity path in `CMakeLists.txt`.

## 5. C++ JNI process bridge — preserved

`pocket_spawn.c`, `pocket_launcher.c`, `executable_carrier.c` logic is unchanged; only
the JNI symbol names moved with the package (`Java_com_jarves_mh_*` →
`Java_com_enjirad_orqen_*`) and the `_PATH_TMP` definition was repointed.

## 6. Foreground runtime services — preserved

`RuntimeSetupService` and `RuntimeExecutionService` retain their notification
channels, wake handling and duplicate-process guards.

## 7–8. Credential protection — preserved

`ApiKeyVault` is unchanged in algorithm: AES-256-GCM with an Android Keystore key,
random IV per value, no plaintext fallback. Only the Keystore alias and the
preferences file name were rebranded.

## 9–13. Projects, sessions, files, terminal, web preview

`WorkspaceGit`, `WorkspaceCheckpoints`, `ReaWorkspace`, `TerminalScreen` and the web
preview entry point keep their behaviour. Screen *presentation* was restyled; the
underlying actions and state handling were not rewritten.

## 14–15. Toolchains, runtime installation and verification

`AndroidBuildSupport`, `AndroidProjectTemplateGenerator`, `RuntimeBundleStorage` and
the verification steps are preserved.

## 16–19. Token optimisation, caching, session identity

This is the area with the most scrutiny, because the new intelligence engine sits
next to the existing optimisations.

**What already existed and still exists:**
- Prompt construction in the CLIs is untouched — Orqen never rebuilds the guest's
  conversation.
- Stable session identifiers (`x-opencode-session`, Claude session ids) are preserved;
  the engine only reads the request body, it never rewrites identifiers.
- Provider prompt caching continues to work because the engine's rewrite is
  deterministic: identical input produces identical output, with no timestamps or
  counters in the rewritten text.
- Token usage tracking from providers is untouched and is now *additionally* summed in
  a separate, clearly-labelled counter.

**What the engine adds:**
- Rewriting of `tool_result` text inside an outgoing request (see
  [`ToolContextOptimizer.kt`](../../app/src/main/java/com/enjirad/orqen/intelligence/ToolContextOptimizer.kt)).
- Deduplication of byte-identical tool outputs within one session.
- Local estimates of tokens avoided, labelled as estimates.

**What it explicitly does not do:**
- It does not change `model`, `system`, `tools`, `temperature` or any other field.
- It does not switch models, and there is no automatic fallback path in the engine.
- It never raises an error into the request path: every failure returns the original
  body.

## 20. Security posture — unchanged and extended

- No secret is logged. The engine logs nothing; metrics are aggregate counters only.
- Custom headers stay encrypted in the vault, exactly as before.

## Regression coverage

| Area | Test |
| --- | --- |
| Provider parsing | `network/ProviderApiClientTest`, `network/ModelResponseParserTest` |
| Gateway translation | `runtime/LocalFormatGatewayTest` |
| OpenRouter proxy | `runtime/OpenRouterRoutingGatewayTest` |
| DSH routes | `runtime/DshBridgeTest`, `runtime/DshRecoveryTest` |
| Antigravity | `runtime/AntigravityBridgeTest`, `runtime/AntigravitySignInFixesTest` |
| Runtime launch | `runtime/RuntimeLaunchConfigBuilderTest`, `runtime/RuntimeCompatibilityTest` |
| Memory bounds | `runtime/MemoryBoundsTest` |
| Backup crypto | `backup/BackupManagerTest` |
| Locale | `LocaleHelperTest` |
| Intelligence engine | `intelligence/OrqenIntelligenceEngineTest` |

All of these are pre-existing except the last one. None were deleted.
