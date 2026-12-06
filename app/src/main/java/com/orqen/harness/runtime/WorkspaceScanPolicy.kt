package com.orqen.harness.runtime

import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * What counts as workspace content for hashing, checkpointing and AI context.
 *
 * The old walker copied and hashed **everything** under the workspace, including the APK
 * artifacts Orqen itself had just produced, build caches and runtime logs. On a project with a
 * few thousand files that is minutes of I/O before the agent process is even spawned, which is
 * one of the reasons a run looked frozen at "thinking".
 *
 * Two different questions are answered here, and they must not be confused:
 *
 *  - **What may be excluded from scanning, hashing, checkpointing and the prompt** — everything
 *    returned by [isGeneratedArtifact].
 *  - **What may be deleted** — nothing. Artifacts stay downloadable; they are only skipped by the
 *    scanner. Undo/Checkpoint for real source files is untouched.
 */
object WorkspaceScanPolicy {

    /**
     * Directories that never contain user-authored source.
     *
     * A name in this set is skipped at any depth, together with its whole subtree. Nested
     * `build/` folders are the single largest source of noise in an Android workspace.
     */
    val ignoredDirectoryNames: Set<String> = setOf(
        ".git",
        ".gradle",
        ".idea",
        ".kotlin",
        ".cxx",
        ".claude",
        ".dsh",
        ".agents",
        ".agent",
        ".gemini",
        ".orqen",
        ".next",
        ".nuxt",
        ".svelte-kit",
        ".dart_tool",
        ".venv",
        ".cache",
        ".m2",
        ".npm",
        "build",
        "dist",
        "node_modules",
        "target",
        "venv",
        "tmp",
        "temp",
        ".tmp",
        "__pycache__",
    )

    /**
     * File suffixes that the app (or a build) generates and that must never be hashed, copied
     * into a checkpoint or pasted into a prompt. They stay on disk and stay downloadable.
     */
    private val generatedSuffixes: List<String> = listOf(
        // Orqen / Android deliverables.
        ".apk",
        ".apk.sha256",
        ".aab",
        ".aab.sha256",
        ".apks",
        ".idsig",
        ".keystore.sha256",
        // Compiled output.
        ".dex",
        ".odex",
        ".vdex",
        ".class",
        ".jar.sha256",
        ".aar.sha256",
        // Runtime logs and crash dumps written by the harness.
        ".logcat",
        ".hprof",
        ".dmp",
        // Editor / OS noise.
        ".swp",
        ".swo",
        ".orig",
        ".rej",
        ".part",
        ".crdownload",
    )

    /** Files whose name alone marks them as generated, whatever directory they are in. */
    private val generatedFileNames: Set<String> = setOf(
        "debug.apk",
        "release.apk",
        "app-debug.apk",
        "app-release.apk",
        "output-metadata.json",
        ".ds_store",
        "thumbs.db",
    )

    /** Log prefixes written by the harness itself (`orqen-run.log`, `runtime-output-42.log`…). */
    private val generatedLogPrefixes: List<String> = listOf(
        "orqen-",
        "runtime-output-",
        "runtime-",
        "build-log-",
        "agent-log-",
    )

    /** Normalizes a workspace-relative path to forward slashes, without a leading slash. */
    fun normalize(relativePath: String): String =
        relativePath.replace('\\', '/').trimStart('/')

    /** True when a directory must not be entered at all. */
    fun isIgnoredDirectoryName(name: String): Boolean {
        val clean = name.trim()
        if (clean.isEmpty() || clean == "." || clean == "..") return true
        return clean in ignoredDirectoryNames
    }

    /**
     * True when [relativePath] is generated output rather than source.
     *
     * `.orqen/` and `.orqen/artifact*` are covered explicitly (they hold the app's own
     * artifacts, checksums and runtime state), as are APK/AAB deliverables, hashes, build
     * metadata and temporary files.
     */
    fun isGeneratedArtifact(relativePath: String): Boolean {
        val path = normalize(relativePath)
        if (path.isBlank()) return false
        val segments = path.split('/')
        val fileName = segments.last()
        val lowerName = fileName.lowercase()

        // Anything under a generated directory, at any depth.
        for (index in 0 until segments.size - 1) {
            val segment = segments[index]
            if (isIgnoredDirectoryName(segment)) return true
            // `.orqen`, `.orqen/artifacts`, `.orqen/artifact-<timestamp>`: the app's own output.
            if (segment.startsWith(".orqen")) return true
        }

        if (lowerName.startsWith(".orqen")) return true
        // `artifacts/…` and `artifact-*/…` at the workspace root.
        if (segments.size > 1 && segments[0].startsWith("artifact")) return true
        if (lowerName in generatedFileNames) return true
        if (generatedSuffixes.any { lowerName.endsWith(it) }) return true
        // Harness-written logs; a user's own `notes.log` is kept.
        if (lowerName.endsWith(".log") && generatedLogPrefixes.any { lowerName.startsWith(it) }) return true
        // Android build metadata generated next to the APK.
        if (lowerName == "output-metadata.json" || lowerName == "baseline-prof.txt") return true
        return false
    }

