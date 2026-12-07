package com.orqen.harness.update

import org.json.JSONObject

/**
 * Reads a published APK out of a GitHub Release instead of the repository tree.
 *
 * The app used to download `https://github.com/<owner>/<repo>/raw/main/debug.apk`, a file that
 * GitHub Actions committed into `main` after every build. That design had three failures:
 *
 *  - every build added ~50 MB to the repository, so the agent's `git fetch`/`rebase` had to
 *    download all of it and eventually timed out;
 *  - the committed file could be stale relative to the build the user was looking at, so the
 *    app could install an older APK than the run that had just finished;
 *  - "latest" meant "whatever was committed last", not "the newest verified build".
 *
 * Release assets fix all three: a release is immutable per run, the tag records the source
 * commit, and `build-info.json` travels with the APK so the version code, size and checksum all
 * come from the same build.
 */

/** One downloadable file attached to a release. */
data class ReleaseAsset(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long = 0L,
) {
    /** The asset URL always points at the same release, so the checksum stays meaningful. */
    val isApk: Boolean get() = name.endsWith(".apk", ignoreCase = true)
}

/** Metadata published next to the APK by the build workflow. */
data class ReleaseBuildInfo(
    val versionCode: Long,
    val versionName: String,
    val sha256: String,
    val sizeBytes: Long,
    val commit: String = "",
    val runNumber: String = "",
) {
    /** A build the updater will refuse to offer: no version or no checksum is not verifiable. */
    val isUsable: Boolean
        get() = versionCode > 0L && sha256.length == 64 && sha256.all { it in "0123456789abcdefABCDEF" }
}

/**
 * Parses the GitHub Releases API payloads without trusting any single field.
 *
 * Everything returns null instead of throwing: an unreachable or rate-limited API must degrade
 * to "no update available", never crash the settings screen.
 */
object GitHubReleaseParser {

    /** Name of the APK asset the workflow uploads. */
    const val APK_ASSET_NAME = "orqen-debug.apk"

    /** Name of the metadata asset that travels with it. */
    const val BUILD_INFO_ASSET_NAME = "build-info.json"

    fun parseAssets(releaseJson: String): List<ReleaseAsset> {
        val root = runCatching { JSONObject(releaseJson) }.getOrNull() ?: return emptyList()
        val assets = root.optJSONArray("assets") ?: return emptyList()
        return buildList {
            for (index in 0 until assets.length()) {
                val asset = assets.optJSONObject(index) ?: continue
                val name = asset.optString("name").trim()
                val url = asset.optString("browser_download_url").ifBlank {
                    asset.optString("url")
                }.trim()
                if (name.isEmpty() || !url.startsWith("https://")) continue
                add(ReleaseAsset(name = name, downloadUrl = url, sizeBytes = asset.optLong("size", 0L)))
            }
        }
    }

    /** The APK asset, preferring the stable workflow name over a stray extra file. */
    fun selectApk(assets: List<ReleaseAsset>): ReleaseAsset? =
        assets.firstOrNull { it.name == APK_ASSET_NAME }
            ?: assets.firstOrNull { it.isApk }

    fun selectBuildInfo(assets: List<ReleaseAsset>): ReleaseAsset? =
        assets.firstOrNull { it.name == BUILD_INFO_ASSET_NAME }

    /**
     * Reads the build metadata asset.
     *
     * Older builds published `sizeBytes`; newer ones call it `apkSizeBytes`. Both are accepted so
     * an APK published before this change can still be verified.
     */
    fun parseBuildInfo(json: String): ReleaseBuildInfo? {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val versionCode = root.optLong("versionCode", 0L).takeIf { it > 0L } ?: return null
        val sha256 = root.optString("sha256").trim().lowercase()
        val size = root.optLong("apkSizeBytes", 0L).takeIf { it > 0L }
            ?: root.optLong("sizeBytes", 0L)
        return ReleaseBuildInfo(
            versionCode = versionCode,
            versionName = root.optString("versionName", versionCode.toString()),
            sha256 = sha256,
            sizeBytes = size,
            commit = root.optString("commit"),
            runNumber = root.optString("runNumber"),
        )
    }

    /**
     * Stable URL for the newest release asset.
     *
     * GitHub redirects `releases/latest/download/<name>` to the newest non-prerelease release, so
     * the legacy manifest can point here and keep working across builds.
     */
    fun latestAssetUrl(repository: String, assetName: String): String =
        "https://github.com/$repository/releases/latest/download/$assetName"

    /**
     * Builds the update from a release payload plus its metadata.
     *
     * [apkAsset] wins over a hand-written manifest because it belongs to the same release as
     * [info]: mixing a fresh checksum with an older APK is exactly how a wrong version gets
     * installed.
     */
    fun toUpdateInfo(
        info: ReleaseBuildInfo,
        apkAsset: ReleaseAsset,
        notes: String = "",
    ): AppUpdateInfo = AppUpdateInfo(
        versionCode = info.versionCode,
        versionName = info.versionName,
        apkUrl = apkAsset.downloadUrl,
        sha256 = info.sha256,
        sizeBytes = if (apkAsset.sizeBytes > 0L) apkAsset.sizeBytes else info.sizeBytes,
        notes = notes,
    )
}
