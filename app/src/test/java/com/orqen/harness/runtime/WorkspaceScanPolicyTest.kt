package com.orqen.harness.runtime

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Regression tests for the workspace scanner.
 *
 * Every case here corresponds to something that used to make a run look frozen or wrong:
 * APK/build artifacts being hashed and copied, a symlink loop hanging the walk, thousands of
 * files taking minutes with no way to cancel, and unchanged files being re-hashed on every turn.
 */
class WorkspaceScanPolicyTest {

    private lateinit var root: File

    @Before
    fun setUp() {
        root = Files.createTempDirectory("orqen-scan-test").toFile()
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun write(relative: String, text: String = "content"): File {
        val file = File(root, relative)
        file.parentFile?.mkdirs()
        file.writeText(text)
        return file
    }

    /**
     * Filesystems timestamp with finite granularity, and the cache only reuses a digest when the
     * file was written strictly before the scan that produced it. Sleeping past one tick makes the
     * ordering explicit so the reuse test measures the cache rather than the clock.
     */
    private fun settleTimestamps() = Thread.sleep(5)

    @Test
    fun generatedArtifactsAreExcludedFromScanning() {
        write("src/main/java/Main.kt", "fun main() = Unit")
        write("readme.md", "hello")
        // The app's own download/artifact tree.
        write(".orqen/artifacts/app-debug.apk", "apk")
        write(".orqen/artifact-1700000000/output.apk.sha256", "hash")
        write(".orqen/state.json", "{}")
        // Build output and caches.
        write("build/outputs/apk/debug/app-debug.apk", "apk")
        write("app/build/intermediates/merged.dex", "dex")
        write("node_modules/pkg/index.js", "js")
        write(".gradle/8.14.3/fileHashes.bin", "bin")
        // Deliverables at the workspace root.
        write("debug.apk", "apk")
        write("debug.apk.sha256", "hash")
        write("release.aab", "aab")
        write("app-release.apk.idsig", "sig")
        // Harness-written runtime logs.
        write("runtime-output-42.log", "log")
        // Build metadata.
        write("output-metadata.json", "{}")

        val result = WorkspaceScan.scanBlocking(root)

        assertEquals(setOf("src/main/java/Main.kt", "readme.md"), result.digests.keys)
        assertTrue(result.skippedCount > 0)
    }

    @Test
    fun userFilesAreNeverExcluded() {
        // A user's own files must be preserved: only known generated output is skipped.
        write("notes.log", "user log")
        write("docs/apk-notes.md", "notes about apks")
        write("app/src/main/AndroidManifest.xml", "<manifest/>")
        write("assets/logo.png", "png")

        val result = WorkspaceScan.scanBlocking(root)

        assertEquals(
            setOf("notes.log", "docs/apk-notes.md", "app/src/main/AndroidManifest.xml", "assets/logo.png"),
            result.digests.keys,
        )
    }

    @Test
    fun largeWorkspaceWithManyApkArtifactsIsScannedQuickly() {
        // The reported case: more than 2 873 files, many of them APK artifacts.
        for (index in 0 until 2_900) {
            write("src/file$index.kt", "fun value$index() = $index")
        }
        for (index in 0 until 120) {
            // Published deliverables at the root, plus the app's own artifact tree.
            write("artifact-$index.apk", "apk-$index")
            write(".orqen/artifacts/artifact-$index.apk", "apk-$index")
            write("build/app/outputs/apk/artifact-$index.apk", "apk-$index")
        }

        var progressReports = 0
        val result = WorkspaceScan.scanBlocking(root, onProgress = { progressReports += 1 })

        assertEquals(2_900, result.fileCount)
        assertEquals(2_900, result.digests.size)
        // The root-level APKs were walked past, not hashed; `.orqen` and `build` were not entered.
        assertTrue(result.skippedCount >= 120)
        assertTrue("progress must be reported for a large workspace", progressReports > 0)
        assertTrue(result.digests.keys.none { it.endsWith(".apk") })
    }

    @Test
    fun unchangedFilesAreNotRehashedTwice() {
        write("src/a.kt", "a")
        write("src/b.kt", "b")
        settleTimestamps()
        val cache = WorkspaceSnapshotCache()

        val first = WorkspaceScan.scanBlocking(root, cache)
        val second = WorkspaceScan.scanBlocking(root, cache)

        assertEquals(2, first.hashedCount)
        assertEquals(0, first.reusedCount)
        // Second pass reuses both digests: no file is read again.
        assertEquals(0, second.hashedCount)
        assertEquals(2, second.reusedCount)
        assertEquals(first.digests, second.digests)
    }

    @Test
    fun changedFileIsRehashedAndDigestDiffers() {
        val file = write("src/a.kt", "first")
        val cache = WorkspaceSnapshotCache()
        val before = WorkspaceScan.scanBlocking(root, cache)

        // Rewrite with a different size so the metadata check must notice it.
        file.writeText("second, longer content")
        val after = WorkspaceScan.scanBlocking(root, cache)

        assertEquals(1, after.hashedCount)
        assertFalse(before.digests["src/a.kt"] == after.digests["src/a.kt"])
    }

    @Test
    fun scanCanBeCancelled() = runBlocking {
        for (index in 0 until 200) write("src/file$index.kt", "content$index")
        var calls = 0
        var cancelled = false
        try {
            WorkspaceScan.scanBlocking(
                root,
                shouldContinue = {
                    calls += 1
                    calls < 5
                },
            )
        } catch (expected: CancellationException) {
            cancelled = true
        }
        assertTrue("the scanner must honour cancellation", cancelled)
    }

    @Test
    fun symlinkLoopDoesNotHangTheScanner() {
        write("src/Main.kt", "fun main() = Unit")
        val link = File(root, "src/loop")
        val created = runCatching {
            Files.createSymbolicLink(link.toPath(), root.toPath())
        }.isSuccess
        if (!created) return // Filesystem without symlink support: nothing to assert.

        // A naive walker loops here for ever; the scanner must terminate and skip the link.
        val result = WorkspaceScan.scanBlocking(root)

        assertEquals(setOf("src/Main.kt"), result.digests.keys)
    }

    @Test
    fun symlinkPointingOutsideWorkspaceIsNotFollowed() {
        val outside = Files.createTempDirectory("orqen-outside").toFile()
        try {
            File(outside, "secret.txt").writeText("do not leak")
            write("src/Main.kt", "fun main() = Unit")
            val created = runCatching {
                Files.createSymbolicLink(File(root, "outside").toPath(), outside.toPath())
            }.isSuccess
            if (!created) return

            val result = WorkspaceScan.scanBlocking(root)

            assertEquals(setOf("src/Main.kt"), result.digests.keys)
            assertNull(result.digests["outside/secret.txt"])
        } finally {
            outside.deleteRecursively()
        }
    }

    @Test
    fun checkpointCopyKeepsSourceAndSkipsArtifacts() = runBlocking {
        write("src/Main.kt", "fun main() = Unit")
        write("debug.apk", "apk")
        write(".orqen/artifacts/app.apk", "apk")
        write("build/tmp/classes.dex", "dex")
        val destination = File(root.parentFile, "checkpoint-${System.nanoTime()}").apply { mkdirs() }
        try {
            val copied = WorkspaceScan.copySourceTree(root, destination)

            assertEquals(1, copied)
            assertTrue(File(destination, "src/Main.kt").isFile)
            // The real APK is untouched on disk and still downloadable: only the copy skipped it.
            assertTrue(File(root, "debug.apk").isFile)
            assertFalse(File(destination, "debug.apk").exists())
            assertFalse(File(destination, ".orqen/artifacts/app.apk").exists())
        } finally {
            destination.deleteRecursively()
        }
    }

    @Test
    fun artifactHelpersClassifyKnownPaths() {
        assertTrue(WorkspaceScanPolicy.isGeneratedArtifact(".orqen/artifacts/app.apk"))
        assertTrue(WorkspaceScanPolicy.isGeneratedArtifact(".orqen/artifact-1/app.sha256"))
        assertTrue(WorkspaceScanPolicy.isGeneratedArtifact("debug.apk"))
        assertTrue(WorkspaceScanPolicy.isGeneratedArtifact("build/outputs/apk/release/app-release.apk"))
        assertTrue(WorkspaceScanPolicy.isGeneratedArtifact("app/build/tmp/kotlin-classes/x.class"))
        assertTrue(WorkspaceScanPolicy.isGeneratedArtifact("node_modules/a/b.js"))
        assertTrue(WorkspaceScanPolicy.isGeneratedArtifact("runtime-output-12.log"))

        assertFalse(WorkspaceScanPolicy.isGeneratedArtifact("src/main/java/Main.kt"))
        assertFalse(WorkspaceScanPolicy.isGeneratedArtifact("README.md"))
        assertFalse(WorkspaceScanPolicy.isGeneratedArtifact("notes.log"))
        assertTrue(WorkspaceScanPolicy.isTrackedSourceFile("src/Main.kt"))
        assertFalse(WorkspaceScanPolicy.isTrackedSourceFile("build/outputs.txt"))
    }

    @Test
    fun emptyWorkspaceScansToNothing() {
        val empty = File(root, "empty").apply { mkdirs() }
        val result = WorkspaceScan.scanBlocking(empty)

        assertEquals(0, result.fileCount)
        assertTrue(result.digests.isEmpty())
        assertNotNull(result)
    }
}
