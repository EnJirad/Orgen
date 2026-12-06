package com.orqen.harness.aipass

import android.webkit.WebView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.util.UUID
import kotlin.coroutines.resume

/**
 * Result of asking the embedded AiPASS web page to answer a prompt.
 */
sealed interface AiPassWebBridgeResult {
    data class Success(val content: String, val durationMs: Long) : AiPassWebBridgeResult
    data object NotAttached : AiPassWebBridgeResult
    data object NotSignedIn : AiPassWebBridgeResult
    data object ComposerNotFound : AiPassWebBridgeResult
    data object Timeout : AiPassWebBridgeResult
    data object Cancelled : AiPassWebBridgeResult
    data class Failed(val reason: String) : AiPassWebBridgeResult
}

/**
 * Live snapshot of the embedded AiPASS page bindings.
 *
 * Deliberately separate from [AiPassConnectionState]: "a page is open in Orqen" is NOT the same
 * thing as "an authorized transport has been verified", and Orqen never upgrades one to the other.
 */
data class AiPassWebBridgeSnapshot(
    val attached: Boolean = false,
    val pageUrl: String = "",
    val pageTitle: String = "",
    val busy: Boolean = false,
    val lastError: String? = null,
    val lastPromptAtMs: Long? = null,
    val lastReplyAtMs: Long? = null,
)

/**
 * Drives the embedded AiPASS web chat from Orqen.
 *
 * The user types in the normal Orqen chat; when AiPASS is the active provider and the embedded
 * AiPASS page is alive, the prompt is typed into the page's own composer (through DOM events, the
 * same way a human types) and the page's completed answer is read back as the planner response.
 *
 * Honesty rules enforced here:
 * - The page must be attached and the composer must really exist; otherwise a typed failure is
 *   returned instead of a fabricated answer.
 * - A reply is only accepted once the DOM has stopped changing and no "stop generating" control
 *   is visible, so a partial answer is never dispatched as a work order.
 * - Nothing is scraped from cookies/tokens and no authentication control is bypassed.
 *
 * The DOM selectors are intentionally broad because AiPASS ships a web SPA whose markup can
 * change; every probe reports what it actually found so a selector mismatch is visible instead
 * of silently returning wrong text.
 */
object AiPassWebBridge {

    private var webViewRef: WeakReference<WebView>? = null

    private val _snapshot = MutableStateFlow(AiPassWebBridgeSnapshot())
    val snapshot: StateFlow<AiPassWebBridgeSnapshot> = _snapshot.asStateFlow()

    @Volatile
    private var cancelled: Boolean = false

    /**
     * Serialises round trips. The bridge drives one page, so two overlapping [ask] calls would
     * type into the same composer, scrape the same bubble and attribute one answer to the other
     * request.
     */
    private val askGate = Mutex()

    fun attach(webView: WebView) {
        webViewRef = WeakReference(webView)
        _snapshot.value = _snapshot.value.copy(attached = true, lastError = null, pageUrl = webView.url.orEmpty())
    }

    fun detach(webView: WebView? = null) {
        val current = webViewRef?.get()
        if (webView == null || current == null || current === webView) {
            webViewRef = null
            _snapshot.value = _snapshot.value.copy(attached = false, busy = false)
        }
    }

    fun isAttached(): Boolean = webViewRef?.get() != null

    /**
     * Reads [WebView.url] on the main thread. `getUrl()` is main-thread only, and the bridge is
     * called from IO dispatchers (the AI Pass runtime), so reading it directly was undefined
     * behaviour.
     */
    private suspend fun currentUrlOf(webView: WebView): String = withContext(Dispatchers.Main) {
        runCatching { webView.url.orEmpty() }.getOrDefault("")
    }

    fun isBusy(): Boolean = _snapshot.value.busy

    fun cancel() {
        cancelled = true
    }

