package com.orqen.harness.data

/**
 * Chooses the next saved API key when the current one is rejected.
 *
 * Two things matter, and both used to be implicit in the view model:
 *
 *  - **Only a per-key failure rotates.** A dead or revoked key, an exhausted quota or a "user not
 *    found" is about *that key*, so another saved key may work. A plain HTTP 429 rate limit is
 *    not: it is temporary and belongs to the supervisor's Retry-After path, otherwise the app
 *    would silently burn through every key instead of waiting the few seconds the provider asked
 *    for. HTTP 5xx and network failures never rotate either.
 *  - **A key is tried at most once per run.** [selectNext] skips every key already recorded as
 *    failed, so a rotation loop can never oscillate between two keys.
 */
object ApiKeyRotation {

    /**
     * Markers that identify a failure of *this key* rather than of the connection.
     *
     * Rate limiting is deliberately absent — see the class documentation.
     */
    private val perKeyFailureMarkers = listOf(
        "api key",
        "api_key",
        "authentication",
        "unauthorized",
        "user not found",
        "http 401",
        "http 403",
        "expired",
        "quota",
        "insufficient",
        "credit balance",
    )

    /** True when [reason] means the active key is unusable and another saved key should be tried. */
    fun isRotationCandidate(reason: String): Boolean {
        val value = reason.lowercase()
        return perKeyFailureMarkers.any { it in value }
    }

    /**
     * The active key, or null when no saved key is marked active.
     *
     * Kept here so the view model cannot pick "the first credential" by accident.
     */
    fun activeKey(credentials: List<ApiKeyCredential>): ApiKeyCredential? =
        credentials.firstOrNull { it.isActive }

    /**
     * The next key to try, or null when every saved key has already failed.
     *
     * [failedKeyIds] must contain the id of the key that just failed. The result is stable: the
     * same credentials and failed set always produce the same key, and an id already in
     * [failedKeyIds] is never returned.
     */
    fun selectNext(credentials: List<ApiKeyCredential>, failedKeyIds: Set<String>): ApiKeyCredential? =
        credentials.firstOrNull { it.id !in failedKeyIds }

    /** True when there is nothing left to rotate to, so the failure must be reported as-is. */
    fun isExhausted(credentials: List<ApiKeyCredential>, failedKeyIds: Set<String>): Boolean =
        selectNext(credentials, failedKeyIds) == null
}
