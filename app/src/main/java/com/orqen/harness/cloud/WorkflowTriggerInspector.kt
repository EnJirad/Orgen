package com.orqen.harness.cloud

import java.io.File

/**
 * Result of inspecting a repository's `.github/workflows/` directory to determine
 * whether GitHub Actions already auto-builds APKs on `push`, and whether a manual
 * `workflow_dispatch` fallback is permitted.
 */
data class WorkflowTriggerInfo(
    val workflowPath: String,
    val hasPushTrigger: Boolean,
    val hasManualDispatch: Boolean,
    val pushBranches: List<String> = emptyList(),
    val pushBranchesIgnore: List<String> = emptyList(),
    val hasPathFilters: Boolean = false,
    val inspectionSucceeded: Boolean = true,
) {
    /** True when the workflow's `push` trigger covers [branch]. */
    fun matchesBranch(branch: String): Boolean {
        if (!hasPushTrigger) return false
        val target = branch.trim().ifBlank { ProjectRepository.DEFAULT_BRANCH }
        if (pushBranchesIgnore.any { matchesGlob(it, target) }) return false
        if (pushBranches.isEmpty()) return true
        return pushBranches.any { matchesGlob(it, target) }
    }

    /**
     * True when a fresh `git push` on [branch] will automatically queue a workflow run
     * and Orqen MUST wait for that `event=push` run instead of calling `workflow_dispatch`.
     */
    fun shouldReusePushAutoBuild(branch: String, pushed: Boolean): Boolean =
        pushed && inspectionSucceeded && hasPushTrigger && matchesBranch(branch)

    /**
     * True ONLY when manual `workflow_dispatch` is explicitly safe and necessary:
     * - inspection succeeded (never auto-dispatch when workflow triggers could not be verified),
     * - workflow declares `workflow_dispatch`, AND
     * - either nothing new was pushed, or push does not trigger this branch, or path filters exist.
     */
    fun canFallbackToManualDispatch(branch: String, pushed: Boolean): Boolean {
        if (!inspectionSucceeded || !hasManualDispatch) return false
        if (!pushed) return true
        if (!hasPushTrigger || !matchesBranch(branch)) return true
        return hasPathFilters
    }

    private fun matchesGlob(pattern: String, value: String): Boolean {
        val clean = pattern.trim().removeSurrounding("\"").removeSurrounding("'")
        if (clean == "*" || clean == "**") return true
        val regex = buildString {
            append('^')
            for (ch in clean) {
                when (ch) {
                    '*' -> append(".*")
                    '?' -> append('.')
                    '.', '+', '(', ')', '[', ']', '{', '}', '^', '$', '|', '\\' -> append('\\').append(ch)
                    else -> append(ch)
                }
            }
            append('$')
        }
        return Regex(regex).matches(value)
    }
}

object WorkflowTriggerInspector {

    /**
     * Finds an existing Android APK auto-build workflow in [root]`.github/workflows/`,
     * preferring `.github/workflows/android-build.yml` or any existing workflow that
     * builds Android/Gradle/APK on `push`.
     */
    fun findExistingAutoBuildWorkflow(root: File): WorkflowTriggerInfo? {
        val workflowsDir = File(root, ".github/workflows")
        if (!workflowsDir.isDirectory) return null
        val files = workflowsDir.listFiles { file ->
            file.isFile && (file.name.endsWith(".yml", ignoreCase = true) || file.name.endsWith(".yaml", ignoreCase = true))
        }?.sortedBy { it.name }.orEmpty()
        if (files.isEmpty()) return null

        // Check Orqen's standard path first, then any Android/Gradle build workflow.
        val prioritized = files.sortedByDescending { file ->
            when {
                ".github/workflows/${file.name}" == AndroidWorkflowTemplate.WORKFLOW_PATH -> 2
                file.name.contains("android", ignoreCase = true) || file.name.contains("apk", ignoreCase = true) -> 1
                else -> 0
            }
        }

        for (file in prioritized) {
            val content = runCatching { file.readText() }.getOrNull() ?: continue
            val path = ".github/workflows/${file.name}"
            if (path == AndroidWorkflowTemplate.WORKFLOW_PATH || looksLikeAndroidApkWorkflow(content)) {
                return parseYaml(path, content)
            }
        }
        return null
    }