    /**
     * Types [prompt] into the live AiPASS page and waits for the answer to finish streaming.
     *
     * Returns a typed failure — never an invented response — when the page is not available.
     */
    suspend fun ask(
        prompt: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        quietPollsBeforeComplete: Int = DEFAULT_QUIET_POLLS,
    ): AiPassWebBridgeResult {
        val webView = webViewRef?.get() ?: return AiPassWebBridgeResult.NotAttached
        if (prompt.isBlank()) return AiPassWebBridgeResult.Failed("Empty prompt")
        if (!askGate.tryLock()) {
            return AiPassWebBridgeResult.Failed("Another AI Pass request is already running.")
        }
        cancelled = false
        // Never type project content into a third-party page: the embedded view can be sitting on
        // an SSO hop (auth0/line/supabase) or an error page when a message is dispatched.
        val pageUrlBeforePrompt = currentUrlOf(webView)
        when (AiPassPromptTargetPolicy.decide(pageUrlBeforePrompt)) {
            AiPassPromptTarget.NO_PAGE -> {
                askGate.unlock()
                _snapshot.value = _snapshot.value.copy(busy = false, lastError = "page-not-loaded")
                return AiPassWebBridgeResult.Failed(
                    "The AiPASS page has not loaded yet. Open the AiPASS tab and wait for the chat to appear.",
                )
            }
            AiPassPromptTarget.NOT_AIPASS_PAGE -> {
                askGate.unlock()
                val host = AiPassPromptTargetPolicy.hostOf(pageUrlBeforePrompt).orEmpty()
                _snapshot.value = _snapshot.value.copy(busy = false, lastError = "not-aipass-page")
                return AiPassWebBridgeResult.Failed(
                    "The AiPASS tab is showing \"$host\", which is not an AiPASS page, so nothing was typed. " +
                        "Open the AiPASS chat page and send the message again.",
                )
            }
            AiPassPromptTarget.AIPASS_PAGE -> Unit
        }
        val startedAt = System.currentTimeMillis()
        _snapshot.value = _snapshot.value.copy(
            attached = true,
            busy = true,
            lastError = null,
            lastPromptAtMs = startedAt,
            pageUrl = pageUrlBeforePrompt,
        )
        try {
            val baseline = probe(webView) ?: AiPassReplyProbe.Empty
            val typed = evaluateBoolean(webView, buildComposerScript(prompt))
            if (!typed) {
                _snapshot.value = _snapshot.value.copy(busy = false, lastError = "composer-not-found")
                return AiPassWebBridgeResult.ComposerNotFound
            }
            evaluate(webView, SUBMIT_SCRIPT)
            val deadline = startedAt + timeoutMs
            var lastText = baseline.text
            var quietStreak = 0
            while (System.currentTimeMillis() < deadline) {
                if (cancelled) return AiPassWebBridgeResult.Cancelled
                delay(POLL_INTERVAL_MS)
                val probe = probe(webView) ?: continue
                val changed = probe.text.isNotBlank() &&
                    (probe.count > baseline.count || probe.text != baseline.text)
                if (!changed) continue
                if (probe.streaming) {
                    quietStreak = 0
                    lastText = probe.text
                    continue
                }
                if (probe.text == lastText) {
                    quietStreak++
                    if (quietStreak >= quietPollsBeforeComplete) {
                        val answer = probe.text.trim()
                        if (answer.isBlank() || sameMessage(answer, prompt)) {
                            // The scrape matched the prompt itself (a user bubble) or an empty
                            // node. Never hand that back as the model's answer: keep waiting so
                            // the assistant's real reply can appear.
                            quietStreak = 0
                            continue
                        }
                        val finishedAt = System.currentTimeMillis()
                        _snapshot.value = _snapshot.value.copy(
                            busy = false,
                            lastReplyAtMs = finishedAt,
                            pageTitle = probe.title,
                            pageUrl = currentUrlOf(webView),
                        )
                        return AiPassWebBridgeResult.Success(answer, finishedAt - startedAt)
                    }
                } else {
                    quietStreak = 0
                    lastText = probe.text
                }
            }
            _snapshot.value = _snapshot.value.copy(busy = false, lastError = "timeout")
            return AiPassWebBridgeResult.Timeout
        } catch (cancelledError: CancellationException) {
            // Structured cancellation (Stop) must propagate instead of being reported as a
            // failure that the coordinator would try to repair.
            throw cancelledError
        } catch (error: Throwable) {
            _snapshot.value = _snapshot.value.copy(
                busy = false,
                lastError = error.message ?: error.javaClass.simpleName,
            )
            return AiPassWebBridgeResult.Failed(error.message ?: error.javaClass.simpleName)
        } finally {
            _snapshot.value = _snapshot.value.copy(busy = false)
            askGate.unlock()
        }
    }

