package com.phequals7.muesli.summaries

import com.phequals7.muesli.meetings.MeetingTemplate
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class MeetingSummaryClientTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    // ── SummaryResponseStream unit tests ─────────────────────────────────

    @Test
    fun `stream succeeds only on response completed with status completed`() {
        val stream = SummaryResponseStream("ChatGPT")
        stream.consume(": comment ignored")
        stream.consume("data: ping")
        stream.consume("""data: {"type":"response.output_text.delta","delta":"Draft"}""")
        stream.consume(
            """data: {"type":"response.completed","response":{"status":"completed","output":[{"type":"message","role":"assistant","phase":"final_answer","content":[{"type":"output_text","text":"## Meeting Summary\nAll set."}]}]}}""",
        )
        stream.consume("data: [DONE]")
        assertEquals("## Meeting Summary\nAll set.", stream.result())
    }

    @Test
    fun `stream rejects truncated stream that only sent deltas`() {
        val stream = SummaryResponseStream("ChatGPT")
        stream.consume("""data: {"type":"response.output_text.delta","delta":"Partial text"}""")
        assertThrowsSummaryException { stream.result() }
    }

    @Test
    fun `stream ignores commentary phase and prefers final answer`() {
        val stream = SummaryResponseStream("ChatGPT")
        stream.consume(
            """data: {"type":"response.completed","response":{"status":"completed","output":[""" +
                """{"type":"message","role":"assistant","phase":"commentary","content":[{"type":"output_text","text":"Thinking..."}]},""" +
                """{"type":"message","role":"assistant","phase":"final_answer","content":[{"type":"output_text","text":"Final notes."}]}]}}""",
        )
        assertEquals("Final notes.", stream.result())
    }

    @Test
    fun `stream rejects commentary-only completed response`() {
        val stream = SummaryResponseStream("ChatGPT")
        stream.consume(
            """data: {"type":"response.completed","response":{"status":"completed","output":[{"type":"message","role":"assistant","phase":"commentary","content":[{"type":"output_text","text":"Thinking..."}]}]}}""",
        )
        assertThrowsSummaryException { stream.result() }
    }

    @Test
    fun `stream rejects error, response failed, and response incomplete events`() {
        val events = listOf(
            """data: {"type":"error","message":"boom"}""",
            """data: {"type":"response.failed","response":{"status":"failed"}}""",
            """data: {"type":"response.incomplete","response":{"status":"incomplete"}}""",
            """data: {"type":"response.output_text.delta","error":{"message":"nested"}}""",
        )
        for (event in events) {
            val stream = SummaryResponseStream("ChatGPT")
            assertThrowsSummaryException { stream.consume(event) }
        }
    }

    @Test
    fun `stream rejects malformed JSON frame`() {
        val stream = SummaryResponseStream("ChatGPT")
        assertThrowsSummaryException { stream.consume("data: {not-json") }
    }

    @Test
    fun `stream rejects delta exceeding 256 KB`() {
        val stream = SummaryResponseStream("ChatGPT")
        val big = "a".repeat(SummaryResponseStream.MAX_TEXT_BYTES + 1)
        assertThrowsSummaryException {
            stream.consume("""data: {"type":"response.output_text.delta","delta":"$big"}""")
        }
    }

    @Test
    fun `stream rejects total payload exceeding 2 MB`() {
        val stream = SummaryResponseStream("ChatGPT")
        val chunk = "x".repeat(500_000)
        assertThrowsSummaryException {
            repeat(5) { stream.consume(": $chunk") }
        }
    }

    // ── AnthropicSummaryStream unit tests ────────────────────────────────

    @Test
    fun `anthropic stream collects text blocks and validates stop reason`() {
        val stream = AnthropicSummaryStream()
        stream.consume("""data: {"type":"content_block_start","index":0,"content_block":{"type":"text","text":"Hello "}}""")
        stream.consume("""data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"world"}}""")
        stream.consume("""data: {"type":"message_delta","delta":{"stop_reason":"end_turn"}}""")
        stream.consume("""data: {"type":"message_stop"}""")
        assertTrue(stream.finished)
        assertEquals("Hello world", stream.result())
    }

    @Test
    fun `anthropic stream rejects max_tokens stop reason`() {
        val stream = AnthropicSummaryStream()
        stream.consume("""data: {"type":"content_block_start","index":0,"content_block":{"type":"text","text":"Cut off"}}""")
        assertThrowsSummaryException {
            stream.consume("""data: {"type":"message_delta","delta":{"stop_reason":"max_tokens"}}""")
        }
    }

    // ── ChatGPT Codex transport via MockWebServer ────────────────────────

    @Test
    fun `chatGpt codex request sends required headers and omits max_output_tokens`() = runTest {
        val sse = """
            data: {"type":"response.completed","response":{"status":"completed","output":[{"type":"message","role":"assistant","content":[{"type":"output_text","text":"## Notes\nDone."}]}]}}
            data: [DONE]
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sse))
        server.enqueue(MockResponse().setResponseCode(200).setBody(
            """data: {"type":"response.completed","response":{"status":"completed","output":[{"type":"message","role":"assistant","content":[{"type":"output_text","text":"Sprint Sync"}]}]}}""",
        ))

        val client = buildClient(
            config = SummaryConfiguration(backend = SummaryBackend.CHATGPT, model = "gpt-6.1-sol", apiKey = ""),
            token = "tok-123",
            accountId = "acc-456",
        )
        val result = client.summarize("Let's ship it.", "Meeting", MeetingTemplate.GENERAL)

        assertEquals("## Notes\nDone.", result.notes)
        assertEquals("Sprint Sync", result.title)
        assertEquals("chatgpt", result.backend)
        assertEquals("gpt-6.1-sol", result.model)

        val notesReq = server.takeRequest()
        assertEquals("Bearer tok-123", notesReq.getHeader("Authorization"))
        assertEquals("acc-456", notesReq.getHeader("ChatGPT-Account-Id"))
        assertEquals("muesli", notesReq.getHeader("originator"))
        assertEquals("Muesli/Android", notesReq.getHeader("User-Agent"))
        assertFalse(notesReq.getHeader("session_id").isNullOrBlank())
        assertEquals("text/event-stream", notesReq.getHeader("Accept"))
        assertFalse(notesReq.body.readUtf8().contains("max_output_tokens"))
    }

    // ── OpenRouter backend via MockWebServer ─────────────────────────────

    @Test
    fun `openRouter sends title header and parses array content`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"choices":[{"finish_reason":"stop","message":{"content":[{"type":"text","text":"Line 1"},{"type":"text","text":"Line 2"}]}}]}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"choices":[{"finish_reason":"stop","message":{"content":"\"Quarterly Review\""}}]}""",
            ),
        )

        val client = buildClient(
            config = SummaryConfiguration(
                backend = SummaryBackend.OPENROUTER,
                model = "openrouter/free",
                apiKey = "sk-or-test",
            ),
        )
        val result = client.summarize("Reviewed Q4 goals.", "Meeting", MeetingTemplate.GENERAL)

        assertEquals("Line 1\nLine 2", result.notes)
        assertEquals("Quarterly Review", result.title)
        val req = server.takeRequest()
        assertEquals("Muesli", req.getHeader("X-OpenRouter-Title"))
        assertEquals("Bearer sk-or-test", req.getHeader("Authorization"))
    }

    @Test
    fun `openRouter rejects finish_reason other than stop`() {
        val truncated = """{"choices":[{"finish_reason":"length","message":{"content":"cut off"}}]}"""
        assertEquals(null, SummaryHttp.extractChatCompletionsText(truncated))
    }

    // ── OpenAI Responses API via MockWebServer ───────────────────────────

    @Test
    fun `openAi responses parses completed response and rejects incomplete`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"status":"completed","output":[{"type":"message","role":"assistant","content":[{"type":"output_text","text":"OpenAI summary."}]}]}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"status":"completed","output_text":"Design Kickoff"}""",
            ),
        )

        val client = buildClient(
            config = SummaryConfiguration(
                backend = SummaryBackend.OPENAI,
                model = "gpt-6.1-sol",
                apiKey = "sk-openai-test",
            ),
        )
        val result = client.summarize("Kickoff transcript.", "Meeting", MeetingTemplate.GENERAL)
        assertEquals("OpenAI summary.", result.notes)
        assertEquals("Design Kickoff", result.title)

        val req = server.takeRequest()
        assertEquals("Bearer sk-openai-test", req.getHeader("Authorization"))
        assertTrue(req.body.readUtf8().contains(""""store":false"""))

        assertThrowsSummaryException {
            SummaryHttp.parseOpenAiResponsesText("""{"status":"incomplete","output_text":"half"}""")
        }
    }

    // ── Anthropic Messages API via MockWebServer ─────────────────────────

    @Test
    fun `anthropic streams for high token models and sends version header`() = runTest {
        val sse = """
            data: {"type":"content_block_start","index":0,"content_block":{"type":"text","text":"Claude notes."}}
            data: {"type":"message_delta","delta":{"stop_reason":"end_turn"}}
            data: {"type":"message_stop"}
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sse))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                data: {"type":"content_block_start","index":0,"content_block":{"type":"text","text":"Roadmap Sync"}}
                data: {"type":"message_delta","delta":{"stop_reason":"end_turn"}}
                data: {"type":"message_stop"}
                """.trimIndent(),
            ),
        )

        val client = buildClient(
            config = SummaryConfiguration(
                backend = SummaryBackend.ANTHROPIC,
                model = "claude-sonnet-5-5",
                apiKey = "sk-ant-test",
            ),
        )
        val result = client.summarize("Roadmap discussion.", "Meeting", MeetingTemplate.GENERAL)
        assertEquals("Claude notes.", result.notes)
        assertEquals("Roadmap Sync", result.title)

        val req = server.takeRequest()
        assertEquals("sk-ant-test", req.getHeader("x-api-key"))
        assertEquals("2023-06-01", req.getHeader("anthropic-version"))
        assertTrue(req.body.readUtf8().contains(""""stream":true"""))
    }

    @Test
    fun `anthropic non-streaming parser rejects invalid stop reason`() {
        assertThrowsSummaryException {
            SummaryHttp.parseAnthropicText("""{"stop_reason":"max_tokens","content":[{"type":"text","text":"partial"}]}""")
        }
    }

    // ── Custom LLM redaction ─────────────────────────────────────────────

    @Test
    fun `formatHttpError redacts secrets from custom LLM error body`() {
        val msg = SummaryHttp.formatHttpError(
            backendLabel = "Custom LLM",
            statusCode = 401,
            body = """{"error":{"message":"Bad key super-secret-key from https://llm.internal.example/v1/chat/completions"}}""",
            secrets = listOf("super-secret-key", "https://llm.internal.example/v1/chat/completions", "llm.internal.example"),
        )
        assertFalse(msg.contains("super-secret-key"))
        assertFalse(msg.contains("llm.internal.example"))
        assertTrue(msg.contains("[redacted]"))
    }

    // ── Helpers ──────────────────────────────────────────────────────────

    private fun buildClient(
        config: SummaryConfiguration,
        token: String = "",
        accountId: String = "",
    ): MeetingSummaryClient {
        val ok = OkHttpClient()
        val base = server.url("/").toString().trimEnd('/')
        return MeetingSummaryClient(
            configProvider = { config },
            tokenProvider = { token to accountId },
            isChatGptAuthenticated = { token.isNotEmpty() },
            streamingHttp = ok,
            standardHttp = ok,
            codexUrl = "$base/backend-api/codex/responses",
            openRouterUrl = "$base/api/v1/chat/completions",
            openAiResponsesUrl = "$base/v1/responses",
            anthropicMessagesUrl = "$base/v1/messages",
            anthropicModelsUrl = "$base/v1/models",
        )
    }

    private fun assertThrowsSummaryException(block: () -> Unit) {
        try {
            block()
            fail("Expected SummaryException")
        } catch (_: MeetingSummaryClient.SummaryException) {
            // expected
        }
    }
}
