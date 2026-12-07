package com.orqen.harness.cloud

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * The subset of the GitHub REST API Orqen needs for cloud builds.
 *
 * Kept behind an interface so the build engine can be unit tested without a
 * network connection.
 */
interface GitHubApi {
    fun account(token: String): String
    fun createRepository(token: String, name: String, private: Boolean, description: String): GitHubRepositoryInfo
    fun repository(token: String, fullName: String): GitHubRepositoryInfo?
    fun workflowId(token: String, fullName: String, workflowPath: String): Long?
    fun workflowRuns(token: String, fullName: String, workflowId: Long?, headSha: String): List<GitHubWorkflowRun>
    fun latestWorkflowRuns(token: String, fullName: String, workflowId: Long?, branch: String? = null): List<GitHubWorkflowRun> = emptyList()
    fun workflowRun(token: String, fullName: String, runId: Long): GitHubWorkflowRun
    fun jobs(token: String, fullName: String, runId: Long): List<GitHubWorkflowJob>
    fun jobLog(token: String, fullName: String, jobId: Long): String
    fun artifacts(token: String, fullName: String, runId: Long): List<GitHubArtifact>
    fun downloadArtifact(token: String, downloadUrl: String): ByteArray

    /**
     * Streams an artifact archive straight to [target] instead of materialising it in
     * memory. A release APK archive is tens of megabytes, so the in-memory path can
     * exhaust the heap on a low-end phone.
     *
     * The default keeps older clients working; [GitHubApiClient] overrides it with a
     * real streamed copy.
     */
    fun downloadArtifactToFile(token: String, downloadUrl: String, target: File): Boolean {
        val bytes = downloadArtifact(token, downloadUrl)
        target.parentFile?.mkdirs()
        target.writeBytes(bytes)
        return target.length() > 0L
    }

    /**
     * Starts a `workflow_dispatch` run for [workflowId] on [ref].
     *
     * Used when a push does not queue a run by itself — because the workflow filters
     * on paths, or because only `workflow_dispatch` is enabled — so "Build APK" still
     * starts a build instead of waiting for a run that never appears.
     */
    fun dispatchWorkflow(token: String, fullName: String, workflowId: Long, ref: String) {
        throw GitHubApiException(0, "This GitHub client cannot dispatch workflows")
    }
}

/** Supplies the authenticated GitHub token. Tokens are never persisted by Orqen. */
interface GitHubTokenProvider {
    /** Returns a non-blank token or throws with a user-facing message. */
    fun token(): String
}