    /**
     * Reads the model names the signed-in AiPASS page itself shows (model picker / select).
     *
     * Best-effort by nature: the SPA markup can change, so an empty list means "nothing was
     * found" and callers must say so instead of defaulting to invented model ids.
     */
    suspend fun discoverModels(): List<String> {
        val webView = webViewRef?.get() ?: return emptyList()
        val raw = evaluate(webView, MODEL_DISCOVERY_SCRIPT) ?: return emptyList()
        val jsonText = decodeJsonWrapped(raw)
        val array = runCatching { JSONArray(jsonText) }.getOrNull() ?: return emptyList()
        val collected = LinkedHashSet<String>()
        for (index in 0 until array.length()) {
            val label = array.optString(index).trim()
            if (label.isBlank() || label.length > 80 || '\n' in label) continue
            collected += label
            if (collected.size >= MAX_DISCOVERED_MODELS) break
        }
        return collected.toList()
    }

    /** Reads the visible page state so the settings screen can show a real URL/title. */
    suspend fun refreshPageInfo(): AiPassWebBridgeSnapshot {
        val webView = webViewRef?.get() ?: return _snapshot.value.copy(attached = false)
        val title = runCatching { decodeJsString(evaluate(webView, "document.title || ''")) }.getOrDefault("")
        _snapshot.value = _snapshot.value.copy(
            attached = true,
            pageUrl = currentUrlOf(webView),
            pageTitle = title,
        )
        return _snapshot.value
    }

    // ---- internals -------------------------------------------------------

    private suspend fun probe(webView: WebView): AiPassReplyProbe? {
        val raw = evaluate(webView, PROBE_SCRIPT) ?: return null
        return parseReplyProbe(raw)
    }

