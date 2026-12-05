package com.orqen.harness.cloud

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class AutoBuildReuseTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class MemoryStorage : CloudBuildStorage {
        private val data = linkedMapOf<String, String>()
        override fun get(key: String): String? = data[key]
        override fun put(key: String, value: String) { data[key] = value }
        override fun remove(key: String) { data.remove(key) }
        override fun keys(): Set<String> = data.keys.toSet()
    }

    private fun fakeApkZipBytes(): ByteArray {
        val apkBytes = ByteArrayOutputStream().use { apkOut ->
            ZipOutputStream(apkOut).use { zip ->
                zip.putNextEntry(ZipEntry("AndroidManifest.xml"))
                zip.write("<manifest/>".toByteArray())
                zip.closeEntry()
            }
            apkOut.toByteArray()
        }
        return ByteArrayOutputStream().use { outer ->
            ZipOutputStream(outer).use { zip ->
                zip.putNextEntry(ZipEntry("app-debug.apk"))
                zip.write(apkBytes)
                zip.closeEntry()
            }
            outer.toByteArray()
        }
    }

    private fun testPlan() = AndroidBuildPlan(
        modulePath = "app",
        variant = "debug",
        buildTask = ":app:assembleDebug",
        unitTestTask = ":app:testDebugUnitTest",
        apkOutputDir = "app/build/outputs/apk/debug",
        gradleWrapper = true,
    )

    private fun androidWorkspace(existingWorkflowName: String? = null, workflowYaml: String? = null): File {
        val dir = tempFolder.newFolder()
        File(dir, "settings.gradle.kts").writeText("rootProject.name = \"Demo\"\ninclude(\":app\")\n")
        File(dir, "app/build.gradle.kts").apply {
            parentFile?.mkdirs()
            writeText("plugins { id(\"com.android.application\") }\nandroid { namespace = \"com.demo\" }\n")
        }
        if (existingWorkflowName != null && workflowYaml != null) {
            File(dir, ".github/workflows/$existingWorkflowName").apply {
                parentFile?.mkdirs()
                writeText(workflowYaml)
            }
        }
        return dir
    }

    private fun fakeGit(shas: List<String>): GitRunner {
        var pushIndex = 0
        var staged = true
        return GitRunner { _, _, args, _ ->
            when {
                args.firstOrNull() == "init" -> GitCommandResult(0, "")
                args.take(2) == listOf("remote", "get-url") -> GitCommandResult(1, "")
                args.take(2) == listOf("remote", "add") -> GitCommandResult(0, "")
                args.firstOrNull() == "add" -> GitCommandResult(0, "")
                args.take(2) == listOf("diff", "--cached") -> {
                    if (staged) GitCommandResult(0, "app/src/Main.kt\u0000") else GitCommandResult(0, "")
                }
                args.contains("commit") -> GitCommandResult(0, "[main] commit")
                args.firstOrNull() == "fetch" -> GitCommandResult(1, "offline")
                args.firstOrNull() == "push" -> {
                    if (pushIndex < shas.lastIndex) pushIndex++
                    staged = true
                    GitCommandResult(0, "ok")
                }
                args.take(2) == listOf("rev-parse", "HEAD") -> GitCommandResult(0, shas[pushIndex])
                else -> GitCommandResult(0, "")
            }
        }
    }

    private class DelayedAutoBuildApi(
        private val workflowPath: String,
        private val runProvider: (sha: String, pollCount: Int) -> List<GitHubWorkflowRun>,
        private val jobsByRun: Map<Long, List<GitHubWorkflowJob>> = emptyMap(),
        private val logsByJob: Map<Long, String> = emptyMap(),
        private val artifactBytes: ByteArray = ByteArray(0),
    ) : GitHubApi {
        var dispatchCalls = 0
        private val pollsBySha = mutableMapOf<String, Int>()

        override fun account(token: String) = "tester"
        override fun createRepository(token: String, name: String, private: Boolean, description: String) =
            error("unused")
        override fun repository(token: String, fullName: String) = null
        override fun workflowId(token: String, fullName: String, workflowPath: String): Long? =
            if (workflowPath == this.workflowPath) 77L else null

        override fun workflowRuns(token: String, fullName: String, workflowId: Long?, headSha: String): List<GitHubWorkflowRun> {
            val count = (pollsBySha[headSha] ?: 0) + 1
            pollsBySha[headSha] = count
            return runProvider(headSha, count)
        }

        override fun workflowRun(token: String, fullName: String, runId: Long): GitHubWorkflowRun =
            error("unused")

        override fun jobs(token: String, fullName: String, runId: Long): List<GitHubWorkflowJob> =
            jobsByRun[runId].orEmpty()

        override fun jobLog(token: String, fullName: String, jobId: Long): String =
            logsByJob[jobId].orEmpty()

        override fun artifacts(token: String, fullName: String, runId: Long): List<GitHubArtifact> =
            listOf(GitHubArtifact(id = runId + 10, name = "orqen-debug-apk", sizeInBytes = artifactBytes.size.toLong(), archiveDownloadUrl = "https://example.invalid/art"))

        override fun downloadArtifact(token: String, downloadUrl: String): ByteArray = artifactBytes

        override fun dispatchWorkflow(token: String, fullName: String, workflowId: Long, ref: String) {
            dispatchCalls++
        }
    }

    @Test
    fun delayedPushAutoBuildIsReusedWithoutDuplicateWorkflowDispatch() = runBlocking {
        val sha = "a".repeat(40)
        val root = androidWorkspace(
            existingWorkflowName = "android.yml",
            workflowYaml = """
                name: Android CI
                on:
                  push:
                    branches: [main]
                  workflow_dispatch:
                jobs:
                  build:
                    runs-on: ubuntu-latest
                    steps:
                      - run: ./gradlew assembleDebug
            """.trimIndent(),
        )
        val api = DelayedAutoBuildApi(
            workflowPath = ".github/workflows/android.yml",
            runProvider = { requestedSha, pollCount ->
                // Simulate GitHub delay: first 3 polls return nothing, 4th poll returns event=push run
                if (pollCount < 4) emptyList()
                else listOf(
                    GitHubWorkflowRun(
                        id = 501L,
                        workflowId = 77L,
                        runNumber = 12,
                        headSha = requestedSha,
                        status = "completed",
                        conclusion = "success",
                        htmlUrl = "https://github.com/demo/app/actions/runs/501",
                        event = "push",
                    ),
                )
            },
            artifactBytes = fakeApkZipBytes(),
        )
        val store = CloudBuildStore(MemoryStorage())
        var now = 1_000L
        val engine = CloudBuildEngine(
            api = api,
            tokenProvider = object : GitHubTokenProvider { override fun token() = "tok" },
            store = store,
            publisherFactory = { r, g -> ProjectPublisher(r, g, fakeGit(listOf(sha, sha))) },
            config = CloudBuildConfig(initialPollMs = 10L, maxPollMs = 20L, runDiscoveryGraceMs = 50L, workflowDiscoveryTimeoutMs = 500L),
            clock = { now },
            sleeper = { ms -> now += ms },
        )

        val outcome = engine.run(
            projectId = "proj-1",
            projectName = "Demo",
            repository = ProjectRepository("proj-1", "demo/app", "https://github.com/demo/app", "https://github.com/demo/app.git"),
            root = root,
            guestPath = "/workspace/demo",
            plan = testPlan(),
            commitMessage = "feat: demo",
            taskId = "task-100",
            chatId = "chat-1",
        )

        assertTrue(outcome is CloudBuildOutcome.Success)
        assertEquals("Must NEVER call workflow_dispatch when push auto-build exists", 0, api.dispatchCalls)
        // Must NOT have created a duplicate android-build.yml alongside existing android.yml
        assertFalse(File(root, AndroidWorkflowTemplate.WORKFLOW_PATH).exists())
        val saved = store.loadRecord("proj-1")
        assertNotNull(saved)
        assertEquals("task-100", saved!!.taskId)
        assertEquals("main", saved.branch)
        assertEquals(501L, saved.runId)
        assertEquals(sha, saved.headSha)
    }

    @Test
    fun failedBuildAutoFixPushesNewCommitAndReusesPushRunWithoutDispatch() = runBlocking {
        val sha1 = "1".repeat(40)
        val sha2 = "2".repeat(40)
        val root = androidWorkspace(
            existingWorkflowName = "android-build.yml",
            workflowYaml = """
                name: Android Build
                on:
                  push:
                    branches: [main]
                  workflow_dispatch:
                jobs:
                  build:
                    steps:
                      - run: ./gradlew assembleDebug
            """.trimIndent(),
        )
        val api = DelayedAutoBuildApi(
            workflowPath = ".github/workflows/android-build.yml",
            runProvider = { requestedSha, _ ->
                when (requestedSha) {
                    sha1 -> listOf(
                        GitHubWorkflowRun(
                            id = 601L, workflowId = 77L, runNumber = 1, headSha = sha1,
                            status = "completed", conclusion = "failure",
                            htmlUrl = "https://github.com/demo/app/actions/runs/601", event = "push",
                        ),
                    )
                    sha2 -> listOf(
                        GitHubWorkflowRun(
                            id = 602L, workflowId = 77L, runNumber = 2, headSha = sha2,
                            status = "completed", conclusion = "success",
                            htmlUrl = "https://github.com/demo/app/actions/runs/602", event = "push",
                        ),
                    )
                    else -> emptyList()
                }
            },
            jobsByRun = mapOf(601L to listOf(GitHubWorkflowJob(9001L, "Build", "completed", "failure"))),
            logsByJob = mapOf(9001L to "e: file:///workspace/app/src/Main.kt:12:5 Unresolved reference: foo"),
            artifactBytes = fakeApkZipBytes(),
        )
        val store = CloudBuildStore(MemoryStorage())
        var now = 1_000L
        var fixerCalls = 0
        val engine = CloudBuildEngine(
            api = api,
            tokenProvider = object : GitHubTokenProvider { override fun token() = "tok" },
            store = store,
            publisherFactory = { r, g -> ProjectPublisher(r, g, fakeGit(listOf(sha1, sha1, sha2))) },
            config = CloudBuildConfig(initialPollMs = 10L, maxPollMs = 20L, runDiscoveryGraceMs = 50L, workflowDiscoveryTimeoutMs = 200L),
            clock = { now },
            sleeper = { ms -> now += ms },
        )

        val outcome = engine.run(
            projectId = "proj-2",
            projectName = "Demo",
            repository = ProjectRepository("proj-2", "demo/app", "https://github.com/demo/app", "https://github.com/demo/app.git"),
            root = root,
            guestPath = "/workspace/demo",
            plan = testPlan(),
            commitMessage = "feat: initial",
            taskId = "task-fix-1",
            fixer = { _, _, _ -> fixerCalls++; true },
        )

        assertTrue(outcome is CloudBuildOutcome.Success)
        assertEquals(1, fixerCalls)
        assertEquals("Auto-fix push MUST reuse event=push without workflow_dispatch", 0, api.dispatchCalls)
        val saved = store.loadRecord("proj-2")!!
        assertEquals(sha2, saved.headSha)
        assertEquals(602L, saved.runId)
        assertEquals(1, saved.repairAttempts.size)
    }

    @Test
    fun workflowTriggerInspectorRespectsBranchesPathsAndUnreadableSafety() {
        val branchFiltered = WorkflowTriggerInspector.parseYaml(
            ".github/workflows/ci.yml",
            """
                on:
                  push:
                    branches:
                      - release/*
                  workflow_dispatch:
            """.trimIndent(),
        )
        assertTrue(branchFiltered.matchesBranch("release/1.0"))
        assertFalse(branchFiltered.matchesBranch("main"))
        assertFalse(branchFiltered.shouldReusePushAutoBuild("main", pushed = true))
        assertTrue(branchFiltered.canFallbackToManualDispatch("main", pushed = true))

        val unverified = WorkflowTriggerInspector.parseYaml(
            ".github/workflows/broken.yml",
            "name: Broken without trigger",
        )
        assertFalse(unverified.inspectionSucceeded)
        assertFalse("Unverified workflow must NEVER allow automatic dispatch", unverified.canFallbackToManualDispatch("main", pushed = true))

        val store = CloudBuildStore(MemoryStorage())
        assertFalse(store.hasDispatched("proj-x", "abc123"))
        store.markDispatched("proj-x", "abc123")
        assertTrue(store.hasDispatched("proj-x", "abc123"))
    }

    @Test
    fun syncLatestRunRecoversStaleFailedBuildToLatestSucceededApk() = runBlocking {
        val root = androidWorkspace(
            existingWorkflowName = "android-build.yml",
            workflowYaml = "on:\n  push:\n    branches: [main]\njobs:\n  build:\n    steps:\n      - run: ./gradlew assembleDebug\n",
        )
        val store = CloudBuildStore(MemoryStorage())
        // Simulate a build that got stuck as FAILED after cancelling or updating the app mid-build (#41)
        store.saveRecord(
            CloudBuildRecord(
                projectId = "proj-sync",
                status = CloudBuildStatus.FAILED,
                runId = 410L,
                runNumber = 41,
                headSha = "cd01107",
                message = "Interrupted",
                updatedAtMillis = 1_000L,
            ),
        )
        val apkZip = fakeApkZipBytes()
        val api = object : GitHubApi {
            override fun account(token: String) = "tester"
            override fun createRepository(token: String, name: String, private: Boolean, description: String) = error("unused")
            override fun repository(token: String, fullName: String) = null
            override fun workflowId(token: String, fullName: String, workflowPath: String) = 77L
            override fun workflowRuns(token: String, fullName: String, workflowId: Long?, headSha: String) = emptyList<GitHubWorkflowRun>()
            override fun latestWorkflowRuns(token: String, fullName: String, workflowId: Long?, branch: String?) = listOf(
                GitHubWorkflowRun(
                    id = 470L,
                    workflowId = 77L,
                    runNumber = 47,
                    headSha = "9a0af09",
                    status = "completed",
                    conclusion = "success",
                    htmlUrl = "https://github.com/demo/app/actions/runs/470",
                    event = "push",
                ),
            )
            override fun workflowRun(token: String, fullName: String, runId: Long) = error("unused")
            override fun jobs(token: String, fullName: String, runId: Long) = emptyList<GitHubWorkflowJob>()
            override fun jobLog(token: String, fullName: String, jobId: Long) = ""
            override fun artifacts(token: String, fullName: String, runId: Long) = listOf(
                GitHubArtifact(id = 99L, name = "orqen-debug-apk", sizeInBytes = apkZip.size.toLong(), archiveDownloadUrl = "https://example.invalid/art"),
            )
            override fun downloadArtifact(token: String, downloadUrl: String) = apkZip
        }
        val engine = CloudBuildEngine(
            api = api,
            tokenProvider = object : GitHubTokenProvider { override fun token() = "tok" },
            store = store,
            publisherFactory = { r, g -> ProjectPublisher(r, g, fakeGit(listOf("9a0af09"))) },
        )

        val synced = engine.syncLatestRun(
            projectId = "proj-sync",
            repository = ProjectRepository("proj-sync", "demo/app", "https://github.com/demo/app", "https://github.com/demo/app.git"),
            root = root,
        )
        assertNotNull(synced)
        assertEquals(CloudBuildStatus.SUCCEEDED, synced!!.status)
        assertEquals(470L, synced.runId)
        assertEquals(47, synced.runNumber)
        assertEquals("9a0af09", synced.headSha)
        assertNotNull(synced.apkPath)
        assertTrue(File(synced.apkPath!!).isFile)
    }
}
