package com.orqen.harness.aipass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AiPassSseParserTest {

    @Test
    fun openAiDeltaChunkIsParsed() {
        val line = """data: {"id":"x","model":"aipass-1","choices":[{"delta":{"content":"สวัสดี"},"finish_reason":null}]}"""
        val event = AiPassSseParser.parseLine(line, AiPassWireProtocol.OPENAI_CHAT)
        assertTrue(event is AiPassSseEvent.Delta)
        assertEquals("สวัสดี", (event as AiPassSseEvent.Delta).text)
    }

    @Test
    fun openAiFinishReasonProducesDone() {
        val line = """data: {"choices":[{"delta":{},"finish_reason":"stop"}]}"""
        val event = AiPassSseParser.parseLine(line, AiPassWireProtocol.OPENAI_CHAT)
        assertEquals(AiPassSseEvent.Done("stop"), event)
    }

    @Test
    fun openAiUsageChunkReportsProviderTokens() {
        val line = """data: {"model":"aipass-1","usage":{"prompt_tokens":100,"completion_tokens":40,"prompt_tokens_details":{"cached_tokens":20},"completion_tokens_details":{"reasoning_tokens":5}}}"""
        val event = AiPassSseParser.parseLine(line, AiPassWireProtocol.OPENAI_CHAT)
        assertTrue(event is AiPassSseEvent.Usage)
        val usage = (event as AiPassSseEvent.Usage)
        assertEquals(80L, usage.usage.inputTokens)
        assertEquals(40L, usage.usage.outputTokens)
        assertEquals(5L, usage.usage.reasoningTokens)
        assertEquals(20L, usage.usage.cacheReadTokens)
        assertEquals("aipass-1", usage.model)
    }

    @Test
    fun doneSentinelIsRecognised() {
        assertEquals(AiPassSseEvent.Done(null), AiPassSseParser.parseLine("data: [DONE]", AiPassWireProtocol.OPENAI_CHAT))
    }

    @Test
    fun anthropicContentBlockDeltaIsParsed() {
        val line = """data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"hello"}}"""
        val event = AiPassSseParser.parseLine(line, AiPassWireProtocol.ANTHROPIC_MESSAGES)
        assertTrue(event is AiPassSseEvent.Delta)
        assertEquals("hello", (event as AiPassSseEvent.Delta).text)
    }

    @Test
    fun anthropicMessageStartReportsInputTokens() {
        val line = """data: {"type":"message_start","message":{"model":"claude-aipass","usage":{"input_tokens":321,"output_tokens":1}}}"""
        val event = AiPassSseParser.parseLine(line, AiPassWireProtocol.ANTHROPIC_MESSAGES)
        assertTrue(event is AiPassSseEvent.Usage)
        val usage = event as AiPassSseEvent.Usage
        assertEquals(321L, usage.usage.inputTokens)
        assertEquals("claude-aipass", usage.model)
    }

    @Test
    fun anthropicMessageStopProducesDone() {
        assertEquals(
            AiPassSseEvent.Done("message_stop"),
            AiPassSseParser.parseLine("""data: {"type":"message_stop"}""", AiPassWireProtocol.ANTHROPIC_MESSAGES),
        )
    }

    @Test
    fun providerErrorMessageIsSurfaced() {
        val line = """data: {"error":{"message":"quota exceeded"}}"""
        val event = AiPassSseParser.parseLine(line, AiPassWireProtocol.OPENAI_CHAT)
        assertEquals(AiPassSseEvent.Error("quota exceeded"), event)
    }

    @Test
    fun nonDataLinesAreIgnored() {
        assertEquals(AiPassSseEvent.Ignore, AiPassSseParser.parseLine("event: message_start", AiPassWireProtocol.ANTHROPIC_MESSAGES))
        assertEquals(AiPassSseEvent.Ignore, AiPassSseParser.parseLine(": keep-alive", AiPassWireProtocol.OPENAI_CHAT))
        assertEquals(AiPassSseEvent.Ignore, AiPassSseParser.parseLine("", AiPassWireProtocol.OPENAI_CHAT))
        assertEquals(AiPassSseEvent.Ignore, AiPassSseParser.parseLine("data: not-json", AiPassWireProtocol.OPENAI_CHAT))
    }

    @Test
    fun streamUsageMergeTakesHighestReportedValues() {
        val merged = AiPassStreamUsage(inputTokens = 10, outputTokens = 0)
            .merge(AiPassStreamUsage(inputTokens = 10, outputTokens = 25))
        assertEquals(10L, merged.inputTokens)
        assertEquals(25L, merged.outputTokens)
        assertTrue(!merged.isEmpty)
    }
}
