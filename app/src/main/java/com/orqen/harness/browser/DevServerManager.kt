package com.orqen.harness.browser

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Localhost Development Server & Project Preview Manager.
 *
 * Strictly uses loopback (`127.0.0.1`) — never exposes project dev servers to
 * public network interfaces.
 */
object DevServerManager {

    val COMMON_DEV_PORTS: List<Int> = listOf(
        5173, 5174, 3000, 3001, 4173, 4200, 4321, 5000, 8000, 8080, 8888,
    )

    fun detectFramework(projectRoot: File?): WebFrameworkKind {
        if (projectRoot == null || !projectRoot.isDirectory) return WebFrameworkKind.UNKNOWN
        val pkgJson = File(projectRoot, "package.json")
        if (pkgJson.isFile) {
            val content = runCatching { pkgJson.readText().lowercase() }.getOrDefault("")
            return when {
                "\"next\"" in content -> WebFrameworkKind.NEXTJS
                "\"nuxt\"" in content -> WebFrameworkKind.NUXT
                "\"astro\"" in content -> WebFrameworkKind.ASTRO
                "\"@angular/core\"" in content -> WebFrameworkKind.ANGULAR
                "\"svelte\"" in content -> WebFrameworkKind.SVELTE
                "\"vue\"" in content -> WebFrameworkKind.VUE
                "\"vite\"" in content -> WebFrameworkKind.VITE
                "\"react\"" in content -> WebFrameworkKind.REACT
                "\"express\"" in content -> WebFrameworkKind.EXPRESS
                else -> WebFrameworkKind.VITE
            }
        }
        val pyProject = File(projectRoot, "pyproject.toml").takeIf(File::isFile)
            ?: File(projectRoot, "requirements.txt").takeIf(File::isFile)
        if (pyProject != null) {
            val content = runCatching { pyProject.readText().lowercase() }.getOrDefault("")
            return when {
                "fastapi" in content -> WebFrameworkKind.FASTAPI
                "django" in content -> WebFrameworkKind.DJANGO
                "flask" in content -> WebFrameworkKind.FLASK
                else -> WebFrameworkKind.UNKNOWN
            }
        }
        if (File(projectRoot, "manage.py").isFile) return WebFrameworkKind.DJANGO
        if (findStaticEntryHtml(projectRoot) != null) return WebFrameworkKind.STATIC_HTML
        return WebFrameworkKind.UNKNOWN
    }

    fun findStaticEntryHtml(projectRoot: File?): String? {
        if (projectRoot == null || !projectRoot.isDirectory) return null
        val candidates = listOf("index.html", "public/index.html", "dist/index.html", "build/index.html", "docs/index.html")
        return candidates.firstOrNull { File(projectRoot, it).isFile }
    }

    suspend fun isLoopbackPortOpen(port: Int, timeoutMs: Int = 180): Boolean = withContext(Dispatchers.IO) {
        if (port !in 1..65535) return@withContext false
        runCatching {
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", port), timeoutMs)
                true
            }
        }.getOrDefault(false)
    }

    suspend fun discoverRunningServers(
        projectId: String,
        projectRoot: File?,
        extraPorts: List<Int> = emptyList(),
    ): List<DevServerInfo> = withContext(Dispatchers.IO) {
        val framework = detectFramework(projectRoot)
        val portsToCheck = (framework.defaultPorts + extraPorts + COMMON_DEV_PORTS).distinct()
        portsToCheck.mapNotNull { port ->
            if (isLoopbackPortOpen(port)) {
                DevServerInfo(
                    projectId = projectId,
                    framework = framework,
                    host = "127.0.0.1",
                    port = port,
                    url = "http://127.0.0.1:$port",
                    reachable = true,
                )
            } else {
                null
            }
        }
    }

    /**
     * Resolves the best preview URL for [projectRoot]:
     * 1) Live loopback dev server if one is already running
     * 2) Static workspace preview `https://orqen.workspace/ws/<index.html>` if present
     */
    suspend fun resolveBestPreviewUrl(projectId: String, projectRoot: File?): String? {
        val running = discoverRunningServers(projectId, projectRoot).firstOrNull()
        if (running != null) return running.url
        val staticRel = findStaticEntryHtml(projectRoot) ?: return null
        return WorkspacePathHandler.buildWorkspaceUrl(staticRel)
    }
}
