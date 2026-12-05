package com.orqen.harness.aipass

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.util.Locale

/**
 * Explicit, non-conflated browser authentication and session states for AiPASS.
 *
 * Strictly enforces honesty:
 * - Returning to Orqen from Chrome Custom Tabs transitions to [RETURNED_TO_APP],
 *   NEVER to [AUTHENTICATION_VERIFIED] or [TRANSPORT_CONNECTED].
 * - Chrome Custom Tabs cookies and Android WebView cookies are separate OS storages;
 *   logging in via Google in Custom Tabs persists inside the Chrome Custom Tabs session
 *   and is NOT assumed to exist inside Android WebView.
 */
enum class AiPassBrowserSessionState(val storageId: String) {
    IDLE("idle"),
    BROWSER_OPENED("browser_opened"),
    AUTHENTICATION_IN_PROGRESS("authentication_in_progress"),
    RETURNED_TO_APP("returned_to_app"),
    AUTHENTICATION_VERIFIED("authentication_verified"),
    WEBVIEW_SESSION_AUTHENTICATED("webview_session_authenticated"),
    TRANSPORT_CONNECTED("transport_connected"),
    SESSION_EXPIRED("session_expired"),
    AUTHENTICATION_FAILED("authentication_failed"),
    ;

    companion object {
        fun fromStorage(value: String?): AiPassBrowserSessionState =
            entries.firstOrNull { it.storageId == value?.trim()?.lowercase(Locale.ROOT) } ?: IDLE
    }
}

data class AiPassBrowserSessionSnapshot(
    val state: AiPassBrowserSessionState = AiPassBrowserSessionState.IDLE,
    val lastUrl: String = AiPassSessionBridgeDefaults.OFFICIAL_PORTAL_URL,
    val usedCustomTabs: Boolean = false,
    val openedAtMs: Long? = null,
    val returnedAtMs: Long? = null,
    val statusNote: String = "",
)

interface AiPassBrowserSessionStorage {
    fun load(): AiPassBrowserSessionSnapshot
    fun save(snapshot: AiPassBrowserSessionSnapshot)
}

class InMemoryAiPassBrowserSessionStorage : AiPassBrowserSessionStorage {
    private var current = AiPassBrowserSessionSnapshot()
    override fun load(): AiPassBrowserSessionSnapshot = current
    override fun save(snapshot: AiPassBrowserSessionSnapshot) {
        current = snapshot
    }
}

private class SharedPrefsAiPassBrowserSessionStorage(context: Context) : AiPassBrowserSessionStorage {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(): AiPassBrowserSessionSnapshot {
        val raw = prefs.getString(KEY_SNAPSHOT, null).orEmpty()
        if (raw.isBlank()) return AiPassBrowserSessionSnapshot()
        return runCatching {
            val obj = JSONObject(raw)
            AiPassBrowserSessionSnapshot(
                state = AiPassBrowserSessionState.fromStorage(obj.optString("state")),
                lastUrl = obj.optString("lastUrl", AiPassSessionBridgeDefaults.OFFICIAL_PORTAL_URL)
                    .ifBlank { AiPassSessionBridgeDefaults.OFFICIAL_PORTAL_URL },
                usedCustomTabs = obj.optBoolean("usedCustomTabs", false),
                openedAtMs = obj.optLong("openedAtMs", 0L).takeIf { it > 0L },
                returnedAtMs = obj.optLong("returnedAtMs", 0L).takeIf { it > 0L },
                statusNote = obj.optString("statusNote", ""),
            )
        }.getOrDefault(AiPassBrowserSessionSnapshot())
    }