class GitHubRestApi(
    private val apiBase: String = "https://api.github.com",
    private val userAgent: String = "Orqen-Android",
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 45_000,
) : GitHubApi {

    override fun account(token: String): String {
        val json = getJson("$apiBase/user", token)
        return json.optString("login").ifBlank {
            throw GitHubApiException(0, "GitHub did not return an account login")
        }
    }

    override fun createRepository(
        token: String,
        name: String,
        private: Boolean,
        description: String,
    ): GitHubRepositoryInfo {
        val body = JSONObject().apply {
            put("name", name)
            put("private", private)
            put("description", description)
            put("auto_init", false)
            put("has_issues", false)
            put("has_wiki", false)
            put("has_projects", false)
        }
        val json = requestJson(
            endpoint = "$apiBase/user/repos",
            token = token,
            method = "POST",
            body = body.toString().toByteArray(),
        )
        return json.toRepositoryInfo()
    }

    override fun repository(token: String, fullName: String): GitHubRepositoryInfo? = try {
        getJson("$apiBase/repos/${encodePath(fullName)}", token).toRepositoryInfo()
    } catch (error: GitHubApiException) {
        if (error.notFound) null else throw error
    }

    override fun workflowId(token: String, fullName: String, workflowPath: String): Long? {
        val json = getJson("$apiBase/repos/${encodePath(fullName)}/actions/workflows?per_page=100", token)
        val workflows = json.optJSONArray("workflows") ?: return null
        for (index in 0 until workflows.length()) {
            val workflow = workflows.optJSONObject(index) ?: continue
            if (workflow.optString("path") == workflowPath) {
                return workflow.optLong("id").takeIf { it > 0L }
            }
        }
        return null
    }

    override fun workflowRuns(
        token: String,
        fullName: String,
        workflowId: Long?,
        headSha: String,
    ): List<GitHubWorkflowRun> {
        val endpoint = if (workflowId != null) {
            "$apiBase/repos/${encodePath(fullName)}/actions/workflows/$workflowId/runs?head_sha=$headSha&per_page=30"
        } else {
            "$apiBase/repos/${encodePath(fullName)}/actions/runs?head_sha=$headSha&per_page=30"
        }
        val json = getJson(endpoint, token)
        val runs = json.optJSONArray("workflow_runs") ?: return emptyList()
        return (0 until runs.length()).mapNotNull { index ->
            runCatching { runs.getJSONObject(index).toWorkflowRun() }.getOrNull()
        }.filter { it.headSha == headSha }
    }

    override fun latestWorkflowRuns(
        token: String,
        fullName: String,
        workflowId: Long?,
        branch: String?,
    ): List<GitHubWorkflowRun> {
        val branchParam = branch?.takeIf(String::isNotBlank)?.let { "&branch=${URLEncoder.encode(it, "UTF-8")}" }.orEmpty()
        val endpoint = if (workflowId != null) {
            "$apiBase/repos/${encodePath(fullName)}/actions/workflows/$workflowId/runs?per_page=10$branchParam"
        } else {
            "$apiBase/repos/${encodePath(fullName)}/actions/runs?per_page=10$branchParam"
        }
        val json = getJson(endpoint, token)
        val runs = json.optJSONArray("workflow_runs") ?: return emptyList()
        return (0 until runs.length()).mapNotNull { index ->
            runCatching { runs.getJSONObject(index).toWorkflowRun() }.getOrNull()
        }
    }

    override fun workflowRun(token: String, fullName: String, runId: Long): GitHubWorkflowRun =
        getJson("$apiBase/repos/${encodePath(fullName)}/actions/runs/$runId", token).toWorkflowRun()

    override fun jobs(token: String, fullName: String, runId: Long): List<GitHubWorkflowJob> {
        val json = getJson("$apiBase/repos/${encodePath(fullName)}/actions/runs/$runId/jobs?per_page=100", token)
        val jobs = json.optJSONArray("jobs") ?: return emptyList()
        return (0 until jobs.length()).mapNotNull { index ->
            runCatching {
                val job = jobs.getJSONObject(index)
                GitHubWorkflowJob(
                    id = job.optLong("id"),
                    name = job.optString("name"),
                    status = job.optString("status"),
                    conclusion = job.optString("conclusion").takeIf(String::isNotBlank),
                    startedAt = job.optString("started_at").takeIf(String::isNotBlank),
                    completedAt = job.optString("completed_at").takeIf(String::isNotBlank),
                    steps = job.optJSONArray("steps")?.let { steps ->
                        (0 until steps.length()).mapNotNull { stepIndex ->
                            steps.optJSONObject(stepIndex)?.let { step ->
                                GitHubJobStep(
                                    name = step.optString("name"),
                                    status = step.optString("status"),
                                    conclusion = step.optString("conclusion").takeIf(String::isNotBlank),
                                )
                            }
                        }
                    }.orEmpty(),
                )
            }.getOrNull()
        }
    }

    /**
     * Downloads a job's log. GitHub answers with a redirect to a short-lived blob
     * URL, so the Authorization header must not be forwarded to that host.
     */
    override fun jobLog(token: String, fullName: String, jobId: Long): String {
        val bytes = download("$apiBase/repos/${encodePath(fullName)}/actions/jobs/$jobId/logs", token)
        return bytes.decodeToString().takeLast(2_000_000)
    }

    override fun artifacts(token: String, fullName: String, runId: Long): List<GitHubArtifact> {
        val json = getJson("$apiBase/repos/${encodePath(fullName)}/actions/runs/$runId/artifacts?per_page=100", token)
        val artifacts = json.optJSONArray("artifacts") ?: return emptyList()
        return (0 until artifacts.length()).mapNotNull { index ->
            runCatching {
                val artifact = artifacts.getJSONObject(index)
                GitHubArtifact(
                    id = artifact.optLong("id"),
                    name = artifact.optString("name"),
                    sizeInBytes = artifact.optLong("size_in_bytes"),
                    archiveDownloadUrl = artifact.optString("archive_download_url"),
                    expired = artifact.optBoolean("expired", false),
                )
            }.getOrNull()
        }
    }

    override fun downloadArtifact(token: String, downloadUrl: String): ByteArray =
        download(downloadUrl, token)

    /**
     * Copies the artifact archive to [target] without buffering it in heap memory.
     * GitHub answers with a redirect to a signed blob host that must not receive the
     * API token, mirroring [download].
     */
    override fun downloadArtifactToFile(token: String, downloadUrl: String, target: File): Boolean {
        val first = open(downloadUrl, token, redirect = true)
        val status = first.responseCode
        val connection = if (status in 300..399) {
            val location = first.getHeaderField("Location")
            first.disconnect()
            if (location.isNullOrBlank()) {
                throw GitHubApiException(status, "GitHub returned a redirect without a location")
            }
            open(location, token = null, redirect = false)
        } else {
            first
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) {
                val body = connection.errorStream?.let { stream ->
                    runCatching { stream.use { it.readBytes().decodeToString().take(500) } }.getOrNull()
                }.orEmpty()
                throw errorFor(code, body)
            }
            target.parentFile?.mkdirs()
            val temporary = File(target.parentFile, ".${target.name}.part")
            try {
                connection.inputStream.use { input ->
                    temporary.outputStream().buffered().use { output -> input.copyTo(output, DEFAULT_BUFFER_SIZE) }
                }
                if (temporary.length() <= 0L) return false
                if (!temporary.renameTo(target)) {
                    temporary.copyTo(target, overwrite = true)
                    temporary.delete()
                }
            } finally {
                temporary.delete()
            }
            return target.length() > 0L
        } finally {
            connection.disconnect()
        }
    }

    override fun dispatchWorkflow(token: String, fullName: String, workflowId: Long, ref: String) {
        val body = JSONObject().put("ref", ref).toString().toByteArray()
        request(
            endpoint = "$apiBase/repos/${encodePath(fullName)}/actions/workflows/$workflowId/dispatches",
            token = token,
            method = "POST",
            body = body,
        )
    }

    // --- HTTP plumbing -------------------------------------------------------

    private fun URLConnectionBody(
        connection: HttpURLConnection,
    ): Pair<Int, ByteArray> {
        val status = connection.responseCode
        val stream = if (status in 200..299) connection.inputStream else connection.errorStream
        val bytes = stream?.use { input ->
            val output = ByteArrayOutputStream()
            input.copyTo(output)
            output.toByteArray()
        } ?: ByteArray(0)
        return status to bytes
    }

    private fun requestJson(
        endpoint: String,
        token: String,
        method: String,
        body: ByteArray? = null,
        accept: String = "application/vnd.github+json",
    ): JSONObject {
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            instanceFollowRedirects = false
            setRequestProperty("Accept", accept)
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("User-Agent", userAgent)
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        try {
            if (body != null) connection.outputStream.use { it.write(body) }
            val (status, bytes) = URLConnectionBody(connection)
            val text = bytes.decodeToString()
            if (status !in 200..299) throw errorFor(status, text)
            return JSONObject(text)
        } finally {
            connection.disconnect()
        }
    }

    private fun getJson(endpoint: String, token: String): JSONObject =
        requestJson(endpoint, token, "GET")

    /** POSTs [body] and ignores the response payload (`202`/`204` with no JSON body). */
    private fun request(endpoint: String, token: String, method: String, body: ByteArray) {
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            instanceFollowRedirects = false
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("User-Agent", userAgent)
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
        }
        try {
            connection.outputStream.use { it.write(body) }
            val (status, bytes) = URLConnectionBody(connection)
            if (status !in 200..299) throw errorFor(status, bytes.decodeToString())
        } finally {
            connection.disconnect()
        }
    }

    private fun download(endpoint: String, token: String): ByteArray {
        val first = open(endpoint, token, redirect = true)
        val status = first.responseCode
        if (status in 300..399) {
            val location = first.getHeaderField("Location")
            first.disconnect()
            if (location.isNullOrBlank()) throw GitHubApiException(status, "GitHub returned a redirect without a location")
            // The signed blob URL must not receive the API token.
            val second = open(location, token = null, redirect = false)
            try {
                val (finalStatus, bytes) = URLConnectionBody(second)
                if (finalStatus !in 200..299) throw errorFor(finalStatus, bytes.decodeToString().take(500))
                return bytes
            } finally {
                second.disconnect()
            }
        }
        try {
            val (finalStatus, bytes) = URLConnectionBody(first)
            if (finalStatus !in 200..299) throw errorFor(finalStatus, bytes.decodeToString().take(500))
            return bytes
        } finally {
            first.disconnect()
        }
    }

    private fun open(endpoint: String, token: String?, redirect: Boolean): HttpURLConnection =
        (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            instanceFollowRedirects = redirect
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("User-Agent", userAgent)
            if (token != null) setRequestProperty("Authorization", "Bearer $token")
        }

    private fun errorFor(status: Int, body: String): GitHubApiException {
        val message = runCatching {
            JSONObject(body).optString("message").ifBlank { body }
        }.getOrDefault(body).trim().take(500)
        val rateLimited = status == 429 || "rate limit" in message.lowercase()
        return GitHubApiException(status, message.ifBlank { "GitHub returned HTTP $status" }, rateLimited)
    }

    private fun encodePath(fullName: String): String =
        fullName.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }

    private fun JSONObject.toRepositoryInfo(): GitHubRepositoryInfo {
        val fullName = optString("full_name")
        if (fullName.isBlank()) throw GitHubApiException(0, "GitHub did not return a repository name")
        return GitHubRepositoryInfo(
            fullName = fullName,
            htmlUrl = optString("html_url").ifBlank { "https://github.com/$fullName" },
            cloneUrl = optString("clone_url").ifBlank { "https://github.com/$fullName.git" },
            defaultBranch = optString("default_branch", ProjectRepository.DEFAULT_BRANCH)
                .ifBlank { ProjectRepository.DEFAULT_BRANCH },
            private = optBoolean("private", true),
            ownerLogin = optJSONObject("owner")?.optString("login").orEmpty().ifBlank {
                fullName.substringBefore('/')
            },
            // GET /repos/{owner}/{repo} only returns `permissions` for authenticated
            // callers; a missing block means the account can read but not write.
            canPush = optJSONObject("permissions")?.let { permissions ->
                permissions.optBoolean("push", false) ||
                    permissions.optBoolean("admin", false) ||
                    permissions.optBoolean("maintain", false)
            } ?: false,
        )
    }

    private fun JSONObject.toWorkflowRun(): GitHubWorkflowRun = GitHubWorkflowRun(
        id = optLong("id"),
        workflowId = optLong("workflow_id"),
        runNumber = optInt("run_number"),
        headSha = optString("head_sha"),
        status = optString("status"),
        conclusion = optString("conclusion").takeIf(String::isNotBlank),
        htmlUrl = optString("html_url"),
        createdAt = optString("created_at").takeIf(String::isNotBlank),
        runStartedAt = optString("run_started_at").takeIf(String::isNotBlank),
        workflowName = optString("name").takeIf(String::isNotBlank),
        event = optString("event").takeIf(String::isNotBlank),
        runAttempt = optInt("run_attempt", 1).coerceAtLeast(1),
    )
}

