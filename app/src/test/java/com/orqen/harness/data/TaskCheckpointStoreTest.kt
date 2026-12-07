package com.orqen.harness.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Covers the persistence rules that make a restart safe: one record per task, durable across a
 * simulated process death, never leaking a credential, and never reviving finished or cancelled
 * work.
 */
class TaskCheckpointStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun store(directory: java.io.File): TaskCheckpointStore =
        TaskCheckpointStore(FileCheckpointStorage(directory))

    private fun checkpoint(
        id: String,
        projectId: String = "project-1",
        chatId: String? = "chat-1",
        phase: TaskPhase = TaskPhase.AI_RUNNING,
        at: Long = 1_000L,
    ) = TaskCheckpoint(
        taskId = id,
        projectId = projectId,
        chatId = chatId,
        providerId = "CLAUDE_CODE",
        model = "sonnet",
        originalPrompt = "fix the build",
        phase = phase,
        startedAtMillis = at,
        lastCheckpointAtMillis = at,
    )

    @Test
    fun `a checkpoint survives a new store instance over the same directory`() {
        val directory = folder.newFolder("checkpoints")
        store(directory).save(checkpoint("task-a").copy(partialAssistantResponse = "half written"))

        // A second instance is what the next process sees after it was reclaimed.
        val restored = store(directory).load("task-a")

        assertEquals("task-a", restored?.taskId)
        assertEquals("half written", restored?.partialAssistantResponse)
        assertEquals(TaskPhase.AI_RUNNING, restored?.phase)
    }

    @Test
    fun `checkpoints are keyed per task so a second task does not overwrite the first`() {
        val directory = folder.newFolder("checkpoints")
        val store = store(directory)
        store.save(checkpoint("task-a", phase = TaskPhase.AI_RUNNING))
        store.save(checkpoint("task-b", phase = TaskPhase.CI_RUNNING, at = 2_000L))

        assertEquals(TaskPhase.AI_RUNNING, store.load("task-a")?.phase)
        assertEquals(TaskPhase.CI_RUNNING, store.load("task-b")?.phase)
        assertEquals(2, store.loadAll().size)
    }

    @Test
    fun `the most recent unfinished task is the one offered for resume`() {
        val directory = folder.newFolder("checkpoints")
        val store = store(directory)
        store.save(checkpoint("old", at = 1_000L))
        store.save(checkpoint("new", at = 5_000L))

        assertEquals("new", store.activeForProject("project-1")?.taskId)
    }

    @Test
    fun `finished and cancelled tasks are never offered for resume`() {
        val directory = folder.newFolder("checkpoints")
        val store = store(directory)
        store.save(checkpoint("done", phase = TaskPhase.DONE, at = 9_000L))
        store.save(checkpoint("cancelled", phase = TaskPhase.CANCELLED, at = 9_500L))

        assertNull(store.activeForProject("project-1"))
        // They still exist: terminal is different from deleted, which recovery relies on.
        assertEquals(2, store.loadAll().size)
    }

    @Test
    fun `a task from another project is not resumed into this one`() {
        val directory = folder.newFolder("checkpoints")
        val store = store(directory)
        store.save(checkpoint("other", projectId = "project-2"))

        assertNull(store.activeForProject("project-1"))
    }

    @Test
    fun `active task is scoped to its chat`() {
        val directory = folder.newFolder("checkpoints")
        val store = store(directory)
        store.save(checkpoint("a", chatId = "chat-1", at = 1_000L))
        store.save(checkpoint("b", chatId = "chat-2", at = 2_000L))

        assertEquals("a", store.activeForChat("project-1", "chat-1")?.taskId)
        assertEquals("b", store.activeForChat("project-1", "chat-2")?.taskId)
        assertNull(store.activeForChat("project-1", "chat-3"))
    }

    @Test
    fun `a failed write never destroys the previous checkpoint`() {
        val directory = folder.newFolder("checkpoints")
        val storage = FileCheckpointStorage(directory)
        val store = TaskCheckpointStore(storage)
        store.save(checkpoint("task-a").copy(originalPrompt = "first"))

        // Simulate the process dying mid-write: a temp file is left behind, never renamed.
        java.io.File(directory, "task_task-a.json.tmp").writeText("{not json")

        assertEquals("first", store.load("task-a")?.originalPrompt)
    }

    @Test
    fun `a corrupt record is ignored instead of crashing recovery`() {
        val directory = folder.newFolder("checkpoints")
        val storage = FileCheckpointStorage(directory)
        val store = TaskCheckpointStore(storage)
        store.save(checkpoint("task-a"))
        storage.write("task_task-a", "{ this is not json")

        assertNull(store.load("task-a"))
        assertTrue(store.loadAll().isEmpty())
    }

    @Test
    fun `nothing secret-shaped is serialised`() {
        val json = checkpoint("task-a").toJson().toString()

        listOf("apiKey", "api_key", "token", "authorization", "cookie", "password").forEach { secret ->
            assertTrue("checkpoint must not carry $secret", !json.contains(secret, ignoreCase = true))
        }
    }

    @Test
    fun `module and workflow identifiers round trip through json`() {
        val original = checkpoint("task-a").copy(
            gitBranch = "feature/x",
            commitSha = "abc123",
            workflowRunId = 42_424L,
            workflowRunAttempt = 2,
            retryCount = 3,
            attempts = 1,
            modifiedFiles = listOf("app/src/Main.kt"),
            pendingToolCalls = listOf("git push"),
        )

        val restored = TaskCheckpoint.fromJson(original.toJson())

        assertEquals(original, restored)
    }

    @Test
    fun `pruning drops only old terminal records`() {
        val directory = folder.newFolder("checkpoints")
        val store = store(directory)
        val oneDay = 86_400_000L
        val now = 1_000_000_000L
        // Comfortably older than the retention window, not merely a few hours.
        val ancient = now - 10 * oneDay
        store.save(checkpoint("live", phase = TaskPhase.CI_RUNNING, at = ancient))
        store.save(checkpoint("done-old", phase = TaskPhase.DONE, at = ancient))
        store.save(checkpoint("done-new", phase = TaskPhase.DONE, at = now))

        store.prune(nowMillis = now, keepMillis = oneDay)

        assertNotEquals(null, store.load("live"))
        assertNull(store.load("done-old"))
        assertNotEquals(null, store.load("done-new"))
    }

    @Test
    fun `clearing a task removes it from the index`() {
        val directory = folder.newFolder("checkpoints")
        val store = store(directory)
        store.save(checkpoint("task-a"))
        store.clear("task-a")

        assertNull(store.load("task-a"))
        assertTrue(store.loadAll().isEmpty())
    }

    @Test
    fun `an in-memory fake drives the same contract as the file store`() {
        // The view model only depends on the interface, so both backends must agree.
        val memory = object : CheckpointStorage {
            val map = mutableMapOf<String, String>()
            override fun read(key: String): String? = map[key]
            override fun write(key: String, value: String) { map[key] = value }
            override fun delete(key: String) { map.remove(key) }
        }
        val store = TaskCheckpointStore(memory)
        store.save(checkpoint("task-a"))

        assertEquals("task-a", store.activeForProject("project-1")?.taskId)
    }
}
