package com.enjirad.orqen.intelligence

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Behavioural tests for the native intelligence engine.
 *
 * They answer two questions the feature must never get wrong:
 *  - does optimization keep every fact a model needs (paths, line numbers, code
 *    changes, errors, assertion messages, Unicode text)?
 *  - does the engine ever produce something larger, or claim savings it cannot
 *    support?
 */
class OrqenIntelligenceEngineTest {

    private fun config(
        level: OutputLevel = OutputLevel.BALANCED,
        enabled: Boolean = true,
        dedupe: Boolean = true,
    ) = IntelligenceConfig(
        enabled = enabled,
        level = level,
        deduplicateIdenticalResults = dedupe,
        minBytesToProcess = 0,
    )

    private fun engine(
        level: OutputLevel = OutputLevel.BALANCED,
        enabled: Boolean = true,
        memory: ContextIntelligence = ContextIntelligence(),
        metrics: IntelligenceMetrics = IntelligenceMetrics(),
    ) = OrqenIntelligenceEngine(
        configProvider = { config(level = level, enabled = enabled) },
        memory = memory,
        metrics = metrics,
    )

    private fun bash(command: String): String =
        JSONObject().put("command", command).toString()

    // -----------------------------------------------------------------------
    // level semantics
    // -----------------------------------------------------------------------

    @Test
    fun fullLevelIsAByteIdenticalPassthrough() {
        val output = buildString {
            appendLine("On branch main")
            repeat(80) { appendLine("Changes not staged for commit:") }
            appendLine("nothing to commit, working tree clean")
        }
        val result = engine(level = OutputLevel.FULL).optimize("Bash", bash("git status"), output)
        assertEquals(output, result.text)
        assertEquals(result.originalBytes, result.optimizedBytes)
        assertFalse(result.changed)
    }

    @Test
    fun disabledEngineNeverTouchesOutput() {
        val output = "M a.kt\nM b.kt\nM c.kt\n".repeat(40)
        val result = engine(enabled = false).optimize("Bash", bash("git status"), output)
        assertEquals(output, result.text)
        assertEquals(result.originalBytes, result.optimizedBytes)
    }

    @Test
    fun emptyOutputIsHandledWithoutInventingText() {
        val result = engine().optimize("Bash", bash("git status"), "")
        assertEquals("", result.text)
        assertEquals(0, result.originalBytes)
    }

    @Test
    fun optimizationNeverReturnsSomethingLargerThanTheOriginal() {
        val corpus = listOf(
            "git status" to "M  app/a.kt\n M app/b.kt\n?? new.kt\n",
            "git diff" to "diff --git a/a.kt b/a.kt\nindex 111..222 100644\n--- a/a.kt\n+++ b/a.kt\n@@ -1,2 +1,2 @@\n-old\n+new\n",
            "ls" to "a\nb\nc\n",
            "cat foo.kt" to "fun main() {}\n",
            "./gradlew assembleDebug" to "BUILD SUCCESSFUL in 12s\n",
            "pytest" to "collected 0 items\n",
        )
        val eng = engine()
        for ((command, output) in corpus) {
            val result = eng.optimize("Bash", bash(command), output, toolCallId = "call-$command")
            assertTrue(
                "engine grew output for $command (${result.originalBytes} -> ${result.optimizedBytes})",
                result.optimizedBytes <= result.originalBytes,
            )
            if (result.fallback) {
                assertEquals("fallback must return the original text for $command", output, result.text)
            }
        }
    }

    // -----------------------------------------------------------------------
    // git
    // -----------------------------------------------------------------------

    @Test
    fun gitStatusKeepsEveryPathAndItsStatus() {
        val output = buildString {
            appendLine("On branch feature/orqen")
            appendLine("Changes not staged for commit:")
            appendLine("  (use \"git add <file>...\" to update what will be committed)")
            appendLine("\tmodified:   app/src/main/java/com/enjirad/orqen/MainActivity.kt")
            appendLine("\tmodified:   app/src/main/java/com/enjirad/orqen/ui/OrqenApp.kt")
            appendLine("\tdeleted:    app/src/main/java/com/enjirad/orqen/Legacy.kt")
            appendLine()
            appendLine("Untracked files:")
            appendLine("\tapp/src/main/java/com/enjirad/orqen/intelligence/OrqenIntelligenceEngine.kt")
            appendLine("\tdocs/architecture/OVERVIEW.md")
            appendLine()
            appendLine("no changes added to commit (use \"git add\" and/or \"git commit -a\")")
        }
        val result = engine().optimize("Bash", bash("git status"), output)
        assertTrue("should be condensed", result.changed)
        assertTrue(result.text.contains("feature/orqen"))
        assertTrue(result.text.contains("MainActivity.kt"))
        assertTrue(result.text.contains("OrqenApp.kt"))
        assertTrue(result.text.contains("Legacy.kt"))
        assertTrue(result.text.contains("OrqenIntelligenceEngine.kt"))
        assertTrue(result.text.contains("OVERVIEW.md"))
        assertTrue("deleted file status must survive", result.text.contains("D"))
    }

