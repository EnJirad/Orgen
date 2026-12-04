# Background agent runs

Orqen keeps a coding-agent run alive after the screen that started it is gone. Closing the app,
swiping the task away or the system recreating the activity does not cancel the work.

## Why it used to stop

The bridges (`ClaudeRuntimeBridge`, `DshRuntimeBridge`, `AntigravityRuntimeBridge`), the
coroutine that drives `startSession` and the collectors for their event stream all lived in
`MainViewModel`, i.e. in `viewModelScope`. Destroying the activity cancelled that scope, so
nothing drained the agent's stdout pipe any more and the run dead-locked and died with the
screen.

## How it works now

| Piece | Responsibility |
|---|---|
| `OrqenApplication` | Installs `AgentRunHost` before any activity exists. |
| `AgentRunHost` (object) | Owns the three bridges and a process-wide `CoroutineScope`. Drives the session, merges every bridge's events into one `SharedFlow`, and accumulates the streaming answer. |
| `RuntimeExecutionService` | Foreground service (`specialUse`, `stopWithTask="false"`) started when a run begins and finished when it ends. It is what keeps the process — and therefore the agent's child process — from being reclaimed. Its notification carries a Stop action wired to `RuntimeTaskController.stopAction`. |
| `MainViewModel` | A *client* of the host. It collects the merged stream into its existing state machine, so all rendering, work reports and persistence behave exactly as before. |

Because the host is process-scoped, a run is only ended by:

- the session completing or failing,
- the user pressing Stop in the app or in the notification,
- the process being killed outright (see below).

## Coming back to the app

`MainViewModel.restoreAgentRun` runs whenever a project is opened:

1. **Still running** — the partial answer is taken from `AgentRunHost.currentRun()` and put back
   into the live row, so the answer keeps growing instead of disappearing.
2. **Finished while away** — `AgentRunHost` stashed the answer (it is the only copy, because a
   completed session reports just its id). The view model commits it to the transcript, or to the
   chat it belongs to when that is not the open one.

`AgentRunHost.clearLiveText()` is called whenever the view model commits a partial answer into
the transcript (a tool call interrupts the text), so the replayed text never duplicates what was
already shown.

## Recovering from a process kill

`files/agent-runs/<projectId>.json` records the prompt of the run in flight. On the next open of
that project, if nothing is running and no result was stashed, the prompt is replayed **once**
against the transcript already on disk, so the agent continues the same conversation. The marker
stores an attempt counter, so a crash loop cannot retry forever; a normal Stop or completion
deletes it.

## Trade-offs

- Events buffered in the shared flow use `DROP_OLDEST`. The transcript stays correct because the
  host accumulates the answer itself and the view model replays it on attach; blocking the
  producer instead would stall the agent's stdout.
- The Antigravity bridge reads its model and effort from `AppPreferences` rather than from screen
  state, so a run started before the activity died keeps using the settings it started with.