    /**
     * Runs [script] in the page and suspends until the WebView answers.
     *
     * The callback is delivered on the main thread, so blocking the main thread to wait for it
     * (a latch) would deadlock. `suspendCancellableCoroutine` resumes instead of blocking.
     */
    private suspend fun evaluate(webView: WebView, script: String): String? =
        withTimeoutOrNull(EVAL_TIMEOUT_MS) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine<String?> { continuation ->
                    val resumed = java.util.concurrent.atomic.AtomicBoolean(false)
                    webView.evaluateJavascript(script) { value ->
                        if (resumed.compareAndSet(false, true) && continuation.isActive) {
                            continuation.resume(value)
                        }
                    }
                }
            }
        }

    private suspend fun evaluateBoolean(webView: WebView, script: String): Boolean {
        val raw = evaluate(webView, script) ?: return false
        return raw.trim().trim('"').equals("true", ignoreCase = true)
    }

    private fun decodeJsString(raw: String?): String {
        if (raw.isNullOrBlank() || raw == "null") return ""
        return runCatching {
            when {
                raw.startsWith("\"") -> JSONObject("{\"v\":$raw}").optString("v")
                else -> raw
            }
        }.getOrDefault("")
    }

    // ---- pure helpers (unit-tested) --------------------------------------

    /**
     * Builds the script that types [prompt] into the page composer.
     *
     * Uses the native value setter for inputs/textareas and `execCommand` for contenteditable
     * editors, then dispatches real `input` events so React/Vue/Svelte state actually updates —
     * setting `.value` alone leaves most SPA composers disabled.
     */
    fun buildComposerScript(prompt: String): String {
        val quoted = JSONObject.quote(prompt)
        return """
            (function(){
              var text = $quoted;
              var candidates = [
                'form textarea',
                'textarea',
                'div[contenteditable="true"]',
                '[contenteditable="true"]',
                'input[type="text"]',
                '[role="textbox"]'
              ];
              var el = null;
              for (var i = 0; i < candidates.length && !el; i++) {
                var nodes = document.querySelectorAll(candidates[i]);
                for (var j = nodes.length - 1; j >= 0; j--) {
                  var n = nodes[j];
                  if (n && n.offsetParent !== null && !n.disabled && !n.readOnly) { el = n; break; }
                }
              }
              if (!el) return false;
              el.focus();
              var tag = (el.tagName || '').toUpperCase();
              if (tag === 'TEXTAREA' || tag === 'INPUT') {
                var proto = tag === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
                var setter = Object.getOwnPropertyDescriptor(proto, 'value').set;
                setter.call(el, text);
                el.dispatchEvent(new Event('input', { bubbles: true }));
                el.dispatchEvent(new Event('change', { bubbles: true }));
              } else {
                var ok = false;
                try { ok = document.execCommand('insertText', false, text); } catch (e) { ok = false; }
                if (!ok) {
                  el.textContent = text;
                  el.dispatchEvent(new InputEvent('input', { bubbles: true, data: text, inputType: 'insertText' }));
                }
              }
              return true;
            })();
        """.trimIndent()
    }

    /**
     * Reads the last assistant bubble plus whether the page still shows a streaming indicator.
     * Returns JSON so a single `evaluateJavascript` round trip carries everything.
     */
    fun buildReplyProbeScript(): String = PROBE_SCRIPT

    fun parseReplyProbe(raw: String?): AiPassReplyProbe? {
        if (raw.isNullOrBlank() || raw == "null") return null
        val json = runCatching { JSONObject(decodeJsonWrapped(raw)) }.getOrNull() ?: return null
        return AiPassReplyProbe(
            found = json.optBoolean("found", false),
            text = json.optString("text").trim(),
            streaming = json.optBoolean("streaming", false),
            count = json.optInt("count", 0),
            title = json.optString("title"),
        )
    }

    private fun decodeJsonWrapped(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.startsWith("\"")) {
            return runCatching { JSONObject("{\"v\":$trimmed}").optString("v") }.getOrDefault(trimmed)
        }
        return trimmed
    }

    const val DEFAULT_TIMEOUT_MS: Long = 180_000L
    const val DEFAULT_QUIET_POLLS: Int = 2
    private const val POLL_INTERVAL_MS: Long = 900L
    private const val EVAL_TIMEOUT_MS: Long = 10_000L
    private const val MAX_DISCOVERED_MODELS: Int = 40
    private val WHITESPACE_RUN = Regex("\\s+")

    /**
     * Reads the page's own model picker. Only short, single-line labels from elements that are
     * clearly model selectors are returned, so an unrelated page label is never reported as a
     * model. Empty output stays empty.
     */
    private val MODEL_DISCOVERY_SCRIPT = """
        (function(){
          function visible(n){ return n && n.offsetParent !== null; }
          function clean(t){ return (t || '').replace(/\s+/g, ' ').trim(); }
          function push(out, t){
            var v = clean(t);
            if (!v || v.length > 80 || v.indexOf('\n') >= 0) return;
            var lower = v.toLowerCase();
            if (lower.indexOf('model') === 0 && v.length > 60) return;
            if (out.indexOf(v) < 0) out.push(v);
          }
          var out = [];
          var selectors = [
            'select option',
            '[data-testid*="model" i]',
            '[aria-label*="model" i]',
            '[data-testid*="model-selector" i]',
            '[class*="model-select" i]',
            '[class*="modelSelector" i]',
            '[role="menuitemradio"]',
            '[role="option"]'
          ];
          for (var s = 0; s < selectors.length; s++) {
            var nodes = document.querySelectorAll(selectors[s]);
            for (var i = 0; i < nodes.length; i++) {
              var n = nodes[i];
              if (!visible(n)) continue;
              push(out, n.innerText || n.textContent || n.value);
            }
          }
          return JSON.stringify(out);
        })();
    """.trimIndent()

    /**
     * Submits the composer the same way the page's own send button does, falling back to a real
     * Enter keydown when the button cannot be identified.
     */
    private val SUBMIT_SCRIPT = """
        (function(){
          function visible(n){ return n && n.offsetParent !== null; }
          var labels = ['send', 'submit', 'ส่ง'];
          var buttons = document.querySelectorAll('button, [role="button"]');
          for (var i = buttons.length - 1; i >= 0; i--) {
            var b = buttons[i];
            if (!visible(b) || b.disabled) continue;
            var label = ((b.getAttribute('aria-label') || '') + ' ' + (b.getAttribute('title') || '') + ' ' + (b.innerText || '')).toLowerCase();
            var hit = false;
            for (var k = 0; k < labels.length; k++) { if (label.indexOf(labels[k]) >= 0) { hit = true; break; } }
            if (hit) { b.click(); return true; }
          }
          var box = document.querySelector('textarea, div[contenteditable="true"], [role="textbox"]');
          if (!box) return false;
          box.focus();
          ['keydown','keypress','keyup'].forEach(function(type){
            box.dispatchEvent(new KeyboardEvent(type, { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true }));
          });
          return true;
        })();
    """.trimIndent()

    private val PROBE_SCRIPT = """
        (function(){
          function pick(){
            var sels = [
              '[data-message-author-role="assistant"]',
              '[data-role="assistant"]',
              '[data-testid*="assistant"]',
              '.assistant-message',
              '.message.assistant',
              '[class*="assistant"]'
            ];
            var all = [];
            for (var i = 0; i < sels.length; i++) {
              var found = document.querySelectorAll(sels[i]);
              if (found.length) { all = Array.prototype.slice.call(found); break; }
            }
            if (!all.length) {
              var bubbles = document.querySelectorAll('article, .markdown, .prose, [class*="message"]');
              all = Array.prototype.slice.call(bubbles).filter(function(n){ return (n.innerText || '').trim().length > 0; });
            }
            return all;
          }
          var nodes = pick();
          var last = nodes.length ? nodes[nodes.length - 1] : null;
          var streaming = !!document.querySelector('[data-testid="stop-button"], button[aria-label*="Stop"], button[aria-label*="หยุด"], button[title*="Stop"]');
          return JSON.stringify({
            found: !!last,
            text: last ? (last.innerText || '').trim() : '',
            streaming: streaming,
            count: nodes.length,
            title: document.title || ''
          });
        })();
    """.trimIndent()

    /** Stable identifier for one web round trip. */
    fun newRequestId(): String = "aipass-web-" + UUID.randomUUID()

    /**
     * True when [scraped] is the text that was just typed into the composer.
     *
     * The fallback scrape looks at generic message nodes, and the user's own bubble is one of
     * them. Treating that echo as the answer made the app forward the prompt back to the executor.
     * Whitespace and case are normalised because the page may reflow the text.
     */
    internal fun sameMessage(scraped: String, prompt: String): Boolean =
        normalizeReply(scraped) == normalizeReply(prompt)

    private fun normalizeReply(value: String): String =
        value.trim().replace(WHITESPACE_RUN, " ").lowercase()
}

