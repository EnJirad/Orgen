package com.orqen.harness.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import com.orqen.harness.BuildConfig
import com.orqen.harness.R
import com.orqen.harness.ui.AppStrings
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import org.json.JSONObject

data class AppUpdateInfo(
    val versionCode: Long,
    val versionName: String,
    val apkUrl: String,
    val sha256: String,
    val sizeBytes: Long,
    val notes: String,
)

class AppUpdater(
    private val context: Context,
    /**
     * Optional manifest URL override. When non-empty, used in place of
     * [BuildConfig.APP_UPDATE_MANIFEST_URL]. Debug builds populate this
     * from Settings → Update channel so the update flow can be exercised
     * end-to-end against a Cloudflare Tunnel or ngrok HTTPS URL without
     * publishing a release to GitHub.
     */
    private val manifestUrlOverride: String = "",
) {
    private fun str(@androidx.annotation.StringRes id: Int, vararg args: Any): String =
        AppStrings.get(context, id, *args)

    /**
     * Looks for a newer build, preferring the GitHub Release that the CI workflow publishes.
     *
     * Order matters:
     *
     *  1. the Releases API, whose `build-info.json` asset describes the exact APK in the same
     *     release (version code, size and checksum all come from one build);
     *  2. the legacy JSON manifest, kept for builds that predate releases and for the manual
     *     override used to exercise the update flow against a tunnel.
     *
     * Returns null when nothing newer exists, when the payload cannot be verified, or when the
     * network is unavailable — an update check must never crash the settings screen.
     */
    fun check(): AppUpdateInfo? = checkRelease() ?: checkManifest()

    private fun checkRelease(): AppUpdateInfo? {
        val releaseApi = BuildConfig.APP_UPDATE_RELEASE_API
        if (!releaseApi.startsWith("https://")) return null
        val body = fetchJson(releaseApi, accept = "application/vnd.github+json") ?: return null
        val assets = GitHubReleaseParser.parseAssets(body)
        val apk = GitHubReleaseParser.selectApk(assets) ?: return null
        val infoAsset = GitHubReleaseParser.selectBuildInfo(assets)
            ?: return null
        val infoJson = fetchJson(infoAsset.downloadUrl) ?: return null
        val info = GitHubReleaseParser.parseBuildInfo(infoJson) ?: return null
        // Refuse anything the app cannot verify: an older build, or metadata with no checksum.
        if (info.versionCode <= BuildConfig.VERSION_CODE) return null
        if (!info.isUsable) return null
        val notes = runCatching {
            JSONObject(body).optString("body")
        }.getOrDefault("").lineSequence().take(20).joinToString("\n")
        return GitHubReleaseParser.toUpdateInfo(info, apk, notes)
    }

    private fun checkManifest(): AppUpdateInfo? {
        val manifestUrl = manifestUrlOverride.ifBlank { BuildConfig.APP_UPDATE_MANIFEST_URL }
        if (!manifestUrl.startsWith("https://")) return null
        val body = fetchJson(manifestUrl) ?: return null
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return null
        val versionCode = root.optLong("versionCode")
        if (versionCode <= BuildConfig.VERSION_CODE) return null
        val artifact = root.optJSONObject("artifacts")?.optJSONObject(BuildConfig.APP_VARIANT)
            ?: root.optJSONObject(BuildConfig.APP_VARIANT)
            ?: root
        val url = artifact.optString("url").ifBlank { artifact.optString("apkUrl") }
        if (!url.startsWith("https://")) return null
        return AppUpdateInfo(
            versionCode = versionCode,
            versionName = root.optString("versionName", versionCode.toString()),
            apkUrl = url,
            // A manifest can point at `releases/latest/download/...`, where a stored checksum
            // would go stale as soon as a new build lands. When the checksum is missing, the
            // sibling `build-info.json` of the same release supplies it.
            sha256 = artifact.optString("sha256").lowercase().ifBlank {
                fetchSiblingBuildInfoSha256(url).orEmpty()
            },
            sizeBytes = artifact.optLong("sizeBytes", -1L),
            notes = root.optString("notes"),
        )
    }

    /**
     * Reads the checksum that belongs to the APK at [apkUrl].
     *
     * `releases/latest/download/orqen-debug.apk` and `.../build-info.json` are siblings, so the
     * checksum always matches the file the URL currently resolves to.
     */
    private fun fetchSiblingBuildInfoSha256(apkUrl: String): String? {
        val cut = apkUrl.lastIndexOf('/')
        if (cut <= 0) return null
        val sibling = apkUrl.substring(0, cut + 1) + GitHubReleaseParser.BUILD_INFO_ASSET_NAME
        val json = fetchJson(sibling) ?: return null
        return GitHubReleaseParser.parseBuildInfo(json)?.sha256
    }

    private fun fetchJson(url: String, accept: String = "application/json"): String? {
        val connection = runCatching { URL(url).openConnection() as HttpURLConnection }.getOrNull()
            ?: return null
        return try {
            connection.connectTimeout = 8_000
            connection.readTimeout = 10_000
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("Accept", accept)
            connection.setRequestProperty("User-Agent", "Orqen/${BuildConfig.VERSION_NAME}")
            val code = connection.responseCode
            if (code !in 200..299) return null
            connection.inputStream.bufferedReader().use { it.readText() }
        } catch (error: Throwable) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            null
        } finally {
            runCatching { connection.disconnect() }
        }
    }

    fun download(info: AppUpdateInfo, progress: (Long, Long) -> Unit): File {
        val directory = File(context.filesDir, "updates").also { it.mkdirs() }
        val partial = File(directory, "orqen-${BuildConfig.APP_VARIANT}.apk.part")
        val target = File(directory, "orqen-${BuildConfig.APP_VARIANT}.apk")
        val connection = URL(info.apkUrl).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.instanceFollowRedirects = true
            val code = connection.responseCode
            check(code in 200..299) { str(R.string.rt_update_download_failed, code) }
            val total = connection.contentLengthLong.takeIf { it > 0 } ?: info.sizeBytes
            connection.inputStream.use { input ->
                partial.outputStream().use { output ->
                    val buffer = ByteArray(128 * 1024)
                    var downloaded = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        downloaded += count
                        progress(downloaded, total)
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
        if (info.sha256.isNotBlank()) {
            val actual = sha256(partial)
            check(actual.equals(info.sha256, ignoreCase = true)) { str(R.string.rt_update_checksum_failed) }
        }
        verifyApk(partial, info.versionCode)
        if (target.exists()) target.delete()
        check(partial.renameTo(target)) { str(R.string.rt_update_prepare_failed) }
        return target
    }

    @Suppress("DEPRECATION")
    private fun verifyApk(apk: File, expectedVersionCode: Long) {
        // Android 9/10 archive parsing can leave signingInfo null, so also request the legacy
        // signatures and fall back to them rather than reporting a false key mismatch.
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val archive = context.packageManager.getPackageArchiveInfo(apk.absolutePath, flags)
            ?: error(str(R.string.rt_update_invalid_apk))
        check(archive.packageName == context.packageName) { str(R.string.rt_update_package_mismatch) }
        val archiveVersion = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) archive.longVersionCode else archive.versionCode.toLong()
        check(archiveVersion == expectedVersionCode && archiveVersion > BuildConfig.VERSION_CODE) { str(R.string.rt_update_version_mismatch) }
        val installed = context.packageManager.getPackageInfo(context.packageName, flags)
        val archiveSigners = signerDigests(archive)
        val installedSigners = signerDigests(installed)
        check(archiveSigners.isNotEmpty() && archiveSigners == installedSigners) { str(R.string.rt_update_signature_mismatch) }
    }

    @Suppress("DEPRECATION")
    private fun signerDigests(info: PackageInfo): Set<String> {
        val signers = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners?.takeIf { it.isNotEmpty() } ?: info.signatures
        } else {
            info.signatures
        }
        return signers.orEmpty().map { sha256(it.toByteArray()) }.toSet()
    }

    private fun sha256(file: File): String = file.inputStream().use { input ->
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(128 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }
}
