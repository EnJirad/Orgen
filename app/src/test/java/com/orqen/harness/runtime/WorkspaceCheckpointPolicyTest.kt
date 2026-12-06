package com.orqen.harness.runtime

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Regression tests for the pre-run checkpoint and the baseline scan used by every bridge.
 *
 * The reported freeze happened *before* the agent was spawned: the whole workspace, APKs and
 * build caches included, was copied and hashed on every turn with no cancellation. These tests
 * pin the fix — artifacts are skipped (never deleted), the numbers are recorded, and a second
 * turn reuses the digests instead of re-reading the tree.
 */
class WorkspaceCheckpointPolicyTest {

    private lateinit var root: File
    private lateinit var checkpoints: WorkspaceCheckpoints
    private lateinit var workspace: File

    @Before
    fun setUp() {
        root = Files.createTempDirectory("orqen-checkpoint-test").toFile()
        checkpoints = WorkspaceCheckpoints(root)
        workspace = checkpoints.ensureWorkspace("project")
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun write(relative: String, text: String = "content") {
        val file = File(workspace, relative)
        file.parentFile?.mkdirs()
        file.writeText(text)
    }

    /**
     * Filesystems timestamp with finite granularity, and the cache only reuses a digest when the
     * file was written strictly before the scan that produced it. Sleeping past one tick makes the
     * ordering explicit so the reuse test measures the cache rather than the clock.
     */
    private fun settleTimestamps() = Thread.sleep(5)

    @Test
    fun prepareForRunScansOnlySourceAndRecordsTheNumbers() = runBlocking {
        write("src/main/java/Main.kt", "fun main() = Unit")
        write("README.md", "hello")
        // The app's own output and a published deliverable.
        write(".orqen/artifacts/app-debug.apk", "apk")
        write("debug.apk", "apk")
        write("debug.apk.sha256", "hash")
        write("build/outputs/apk/debug/app-debug.apk", "apk")
        write("runtime-output-7.log", "log")

        val result = checkpoints.prepareForRun("project", workspace)

        assertEquals(setOf("src/main/java/Main.kt", "README.md"), result.digests.keys)
        assertEquals(2, result.fileCount)
        assertEquals(2, result.hashedCount)

        // The real artifacts are untouched: exclusion applies to scanning and hashing only.
        assertTrue(File(workspace, "debug.apk").isFile)
        assertTrue(File(workspace, ".orqen/artifacts/app-debug.apk").isFile)

        val snapshot = RunDiagnostics.snapshot()
        assertEquals(2, snapshot.workspaceFileCount)
        assertTrue(snapshot.checkpointMillis >= 0L)
        assertTrue(snapshot.stageTimings.any { it.stage == RunStage.CREATING_CHECKPOINT })
        assertTrue(snapshot.stageTimings.any { it.stage == RunStage.SCANNING_FILES })
    }

    @Test
    fun checkpointContainsSourceButNoArtifacts() = runBlocking {
        write("src/Main.kt", "fun main() = Unit")
        write("docs/guide.md", "guide")
        write("app-release.apk", "apk")
        write("build/tmp/classes.dex", "dex")
        write(".orqen/artifact-1/output.apk", "apk")

        checkpoints.prepareForRun("project", workspace)

        val backup = File(checkpoints.checkpointDir("project"), "project")
        assertTrue(File(backup, "src/Main.kt").isFile)
        assertTrue(File(backup, "docs/guide.md").isFile)
        // A checkpoint that carries APKs is what made the "undo" baseline slow and huge.
        assertFalse(File(backup, "app-release.apk").exists())
        assertFalse(File(backup, "build/tmp/classes.dex").exists())
        assertFalse(File(backup, ".orqen/artifact-1/output.apk").exists())
        // Undo for real source still works: the baseline of the edited file exists.
        assertTrue(File(backup, "src/Main.kt").readText().contains("fun main"))
    }

    @Test
    fun secondPreparationReusesUnchangedDigests() = runBlocking {
        repeat(20) { index -> write("src/File$index.kt", "fun value$index() = $index") }
        settleTimestamps()

        val first = checkpoints.prepareForRun("project", workspace)
        val second = checkpoints.prepareForRun("project", workspace)

        assertEquals(20, first.fileCount)
        assertEquals(20, first.hashedCount)
        assertEquals(first.digests, second.digests)
        // The incremental path: no file is read again on the next turn.
        assertEquals(0, second.hashedCount)
        assertEquals(20, second.reusedCount)
    }

    @Test
    fun anEditedFileIsRehashed() = runBlocking {
        write("src/Main.kt", "fun main() = Unit")
        val before = checkpoints.prepareForRun("project", workspace)

        File(workspace, "src/Main.kt").writeText("fun main() = println(\"changed\")")
        val after = checkpoints.prepareForRun("project", workspace)

        assertEquals(1, after.hashedCount)
        assertFalse(before.digests["src/Main.kt"] == after.digests["src/Main.kt"])
    }

    @Test
    fun changedFilesIgnoresGeneratedArtifacts() = runBlocking {
        write("src/Main.kt", "fun main() = Unit")
        val before = checkpoints.prepareForRun("project", workspace).digests

        // A build produced an APK and a log while the agent ran: neither is a user change.
        write("app-debug.apk", "apk")
        write("runtime-output-9.log", "log")
        val changed = checkpoints.changedFiles(workspace, before)

        assertTrue(changed.isEmpty())
    }
}
