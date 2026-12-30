package com.phequals7.muesli.cleanup

import android.content.Context
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Contract for an on-device transcript cleanup engine.
 * Implementations must never throw for normal fallback conditions (disabled,
 * insufficient RAM, missing model, timeout, or rejected output) — they return
 * the original `rawText`.
 */
interface CleanupEngine {
    val isRuntimeAvailable: Boolean
    val runtimeName: String

    suspend fun cleanUp(rawText: String, context: Context): String
    suspend fun prewarm(context: Context)
    suspend fun unload()
}

data class CleanupOutput(
    val raw: String,
    val text: String,
    val didFallback: Boolean,
    val runtime: String,
    val elapsedMs: Long,
)

/**
 * Android counterpart of iOS `QwenCleanupEngine` / `TranscriptCleaner`.
 *
 * Upstream model availability (verified via HuggingFace API):
 * - GGUF weights exist for v12: `Muesli-HQ/qwen35-0.8b-muesli-cleanup-v12-gguf`
 *   (`qwen35-0.8b-muesli-v12-Q4_K_M.gguf`, 529 MB).
 * - Newer v15 (used by iOS) and v16 releases are Apple MLX-only (plus v15 bf16
 *   safetensors), and no ONNX cleanup release is published.
 *
 * Because this Android build does not yet bundle a native `llama.cpp` JNI
 * inference runtime, [isRuntimeAvailable] is `false` and [cleanUp] gracefully
 * passes `rawText` through unchanged after performing preference, RAM, and
 * model-readiness checks. Once a `llama.cpp` runtime is integrated, flip
 * [isRuntimeAvailable] and wire inference + [TranscriptCleanupPrompt.check].
 */
object QwenCleanupEngine : CleanupEngine {
    /** Maximum generated tokens per cleanup pass (matches macOS/iOS). */
    const val MAX_OUTPUT_TOKENS: Int = 1024

    /** Longest time a transcript waits for cleanup before falling back. */
    const val TIMEOUT_MS: Long = 10_000L

    override val isRuntimeAvailable: Boolean = false
    override val runtimeName: String = "unavailable"

    override suspend fun cleanUp(rawText: String, context: Context): String {
        if (rawText.isBlank()) return rawText
        if (!TranscriptCleanupPreferences.isEnabled(context)) return rawText
        if (!CleanupDeviceCompatibility.isDeviceSupported(context)) return rawText
        if (!isRuntimeAvailable) return rawText
        val store = CleanupModelStore.getInstance(context)
        if (!store.isReady) return rawText

        val result = withTimeoutOrNull(TIMEOUT_MS) {
            runInference(rawText, store)
        } ?: return rawText

        val verdict = TranscriptCleanupPrompt.check(
            output = result.raw,
            input = rawText,
            generationCompleted = !result.didFallback,
        )
        return verdict.text
    }

    override suspend fun prewarm(context: Context) {
        if (!isRuntimeAvailable) return
        if (!TranscriptCleanupPreferences.isEnabled(context)) return
        if (!CleanupDeviceCompatibility.isDeviceSupported(context)) return
        if (!CleanupModelStore.getInstance(context).isReady) return
        // Ready for future native llama.cpp warm-up.
    }

    override suspend fun unload() {
        // No native model weights loaded while llama.cpp runtime is unavailable.
    }

    private suspend fun runInference(rawText: String, store: CleanupModelStore): CleanupOutput? =
        null
}
