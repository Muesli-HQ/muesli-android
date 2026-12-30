package com.phequals7.muesli.summaries

import android.content.Context
import android.content.SharedPreferences
import com.phequals7.muesli.meetings.MeetingTemplate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Supported AI meeting summary backends, aligned with muesli-ios `MuesliPreferences.swift`.
 */
enum class SummaryBackend(
    val id: String,
    val label: String,
    val subtitle: String,
    val defaultModel: String,
    val modelPrefKey: String,
    val presets: List<SummaryModelPreset>,
) {
    CHATGPT(
        id = "chatgpt",
        label = "ChatGPT",
        subtitle = "Sign in with your ChatGPT account (Codex)",
        defaultModel = "gpt-6.1-sol",
        modelPrefKey = SummaryPreferences.KEY_CHATGPT_MODEL,
        presets = SummaryModelPreset.CHATGPT_MODELS,
    ),
    OPENROUTER(
        id = "openrouter",
        label = "OpenRouter",
        subtitle = "Bring your own OpenRouter API key",
        defaultModel = "openrouter/free",
        modelPrefKey = SummaryPreferences.KEY_OPENROUTER_MODEL,
        presets = SummaryModelPreset.OPENROUTER_MODELS,
    ),
    OPENAI(
        id = "openai",
        label = "OpenAI API",
        subtitle = "Use your OpenAI platform API key",
        defaultModel = "gpt-6.1-sol",
        modelPrefKey = SummaryPreferences.KEY_OPENAI_MODEL,
        presets = SummaryModelPreset.OPENAI_MODELS,
    ),
    ANTHROPIC(
        id = "anthropic",
        label = "Anthropic",
        subtitle = "Use your Anthropic API key",
        defaultModel = "claude-sonnet-5-5",
        modelPrefKey = SummaryPreferences.KEY_ANTHROPIC_MODEL,
        presets = SummaryModelPreset.ANTHROPIC_MODELS,
    ),
    CUSTOM_LLM(
        id = "custom_llm",
        label = "Custom LLM",
        subtitle = "Connect your own HTTPS endpoint",
        defaultModel = "",
        modelPrefKey = SummaryPreferences.KEY_CUSTOM_LLM_MODEL,
        presets = emptyList(),
    ),
    ;

    companion object {
        fun fromId(id: String?): SummaryBackend = entries.firstOrNull { it.id == id } ?: CHATGPT
    }
}

data class SummaryModelPreset(val id: String, val label: String) {
    companion object {
        val CHATGPT_MODELS = listOf(
            SummaryModelPreset("gpt-6.1-sol", "GPT-6.1 Sol"),
            SummaryModelPreset("gpt-6-astra", "GPT-6 Astra"),
            SummaryModelPreset("gpt-6-sol", "GPT-6 Sol"),
            SummaryModelPreset("gpt-6-luna", "GPT-6 Luna"),
        )
        val OPENAI_MODELS = CHATGPT_MODELS + listOf(
            SummaryModelPreset("chat-latest", "Chat Latest"),
        )
        val ANTHROPIC_MODELS = listOf(
            SummaryModelPreset("claude-sonnet-5-5", "Claude Sonnet 5.5"),
            SummaryModelPreset("claude-opus-5-5", "Claude Opus 5.5"),
            SummaryModelPreset("claude-fable-5-1", "Claude Fable 5.1"),
            SummaryModelPreset("claude-haiku-4-5-20251001", "Claude Haiku 4.5"),
        )
        val OPENROUTER_MODELS = listOf(
            SummaryModelPreset("openrouter/free", "Auto (free models)"),
            SummaryModelPreset("stepfun/step-3.5-flash:free", "Step 3.5 Flash (256k ctx)"),
            SummaryModelPreset("nvidia/nemotron-3-super-120b-a12b:free", "Nemotron 3 Super 120B (262k ctx)"),
            SummaryModelPreset("nvidia/nemotron-3-nano-30b-a3b:free", "Nemotron 3 Nano 30B (256k ctx)"),
            SummaryModelPreset("arcee-ai/trinity-large-preview:free", "Trinity Large (131k ctx)"),
        )

        fun menuPresets(presets: List<SummaryModelPreset>, currentModel: String): List<SummaryModelPreset> {
            val trimmed = currentModel.trim()
            if (trimmed.isEmpty() || presets.any { it.id == trimmed }) return presets
            return presets + SummaryModelPreset(trimmed, "Custom: $trimmed")
        }
    }
}

/**
 * Non-secret summary preferences stored in `muesli_prefs`.
 * Keeps `summary_backend`, `chatgpt_model`, and `openrouter_model` compatible with [SharedStore].
 */