    /** True when a regular file should take part in a snapshot/checkpoint. */
    fun isTrackedSourceFile(relativePath: String): Boolean {
        val path = normalize(relativePath)
        if (path.isBlank()) return false
        if (isGeneratedArtifact(path)) return false
        // A file inside an ignored directory is not source either.
        val parentSegments = path.split('/').dropLast(1)
        return parentSegments.none(::isIgnoredDirectoryName)
    }
}

/**
 * Reuses a file's digest while its size and modification time are unchanged.
 *
 * Hashing a 4 000-file workspace on every turn is the difference between a session that starts in
 * a second and one that starts in a minute. The cache is keyed by absolute path and validated by
 * `length` + `lastModified`, plus the time at which the digest was observed, so a rewritten file
 * is always re-hashed; a stale entry can only make us re-read a file, never skip a real change.
 *
 * [resolve] reports whether the digest was reused, which is what the scanner needs to tell
 * "read a file" from "no I/O". Comparing the map's size cannot answer that: a cache entry is
 * keyed by path, so re-hashing a changed file replaces the value without changing the count.
 */
class WorkspaceSnapshotCache(private val maxEntries: Int = 40_000) {

    /**
     * [hashedAtMillis] is the wall clock time at which the scan that produced this digest started.
     *
     * A digest may only be reused when the file was last modified *before* the scan that hashed
     * it. Filesystems with coarse timestamps (one second is common) can otherwise hand back the
     * old mtime for a file rewritten in the same tick, and a same-size edit would silently keep a
     * stale digest. Recording the observation time closes that window without ever re-reading an
     * unchanged file.
     */
    private class Entry(
        val size: Long,
        val modifiedMillis: Long,
        val digest: String,
        val hashedAtMillis: Long,
    )

    private val entries = ConcurrentHashMap<String, Entry>()

    val size: Int get() = entries.size

    /** A digest together with whether it was reused from the cache or recomputed. */
    class Resolution(val digest: String, val reused: Boolean)

    /**
     * Resolves the digest for [file], reusing the cached value when the size and mtime still match
     * and the file provably has not changed since it was hashed.
     *
     * Callers pass the same [scanStartedAtMillis] for a whole traversal, so a file touched
     * mid-scan is re-read instead of being assumed stable.
     */
    fun resolve(file: File, scanStartedAtMillis: Long = System.currentTimeMillis()): Resolution {
        val path = runCatching { file.absolutePath }.getOrElse {
            return Resolution(WorkspaceScan.digest(file), reused = false)
        }
        val size = file.length()
        val modified = file.lastModified()
        entries[path]?.let { cached ->
            val metadataMatches = cached.size == size && cached.modifiedMillis == modified
            // Racy-timestamp guard: only trust a digest taken after the last observed write.
            val provablyStable = modified < cached.hashedAtMillis
            if (metadataMatches && provablyStable) return Resolution(cached.digest, reused = true)
        }
        val digest = WorkspaceScan.digest(file)
        if (entries.size >= maxEntries) {
            // Bounded: a long-lived process must not grow this for ever.
            entries.clear()
        }
        entries[path] = Entry(size, modified, digest, scanStartedAtMillis)
        return Resolution(digest, reused = false)
    }

    /** Digest for [file], reusing the cached value when it is provably unchanged. */
    fun digestFor(file: File): String = resolve(file).digest

    fun forget(file: File) {
        runCatching { entries.remove(file.absolutePath) }
    }

    fun clear() = entries.clear()
}

