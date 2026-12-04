# Architecture overview

Orqen is a single-module Android application. The module boundary was kept
deliberately: the app ships as one APK with one native build, and splitting it into
Gradle modules would add build time and dependency plumbing without a measurable
runtime benefit.

Responsibility boundaries are enforced by **package**, not by module.

## Layers

```
┌─────────────────────────────────────────────────────────────┐
│ ui/            Jetpack Compose screens, theme, MainViewModel │
├─────────────────────────────────────────────────────────────┤
│ intelligence/  Orqen Intelligence Engine (tool-output + ctx) │
├─────────────────────────────────────────────────────────────┤
│ runtime/       agent drivers, gateways, PRoot, JNI bridge    │
├─────────────────────────────────────────────────────────────┤
│ network/       provider HTTP clients, discovery, tests       │
├─────────────────────────────────────────────────────────────┤
│ data/          AppPreferences, ApiKeyVault (Keystore)        │
├─────────────────────────────────────────────────────────────┤
│ model/         providers, agents, projects, sessions         │
├─────────────────────────────────────────────────────────────┤
│ cpp/           JNI spawn bridge, PRoot loader, talloc, shmem │
└─────────────────────────────────────────────────────────────┘
```

Dependencies point downward. `runtime/` never imports `ui/`; the view model calls
into runtime through `RuntimeBridge` and the feature objects it owns.

## Runtime

The runtime is the part that makes Orqen a development machine rather than a chat
client.

1. **Bundled or downloaded rootfs.** `RuntimeInstaller` resolves a release bundle
   from `RUNTIME_RELEASE_BASE_URL`, verifies it and unpacks it into app-private
   storage.
2. **Native launcher.** `pocket_launcher.c` / `pocket_spawn.c` provide the JNI
   entry points that fork and exec PRoot with the right environment, seccomp and
   ptrace setup. The Kotlin side is `NativeSpawnProcess`.
3. **PRoot.** `third_party/proot` runs the guest without root, translating syscalls.
4. **Foreground service.** `RuntimeSetupService` and `RuntimeExecutionService` keep
   installs and long-running sessions alive, and are the only components allowed to
   hold a runtime process.
5. **Agent drivers.** Each driver starts its CLI inside the guest and talks to it
   over a local channel.

## Agent drivers

| Driver | Bridge | Wire format | Notes |
| --- | --- | --- | --- |
| Claude Code | `ClaudeRuntimeBridge` | Anthropic Messages | Native CLI, own auth flow |
| DeepSeek Harness | `DshRuntimeBridge` | Anthropic / OpenAI-compatible | Custom route format |
| Antigravity | `AntigravityRuntimeBridge` | Anthropic Messages | License picker automation |

The drivers are intentionally **not** unified behind a new generic abstraction. They
differ in authentication, session handling, tool naming and error surfaces, and
replacing them would risk working functionality for cosmetic symmetry.

Two loopback gateways sit in front of the drivers:

- `LocalFormatGateway` translates between provider wire formats for providers that do
  not speak Anthropic Messages natively.
- `OpenRouterRoutingGateway` proxies Anthropic-format traffic to OpenRouter.

Both gateways are where the intelligence engine attaches, because every tool result
the model is about to read passes through one of them.

## Data flow of one agent turn

```
User prompt
  → MainViewModel
  → RuntimeBridge.buildEnvironment(provider profile, credentials)
  → guest CLI assembles its own history and tool results
  → HTTP request to 127.0.0.1 gateway
  → ToolContextOptimizer.optimizeAnthropicRequest(body)
        → OrqenIntelligenceEngine.optimize(...) per tool_result
  → provider adapter (Anthropic / OpenAI / Responses)
  → streaming response back to the guest
  → UI renders the transcript
```

Orqen never rewrites the guest's own prompt assembly. It only densifies the
`tool_result` payloads that are already in the request, which keeps prompt caching
stable because the rewrite is deterministic.

## Work report

The activity list is a live view: it scrolls past while the agent works and is
trimmed to the latest useful steps. The durable record of a run is the work report
attached to the reply when `RuntimeEvent.SessionCompleted` arrives.

| Input | Source |
| --- | --- |
| Files and line counts | Pending `ChangeItem`s from the checkpoint diff |
| Area grouping | `WorkReportBuilder.areaOf(path)`, purely path based |
| Commands | `ActivityItem`s the bridges marked `isCommand` |
| Duration | `taskStartedAtMillis` → completion |

The report is stored on `ChatMessage.workReport` and serialized with the transcript,
so it survives re-opening the chat. Rendering lives in `WorkReportCard`; the
classification is language-neutral and the labels come from `strings_report.xml`
in each locale.

## Persistence

| Data | Where | Protection |
| --- | --- | --- |
| Preferences, selected provider/model, language, theme | `AppPreferences` (SharedPreferences `orqen_preferences`) | Plain, non-secret |
| API keys, custom headers | `ApiKeyVault` (SharedPreferences `orqen_secrets`) | AES-256-GCM with a Keystore key |
| Projects, sessions, messages | App-private files | App sandbox |
| Runtime rootfs | App-private storage | App sandbox |

`ApiKeyVault` never falls back to plaintext: if the Keystore key cannot be created or
used, the read returns nothing rather than an unencrypted value.

## Intelligence engine

`intelligence/` is a self-contained subsystem with no dependency on the UI:

```
Agent tool execution
  → raw output + tool name + arguments
  → CommandClassifier        (which family is this?)
  → OutputProcessor          (rewrite for that family, or refuse)
  → ContextIntelligence      (deduplicate, track freshness)
  → OptimizationResult       (text + honest metrics)
  → provider adapter
```

It is covered in depth in
[`docs/intelligence/ORQEN_INTELLIGENCE_ENGINE.md`](../intelligence/ORQEN_INTELLIGENCE_ENGINE.md).

## Threading model

- UI work stays on `Dispatchers.Main`.
- Runtime and network work runs on `Dispatchers.IO`.
- The engine is lock-free on its hot path (`AtomicReference` for config) and
  `@Synchronized` only inside the bounded caches.
- Output processing is CPU work on already-finished strings; it is bounded to
  400 000 characters per call so a pathological build log cannot stall a dispatcher.

## Failure philosophy

Every optimization path degrades to the original text. The engine never throws into
a request path, never changes an exit code, and never drops a tool result: the worst
case is that the model receives exactly what the tool produced.
