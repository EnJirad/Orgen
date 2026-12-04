package com.enjirad.orqen.cloud

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectPublisherTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private class FakeGit(private val files: List<String>) : GitRunner {
        val commands = mutableListOf<List<String>>()
        var remote: String? = null
        var initialized = false
        var commits = 0
        var pushes = 0
        var head = "1".repeat(40)
        /** Emulates a repository that has commits this workspace has never seen. */
        var remoteAhead = false
        var rebaseConflict = false
        var pushFailure: String? = null
        private val staged = linkedSetOf<String>()

        override fun run(
            root: File,
            guestPath: String,
            arguments: List<String>,
            environment: Map<String, String>,
        ): GitCommandResult {
            commands += arguments
            return when {
                "init" in arguments -> {
                    initialized = true
                    File(root, ".git").mkdirs()
                    ok()
                }
                "symbolic-ref" in arguments -> ok()
                "remote" in arguments && "get-url" in arguments ->
                    remote?.let { GitCommandResult(0, "$it\n") }
                        ?: GitCommandResult(2, "error: No such remote 'origin'")
                "remote" in arguments && "add" in arguments -> {
                    remote = arguments.last()
                    ok()
                }
                "add" in arguments -> {
                    staged.addAll(files)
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
                    head = (head.last() + 1).toString().repeat(40)
                    ok()
                }
                "push" in arguments -> {
                    val failure = pushFailure
                    if (failure != null) {
                        GitCommandResult(1, failure)
                    } else {
                        pushes++
                        ok()
                    }
                }
                "merge-base" in arguments -> if (remoteAhead) GitCommandResult(1, "") else ok()
                "rebase" in arguments && "--abort" in arguments -> ok()
                "rebase" in arguments -> if (rebaseConflict) {
                    GitCommandResult(1, "CONFLICT (content): Merge conflict in app/build.gradle.kts")
                } else {
                    ok()
                }
                "rev-parse" in arguments -> ok("$head\n")
                "status" in arguments -> ok("")
                else -> ok()
            }
        }

        private fun ok(output: String = "") = GitCommandResult(0, output)
    }

    @Test
    fun initialisesRepositoryConfiguresOriginAndPushesToMainWithoutForce() = kotlinx.coroutines.runBlocking {
        val root = temporary.newFolder("workspace")
        val git = FakeGit(listOf("app/src/main/Main.kt"))
        val publisher = ProjectPublisher(root, "/workspace/demo", git)

        publisher.prepareRepository("https://github.com/owner/demo.git", "main", "workflow")
        val (sha, changed) = publisher.publish("feat: build the app", "main")

        assertTrue(git.initialized)
        assertEquals("https://github.com/owner/demo.git", git.remote)
        assertTrue(changed)
        assertEquals(1, git.commits)
        assertEquals(sha, git.head)
        val push = git.commands.last { "push" in it }
        assertEquals(listOf("push", "origin", "HEAD:refs/heads/main"), push)
        assertTrue(push.none { it == "-f" || it == "--force" || it == "--force-with-lease" })
        val commit = git.commands.last { "commit" in it }
        assertTrue(commit.contains("user.name=Orqen") || commit.contains("-c"))
        assertTrue(File(root, AndroidWorkflowTemplate.WORKFLOW_PATH).readText() == "workflow")
        assertTrue(File(root, ".gitignore").readText().contains(".orqen/artifacts/"))
    }

    @Test
    fun excludesGeneratedApksBuildOutputsAndCredentialsFromTheCommit() = kotlinx.coroutines.runBlocking {
        val root = temporary.newFolder("workspace")
        val git = FakeGit(
            listOf(
                "app/src/main/Main.kt",
                "build/intermediates/classes.jar",
                "app/build/outputs/apk/debug/app-debug.apk",
                ".orqen/artifacts/apk/app-debug.apk",
                "release.jks",
                "local.properties",
                ".env",
                "app/src/main/Other.kt",
            ),
        )
        val publisher = ProjectPublisher(root, "/workspace/demo", git)
        publisher.prepareRepository("https://github.com/owner/demo.git", "main", "workflow")
        publisher.publish("feat: build", "main")

        val resets = git.commands.filter { "reset" in it }.map { it.last() }
        assertTrue("app/build/outputs/apk/debug/app-debug.apk" in resets)
        assertTrue(".orqen/artifacts/apk/app-debug.apk" in resets)
        assertTrue("release.jks" in resets)
        assertTrue("local.properties" in resets)
        assertTrue(".env" in resets)
        assertFalse("app/src/main/Main.kt" in resets)
        assertEquals(1, git.commits)
    }

    @Test
    fun makesNoCommitWhenNothingChangedButStillPushes() = kotlinx.coroutines.runBlocking {
        val root = temporary.newFolder("workspace")
        val git = FakeGit(emptyList())
        val publisher = ProjectPublisher(root, "/workspace/demo", git)
        publisher.prepareRepository("https://github.com/owner/demo.git", "main", "workflow")

        val (_, changed) = publisher.publish("no-op", "main")

        assertFalse(changed)
        assertEquals(0, git.commits)
        assertEquals(1, git.pushes)
    }

    @Test
    fun refusesToRetargetAnExistingDifferentOrigin() = kotlinx.coroutines.runBlocking {
        val root = temporary.newFolder("workspace")
        val git = FakeGit(emptyList())
        git.remote = "https://github.com/someone/else.git"
        val publisher = ProjectPublisher(root, "/workspace/demo", git)

        val error = runCatching {
            kotlinx.coroutines.runBlocking {
                publisher.prepareRepository("https://github.com/owner/demo.git", "main", "workflow")
            }
        }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
    }

    @Test
    fun acceptsAnExistingMatchingOrigin() = kotlinx.coroutines.runBlocking {
        val root = temporary.newFolder("workspace")
        val git = FakeGit(listOf("Main.kt"))
        git.remote = "https://github.com/owner/demo.git"
        val publisher = ProjectPublisher(root, "/workspace/demo", git)

        publisher.prepareRepository("https://github.com/owner/demo.git", "main", "workflow")

        assertTrue(git.commands.none { "add" in it && "remote" in it })
        assertEquals("https://github.com/owner/demo.git", publisher.remoteUrl())
    }

    @Test
    fun reportsWorkingTreeStateOnlyForGitRepositories() = kotlinx.coroutines.runBlocking {
        val root = temporary.newFolder("workspace")
        val git = FakeGit(emptyList())
        val publisher = ProjectPublisher(root, "/workspace/demo", git)
        assertFalse(publisher.hasUncommittedChanges())

        File(root, ".git").mkdirs()
        assertFalse(publisher.hasUncommittedChanges())
        assertEquals("1".repeat(40), publisher.currentHead())
    }

    @Test
    fun keepsAnExistingWorkflowItDidNotGenerateWhenItCanStartABuild() = kotlinx.coroutines.runBlocking {
        val root = temporary.newFolder("workspace")
        val workflow = File(root, AndroidWorkflowTemplate.WORKFLOW_PATH)
        workflow.parentFile?.mkdirs()
        val existing = """
            name: Android Build
            on:
              push:
                branches: [ main ]
        """.trimIndent()
        workflow.writeText(existing)

        val git = FakeGit(listOf("app/src/main/Main.kt"))
        val publisher = ProjectPublisher(root, "/workspace/demo", git)
        publisher.prepareRepository("https://github.com/owner/demo.git", "main", "name: Generated by Orqen")

        assertEquals("The repository's own workflow must be preserved", existing, workflow.readText())
    }

    @Test
    fun refusesAnExistingWorkflowThatCanNeverStart() = kotlinx.coroutines.runBlocking {
        val root = temporary.newFolder("workspace")
        val workflow = File(root, AndroidWorkflowTemplate.WORKFLOW_PATH)
        workflow.parentFile?.mkdirs()
        workflow.writeText(
            """
            name: Release
            on:
              pull_request:
            """.trimIndent(),
        )

        val git = FakeGit(listOf("app/src/main/Main.kt"))
        val publisher = ProjectPublisher(root, "/workspace/demo", git)
        val error = runCatching {
            publisher.prepareRepository("https://github.com/owner/demo.git", "main", "name: Generated by Orqen")
        }.exceptionOrNull()

        assertTrue("Expected a refusal", error is IllegalStateException)
        assertTrue(
            "The message must explain the missing trigger",
            error?.message.orEmpty().contains("workflow_dispatch"),
        )
    }

    @Test
    fun rebasesOntoRemoteCommitsBeforePushing() = kotlinx.coroutines.runBlocking {
        val root = temporary.newFolder("workspace")
        val git = FakeGit(listOf("app/src/main/Main.kt")).apply { remoteAhead = true }
        val publisher = ProjectPublisher(root, "/workspace/demo", git)

        publisher.prepareRepository("https://github.com/owner/demo.git", "main", "name: Generated by Orqen")
        publisher.publish("Build the project", "main")

        assertTrue("Expected a fetch", git.commands.any { "fetch" in it })
        assertTrue("Expected a rebase", git.commands.any { "rebase" in it && "--abort" !in it })
        assertEquals(1, git.pushes)
    }

    @Test
    fun stopsInsteadOfOverwritingWhenTheRebaseConflicts() = kotlinx.coroutines.runBlocking {
        val root = temporary.newFolder("workspace")
        val git = FakeGit(listOf("app/src/main/Main.kt")).apply {
            remoteAhead = true
            rebaseConflict = true
        }
        val publisher = ProjectPublisher(root, "/workspace/demo", git)

        publisher.prepareRepository("https://github.com/owner/demo.git", "main", "name: Generated by Orqen")
        val error = runCatching { publisher.publish("Build the project", "main") }.exceptionOrNull()

        assertTrue(error is IllegalStateException)
        assertTrue("The rebase must be aborted", git.commands.any { "rebase" in it && "--abort" in it })
        assertEquals("A conflicting push must not happen", 0, git.pushes)
    }

    @Test
    fun explainsThatAWorkflowFileNeedsTheWorkflowPermission() = kotlinx.coroutines.runBlocking {
        val root = temporary.newFolder("workspace")
        val git = FakeGit(listOf("app/src/main/Main.kt")).apply {
            pushFailure = "remote: refusing to allow a Personal Access Token to create or update workflow"
        }
        val publisher = ProjectPublisher(root, "/workspace/demo", git)

        publisher.prepareRepository("https://github.com/owner/demo.git", "main", "name: Generated by Orqen")
        val error = runCatching { publisher.publish("Build the project", "main") }.exceptionOrNull()

        val message = error?.message.orEmpty()
        assertTrue("Expected an actionable message, got: $message", message.contains("Workflows"))
    }
}