class SummaryPreferences(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    companion object {
        const val PREFS_NAME = "muesli_prefs"
        const val KEY_SUMMARY_BACKEND = "summary_backend"
        const val KEY_CHATGPT_MODEL = "chatgpt_model"
        const val KEY_OPENROUTER_MODEL = "openrouter_model"
        const val KEY_OPENAI_MODEL = "openai_model"
        const val KEY_ANTHROPIC_MODEL = "anthropic_model"
        const val KEY_CUSTOM_LLM_URL = "custom_llm_url"
        const val KEY_CUSTOM_LLM_FORMAT = "custom_llm_format"
        const val KEY_CUSTOM_LLM_MODEL = "custom_llm_model"
    }

    var backend: SummaryBackend
        get() = SummaryBackend.fromId(prefs.getString(KEY_SUMMARY_BACKEND, null))
        set(value) = prefs.edit().putString(KEY_SUMMARY_BACKEND, value.id).apply()

    fun getModel(backend: SummaryBackend): String {
        val raw = prefs.getString(backend.modelPrefKey, null)?.trim().orEmpty()
        return raw.ifEmpty { backend.defaultModel }
    }

    fun setModel(backend: SummaryBackend, model: String) {
        prefs.edit().putString(backend.modelPrefKey, model.trim()).apply()
    }

    var customLlmUrl: String
        get() = prefs.getString(KEY_CUSTOM_LLM_URL, null)?.trim().orEmpty()
        set(value) = prefs.edit().putString(KEY_CUSTOM_LLM_URL, value.trim()).apply()

    var customLlmFormat: CustomLlmFormat
        get() = CustomLlmFormat.fromId(prefs.getString(KEY_CUSTOM_LLM_FORMAT, null))
        set(value) = prefs.edit().putString(KEY_CUSTOM_LLM_FORMAT, value.id).apply()

    fun saveCustomLlmPrefs(url: String, format: CustomLlmFormat, model: String) {
        prefs.edit()
            .putString(KEY_CUSTOM_LLM_URL, url.trim())
            .putString(KEY_CUSTOM_LLM_FORMAT, format.id)
            .putString(KEY_CUSTOM_LLM_MODEL, model.trim())
            .apply()
    }
}

/** Snapshot of summary configuration captured before the first request starts. */
data class SummaryConfiguration(
    val backend: SummaryBackend,
    val model: String,
    val apiKey: String,
    val customLlm: CustomLlmSettings = CustomLlmSettings(),
) {
    fun isConfigured(isChatGptAuthenticated: Boolean): Boolean = when (backend) {
        SummaryBackend.CHATGPT -> isChatGptAuthenticated
        SummaryBackend.OPENROUTER, SummaryBackend.OPENAI, SummaryBackend.ANTHROPIC -> apiKey.trim().isNotEmpty()
        SummaryBackend.CUSTOM_LLM -> {
            resolveEndpointUrl(customLlm.url, customLlm.format) != null &&
                model.trim().isNotEmpty() &&
                (!customLlm.format.requiresApiKey || apiKey.trim().isNotEmpty())
        }
    }
}

/**
 * Pure, unit-testable SSE parser for Responses API streams (ChatGPT Codex lane & OpenAI),
 * ported from muesli-ios `ChatGPTResponsesClient.swift`.
 *
 * A partial stream is never treated as a completed summary: requires `response.completed`
 * with `status == "completed"`, ignores `commentary` phase, rejects error/failed/incomplete
 * events and malformed frames, and enforces 256 KB text / 2 MB total byte caps.
 */
class SummaryResponseStream(private val backendLabel: String = "ChatGPT") {
    private val delta = StringBuilder()
    private var deltaBytes = 0
    private var receivedBytes = 0

    var completedText: String? = null
        private set

    fun consume(line: String) {
        receivedBytes += line.toByteArray(Charsets.UTF_8).size
        if (receivedBytes > MAX_TOTAL_BYTES) {
            throw failure("The response exceeded the supported size.")
        }
        if (!line.startsWith("data:")) return
        val raw = line.removePrefix("data:").trim()
        if (raw.isEmpty() || raw in IGNORED_CONTROL_FRAMES) return

        val payload = try {
            Json.parseToJsonElement(raw).jsonObject
        } catch (_: Exception) {
            throw failure("The response was malformed.")
        }

        val type = payload["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (type in ERROR_EVENT_TYPES || payload["error"] is JsonObject) {
            throw failure("The summary could not be completed. Please retry.")
        }

        if (type == "response.output_text.delta") {
            val text = payload["delta"]?.jsonPrimitive?.contentOrNull
            if (text != null) {
                deltaBytes += text.toByteArray(Charsets.UTF_8).size
                if (deltaBytes > MAX_TEXT_BYTES) {
                    throw failure("The response exceeded the supported size.")
                }
                delta.append(text)
            }
        }

        if (type == "response.completed") {
            val response = payload["response"] as? JsonObject
                ?: throw failure("The summary was interrupted.")
            val status = response["status"]?.jsonPrimitive?.contentOrNull
            if (status != "completed") {
                throw failure("The summary was interrupted.")
            }
            val extracted = outputText(response)
            if (extracted != null && extracted.toByteArray(Charsets.UTF_8).size > MAX_TEXT_BYTES) {
                throw failure("The response exceeded the supported size.")
            }
            completedText = extracted
        }
    }

