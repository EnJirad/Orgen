# Custom provider guide

Orqen ships with a set of built-in providers and one user-configurable **Custom API**
provider. This guide documents exactly what the current implementation supports, how to
configure it, and what is **not** implemented yet.

> This page describes the code as it exists in this repository. It deliberately does
> not describe features that are only planned.

## Current state

| Capability | Status |
| --- | --- |
| Custom base URL | Supported |
| API key | Supported, encrypted with Android Keystore AES-256-GCM |
| Custom HTTP headers | Supported for Claude Code only (`ANTHROPIC_CUSTOM_HEADERS`) |
| Protocol selection (Anthropic Messages) | Supported |
| Protocol selection (OpenAI chat completions) | Supported |
| Protocol selection (OpenAI Responses) | Supported |
| Protocol selection (Google Gemini) | **Not implemented** |
| Automatic protocol inference from URL | Supported (best effort, user-overridable) |
| Model discovery | Supported |
| Connection validation | Supported |
| Multiple independent custom profiles | **Not implemented** — one custom provider at a time |
| Per-provider capability declaration | **Not implemented** |
| Export/import of provider profiles | **Not implemented** |

## Configuring a custom provider

1. Open **Settings → AI Providers**, or the provider picker on the agent screen.
2. Select **Custom API**.
3. Enter the base URL, for example:
   - `https://api.example.com/anthropic` for an Anthropic-compatible gateway
   - `https://api.example.com/v1` for an OpenAI-compatible gateway
4. Choose the wire protocol:
   - `anthropic-messages` — Anthropic Messages format
   - `openai-completions` — OpenAI chat completions
   - `openai-responses` — OpenAI Responses format
5. Enter model IDs (discover or type them manually).
6. Enter the API key when the endpoint requires one. Self-hosted servers often do not;
   for those, an empty key is accepted.
7. Optionally add headers, one per line, in `Name: value` form. This is exposed only
   for the Claude Code agent.
8. Use **Test connection** to validate.

### Protocol inference

When a URL is entered, Orqen guesses the protocol from the host and path
(`inferredDshApiForUrl` in `model/Models.kt`). The guess is only a default — the picker
stays editable, because a URL alone cannot prove a gateway's wire format.

### Which agent uses which format

| Agent | Wire format used |
| --- | --- |
| Claude Code | Anthropic Messages, plus `ANTHROPIC_CUSTOM_HEADERS` |
| DeepSeek Harness | selected `dshApi` route (`anthropic-messages`, `openai-completions`, `openai-responses`) |
| Antigravity | Anthropic Messages |

## Security

- Keys are encrypted by `ApiKeyVault` with an AES-256-GCM key held in the Android
  Keystore (alias `orqen-provider-key`). There is no plaintext fallback: if the
  Keystore key cannot be used, the read fails closed and returns nothing.
- Keys are stored in `orqen_secrets`, never in the ordinary settings file.
- Custom headers are stored encrypted, URL-base64 encoded.
- Keys are never written to logs. Error surfaces report status codes and messages, not
  credentials.
- Endpoint URLs must be `https://` for anything not on the loopback interface.
- Requests use explicit connect/read timeouts.

## Testing checklist

When adding a provider, verify in this order:

1. **Authentication** — the key is accepted (or correctly rejected).
2. **Endpoint availability** — the base URL resolves and responds.
3. **Model availability** — discovery returns the IDs you expect, or a manually typed
   ID is accepted.
4. **Streaming** — tokens arrive incrementally rather than in one block.
5. **Tool calling** — a tool call round-trips and the result is accepted.
6. **Error handling** — a deliberate 401 / 429 / 500 produces a readable message.
7. **Response parsing** — usage and stop reason are read correctly.

Do not mark a protocol adapter as supporting a capability until the corresponding step
above has actually passed against a real endpoint.

## Adding Google Gemini support

Not implemented. If you add it, the work is:

1. Add a `GEMINI` protocol value and a `ProviderProtocol` mapping.
2. Write a translation layer for `generateContent` (`contents[].parts[]`,
   `systemInstruction`, `functionDeclarations`) in the gateway, next to the existing
   Anthropic/OpenAI translations.
3. Map streaming (`streamGenerateContent` with SSE) into the internal event stream.
4. Map tool calls (`functionCall` / `functionResponse`) both ways.
5. Add a unit test for the translation and a validation path in `ProviderApiClient`.

The Gemini API is **not** shape-compatible with the Anthropic or OpenAI bodies; do not
attempt to route it through the existing Anthropic translation.

## Adding multiple custom profiles

Not implemented. The current model holds a single `ProviderKind.CUSTOM` profile. A
multi-profile design would need:

1. A `CustomProviderProfile` list persisted as JSON in `AppPreferences`, each with its
   own id, name, protocol, base URL, model list and headers.
2. Secret keys stored per profile in the vault under `custom:<id>`.
3. The driver environment builder resolving a profile id rather than the fixed
   `CUSTOM` kind.
4. UI for create/edit/delete and selecting the active profile.

This was not attempted because it changes the provider resolution path that all three
agent drivers depend on, and it could not be compiled or exercised in this environment.
