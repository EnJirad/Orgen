package com.enjirad.orqen.cloud

/**
 * Maps the project's Git remote onto its GitHub repository.
 *
 * The project's `origin` remote is the single source of truth for where a push
 * lands, so the workspace card reads it instead of asking the user to pick a
 * repository again. Only HTTPS/SSH remotes hosted on `github.com` are recognised;
 * anything else (a local mirror, GitLab, a private host) is reported as "not a
 * GitHub repository" rather than silently retargeted.
 */
object GitHubRemote {
    private const val HOST = "github.com"

    private val httpsPattern = Regex(
        """^https?://(?:[^@/]+@)?(?:www\.)?$HOST/([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+?)/?$""",
        RegexOption.IGNORE_CASE,
    )
    private val sshPattern = Regex(
        """^(?:ssh://)?git@$HOST[:/]([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+?)/?$""",
        RegexOption.IGNORE_CASE,
    )
    private val gitProtocolPattern = Regex(
        """^git://$HOST/([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+?)/?$""",
        RegexOption.IGNORE_CASE,
    )

    /** Returns `owner/repo` for a GitHub remote URL, or null for anything else. */
    fun fullName(remoteUrl: String?): String? {
        val value = remoteUrl?.trim()?.takeIf(String::isNotBlank) ?: return null
        val match = httpsPattern.matchEntire(value)
            ?: sshPattern.matchEntire(value)
            ?: gitProtocolPattern.matchEntire(value)
            ?: return null
        val owner = match.groupValues[1]
        val name = match.groupValues[2].removeSuffix(".git").removeSuffix(".GIT")
        if (owner.isBlank() || name.isBlank()) return null
        if (name == "." || name == "..") return null
        return "$owner/$name"
    }

    fun htmlUrl(fullName: String): String = "https://$HOST/$fullName"
}
