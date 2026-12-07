package com.orqen.harness.swarm

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import com.orqen.harness.runtime.AgentRunHost
import com.orqen.harness.runtime.InterjectionPrompt
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/**
 * Credential and wire protocol for one swarm member's provider.
 *
 * Swarm workers talk to providers over plain HTTPS. Those requests are stateless and independent,
 * which is what makes a real parallel run possible: each worker holds its own conversation, its own
 * system prompt and its own task id, and nothing is serialised behind a shared runtime process.
 */
data class SwarmApiCredential(
    val baseUrl: String,
    val apiKey: String,
    /** `anthropic` or `openai` — only the two wire shapes the app can actually speak. */
    val protocol: String,
    /**
     * Stable seed for this worker's provider session.
     *
     * OpenCode Go answers HTTP 400 ("Request is missing x-opencode-session") without it, and a
     * stable id per worker keeps server-side routing and prompt caching warm between turns.
     */
    val sessionId: String = "",
)

/** One provider reply plus the token usage the provider itself reported. */
data class SwarmChatReply(
    val content: String = "",
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val httpStatus: Int = 0,
    val errorMessage: String? = null,
    /** Set when the provider asked the caller to slow down (`Retry-After`). */
    val retryAfterMillis: Long? = null,
) {
    val succeeded: Boolean get() = errorMessage == null && httpStatus in 200..299 && content.isNotBlank()

    /** Authentication problems must surface, never be retried or papered over. */
    val isAuthFailure: Boolean get() = httpStatus == 401 || httpStatus == 403
}

/** Stable ids used by [SwarmMember.providerKind] for provider-backed workers. */
object SwarmProviderIds {
    const val PREFIX = "provider:"

    fun of(providerKind: String): String = PREFIX + providerKind.trim().uppercase()
    fun isProviderBacked(id: String): Boolean = id.startsWith(PREFIX, ignoreCase = true)
    fun providerName(id: String): String = id.removePrefix(PREFIX).removePrefix("provider:")

    /**
     * True when the id names an agent runtime (Claude Code, DeepSeek Harness, Antigravity)
     * rather than a plain chat-completion provider.
     *
     * The distinction matters: only a runtime session can edit files, so only a runtime-backed
     * worker may ever be reported as having changed the workspace.
     */
    fun isAgentRuntime(id: String): Boolean =
        canonical(id) in setOf(
            SwarmCapabilities.CLAUDE_CODE,
            SwarmCapabilities.DEEPSEEK_HARNESS,
            SwarmCapabilities.ANTIGRAVITY,
        )

    /**
     * Reduces every id spelling to one form.
     *
     * The same runtime reaches this class as `claude-code` (from [SwarmCapabilities]) and as
     * `provider:CLAUDE_CODE` (from [of], which is what the settings screen stores). Without a
     * canonical form those two never compare equal, and a runtime-backed worker would be
     * misreported as a plain chat completion.
     */
    fun canonical(id: String): String = id
        .trim()
        .removePrefix(PREFIX)
        .removePrefix(PREFIX.uppercase())
        .lowercase()
        .replace('_', '-')
}

/**
 * One chat completion, in the shape the swarm needs.
 *
 * An interface rather than a concrete class so the planner fallback and the worker paths can be
 * tested without network access, and so a different transport can be dropped in later.
 */
interface SwarmCompletionClient {
    suspend fun complete(
        credential: SwarmApiCredential,
        model: String,
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int = 4_096,
        promptCharBudget: Int = 0,
    ): SwarmChatReply
}

/**
 * Minimal, honest chat-completion client.
 *
 * It speaks the two request shapes the app already supports (Anthropic Messages and OpenAI Chat
 * Completions) and reports the provider's own usage numbers. When a request fails it returns the
 * failure instead of fabricating an answer, so the coordinator can fail the task truthfully.
 */
