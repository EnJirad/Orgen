# Orqen Intelligence Engine

Orqen's native tool-output and context optimization system.

It is **not** RTK, does not install RTK, does not download an RTK skill, and does not
shell out to any external optimizer. The ideas were studied from RTK's public
documentation; the implementation is original and lives entirely inside Orqen.

## Why it exists

A coding agent spends most of its context on tool output: build logs, diffs, search
hits, directory listings, stack traces. Most of that text is repetitive formatting the
model does not need, and some of it is the *same* text it already read three turns ago.

The engine sits between the tool and the model:

```
Agent
  → existing tool execution (unchanged)
  → Orqen Intelligence Engine
  → optimized context
  → existing provider adapter
  → model
```

It never executes tools, never changes exit codes, and never reorders a conversation.

## Where it attaches

The agents run inside the PRoot guest and assemble their own requests. Orqen cannot see
individual tool executions, but every request passes through a loopback gateway that
Orqen owns:

| Gateway | Providers |
| --- | --- |
| `LocalFormatGateway` | Providers translated from Anthropic format to OpenAI chat / Responses |
| `OpenRouterRoutingGateway` | OpenRouter proxying |

`ToolContextOptimizer.optimizeAnthropicRequest(body, sessionKey)` walks
`messages[].content[]`, finds every `tool_result`, recovers the matching `tool_use` name
and arguments, and rewrites only the text. `optimizeOpenAiRequest` does the same for
`role: "tool"` messages.

Everything else in the body — `model`, `system`, `tools`, `temperature`, `stream` — is
left byte-identical.

## Levels

| Level | Behaviour |
| --- | --- |
| `COMPACT` | Only the essentials for the current operation |
| `BALANCED` | Relevant detail with enough context to decide (default) |
| `FULL` | Exact pass-through, byte-for-byte; no dedupe, no rewriting |

`FULL` is a hard guarantee: `optimize()` returns before any processor runs.

Configured in **Settings → Intelligence**, persisted in `AppPreferences`. The original
output is always one setting away, and the rewritten text names the level it used and
points at `Full`.

## Processors

Command-aware, selected by tool name and arguments via `CommandClassifier`:

| Kind | Processor | Keeps |
| --- | --- | --- |
| `GIT_STATUS` | `GitStatusProcessor` | every path, status code, branch |
| `GIT_DIFF` | `GitDiffProcessor` | every `+`/`-` line, hunk headers, file paths |
| `GIT_LOG` | `GitLogProcessor` | commit sha, subject, author, date |
| `GIT_SHOW` | `GitShowProcessor` | commit header + full diff |
| `SEARCH` | `SearchProcessor` | file, line number, match text |
| `FIND` | `FindProcessor` | every path |
| `LIST` | `ListProcessor` | name, permissions, size |
| `READ` | `ReadProcessor` | head of file with an explicit omission marker |
| `BUILD_GRADLE` | `GradleProcessor` | summary line, `* What went wrong`, errors, stack |
| `BUILD_KOTLIN` | `KotlinCompilerProcessor` | `file:line:col message` |
| `BUILD_NODE` | `NodeProcessor` | error/warning lines |
| `PYTHON` | `PythonProcessor` | traceback with innermost frames + exception |
| `TEST` | `TestProcessor` | summaries and every failure line |
| `SHELL` | `ShellProcessor` | error signals + head/tail |

Two rules hold for all of them:

1. **Never invent.** A processor either returns a faithful denser form or returns
   `null`, meaning "use the original".
2. **Never grow.** If the rewrite is not smaller than the original, the original wins.

## Task awareness

`TaskContext` carries role, project, session, active step and touched files.

| Role | Behaviour |
| --- | --- |
| `DEVELOPER` | Code, paths, compiler errors, implementation detail |
| `TESTER` | Test results, assertions, failure detail, logs |
| `REVIEWER` | Diffs and changed files; `COMPACT` escalates to `BALANCED` for diffs |
| `MANAGER` | Summaries and blockers; `BALANCED` tightens to `COMPACT` |