    @Test
    fun gitStatusCleanTreeIsReportedAsClean() {
        val output = """
            On branch main
            Your branch is up to date with 'origin/main'.

            nothing to commit, working tree clean
        """.trimIndent()
        val result = engine().optimize("Bash", bash("git status"), output)
        assertTrue(result.text.contains("clean"))
        assertTrue(result.text.contains("main"))
    }

    @Test
    fun gitDiffKeepsEveryChangedLineAndFilePath() {
        val output = buildString {
            appendLine("diff --git a/app/src/main/java/com/enjirad/orqen/A.kt b/app/src/main/java/com/enjirad/orqen/A.kt")
            appendLine("index 1234567..89abcde 100644")
            appendLine("--- a/app/src/main/java/com/enjirad/orqen/A.kt")
            appendLine("+++ b/app/src/main/java/com/enjirad/orqen/A.kt")
            appendLine("@@ -10,7 +10,8 @@ class A {")
            appendLine(" val keep = 1")
            appendLine("-val removed = \"gone\"")
            appendLine("+val added = \"brand new\"")
            appendLine("+val second = \"another\"")
            appendLine(" val tail = 2")
        }
        val result = engine().optimize("Bash", bash("git diff"), output)
        assertTrue(result.text.contains("A.kt"))
        assertTrue(result.text.contains("@@ -10,7 +10,8 @@"))
        assertTrue(result.text.contains("-val removed = \"gone\""))
        assertTrue(result.text.contains("+val added = \"brand new\""))
        assertTrue(result.text.contains("+val second = \"another\""))
        assertTrue(result.text.contains("+2"))
    }

    // -----------------------------------------------------------------------
    // builds and tests
    // -----------------------------------------------------------------------

    @Test
    fun gradleFailureKeepsSummaryErrorsAndLocations() {
        val output = buildString {
            repeat(120) { appendLine("> Task :app:compileDebugKotlin") }
            appendLine("e: file:///w/app/src/main/java/A.kt:42:17 Unresolved reference: orqenEngine")
            appendLine("w: file:///w/app/src/main/java/B.kt:7:1 Parameter 'x' is never used")
            appendLine("* What went wrong:")
            appendLine("Execution failed for task ':app:compileDebugKotlin'.")
            appendLine("> Compilation error. See log for more details")
            appendLine("* Try:")
            appendLine("> Run with --stacktrace option to get the stack trace.")
            appendLine("BUILD FAILED in 1m 12s")
        }
        val result = engine().optimize("Bash", bash("./gradlew assembleDebug"), output)
        assertTrue("summary must survive", result.text.contains("BUILD FAILED"))
        assertTrue("compiler error must survive", result.text.contains("Unresolved reference: orqenEngine"))
        assertTrue("source location must survive", result.text.contains("A.kt:42:17"))
        assertTrue(result.text.contains("What went wrong"))
        assertTrue(result.text.contains("Execution failed for task ':app:compileDebugKotlin'"))
        assertTrue("condensed output must be smaller", result.changed)
    }

    @Test
    fun successfulBuildKeepsTheSuccessLine() {
        val output = buildString {
            repeat(200) { appendLine("> Task :app:someTask$it") }
            appendLine("BUILD SUCCESSFUL in 43s")
            appendLine("42 actionable tasks: 42 executed")
        }
        val result = engine().optimize("Bash", bash("./gradlew assembleDebug"), output)
        assertTrue(result.text.contains("BUILD SUCCESSFUL"))
        assertTrue(result.changed)
    }