    override fun save(snapshot: AiPassBrowserSessionSnapshot) {
        val json = JSONObject().apply {
            put("state", snapshot.state.storageId)
            put("lastUrl", snapshot.lastUrl)
            put("usedCustomTabs", snapshot.usedCustomTabs)
            put("openedAtMs", snapshot.openedAtMs ?: 0L)
            put("returnedAtMs", snapshot.returnedAtMs ?: 0L)
            put("statusNote", snapshot.statusNote)
        }
        prefs.edit().putString(KEY_SNAPSHOT, json.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "orqen_aipass_browser_session"
        private const val KEY_SNAPSHOT = "snapshot_v1"
    }
}

/**
 * Process-scoped, persisted browser session lifecycle controller for AiPASS.
 * Survives Activity recreation, Custom Tabs return, and process death without
 * ever storing passwords, cookies, or OAuth tokens.
 */
class AiPassBrowserSessionController(
    private val storage: AiPassBrowserSessionStorage,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val _snapshot = MutableStateFlow(storage.load())
    val snapshot: StateFlow<AiPassBrowserSessionSnapshot> = _snapshot.asStateFlow()

    fun onCustomTabOpened(url: String, forGoogleAuth: Boolean) {
        val nextState = if (forGoogleAuth) {
            AiPassBrowserSessionState.AUTHENTICATION_IN_PROGRESS
        } else {
            AiPassBrowserSessionState.BROWSER_OPENED
        }
        update {
            it.copy(
                state = nextState,
                lastUrl = url.ifBlank { AiPassSessionBridgeDefaults.OFFICIAL_PORTAL_URL },
                usedCustomTabs = true,
                openedAtMs = clock(),
                statusNote = if (forGoogleAuth) {
                    "Google sign-in opened in Chrome Custom Tabs"
                } else {
                    "AiPASS opened in Chrome Custom Tabs"
                },
            )
        }
    }

    /**
     * Called when Orqen resumes after the user closes or returns from Chrome Custom Tabs.
     * NEVER promotes to AUTHENTICATION_VERIFIED or TRANSPORT_CONNECTED without real verification.
     */
    fun onReturnedToApp() {
        val current = _snapshot.value
        if (current.state == AiPassBrowserSessionState.BROWSER_OPENED ||
            current.state == AiPassBrowserSessionState.AUTHENTICATION_IN_PROGRESS
        ) {
            update {
                it.copy(
                    state = AiPassBrowserSessionState.RETURNED_TO_APP,
                    returnedAtMs = clock(),
                    statusNote = "Returned from Chrome Custom Tabs. Your Google login session stays in Custom Tabs (separate from WebView cookies).",
                )
            }
        }
    }

    /**
     * Re-verifies browser session state when Orqen returns to the foreground using
     * only observable, non-secret signals (current WebView URL path + boolean cookie
     * presence inside Orqen's own WebView — NEVER reads Chrome cookies or secrets).
     *
     * Strictly NEVER promotes to [TRANSPORT_CONNECTED] or [AUTHENTICATION_VERIFIED]
     * without an actual verified round-trip.
     */
    fun verifyForegroundWebViewState(
        webViewUrl: String?,
        hasWebViewCookies: Boolean,
    ) {
        val current = _snapshot.value
        val url = webViewUrl.orEmpty()
        val isChatOrAppPath = url.contains("/chat", ignoreCase = true) ||
            url.contains("/dashboard", ignoreCase = true) ||
            url.contains("/app", ignoreCase = true)
        val isLoginPath = url.contains("/login", ignoreCase = true) ||
            url.contains("/signin", ignoreCase = true) ||
            url.contains("/auth", ignoreCase = true)

        when {
            hasWebViewCookies && isChatOrAppPath && !isLoginPath -> {
                update {
                    it.copy(
                        state = AiPassBrowserSessionState.WEBVIEW_SESSION_AUTHENTICATED,
                        lastUrl = url,
                        usedCustomTabs = false,
                        returnedAtMs = clock(),
                        statusNote = "Verified active AiPASS WebView session (in-app).",
                    )
                }
            }
            current.state == AiPassBrowserSessionState.BROWSER_OPENED ||
                current.state == AiPassBrowserSessionState.AUTHENTICATION_IN_PROGRESS -> {
                onReturnedToApp()
            }
            current.state == AiPassBrowserSessionState.WEBVIEW_SESSION_AUTHENTICATED && (!hasWebViewCookies || isLoginPath) -> {
                onSessionExpired("AiPASS WebView returned to login page or session expired.")
            }
        }
    }

    fun onWebViewChatPageReached(url: String) {
        update {
            it.copy(
                state = AiPassBrowserSessionState.WEBVIEW_SESSION_AUTHENTICATED,
                lastUrl = url.ifBlank { it.lastUrl },
                usedCustomTabs = false,
                statusNote = "AiPASS WebView reached chat page",
            )
        }
    }

    fun onTransportVerified() {
        update {
            it.copy(
                state = AiPassBrowserSessionState.TRANSPORT_CONNECTED,
                statusNote = "Authorized AiPASS transport verified",
            )
        }
    }

    fun onSessionExpired(reason: String = "AiPASS session expired") {
        update {
            it.copy(
                state = AiPassBrowserSessionState.SESSION_EXPIRED,
                statusNote = reason,
            )
        }
    }

    fun onAuthenticationFailed(reason: String) {
        update {
            it.copy(
                state = AiPassBrowserSessionState.AUTHENTICATION_FAILED,
                statusNote = reason,
            )
        }
    }

    fun onDisconnectOrLogout() {
        update {
            AiPassBrowserSessionSnapshot(
                state = AiPassBrowserSessionState.IDLE,
                lastUrl = AiPassSessionBridgeDefaults.OFFICIAL_PORTAL_URL,
                usedCustomTabs = false,
                statusNote = "",
            )
        }
    }

    private fun update(transform: (AiPassBrowserSessionSnapshot) -> AiPassBrowserSessionSnapshot) {
        val next = transform(_snapshot.value)
        _snapshot.value = next
        storage.save(next)
    }

    companion object {
        @Volatile
        private var instance: AiPassBrowserSessionController? = null

        fun getInstance(context: Context): AiPassBrowserSessionController =
            instance ?: synchronized(this) {
                instance ?: AiPassBrowserSessionController(
                    storage = SharedPrefsAiPassBrowserSessionStorage(context.applicationContext),
                ).also { instance = it }
            }
    }
}

/**
 * Launches AiPASS and Google Authentication in Chrome Custom Tabs (AndroidX Browser)
 * so the website and Google OAuth share the exact same persistent Chrome browser session,
 * with a clean Close button back to Orqen and safe fallback to ACTION_VIEW.
 */
object AiPassCustomTabsLauncher {
    fun launch(context: Context, url: String): Boolean {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        return runCatching {
            val customTabsIntent = CustomTabsIntent.Builder()
                .setShowTitle(true)
                .setUrlBarHidingEnabled(false)
                .build()
            customTabsIntent.launchUrl(context, uri)
            true
        }.getOrElse {
            runCatching {
                val fallback = Intent(Intent.ACTION_VIEW, uri).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(fallback)
                true
            }.getOrDefault(false)
        }
    }
}
