package com.orqen.harness.runtime

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import com.orqen.harness.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class SkillInstallState(val storageId: String) {
    QUEUED("queued"),
    DOWNLOADING("downloading"),
    EXTRACTING("extracting"),
    INSTALLING("installing"),
    VERIFYING("verifying"),
    COMPLETED("completed"),
    FAILED("failed"),
    CANCELLED("cancelled"),
    ;

    val isActive: Boolean
        get() = this == QUEUED || this == DOWNLOADING || this == EXTRACTING || this == INSTALLING || this == VERIFYING

    val isTerminal: Boolean
        get() = this == COMPLETED || this == FAILED || this == CANCELLED

    companion object {
        fun fromStorage(value: String?): SkillInstallState =
            entries.firstOrNull { it.storageId == value?.trim()?.lowercase(Locale.ROOT) } ?: FAILED
    }
}

sealed interface SkillInstallRequest {
    val dedupKey: String
    val displayName: String
    val sourceLabel: String
    val projectId: String?

    data class GitHub(
        val url: String,
        val preferredName: String? = null,
        override val displayName: String,
        override val projectId: String? = null,
    ) : SkillInstallRequest {
        override val dedupKey: String
            get() = "github:${url.trim().lowercase(Locale.ROOT)}:${preferredName.orEmpty().trim().lowercase(Locale.ROOT)}"
        override val sourceLabel: String get() = url.trim()
    }

    data class Rea(
        val url: String,
        override val displayName: String,
        override val projectId: String? = null,
    ) : SkillInstallRequest {
        override val dedupKey: String get() = "rea:${REA_SKILL}"
        override val sourceLabel: String get() = url.trim()
    }
}

data class SkillInstallJob(
    val id: String,
    val dedupKey: String,
    val displayName: String,
    val sourceLabel: String,
    val projectId: String?,
    val state: SkillInstallState,
    val progress: Float = 0f,
    val statusMessage: String = "",
    val error: String? = null,
    val installedSkillName: String? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = createdAtMs,
)

interface SkillInstallStorage {
    fun load(): List<SkillInstallJob>
    fun save(jobs: List<SkillInstallJob>)
}

interface SkillInstallNotifier {
    fun notifyCompleted(job: SkillInstallJob)
    fun notifyFailed(job: SkillInstallJob)
}

interface SkillInstallExecutor {
    suspend fun execute(
        request: SkillInstallRequest,
        onStage: (state: SkillInstallState, progress: Float, detail: String) -> Unit,
    ): String
}

class InMemorySkillInstallStorage : SkillInstallStorage {
    private var snapshot: List<SkillInstallJob> = emptyList()
    override fun load(): List<SkillInstallJob> = snapshot
    override fun save(jobs: List<SkillInstallJob>) {
        snapshot = jobs
    }
}

private class SharedPrefsSkillInstallStorage(context: Context) : SkillInstallStorage {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(): List<SkillInstallJob> {
        val raw = prefs.getString(KEY_JOBS, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { idx ->
                val obj = array.optJSONObject(idx) ?: return@mapNotNull null
                val rawState = SkillInstallState.fromStorage(obj.optString("state"))
                // Any job left active from a prior killed process cannot still be running; mark FAILED for retry.
                val recoveredState = if (rawState.isActive) SkillInstallState.FAILED else rawState
                val recoveredError = if (rawState.isActive) {
                    "Installation was interrupted before completing. Tap Retry."
                } else {
                    obj.optString("error").takeIf { it.isNotBlank() }
                }
                SkillInstallJob(
                    id = obj.optString("id"),
                    dedupKey = obj.optString("dedupKey"),
                    displayName = obj.optString("displayName"),
                    sourceLabel = obj.optString("sourceLabel"),
                    projectId = obj.optString("projectId").takeIf { it.isNotBlank() },
                    state = recoveredState,
                    progress = if (recoveredState == SkillInstallState.COMPLETED) 1f else obj.optDouble("progress", 0.0).toFloat(),
                    statusMessage = obj.optString("statusMessage"),
                    error = recoveredError,
                    installedSkillName = obj.optString("installedSkillName").takeIf { it.isNotBlank() },
                    createdAtMs = obj.optLong("createdAtMs", 0L),
                    updatedAtMs = obj.optLong("updatedAtMs", 0L),
                )
            }
        }.getOrDefault(emptyList())
    }

