package com.enjirad.orqen.model

/**
 * The part of a project a change landed in.
 *
 * A finished run is reported area by area instead of as one flat list of files, so the person
 * reading the chat can tell at a glance whether the agent touched the interface, the tests, the
 * documentation or the build setup. Classification is purely path based, which keeps the report
 * readable even when the agent never explained what it did.
 */
enum class WorkArea { INTERFACE, CODE, TESTS, DOCS, BUILD, RESOURCES, NATIVE, CONFIG, OTHER }

data class WorkReportFile(
    val path: String,
    val kind: ChangeStatus = ChangeStatus.MODIFIED,
    val additions: Int = 0,
    val deletions: Int = 0,
) {
    /** File name without directories, for a compact row. */
    val name: String get() = path.substringAfterLast('/')

    /** Directory that holds the file, empty when it sits at the project root. */
    val directory: String get() = path.substringBeforeLast('/', "")
}

data class WorkReportSection(
    val area: WorkArea,
    val files: List<WorkReportFile> = emptyList(),
) {
    val additions: Int get() = files.sumOf { it.additions }
    val deletions: Int get() = files.sumOf { it.deletions }
}

/** A command the agent ran, already trimmed to something that fits a single row. */
data class WorkReportStep(
    val command: String,
    val succeeded: Boolean = true,
)

/**
 * Everything worth telling the user after a run finishes.
 *
 * Built from the pending file changes and the commands the agent executed, so it describes what
 * actually happened on disk rather than restating the steps that already scroll past in the
 * activity list.
 */
data class WorkReport(
    val sections: List<WorkReportSection> = emptyList(),
    val steps: List<WorkReportStep> = emptyList(),
    val durationMillis: Long = 0L,
    val createdAtMillis: Long = System.currentTimeMillis(),
) {
    val files: List<WorkReportFile> get() = sections.flatMap { it.files }
    val fileCount: Int get() = files.size
    val additions: Int get() = files.sumOf { it.additions }
    val deletions: Int get() = files.sumOf { it.deletions }
    val isEmpty: Boolean get() = sections.isEmpty() && steps.isEmpty()
}

object WorkReportBuilder {
    /** Commands happen many times per run; the report keeps a handful of distinct ones. */
    private const val MAX_STEPS = 6
    private const val MAX_COMMAND_CHARS = 120

    fun build(
        changes: List<ChangeItem>,
        commands: List<WorkReportStep> = emptyList(),
        durationMillis: Long = 0L,
        createdAtMillis: Long = System.currentTimeMillis(),
    ): WorkReport {
        val files = changes
            .filterNot { it.accepted == true }
            .map { change ->
                WorkReportFile(
                    path = change.path.replace('\\', '/').trimStart('/'),
                    kind = change.status,
                    additions = change.additions.coerceAtLeast(0),
                    deletions = change.deletions.coerceAtLeast(0),
                )
            }
            .filter { it.path.isNotBlank() }
            .distinctBy { it.path }
            .sortedBy { it.path }

        val sections = files
            .groupBy { areaOf(it.path) }
            .toList()
            .sortedBy { it.first.ordinal }
            .map { (area, areaFiles) -> WorkReportSection(area, areaFiles) }

        return WorkReport(
            sections = sections,
            steps = commands
                .map { it.copy(command = it.command.replace(Regex("\\s+"), " ").trim()) }
                .filter { it.command.isNotBlank() }
                .distinctBy { it.command }
                .take(MAX_STEPS)
                .map { it.copy(command = it.command.take(MAX_COMMAND_CHARS)) },
            durationMillis = durationMillis.coerceAtLeast(0L),
            createdAtMillis = createdAtMillis,
        )
    }

    /** Groups a path into the area a reader would expect to find it under. */
    fun areaOf(path: String): WorkArea {
        val normalized = path.replace('\\', '/').lowercase()
        val name = normalized.substringAfterLast('/')
        return when {
            isTestPath(normalized) -> WorkArea.TESTS
            isDocPath(normalized) -> WorkArea.DOCS
            isBuildPath(normalized, name) -> WorkArea.BUILD
            isNativePath(name) -> WorkArea.NATIVE
            isResourcePath(normalized) -> WorkArea.RESOURCES
            isInterfacePath(normalized) -> WorkArea.INTERFACE
            isConfigPath(normalized, name) -> WorkArea.CONFIG
            isCodePath(name) -> WorkArea.CODE
            else -> WorkArea.OTHER
        }
    }

