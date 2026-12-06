package com.orqen.harness.browser

/*
 * Universal AI Browser Engine for Orqen.
 *
 * Portions of the DOM indexing, element interaction, console capture, and
 * screenshot architecture are adapted from AndroidHarness
 * (https://github.com/Sanuu7/AndroidHarness), MIT License — Copyright (c) 2026 Sanuu7.
 */

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Tabs remembered across process death.
 *
 * Only the page identity is stored (project, tab id, URL, title). Cookies, DOM storage, local and
 * session storage stay inside the WebView's own profile/disk cache — this store never reads or
 * writes credentials, tokens, or page contents, matching the engine's "never extract secrets from
 * the page" rule.
 */
internal data class BrowserSessionSnapshot(
    val tabs: List<BrowserTabState> = emptyList(),
    /** Project id to the tab that was focused when the process ended. */
    val activeTabByProject: Map<String, String> = emptyMap(),
)

/** Upper bound on restored tabs so a pathological session cannot resurrect dozens of WebViews. */
internal const val MAX_RESTORED_TABS = 12

/**
 * A URL worth restoring.
 *
 * Blank placeholders (`about:blank`, `data:`) carry no session, and restoring them would only
 * recreate an empty tab.
 */
internal fun String.isRestorableBrowserUrl(): Boolean {
    val value = trim()
    if (value.isEmpty()) return false
    val lower = value.lowercase()
    if (lower == "about:blank") return false
    if (lower.startsWith("about:")) return false
    if (lower.startsWith("data:")) return false
    if (lower.startsWith("javascript:")) return false
    return lower.startsWith("http://") ||
        lower.startsWith("https://") ||
        lower.startsWith("file://")
}

/**
 * JSON file backing [BrowserSessionSnapshot].
 *
 * Every operation is best-effort: a corrupt or unwritable file must never break browsing, so reads
 * fall back to an empty snapshot and writes are swallowed after logging.
 */
internal class BrowserSessionStore(
    private val file: File,
    private val log: (String) -> Unit = {},
) {
    fun load(): BrowserSessionSnapshot {
        if (!file.isFile) return BrowserSessionSnapshot()
        return runCatching {
            val root = JSONObject(file.readText())
            val rawTabs = root.optJSONArray(KEY_TABS) ?: JSONArray()
            val tabs = buildList {
                for (index in 0 until rawTabs.length()) {
                    val json = rawTabs.optJSONObject(index) ?: continue
                    val projectId = json.optString(KEY_PROJECT_ID).takeIf { it.isNotBlank() } ?: continue
                    val url = json.optString(KEY_URL)
                    if (!url.isRestorableBrowserUrl()) continue
                    val tabId = json.optString(KEY_TAB_ID).takeIf { it.isNotBlank() } ?: continue
                    add(
                        BrowserTabState(
                            tabId = tabId,
                            projectId = projectId,
                            sessionId = json.optString(KEY_SESSION_ID),
                            profileId = json.optString(KEY_PROFILE_ID, "default").ifBlank { "default" },
                            title = json.optString(KEY_TITLE).ifBlank { url },
                            url = url,
                        ),
                    )
                    if (size >= MAX_RESTORED_TABS) break
                }
            }
            val rawActive = root.optJSONObject(KEY_ACTIVE)
            val active = buildMap {
                if (rawActive != null) {
                    val keys = rawActive.keys()
                    while (keys.hasNext()) {
                        val projectId = keys.next()
                        val tabId = rawActive.optString(projectId)
                        if (projectId.isNotBlank() && tabId.isNotBlank()) put(projectId, tabId)
                    }
                }
            }
            BrowserSessionSnapshot(tabs = tabs, activeTabByProject = active)
        }.getOrElse { error ->
            log("Browser session could not be read: ${error.message}")
            BrowserSessionSnapshot()
        }
    }

    fun save(snapshot: BrowserSessionSnapshot) {
        runCatching {
            val tabsJson = JSONArray()
            snapshot.tabs
                .filter { it.url.isRestorableBrowserUrl() }
                .take(MAX_RESTORED_TABS)
                .forEach { tab ->
                    tabsJson.put(
                        JSONObject()
                            .put(KEY_TAB_ID, tab.tabId)
                            .put(KEY_PROJECT_ID, tab.projectId)
                            .put(KEY_SESSION_ID, tab.sessionId)
                            .put(KEY_PROFILE_ID, tab.profileId)
                            .put(KEY_TITLE, tab.title)
                            .put(KEY_URL, tab.url),
                    )
                }
            val activeJson = JSONObject()
            snapshot.activeTabByProject.forEach { (projectId, tabId) ->
                activeJson.put(projectId, tabId)
            }
            val root = JSONObject()
                .put(KEY_VERSION, 1)
                .put(KEY_TABS, tabsJson)
                .put(KEY_ACTIVE, activeJson)
            file.parentFile?.mkdirs()
            file.writeText(root.toString())
        }.onFailure { error ->
            log("Browser session could not be written: ${error.message}")
        }
    }

    private companion object {
        const val KEY_VERSION = "version"
        const val KEY_TABS = "tabs"
        const val KEY_ACTIVE = "active"
        const val KEY_TAB_ID = "tabId"
        const val KEY_PROJECT_ID = "projectId"
        const val KEY_SESSION_ID = "sessionId"
        const val KEY_PROFILE_ID = "profileId"
        const val KEY_TITLE = "title"
        const val KEY_URL = "url"
    }
}
