package com.orqen.harness.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SelfHealingBuildLifecycleTest {

    private class MapStorage : CloudBuildStorage {
        private val map = linkedMapOf<String, String>()
        override fun get(key: String): String? = map[key]
        override fun put(key: String, value: String) {
            map[key] = value
        }
        override fun remove(key: String) {
            map.remove(key)
        }
        override fun keys(): Set<String> = map.keys.toSet()
    }

    @Test
    fun persistsTaskIdRetryBudgetBlockedReasonAndNotificationGuard() {
        val store = CloudBuildStore(MapStorage())
        store.retryBudget = 4
        assertEquals(4, store.retryBudget)

        // Clamp out-of-range retry budgets safely
        store.retryBudget = 99
        assertEquals(10, store.retryBudget)
        store.retryBudget = 0
        assertEquals(1, store.retryBudget)

        // Duplicate completion notification guard
        assertFalse(store.hasNotified("proj-1", 555L))
        store.markNotified("proj-1", 555L)
        assertTrue(store.hasNotified("proj-1", 555L))
        assertFalse(store.hasNotified("proj-1", 556L))

        val record = CloudBuildRecord(
            projectId = "proj-1",
            chatId = "chat-1",
            taskId = "task-abc",
            messageId = "msg-1",
            status = CloudBuildStatus.BLOCKED,
            attempt = 3,
            retryBudget = 3,
            blockedReason = UnrecoverableBuildReason.MAX_ATTEMPTS,
            notifiedRunId = 555L,
            repairAttempts = listOf(
                BuildRepairAttempt(attempt = 1, sha = "aaa1111", summary = "Unresolved reference foo"),
                BuildRepairAttempt(attempt = 2, sha = "bbb2222", summary = "Type mismatch in MainActivity.kt"),
            ),
        )
        store.saveRecord(record)
        val restored = store.loadRecord("proj-1")
        assertNotNull(restored)
        assertEquals("task-abc", restored!!.taskId)
        assertEquals(CloudBuildStatus.BLOCKED, restored.status)
        assertEquals(3, restored.retryBudget)
        assertEquals(UnrecoverableBuildReason.MAX_ATTEMPTS, restored.blockedReason)
        assertEquals(555L, restored.notifiedRunId)
        assertEquals(2, restored.repairAttempts.size)
    }

    @Test
    fun persistsPendingCloudCompletionWithSelfHealingFields() {
        val store = CloudBuildStore(MapStorage())
        val pending = PendingCloudCompletion(
            projectId = "proj-2",
            chatId = "chat-9",
            messageId = "msg-9",
            taskId = "task-9",
            summaryText = "Implemented feature X",
            buildStatus = CloudBuildStatus.ANALYZING_ERROR,
            retryBudget = 4,
            attemptsUsed = 2,
            blockedReason = null,
            fixedIssuesSummary = listOf("Fixed missing import", "Fixed Compose modifier"),
        )
        store.savePendingCompletion(pending)
        val loaded = store.loadPendingCompletion("proj-2", "chat-9")
        assertNotNull(loaded)
        assertEquals("task-9", loaded!!.taskId)
        assertEquals(CloudBuildStatus.ANALYZING_ERROR, loaded.buildStatus)
        assertEquals(4, loaded.retryBudget)
        assertEquals(2, loaded.attemptsUsed)
        assertEquals(2, loaded.fixedIssuesSummary.size)
    }

    @Test
    fun cloudBuildStatusActiveAndTerminalSemanticsAreConsistent() {
        assertTrue(CloudBuildStatus.BUILDING_APK.isActive)
        assertTrue(CloudBuildStatus.ANALYZING_ERROR.isActive)
        assertTrue(CloudBuildStatus.AI_FIXING.isActive)
        assertTrue(CloudBuildStatus.PUSHING_CHANGES.isActive)
        assertFalse(CloudBuildStatus.BLOCKED.isActive)
        assertTrue(CloudBuildStatus.BLOCKED.isTerminal)
        assertTrue(CloudBuildStatus.SUCCEEDED.isTerminal)
        assertTrue(CloudBuildStatus.FAILED.isTerminal)
    }
}