    private fun isTestPath(path: String): Boolean =
        "/test/" in path || "/tests/" in path || "/androidtest/" in path || "/__tests__/" in path ||
            path.startsWith("test/") || path.startsWith("tests/") ||
            path.substringAfterLast('/').let { name ->
                name.endsWith("test.kt") || name.endsWith("tests.kt") ||
                    name.endsWith("_test.go") || name.endsWith("_test.py") ||
                    name.startsWith("test_") || name.endsWith(".test.ts") || name.endsWith(".test.js") ||
                    name.endsWith(".spec.ts") || name.endsWith(".spec.js") ||
                    name.contains("unittest") || name.endsWith("test.java") || name.endsWith("test.swift")
            }

    private fun isDocPath(path: String): Boolean {
        val name = path.substringAfterLast('/')
        return path.startsWith("docs/") || "/docs/" in path || name.startsWith("readme") ||
            name.startsWith("changelog") || name.startsWith("license") || name.startsWith("attribution") ||
            name.endsWith(".md") || name.endsWith(".mdx") || name.endsWith(".rst") || name.endsWith(".adoc")
    }

    private fun isBuildPath(path: String, name: String): Boolean =
        path.startsWith(".github/workflows/") ||
            name in setOf(
                "build.gradle", "build.gradle.kts", "settings.gradle", "settings.gradle.kts",
                "gradle.properties", "cmakelists.txt", "makefile", "proguard-rules.pro",
                "pubspec.yaml", "package.json", "podfile", "build.yml", "build.yaml",
                "dockerfile", "justfile",
            ) ||
            name.startsWith("build.gradle") || path.startsWith("gradle/wrapper/") ||
            name.endsWith(".pro") || path.startsWith("fastlane/") ||
            path.startsWith("scripts/") || path.startsWith("fdroid/")

    private fun isNativePath(name: String): Boolean =
        name.endsWith(".c") || name.endsWith(".h") || name.endsWith(".cc") || name.endsWith(".cpp") ||
            name.endsWith(".hpp") || name.endsWith(".rs") || name.endsWith(".m") || name.endsWith(".mm") ||
            name.endsWith(".s") || name.endsWith(".asm")

    private fun isResourcePath(path: String): Boolean {
        val name = path.substringAfterLast('/')
        return "/res/" in path || path.startsWith("res/") || "/resources/" in path ||
            path.startsWith("assets/") || "/assets/" in path ||
            name.endsWith(".png") || name.endsWith(".jpg") || name.endsWith(".jpeg") ||
            name.endsWith(".webp") || name.endsWith(".gif") || name.endsWith(".svg") ||
            name.endsWith(".ico") || name.endsWith(".ttf") || name.endsWith(".otf") ||
            name.endsWith(".mp3") || name.endsWith(".mp4") || name.endsWith(".wav")
    }

    private fun isInterfacePath(path: String): Boolean =
        "/ui/" in path || path.startsWith("ui/") || "/compose/" in path || "/screens/" in path ||
            "/components/" in path || "/pages/" in path || "/views/" in path || "/widgets/" in path ||
            path.substringAfterLast('/').let { name ->
                name.endsWith("screen.kt") || name.endsWith("view.kt") || name.endsWith("activity.kt") ||
                    name.endsWith("fragment.kt") || name.endsWith("dialog.kt") || name.endsWith("sheet.kt") ||
                    name.endsWith(".tsx") || name.endsWith(".jsx") || name.endsWith(".vue") || name.endsWith(".svelte") ||
                    name.endsWith(".css") || name.endsWith(".scss")
            }

    private fun isConfigPath(path: String, name: String): Boolean =
        name.endsWith(".json") || name.endsWith(".yml") || name.endsWith(".yaml") ||
            name.endsWith(".toml") || name.endsWith(".ini") || name.endsWith(".cfg") ||
            name.endsWith(".properties") || name.endsWith(".env") ||
            name in setOf(".gitignore", ".gitattributes", ".editorconfig", "gradlew", "gradlew.bat") ||
            path.startsWith(".github/")

    private fun isCodePath(name: String): Boolean =
        name.endsWith(".kt") || name.endsWith(".java") || name.endsWith(".kts") ||
            name.endsWith(".ts") || name.endsWith(".js") || name.endsWith(".mjs") || name.endsWith(".cjs") ||
            name.endsWith(".py") || name.endsWith(".rb") || name.endsWith(".go") || name.endsWith(".dart") ||
            name.endsWith(".swift") || name.endsWith(".cs") || name.endsWith(".php") || name.endsWith(".lua") ||
            name.endsWith(".sh") || name.endsWith(".bash") || name.endsWith(".zsh") ||
            name.endsWith(".sql") || name.endsWith(".html")
}