/** Reads the token stored by the GitHub CLI that Orqen already signs users in with. */
class GitHubCliTokenProvider(
    private val runGh: (List<String>) -> Pair<Int, String>,
) : GitHubTokenProvider {
    @Volatile
    private var cached: String? = null

    override fun token(): String {
        cached?.takeIf(String::isNotBlank)?.let { return it }
        val (exit, output) = runGh(listOf("auth", "token", "--hostname", "github.com"))
        val token = output.lineSequence().map(String::trim)
            .lastOrNull { it.isNotBlank() && !it.contains(' ') }
            .orEmpty()
        if (exit != 0 || token.isBlank()) {
            cached = null
            throw GitHubApiException(401, "GitHub is not connected. Sign in from Settings → GitHub & Build.")
        }
        cached = token
        return token
    }

    fun invalidate() {
        cached = null
    }
}

/** Extracts the APK from a downloaded artifacts ZIP archive, rejecting unsafe paths. */
object ArtifactExtractor {
    private const val MAX_ENTRY_BYTES = 512L * 1024 * 1024

    data class Extracted(
        val apkBytes: ByteArray,
        val apkName: String,
        val metadataJson: String?,
    )

    fun extractApk(zipBytes: ByteArray): Extracted? =
        java.util.zip.ZipInputStream(zipBytes.inputStream().buffered()).use { archive -> extractApk(archive) }