    @Test
    fun testFailuresKeepAssertionMessagesAndStackFrames() {
        val output = buildString {
            appendLine("> Task :app:testDebugUnitTest")
            repeat(40) { appendLine("com.enjirad.orqen.PassingTest > case$it PASSED") }
            appendLine("com.enjirad.orqen.OrqenIntelligenceEngineTest > keepsEveryPath FAILED")
            appendLine("    java.lang.AssertionError: expected:<3> but was:<2>")
            appendLine("        at com.enjirad.orqen.OrqenIntelligenceEngineTest.keepsEveryPath(Test.kt:88)")
            appendLine("Tests: 2 failed, 40 passed, 42 total")
        }
        val result = engine().optimize("Bash", bash("./gradlew test"), output)
        assertTrue(result.text.contains("AssertionError: expected:<3> but was:<2>"))
        assertTrue(result.text.contains("keepsEveryPath"))
        assertTrue(result.text.contains("Test.kt:88"))
        assertTrue(result.text.contains("2 failed"))
    }

    @Test
    fun pythonTracebackKeepsTheExceptionLine() {
        val output = buildString {
            appendLine("Traceback (most recent call last):")
            repeat(60) { appendLine("  File \"/w/script.py\", line $it, in <module>") }
            appendLine("ValueError: undefined symbol: prqen_engine")
        }
        val result = engine().optimize("Bash", bash("python3 script.py"), output)
        assertTrue(result.text.contains("ValueError: undefined symbol: prqen_engine"))
        assertTrue(result.text.lowercase().contains("traceback"))
    }

    @Test
    fun unicodeAndThaiTextArePreservedExactly() {
        val output = buildString {
            appendLine("diff --git a/docs/TH.md b/docs/TH.md")
            appendLine("--- a/docs/TH.md")
            appendLine("+++ b/docs/TH.md")
            appendLine("@@ -1,1 +1,2 @@")
            appendLine("-ข้อความเดิม")
            appendLine("+ข้อความใหม่ พร้อมตัวเลข ๑๒๓ และอีโมจิ 🚀")
        }
        val result = engine().optimize("Bash", bash("git diff"), output)
        assertTrue(result.text.contains("ข้อความใหม่ พร้อมตัวเลข ๑๒๓ และอีโมจิ 🚀"))
        assertTrue(result.text.contains("-ข้อความเดิม"))
    }

    @Test
    fun unknownToolOutputFallsBackToTheOriginalText() {
        val output = "some unstructured output that no processor understands\n".repeat(30)
        val result = engine().optimize("SomeFutureTool", null, output)
        assertEquals(output, result.text)
        assertTrue(result.fallback)
    }

    // -----------------------------------------------------------------------
    // deduplication and cache lifecycle
    // -----------------------------------------------------------------------

    @Test
    fun anIdenticalResultFromAnotherToolCallIsDeduplicated() {
        val output = "M  app/a.kt\nM  app/b.kt\n".repeat(30)
        val memory = ContextIntelligence()
        val eng = engine(memory = memory)
        val context = TaskContext(role = AgentRole.DEVELOPER, sessionKey = "session-1")

        val first = eng.optimize("Bash", bash("git status"), output, context, toolCallId = "call-1")
        assertFalse(first.deduplicated)

        val second = eng.optimize("Bash", bash("git status"), output, context, toolCallId = "call-2")
        assertTrue(second.deduplicated)
        assertTrue(second.text.contains("duplicate-output"))
        assertTrue("deduplicated stub must be smaller", second.optimizedBytes < second.originalBytes)
    }

    @Test
    fun reSendingTheSameToolCallIsNeverTreatedAsADuplicate() {
        val output = "M  app/a.kt\n".repeat(40)
        val eng = engine()
        val context = TaskContext(role = AgentRole.DEVELOPER, sessionKey = "session-2")
        eng.optimize("Bash", bash("git status"), output, context, toolCallId = "call-x")
        val again = eng.optimize("Bash", bash("git status"), output, context, toolCallId = "call-x")
        assertFalse(again.deduplicated)
    }

    @Test
    fun parallelSessionsNeverSeeEachOthersCache() {
        val output = "M  app/a.kt\n".repeat(40)
        val eng = engine()
        eng.optimize(
            "Bash", bash("git status"), output,
            TaskContext(role = AgentRole.DEVELOPER, sessionKey = "agent-a"), toolCallId = "a-1",
        )
        val otherSession = eng.optimize(
            "Bash", bash("git status"), output,
            TaskContext(role = AgentRole.DEVELOPER, sessionKey = "agent-b"), toolCallId = "b-1",
        )
        assertFalse(otherSession.deduplicated)
    }

