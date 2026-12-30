package com.phequals7.muesli.summaries

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.URI
import java.util.UUID

/**
 * Pure JVM Custom LLM configuration, endpoint normalization, header validation,
 * draft state, and secret redaction — ported from muesli-ios `CustomLLM.swift`.
 */
enum class CustomLlmFormat(
    val id: String,
    val label: String,
    val requiresApiKey: Boolean,
    val endpointPlaceholder: String,
    val apiKeyPlaceholder: String,
    val modelPlaceholder: String,
    internal val endpointSuffix: List<String>,
) {
    OPENAI(
        id = "openai",
        label = "OpenAI-compatible",
        requiresApiKey = false,
        endpointPlaceholder = "https://host.example.ts.net/v1",
        apiKeyPlaceholder = "Optional for local servers",
        modelPlaceholder = "custom-model-id",
        endpointSuffix = listOf("v1", "chat", "completions"),
    ),
    ANTHROPIC(
        id = "anthropic",
        label = "Anthropic Messages",
        requiresApiKey = true,
        endpointPlaceholder = "https://api.anthropic.com",
        apiKeyPlaceholder = "Required for Anthropic API",
        modelPlaceholder = "claude-sonnet-5-5",
        endpointSuffix = listOf("v1", "messages"),
    ),
    ;

    companion object {
        fun fromId(id: String?): CustomLlmFormat = entries.firstOrNull { it.id == id } ?: OPENAI
    }
}

/**
 * Resolves a Custom LLM endpoint strictly over HTTPS.
 * Accepts a bare host (`https://host`), a base path (`https://host/v1`), or a
 * pasted full endpoint, returning the normalized request URL for [format].
 */
fun resolveEndpointUrl(raw: String, format: CustomLlmFormat): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val uri = try {
        URI(trimmed)
    } catch (_: Exception) {
        return null
    }
    if (!uri.scheme.equals("https", ignoreCase = true)) return null
    val host = uri.host
    if (host.isNullOrBlank()) return null

    val suffix = format.endpointSuffix
    val rawParts = uri.rawPath.orEmpty().split('/').filter { it.isNotEmpty() }
    val parts = when {
        rawParts.isEmpty() -> suffix
        rawParts.last() == suffix.first() -> rawParts.dropLast(1) + suffix
        !isCompleteEndpointPath(rawParts, suffix) -> rawParts + suffix
        else -> rawParts
    }

    val normalizedPath = "/" + parts.joinToString("/")
    val authority = uri.rawAuthority ?: return null
    return buildString {
        append("https://")
        append(authority)
        append(normalizedPath)
        uri.rawQuery?.let { append('?').append(it) }
        uri.rawFragment?.let { append('#').append(it) }
    }
}

private fun isCompleteEndpointPath(parts: List<String>, suffix: List<String>): Boolean {
    if (parts.size >= suffix.size && parts.takeLast(suffix.size) == suffix) return true
    if (suffix == listOf("v1", "chat", "completions")) {
        return parts.size >= 2 && parts.takeLast(2) == listOf("chat", "completions")
    }
    if (suffix == listOf("v1", "messages")) {
        return parts.size >= suffix.size && parts.last() == "messages"
    }
    return false
}

object CustomLlmEndpoint {
    const val ENDPOINT_HELP = "Use HTTPS. Plain HTTP is blocked so transcripts never travel in the clear."

    fun resolveEndpointUrl(raw: String, format: CustomLlmFormat): String? =
        com.phequals7.muesli.summaries.resolveEndpointUrl(raw, format)
}

data class CustomLlmRequestHeader(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val value: String = "",
)

sealed class CustomLlmHeaderException(message: String) : IllegalArgumentException(message) {
    class TooManyHeaders(val maximum: Int) :
        CustomLlmHeaderException("Custom LLM supports at most $maximum additional headers.")

    class MissingName :
        CustomLlmHeaderException("Enter a name for each Custom LLM header.")

    class InvalidName(val headerName: String) :
        CustomLlmHeaderException("$headerName is not a valid HTTP header name.")

    class ReservedName(val headerName: String) :
        CustomLlmHeaderException("$headerName is managed by Muesli and cannot be overridden.")

    class DuplicateName(val headerName: String) :
        CustomLlmHeaderException("$headerName is configured more than once.")

    class InvalidValue(val headerName: String) :
        CustomLlmHeaderException("$headerName contains an invalid header value.")
}

object CustomLlmHeaders {
    const val MAX_COUNT = 20

    private val reservedNames = setOf(
        "authorization",
        "connection",
        "content-length",
        "content-type",
        "host",
        "proxy-authorization",
        "te",
        "transfer-encoding",
        "upgrade",
        "x-api-key",
        "anthropic-version",
    )

    private val tokenPunctuation = "!#$%&'*+-.^_`|~".toSet()