These are refinements, not filters: no role ever hides a fact the engine would
otherwise keep, and any agent can request `FULL`.

## Deduplication and freshness

`ContextIntelligence` is a bounded, session-scoped cache:

- keyed by `sessionKey + '|' + sha256(output)` so parallel agents cannot see each
  other's state;
- records the tool call id that produced a given output, so a second identical result
  is replaced by a short stub pointing at the earlier call;
- never deduplicates the *same* tool call id (a retry must stay readable);
- bounded by entry count (512) and total key size (400 000 chars), evicting
  least-recently-used entries;
- `clearSession(key)` on session end; `clear()` for a full reset.

File freshness uses content hashes rather than timestamps, so a touched-but-unchanged
file is not treated as changed.

## Measurement

`IntelligenceMetrics` tracks, with `AtomicLong` counters:

- original and optimized bytes;
- estimated original and optimized tokens;
- cache hits and misses;
- deduplicated results;
- full-output fallbacks;
- optimization failures;
- request count;
- provider-reported input/output tokens.

### Honesty rules

- **Estimated** counters come from `TokenEstimator`, a local heuristic
  (CJK/Thai-aware, roughly 4 bytes per token for Latin text). They are labelled
  "estimated" everywhere they are displayed.
- **Provider** counters are only ever incremented from a real `usage` block returned
  upstream. If no usage was reported, they stay at zero and the UI says so.
- Estimated savings are never presented as billing savings. Reducing context improves
  effective context utilisation; it is not a promise about an invoice.

## Performance and memory

- Bounded input: at most 400 000 characters are examined per call, with an explicit
  omission marker for the middle of a huge log.
- Lock-free config reads (`AtomicReference`); `@Synchronized` only inside the caches.
- Bounded caches with LRU eviction; no unbounded growth over a long session.
- No background service, no worker thread, no timers.
- Processing happens on the calling coroutine after the tool has finished, so it never
  blocks the UI thread.

## Integration points

| File | Role |
| --- | --- |
| `intelligence/OrqenIntelligence.kt` | Singleton: config, caches, metrics, engine |
| `intelligence/OrqenIntelligenceEngine.kt` | `optimize()` orchestration and safety rails |
| `intelligence/ToolContextOptimizer.kt` | Request-body rewriting |
| `runtime/LocalFormatGateway.kt` | Calls the optimizer; records provider usage |
| `runtime/OpenRouterRoutingGateway.kt` | Same for proxied traffic |
| `data/AppPreferences.kt` | Persists `IntelligenceConfig` |
| `ui/IntelligenceScreen.kt` | Settings and analytics |
| `ui/MainViewModel.kt` | Exposes config + snapshot to the UI |

Session identity (`x-opencode-session` and Claude session ids) is untouched: the engine
only reads bodies.

## Tests

`app/src/test/java/com/orqen/harness/intelligence/OrqenIntelligenceEngineTest.kt`
covers:

- `FULL` is byte-identical pass-through; disabled is pass-through; empty input;
- git status keeps every path and status, including deletions;
- git diff keeps every added/removed line, hunk headers and file names;
- Gradle failure keeps `BUILD FAILED`, the compiler error and the source location;
- test failures keep assertion text;
- Thai/Unicode text survives;
- malformed and unknown output falls back to the original;
- identical output with a different tool call id is deduplicated; the same id is not;
- `clearSession` invalidates the cache;
- the optimizer rewrites `tool_result` text and leaves `model`/`system` intact;
- the engine never returns text larger than its input;
- metrics count estimates separately from provider-reported usage.

## Honest limitations

- **No benchmark has been run yet.** The tests assert correctness and invariants, not
  measured token savings. A before/after benchmark on representative tasks still needs
  a real build and a real provider, which requires CI (see
  [`docs/testing/VERIFICATION_REPORT.md`](../testing/VERIFICATION_REPORT.md)).
- Everything above is design-verified by reading the code and by unit tests written
  against it; it has not yet been executed on a device in this environment.
- The engine works on `tool_result` text only. It does not summarise conversation
  history, and it does not touch the system prompt.
