package com.orqen.harness.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudBuildStoreTest {
    private class MemoryStorage : CloudBuildStorage {
        val values = linkedMapOf<String, String>()
        override fun get(key: String): String? = values[key]
        override fun put(key: String, value: String) {
            values[key] = value
        }

        override fun remove(key: String) {
            values.remove(key)
        }

        override fun keys(): Set<String> = values.keys.toSet()
    }

    private fun repository(projectId: String, fullName: String) = ProjectRepository(
        projectId = projectId,
        fullName = fullName,
        htmlUrl = "https://github.com/$fullName",
        cloneUrl = "https://github.com/$fullName.git",
        private = true,
        createdAtMillis = 123L,
    )

    @Test
    fun repositoryMetadataIsScopedToTheCorrectProject() {
        val store = CloudBuildStore(MemoryStorage())
        store.saveRepository(repository("project-a", "owner/alpha"))
        store.saveRepository(repository("project-b", "owner/beta"))

        assertEquals("owner/alpha", store.loadRepository("project-a")?.fullName)
        assertEquals("owner/beta", store.loadRepository("project-b")?.fullName)
        assertNull(store.loadRepository("project-c"))
        assertEquals(2, store.repositories().size)
    }

    @Test
    fun repositoryRoundTripKeepsLastPushedCommit() {
        val store = CloudBuildStore(MemoryStorage())
        store.saveRepository(repository("p", "owner/repo").copy(lastPushedSha = "abc123", defaultBranch = "main"))
        val loaded = assertNotNull(store.loadRepository("p"))
        assertEquals("abc123", store.loadRepository("p")?.lastPushedSha)
        assertEquals("main", store.loadRepository("p")?.defaultBranch)
        assertEquals(AndroidWorkflowTemplate.WORKFLOW_PATH, store.loadRepository("p")?.workflowFile)
    }

    @Test
    fun buildOnlyPreferencePersistsAcrossStoreInstances() {
        val storage = MemoryStorage()
        val first = CloudBuildStore(storage)
        assertFalse(first.buildOnlyEnabled)
        first.buildOnlyEnabled = true
        assertTrue(first.buildOnlyEnabled)

        // A new store over the same storage models an app restart.
        val restarted = CloudBuildStore(storage)
        assertTrue(restarted.buildOnlyEnabled)
        restarted.buildOnlyEnabled = false
        assertFalse(CloudBuildStore(storage).buildOnlyEnabled)
    }

    @Test
    fun buildRecordRoundTripKeepsRunArtifactAndRepairs() {
        val store = CloudBuildStore(MemoryStorage())
        val record = CloudBuildRecord(
            projectId = "p",
            status = CloudBuildStatus.SUCCEEDED,
            message = "APK built successfully",
            repositoryFullName = "owner/repo",
            runId = 99L,
            workflowId = 7L,
            headSha = "deadbeef",
            runNumber = 12,
            runHtmlUrl = "https://github.com/owner/repo/actions/runs/99",
            startedAtMillis = 1L,
            finishedAtMillis = 2L,
            apkPath = "/data/app/.orqen/artifacts/apk/app-debug.apk",
            apkSha256 = "abc",
            apkSizeBytes = 4242L,
            attempt = 2,
            repairAttempts = listOf(
                BuildRepairAttempt(
                    attempt = 1,
                    sha = "oldsha",
                    summary = "Unresolved reference",
                    diagnostics = listOf(BuildDiagnostic("Unresolved reference: x", "app/Main.kt", 4, 2)),
                    atMillis = 5L,
                ),
            ),
            updatedAtMillis = 3L,
        )
        store.saveRecord(record)
        val loaded = requireNotNull(store.loadRecord("p"))
        assertEquals(CloudBuildStatus.SUCCEEDED, loaded.status)
        assertEquals(99L, loaded.runId)
        assertEquals(12, loaded.runNumber)
        assertEquals("deadbeef", loaded.headSha)
        assertEquals(4242L, loaded.apkSizeBytes)
        assertEquals(2, loaded.attempt)
        assertEquals(1, loaded.repairAttempts.size)
        assertEquals("app/Main.kt", loaded.repairAttempts.first().diagnostics.first().file)
        assertEquals(4, loaded.repairAttempts.first().diagnostics.first().line)
    }

    @Test
    fun corruptRecordsAreIgnoredInsteadOfCrashing() {
        val storage = MemoryStorage()
        storage.put("record:broken", "{not json")
        storage.put("repository:broken", "[")
        val store = CloudBuildStore(storage)
        assertNull(store.loadRecord("broken"))
        assertNull(store.loadRepository("broken"))
        assertEquals(emptyList<CloudBuildRecord>(), store.records())
        assertEquals(emptyList<ProjectRepository>(), store.repositories())
    }

    @Test
    fun clearingAProjectRemovesOnlyItsOwnState() {
        val store = CloudBuildStore(MemoryStorage())
        store.saveRepository(repository("a", "owner/a"))
        store.saveRepository(repository("b", "owner/b"))
        store.saveRecord(CloudBuildRecord(projectId = "a", status = CloudBuildStatus.FAILED))
        store.saveRecord(CloudBuildRecord(projectId = "b", status = CloudBuildStatus.SUCCEEDED))

        store.clearProject("a")

        assertNull(store.loadRepository("a"))
        assertNull(store.loadRecord("a"))
        assertNotNull(store.loadRepository("b"))
        assertNotNull(store.loadRecord("b"))
    }

    @Test
    fun pendingCloudCompletionPersistsAcrossRestartsAndIsIsolatedPerChat() {
        val storage = MemoryStorage()
        val store = CloudBuildStore(storage)
        val pendingA = PendingCloudCompletion(
            projectId = "proj-1",
            chatId = "chat-a",
            messageId = "msg-101",
            summaryText = "Implemented feature A.",
            buildStatus = CloudBuildStatus.BUILDING_APK,
        )
        val pendingB = PendingCloudCompletion(
            projectId = "proj-1",
            chatId = "chat-b",
            messageId = "msg-202",
            summaryText = "Implemented feature B.",
            buildStatus = CloudBuildStatus.FAILED,
            failureMessage = "Compilation error",
        )
        store.savePendingCompletion(pendingA)
        store.savePendingCompletion(pendingB)

        // Simulate app restart with a fresh store over the same storage
        val reopened = CloudBuildStore(storage)
        val loadedA = requireNotNull(reopened.loadPendingCompletion("proj-1", "chat-a"))
        val loadedB = requireNotNull(reopened.loadPendingCompletion("proj-1", "chat-b"))
        assertEquals("msg-101", loadedA.messageId)
        assertEquals("Implemented feature A.", loadedA.summaryText)
        assertEquals(CloudBuildStatus.BUILDING_APK, loadedA.buildStatus)
        assertEquals("msg-202", loadedB.messageId)
        assertEquals(CloudBuildStatus.FAILED, loadedB.buildStatus)
        assertEquals("Compilation error", loadedB.failureMessage)

        reopened.clearPendingCompletion("proj-1", "chat-a")
        assertNull(reopened.loadPendingCompletion("proj-1", "chat-a"))
        assertNotNull(reopened.loadPendingCompletion("proj-1", "chat-b"))
    }

    @Test
    fun cloudBuildRecordPreservesMessageIdBinding() {
        val record = CloudBuildRecord(
            projectId = "proj-1",
            chatId = "chat-1",
            messageId = "msg-bound-42",
            status = CloudBuildStatus.SUCCEEDED,
            runId = 555L,
            runNumber = 7,
            apkPath = "/workspace/proj-1/.orqen/artifacts/apk/app-debug-b7.apk",
        )
        val parsed = CloudBuildStore.parseRecordJson(CloudBuildStore.encodeRecordJson(record))
        assertEquals("msg-bound-42", parsed.messageId)
        assertEquals("chat-1", parsed.chatId)
        assertEquals(555L, parsed.runId)
        assertEquals(record.apkPath, parsed.apkPath)
    }

    @Test
    fun completionNotificationIsClaimedOnlyOncePerTurn() {
        val store = CloudBuildStore(MemoryStorage())
        // The live build job and the foreground recovery pass both finish the same turn;
        // only the first claim may produce an Android notification.
        assertTrue(store.claimCompletionNotification("proj-1", "chat-1", "run:42:chat-1"))
        assertFalse(store.claimCompletionNotification("proj-1", "chat-1", "run:42:chat-1"))
        // A genuinely different terminal state (retry, new build) may notify again.
        assertTrue(store.claimCompletionNotification("proj-1", "chat-1", "run:43:chat-1"))
        // Chats and projects never share a claim.
        assertTrue(store.claimCompletionNotification("proj-1", "chat-2", "run:43:chat-1"))
        assertTrue(store.claimCompletionNotification("proj-2", "chat-1", "run:43:chat-1"))
    }

    @Test
    fun aTaskIsNotifiedOnceEvenWhenEveryCompletionPathRuns() {
        val store = CloudBuildStore(MemoryStorage())
        // The Task ID is the single deduplication key: the live build job, the recovery worker
        // after a process death and the "reused existing APK" path all report the same task, and
        // the user must still get exactly one notification.
        val taskId = "task-9f21"
        val paths = listOf("task:$taskId", "task:$taskId", "task:$taskId")
        val claimed = paths.map { store.claimCompletionNotification("proj-1", "chat-1", it) }

        assertEquals(listOf(true, false, false), claimed)
    }

    @Test
    fun aNewTaskInTheSameChatMayNotifyAgain() {
        val store = CloudBuildStore(MemoryStorage())
        assertTrue(store.claimCompletionNotification("proj-1", "chat-1", "task:first"))
        // A different task in the same conversation is a different completion.
        assertTrue(store.claimCompletionNotification("proj-1", "chat-1", "task:second"))
        // ... and the first task still cannot notify twice.
        assertFalse(store.claimCompletionNotification("proj-1", "chat-1", "task:first"))
    }

    @Test
    fun pendingCompletionKeepsTheFullRecoveryStateAcrossARestart() {
        val storage = MemoryStorage()
        val pending = PendingCloudCompletion(
            projectId = "proj-1",
            chatId = "chat-1",
            messageId = "msg-500",
            taskId = "task-500",
            summaryText = "Implemented the feature.",
            createdAtMillis = 1_700_000_000_000L,
            buildStatus = CloudBuildStatus.DOWNLOADING_APK,
            retryBudget = 3,
            attemptsUsed = 2,
        )
        CloudBuildStore(storage).savePendingCompletion(pending)

        // A new process only has the persisted JSON to continue from.
        val restored = requireNotNull(CloudBuildStore(storage).loadPendingCompletion("proj-1", "chat-1"))
        assertEquals("msg-500", restored.messageId)
        assertEquals("task-500", restored.taskId)
        assertEquals(1_700_000_000_000L, restored.createdAtMillis)
        assertEquals(CloudBuildStatus.DOWNLOADING_APK, restored.buildStatus)
        assertEquals(3, restored.retryBudget)
        assertEquals(2, restored.attemptsUsed)
    }
}
