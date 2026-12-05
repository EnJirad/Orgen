package com.orqen.harness.aipass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The AiPASS web bridge types into the live AiPASS page and reads the finished answer back.
 * These tests pin the DOM script contract and the reply-completeness parsing without needing a
 * device, so a selector or escaping regression fails here instead of silently at runtime.
 */
class AiPassWebBridgeTest {

    @Test
    fun `composer script embeds the prompt as a safe JSON string literal`() {
        val prompt = "Plan \"quotes\" and \\ backslash\nsecond line"
        val script = AiPassWebBridge.buildComposerScript(prompt)
        assertTrue(script.contains("var text = \"Plan \\\"quotes\\\" and \\\\ backslash\\nsecond line\";"))
        // Textareas/inputs must be driven through the native setter, otherwise SPA state ignores it.
        assertTrue(script.contains("Object.getOwnPropertyDescriptor(proto, 'value').set"))
        assertTrue(script.contains("new Event('input', { bubbles: true })"))
        // Contenteditable editors need a real insertText command.
        assertTrue(script.contains("document.execCommand('insertText'"))
    }

    @Test
    fun `composer script cannot be escaped by quotes in the prompt`() {
        val prompt = "\"); alert(1); (\""
        val script = AiPassWebBridge.buildComposerScript(prompt)
        // The prompt is embedded through exactly the JSON-quoted literal, so any double quote it
        // contains is backslash-escaped and cannot terminate the generated JavaScript string.
        val quoted = org.json.JSONObject.quote(prompt)
        assertTrue(script.contains("var text = $quoted;"))
        assertTrue(quoted.contains("\\\""))
    }

    @Test
    fun `reply probe reports assistant text, streaming flag and message count`() {
        val raw = "\"{\\\"found\\\":true,\\\"text\\\":\\\"hello\\\",\\\"streaming\\\":false,\\\"count\\\":3,\\\"title\\\":\\\"AiPASS\\\"}\""
        val probe = AiPassWebBridge.parseReplyProbe(raw)
        assertNotNull(probe)
        assertEquals(true, probe!!.found)
        assertEquals("hello", probe.text)
        assertEquals(3, probe.count)
        assertEquals("AiPASS", probe.title)
    }

    @Test
    fun `reply probe accepts an unwrapped JSON payload`() {
        val probe = AiPassWebBridge.parseReplyProbe("{\"found\":false,\"text\":\"\",\"streaming\":true,\"count\":0}")
        assertNotNull(probe)
        assertFalse(probe!!.found)
        assertTrue(probe.streaming)
    }

    @Test
    fun `reply probe ignores null or blank evaluate results`() {
        assertNull(AiPassWebBridge.parseReplyProbe(null))
        assertNull(AiPassWebBridge.parseReplyProbe("null"))
        assertNull(AiPassWebBridge.parseReplyProbe(""))
    }

    @Test
    fun `bridge is not attached before a web page exists`() {
        // No WebView in a JVM unit test: the bridge must report that honestly instead of
        // pretending a session exists.
        AiPassWebBridge.detach()
        assertFalse(AiPassWebBridge.isAttached())
    }

    @Test
    fun `request ids are unique per round trip`() {
        val first = AiPassWebBridge.newRequestId()
        val second = AiPassWebBridge.newRequestId()
        assertTrue(first.startsWith("aipass-web-"))
        assertTrue(first != second)
    }

    @Test
    fun `reply probe script is exposed unchanged for diagnostics`() {
        assertTrue(AiPassWebBridge.buildReplyProbeScript().contains("[data-message-author-role"))
    }
}
