package com.phequals7.muesli.summaries

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomLlmTest {

    // ── HTTPS enforcement & endpoint normalization ───────────────────────

    @Test
    fun `rejects plain HTTP and malformed URLs`() {
        assertNull(resolveEndpointUrl("http://localhost:8000/v1", CustomLlmFormat.OPENAI))
        assertNull(resolveEndpointUrl("http://api.example.com", CustomLlmFormat.ANTHROPIC))
        assertNull(resolveEndpointUrl("ftp://host.example/v1", CustomLlmFormat.OPENAI))
        assertNull(resolveEndpointUrl("host.example/v1", CustomLlmFormat.OPENAI))
        assertNull(resolveEndpointUrl("https:///v1", CustomLlmFormat.OPENAI))
        assertNull(resolveEndpointUrl("", CustomLlmFormat.OPENAI))
        assertNull(resolveEndpointUrl("   ", CustomLlmFormat.ANTHROPIC))
    }

    @Test
    fun `normalizes OpenAI endpoints for bare host, v1, custom prefix, and full URL`() {
        assertEquals(
            "https://host.example.ts.net/v1/chat/completions",
            resolveEndpointUrl("https://host.example.ts.net", CustomLlmFormat.OPENAI),
        )
        assertEquals(
            "https://host.example.ts.net/v1/chat/completions",
            resolveEndpointUrl("https://host.example.ts.net/", CustomLlmFormat.OPENAI),
        )
        assertEquals(
            "https://host.example.ts.net/v1/chat/completions",
            resolveEndpointUrl("https://host.example.ts.net/v1", CustomLlmFormat.OPENAI),
        )
        assertEquals(
            "https://host.example.ts.net/v1/chat/completions",
            resolveEndpointUrl("https://host.example.ts.net/v1/", CustomLlmFormat.OPENAI),
        )
        assertEquals(
            "https://host.example.ts.net/proxy/v1/chat/completions",
            resolveEndpointUrl("https://host.example.ts.net/proxy/v1", CustomLlmFormat.OPENAI),
        )
        assertEquals(
            "https://host.example.ts.net:8443/v1/chat/completions",
            resolveEndpointUrl("https://host.example.ts.net:8443/v1/chat/completions", CustomLlmFormat.OPENAI),
        )
        assertEquals(
            "https://host.example.ts.net/openai/chat/completions",
            resolveEndpointUrl("https://host.example.ts.net/openai/chat/completions", CustomLlmFormat.OPENAI),
        )
        assertEquals(
            "https://host.example.ts.net/api/v1/chat/completions",
            resolveEndpointUrl("https://host.example.ts.net/api", CustomLlmFormat.OPENAI),
        )
    }

    @Test
    fun `normalizes Anthropic endpoints for bare host, v1, and full URL`() {
        assertEquals(
            "https://api.anthropic.com/v1/messages",
            resolveEndpointUrl("https://api.anthropic.com", CustomLlmFormat.ANTHROPIC),
        )
        assertEquals(
            "https://api.anthropic.com/v1/messages",
            resolveEndpointUrl("https://api.anthropic.com/v1", CustomLlmFormat.ANTHROPIC),
        )
        assertEquals(
            "https://api.anthropic.com/v1/messages",
            resolveEndpointUrl("https://api.anthropic.com/v1/messages", CustomLlmFormat.ANTHROPIC),
        )
        assertEquals(
            "https://proxy.example/anthropic/v1/messages",
            resolveEndpointUrl("https://proxy.example/anthropic/v1", CustomLlmFormat.ANTHROPIC),
        )
    }

    // ── Header validation ────────────────────────────────────────────────

    @Test
    fun `accepts valid custom headers and ignores blank rows`() {
        val result = CustomLlmHeaders.validateHeaders(
            listOf(
                CustomLlmRequestHeader(name = "  X-Tenant-Id ", value = "acme"),
                CustomLlmRequestHeader(name = "X-Trace", value = "val\twith\ttab"),
                CustomLlmRequestHeader(name = "", value = ""),
                CustomLlmRequestHeader(name = "   ", value = ""),
            ),
        )
        assertEquals(mapOf("X-Tenant-Id" to "acme", "X-Trace" to "val\twith\ttab"), result)
    }

    @Test(expected = CustomLlmHeaderException.TooManyHeaders::class)
    fun `rejects more than 20 headers`() {
        val headers = (1..21).map { CustomLlmRequestHeader(name = "X-Header-$it", value = "v$it") }
        CustomLlmHeaders.validateHeaders(headers)
    }

    @Test
    fun `accepts exactly 20 headers`() {
        val headers = (1..20).map { CustomLlmRequestHeader(name = "X-Header-$it", value = "v$it") }
        assertEquals(20, CustomLlmHeaders.validateHeaders(headers).size)
    }

    @Test
    fun `rejects reserved headers case-insensitively`() {
        val reserved = listOf(
            "Authorization",
            "content-type",
            "Host",
            "X-API-Key",
            "Anthropic-Version",
            "Transfer-Encoding",
            "Content-Length",
        )
        for (name in reserved) {
            try {
                CustomLlmHeaders.validateHeaders(listOf(CustomLlmRequestHeader(name = name, value = "x")))
                throw AssertionError("Expected ReservedName for $name")
            } catch (_: CustomLlmHeaderException.ReservedName) {
                // expected
            }
        }
    }

    @Test(expected = CustomLlmHeaderException.DuplicateName::class)
    fun `rejects duplicate headers case-insensitively`() {
        CustomLlmHeaders.validateHeaders(
            listOf(
                CustomLlmRequestHeader(name = "X-Custom", value = "1"),
                CustomLlmRequestHeader(name = "x-custom", value = "2"),
            ),
        )
    }

    @Test(expected = CustomLlmHeaderException.InvalidName::class)
    fun `rejects invalid HTTP token name`() {
        CustomLlmHeaders.validateHeaders(
            listOf(CustomLlmRequestHeader(name = "Bad Header!", value = "1")),
        )
    }

    @Test(expected = CustomLlmHeaderException.InvalidValue::class)
    fun `rejects control characters in header values`() {
        CustomLlmHeaders.validateHeaders(
            listOf(CustomLlmRequestHeader(name = "X-Good", value = "line1\r\nInjected: evil")),
        )
    }

    @Test(expected = CustomLlmHeaderException.MissingName::class)
    fun `rejects header value without a name`() {
        CustomLlmHeaders.validateHeaders(
            listOf(CustomLlmRequestHeader(name = "   ", value = "secret")),
        )
    }

    @Test
    fun `encodes and decodes headers without leaking ids`() {
        val original = listOf(
            CustomLlmRequestHeader(id = "id-1", name = "X-Org", value = "muesli"),
            CustomLlmRequestHeader(id = "id-2", name = "X-Env", value = "prod"),
        )
        val encoded = CustomLlmHeaders.encodeHeaders(original)
        assertFalse(encoded.contains("id-1"))
        val decoded = CustomLlmHeaders.decodeHeaders(encoded)
        assertEquals(original.map { it.name to it.value }, decoded.map { it.name to it.value })
    }

    // ── Secret redaction ─────────────────────────────────────────────────

    @Test
    fun `redacts secrets longest first and skips short strings`() {
        val text = "Error calling https://secret.example.ts.net/v1/chat/completions on secret.example.ts.net with key sk-1234567890 and word api"
        val redacted = redactSecrets(
            text,
            secrets = listOf("api", "secret.example.ts.net", "https://secret.example.ts.net/v1/chat/completions", "sk-1234567890"),
        )
        assertEquals(
            "Error calling [redacted] on [redacted] with key [redacted] and word api",
            redacted,
        )
    }

    // ── Draft saveBlocker & hasChanges & atomic rollback ─────────────────

    @Test
    fun `draft saveBlocker enforces endpoint, apiKey for Anthropic, headers, and model`() {
        val empty = CustomLlmDraft()
        assertEquals("Enter an HTTPS endpoint.", empty.saveBlocker)

        val httpDraft = CustomLlmDraft(url = "http://localhost:8000", model = "llama")
        assertEquals("Enter an HTTPS endpoint.", httpDraft.saveBlocker)

        val openAiNoKey = CustomLlmDraft(url = "https://host.example/v1", format = CustomLlmFormat.OPENAI, model = "llama")
        assertNull(openAiNoKey.saveBlocker)

        val anthropicNoKey = CustomLlmDraft(url = "https://api.anthropic.com", format = CustomLlmFormat.ANTHROPIC, model = "claude-sonnet-5-5")
        assertNotNull(anthropicNoKey.saveBlocker)

        val badHeader = openAiNoKey.copy(headers = listOf(CustomLlmRequestHeader(name = "Authorization", value = "Bearer x")))
        assertNotNull(badHeader.saveBlocker)

        val noModel = openAiNoKey.copy(model = "  ")
        assertEquals("Enter a model.", noModel.saveBlocker)
    }

    @Test
    fun `draft hasChanges ignores whitespace and blank header rows and new header ids`() {
        val saved = CustomLlmDraft(
            url = "https://host.example/v1",
            format = CustomLlmFormat.OPENAI,
            apiKey = "sk-test",
            headers = listOf(CustomLlmRequestHeader(id = "a", name = "X-Foo", value = "bar")),
            model = "model-1",
        )
        val equivalent = CustomLlmDraft(
            url = "  https://host.example/v1  ",
            format = CustomLlmFormat.OPENAI,
            apiKey = " sk-test ",
            headers = listOf(
                CustomLlmRequestHeader(id = "b", name = " X-Foo ", value = "bar"),
                CustomLlmRequestHeader(id = "c", name = "", value = ""),
            ),
            model = "model-1 ",
        )
        assertFalse(equivalent.hasChanges(saved))
        assertTrue(equivalent.copy(model = "model-2").hasChanges(saved))
    }

    @Test
    fun `draft save rolls back secrets and skips prefs when header save fails`() {
        var storedKey = "old-key"
        var storedHeaders = listOf(CustomLlmRequestHeader(name = "X-Old", value = "1"))
        var prefsSaved = false
        var failHeaderWrite = true

        val draft = CustomLlmDraft(
            url = "https://new.example/v1",
            format = CustomLlmFormat.OPENAI,
            apiKey = "new-key",
            headers = listOf(CustomLlmRequestHeader(name = "X-New", value = "2")),
            model = "new-model",
        )

        var caught: Throwable? = null
        try {
            draft.save(
                loadApiKey = { storedKey },
                saveApiKey = { storedKey = it },
                loadHeaders = { storedHeaders },
                saveHeaders = {
                    if (failHeaderWrite) {
                        failHeaderWrite = false
                        throw IllegalStateException("Keystore write failed")
                    }
                    storedHeaders = it
                },
                savePrefs = { _, _, _ -> prefsSaved = true },
            )
        } catch (e: IllegalStateException) {
            caught = e
        }

        assertNotNull(caught)
        assertEquals("old-key", storedKey)
        assertEquals("X-Old", storedHeaders.single().name)
        assertFalse(prefsSaved)
    }
}
