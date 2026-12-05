package com.orqen.harness.runtime

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class SkillInstallManagerTest {

    @Test
    fun deduplicatesActiveInstallAndTransitionsThroughStagesToCompleted() = runBlocking {
        val storage = InMemorySkillInstallStorage()
        val completedNotifications = AtomicInteger(0)
        val gate = CompletableDeferred<Unit>()
        val seenStates = mutableListOf<SkillInstallState>()

        val manager = SkillInstallManager(
            executor = object : SkillInstallExecutor {
                override suspend fun execute(
                    request: SkillInstallRequest,
                    onStage: (SkillInstallState, Float, String) -> Unit,
                ): String {
                    onStage(SkillInstallState.DOWNLOADING, 0.25f, "Downloading")
                    seenStates.add(SkillInstallState.DOWNLOADING)
                    gate.await()
                    onStage(SkillInstallState.EXTRACTING, 0.5f, "Extracting")
                    seenStates.add(SkillInstallState.EXTRACTING)
                    onStage(SkillInstallState.INSTALLING, 0.75f, "Installing")
                    seenStates.add(SkillInstallState.INSTALLING)
                    onStage(SkillInstallState.VERIFYING, 0.95f, "Verifying")
                    seenStates.add(SkillInstallState.VERIFYING)
                    return "demo-skill"
                }
            },
            storage = storage,
            notifier = object : SkillInstallNotifier {
                override fun notifyCompleted(job: SkillInstallJob) {
                    completedNotifications.incrementAndGet()
                }
                override fun notifyFailed(job: SkillInstallJob) = Unit
            },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )

        val request = SkillInstallRequest.GitHub(
            url = "https://github.com/example/demo-skill",
            preferredName = "demo-skill",
            displayName = "Demo Skill",
        )
        val first = manager.enqueue(request)
        val duplicate = manager.enqueue(request)
        assertEquals(first.id, duplicate.id)
        assertEquals(1, manager.jobs.value.size)

        gate.complete(Unit)
        repeat(50) {
            if (manager.jobs.value.first().state == SkillInstallState.COMPLETED) return@repeat
            delay(20)
        }

        val finalJob = manager.jobs.value.first()
        assertEquals(SkillInstallState.COMPLETED, finalJob.state)
        assertEquals("demo-skill", finalJob.installedSkillName)
        assertEquals(1, manager.installedRefreshVersion.value)
        assertEquals(1, completedNotifications.get())
        assertTrue(seenStates.containsAll(listOf(
            SkillInstallState.DOWNLOADING,
            SkillInstallState.EXTRACTING,
            SkillInstallState.INSTALLING,
            SkillInstallState.VERIFYING,
        )))
        assertEquals(1, storage.load().size)
    }

    @Test
    fun failedJobCanBeRetriedSuccessfully() = runBlocking {
        val attempts = AtomicInteger(0)
        val manager = SkillInstallManager(
            executor = object : SkillInstallExecutor {
                override suspend fun execute(
                    request: SkillInstallRequest,
                    onStage: (SkillInstallState, Float, String) -> Unit,
                ): String {
                    if (attempts.incrementAndGet() == 1) {
                        error("Network dropped")
                    }
                    onStage(SkillInstallState.INSTALLING, 0.7f, "Installing")
                    return "retry-skill"
                }
            },
            storage = InMemorySkillInstallStorage(),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )

        val job = manager.enqueue(
            SkillInstallRequest.GitHub(
                url = "https://github.com/example/retry-skill",
                displayName = "Retry Skill",
            ),
        )
        repeat(50) {
            if (manager.jobs.value.first().state == SkillInstallState.FAILED) return@repeat
            delay(20)
        }
        assertEquals(SkillInstallState.FAILED, manager.jobs.value.first().state)
        assertTrue(manager.jobs.value.first().error.orEmpty().contains("Network dropped"))

        manager.retry(job.id)
        repeat(50) {
            if (manager.jobs.value.first().state == SkillInstallState.COMPLETED) return@repeat
            delay(20)
        }
        assertEquals(SkillInstallState.COMPLETED, manager.jobs.value.first().state)
        assertEquals("retry-skill", manager.jobs.value.first().installedSkillName)
    }

    @Test
    fun cancelMarksRunningJobAsCancelled() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val manager = SkillInstallManager(
            executor = object : SkillInstallExecutor {
                override suspend fun execute(
                    request: SkillInstallRequest,
                    onStage: (SkillInstallState, Float, String) -> Unit,
                ): String {
                    onStage(SkillInstallState.DOWNLOADING, 0.2f, "Downloading")
                    started.complete(Unit)
                    delay(10_000)
                    return "never"
                }
            },
            storage = InMemorySkillInstallStorage(),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )

        val job = manager.enqueue(
            SkillInstallRequest.GitHub(
                url = "https://github.com/example/slow-skill",
                displayName = "Slow Skill",
            ),
        )
        started.await()
        manager.cancel(job.id)
        assertEquals(SkillInstallState.CANCELLED, manager.jobs.value.first().state)
    }
}
