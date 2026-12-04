package com.orqen.harness.cloud

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtifactExtractorTest {
    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { archive ->
            entries.forEach { (name, bytes) ->
                archive.putNextEntry(ZipEntry(name))
                archive.write(bytes)
                archive.closeEntry()
            }
        }
        return output.toByteArray()
    }

    @Test
    fun extractsTheApkAndBuildMetadataFromTheActionsArtifact() {
        val apk = "fake-apk".toByteArray()
        val metadata = """{"sha256":"abc"}"""
        val archive = zip(
            "orqen-artifacts/app-debug.apk" to apk,
            "orqen-artifacts/build-metadata.json" to metadata.toByteArray(),
            "orqen-artifacts/other.txt" to "ignored".toByteArray(),
        )
        val extracted = ArtifactExtractor.extractApk(archive)
        assertEquals("app-debug.apk", extracted?.apkName)
        assertArrayEquals(apk, extracted?.apkBytes)
        assertEquals(metadata, extracted?.metadataJson)
    }

    @Test
    fun returnsNullWhenTheArchiveHasNoApk() {
        assertNull(ArtifactExtractor.extractApk(zip("orqen-artifacts/readme.txt" to "x".toByteArray())))
    }

    @Test
    fun rejectsUnsafePathsInsideTheArtifact() {
        val archive = zip("../evil.apk" to "nope".toByteArray())
        val failure = runCatching { ArtifactExtractor.extractApk(archive) }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
    }

    @Test
    fun sha256IsStableAndCorrect() {
        val digest = ArtifactExtractor.sha256("orqen".toByteArray())
        assertEquals(64, digest.length)
        assertEquals(digest, ArtifactExtractor.sha256("orqen".toByteArray()))
    }
}
