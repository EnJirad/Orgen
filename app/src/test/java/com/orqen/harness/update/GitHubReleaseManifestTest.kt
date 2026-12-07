package com.orqen.harness.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for resolving the in-app update from a GitHub Release.
 *
 * The updater used to download `.../raw/main/debug.apk`, a file CI committed into the branch.
 * That is what bloated the repository and it also meant "latest" was whatever happened to be
 * committed, not the build the user had just produced. These tests pin the release-based rules:
 * the APK and its checksum must come from the *same* release, and anything unverifiable is
 * ignored rather than installed.
 */
class GitHubReleaseManifestTest {

    private fun releaseJson(
        tag: String = "orqen-ci-102-abc1234",
        draft: Boolean = false,
        prerelease: Boolean = false,
        body: String = "Signed APK built by GitHub Actions run 102.",
    ): String = """
        {
          "tag_name": "$tag",
          "draft": $draft,
          "prerelease": $prerelease,
          "body": "$body",
          "assets": [
            {
              "name": "orqen-debug.apk",
              "size": 52019488,
              "browser_download_url": "https://github.com/EnJirad/Orgen/releases/download/$tag/orqen-debug.apk"
            },
            {
              "name": "orqen-debug.apk.sha256",
              "size": 120,
              "browser_download_url": "https://github.com/EnJirad/Orgen/releases/download/$tag/orqen-debug.apk.sha256"
            },
            {
              "name": "build-info.json",
              "size": 520,
              "browser_download_url": "https://github.com/EnJirad/Orgen/releases/download/$tag/build-info.json"
            }
          ]
        }
    """.trimIndent()

    private fun buildInfoJson(
        versionCode: Long = 1102,
        sha256: String = "e63ca3eaf9087ba5cded829db9ffce971068bbf8e6c57c60fe2f4c0257bda870",
        apkSizeBytes: Long = 52019488,
    ): String = """
        {
          "applicationId": "com.orqen.harness",
          "versionCode": $versionCode,
          "versionName": "1.0.0+ci102",
          "runNumber": "102",
          "commit": "4fc9dbd0000000000000000000000000000000aa",
          "apkAssetName": "orqen-debug.apk",
          "apkSizeBytes": $apkSizeBytes,
          "sha256": "$sha256",
          "minSdk": 28,
          "targetSdk": 28
        }
    """.trimIndent()

    @Test
    fun assetsAreParsedFromTheReleasePayload() {
        val assets = GitHubReleaseParser.parseAssets(releaseJson())

        assertEquals(3, assets.size)
        assertTrue(assets.all { it.downloadUrl.startsWith("https://") })
    }

    @Test
    fun theStableApkAssetNameWinsOverAStrayApk() {
        val assets = listOf(
            ReleaseAsset("some-older.apk", "https://example.test/older.apk", 1),
            ReleaseAsset(GitHubReleaseParser.APK_ASSET_NAME, "https://example.test/current.apk", 2),
        )

        assertEquals("https://example.test/current.apk", GitHubReleaseParser.selectApk(assets)!!.downloadUrl)
    }

    @Test
    fun anApkIsStillFoundWhenTheNameDiffers() {
        val assets = listOf(ReleaseAsset("custom-name.apk", "https://example.test/custom.apk", 3))

        assertNotNull(GitHubReleaseParser.selectApk(assets))
    }

    @Test
    fun aReleaseWithoutAnApkYieldsNothing() {
        val assets = listOf(ReleaseAsset("build-info.json", "https://example.test/bi.json", 3))

        assertNull(GitHubReleaseParser.selectApk(assets))
    }

    @Test
    fun buildInfoCarriesTheVersionAndChecksumUsedForVerification() {
        val info = GitHubReleaseParser.parseBuildInfo(buildInfoJson())

        assertNotNull(info)
        assertEquals(1102L, info!!.versionCode)
        assertEquals("1.0.0+ci102", info.versionName)
        assertEquals(52019488L, info.sizeBytes)
        assertTrue(info.isUsable)
    }

    @Test
    fun buildInfoWithoutAVersionCodeIsRejected() {
        val json = """{"versionName":"1.0.0","sha256":"$SHA"}"""

        assertNull(GitHubReleaseParser.parseBuildInfo(json))
    }

    @Test
    fun buildInfoWithAMalformedChecksumIsNotUsable() {
        val short = GitHubReleaseParser.parseBuildInfo(buildInfoJson(sha256 = "abc123"))
        val notHex = GitHubReleaseParser.parseBuildInfo(buildInfoJson(sha256 = "z".repeat(64)))

        assertNotNull(short)
        assertFalse("a truncated hash cannot verify anything", short!!.isUsable)
        assertNotNull(notHex)
        assertFalse(notHex!!.isUsable)
    }

    @Test
    fun legacySizeFieldIsStillAccepted() {
        val info = GitHubReleaseParser.parseBuildInfo(
            """{"versionCode":1102,"versionName":"x","sha256":"$SHA","sizeBytes":999}""",
        )

        assertEquals(999L, info!!.sizeBytes)
    }

    @Test
    fun updateInfoUsesTheAssetUrlAndTheBuildsOwnChecksum() {
        val assets = GitHubReleaseParser.parseAssets(releaseJson())
        val apk = GitHubReleaseParser.selectApk(assets)!!
        val info = GitHubReleaseParser.parseBuildInfo(buildInfoJson())!!

        val update = GitHubReleaseParser.toUpdateInfo(info, apk)

        assertEquals(1102L, update.versionCode)
        assertEquals("https://github.com/EnJirad/Orgen/releases/download/orqen-ci-102-abc1234/orqen-debug.apk", update.apkUrl)
        assertEquals(SHA, update.sha256)
        assertEquals("the asset size wins because it is what will actually download", 52019488L, update.sizeBytes)
    }

    @Test
    fun theLegacyManifestPointsAtTheNewestReleaseAsset() {
        val url = GitHubReleaseParser.latestAssetUrl("EnJirad/Orgen", GitHubReleaseParser.APK_ASSET_NAME)

        assertEquals("https://github.com/EnJirad/Orgen/releases/latest/download/orqen-debug.apk", url)
    }

    @Test
    fun malformedReleaseJsonDegradesToNoAssetsInsteadOfThrowing() {
        assertEquals(emptyList<ReleaseAsset>(), GitHubReleaseParser.parseAssets("not json"))
        assertEquals(emptyList<ReleaseAsset>(), GitHubReleaseParser.parseAssets("{}"))
        assertNull(GitHubReleaseParser.parseBuildInfo("{"))
    }

    @Test
    fun nonHttpsAssetUrlsAreDropped() {
        val json = """
            {"assets":[{"name":"orqen-debug.apk","browser_download_url":"http://insecure.test/a.apk"}]}
        """.trimIndent()

        assertTrue(GitHubReleaseParser.parseAssets(json).isEmpty())
    }

    private companion object {
        const val SHA = "e63ca3eaf9087ba5cded829db9ffce971068bbf8e6c57c60fe2f4c0257bda870"
    }
}