    override fun save(jobs: List<SkillInstallJob>) {
        val trimmed = jobs.takeLast(25)
        val array = JSONArray()
        for (job in trimmed) {
            array.put(
                JSONObject().apply {
                    put("id", job.id)
                    put("dedupKey", job.dedupKey)
                    put("displayName", job.displayName)
                    put("sourceLabel", job.sourceLabel)
                    job.projectId?.let { put("projectId", it) }
                    put("state", job.state.storageId)
                    put("progress", job.progress.toDouble())
                    put("statusMessage", job.statusMessage)
                    job.error?.let { put("error", it) }
                    job.installedSkillName?.let { put("installedSkillName", it) }
                    put("createdAtMs", job.createdAtMs)
                    put("updatedAtMs", job.updatedAtMs)
                },
            )
        }
        prefs.edit().putString(KEY_JOBS, array.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "orqen_skill_installs"
        private const val KEY_JOBS = "jobs_v1"
    }
}

private class AndroidSkillInstallNotifier(private val context: Context) : SkillInstallNotifier {
    private val appContext = context.applicationContext

    override fun notifyCompleted(job: SkillInstallJob) {
        postNotification(
            id = job.id.hashCode(),
            title = appContext.getString(R.string.skills_bg_notif_done_title),
            text = appContext.getString(R.string.skills_bg_notif_done_body, job.installedSkillName ?: job.displayName),
        )
    }

    override fun notifyFailed(job: SkillInstallJob) {
        postNotification(
            id = job.id.hashCode(),
            title = appContext.getString(R.string.skills_bg_notif_failed_title),
            text = "${job.displayName}: ${job.error.orEmpty().ifBlank { appContext.getString(R.string.skills_failed) }}",
        )
    }

    private fun postNotification(id: Int, title: String, text: String) {
        runCatching {
            val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Skill Installations",
                    NotificationManager.IMPORTANCE_DEFAULT,
                )
                manager.createNotificationChannel(channel)
            }
            val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .build()
            manager.notify(id, notification)
        }
    }

    companion object {
        private const val CHANNEL_ID = "orqen_skill_installs"
    }
}

private class DefaultSkillInstallExecutor(private val context: Context) : SkillInstallExecutor {
    override suspend fun execute(
        request: SkillInstallRequest,
        onStage: (state: SkillInstallState, progress: Float, detail: String) -> Unit,
    ): String {
        val library = SkillLibrary(context.applicationContext)
        return when (request) {
            is SkillInstallRequest.Rea -> {
                onStage(SkillInstallState.DOWNLOADING, 0.2f, "Preparing REA skill...")
                val rea = OnDeviceRea(context.applicationContext)
                val directory = rea.prepareSkill()
                val expectedName = readSkill(directory).first
                onStage(SkillInstallState.INSTALLING, 0.65f, "Installing REA skill...")
                library.install(directory, request.url, request.projectId)
                onStage(SkillInstallState.VERIFYING, 0.9f, "Verifying installation...")
                check(library.installed().any { it.name == expectedName }) {
                    "Installed skill verification failed."
                }
                expectedName
            }
            is SkillInstallRequest.GitHub -> {
                onStage(SkillInstallState.DOWNLOADING, 0.25f, "Downloading from GitHub...")
                val staged = library.stageGitHub(request.url, request.preferredName)
                staged.use { source ->
                    onStage(SkillInstallState.EXTRACTING, 0.55f, "Extracting skill package...")
                    val chosen = if (source.choices.size == 1) {
                        source.choices.single()
                    } else if (!request.preferredName.isNullOrBlank()) {
                        source.choices.firstOrNull { dir ->
                            runCatching { readSkill(dir).first.equals(request.preferredName, ignoreCase = true) }
                                .getOrDefault(false)
                        } ?: source.choices.first()
                    } else {
                        source.choices.first()
                    }
                    val expectedName = readSkill(chosen).first
                    onStage(SkillInstallState.INSTALLING, 0.78f, "Installing skill...")
                    library.install(chosen, source.source, request.projectId)
                    onStage(SkillInstallState.VERIFYING, 0.92f, "Verifying installed skill...")
                    check(library.installed().any { it.name == expectedName }) {
                        "Installed skill verification failed."
                    }
                    expectedName
                }
            }
        }
    }
}