/** Result of one workspace scan, including the numbers shown on the diagnostics page. */
data class WorkspaceScanResult(
    val digests: Map<String, String>,
    val fileCount: Int,
    val hashedCount: Int,
    val reusedCount: Int,
    val skippedCount: Int,
    val durationMillis: Long,
) {
    val files: List<String> get() = digests.keys.toList()
}

/**
 * Symlink-safe, artifact-aware, cancellable workspace scanning.
 *
 * Two protections are structural rather than cosmetic:
 *
 *  - symbolic links are never followed, and every directory is re-checked against the canonical
 *    workspace root, so a link pointing outside the workspace (or back into itself) can neither
 *    loop the scanner nor leak files from the device into a checkpoint;
 *  - the traversal checks for cancellation between directories and reports progress, so a huge
 *    workspace no longer blocks a stop request until the walk finishes.
 */
object WorkspaceScan {

    /** Default process-wide cache; a second scan of an unchanged file does no I/O. */
    val cache = WorkspaceSnapshotCache()

    /** How many files are read between progress callbacks. */
    const val PROGRESS_INTERVAL = 64

    fun digest(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Walks [root] and returns a relative path → digest map of tracked source files.
     *
     * [shouldContinue] is polled throughout: when it returns false a
     * [java.util.concurrent.CancellationException] is thrown, so a stopped run does not keep
     * hashing a workspace nobody is waiting for.
     */
    fun scanBlocking(
        root: File,
        snapshotCache: WorkspaceSnapshotCache? = cache,
        shouldContinue: () -> Boolean = { true },
        onProgress: (Int) -> Unit = {},
    ): WorkspaceScanResult {
        val startedAt = System.nanoTime()
        // Wall clock at scan start: a digest is only reusable for files written before this
        // instant, which is what makes the incremental path safe under coarse timestamps.
        val scanStartedAtMillis = System.currentTimeMillis()
        val canonicalRoot = runCatching { root.canonicalFile }.getOrElse { root }
        val rootPath = canonicalRoot.toPath()
        val digests = LinkedHashMap<String, String>()
        val visitedDirectories = HashSet<String>()
        val queue = ArrayDeque<File>()
        queue.addLast(canonicalRoot)
        var hashed = 0
        var reused = 0
        var skipped = 0
        var processed = 0

        while (queue.isNotEmpty()) {
            if (!shouldContinue()) throw java.util.concurrent.CancellationException("workspace scan cancelled")
            val directory = queue.removeFirst()
            val directoryKey = runCatching { directory.canonicalPath }.getOrElse { directory.path }
            if (!visitedDirectories.add(directoryKey)) continue
            val children = directory.listFiles() ?: continue
            for (child in children) {
                if (!shouldContinue()) {
                    throw java.util.concurrent.CancellationException("workspace scan cancelled")
                }
                val isLink = runCatching { java.nio.file.Files.isSymbolicLink(child.toPath()) }.getOrDefault(false)
                // A link is never followed: it can loop and it can point outside the workspace.
                if (isLink) continue
                if (child.isDirectory) {
                    if (WorkspaceScanPolicy.isIgnoredDirectoryName(child.name)) {
                        skipped += 1
                        continue
                    }
                    val canonical = runCatching { child.canonicalFile }.getOrNull() ?: continue
                    if (!canonical.toPath().startsWith(rootPath)) {
                        skipped += 1
                        continue
                    }
                    queue.addLast(canonical)
                    continue
                }
                if (!child.isFile) continue
                val relative = relativePath(canonicalRoot, child) ?: continue
                if (!WorkspaceScanPolicy.isTrackedSourceFile(relative)) {
                    skipped += 1
                    continue
                }
                if (snapshotCache != null) {
                    // The resolution reports a hit directly; the map's size cannot, because a
                    // changed file replaces its entry in place.
                    val resolved = snapshotCache.resolve(child, scanStartedAtMillis)
                    if (resolved.reused) reused += 1 else hashed += 1
                    digests[relative] = resolved.digest
                } else {
                    digests[relative] = digest(child)
                    hashed += 1
                }
                processed += 1
                if (processed % PROGRESS_INTERVAL == 0) onProgress(processed)
            }
        }
        onProgress(processed)
        return WorkspaceScanResult(
            digests = digests,
            fileCount = digests.size,
            hashedCount = hashed,
            reusedCount = reused,
            skippedCount = skipped,
            durationMillis = (System.nanoTime() - startedAt) / 1_000_000L,
        )
    }

    /**
     * [scanBlocking] with coroutine cancellation checks.
     *
     * A blocking I/O loop cannot be interrupted by `cancel()` on its own, so the caller's job is
     * polled here; that is what makes "stop" work while a large workspace is being prepared.
     */
    suspend fun scan(
        root: File,
        snapshotCache: WorkspaceSnapshotCache? = cache,
        onProgress: (Int) -> Unit = {},
    ): WorkspaceScanResult {
        val context = currentCoroutineContext()
        return scanBlocking(
            root = root,
            snapshotCache = snapshotCache,
            shouldContinue = {
                // Cooperative: throws as soon as the caller's job is cancelled, and the caller
                // may also have flipped a stop epoch (which cancels that job).
                context.ensureActive()
                true
            },
            onProgress = onProgress,
        )
    }

    /**
     * Copies the tracked source files of [source] into [destination], from a plain (non-suspend)
     * caller. Cancellation is polled through [shouldContinue].
     */
    fun copySourceTreeBlocking(
        source: File,
        destination: File,
        shouldContinue: () -> Boolean = { true },
        onProgress: (Int) -> Unit = {},
    ): Int {
        val canonicalSource = runCatching { source.canonicalFile }.getOrElse { source }
        val sourcePath = canonicalSource.toPath()
        val destinationPath = runCatching { destination.canonicalFile }.getOrElse { destination }.toPath()
        val queue = ArrayDeque<File>()
        queue.addLast(canonicalSource)
        val visited = HashSet<String>()
        var copied = 0
        while (queue.isNotEmpty()) {
            if (!shouldContinue()) throw java.util.concurrent.CancellationException("checkpoint cancelled")
            val directory = queue.removeFirst()
            val key = runCatching { directory.canonicalPath }.getOrElse { directory.path }
            if (!visited.add(key)) continue
            val children = directory.listFiles() ?: continue
            for (child in children) {
                if (!shouldContinue()) {
                    throw java.util.concurrent.CancellationException("checkpoint cancelled")
                }
                val isLink = runCatching { java.nio.file.Files.isSymbolicLink(child.toPath()) }.getOrDefault(false)
                if (isLink) continue
                if (child.isDirectory) {
                    if (WorkspaceScanPolicy.isIgnoredDirectoryName(child.name)) continue
                    val canonical = runCatching { child.canonicalFile }.getOrNull() ?: continue
                    if (!canonical.toPath().startsWith(sourcePath)) continue
                    queue.addLast(canonical)
                    continue
                }
                if (!child.isFile) continue
                val relative = relativePath(canonicalSource, child) ?: continue
                if (!WorkspaceScanPolicy.isTrackedSourceFile(relative)) continue
                val target = File(destination, relative)
                val targetParent = runCatching { (target.parentFile ?: destination).canonicalFile }.getOrNull() ?: continue
                // Refuse to write outside the checkpoint directory.
                if (!targetParent.toPath().startsWith(destinationPath)) continue
                targetParent.mkdirs()
                runCatching { child.copyTo(target, overwrite = true) }
                copied += 1
                if (copied % PROGRESS_INTERVAL == 0) onProgress(copied)
            }
        }
        onProgress(copied)
        return copied
    }

    /**
     * Copies the tracked source files of [source] into [destination].
     *
     * Used for the pre-run checkpoint. Generated artifacts are skipped (they are reproducible and
     * often huge), symlinks are skipped, and cancellation is honoured between files.
     */
    suspend fun copySourceTree(
        source: File,
        destination: File,
        onProgress: (Int) -> Unit = {},
    ): Int {
        val context = currentCoroutineContext()
        return copySourceTreeBlocking(
            source = source,
            destination = destination,
            shouldContinue = {
                context.ensureActive()
                true
            },
            onProgress = onProgress,
        )
    }

    /** Workspace-relative path with forward slashes, or null when [file] is not under [root]. */
    fun relativePath(root: File, file: File): String? {
        val rootPath = runCatching { root.canonicalPath }.getOrElse { root.path }
        val filePath = runCatching { file.canonicalPath }.getOrElse { file.path }
        if (filePath == rootPath) return ""
        val prefix = if (rootPath.endsWith(File.separator)) rootPath else rootPath + File.separator
        if (!filePath.startsWith(prefix)) return null
        return WorkspaceScanPolicy.normalize(filePath.removePrefix(prefix))
    }
}