    /**
     * Inspects the repository's active Android workflow (or returns an unverified sentinel
     * when no readable workflow exists, preventing blind `workflow_dispatch`).
     */
    fun inspect(root: File, fallbackPath: String = AndroidWorkflowTemplate.WORKFLOW_PATH): WorkflowTriggerInfo {
        findExistingAutoBuildWorkflow(root)?.let { return it }
        val file = File(root, fallbackPath)
        if (!file.isFile) {
            return WorkflowTriggerInfo(
                workflowPath = fallbackPath,
                hasPushTrigger = false,
                hasManualDispatch = false,
                inspectionSucceeded = false,
            )
        }
        val content = runCatching { file.readText() }.getOrNull()
            ?: return WorkflowTriggerInfo(
                workflowPath = fallbackPath,
                hasPushTrigger = false,
                hasManualDispatch = false,
                inspectionSucceeded = false,
            )
        return parseYaml(fallbackPath, content)
    }

    fun parseYaml(workflowPath: String, yaml: String): WorkflowTriggerInfo {
        val lines = yaml.lines()
        val hasOnKey = lines.any { it.trimStart().startsWith("on:") }
        if (!hasOnKey) {
            return WorkflowTriggerInfo(
                workflowPath = workflowPath,
                hasPushTrigger = false,
                hasManualDispatch = false,
                inspectionSucceeded = false,
            )
        }

        val inlineOnPush = Regex("(?m)^on:\\s*\\[?[^\\n#]*\\bpush\\b").containsMatchIn(yaml)
        val inlineOnDispatch = Regex("(?m)^on:\\s*\\[?[^\\n#]*\\bworkflow_dispatch\\b").containsMatchIn(yaml)
        val blockPush = Regex("(?m)^\\s{2}push:\\s*(#.*)?$").containsMatchIn(yaml) ||
            Regex("(?m)^\\s{2}push:\\s*\\{").containsMatchIn(yaml)
        val blockDispatch = Regex("(?m)^\\s{2}workflow_dispatch:").containsMatchIn(yaml)

        val hasPush = inlineOnPush || blockPush
        val hasDispatch = inlineOnDispatch || blockDispatch

        val pushSection = extractPushBlock(lines)
        val branches = extractListUnderKey(pushSection, "branches")
        val branchesIgnore = extractListUnderKey(pushSection, "branches-ignore")
        val hasPathFilters = pushSection.any { line ->
            val trimmed = line.trimStart()
            trimmed.startsWith("paths:") || trimmed.startsWith("paths-ignore:")
        }

        return WorkflowTriggerInfo(
            workflowPath = workflowPath,
            hasPushTrigger = hasPush,
            hasManualDispatch = hasDispatch,
            pushBranches = branches,
            pushBranchesIgnore = branchesIgnore,
            hasPathFilters = hasPathFilters,
            inspectionSucceeded = true,
        )
    }

    private fun looksLikeAndroidApkWorkflow(yaml: String): Boolean {
        val lower = yaml.lowercase()
        return ("assembledebug" in lower || "assemblerelease" in lower || "gradle" in lower || ".apk" in lower) &&
            ("on:" in lower)
    }

    private fun extractPushBlock(lines: List<String>): List<String> {
        val result = mutableListOf<String>()
        var inOn = false
        var inPush = false
        var pushIndent = -1
        for (raw in lines) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            val indent = raw.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
            if (indent == 0) {
                inOn = trimmed.startsWith("on:")
                inPush = false
                continue
            }
            if (!inOn) continue
            if (!inPush) {
                if (trimmed.startsWith("push:")) {
                    inPush = true
                    pushIndent = indent
                }
            } else {
                if (indent <= pushIndent) {
                    inPush = false
                } else {
                    result += raw
                }
            }
        }
        return result
    }

    private fun extractListUnderKey(section: List<String>, key: String): List<String> {
        val values = mutableListOf<String>()
        var capturing = false
        var keyIndent = -1
        for (raw in section) {
            val trimmed = raw.trim()
            val indent = raw.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
            if (!capturing) {
                if (trimmed.startsWith("$key:")) {
                    val inline = trimmed.substringAfter("$key:").trim()
                    if (inline.startsWith("[") && inline.endsWith("]")) {
                        inline.removeSurrounding("[", "]")
                            .split(',')
                            .map { it.trim().removeSurrounding("\"").removeSurrounding("'") }
                            .filter(String::isNotBlank)
                            .forEach(values::add)
                        return values
                    }
                    capturing = true
                    keyIndent = indent
                }
            } else {
                if (indent <= keyIndent && !trimmed.startsWith("-")) break
                if (trimmed.startsWith("-")) {
                    val item = trimmed.removePrefix("-").trim().removeSurrounding("\"").removeSurrounding("'")
                    if (item.isNotBlank()) values += item
                }
            }
        }
        return values
    }
}
