# Chat engine audit and upgrade plan

Audited against the reference project
[AndroidHarness](https://github.com/Sanuu7/AndroidHarness) (`2fa9aa7`, main).
That project is architecture and UX inspiration only; none of its code is copied,
and nothing here depends on its modules, packages or dependencies.

## What Orqen already had

| Area | State before this change |
| --- | --- |
| Chat screen | `ChatTab` in `OrqenApp.kt`, fed by `AppUiState.messages` |
| Message identity | `ChatMessage.id` (UUID), already stable per message |
| List | `LazyColumn` with `key = { it.id }` — lazy already |
| Follow mode | Finger-drag detection, `userScrolledUp`, jump-to-latest chip |
| Markdown | Headings, bold/italic/strike, inline code, fenced code with copy + run, bullets, numbered, quotes, rules |
| Streaming | `RuntimeEvent.AssistantDelta` appended into the message list on every token |
| Persistence | Per-project JSON transcripts, atomic `.tmp` rename, corrupt-copy recovery |
| History | Chat sheet: new chat, switch chat, read-only history |
| Attachments | Picker, camera, previews, removal, per-chat attachment folder |
| Profiles | Three bridges (Claude Code, DSH, Antigravity) with their own protocols |
| Token accounting | `MetricsSnapshot`, provider counters only from a real `usage` block |
| Intelligence | Command-aware output processing, dedupe, freshness, honest estimates |

## What was missing or weak

1. **Streaming cost.** Every `AssistantDelta` did a full `_state.update` that rebuilt
   the whole message list and copied the trailing message. On a long answer this is
   O(messages) allocations *per token*, and the whole timeline recomposes.
2. **No update throttle.** Delta frequency is whatever the provider emits.
3. **No partial-Markdown handling.** Half-typed `**`, ` ``` `, tables and block markers
   render literally, then reflow once the delimiter arrives — visible flicker.
4. **Markdown gaps.** No tables, no table scrolling, no syntax highlighting in fenced
   blocks (the highlighter existed but was only wired into the file viewer).
5. **No message actions.** No copy, no regenerate, no edit-and-resend.
6. **AI replies wrapped in a heavy bubble**, against the intended reading experience.
7. **Composer** had no auto-grow and the draft was lost when switching chats.
8. **No provider prompt-cache accounting** anywhere in the tree.
9. **Transcripts loaded whole** — every message of every conversation entered RAM.
10. **No streaming/interrupted-recovery marker** on the saved transcript.

## Deliberately not done

- **No Room.** Orqen persists transcripts as JSON files with atomic writes. Adding Room
  would mean a parallel store and a migration for every existing conversation, for no
  benefit at these sizes. The history work stays on the existing store and adds
  windowed loading instead. Recorded as a limitation, not silently ignored.
- **No prompt-cache injection.** Orqen does not build the agent requests: the three
  agents do, inside the runtime. Orqen *can* truthfully observe the `usage` blocks that
  pass through its own format/routing gateways, and that is what it now reports.
  Writing `cache_control` into somebody else's request would be fake caching.

## Plan

| # | Part | Where |
| --- | --- | --- |
| 1 | Stream throttle + live streaming state separate from committed messages | `ChatStream.kt`, `MainViewModel` |
| 2 | Partial-Markdown stabiliser for the live tail | `ui/MarkdownStream.kt` |
| 3 | Markdown: tables, syntax highlighting, cached block parse | `ui/MarkdownText.kt` |
| 4 | Chat UI: AI without bubble, action toolbar, composer auto-grow, drafts | `ui/OrqenApp.kt` |
| 5 | Provider cache metadata, honestly separated from the local estimate cache | `intelligence/` |
| 6 | Windowed transcript loading | `data/AppPreferences.kt`, `MainViewModel` |
| 7 | Tests for each of the above | `app/src/test/...` |