    fun result(): String {
        val text = completedText?.trim().orEmpty()
        if (text.isEmpty()) {
            throw failure("The summary was interrupted. Please retry.")
        }
        return text
    }

    private fun failure(message: String): MeetingSummaryClient.SummaryException =
        MeetingSummaryClient.SummaryException("$backendLabel could not generate meeting notes. $message")

    companion object {
        const val MAX_TOTAL_BYTES = 2_000_000
        const val MAX_TEXT_BYTES = 256_000
        private val IGNORED_CONTROL_FRAMES = setOf("[DONE]", "ping", "heartbeat", "keep-alive")
        private val ERROR_EVENT_TYPES = setOf("error", "response.failed", "response.incomplete")

        fun outputText(response: JsonObject): String? {
            val outputItems = (response["output"] as? JsonArray)
                ?.mapNotNull { it as? JsonObject }
                ?.filter {
                    it["type"]?.jsonPrimitive?.contentOrNull == "message" &&
                        it["role"]?.jsonPrimitive?.contentOrNull == "assistant"
                }
                .orEmpty()

            val finalItems = outputItems.filter {
                it["phase"]?.jsonPrimitive?.contentOrNull == "final_answer"
            }
            val selected = finalItems.ifEmpty {
                outputItems.filter { it["phase"]?.jsonPrimitive?.contentOrNull != "commentary" }
            }

            val text = selected
                .flatMap { (it["content"] as? JsonArray)?.mapNotNull { c -> c as? JsonObject }.orEmpty() }
                .filter { it["type"]?.jsonPrimitive?.contentOrNull == "output_text" }
                .mapNotNull { it["text"]?.jsonPrimitive?.contentOrNull }
                .joinToString("\n")

            if (text.isNotEmpty()) return text
            return response["output_text"]?.jsonPrimitive?.contentOrNull
        }
    }
}

/**
 * Anthropic output-token policy & SSE parser, ported from muesli-ios `AnthropicSummaryStream.swift`.
 */
object AnthropicSummaryPolicy {
    const val STREAMING_THRESHOLD = 21_333

    fun modelMaximum(model: String): Int? = when (model) {
        "claude-sonnet-5-5", "claude-opus-5-5", "claude-fable-5-1", "claude-haiku-5-5" -> 128_000
        "claude-haiku-4-5", "claude-haiku-4-5-20251001" -> 64_000
        else -> null
    }

    fun encodeModelPath(model: String): String =
        URLEncoder.encode(model, Charsets.UTF_8.name()).replace("+", "%20")
}

class AnthropicSummaryStream {
    private val blocks = sortedMapOf<Int, StringBuilder>()
    private var sawStopReason = false
    private var receivedBytes = 0

    var finished: Boolean = false
        private set

    fun consume(line: String) {
        receivedBytes += line.toByteArray(Charsets.UTF_8).size
        if (receivedBytes > SummaryResponseStream.MAX_TOTAL_BYTES) throw failure()
        if (!line.startsWith("data:")) return
        val raw = line.removePrefix("data:").trim()
        if (raw.isEmpty()) return

        val event = try {
            Json.parseToJsonElement(raw).jsonObject
        } catch (_: Exception) {
            throw failure()
        }

        when (event["type"]?.jsonPrimitive?.contentOrNull) {
            "content_block_start" -> {
                val index = event["index"]?.jsonPrimitive?.intOrNull
                val block = event["content_block"] as? JsonObject
                if (index != null && index in 0..255 && block?.get("type")?.jsonPrimitive?.contentOrNull == "text") {
                    blocks[index] = StringBuilder(block["text"]?.jsonPrimitive?.contentOrNull.orEmpty())
                }
            }
            "content_block_delta" -> {
                val index = event["index"]?.jsonPrimitive?.intOrNull
                val delta = event["delta"] as? JsonObject
                if (index != null && delta?.get("type")?.jsonPrimitive?.contentOrNull == "text_delta") {
                    val text = delta["text"]?.jsonPrimitive?.contentOrNull
                    val builder = blocks[index]
                    if (text != null && builder != null) {
                        builder.append(text)
                    }
                }
            }
            "message_delta" -> {
                val reason = (event["delta"] as? JsonObject)
                    ?.get("stop_reason")?.jsonPrimitive?.contentOrNull
                if (reason !in VALID_STOP_REASONS) throw failure()
                sawStopReason = true
            }
            "message_stop" -> {
                if (!sawStopReason) throw failure()
                finished = true
            }
            "error" -> throw failure()
        }
    }

    fun result(): String {
        val text = blocks.values.joinToString("\n") { it.toString() }.trim()
        if (!finished || text.isEmpty()) throw failure()
        return text
    }