    @Test
    fun clearingASessionInvalidatesItsDedupeState() {
        val output = "M  app/a.kt\n".repeat(40)
        val memory = ContextIntelligence()
        val eng = engine(memory = memory)
        val context = TaskContext(role = AgentRole.DEVELOPER, sessionKey = "session-3")
        eng.optimize("Bash", bash("git status"), output, context, toolCallId = "call-1")
        eng.clearSession("session-3")
        val afterClear = eng.optimize("Bash", bash("git status"), output, context, toolCallId = "call-2")
        assertFalse("cache must be invalidated for the cleared session", afterClear.deduplicated)
    }

    @Test
    fun theDedupeCacheStaysBounded() {
        val memory = ContextIntelligence(maxEntries = 8, maxTotalChars = 1_000)
        val context = TaskContext(role = AgentRole.DEVELOPER, sessionKey = "bounded")
        repeat(200) { index ->
            memory.previousIdentical("bounded", "hash-$index", "call-$index")
        }
        assertTrue("cache must stay bounded, was ${memory.size()}", memory.size() <= 8)
    }

    // -----------------------------------------------------------------------
    // measurement honesty
    // -----------------------------------------------------------------------

    @Test
    fun metricsOnlyCountProviderTokensThatWereActuallyReported() {
        val metrics = IntelligenceMetrics()
        val eng = engine(metrics = metrics)
        val output = buildString {
            repeat(80) { appendLine("> Task :app:compileDebugKotlin") }
            appendLine("e: file:///w/A.kt:1:1 Unresolved reference: x")
            appendLine("BUILD FAILED in 3s")
        }
        eng.optimize("Bash", bash("./gradlew assemble"), output)

        val snapshot = metrics.snapshot()
        assertFalse("no usage was reported, so none may be shown", snapshot.hasProviderUsage)
        assertEquals(0L, snapshot.providerReportedInputTokens)
        assertEquals(0L, snapshot.providerReportedOutputTokens)
        assertTrue(snapshot.estimatedOriginalTokens > 0)

        metrics.recordProviderUsage(inputTokens = 1234, outputTokens = 567)
        assertTrue(metrics.snapshot().hasProviderUsage)
        assertEquals(1234L, metrics.snapshot().providerReportedInputTokens)
    }

    @Test
    fun resetClearsEveryCounter() {
        val metrics = IntelligenceMetrics()
        val eng = engine(metrics = metrics)
        eng.optimize("Bash", bash("git status"), "M a.kt\n".repeat(50))
        metrics.recordProviderUsage(10, 20)
        metrics.reset()
        val snapshot = metrics.snapshot()
        assertEquals(0L, snapshot.originalBytes)
        assertEquals(0L, snapshot.estimatedOriginalTokens)
        assertEquals(0L, snapshot.providerReportedInputTokens)
        assertEquals(0L, snapshot.requests)
    }

    @Test
    fun reductionPercentIsBoundedAndNeverNegative() {
        val metrics = IntelligenceMetrics()
        metrics.record(
            OptimizationResult(
                text = "small",
                originalBytes = 100,
                optimizedBytes = 40,
                processorId = "test",
                level = OutputLevel.BALANCED,
            ),
        )
        assertEquals(60.0, metrics.snapshot().reductionPercent, 0.05)
    }

    // -----------------------------------------------------------------------
    // live request rewriting
    // -----------------------------------------------------------------------

    private fun anthropicBody(toolResultText: String): JSONObject {
        val body = JSONObject()
            .put("model", "claude-orqen-test")
            .put("system", "You are Orqen's coding agent.")
            .put("max_tokens", 4096)
            .put("temperature", 0.2)
        val messages = JSONArray()
        messages.put(
            JSONObject().put("role", "assistant").put(
                "content",
                JSONArray().put(
                    JSONObject()
                        .put("type", "tool_use")
                        .put("id", "toolu_1")
                        .put("name", "Bash")
                        .put("input", JSONObject().put("command", "git status")),
                ),
            ),
        )
        messages.put(
            JSONObject().put("role", "user").put(
                "content",
                JSONArray().put(
                    JSONObject()
                        .put("type", "tool_result")
                        .put("tool_use_id", "toolu_1")
                        .put("content", toolResultText),
                ),
            ),
        )
        return body.put("messages", messages)
    }