/**
 * Process-scoped background skill installation manager.
 *
 * Completely decoupled from Compose / Screen lifecycles: navigating away from
 * SkillsScreen, switching chats, or closing dialogs will NOT cancel active
 * installations. Maintains a persistent queue, deduplicates active installs,
 * cleans up temp staging files on failure/cancel, notifies on completion,
 * and increments [installedRefreshVersion] so UI and AI pick up new skills immediately.
 */
class SkillInstallManager(
    private val executor: SkillInstallExecutor,
    private val storage: SkillInstallStorage,
    private val notifier: SkillInstallNotifier? = null,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val lock = Any()
    private val requestsByJobId = ConcurrentHashMap<String, SkillInstallRequest>()
    private val runningCoroutines = ConcurrentHashMap<String, Job>()
    private val queue = ArrayDeque<String>()
    private var workerJob: Job? = null

    private val _jobs = MutableStateFlow(storage.load())
    val jobs: StateFlow<List<SkillInstallJob>> = _jobs.asStateFlow()

    private val _installedRefreshVersion = MutableStateFlow(0)
    val installedRefreshVersion: StateFlow<Int> = _installedRefreshVersion.asStateFlow()

    fun enqueue(request: SkillInstallRequest): SkillInstallJob {
        synchronized(lock) {
            val existingActive = _jobs.value.firstOrNull {
                it.dedupKey == request.dedupKey && it.state.isActive
            }
            if (existingActive != null) return existingActive

            val now = System.currentTimeMillis()
            val job = SkillInstallJob(
                id = UUID.randomUUID().toString(),
                dedupKey = request.dedupKey,
                displayName = request.displayName,
                sourceLabel = request.sourceLabel,
                projectId = request.projectId,
                state = SkillInstallState.QUEUED,
                progress = 0.05f,
                statusMessage = "Queued",
                createdAtMs = now,
                updatedAtMs = now,
            )
            requestsByJobId[job.id] = request
            updateJobsLocked { it + job }
            queue.addLast(job.id)
            ensureWorkerRunningLocked()
            return job
        }
    }

    fun cancel(jobId: String) {
        synchronized(lock) {
            queue.remove(jobId)
            runningCoroutines.remove(jobId)?.cancel()
            updateJobLocked(jobId) { current ->
                if (current.state.isTerminal) current
                else current.copy(
                    state = SkillInstallState.CANCELLED,
                    statusMessage = "Cancelled",
                    error = null,
                    updatedAtMs = System.currentTimeMillis(),
                )
            }
        }
    }

    fun retry(jobId: String): SkillInstallJob? {
        synchronized(lock) {
            val existing = _jobs.value.firstOrNull { it.id == jobId } ?: return null
            if (existing.state.isActive) return existing
            val request = requestsByJobId[jobId] ?: reconstructRequest(existing) ?: return null
            requestsByJobId[jobId] = request
            val restarted = existing.copy(
                state = SkillInstallState.QUEUED,
                progress = 0.05f,
                statusMessage = "Queued",
                error = null,
                updatedAtMs = System.currentTimeMillis(),
            )
            updateJobLocked(jobId) { restarted }
            if (!queue.contains(jobId)) queue.addLast(jobId)
            ensureWorkerRunningLocked()
            return restarted
        }
    }

    fun dismiss(jobId: String) {
        synchronized(lock) {
            val current = _jobs.value.firstOrNull { it.id == jobId } ?: return
            if (current.state.isActive) return
            requestsByJobId.remove(jobId)
            updateJobsLocked { list -> list.filterNot { it.id == jobId } }
        }
    }

    private fun reconstructRequest(job: SkillInstallJob): SkillInstallRequest? {
        return when {
            job.dedupKey.startsWith("rea:") -> SkillInstallRequest.Rea(
                url = job.sourceLabel,
                displayName = job.displayName,
                projectId = job.projectId,
            )
            job.dedupKey.startsWith("github:") && job.sourceLabel.isNotBlank() -> {
                val preferred = job.dedupKey.substringAfterLast(':').takeIf { it.isNotBlank() }
                SkillInstallRequest.GitHub(
                    url = job.sourceLabel,
                    preferredName = preferred,
                    displayName = job.displayName,
                    projectId = job.projectId,
                )
            }
            else -> null
        }
    }

    private fun ensureWorkerRunningLocked() {
        if (workerJob?.isActive == true) return
        workerJob = scope.launch {
            processQueue()
        }
    }

    private suspend fun processQueue() {
        while (true) {
            val nextId = synchronized(lock) {
                if (queue.isEmpty()) {
                    workerJob = null
                    return
                }
                queue.removeFirst()
            }
            val request = requestsByJobId[nextId] ?: continue
            val current = _jobs.value.firstOrNull { it.id == nextId }
            if (current == null || current.state == SkillInstallState.CANCELLED) continue

            val taskJob = scope.launch {
                try {
                    val installedName = executor.execute(request) { stage, progress, detail ->
                        synchronized(lock) {
                            updateJobLocked(nextId) { job ->
                                if (job.state == SkillInstallState.CANCELLED) job
                                else job.copy(
                                    state = stage,
                                    progress = progress.coerceIn(0f, 0.99f),
                                    statusMessage = detail,
                                    updatedAtMs = System.currentTimeMillis(),
                                )
                            }
                        }
                    }
                    val completedJob = synchronized(lock) {
                        var updated: SkillInstallJob? = null
                        updateJobLocked(nextId) { job ->
                            if (job.state == SkillInstallState.CANCELLED) job
                            else job.copy(
                                state = SkillInstallState.COMPLETED,
                                progress = 1f,
                                statusMessage = "Installed",
                                error = null,
                                installedSkillName = installedName,
                                updatedAtMs = System.currentTimeMillis(),
                            ).also { updated = it }
                        }
                        updated
                    }
                    if (completedJob != null) {
                        _installedRefreshVersion.value = _installedRefreshVersion.value + 1
                        notifier?.notifyCompleted(completedJob)
                    }
                } catch (cancelled: CancellationException) {
                    synchronized(lock) {
                        updateJobLocked(nextId) { job ->
                            if (job.state.isTerminal) job
                            else job.copy(
                                state = SkillInstallState.CANCELLED,
                                statusMessage = "Cancelled",
                                updatedAtMs = System.currentTimeMillis(),
                            )
                        }
                    }
                } catch (err: Exception) {
                    val failedJob = synchronized(lock) {
                        var updated: SkillInstallJob? = null
                        updateJobLocked(nextId) { job ->
                            if (job.state == SkillInstallState.CANCELLED) job
                            else job.copy(
                                state = SkillInstallState.FAILED,
                                statusMessage = "Failed",
                                error = err.localizedMessage ?: err.message ?: "Skill installation failed.",
                                updatedAtMs = System.currentTimeMillis(),
                            ).also { updated = it }
                        }
                        updated
                    }
                    if (failedJob != null) {
                        notifier?.notifyFailed(failedJob)
                    }
                } finally {
                    runningCoroutines.remove(nextId)
                }
            }
            runningCoroutines[nextId] = taskJob
            taskJob.join()
        }
    }

    private fun updateJobLocked(jobId: String, transform: (SkillInstallJob) -> SkillInstallJob) {
        updateJobsLocked { list ->
            list.map { if (it.id == jobId) transform(it) else it }
        }
    }

    private fun updateJobsLocked(transform: (List<SkillInstallJob>) -> List<SkillInstallJob>) {
        val next = transform(_jobs.value)
        _jobs.value = next
        storage.save(next)
    }

    companion object {
        @Volatile
        private var instance: SkillInstallManager? = null

        fun getInstance(context: Context): SkillInstallManager {
            return instance ?: synchronized(this) {
                instance ?: SkillInstallManager(
                    executor = DefaultSkillInstallExecutor(context.applicationContext),
                    storage = SharedPrefsSkillInstallStorage(context.applicationContext),
                    notifier = AndroidSkillInstallNotifier(context.applicationContext),
                ).also { instance = it }
            }
        }
    }
}