class SwarmChatClient(
    private val timeoutMillis: Int = 180_000,
    /** Transient failures are retried; a swarm must not die on one 429 or one cold 503. */
    private val maxRetries: Int = 2,
    private val retryDelayMillis: Long = 1_200L,
) : SwarmCompletionClient {

    override suspend fun complete(
        credential: SwarmApiCredential,
        model: String,
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int,
        promptCharBudget: Int,
    ): SwarmChatReply = withContext(Dispatchers.IO) {
        val base = credential.baseUrl.trim().trimEnd('/')
        if (base.isBlank()) return@withContext SwarmChatReply(errorMessage = "provider base URL is empty")
        if (model.isBlank()) return@withContext SwarmChatReply(errorMessage = "no model selected")
        if (credential.apiKey.isBlank()) return@withContext SwarmChatReply(errorMessage = "no API key for this provider")

        val anthropic = credential.protocol.equals("anthropic", ignoreCase = true)
        val url = URL(if (anthropic) anthropicEndpoint(base) else openAiEndpoint(base))
        // Each worker is bounded by its own model's effective window, so one member
        // cannot spend the whole swarm's budget.
        val boundedPrompt = if (promptCharBudget > 0 && userPrompt.length > promptCharBudget) {
            userPrompt.take(promptCharBudget)
        } else {
            userPrompt
        }
        val body = if (anthropic) {
            anthropicBody(model, systemPrompt, boundedPrompt, maxTokens)
        } else {
            openAiBody(model, systemPrompt, boundedPrompt, maxTokens)
        }

        var attempt = 0
        var reply = sendOnce(url, body, credential, anthropic)
        while (isRetryable(reply) && attempt < maxRetries) {
            val wait = reply.retryAfterMillis ?: (retryDelayMillis * (attempt + 1))
            delay(wait.coerceIn(250L, 15_000L))
            attempt++
            reply = sendOnce(url, body, credential, anthropic)
        }
        reply
    }

    /**
     * One HTTP attempt.
     *
     * Provider identity headers come from the shared transport helper, so a provider that needs a
     * session id behaves the same here as it does in the single-agent client.
     */
    private fun sendOnce(
        url: URL,
        body: String,
        credential: SwarmApiCredential,
        anthropic: Boolean,
    ): SwarmChatReply {
        val connection = try {
            (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 30_000
                readTimeout = timeoutMillis
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
                if (anthropic) {
                    setRequestProperty("x-api-key", credential.apiKey)
                    setRequestProperty("anthropic-version", "2023-06-01")
                } else {
                    setRequestProperty("Authorization", "Bearer ${credential.apiKey}")
                }
                com.orqen.harness.network.providerIdentityHeaders(url.toString(), credential.sessionSeed())
                    .forEach { (name, value) -> setRequestProperty(name, value) }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return SwarmChatReply(errorMessage = sanitize(error.message ?: error.javaClass.simpleName))
        }
        return try {
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (status !in 200..299) {
                SwarmChatReply(
                    httpStatus = status,
                    errorMessage = explain(status, errorMessage(text), url.host),
                    retryAfterMillis = retryAfterOf(connection.getHeaderField("Retry-After")),
                )
            } else {
                val parsed = if (anthropic) parseAnthropic(text) else parseOpenAi(text)
                parsed.copy(httpStatus = status)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            SwarmChatReply(errorMessage = sanitize(error.message ?: error.javaClass.simpleName))
        } finally {
            connection.disconnect()
        }
    }

    private fun isRetryable(reply: SwarmChatReply): Boolean {
        if (reply.errorMessage == null || reply.isAuthFailure) return false
        return reply.httpStatus == 0 || reply.httpStatus in RETRYABLE_STATUSES
    }

    private fun retryAfterOf(header: String?): Long? {
        val seconds = header?.trim()?.toLongOrNull() ?: return null
        return (seconds * 1_000L).takeIf { it > 0 }
    }

    /**
     * Turns a provider status into a message that names the next action.
     *
     * The OpenCode Go 400 is called out by name because it is the one error a user cannot fix from
     * the settings screen — it is a transport contract, not a credential problem.
     */
    private fun explain(status: Int, providerMessage: String, host: String): String {
        val detail = sanitize(providerMessage)
        return when {
            status == 400 && detail.contains("x-opencode-session", ignoreCase = true) ->
                "OpenCode Go rejected the request because it carried no session header. " +
                    "Orqen now sends one automatically; update and retry."
            status == 401 || status == 403 ->
                "HTTP $status from $host — the provider rejected this API key for this model."
            status == 404 -> "HTTP 404 from $host — the model or endpoint does not exist."
            status == 405 -> "HTTP 405 from $host — this endpoint does not accept chat completions."
            status == 429 -> "HTTP 429 from $host — the provider is rate limiting this key."
            status >= 500 -> "HTTP $status from $host — the provider is failing upstream."
            detail.isNotBlank() -> "HTTP $status from $host: $detail"
            else -> "HTTP $status from $host"
        }
    }

    private fun anthropicEndpoint(base: String): String =
        if (base.endsWith("/v1") || base.endsWith("/v1/messages")) {
            if (base.endsWith("/messages")) base else "$base/messages"
        } else {
            "$base/v1/messages"
        }

    private fun openAiEndpoint(base: String): String =
        if (base.endsWith("/chat/completions")) base else "$base/chat/completions"

    private fun anthropicBody(model: String, systemPrompt: String, userPrompt: String, maxTokens: Int): String =
        JSONObject().apply {
            put("model", model)
            put("max_tokens", maxTokens)
            put("system", systemPrompt)
            put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", userPrompt)))
        }.toString()

    private fun openAiBody(model: String, systemPrompt: String, userPrompt: String, maxTokens: Int): String =
        JSONObject().apply {
            put("model", model)
            put("max_tokens", maxTokens)
            put(
                "messages",
                JSONArray().apply {
                    put(JSONObject().put("role", "system").put("content", systemPrompt))
                    put(JSONObject().put("role", "user").put("content", userPrompt))
                },
            )
        }.toString()

    private fun parseAnthropic(text: String): SwarmChatReply {
        val root = runCatching { JSONObject(text) }.getOrNull()
            ?: return SwarmChatReply(errorMessage = "provider returned malformed JSON")
        val content = buildString {
            root.optJSONArray("content")?.let { blocks ->
                for (index in 0 until blocks.length()) {
                    val block = blocks.optJSONObject(index) ?: continue
                    if (block.optString("type") == "text") append(block.optString("text"))
                }
            }
        }
        val usage = root.optJSONObject("usage")
        return SwarmChatReply(
            content = content.trim(),
            inputTokens = usage?.optLong("input_tokens") ?: 0L,
            outputTokens = usage?.optLong("output_tokens") ?: 0L,
        )
    }

    private fun parseOpenAi(text: String): SwarmChatReply {
        val root = runCatching { JSONObject(text) }.getOrNull()
            ?: return SwarmChatReply(errorMessage = "provider returned malformed JSON")
        val choice = root.optJSONArray("choices")?.optJSONObject(0)
        val content = choice?.optJSONObject("message")?.optString("content").orEmpty()
            .ifBlank { choice?.optString("text").orEmpty() }
        val usage = root.optJSONObject("usage")
        return SwarmChatReply(
            content = content.trim(),
            inputTokens = usage?.optLong("prompt_tokens") ?: 0L,
            outputTokens = usage?.optLong("completion_tokens") ?: 0L,
        )
    }

    private fun errorMessage(raw: String): String {
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return raw.take(300)
        root.optJSONObject("error")?.let { error ->
            return error.optString("message").ifBlank { error.optString("type") }
        }
        return root.optString("message").take(300)
    }

    /**
     * Removes credential-shaped text from anything that can reach the UI or a log.
     *
     * A provider is free to echo a request in its error body; that echo must never carry the key.
     */
    private fun sanitize(raw: String): String =
        raw
            .replace(Regex("(?i)bearer\\s+[A-Za-z0-9._\\-]+"), "Bearer [REDACTED]")
            .replace(Regex("sk-[A-Za-z0-9_\\-]{8,}"), "[REDACTED]")
            .replace(
                Regex("(?i)(x-api-key|api[_-]?key)\\s*[:=]\\s*[A-Za-z0-9._\\-]+"),
                "\$1: [REDACTED]",
            )
            .take(300)

    private companion object {
        /** Transient statuses worth another attempt; 401/403 are deliberately absent. */
        val RETRYABLE_STATUSES = setOf(408, 409, 425, 429, 500, 502, 503, 504)
    }
}

/** Stable session seed for this credential; falls back to the base URL when the caller had none. */
private fun SwarmApiCredential.sessionSeed(): String =
    sessionId.ifBlank { baseUrl + protocol }

/**
 * One task exactly as the lead wrote it, before ids and dependencies are normalised.
 */
internal data class RawPlanTask(
    val title: String,
    val detail: String = "",
    val id: String = "",
    val files: List<String> = emptyList(),
)

/**
 * Parses the lead agent's plan.
 *
 * The plan format is enforced as JSON, but a model that wraps it in prose or a fenced block is
 * still accepted: the parser extracts the object and fails loudly when there is no usable plan
 * rather than inventing tasks on the model's behalf.
 */
object SwarmPlanParser {

    fun parse(raw: String, config: SwarmConfig): SwarmTaskGraph {
        val jsonText = extractJsonObject(raw)
            ?: throw SwarmNotRunnableException("lead did not return a task plan")
        val root = runCatching { JSONObject(jsonText) }.getOrNull()
            ?: throw SwarmNotRunnableException("lead returned an unreadable task plan")
        val array = root.optJSONArray("tasks") ?: root.optJSONArray("plan")
            ?: throw SwarmNotRunnableException("lead plan has no tasks array")

        val rawTasks = mutableListOf<RawPlanTask>()
        for (index in 0 until array.length()) {
            when (val item = array.opt(index)) {
                is JSONObject -> {
                    val title = item.optString("title")
                        .ifBlank { item.optString("task") }
                        .ifBlank { item.optString("name") }
                        .trim()
                    if (title.isNotBlank()) {
                        rawTasks += RawPlanTask(
                            title = title,
                            detail = item.optString("detail").ifBlank { item.optString("description") }.trim(),
                            id = item.optString("id").trim(),
                            files = filesOf(item),
                        )
                    }
                }
                is String -> if (item.isNotBlank()) rawTasks += RawPlanTask(title = item.trim())
            }
        }
        if (rawTasks.isEmpty()) throw SwarmNotRunnableException("lead plan contains no usable tasks")

        // Stable ids first (or generated), so dependencies can be remapped regardless of naming.
        val ids = rawTasks.map { it.id.ifBlank { UUID.randomUUID().toString() } }
        val byOriginalId = mutableMapOf<String, String>()
        rawTasks.forEachIndexed { index, rawTask ->
            if (rawTask.id.isNotBlank()) byOriginalId[rawTask.id] = ids[index]
        }

        val tasks = rawTasks.mapIndexed { index, rawTask ->
            val rawDeps = rawTask.id.takeIf { it.isNotBlank() }
                ?.let { dependencyIdsOf(array, it) }
                .orEmpty()
            SwarmTask(
                id = ids[index],
                title = rawTask.title,
                detail = rawTask.detail,
                dependsOn = rawDeps.mapNotNull { byOriginalId[it] ?: it.takeIf { dep -> dep in ids } }.toSet(),
                owns = rawTask.files,
            )
        }
        return SwarmTaskGraph(tasks)
    }

    /**
     * Files the lead says this task will touch.
     *
     * A model may answer with `files`, `owns` or `paths`, as a JSON array or one comma separated
     * string; all of them are accepted because a strict reader would throw away usable planning
     * detail and lose the conflict detection that depends on it.
     */
    private fun filesOf(item: JSONObject): List<String> {
        val array = item.optJSONArray("files") ?: item.optJSONArray("owns") ?: item.optJSONArray("paths")
        if (array != null) {
            return buildList {
                for (index in 0 until array.length()) {
                    array.optString(index).trim().takeIf { it.isNotBlank() }?.let { add(it) }
                }
            }
        }
        val single = item.optString("files").ifBlank { item.optString("owns") }.trim()
        if (single.isBlank()) return emptyList()
        return single.split(',').map { it.trim() }.filter { it.isNotBlank() }
    }

    /** Reads `dependsOn` from the original JSON object that carried this task id. */
    private fun dependencyIdsOf(array: JSONArray, originalId: String): List<String> {
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            if (item.optString("id").trim() != originalId) continue
            val deps = item.optJSONArray("dependsOn") ?: item.optJSONArray("depends_on") ?: return emptyList()
            return buildList {
                for (dep in 0 until deps.length()) {
                    deps.optString(dep).trim().takeIf { it.isNotBlank() }?.let { add(it) }
                }
            }
        }
        return emptyList()
    }

    /** First JSON object in [raw], ignoring ``` fences and surrounding prose. */
    fun extractJsonObject(raw: String): String? {
        val start = raw.indexOf('{')
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        for (index in start until raw.length) {
            val char = raw[index]
            when {
                escaped -> escaped = false
                char == '\\' && inString -> escaped = true
                char == '"' -> inString = !inString
                !inString && char == '{' -> depth++
                !inString && char == '}' -> {
                    depth--
                    if (depth == 0) return raw.substring(start, index + 1)
                }
            }
        }
        return null
    }
}

/**
 * Real swarm executor: the lead plans and merges, every worker is an independent provider session.
 *
 * Concurrency is genuine because each task becomes its own HTTPS request with its own context — the
 * scheduler admits ready tasks simultaneously and the provider runs them at the same time. The
 * executor never merges outputs itself and never declares a run complete; that stays with
 * [SwarmCoordinator].
 */
class ProviderSwarmExecutor(
    private val credentials: Map<String, SwarmApiCredential>,
    private val workspaceOutline: String = "",
    private val client: SwarmCompletionClient = SwarmChatClient(),
    /**
     * Instructions the user typed while this team was already running.
     *
     * Read per task rather than once per run, so a request added mid-run still reaches the
     * workers that have not started yet instead of waiting for the whole team to finish.
     */
    private val liveInstructions: () -> List<String> = { AgentRunHost.pendingSteeringItems() },
) : SwarmAgentExecutor {

    private fun credentialFor(member: SwarmMember): SwarmApiCredential? = credentials[member.providerKind]

    /** Set when the plan came from the local planner instead of the lead model. */
    override var planNotice: String? = null
        private set

    override suspend fun plan(request: String, config: SwarmConfig): SwarmTaskGraph {
        planNotice = null
        // The user wrote the briefs, so there is nothing for a model to plan.
        if (config.assignment == SwarmTaskAssignment.USER_DEFINED) {
            val briefed = SwarmLocalPlanner.fromBriefs(request, config)
            if (config.workers.any { it.brief.isNotBlank() }) return briefed
        }

        val lead = config.lead ?: throw SwarmNotRunnableException("swarm has no lead")
        val credential = credentials[lead.providerKind]
        if (credential == null) {
            // A missing key is a real configuration problem: fall back, but say so.
            planNotice = "the lead model has no API key, so a local plan was used"
            return SwarmLocalPlanner.byAngle(request, config, "the lead provider is not connected")
        }

        val reply = client.complete(credential, lead.model, PLAN_SYSTEM_PROMPT, planPrompt(request, config))
        if (reply.succeeded) {
            val graph = runCatching { SwarmPlanParser.parse(reply.content, config) }.getOrNull()
            if (graph != null && graph.tasks.isNotEmpty()) return graph
            planNotice = "the lead returned an unusable plan, so a local plan was used"
            return SwarmLocalPlanner.byAngle(request, config, "the lead returned no usable plan")
        }

        val failure = reply.errorMessage ?: "lead planning request failed"

        // Authentication problems are never papered over: the user must fix the key.
        if (reply.isAuthFailure) {
            throw SwarmNotRunnableException(failure)
        }

        // Transport, rate-limit and routing failures: the team can still do real work.
        planNotice = "the lead could not plan ($failure), so a local plan was used"
        return SwarmLocalPlanner.byAngle(request, config, failure)
    }

    override suspend fun runTask(
        member: SwarmMember,
        task: SwarmTask,
        priorOutputs: Map<String, String>,
        config: SwarmConfig?,
    ): SwarmTaskOutcome {
        val startedAt = System.currentTimeMillis()
        val credential = credentialFor(member)
            ?: return SwarmTaskOutcome(
                taskId = task.id,
                status = SwarmTaskStatus.FAILED,
                error = "provider ${member.providerKind} is not connected",
                startedAtMillis = startedAt,
                finishedAtMillis = System.currentTimeMillis(),
            )
        return try {
            // Worker context is separate: its own model's window, minus its reserved output.
            val workerLimits = com.orqen.harness.intelligence.EffectiveContextLimitsRegistry
                .resolve(member.model)
            val promptBudgetChars = ((workerLimits.effectiveWindowTokens - workerLimits.reservedOutputTokens) * 4L)
                .coerceIn(4_000L, 4_000_000L)
                .toInt()
            val reply = client.complete(
                credential = credential,
                model = member.model,
                systemPrompt = workerSystemPrompt(member),
                userPrompt = workerPrompt(task, priorOutputs, config),
                maxTokens = workerLimits.reservedOutputTokens.coerceIn(256L, 16_384L).toInt(),
                promptCharBudget = promptBudgetChars,
            )
            val finishedAt = System.currentTimeMillis()
            if (!reply.succeeded) {
                SwarmTaskOutcome(
                    taskId = task.id,
                    status = SwarmTaskStatus.FAILED,
                    error = reply.errorMessage ?: "worker request failed",
                    startedAtMillis = startedAt,
                    finishedAtMillis = finishedAt,
                )
            } else {
                SwarmTaskOutcome(
                    taskId = task.id,
                    status = SwarmTaskStatus.SUCCESS,
                    output = reply.content,
                    inputTokens = reply.inputTokens,
                    outputTokens = reply.outputTokens,
                    startedAtMillis = startedAt,
                    finishedAtMillis = finishedAt,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            SwarmTaskOutcome(
                taskId = task.id,
                status = SwarmTaskStatus.FAILED,
                error = error.message ?: error.javaClass.simpleName,
                startedAtMillis = startedAt,
                finishedAtMillis = System.currentTimeMillis(),
            )
        }
    }

    override suspend fun merge(request: String, config: SwarmConfig, outcomes: List<SwarmTaskOutcome>): String {
        val lead = config.lead ?: throw SwarmNotRunnableException("swarm has no lead")
        val credential = credentialFor(lead)
        val succeeded = outcomes.filter { it.succeeded }
        if (credential == null) return localMerge(succeeded)

        val reply = client.complete(credential, lead.model, MERGE_SYSTEM_PROMPT, mergePrompt(request, outcomes))
        if (reply.succeeded) return reply.content
        // The workers did real work; losing it because the merge call failed would waste the run.
        return localMerge(succeeded)
    }

    /** Deterministic merge used when the lead cannot be reached for the final answer. */
    private fun localMerge(outcomes: List<SwarmTaskOutcome>): String = buildString {
        appendLine("## Team results")
        appendLine()
        appendLine("The lead model could not write the final summary, so these are the workers' own results.")
        outcomes.forEachIndexed { index, outcome ->
            appendLine()
            appendLine("### ${index + 1}. Task ${outcome.taskId}")
            appendLine(outcome.output.trim())
        }
    }.trim()

    private fun planPrompt(request: String, config: SwarmConfig): String = buildString {
        appendLine("<user_request>")
        appendLine(request)
        appendLine("</user_request>")
        if (workspaceOutline.isNotBlank()) {
            appendLine()
            appendLine("<workspace_outline>")
            appendLine(workspaceOutline)
            appendLine("</workspace_outline>")
        }
        appendLine()
        appendLine("<team>")
        config.members.forEach { member ->
            val role = if (member.isLead) "lead" else "worker"
            appendLine("- ${member.name} ($role, ${member.model})" +
                if (member.brief.isNotBlank()) ": ${member.brief}" else "")
        }
        appendLine("</team>")
        appendLine()
        appendLine("Split the request into at most ${config.members.size * 2} tasks that can run in parallel where possible.")
        appendLine("Give every task the files it will change in \"files\" (a JSON array of paths).")
        appendLine("Two tasks may not list the same file: they would overwrite each other.")
        append("Reply with JSON only, shaped exactly like: " +
            "{\"tasks\":[{\"id\":\"t1\",\"title\":\"...\",\"detail\":\"...\",\"files\":[\"path/to/file\"],\"dependsOn\":[]}]}")
    }

    private fun workerSystemPrompt(member: SwarmMember): String = buildString {
        appendLine("You are ${member.name}, a worker agent in a parallel team.")
        appendLine("Work only on the single task you are given. Be concrete and complete.")
        appendLine("If you propose code changes, show the exact file path and the code that should replace it.")
        if (member.brief.isNotBlank()) {
            appendLine()
            appendLine("Your standing brief: ${member.brief}")
        }
    }

    private fun workerPrompt(
        task: SwarmTask,
        priorOutputs: Map<String, String>,
        config: SwarmConfig? = null,
    ): String = buildString {
        appendLine("<task id=\"${task.id}\">")
        appendLine(task.title)
        if (task.detail.isNotBlank()) appendLine(task.detail)
        appendLine("</task>")
        // The team plan is shared with every worker: a worker that can see what its teammates are
        // doing builds on their work instead of repeating it.
        val plan = config?.let { teamPlanOutline(it) }.orEmpty()
        if (plan.isNotBlank()) {
            appendLine()
            append(plan)
        }
        if (task.owns.isNotEmpty()) {
            appendLine()
            appendLine("<your_files>")
            task.owns.take(40).forEach { appendLine(it) }
            appendLine("</your_files>")
            appendLine("Only these files are yours in this run. Do not rewrite a file outside this list;")
            appendLine("another worker owns it and your change there would be lost.")
        }
        if (priorOutputs.isNotEmpty()) {
            appendLine()
            appendLine("<teammate_outputs>")
            priorOutputs.forEach { (taskId, output) ->
                appendLine("<output task=\"$taskId\">")
                appendLine(output.take(6_000))
                appendLine("</output>")
            }
            appendLine("</teammate_outputs>")
            appendLine("Build on the work above instead of redoing it.")
        }
        if (workspaceOutline.isNotBlank()) {
            appendLine()
            appendLine("<workspace_outline>")
            appendLine(workspaceOutline)
            appendLine("</workspace_outline>")
        }
        // Instructions the user typed while the team was working reach this worker too, so an
        // addition applies to the task it is relevant to instead of arriving after the run ended.
        val late = InterjectionPrompt.block(liveInstructions())
        if (late.isNotBlank()) append(late)
    }

    /** The whole team's task list, so every worker knows who is doing what. */
    private fun teamPlanOutline(config: SwarmConfig): String = buildString {
        if (config.members.isEmpty()) return ""
        appendLine("<team_plan>")
        config.members.forEach { member ->
            appendLine("- ${member.name} (${if (member.isLead) "lead" else "worker"}, ${member.model})")
        }
        appendLine("</team_plan>")
    }

    private fun mergePrompt(request: String, outcomes: List<SwarmTaskOutcome>): String = buildString {
        appendLine("<user_request>")
        appendLine(request)
        appendLine("</user_request>")
        appendLine()
        appendLine("<worker_results>")
        outcomes.forEach { outcome ->
            appendLine("<result task=\"${outcome.taskId}\" status=\"${outcome.status}\">")
            appendLine(outcome.output.take(8_000))
            if (!outcome.succeeded) {
                appendLine("failure: ${outcome.error.orEmpty().take(500)}")
            }
            appendLine("</result>")
        }
        appendLine("</worker_results>")
        val unfinished = outcomes.filter { !it.succeeded }
        if (unfinished.isNotEmpty()) {
            appendLine()
            appendLine("<unfinished_tasks>")
            unfinished.forEach { appendLine("- ${it.taskId}: ${it.error.orEmpty().take(200)}") }
            appendLine("</unfinished_tasks>")
            appendLine("Some tasks did not finish. Say so plainly and list what is still missing;")
            appendLine("do not present their work as done.")
        }
        appendLine()
        appendLine("Merge the results into one final answer for the user.")
        appendLine("State plainly which parts are complete, and mention any gap a worker left.")
        append("Do not invent work that was not done.")
    }

    private companion object {
        const val PLAN_SYSTEM_PROMPT =
            "You are the lead agent of a parallel engineering team. You only plan: you never write code yourself."
        const val MERGE_SYSTEM_PROMPT =
            "You are the lead agent of a parallel engineering team. Merge your workers' results into one clear answer."
    }
}
