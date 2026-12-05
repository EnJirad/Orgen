package com.orqen.harness.cloud

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CloudBuildEngineTest {
    @get:Rule
    val temporary = TemporaryFolder()

    // --- fixtures ------------------------------------------------------------

    private fun validApk(): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zip.write(byteArrayOf(0x03, 0x00, 0x08, 0x00, 0x00, 0x00))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("classes.dex"))
            zip.write(ByteArray(64))
            zip.closeEntry()
        }
        return output.toByteArray()
    }

    private fun artifactZip(apk: ByteArray, sha: String? = ArtifactExtractor.sha256(apk)): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("orqen-artifacts/app-debug.apk"))
            zip.write(apk)
            zip.closeEntry()
            if (sha != null) {
                zip.putNextEntry(ZipEntry("orqen-artifacts/build-metadata.json"))
                zip.write(JSONObject().put("sha256", sha).put("runNumber", 5).toString().toByteArray())
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }

    private class FakeGit(initialFiles: List<String>) : GitRunner {
        val files = initialFiles.toMutableSet()
        val committed = mutableSetOf<String>()
        private val staged = linkedSetOf<String>()
        var initialized = false
        var commits = 0
        var pushes = 0
        var remote: String? = null
        var head = "0".repeat(39) + "1"

        fun simulateChange(path: String) {
            files += path
        }

        override fun run(
            root: File,
            guestPath: String,
            arguments: List<String>,
            environment: Map<String, String>,
        ): GitCommandResult {
            return when {
                "init" in arguments -> {
                    initialized = true
                    File(root, ".git").mkdirs()
                    ok()
                }
                "symbolic-ref" in arguments -> ok()
                "remote" in arguments && "get-url" in arguments ->
                    remote?.let { GitCommandResult(0, "$it\n") }
                        ?: GitCommandResult(2, "error: no such remote")
                "remote" in arguments && "add" in arguments -> {
                    remote = arguments.last()
                    ok()
                }
                "add" in arguments -> {
                    staged.addAll(files - committed)
                    ok()
                }
                "diff" in arguments -> {
                    val text = staged.joinToString("\u0000")
                    ok(if (text.isEmpty()) "" else "$text\u0000")
                }
                "reset" in arguments -> {
                    staged.remove(arguments.last())
                    ok()
                }
                "commit" in arguments -> {
                    commits++
                    committed.addAll(staged)
                    staged.clear()
                    head = commits.toString().padStart(40, '0')
                    ok()
                }
                "push" in arguments -> {
                    pushes++
                    ok()
                }
                "rev-parse" in arguments -> ok("$head\n")
                else -> ok()
            }
        }

        private fun ok(output: String = "") = GitCommandResult(0, output)
    }

    private open class FakeApi(
        private val runsBySha: Map<String, GitHubWorkflowRun>,
        private val jobsByRun: Map<Long, List<GitHubWorkflowJob>> = emptyMap(),
        private val logsByJob: Map<Long, String> = emptyMap(),
        private val artifactsByRun: Map<Long, List<GitHubArtifact>> = emptyMap(),
        private val artifactBytes: ByteArray = ByteArray(0),
    ) : GitHubApi {
        var downloads = 0
        var tokenSeen: String? = null

        override fun account(token: String): String = "owner"

        override fun createRepository(
            token: String,
            name: String,
            private: Boolean,
            description: String,
        ): GitHubRepositoryInfo = GitHubRepositoryInfo(
            fullName = "owner/$name",
            htmlUrl = "https://github.com/owner/$name",
            cloneUrl = "https://github.com/owner/$name.git",
            defaultBranch = "main",
            private = private,
            ownerLogin = "owner",
        )

        override fun repository(token: String, fullName: String): GitHubRepositoryInfo =
            GitHubRepositoryInfo(fullName, "https://github.com/$fullName", "https://github.com/$fullName.git", "main", true, "owner")

        override fun workflowId(token: String, fullName: String, workflowPath: String): Long = WORKFLOW_ID

        override fun workflowRuns(
            token: String,
            fullName: String,
            workflowId: Long?,
            headSha: String,
        ): List<GitHubWorkflowRun> {
            tokenSeen = token
            return runsBySha[headSha]?.let { listOf(it) }.orEmpty()
        }

        override fun workflowRun(token: String, fullName: String, runId: Long): GitHubWorkflowRun =
            runsBySha.values.first { it.id == runId }

        override fun jobs(token: String, fullName: String, runId: Long): List<GitHubWorkflowJob> =
            jobsByRun[runId].orEmpty()

        override fun jobLog(token: String, fullName: String, jobId: Long): String = logsByJob[jobId].orEmpty()

        override fun artifacts(token: String, fullName: String, runId: Long): List<GitHubArtifact> =
            artifactsByRun[runId].orEmpty()

        override fun downloadArtifact(token: String, downloadUrl: String): ByteArray {
            downloads++
            return artifactBytes
        }
    }

    private fun run(
        id: Long,
        sha: String,
        status: String = "completed",
        conclusion: String? = null,
        runNumber: Int = 5,
    ) = GitHubWorkflowRun(
        id = id,
        workflowId = WORKFLOW_ID,
        runNumber = runNumber,
        headSha = sha,
        status = status,
        conclusion = conclusion,
        htmlUrl = "https://github.com/owner/demo/actions/runs/$id",
    )

    private fun repo(projectId: String = "project-1") = ProjectRepository(
        projectId = projectId,
        fullName = "owner/demo",
        htmlUrl = "https://github.com/owner/demo",
        cloneUrl = "https://github.com/owner/demo.git",
        defaultBranch = "main",
        private = true,
        createdAtMillis = 1L,
    )

    private fun plan() = AndroidBuildPlan(
        modulePath = "app",
        variant = "debug",
        buildTask = ":app:assembleDebug",
        unitTestTask = ":app:testDebugUnitTest",
        apkOutputDir = "app/build/outputs/apk/debug",
        gradleWrapper = true,
    )

    private fun engine(
        api: GitHubApi,
        git: FakeGit,
        store: CloudBuildStore,
        projectId: String = "project-1",
        onProgress: (CloudBuildProgress) -> Unit = {},
    ): CloudBuildEngine {
        var now = 1_000L
        return CloudBuildEngine(
            api = api,
            tokenProvider = object : GitHubTokenProvider {
                override fun token(): String = "test-token"
            },
            store = store,
            publisherFactory = { root, guestPath -> ProjectPublisher(root, guestPath, git) },
            config = CloudBuildConfig(initialPollMs = 1L, maxPollMs = 2L),
            clock = { now += 1_000L; now },
            sleeper = { },
            onProgress = onProgress,
        )
    }

    private fun workspace(): File {
        val root = temporary.newFolder("workspace")
        File(root, "app/src/main/AndroidManifest.xml").apply {
            parentFile?.mkdirs()
            writeText("<manifest />")
        }
        return root
    }

    // --- tests ---------------------------------------------------------------

    @Test
    fun successfulRunDownloadsVerifiesAndPersistsTheApk() = runBlocking {
        val apk = validApk()
        val sha = "0".repeat(39) + "1"
        val api = FakeApi(
            runsBySha = mapOf(sha to run(100L, sha, conclusion = "success")),
            artifactsByRun = mapOf(
                100L to listOf(GitHubArtifact(7L, "orqen-apk-5", apk.size.toLong(), "https://api.github.com/blob")),
            ),
            artifactBytes = artifactZip(apk),
        )
        val git = FakeGit(listOf("app/src/main/Main.kt"))
        val store = CloudBuildStore(InMemoryStorage())
        val outcome = engine(api, git, store).run(
            projectId = "project-1",
            projectName = "Demo",
            repository = repo(),
            root = workspace(),
            guestPath = "/workspace/demo",
            plan = plan(),
            commitMessage = "feat: initial app",
        )
        assertTrue(outcome is CloudBuildOutcome.Success)
        val success = outcome as CloudBuildOutcome.Success
        assertTrue(success.apk.file.isFile)
        assertEquals(ArtifactExtractor.sha256(apk), success.apk.sha256)
        assertEquals(100L, success.record.runId)
        assertEquals(CloudBuildStatus.SUCCEEDED, store.loadRecord("project-1")?.status)
        assertEquals(success.apk.file.absolutePath, store.loadRecord("project-1")?.apkPath)
        assertEquals(1, api.downloads)
        assertEquals("test-token", api.tokenSeen)
        assertTrue(success.apk.file.absolutePath.contains(".orqen/artifacts/apk"))
        assertTrue(File(success.apk.file.parentFile, "build-metadata.json").isFile)
        assertTrue(File(success.apk.file.absolutePath + ".sha256").isFile)
        assertEquals("https://github.com/owner/demo.git", git.remote)
        assertTrue(git.pushes >= 1)
    }

    @Test
    fun failedRunIsRepairedAndTheNewCommitIsBuilt() = runBlocking {
        val apk = validApk()
        val firstSha = "0".repeat(39) + "1"
        val secondSha = "0".repeat(39) + "2"
        val failureLog = "e: file:///github/workspace/app/src/main/Main.kt:12:4 Unresolved reference: nope"
        val api = FakeApi(
            runsBySha = mapOf(
                firstSha to run(100L, firstSha, conclusion = "failure"),
                secondSha to run(200L, secondSha, conclusion = "success", runNumber = 6),
            ),
            jobsByRun = mapOf(
                100L to listOf(GitHubWorkflowJob(1001L, "Build APK", "completed", "failure")),
            ),
            logsByJob = mapOf(1001L to failureLog),
            artifactsByRun = mapOf(
                200L to listOf(GitHubArtifact(7L, "orqen-apk-6", apk.size.toLong(), "https://api.github.com/blob")),
            ),
            artifactBytes = artifactZip(apk),
        )
        val git = FakeGit(listOf("app/src/main/Main.kt"))
        val store = CloudBuildStore(InMemoryStorage())
        var fixerCalls = 0
        val outcome = engine(api, git, store).run(
            projectId = "project-1",
            projectName = "Demo",
            repository = repo(),
            root = workspace(),
            guestPath = "/workspace/demo",
            plan = plan(),
            commitMessage = "feat: initial app",
            fixer = { diagnostics, prompt, attempt ->
                fixerCalls++
                assertTrue(diagnostics.any { it.file == "app/src/main/Main.kt" && it.line == 12 })
                assertTrue(prompt.contains("automated repair attempt 1"))
                git.simulateChange("app/src/main/Main.kt.fixed")
                true
            },
        )
        assertTrue(outcome is CloudBuildOutcome.Success)
        assertEquals(1, fixerCalls)
        assertEquals(2, git.pushes)
        val record = requireNotNull(store.loadRecord("project-1"))
        assertEquals(1, record.repairAttempts.size)
        assertEquals("Unresolved reference: nope", record.repairAttempts.first().diagnostics.first().message)
        assertEquals(200L, record.runId)
    }

    @Test
    fun infrastructureFailuresStopInsteadOfTriggeringRepairs() = runBlocking {
        val sha = "0".repeat(39) + "1"
        val api = FakeApi(
            runsBySha = mapOf(sha to run(100L, sha, conclusion = "failure")),
            jobsByRun = mapOf(100L to listOf(GitHubWorkflowJob(1001L, "Build APK", "completed", "failure"))),
            logsByJob = mapOf(1001L to "API rate limit exceeded for user ID 1."),
        )
        val git = FakeGit(listOf("app/src/main/Main.kt"))
        val store = CloudBuildStore(InMemoryStorage())
        var fixerCalls = 0
        val outcome = engine(api, git, store).run(
            projectId = "project-1",
            projectName = "Demo",
            repository = repo(),
            root = workspace(),
            guestPath = "/workspace/demo",
            plan = plan(),
            commitMessage = "feat: initial app",
            fixer = { _, _, _ -> fixerCalls++; true },
        )
        assertTrue(outcome is CloudBuildOutcome.Failure)
        assertEquals(UnrecoverableBuildReason.EXHAUSTED_QUOTA, (outcome as CloudBuildOutcome.Failure).reason)
        assertEquals(0, fixerCalls)
        assertEquals(CloudBuildStatus.BLOCKED, store.loadRecord("project-1")?.status)
    }

    @Test
    fun repeatedIdenticalFailuresStopTheRepairLoop() = runBlocking {
        val firstSha = "0".repeat(39) + "1"
        val secondSha = "0".repeat(39) + "2"
        val log = "e: file:///github/workspace/app/src/main/Main.kt:5:1 Unresolved reference: same"
        val api = FakeApi(
            runsBySha = mapOf(
                firstSha to run(100L, firstSha, conclusion = "failure"),
                secondSha to run(200L, secondSha, conclusion = "failure", runNumber = 6),
            ),
            jobsByRun = mapOf(
                100L to listOf(GitHubWorkflowJob(1001L, "Build APK", "completed", "failure")),
                200L to listOf(GitHubWorkflowJob(2001L, "Build APK", "completed", "failure")),
            ),
            logsByJob = mapOf(1001L to log, 2001L to log),
        )
        val git = FakeGit(listOf("app/src/main/Main.kt"))
        val store = CloudBuildStore(InMemoryStorage())
        var fixerCalls = 0
        val outcome = engine(api, git, store).run(
            projectId = "project-1",
            projectName = "Demo",
            repository = repo(),
            root = workspace(),
            guestPath = "/workspace/demo",
            plan = plan(),
            commitMessage = "feat: initial app",
            fixer = { _, _, _ ->
                fixerCalls++
                git.simulateChange("Fix$fixerCalls.kt")
                true
            },
        )
        assertTrue(outcome is CloudBuildOutcome.Failure)
        assertEquals(UnrecoverableBuildReason.REPEATED_FAILURE, (outcome as CloudBuildOutcome.Failure).reason)
        assertEquals(1, fixerCalls)
    }

    @Test
    fun artifactVerificationRejectsMismatchedMetadataAndDownloadsTheArtifactOnlyOnce() = runBlocking {
        val apk = validApk()
        val sha = "0".repeat(39) + "1"
        val api = FakeApi(
            runsBySha = mapOf(sha to run(100L, sha, conclusion = "success")),
            artifactsByRun = mapOf(
                100L to listOf(GitHubArtifact(7L, "orqen-apk-5", apk.size.toLong(), "https://api.github.com/blob")),
            ),
            artifactBytes = artifactZip(apk, sha = "0000"),
        )
        val git = FakeGit(listOf("app/src/main/Main.kt"))
        val store = CloudBuildStore(InMemoryStorage())
        val engine = engine(api, git, store)
        val root = workspace()
        val first = engine.run("project-1", "Demo", repo(), root, "/workspace/demo", plan(), "feat: initial app")
        assertTrue(first is CloudBuildOutcome.Failure)

        // A second build with a valid artifact reuses the persisted APK instead of
        // downloading it again.
        val validApi = FakeApi(
            runsBySha = mapOf(sha to run(100L, sha, conclusion = "success")),
            artifactsByRun = mapOf(
                100L to listOf(GitHubArtifact(7L, "orqen-apk-5", apk.size.toLong(), "https://api.github.com/blob")),
            ),
            artifactBytes = artifactZip(apk),
        )
        val second = engine(validApi, git, store).run("project-1", "Demo", repo(), root, "/workspace/demo", plan(), "feat: initial app")
        assertTrue(second is CloudBuildOutcome.Success)
        val third = engine(validApi, git, store).run("project-1", "Demo", repo(), root, "/workspace/demo", plan(), "feat: initial app")
        assertTrue(third is CloudBuildOutcome.Success)
        assertEquals(1, validApi.downloads)
    }

    @Test
    fun repositoryCreationStoresMetadataForTheRightProject() = runBlocking {
        val api = FakeApi(runsBySha = emptyMap())
        val store = CloudBuildStore(InMemoryStorage())
        val engine = engine(api, FakeGit(emptyList()), store, projectId = "project-9")
        val creation = engine.createRepository("project-9", "Demo App", "Demo App", private = true)
        assertTrue(creation is RepositoryCreation.Created)
        assertEquals("owner/Demo-App", (creation as RepositoryCreation.Created).repository.fullName)
        assertEquals("owner/Demo-App", store.loadRepository("project-9")?.fullName)
        assertEquals(null, store.loadRepository("project-8"))
        assertTrue(store.loadRepository("project-9")?.private == true)
    }

    @Test
    fun progressReportsEveryPersistedStage() = runBlocking {
        val apk = validApk()
        val sha = "0".repeat(39) + "1"
        val api = FakeApi(
            runsBySha = mapOf(sha to run(100L, sha, conclusion = "success")),
            artifactsByRun = mapOf(
                100L to listOf(GitHubArtifact(7L, "orqen-apk-5", apk.size.toLong(), "https://api.github.com/blob")),
            ),
            artifactBytes = artifactZip(apk),
        )
        val staged = mutableListOf<CloudBuildStatus>()
        val outcome = engine(api, FakeGit(listOf("app/src/main/Main.kt")), CloudBuildStore(InMemoryStorage())) { progress ->
            staged += progress.status
        }.run("project-1", "Demo", repo(), workspace(), "/workspace/demo", plan(), "feat: initial app")
        assertTrue(outcome is CloudBuildOutcome.Success)
        assertTrue(CloudBuildStatus.PREPARING_REPOSITORY in staged)
        assertTrue(CloudBuildStatus.PUSHING_CHANGES in staged)
        assertTrue(CloudBuildStatus.WAITING_FOR_ACTIONS in staged)
        assertTrue(CloudBuildStatus.BUILDING_APK in staged)
        assertTrue(CloudBuildStatus.DOWNLOADING_APK in staged)
        assertTrue(CloudBuildStatus.SUCCEEDED in staged)
    }

    private class InMemoryStorage : CloudBuildStorage {
        private val values = linkedMapOf<String, String>()
        override fun get(key: String): String? = values[key]
        override fun put(key: String, value: String) {
            values[key] = value
        }

        override fun remove(key: String) {
            values.remove(key)
        }

        override fun keys(): Set<String> = values.keys.toSet()
    }

    companion object {
        private const val WORKFLOW_ID = 10L
    }

    @Test
    fun startsTheWorkflowItselfWhenAPushQueuesNoRun() = runBlocking {
        val apk = validApk()
        val sha = "0".repeat(39) + "1"
        // The workflow only runs on demand, so nothing is queued by the push.
        val runs = mutableMapOf<String, GitHubWorkflowRun>()
        var dispatches = 0
        val api = object : FakeApi(
            runsBySha = runs,
            artifactsByRun = mapOf(
                100L to listOf(GitHubArtifact(7L, "orqen-apk-5", apk.size.toLong(), "https://api.github.com/blob")),
            ),
            artifactBytes = artifactZip(apk),
        ) {
            override fun dispatchWorkflow(token: String, fullName: String, workflowId: Long, ref: String) {
                dispatches++
                runs[sha] = run(100L, sha, conclusion = "success")
            }
        }
        val git = FakeGit(listOf("app/src/main/Main.kt"))
        val store = CloudBuildStore(InMemoryStorage())

        val outcome = engine(api, git, store).run(
            projectId = "project-1",
            projectName = "Demo",
            repository = repo(),
            root = workspace(),
            guestPath = "/workspace/demo",
            plan = plan(),
            commitMessage = "feat: initial app",
        )

        assertTrue(outcome is CloudBuildOutcome.Success)
        assertEquals("The workflow must be dispatched once", 1, dispatches)
    }

    @Test
    fun reportsAMissingWorkflowDispatchTriggerInsteadOfHanging() = runBlocking {
        val sha = "0".repeat(39) + "1"
        val api = object : FakeApi(runsBySha = emptyMap()) {
            override fun dispatchWorkflow(token: String, fullName: String, workflowId: Long, ref: String) {
                throw GitHubApiException(404, "Not Found")
            }
        }
        val git = FakeGit(listOf("app/src/main/Main.kt"))
        val store = CloudBuildStore(InMemoryStorage())

        val outcome = engine(api, git, store).run(
            projectId = "project-1",
            projectName = "Demo",
            repository = repo(),
            root = workspace(),
            guestPath = "/workspace/demo",
            plan = plan(),
            commitMessage = "feat: initial app",
        )

        assertTrue(outcome is CloudBuildOutcome.Failure)
        val failure = outcome as CloudBuildOutcome.Failure
        assertTrue(
            "Expected an explanation about workflow_dispatch, got: ${failure.message}",
            failure.message.contains("workflow_dispatch"),
        )
    }

    @Test
    fun aTransientDispatchFailureStaysEligibleForTheNextAttempt() = runBlocking {
        // Regression: the idempotency marker used to be written BEFORE the dispatch request, so a
        // transient rejection left the commit permanently marked as "already dispatched". Every
        // later retry then polled for a run that was never queued and timed out instead of asking
        // GitHub again.
        val sha = "0".repeat(39) + "1"
        val apk = validApk()
        val runs = mutableMapOf<String, GitHubWorkflowRun>()
        var dispatches = 0
        val api = object : FakeApi(
            runsBySha = runs,
            artifactsByRun = mapOf(
                100L to listOf(GitHubArtifact(7L, "orqen-apk-5", apk.size.toLong(), "https://api.github.com/blob")),
            ),
            artifactBytes = artifactZip(apk),
        ) {
            override fun dispatchWorkflow(token: String, fullName: String, workflowId: Long, ref: String) {
                dispatches++
                if (dispatches == 1) throw GitHubApiException(503, "Service Unavailable")
                runs[sha] = run(100L, sha, conclusion = "success")
            }
        }
        val git = FakeGit(listOf("app/src/main/Main.kt"))
        val store = CloudBuildStore(InMemoryStorage())
        // The same worktree for both attempts: the second one re-reads the workflow file the first
        // attempt installed, which is what makes the manual dispatch fallback eligible.
        val root = workspace()

        val first = engine(api, git, store).run(
            projectId = "project-1",
            projectName = "Demo",
            repository = repo(),
            root = root,
            guestPath = "/workspace/demo",
            plan = plan(),
            commitMessage = "feat: initial app",
        )
        assertTrue("The first attempt must report the dispatch failure", first is CloudBuildOutcome.Failure)
        assertFalse(
            "A dispatch GitHub rejected must not be remembered as already dispatched",
            store.hasDispatched("project-1", git.head),
        )

        val second = engine(api, git, store).run(
            projectId = "project-1",
            projectName = "Demo",
            repository = repo(),
            root = root,
            guestPath = "/workspace/demo",
            plan = plan(),
            commitMessage = "feat: initial app",
        )
        assertTrue("The retry must be able to start the workflow again", second is CloudBuildOutcome.Success)
        assertEquals("The workflow must be dispatched once per attempt", 2, dispatches)
    }
}
