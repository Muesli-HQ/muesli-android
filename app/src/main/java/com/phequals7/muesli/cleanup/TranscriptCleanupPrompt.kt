package com.phequals7.muesli.cleanup

/**
 * Prompt and output checks for the Muesli cleanup fine-tune (Qwen3.5 0.8B).
 * Pure-Kotlin port of iOS `TranscriptCleanupPrompt.swift` (which itself ports
 * macOS `MuesliCleanupV2Prompt` and its output guards), keeping prompt framing
 * identical across `qwen35-0.8b-muesli-cleanup-v12-gguf` and v15/v16 MLX builds.
 *
 * Keep aligned with `common/data/build_gemma_manifest.py` in asr-finetune.
 */
object TranscriptCleanupPrompt {
    const val SYSTEM_PROMPT =
        "Clean up speech-to-text transcription. Only make changes when there is a clear error. If the text is already correct, output it exactly as-is.\n" +
            "\n" +
            "The user input may include an <APP-CONTEXT> section with focused app, document, URL, selected text, or OCR screen text. Use it only to resolve obvious transcription errors, names, acronyms, and formatting intent. Never copy app context into the output unless the user dictated it.\n" +
            "\n" +
            "You may: fix obvious misspellings, remove filler words (um, uh, like), apply 'scratch that' deletions, and format numbered or bullet lists when dictated.\n" +
            "\n" +
            "Do not: paraphrase, reword, add words, remove meaningful words, change the meaning in any way, wrap the output in markdown, code fences, tags, labels, or commentary, or repeat the output more than once. Preserve the speaker's original phrasing."

    /** The token that ends the model's reply. */
    const val STOP_TOKEN = "<|im_end|>"

    /** Maximum length of text placed inside `<APP-CONTEXT>...</APP-CONTEXT>`. */
    const val MAX_APP_CONTEXT_CHARS = 1_200

    /** The start every model input shares, so its prompt state can be reused. */
    const val SHARED_PREFIX = "<|im_start|>user\n$SYSTEM_PROMPT\n\n"

    /**
     * The full model input in the training layout. The fine-tune was trained
     * on this raw ChatML framing with an empty think block, not a chat template.
     */
    fun modelInput(text: String, appContext: String? = null): String =
        "<|im_start|>user\n" + request(text, appContext) +
            "$STOP_TOKEN\n<|im_start|>assistant\n<think>\n\n</think>\n\n"

    fun request(text: String, appContext: String? = null): String {
        val context = if (!appContext.isNullOrEmpty()) {
            "<APP-CONTEXT>\n${appContext.take(MAX_APP_CONTEXT_CHARS)}\n</APP-CONTEXT>\n\n"
        } else {
            ""
        }
        return "$SYSTEM_PROMPT\n\n$context$text"
    }

    data class Verdict(
        val text: String,
        val didFallback: Boolean,
    )

    /**
     * Returns the cleaned text, or the input when the reply looks wrong: cut
     * off, empty, much longer than the input, or an assistant-style answer.
     */
    fun check(output: String, input: String, generationCompleted: Boolean = true): Verdict {
        val cleaned = normalize(stripLeadingMarkers(output, input), input)
        val rejected = !generationCompleted ||
            cleaned.isEmpty() ||
            cleaned.length > input.length * 3 ||
            shouldFallbackToInput(cleaned, input)
        return Verdict(text = if (rejected) input else cleaned, didFallback = rejected)
    }

    // ────────────── Output cleanup (macOS `MuesliCleanupV2Prompt.cleanOutput`) ──────────────

    private val LEADING_MODEL_WORD = Regex("""^model\b""", RegexOption.IGNORE_CASE)
    private val PROMPT_PARAGRAPHS = SYSTEM_PROMPT.split("\n\n").filter { it.length >= 30 }
    private val APP_CONTEXT_MARKERS = listOf("</APP-CONTEXT>", "<APP-CONTEXT>")

    fun stripLeadingMarkers(output: String, input: String = ""): String {
        var text = output.trim()
        // A dictated opening word is content, even when formatting puts it on its own line.
        val inputStartsWithModel = LEADING_MODEL_WORD.containsMatchIn(input.trim())
        while (text.isNotEmpty()) {
            val previous = text
            if (!inputStartsWithModel) {
                if (text == "model") {
                    text = ""
                } else if (text.startsWith("model\n")) {
                    text = text.removePrefix("model\n")
                }
            }
            for (marker in APP_CONTEXT_MARKERS) {
                if (text.startsWith(marker)) {
                    text = text.removePrefix(marker).trim()
                }
            }
            for (paragraph in PROMPT_PARAGRAPHS) {
                if (text == paragraph || text.startsWith("$paragraph\n")) {
                    text = text.removePrefix(paragraph).trim()
                }
            }
            text = text.trim()
            if (text == previous) break
        }
        return text
    }

    // ────────────── (macOS `TranscriptCleanupClient.cleanOutput`) ──────────────