    @Test
    fun liveRequestsAreRewrittenWithoutTouchingRoutingOrPrompts() {
        val verbose = buildString {
            appendLine("On branch main")
            appendLine("Changes not staged for commit:")
            repeat(30) { appendLine("\tmodified:   app/src/main/java/com/enjirad/orqen/File$it.kt") }
            appendLine("no changes added to commit (use \"git add\" and/or \"git commit -a\")")
        }
        val body = anthropicBody(verbose)
        val optimized = ToolContextOptimizer.optimizeAnthropicRequest(
            body = body,
            sessionKey = "gateway-session",
            role = AgentRole.DEVELOPER,
            engine = engine(),
        )

        assertEquals("claude-orqen-test", optimized.optString("model"))
        assertEquals("You are Orqen's coding agent.", optimized.optString("system"))
        assertEquals(4096, optimized.optInt("max_tokens"))
        assertEquals(0.2, optimized.optDouble("temperature"), 0.0001)

        val rewritten = optimized
            .getJSONArray("messages")
            .getJSONObject(1)
            .getJSONArray("content")
            .getJSONObject(0)
            .optString("content")
        assertTrue("tool result should be condensed", rewritten.length < verbose.length)
        assertTrue(rewritten.contains("File0.kt"))
        assertTrue(rewritten.contains("File29.kt"))
    }

    @Test
    fun imageToolResultsAreLeftExactlyAsTheyWere() {
        val body = JSONObject().put("model", "m")
        val messages = JSONArray()
        messages.put(
            JSONObject().put("role", "assistant").put(
                "content",
                JSONArray().put(
                    JSONObject().put("type", "tool_use").put("id", "t1")
                        .put("name", "Read").put("input", JSONObject().put("file_path", "/a.png")),
                ),
            ),
        )
        messages.put(
            JSONObject().put("role", "user").put(
                "content",
                JSONArray().put(
                    JSONObject().put("type", "tool_result").put("tool_use_id", "t1").put(
                        "content",
                        JSONArray().put(
                            JSONObject().put("type", "image")
                                .put("source", JSONObject().put("type", "base64").put("data", "AAAA")),
                        ),
                    ),
                ),
            ),
        )
        body.put("messages", messages)
        val before = body.toString()
        ToolContextOptimizer.optimizeAnthropicRequest(body, "s", AgentRole.DEVELOPER, engine())
        assertEquals("a request with non-text tool content must be untouched", before, body.toString())
    }

    @Test
    fun aMalformedBodyIsReturnedUnchanged() {
        val body = JSONObject().put("model", "m").put("messages", JSONArray().put(JSONObject().put("role", "user")))
        val before = body.toString()
        ToolContextOptimizer.optimizeAnthropicRequest(body, "s", AgentRole.DEVELOPER, engine())
        assertEquals(before, body.toString())
    }

    // -----------------------------------------------------------------------
    // classification and estimation
    // -----------------------------------------------------------------------

    @Test
    fun commandsAreClassifiedByWhatTheyActuallyAre() {
        assertEquals(CommandKind.GIT_STATUS, CommandClassifier.classifyCommand("git status"))
        assertEquals(CommandKind.GIT_DIFF, CommandClassifier.classifyCommand("git diff --staged"))
        assertEquals(CommandKind.GIT_LOG, CommandClassifier.classifyCommand("git log --oneline"))
        assertEquals(CommandKind.GIT_SHOW, CommandClassifier.classifyCommand("git show HEAD"))
        assertEquals(CommandKind.SEARCH, CommandClassifier.classifyCommand("rg -n \"orqen\" app/"))
        assertEquals(CommandKind.BUILD_GRADLE, CommandClassifier.classifyCommand("./gradlew assembleDebug"))
        assertEquals(CommandKind.TEST, CommandClassifier.classifyCommand("./gradlew testDebugUnitTest"))
        assertEquals(CommandKind.TEST, CommandClassifier.classifyCommand("pytest -q"))
        assertEquals(CommandKind.PYTHON, CommandClassifier.classifyCommand("python3 -c 'print(1)'"))
        assertEquals(CommandKind.BUILD_NODE, CommandClassifier.classifyCommand("npm run build"))
    }

    @Test
    fun tokenEstimationCountsWideCharactersAsWholeTokens() {
        assertTrue(TokenEstimator.estimate("") == 0)
        val ascii = TokenEstimator.estimate("abcd".repeat(25))
        val thai = TokenEstimator.estimate("ก".repeat(100))
        assertTrue("Thai text must not be undercounted", thai > ascii)
        assertTrue(TokenEstimator.METHOD.isNotBlank())
    }
}
