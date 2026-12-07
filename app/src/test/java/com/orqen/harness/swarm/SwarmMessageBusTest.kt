package com.orqen.harness.swarm

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for the bounded agent-to-agent message bus.
 *
 * The bus is the part of a swarm that most easily runs away: every agent can publish, and an
 * unbounded conversation between models can burn a budget without producing anything. Each test
 * here pins one of the ceilings that stops that.
 */
class SwarmMessageBusTest {

    @Test
    fun `accepted messages are kept in publication order with their metadata`() = runBlocking {
        val bus = SwarmMessageBus(runId = "run-1", clock = { 1_000L })

        val result = bus.publish(
            type = SwarmMessageType.TASK_ASSIGNMENT,
            fromMemberId = "lead",
            body = "implement the parser",
            toMemberId = "worker-1",
            taskId = "task-1",
        )

        assertTrue(result is SwarmPublishResult.Accepted)
        val message = (result as SwarmPublishResult.Accepted).message
        assertEquals("run-1", message.runId)
        assertEquals(SwarmMessageType.TASK_ASSIGNMENT, message.type)
        assertEquals("lead", message.fromMemberId)
        assertEquals("worker-1", message.toMemberId)
        assertEquals("task-1", message.taskId)
        assertEquals(1_000L, message.atMillis)
        assertEquals(1, bus.size)
    }

    @Test
    fun `the message ceiling rejects further traffic and reports why`() = runBlocking {
        val bus = SwarmMessageBus(runId = "run-1", maxMessages = 2)

        repeat(2) { index ->
            assertTrue(bus.publish(SwarmMessageType.FINDING, "w1", "note $index") is SwarmPublishResult.Accepted)
        }
        val rejected = bus.publish(SwarmMessageType.FINDING, "w1", "one too many")

        assertTrue(rejected is SwarmPublishResult.Rejected)
        assertEquals(SwarmBusStopReason.MESSAGE_LIMIT, (rejected as SwarmPublishResult.Rejected).reason)
        assertEquals(SwarmBusStopReason.MESSAGE_LIMIT, bus.stop)
        assertEquals(2, bus.size)
    }

    @Test
    fun `an oversized body is truncated and flagged rather than rejected`() = runBlocking {
        val bus = SwarmMessageBus(runId = "run-1", maxBodyChars = 32)

        val result = bus.publish(SwarmMessageType.TASK_PROGRESS, "w1", "x".repeat(200))

        val message = (result as SwarmPublishResult.Accepted).message
        assertEquals(32, message.body.length)
        assertTrue("truncation must be visible to the reader", message.truncated)
    }

    @Test
    fun `the total character budget stops the conversation`() = runBlocking {
        val bus = SwarmMessageBus(runId = "run-1", maxTotalChars = 40, maxBodyChars = 40)

        // The first message fits, so it is stored whole.
        val first = bus.publish(SwarmMessageType.FINDING, "w1", "y".repeat(30))
        assertEquals(30, (first as SwarmPublishResult.Accepted).message.body.length)

        // The second only gets the room that is left, and says so.
        val second = bus.publish(SwarmMessageType.FINDING, "w1", "y".repeat(30))
        val trimmed = (second as SwarmPublishResult.Accepted).message
        assertEquals("only the remaining room is used", 10, trimmed.body.length)
        assertTrue(trimmed.truncated)

        // With no room left the bus refuses instead of growing without bound.
        val rejected = bus.publish(SwarmMessageType.FINDING, "w1", "y".repeat(30))
        assertTrue(rejected is SwarmPublishResult.Rejected)
        assertEquals(SwarmBusStopReason.TOKEN_BUDGET, (rejected as SwarmPublishResult.Rejected).reason)
        assertEquals(40, bus.history().sumOf { it.body.length })
    }

    @Test
    fun `rounds are capped so a handoff loop cannot run for ever`() = runBlocking {
        val bus = SwarmMessageBus(runId = "run-1", maxRounds = 3)

        assertTrue(bus.nextRound())
        assertTrue(bus.nextRound())
        assertFalse("the third round would exceed the ceiling", bus.nextRound())
        assertEquals(SwarmBusStopReason.ROUND_LIMIT, bus.stop)
        // Once closed, publishing is refused instead of silently continuing.
        assertTrue(bus.publish(SwarmMessageType.HANDOFF, "w1", "over to you") is SwarmPublishResult.Rejected)
    }

    @Test
    fun `credentials a worker echoed are redacted before they are stored`() = runBlocking {
        val bus = SwarmMessageBus(runId = "run-1")

        val result = bus.publish(
            SwarmMessageType.FINDING,
            "w1",
            "the client uses api_key=sk-live-abcdef123456 and works",
        )

        val body = (result as SwarmPublishResult.Accepted).message.body
        assertFalse("a key must never survive on the bus", body.contains("sk-live-abcdef123456"))
        assertTrue(body.contains("[redacted]"))
    }

    @Test
    fun `the transcript puts blockers and findings ahead of routine progress`() = runBlocking {
        val bus = SwarmMessageBus(runId = "run-1")

        bus.publish(SwarmMessageType.TASK_PROGRESS, "w1", "still working")
        bus.publish(SwarmMessageType.BLOCKER, "w2", "cannot reach the API")
        bus.publish(SwarmMessageType.FINDING, "w3", "the schema lives in db.sql")

        val transcript = bus.transcript()

        val blockerAt = transcript.indexOf("cannot reach the API")
        val findingAt = transcript.indexOf("the schema lives")
        val progressAt = transcript.indexOf("still working")
        assertTrue(blockerAt in 0 until findingAt)
        assertTrue(findingAt < progressAt)
    }

    @Test
    fun `the transcript is bounded so it can be put in a prompt`() = runBlocking {
        val bus = SwarmMessageBus(runId = "run-1", maxBodyChars = 200)

        repeat(20) { index ->
            bus.publish(SwarmMessageType.TASK_PROGRESS, "w1", "progress line number $index")
        }

        val transcript = bus.transcript(maxChars = 200)
        assertTrue("transcript must respect the ceiling", transcript.length <= 240)
    }

    @Test
    fun `history can be read per task and per type`() = runBlocking {
        val bus = SwarmMessageBus(runId = "run-1")

        bus.publish(SwarmMessageType.TASK_STARTED, "w1", "starting", taskId = "task-1")
        bus.publish(SwarmMessageType.TASK_COMPLETED, "w1", "done", taskId = "task-1")
        bus.publish(SwarmMessageType.FINDING, "w2", "found something", taskId = "task-2")

        assertEquals(2, bus.forTask("task-1").size)
        assertEquals(1, bus.byType(SwarmMessageType.FINDING).size)
        assertEquals(3, bus.history().size)
    }

    @Test
    fun `message types survive a wire round trip and unknown types are rejected`() {
        assertEquals(SwarmMessageType.BLOCKER, SwarmMessageType.fromWire("blocker"))
        assertEquals(SwarmMessageType.BLOCKER, SwarmMessageType.fromWire("  BLOCKER "))
        assertEquals(null, SwarmMessageType.fromWire("chain_of_thought"))
    }
}
