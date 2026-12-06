package com.orqen.harness.runtime

import org.json.JSONObject

/**
 * The single place where MCP authentication material is turned into headers.
 *
 * Users paste either a raw token (`ghp_xxx`) or a complete header value
 * (`Bearer ghp_xxx`). Both must end up as exactly one correctly formed
 * `Authorization` header, because sending `Bearer Bearer ghp_xxx` makes remote
 * servers answer `HTTP 400: Authorization ... is badly formatted`.
 *
 * Values handled here are secrets: they are never logged, never included in an
 * error message, and never placed in AI context.
 */
internal object McpAuthNormalizer {

    /** Header values never contain these; anything else is a control character typo. */
    private fun Char.isForbiddenHeaderValueChar(): Boolean = this == '\r' || this == '\n' || this == '\u0000' || isISOControl()

    private val bearerPrefix = Regex("^bearer(?:\\s*:)?\\s+", RegexOption.IGNORE_CASE)
    private val authorizationLabel = Regex("^authorization\\s*:\\s*", RegexOption.IGNORE_CASE)

    /** Schemes Orqen must never rewrite into a Bearer token. */
    private val nonBearerSchemes = listOf(
        "basic", "digest", "negotiate", "ntlm", "apikey", "api-key", "token", "key", "sso-key", "jwt",
    )

    /** Display casing for the schemes above; the token itself is never touched. */
    private val canonicalSchemes = mapOf(
        "basic" to "Basic",
        "digest" to "Digest",
        "negotiate" to "Negotiate",
        "ntlm" to "NTLM",
        "apikey" to "ApiKey",
        "api-key" to "Api-Key",
        "token" to "Token",
        "key" to "Key",
        "sso-key" to "SSO-Key",
        "jwt" to "JWT",
    )

    private val headerNamePattern = Regex("^[A-Za-z0-9!#$%&'*+.^_`|~-]+$")

    /**
     * Returns a complete, well-formed Authorization header value, or null when
     * the input holds no usable credential.
     *
     * - `ghp_abc`             -> `Bearer ghp_abc`
     * - `Bearer ghp_abc`      -> `Bearer ghp_abc`
     * - `Bearer Bearer ghp_abc` -> `Bearer ghp_abc`
     * - `Basic dXNlcjpwYXNz`  -> `Basic dXNlcjpwYXNz` (never rewritten)
     */
    fun normalizeAuthorization(raw: String?): String? {
        val cleaned = sanitizeValue(raw) ?: return null
        var value = cleaned
        // A user may paste the whole header line rather than just its value.
        value = authorizationLabel.replace(value, "").trim()
        if (value.isBlank()) return null

        // Collapse every repeated Bearer prefix: "Bearer Bearer x" -> "x".
        while (true) {
            val match = bearerPrefix.find(value) ?: break
            if (match.range.first != 0) break
            value = value.substring(match.range.last + 1).trim()
            if (value.isBlank()) return null
        }

        if (value.isBlank()) return null
        // After removing an accidental double Bearer the remainder may itself be
        // a real scheme: "Bearer Basic abc" is a Basic credential, not a Bearer.
        val spaceIndex = value.indexOf(' ')
        val schemeToken = if (spaceIndex >= 0) value.substring(0, spaceIndex) else value
        val scheme = schemeToken.lowercase()
        if (scheme in nonBearerSchemes) {
            // Keep the credential byte-for-byte; only the scheme casing is canonical.
            val rest = if (spaceIndex >= 0) value.substring(spaceIndex) else ""
            return (canonicalSchemes[scheme] ?: schemeToken) + rest
        }
        // A bare "bearer" (or "Bearer" left after collapsing) carries no credential,
        // and sending it is exactly what produces "Authorization is badly formatted".
        if (scheme == "bearer") return null
        return "Bearer $value"
    }

    /**
     * Trims, strips wrapping quotes, drops header-breaking control characters and
     * collapses whitespace runs so a pasted multi-line token becomes one value.
     */
    fun sanitizeValue(raw: String?): String? {
        if (raw == null) return null
        var value = raw.filterNot { it.isForbiddenHeaderValueChar() }.trim()
        if (value.length >= 2) {
            val first = value.first()
            val last = value.last()
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                value = value.substring(1, value.length - 1).trim()
            }
        }
        value = value.replace(Regex("\\s+"), " ").trim()
        return value.ifBlank { null }
    }

    /** True when [value] already carries an authentication scheme. */
    fun hasExplicitScheme(value: String?): Boolean {
        val cleaned = sanitizeValue(value) ?: return false
        // A single word is the scheme itself; only split when a credential follows.
        val scheme = cleaned.substringBefore(' ').lowercase()
        return scheme == "bearer" || scheme in nonBearerSchemes
    }

    /** The token part of a Bearer value, for pre-filling an edit form. */
    fun bearerTokenOf(value: String?): String? {
        val normalized = normalizeAuthorization(value) ?: return null
        return normalized.takeIf { it.startsWith("Bearer ", ignoreCase = true) }
            ?.substringAfter(' ')?.trim()?.ifBlank { null }
    }

    /**
     * Rewrites [headers] so it holds at most one `Authorization` entry, spelled
     * canonically and normalized. Duplicate authorization headers are ignored
     * case-insensitively; the last non-blank value wins.
     */
    fun normalizeHeaders(headers: JSONObject?): JSONObject {
        val result = JSONObject()
        if (headers == null) return result
        var authorization: String? = null
        for (name in headers.keys().asSequence().toList()) {
            val value = headers.opt(name)
            if (name.equals(AUTHORIZATION, ignoreCase = true)) {
                val candidate = (value as? String)?.takeIf { it.isNotBlank() }
                if (candidate != null) authorization = candidate
                continue
            }
            if (value is String) result.put(name, sanitizeValue(value).orEmpty())
        }
        normalizeAuthorization(authorization)?.let { result.put(AUTHORIZATION, it) }
        return result
    }

    /** Normalizes a raw `Authorization` input plus any extra headers from the editor. */
    fun buildHeaders(rawAuthorization: String?, extraHeaders: JSONObject?): JSONObject {
        val result = normalizeHeaders(extraHeaders)
        val normalized = normalizeAuthorization(rawAuthorization)
        if (normalized != null) result.put(AUTHORIZATION, normalized)
        return result
    }

    /**
     * Validates header names and values from user input. Error messages name the
     * offending header but never repeat a value that may be a credential.
     */
    fun validateHeaders(headers: JSONObject) {
        for (name in headers.keys().asSequence()) {
            require(name.isNotBlank() && headerNamePattern.matches(name)) {
                "Header names may only use letters, digits, and !#$%&'*+-.^_`|~."
            }
            val value = headers.opt(name)
            require(value is String) { "Header values must be text." }
            require(value.none { it.isForbiddenHeaderValueChar() }) { "Header values cannot span multiple lines." }
        }
        val authorizationCount = headers.keys().asSequence().count { it.equals(AUTHORIZATION, ignoreCase = true) }
        require(authorizationCount <= 1) { "Set the Authorization header only once." }
    }

    const val AUTHORIZATION = "Authorization"

    /** Header names whose values are secrets and must be masked in UI and logs. */
    fun isSecretHeader(name: String): Boolean {
        val lower = name.lowercase()
        return lower == "authorization" || lower.contains("token") || lower.contains("key") ||
            lower.contains("secret") || lower.contains("cookie") || lower.contains("password")
    }
}
