package com.orqen.harness.ui

import com.orqen.harness.model.ChatMessage

/**
 * Merges a persisted chat transcript into the messages currently on screen.
 *
 * A finished Cloud Build writes its final summary straight to disk (it may finish while the
 * user is on another chat, another project, or with the app in the background). Without this
 * merge the open chat kept showing the old transcript until the user left the project and
 * opened it again — often several times. Messages already on screen always win, so a live
 * streaming answer is never replaced by a stale copy, and the persisted order is preserved for
 * the messages that are added.
 */
internal fun mergePersistedMessages(
    current: List<ChatMessage>,
    saved: List<ChatMessage>,
): List<ChatMessage> {
    if (saved.isEmpty()) return current
    if (current.isEmpty()) return saved
    val knownIds = current.mapTo(HashSet(current.size)) { it.id }
    val missing = saved.filter { message ->
        message.id !in knownIds && (message.text.isNotBlank() || message.cloudBuildResult != null)
    }
    return if (missing.isEmpty()) current else current + missing
}
