# Agent Runtime Tuning

How long an agent may work, how long a request may take, and why those two
numbers must agree. Every value below is read from the current source; the file
and line are given so it can be re-checked.

## Why this document exists

Two field reports both looked like "the agent gives up":

1. The agent stopped by itself partway through a task.
2. "Request timed out." appeared during a normal conversation.

Neither was a provider outage. Both came from limits in the launch configuration
that were tuned for a desktop client and never revisited for a phone on mobile
data. This page records the limits, who enforces them, and the constraints that
must hold when they change.

## The layered budget

A single agent turn passes through several independently-clocked stages. The
tightest stage wins, so they have to be ordered deliberately:

```
agent CLI ──> loopback gateway ──> provider HTTP endpoint
  600 s            600 s                  (provider)
```

| Stage | Limit | Constant / location |
| --- | --- | --- |
| Agent CLI request budget | 600 s | `API_TIMEOUT_MS` — `runtime/RuntimeBridge.kt` |
| Loopback gateway upstream read | 600 s | `readTimeout` — `runtime/LocalFormatGateway.kt`, `runtime/OpenRouterRoutingGateway.kt` |
| Loopback gateway upstream connect | 20 s | `connectTimeout` — same sites |
| Loopback gateway accepted socket | 30 s | `SOCKET_TIMEOUT_MS` — `runtime/LocalFormatGateway.kt` |
| Agent turns per prompt (Claude Code) | 200 | `CLAUDE_MAX_TURNS` — `runtime/ClaudeRuntimeBridge.kt` |
| Harness stream idle (DeepSeek Harness) | 30 min | `DSH_STREAM_IDLE_TIMEOUT_MS` — `runtime/DshRuntimeBridge.kt` |
| Injected conversation history | 160,000 chars | `MAX_CONVERSATION_HISTORY_CHARACTERS` — both bridges |

### Rule: the gateway must never be tighter than the CLI

`API_TIMEOUT_MS` is read by the Claude Code CLI. If it is raised but the gateway
keeps a shorter upstream read timeout, the gateway becomes the component that
aborts a healthy request, and the CLI reports the failure as a timeout even
though the provider was still working. Raise the two together.

The accepted-socket timeout is unrelated: it only bounds how long the gateway
will wait for the CLI to finish *sending* a request, which is local traffic.

## Turn limits

`CLAUDE_MAX_TURNS` caps how many tool-use turns one prompt may take. The cap
exists to stop a runaway loop from spending tokens forever, but it must be high
enough that an ordinary multi-file change finishes inside one run.

The previous value of **25** was reached by ordinary tasks, so the agent ended a
job partway through with no visible cause — the original auto-stop report. The
current value is **200**. A test asserts the cap stays at or above 100 so it
cannot silently regress to the old behaviour.

This is a *cap*, not a target: raising it costs nothing when a task is small.

## Auto-continue policy (DeepSeek Harness)

DeepSeek Harness can resume a run that ended unexpectedly, but only when all of
the following hold (`shouldAutoContinueDsh`):

- the user did not stop it,
- the run did not report completion,
- no failure text was produced,
- some activity was seen,
- **no tool activity was seen**, and
- fewer than `MAX_DSH_AUTO_CONTINUES` (3) resumes have already happened.

The "no tool activity" condition is deliberate. A fresh process cannot know which
tool actions the previous process already performed, so resuming after tool use
risks repeating a side effect. `DshRecoveryTest` pins this behaviour; it should
not be relaxed without an idempotency story.

## Conversation history budget

Each turn rebuilds a bounded context prompt. History is injected newest-first
under a 160,000-character budget (`recentWithinCharacterBudget`), so an old
conversation cannot grow a prompt without limit.

Tool output inside that budget is additionally condensed by the Orqen
Intelligence Engine; see `docs/intelligence/ORQEN_INTELLIGENCE_ENGINE.md`.

## Changing these values

1. Change the constant, not an inline literal.
2. Keep the CLI budget and the gateway upstream read timeout in the same order.
3. Update the table above and the matching unit test
   (`RuntimeLaunchConfigBuilderTest`, `DshRecoveryTest`).
4. Let the GitHub Actions build confirm it — never assume a limit change
   compiles or behaves as intended without the CI result.
