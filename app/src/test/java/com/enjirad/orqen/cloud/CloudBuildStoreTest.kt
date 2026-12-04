package com.enjirad.orqen.cloud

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
}