    fun validateHeaders(headers: List<CustomLlmRequestHeader>): Map<String, String> {
        val configured = headers.filter { it.name.trim().isNotEmpty() || it.value.isNotEmpty() }
        if (configured.size > MAX_COUNT) {
            throw CustomLlmHeaderException.TooManyHeaders(MAX_COUNT)
        }

        val result = linkedMapOf<String, String>()
        val seenNormalized = mutableSetOf<String>()
        for (header in configured) {
            val name = header.name.trim()
            if (name.isEmpty()) throw CustomLlmHeaderException.MissingName()
            if (!isValidHeaderName(name)) throw CustomLlmHeaderException.InvalidName(name)
            val normalized = name.lowercase()
            if (normalized in reservedNames) throw CustomLlmHeaderException.ReservedName(name)
            if (!seenNormalized.add(normalized)) throw CustomLlmHeaderException.DuplicateName(name)
            val hasControlChar = header.value.any { ch ->
                val code = ch.code
                (code < 32 && code != 9) || code == 127
            }
            if (hasControlChar) throw CustomLlmHeaderException.InvalidValue(name)
            result[name] = header.value
        }
        return result
    }

    private fun isValidHeaderName(name: String): Boolean {
        if (name.isEmpty()) return false
        return name.all { ch ->
            ch in '0'..'9' || ch in 'A'..'Z' || ch in 'a'..'z' || ch in tokenPunctuation
        }
    }

    fun encodeHeaders(headers: List<CustomLlmRequestHeader>): String =
        buildJsonArray {
            headers.forEach { header ->
                add(
                    buildJsonObject {
                        put("name", header.name)
                        put("value", header.value)
                    },
                )
            }
        }.toString()

    fun decodeHeaders(raw: String?): List<CustomLlmRequestHeader> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val array: JsonArray = Json.parseToJsonElement(raw).jsonArray
            array.mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                CustomLlmRequestHeader(
                    name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    value = obj["value"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}

/** Snapshot of Custom LLM settings taken when a summary begins. */
data class CustomLlmSettings(
    val url: String = "",
    val format: CustomLlmFormat = CustomLlmFormat.OPENAI,
    val headers: List<CustomLlmRequestHeader> = emptyList(),
)

/**
 * Unsaved Custom LLM settings edited as a single unit and saved atomically.
 * Secrets are written first; if either write fails, both are rolled back and
 * non-secret preferences remain untouched.
 */
data class CustomLlmDraft(
    val url: String = "",
    val format: CustomLlmFormat = CustomLlmFormat.OPENAI,
    val apiKey: String = "",
    val headers: List<CustomLlmRequestHeader> = emptyList(),
    val model: String = "",
) {
    /** What must be fixed before saving, in field order; null when ready to save. */
    val saveBlocker: String?
        get() {
            if (resolveEndpointUrl(url, format) == null) return "Enter an HTTPS endpoint."
            if (format.requiresApiKey && apiKey.trim().isEmpty()) {
                return "Enter an API key for ${format.label}."
            }
            try {
                CustomLlmHeaders.validateHeaders(headers)
            } catch (e: CustomLlmHeaderException) {
                return e.message
            }
            if (model.trim().isEmpty()) return "Enter a model."
            return null
        }

    /** Normalized copy as it will be stored: trimmed, blank header rows dropped. */
    val normalized: CustomLlmDraft
        get() = copy(
            url = url.trim(),
            apiKey = apiKey.trim(),
            headers = headers
                .filter { it.name.trim().isNotEmpty() || it.value.isNotEmpty() }
                .map { it.copy(name = it.name.trim()) },
            model = model.trim(),
        )

    /** Compares stored values (ignoring header row ids and insignificant whitespace). */
    fun hasChanges(saved: CustomLlmDraft): Boolean {
        val a = normalized
        val b = saved.normalized
        return a.url != b.url ||
            a.format != b.format ||
            a.apiKey != b.apiKey ||
            a.model != b.model ||
            a.headers.map { it.name to it.value } != b.headers.map { it.name to it.value }
    }

    /**
     * Atomically writes secrets first (rolling back on error), then non-secret prefs.
     */
    fun save(
        loadApiKey: () -> String,
        saveApiKey: (String) -> Unit,
        loadHeaders: () -> List<CustomLlmRequestHeader>,
        saveHeaders: (List<CustomLlmRequestHeader>) -> Unit,
        savePrefs: (url: String, format: CustomLlmFormat, model: String) -> Unit,
    ) {
        val value = normalized
        val previousKey = loadApiKey()
        val previousHeaders = loadHeaders()
        try {
            saveApiKey(value.apiKey)
            saveHeaders(value.headers)
        } catch (e: Throwable) {
            runCatching { saveApiKey(previousKey) }
            runCatching { saveHeaders(previousHeaders) }
            throw e
        }
        savePrefs(value.url, value.format, value.model)
    }
}

/**
 * Replaces secrets in error text with `[redacted]` before displaying or saving.
 * Redacts longest-first so full URLs are scrubbed before their hostnames.
 * Values shorter than 4 characters are skipped to avoid mangling ordinary words.
 */
fun redactSecrets(text: String, secrets: List<String>): String {
    val values = secrets
        .map { it.trim() }
        .filter { it.length >= 4 }
        .distinct()
        .sortedByDescending { it.length }
    var result = text
    for (secret in values) {
        result = result.replace(secret, "[redacted]")
    }
    return result
}