    private fun failure(): MeetingSummaryClient.SummaryException =
        MeetingSummaryClient.SummaryException(
            "Anthropic could not generate meeting notes. The summary was interrupted or reached the model's limit. Please retry.",
        )

    companion object {
        val VALID_STOP_REASONS = setOf("end_turn", "stop_sequence")
    }
}

/**
 * Pure JVM request builders and response parsers shared by [MeetingSummaryClient]
 * and unit tests (`MeetingSummaryClientTest`).
 */
object SummaryHttp {
    private val JSON_MEDIA_TYPE = "application/json".toMediaType()
    const val ANTHROPIC_VERSION = "2023-06-01"
    const val DEFAULT_CODEX_URL = "https://chatgpt.com/backend-api/codex/responses"
    const val DEFAULT_OPENROUTER_URL = "https://openrouter.ai/api/v1/chat/completions"
    const val DEFAULT_OPENAI_RESPONSES_URL = "https://api.openai.com/v1/responses"
    const val DEFAULT_ANTHROPIC_MESSAGES_URL = "https://api.anthropic.com/v1/messages"
    const val DEFAULT_ANTHROPIC_MODELS_URL = "https://api.anthropic.com/v1/models"

    fun buildChatGptCodexRequest(
        url: String = DEFAULT_CODEX_URL,
        model: String,
        systemPrompt: String,
        userPrompt: String,
        token: String,
        accountId: String,
        sessionId: String = UUID.randomUUID().toString().lowercase(),
    ): Request {
        val body = buildJsonObject {
            put("model", model)
            put("store", false)
            put("stream", true)
            put("instructions", systemPrompt)
            put(
                "input",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", "user")
                            put(
                                "content",
                                buildJsonArray {
                                    add(
                                        buildJsonObject {
                                            put("type", "input_text")
                                            put("text", userPrompt)
                                        },
                                    )
                                },
                            )
                        },
                    )
                },
            )
        }.toString()

        val builder = Request.Builder()
            .url(url)
            .post(body.toRequestBody(JSON_MEDIA_TYPE))
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .header("Authorization", "Bearer $token")
            .header("originator", "muesli")
            .header("User-Agent", "Muesli/Android")
            .header("session_id", sessionId)
        if (accountId.isNotEmpty()) {
            builder.header("ChatGPT-Account-Id", accountId)
        }
        return builder.build()
    }

    fun buildChatCompletionsRequest(
        url: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        userPrompt: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ): Request {
        val body = buildJsonObject {
            put("model", model)
            put(
                "messages",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", "system")
                            put("content", systemPrompt)
                        },
                    )
                    add(
                        buildJsonObject {
                            put("role", "user")
                            put("content", userPrompt)
                        },
                    )
                },
            )
        }.toString()

        val builder = Request.Builder()
            .url(url)
            .post(body.toRequestBody(JSON_MEDIA_TYPE))
        // Extra headers go first so they can never override Muesli-managed headers.
        extraHeaders.forEach { (k, v) -> builder.header(k, v) }
        builder.header("Content-Type", "application/json")
        if (apiKey.isNotEmpty()) {
            builder.header("Authorization", "Bearer $apiKey")
        }
        return builder.build()
    }

    fun buildOpenAiResponsesRequest(
        url: String = DEFAULT_OPENAI_RESPONSES_URL,
        apiKey: String,
        model: String,
        systemPrompt: String,
        userPrompt: String,
    ): Request {
        val body = buildJsonObject {
            put("model", model)
            put("store", false)
            put("instructions", systemPrompt)
            put("input", userPrompt)
        }.toString()
        return Request.Builder()
            .url(url)
            .post(body.toRequestBody(JSON_MEDIA_TYPE))
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer $apiKey")
            .build()
    }

    fun buildAnthropicMessagesRequest(
        url: String = DEFAULT_ANTHROPIC_MESSAGES_URL,
        apiKey: String,
        model: String,
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int,
        extraHeaders: Map<String, String> = emptyMap(),
    ): Request {
        val stream = maxTokens > AnthropicSummaryPolicy.STREAMING_THRESHOLD
        val body = buildJsonObject {
            put("model", model)
            put("max_tokens", maxTokens)
            put("stream", stream)
            put("system", systemPrompt)
            put(
                "messages",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", "user")
                            put("content", userPrompt)
                        },
                    )
                },
            )
        }.toString()

        val builder = Request.Builder()
            .url(url)
            .post(body.toRequestBody(JSON_MEDIA_TYPE))
        extraHeaders.forEach { (k, v) -> builder.header(k, v) }
        builder.header("Content-Type", "application/json")
        builder.header("x-api-key", apiKey)
        builder.header("anthropic-version", ANTHROPIC_VERSION)
        return builder.build()
    }

    fun extractChatCompletionsText(rawJson: String): String? {
        val root = try {
            Json.parseToJsonElement(rawJson).jsonObject
        } catch (_: Exception) {
            return null
        }
        val firstChoice = (root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return null
        val finishReason = firstChoice["finish_reason"]?.jsonPrimitive?.contentOrNull
        if (finishReason != "stop") return null
        val message = firstChoice["message"] as? JsonObject ?: return null
        val content: JsonElement = message["content"] ?: return null
        return when (content) {
            is JsonPrimitive -> content.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            is JsonArray -> content
                .mapNotNull { it as? JsonObject }
                .filter { it["type"]?.jsonPrimitive?.contentOrNull == "text" }
                .mapNotNull { it["text"]?.jsonPrimitive?.contentOrNull }
                .joinToString("\n")
                .trim()
                .takeIf { it.isNotEmpty() }
            else -> null
        }
    }

    fun parseOpenAiResponsesText(rawJson: String, backendLabel: String = "OpenAI API"): String {
        val json = try {
            Json.parseToJsonElement(rawJson).jsonObject
        } catch (_: Exception) {
            throw MeetingSummaryClient.SummaryException("$backendLabel returned an empty meeting summary.")
        }
        if (json["status"]?.jsonPrimitive?.contentOrNull != "completed") {
            throw MeetingSummaryClient.SummaryException("$backendLabel could not generate meeting notes. The summary was interrupted. Please retry.")
        }
        val text = SummaryResponseStream.outputText(json)?.trim().orEmpty()
        if (text.isEmpty()) {
            throw MeetingSummaryClient.SummaryException("$backendLabel returned an empty meeting summary.")
        }
        return text
    }

    fun parseAnthropicText(rawJson: String, backendLabel: String = "Anthropic"): String {
        val json = try {
            Json.parseToJsonElement(rawJson).jsonObject
        } catch (_: Exception) {
            throw MeetingSummaryClient.SummaryException("$backendLabel returned an empty meeting summary.")
        }
        val stopReason = json["stop_reason"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (stopReason !in AnthropicSummaryStream.VALID_STOP_REASONS) {
            throw MeetingSummaryClient.SummaryException("$backendLabel could not generate meeting notes. The summary was interrupted. Please retry.")
        }
        val text = (json["content"] as? JsonArray)
            ?.mapNotNull { it as? JsonObject }
            ?.filter { it["type"]?.jsonPrimitive?.contentOrNull == "text" }
            ?.mapNotNull { it["text"]?.jsonPrimitive?.contentOrNull }
            ?.joinToString("\n")
            ?.trim()
            .orEmpty()
        if (text.isEmpty()) {
            throw MeetingSummaryClient.SummaryException("$backendLabel returned an empty meeting summary.")
        }
        return text
    }

    fun extractErrorMessage(body: String): String = try {
        val json = Json.parseToJsonElement(body).jsonObject
        val errorObj = json["error"] as? JsonObject
        errorObj?.get("message")?.jsonPrimitive?.contentOrNull
            ?: errorObj?.get("code")?.jsonPrimitive?.contentOrNull
            ?: json["message"]?.jsonPrimitive?.contentOrNull
            ?: json["detail"]?.jsonPrimitive?.contentOrNull
            ?: body
    } catch (_: Exception) {
        body
    }

    fun formatHttpError(
        backendLabel: String,
        statusCode: Int,
        body: String,
        secrets: List<String> = emptyList(),
    ): String {
        val rawMessage = extractErrorMessage(body).ifBlank { "HTTP $statusCode" }
        val sanitized = if (secrets.isNotEmpty()) redactSecrets(rawMessage, secrets) else rawMessage
        return "$backendLabel could not generate meeting notes (HTTP $statusCode). ${sanitized.take(800)}"
    }
}

/**
 * AI meeting summaries supporting all 5 backends from muesli-ios:
 * ChatGPT (Codex responses SSE), OpenRouter, OpenAI API, Anthropic, and Custom LLM.
 */
class MeetingSummaryClient internal constructor(
    private val configProvider: () -> SummaryConfiguration,
    private val tokenProvider: suspend () -> Pair<String, String>,
    private val isChatGptAuthenticated: () -> Boolean,
    private val streamingHttp: OkHttpClient,
    private val standardHttp: OkHttpClient,
    private val codexUrl: String = SummaryHttp.DEFAULT_CODEX_URL,
    private val openRouterUrl: String = SummaryHttp.DEFAULT_OPENROUTER_URL,
    private val openAiResponsesUrl: String = SummaryHttp.DEFAULT_OPENAI_RESPONSES_URL,
    private val anthropicMessagesUrl: String = SummaryHttp.DEFAULT_ANTHROPIC_MESSAGES_URL,
    private val anthropicModelsUrl: String = SummaryHttp.DEFAULT_ANTHROPIC_MODELS_URL,
) {
    constructor(context: Context) : this(
        configProvider = {
            val app = context.applicationContext
            val prefs = SummaryPreferences(app)
            val secrets = SecretStore(app)
            val backend = prefs.backend
            val customLlm = if (backend == SummaryBackend.CUSTOM_LLM) {
                CustomLlmSettings(
                    url = prefs.customLlmUrl,
                    format = prefs.customLlmFormat,
                    headers = secrets.getCustomLlmHeaders(),
                )
            } else {
                CustomLlmSettings()
            }
            SummaryConfiguration(
                backend = backend,
                model = prefs.getModel(backend),
                apiKey = secrets.getApiKey(backend.id),
                customLlm = customLlm,
            )
        },
        tokenProvider = { ChatGptAuthManager(context.applicationContext).validAccessToken() },
        isChatGptAuthenticated = { ChatGptAuthManager(context.applicationContext).isAuthenticated },
        streamingHttp = defaultStreamingClient,
        standardHttp = defaultStandardClient,
    )

    companion object {
        const val MAX_OUTPUT_TOKENS = 16_384
        private const val TITLE_MAX_TOKENS = 1024
        private const val TITLE_TRANSCRIPT_PREFIX = 6_000

        private val defaultStreamingClient: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .callTimeout(180, TimeUnit.SECONDS)
            .build()

        private val defaultStandardClient: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(300, TimeUnit.SECONDS)
            .callTimeout(600, TimeUnit.SECONDS)
            .build()

        /** Preserved string preset lists for legacy callers (`SettingsTab`). */
        val CHATGPT_MODEL_PRESETS: List<String> = SummaryModelPreset.CHATGPT_MODELS.map { it.id }
        val OPENROUTER_MODEL_PRESETS: List<String> = SummaryModelPreset.OPENROUTER_MODELS.map { it.id }

        const val BASE_SUMMARY_INSTRUCTIONS =
            "You are a meeting notes assistant. Given a raw meeting transcript, produce concise, professional markdown notes.\n" +
                "Do not invent facts. Prefer concrete takeaways over filler. Capture owners only when they are actually mentioned.\n" +
                "Write the notes in the same language as the transcript. If it mixes languages, use the main one.\n" +
                "This includes the template's section headings: translate them, keeping their order and markdown.\n" +
                "If a requested section has no content, write \"None noted.\" in that language."

        const val TITLE_INSTRUCTIONS =
            "Generate a short, descriptive meeting title (3-7 words) from this transcript.\n" +
                "Return only the title text, with no quotes, prefix, or explanation.\n" +
                "Write the title in the same language as the transcript."
    }

    class SummaryException(message: String) : Exception(message)

    data class SummaryResult(
        val notes: String,
        val title: String,
        val backend: String,
        val model: String,
    )

    /** True when the currently selected backend has usable credentials/configuration. */
    fun isConfigured(): Boolean = configProvider().isConfigured(isChatGptAuthenticated())

    suspend fun summarize(
        transcript: String,
        meetingTitle: String,
        template: MeetingTemplate,
        manualNotesToRetain: String? = null,
    ): SummaryResult {
        // Snapshot settings before the first suspension point so mid-generation changes
        // cannot send the title request to a different backend or model.
        val snapshot = configProvider()
        currentCoroutineContext().ensureActive()

        val notesPrompt = buildSummaryPrompt(transcript, meetingTitle, template, manualNotesToRetain)
        val notes = generate(
            config = snapshot,
            systemPrompt = BASE_SUMMARY_INSTRUCTIONS,
            userPrompt = notesPrompt,
            maxTokens = MAX_OUTPUT_TOKENS,
        )
        if (notes.isBlank()) {
            throw SummaryException("${snapshot.backend.label} returned an empty meeting summary.")
        }

        currentCoroutineContext().ensureActive()
        val title = try {
            val titlePrompt = transcript.take(TITLE_TRANSCRIPT_PREFIX) +
                optionalNotesSection("Written notes:", manualNotesToRetain)
            val generated = generate(
                config = snapshot,
                systemPrompt = TITLE_INSTRUCTIONS,
                userPrompt = titlePrompt,
                maxTokens = TITLE_MAX_TOKENS,
            )
            generated.trim().trim('"').ifEmpty { meetingTitle }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            meetingTitle
        }

        currentCoroutineContext().ensureActive()
        return SummaryResult(
            notes = notes,
            title = title,
            backend = snapshot.backend.id,
            model = snapshot.model,
        )
    }

    /** Preserves the raw transcript and user-written notes when summarization fails. */
    fun failureNotes(
        transcript: String,
        meetingTitle: String,
        error: Throwable,
        manualNotes: String? = null,
    ): String = buildString {
        append("## Summary failed\n\nMeeting: ").append(meetingTitle)
        append("\n\nMuesli could not generate structured meeting notes.\n\n")
        append(error.message ?: "Unknown error")
        if (!manualNotes.isNullOrBlank()) {
            append("\n\n## Written Notes\n\n").append(manualNotes.trim())
        }
        append("\n\n## Raw Transcript\n\n").append(transcript)
    }

    // ── dispatch ─────────────────────────────────────────────────────────

    private suspend fun generate(
        config: SummaryConfiguration,
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int,
    ): String = when (config.backend) {
        SummaryBackend.CHATGPT -> callChatGptCodex(systemPrompt, userPrompt, config.model)
        SummaryBackend.CUSTOM_LLM -> callCustomLlm(config.customLlm, config.model, config.apiKey, systemPrompt, userPrompt, maxTokens)
        SummaryBackend.OPENROUTER -> {
            if (config.apiKey.isBlank()) throw SummaryException("OpenRouter is not configured.")
            callChatCompletions(
                url = openRouterUrl,
                backendLabel = SummaryBackend.OPENROUTER.label,
                apiKey = config.apiKey.trim(),
                model = config.model,
                systemPrompt = systemPrompt,
                userPrompt = userPrompt,
                extraHeaders = mapOf("X-OpenRouter-Title" to "Muesli"),
            )
        }
        SummaryBackend.OPENAI -> {
            if (config.apiKey.isBlank()) throw SummaryException("OpenAI API is not configured.")
            callOpenAiResponses(
                apiKey = config.apiKey.trim(),
                model = config.model,
                systemPrompt = systemPrompt,
                userPrompt = userPrompt,
            )
        }
        SummaryBackend.ANTHROPIC -> {
            if (config.apiKey.isBlank()) throw SummaryException("Anthropic is not configured.")
            callAnthropic(
                url = anthropicMessagesUrl,
                apiKey = config.apiKey.trim(),
                model = config.model,
                systemPrompt = systemPrompt,
                userPrompt = userPrompt,
                maxTokens = resolveAnthropicMaxTokens(config.model, config.apiKey.trim()),
                extraHeaders = emptyMap(),
                secrets = emptyList(),
            )
        }
    }

    // ── ChatGPT Codex (SSE) ──────────────────────────────────────────────

    private suspend fun callChatGptCodex(
        systemPrompt: String,
        userPrompt: String,
        model: String,
    ): String = withContext(Dispatchers.IO) {
        val (token, accountId) = try {
            tokenProvider()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw SummaryException(e.message ?: "Sign in to ChatGPT to continue.")
        }

        val request = SummaryHttp.buildChatGptCodexRequest(
            url = codexUrl,
            model = model,
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            token = token,
            accountId = accountId,
        )

        streamingHttp.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val errorText = response.body?.string().orEmpty()
                throw SummaryException(
                    SummaryHttp.formatHttpError("ChatGPT", response.code, errorText),
                )
            }
            val source = response.body?.source()
                ?: throw SummaryException("ChatGPT returned an empty meeting summary.")
            val stream = SummaryResponseStream("ChatGPT")
            while (!source.exhausted()) {
                currentCoroutineContext().ensureActive()
                val line = source.readUtf8Line() ?: break
                stream.consume(line)
                if (stream.completedText != null) break
            }
            currentCoroutineContext().ensureActive()
            stream.result()
        }
    }

    // ── OpenRouter / OpenAI-compatible Chat Completions ──────────────────

    private suspend fun callChatCompletions(
        url: String,
        backendLabel: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        userPrompt: String,
        extraHeaders: Map<String, String> = emptyMap(),
        secrets: List<String> = emptyList(),
    ): String = withContext(Dispatchers.IO) {
        val request = SummaryHttp.buildChatCompletionsRequest(
            url = url,
            apiKey = apiKey,
            model = model,
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            extraHeaders = extraHeaders,
        )
        standardHttp.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw SummaryException(
                    SummaryHttp.formatHttpError(backendLabel, response.code, body, secrets),
                )
            }
            SummaryHttp.extractChatCompletionsText(body)
                ?: throw SummaryException("$backendLabel returned an empty meeting summary.")
        }
    }

    // ── OpenAI Responses API ─────────────────────────────────────────────

    private suspend fun callOpenAiResponses(
        apiKey: String,
        model: String,
        systemPrompt: String,
        userPrompt: String,
    ): String = withContext(Dispatchers.IO) {
        val request = SummaryHttp.buildOpenAiResponsesRequest(
            url = openAiResponsesUrl,
            apiKey = apiKey,
            model = model,
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
        )
        standardHttp.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw SummaryException(
                    SummaryHttp.formatHttpError(SummaryBackend.OPENAI.label, response.code, body),
                )
            }
            SummaryHttp.parseOpenAiResponsesText(body, SummaryBackend.OPENAI.label)
        }
    }

    // ── Anthropic Messages API ───────────────────────────────────────────

    private suspend fun resolveAnthropicMaxTokens(model: String, apiKey: String): Int =
        withContext(Dispatchers.IO) {
            AnthropicSummaryPolicy.modelMaximum(model)?.let { return@withContext it }
            val url = "${anthropicModelsUrl.trimEnd('/')}/${AnthropicSummaryPolicy.encodeModelPath(model)}"
            val request = Request.Builder()
                .url(url)
                .get()
                .header("x-api-key", apiKey)
                .header("anthropic-version", SummaryHttp.ANTHROPIC_VERSION)
                .build()
            streamingHttp.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw SummaryException(
                        "Anthropic could not generate meeting notes (HTTP ${response.code}). " +
                            "The model's output limit could not be determined. Choose a listed model and try again.",
                    )
                }
                val maxTokens = try {
                    Json.parseToJsonElement(body).jsonObject["max_tokens"]?.jsonPrimitive?.intOrNull
                } catch (_: Exception) {
                    null
                }
                if (maxTokens == null || maxTokens <= 0) {
                    throw SummaryException(
                        "Anthropic could not generate meeting notes. " +
                            "The model's output limit could not be determined. Choose a listed model and try again.",
                    )
                }
                maxTokens
            }
        }

    private suspend fun callAnthropic(
        url: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int,
        extraHeaders: Map<String, String>,
        secrets: List<String>,
        backendLabel: String = SummaryBackend.ANTHROPIC.label,
    ): String = withContext(Dispatchers.IO) {
        val streaming = maxTokens > AnthropicSummaryPolicy.STREAMING_THRESHOLD
        val request = SummaryHttp.buildAnthropicMessagesRequest(
            url = url,
            apiKey = apiKey,
            model = model,
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            maxTokens = maxTokens,
            extraHeaders = extraHeaders,
        )
        val client = if (streaming) streamingHttp else standardHttp
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val body = response.body?.string().orEmpty()
                throw SummaryException(
                    SummaryHttp.formatHttpError(backendLabel, response.code, body, secrets),
                )
            }
            if (streaming) {
                val source = response.body?.source()
                    ?: throw SummaryException("$backendLabel returned an empty meeting summary.")
                val stream = AnthropicSummaryStream()
                while (!source.exhausted()) {
                    currentCoroutineContext().ensureActive()
                    val line = source.readUtf8Line() ?: break
                    stream.consume(line)
                    if (stream.finished) break
                }
                currentCoroutineContext().ensureActive()
                stream.result()
            } else {
                val body = response.body?.string().orEmpty()
                SummaryHttp.parseAnthropicText(body, backendLabel)
            }
        }
    }

    // ── Custom LLM ───────────────────────────────────────────────────────

    private suspend fun callCustomLlm(
        settings: CustomLlmSettings,
        model: String,
        apiKey: String,
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int,
    ): String {
        val label = SummaryBackend.CUSTOM_LLM.label
        val resolvedUrl = resolveEndpointUrl(settings.url, settings.format)
            ?: throw SummaryException("$label could not generate meeting notes. Invalid custom URL. Enter an HTTPS endpoint in Settings.")
        if (model.trim().isEmpty()) {
            throw SummaryException("$label could not generate meeting notes. No model selected. Enter a model in Settings.")
        }
        val trimmedKey = apiKey.trim()
        if (settings.format.requiresApiKey && trimmedKey.isEmpty()) {
            throw SummaryException("$label could not generate meeting notes. Enter an API key for the selected Custom LLM format.")
        }
        val extraHeaders = try {
            CustomLlmHeaders.validateHeaders(settings.headers)
        } catch (e: CustomLlmHeaderException) {
            throw SummaryException("$label could not generate meeting notes. ${e.message}")
        }

        val host = runCatching { URI(resolvedUrl).host.orEmpty() }.getOrDefault("")
        val secrets = listOf(trimmedKey, settings.url, resolvedUrl, host) + extraHeaders.values

        return when (settings.format) {
            CustomLlmFormat.OPENAI -> callChatCompletions(
                url = resolvedUrl,
                backendLabel = label,
                apiKey = trimmedKey,
                model = model.trim(),
                systemPrompt = systemPrompt,
                userPrompt = userPrompt,
                extraHeaders = extraHeaders,
                secrets = secrets,
            )
            CustomLlmFormat.ANTHROPIC -> callAnthropic(
                url = resolvedUrl,
                apiKey = trimmedKey,
                model = model.trim(),
                systemPrompt = systemPrompt,
                userPrompt = userPrompt,
                maxTokens = maxTokens,
                extraHeaders = extraHeaders,
                secrets = secrets,
                backendLabel = label,
            )
        }
    }

    // ── prompt builders ──────────────────────────────────────────────────

    private fun buildSummaryPrompt(
        transcript: String,
        meetingTitle: String,
        template: MeetingTemplate,
        manualNotesToRetain: String?,
    ): String = buildString {
        append("Meeting title: ").append(meetingTitle).append("\n\n")
        append("Meeting note template: ").append(template.label).append("\n\n")
        append("Template guidance:\n").append(template.instructions)
        append(optionalNotesSection("User-written notes to retain:", manualNotesToRetain))
        append("\n\nRaw transcript:\n").append(transcript)
    }

    private fun optionalNotesSection(header: String, notes: String?): String {
        val trimmed = notes?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        return "\n\n$header\n$trimmed"
    }
}