/** Whether the currently displayed page may receive typed AiPASS prompts. */
internal enum class AiPassPromptTarget {
    /** The embedded page is an AiPASS page, so typing there is intended. */
    AIPASS_PAGE,

    /** The page belongs to a third party (SSO hop, consent screen, error page). */
    NOT_AIPASS_PAGE,

    /** Nothing is loaded yet. */
    NO_PAGE,
}

/**
 * Guards prompt injection by origin.
 *
 * The bridge used to type project content into whatever page happened to be on screen, including
 * identity-provider hops such as `auth0.com`, `line.me` or `supabase.co`. Those pages must never
 * receive Orqen's project text, so only an AiPASS-owned origin is allowed to be typed into.
 */
internal object AiPassPromptTargetPolicy {

    private val OWNED_DOMAINS = listOf("aipass.go.th", "aipass.net")

    fun decide(url: String): AiPassPromptTarget {
        val host = hostOf(url) ?: return AiPassPromptTarget.NO_PAGE
        return if (isOwnedHost(host)) {
            AiPassPromptTarget.AIPASS_PAGE
        } else {
            AiPassPromptTarget.NOT_AIPASS_PAGE
        }
    }

    fun hostOf(url: String): String? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return null
        val parsed = runCatching { java.net.URI(trimmed) }.getOrNull() ?: return null
        val host = parsed.host?.lowercase()?.trim()?.trimEnd('.')
        return host?.takeIf { it.isNotBlank() }
    }

    fun isOwnedHost(host: String): Boolean {
        val normalised = host.lowercase().trim().trimEnd('.')
        return OWNED_DOMAINS.any { domain -> normalised == domain || normalised.endsWith(".$domain") }
    }
}

/** What the page currently shows for the last assistant bubble. */
data class AiPassReplyProbe(
    val found: Boolean,
    val text: String,
    val streaming: Boolean,
    val count: Int,
    val title: String = "",
) {
    companion object {
        val Empty = AiPassReplyProbe(found = false, text = "", streaming = false, count = 0)
    }
}