    private val CRLF_REGEX = Regex("""\r\n?""")
    private val SPACE_BEFORE_PUNCT_REGEX = Regex("""[ \t]+([,;:!?]|\.(?![./\w]))""")
    private val MULTI_SPACE_REGEX = Regex("""(?<=\S)[ \t]{2,}""")
    private val TRAILING_LINE_SPACE_REGEX = Regex("""(?m)[ \t]+$""")
    private val SPACE_BEFORE_NEWLINE_REGEX = Regex("""[ \t]*\n""")
    private val EXCESS_NEWLINES_REGEX = Regex("""\n{3,}""")

    fun normalize(text: String, input: String = ""): String {
        if (text.isEmpty()) return text
        var result = stripWrappers(text, input)
        result = CRLF_REGEX.replace(result, "\n")
        result = SPACE_BEFORE_PUNCT_REGEX.replace(result, "$1")
        result = MULTI_SPACE_REGEX.replace(result, " ")
        result = TRAILING_LINE_SPACE_REGEX.replace(result, "")
        result = SPACE_BEFORE_NEWLINE_REGEX.replace(result, "\n")
        result = EXCESS_NEWLINES_REGEX.replace(result, "\n\n")
        return result.trim()
    }

    // ────────────── (macOS `Qwen3PostProcessorOutputCleaner`) ──────────────

    private val HEADING_LABEL = Regex(
        """(?im)^\s*(?:[#>*-]+\s*)?(?:\*\*|__)?(?:transcription|cleaned transcription|output|response)(?:\*\*|__)?\s*:\s*""",
    )

    private val WRAPPER_RULES_PREFIX: List<Pair<Regex, String>> = listOf(
        Regex("""<think>[\s\S]*?</think>""") to " ",
        Regex("""(?is)<think\b[^>]*>[\s\S]*$""") to " ",
        Regex("""<\|im_(?:start|end)\|>""") to " ",
        Regex("""```[A-Za-z0-9_-]*\s*""") to " ",
        Regex("""```""") to " ",
        Regex("""^`+|`+$""") to " ",
        Regex("""\[end of text\]""") to " ",
    )

    private val WRAPPER_RULES_SUFFIX: List<Pair<Regex, String>> = listOf(
        Regex("""(?im)^\s*(?:\*\*|__)([^*\n_]{1,80})(?:\*\*|__)\s*$""") to "$1",
        MULTI_SPACE_REGEX to " ",
        SPACE_BEFORE_PUNCT_REGEX to "$1",
    )

    /**
     * Removes wrappers the model adds. A heading such as "Output:" stays when
     * the user dictated it.
     */
    fun stripWrappers(text: String, input: String = ""): String {
        if (text.isEmpty()) return text
        val userDictatedHeading = HEADING_LABEL.containsMatchIn(input)
        var result = text
        for ((pattern, template) in WRAPPER_RULES_PREFIX) {
            result = pattern.replace(result, template)
        }
        if (!userDictatedHeading) {
            result = HEADING_LABEL.replace(result, "")
        }
        for ((pattern, template) in WRAPPER_RULES_SUFFIX) {
            result = pattern.replace(result, template)
        }
        return result.trim()
    }

    private val ASSISTANT_MARKERS = listOf(
        "the user is asking",
        "**analysis:**",
        "analysis:",
        "**action plan:**",
        "action plan:",
        "grammar/spelling:",
        "meaning:",
        "remove the filler word",
    )

    fun shouldFallbackToInput(cleaned: String, input: String): Boolean {
        val trimmed = cleaned.trim()
        if (trimmed.isEmpty()) return true
        if (isPlaceholderOutput(trimmed)) return true

        val lower = trimmed.lowercase()
        if (ASSISTANT_MARKERS.any { lower.contains(it) }) return true
        if (repliesInsteadOfCleaning(trimmed, input)) return true

        val inputLength = maxOf(input.trim().length, 1)
        // Cleanup should usually compress text. Treat expansion as a hallucination
        // signal, with a lower absolute floor for short dictations.
        val expansion = trimmed.length.toDouble() / inputLength.toDouble()
        if (inputLength < 50) return expansion > 4.0 && trimmed.length > 80
        if (inputLength < 150) return expansion > 2.5 && trimmed.length > 150
        return expansion > 2.0 && trimmed.length > 200
    }

    /**
     * Cleanup keeps the speaker's words. A reply that mostly uses other words
     * ("I don't have access to train schedules.") answered the dictation
     * instead of cleaning it.
     */
    fun repliesInsteadOfCleaning(output: String, input: String): Boolean {
        val outputWords = contentWords(output)
        if (outputWords.size < 4) return false
        val inputWords = contentWords(input).toSet()
        val kept = outputWords.count { it in inputWords }
        return kept.toDouble() / outputWords.size.toDouble() < 0.5
    }

    private val NON_WORD_SPLIT = Regex("""[^\p{L}\p{N}'’]+""")

    private fun contentWords(text: String): List<String> =
        text.lowercase()
            .split(NON_WORD_SPLIT)
            .filter { it.length >= 3 }

    private const val PLACEHOLDER_CHARS = ".…-_,;:!?()[]{}"

    private fun isPlaceholderOutput(text: String): Boolean {
        val normalized = text.replace("…", "...").trim()
        if (normalized == "..." || normalized == ". . .") return true
        val punctuationOnly = normalized.all { it.isWhitespace() || it in PLACEHOLDER_CHARS }
        return punctuationOnly && normalized.length <= 8
    }
}