    /** Streams the archive from disk so a large artifact never has to be held in heap. */
    fun extractApk(archiveFile: File): Extracted? =
        java.util.zip.ZipInputStream(archiveFile.inputStream().buffered()).use { archive -> extractApk(archive) }

    private fun extractApk(archive: java.util.zip.ZipInputStream): Extracted? {
        var apk: Pair<String, ByteArray>? = null
        var metadata: String? = null
        run {
            while (true) {
                val entry = archive.nextEntry ?: break
                if (entry.isDirectory) continue
                val name = entry.name
                if (name.contains("..") || name.startsWith("/")) {
                    throw IllegalArgumentException("Artifact contains an unsafe path: $name")
                }
                val lower = name.lowercase()
                when {
                    lower.endsWith(".apk") && apk == null -> {
                        apk = name.substringAfterLast('/') to readEntry(archive)
                    }
                    lower.endsWith(AndroidWorkflowTemplate.METADATA_FILE) && metadata == null -> {
                        metadata = readEntry(archive).decodeToString()
                    }
                    else -> Unit
                }
                archive.closeEntry()
            }
        }
        val selected = apk ?: return null
        return Extracted(selected.second, selected.first, metadata)
    }

    private fun readEntry(archive: java.util.zip.ZipInputStream): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        while (true) {
            val read = archive.read(buffer)
            if (read < 0) break
            total += read
            if (total > MAX_ENTRY_BYTES) throw IllegalArgumentException("Artifact entry is too large")
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    fun sha256(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    fun sha256(file: File): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
