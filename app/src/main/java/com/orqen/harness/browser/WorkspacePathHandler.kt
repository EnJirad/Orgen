package com.orqen.harness.browser

/*
 * Adapted from AndroidHarness (https://github.com/Sanuu7/AndroidHarness)
 * MIT License — Copyright (c) 2026 Sanuu7
 */

import android.net.Uri
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.io.File

/**
 * Serves local project files to Orqen's Universal Browser under the synthetic
 * HTTPS origin `https://orqen.workspace/ws/<relative-path>` via WebView
 * `shouldInterceptRequest`.
 *
 * Security guarantees:
 * - Zero open TCP ports or public network exposure.
 * - Strict path-traversal rejection (`..`, `\`, canonical-path containment check).
 * - Only serves files inside the active project's workspace directory.
 */
class WorkspacePathHandler(
    private val workspaceRootProvider: () -> File?,
) {
    fun intercept(uri: Uri?): WebResourceResponse? {
        if (uri == null) return null
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        if (!uri.host.equals(HOST, ignoreCase = true)) return null
        return handle(uri.path.orEmpty())
    }

    fun handle(path: String): WebResourceResponse {
        val root = workspaceRootProvider()
            ?: return notFound("No active project workspace is open.")
        val rel = sanitizeRelPath(path)
            ?: return notFound("Invalid workspace path: $path")
        val target = resolveSafely(root, rel)
            ?: return notFound("Blocked or missing workspace file: /$rel")
        val file = when {
            !target.exists() -> null
            target.isDirectory -> File(target, "index.html").takeIf { it.isFile }
            target.isFile -> target
            else -> null
        } ?: return notFound("Not found: /$rel")
        val stream = runCatching { file.inputStream() }.getOrNull()
            ?: return notFound("Unable to read: /$rel")
        return WebResourceResponse(mimeFor(file.name), "utf-8", stream)
    }

    companion object {
        const val HOST = "orqen.workspace"
        const val ORIGIN = "https://$HOST"
        const val PATH_PREFIX = "/ws/"

        fun buildWorkspaceUrl(relativePath: String): String? {
            val clean = sanitizeRelPath(relativePath) ?: return null
            return "$ORIGIN$PATH_PREFIX$clean"
        }

        /**
         * Normalizes a request path to a workspace-relative file path and rejects
         * any directory traversal attempt. Returns null when invalid.
         */
        fun sanitizeRelPath(path: String): String? {
            var rel = path.trim().removePrefix("/")
            if (rel == "ws" || rel.startsWith("ws/")) {
                rel = rel.removePrefix("ws").removePrefix("/")
            }
            if (rel.isBlank()) {
                rel = "index.html"
            }
            if (rel.contains('\\')) return null
            val segments = mutableListOf<String>()
            for (seg in rel.split('/')) {
                when (seg) {
                    "", "." -> Unit
                    ".." -> return null
                    else -> segments.add(seg)
                }
            }
            if (segments.isEmpty()) return null
            return segments.joinToString("/")
        }

        fun resolveSafely(root: File, relativePath: String): File? {
            val canonicalRoot = runCatching { root.canonicalFile }.getOrNull() ?: return null
            val candidate = runCatching { File(canonicalRoot, relativePath).canonicalFile }.getOrNull() ?: return null
            val rootPath = canonicalRoot.path.trimEnd(File.separatorChar)
            val candPath = candidate.path
            return if (candPath == rootPath || candPath.startsWith("$rootPath${File.separatorChar}")) {
                candidate
            } else {
                null
            }
        }

        fun mimeFor(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
            "html", "htm" -> "text/html"
            "css" -> "text/css"
            "js", "mjs" -> "application/javascript"
            "json" -> "application/json"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "svg" -> "image/svg+xml"
            "ico" -> "image/x-icon"
            "woff" -> "font/woff"
            "woff2" -> "font/woff2"
            "ttf" -> "font/ttf"
            "txt", "md" -> "text/plain"
            "wasm" -> "application/wasm"
            else -> "application/octet-stream"
        }

        private fun notFound(message: String) = WebResourceResponse(
            "text/plain",
            "utf-8",
            404,
            "Not Found",
            mapOf("Cache-Control" to "no-store"),
            ByteArrayInputStream(message.toByteArray(Charsets.UTF_8)),
        )
    }
}
