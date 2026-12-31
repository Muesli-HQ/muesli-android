package com.phequals7.muesli.model

import android.content.Context
import com.phequals7.muesli.data.SharedStore

/** Decoder architecture of an on-device ASR model (drives the sherpa-onnx config branch). */
enum class SpeechModelKind {
    NEMO_TRANSDUCER,
    NEMO_CTC,
    WHISPER,
    ONLINE_TRANSDUCER,
    ;

    val defaultFamily: SpeechModelFamily
        get() = when (this) {
            NEMO_TRANSDUCER, NEMO_CTC -> SpeechModelFamily.PARAKEET
            WHISPER -> SpeechModelFamily.WHISPER
            ONLINE_TRANSDUCER -> SpeechModelFamily.STREAMING
        }
}

/** Grouping for the Settings -> Models family cards (mirrors iOS LocalTranscriptionModelFamily). */
enum class SpeechModelFamily(val title: String) {
    PARAKEET("Parakeet"),
    WHISPER("Whisper"),
    STREAMING("Streaming"),
    ;

    val models: List<SpeechModel>
        get() = SpeechModels.byFamily(this)
}

/**
 * One downloadable on-device speech model.
 *
 * @param packagedAsTarBz2 when true the single file in [files] is a .tar.bz2
 *   archive (GitHub release distribution) that is extracted after download;
 *   [requiredOutputs] lists the extracted files that must exist.
 */
data class SpeechModel(
    val id: String,
    val displayName: String,
    val shortName: String,
    val capabilityLabel: String,
    val detail: String,
    val kind: SpeechModelKind,
    val files: List<ModelManager.ModelFile>,
    val packagedAsTarBz2: Boolean = false,
    val requiredOutputs: List<String> = emptyList(),
    val family: SpeechModelFamily = kind.defaultFamily,
    val languages: List<String> = emptyList(),
    val license: String? = null,
    val encoderFile: String = "encoder.int8.onnx",
    val decoderFile: String = "decoder.int8.onnx",
    val joinerFile: String = "joiner.int8.onnx",
    val tokensFile: String = "tokens.txt",
    val sherpaModelType: String = "",
    val whisperLanguage: String = "en",
) {
    val totalSizeBytes: Long get() = files.sumOf { it.sizeBytes }

    /** Files that must exist for the model to be considered usable. */
    val expectedFiles: List<String>
        get() = if (packagedAsTarBz2) requiredOutputs else files.map { it.name }

    /** True for true streaming recognizers (word-by-word partial transcripts via OnlineRecognizer). */
    val supportsRealtimeStreaming: Boolean
        get() = kind == SpeechModelKind.ONLINE_TRANSDUCER

    /** Short chip label describing the decoder architecture. */
    val architectureLabel: String
        get() = when (kind) {
            SpeechModelKind.NEMO_TRANSDUCER -> "TDT"
            SpeechModelKind.NEMO_CTC -> "CTC"
            SpeechModelKind.WHISPER -> "Whisper"
            SpeechModelKind.ONLINE_TRANSDUCER -> "Streaming"
        }
}

/**
 * Catalog of on-device ASR models, mirroring the muesli-ios model picker
 * (LocalTranscriptionModel). All run through the same sherpa-onnx runtime;
 * they differ in decoder architecture, streaming support, and download size.
 */
object SpeechModels {

    private val PARAKEET_V3_LANGUAGES = listOf(
        "Bulgarian", "Croatian", "Czech", "Danish", "Dutch",
        "English", "Estonian", "Finnish", "French", "German",
        "Greek", "Hungarian", "Italian", "Latvian", "Lithuanian",
        "Maltese", "Polish", "Portuguese", "Romanian", "Slovak",
        "Slovenian", "Spanish", "Swedish", "Russian", "Ukrainian",
    ).sorted()

    private val WHISPER_MULTILINGUAL_LANGUAGES = listOf(
        "Afrikaans", "Albanian", "Amharic", "Arabic", "Armenian", "Assamese",
        "Azerbaijani", "Bashkir", "Basque", "Belarusian", "Bengali", "Bosnian",
        "Breton", "Bulgarian", "Burmese", "Cantonese", "Catalan", "Chinese",
        "Croatian", "Czech", "Danish", "Dutch", "English", "Estonian", "Faroese",
        "Finnish", "French", "Galician", "Georgian", "German", "Greek", "Gujarati",
        "Haitian Creole", "Hausa", "Hawaiian", "Hebrew", "Hindi", "Hungarian",
        "Icelandic", "Indonesian", "Italian", "Japanese", "Javanese", "Kannada",
        "Kazakh", "Khmer", "Korean", "Lao", "Latin", "Latvian", "Lingala",
        "Lithuanian", "Luxembourgish", "Macedonian", "Malagasy", "Malay",
        "Malayalam", "Maltese", "Maori", "Marathi", "Mongolian", "Nepali",
        "Norwegian", "Nynorsk", "Occitan", "Pashto", "Persian", "Polish",
        "Portuguese", "Punjabi", "Romanian", "Russian", "Sanskrit", "Serbian",
        "Shona", "Sindhi", "Sinhala", "Slovak", "Slovenian", "Somali", "Spanish",
        "Sundanese", "Swahili", "Swedish", "Tagalog", "Tajik", "Tamil", "Tatar",
        "Telugu", "Thai", "Tibetan", "Turkish", "Turkmen", "Ukrainian", "Urdu",
        "Uzbek", "Vietnamese", "Welsh", "Yiddish", "Yoruba",
    )

    /** iOS parity: Parakeet v3 600M multilingual (FluidAudio parakeet-v3). */
    val PARAKEET_V3 = SpeechModel(
        id = "parakeet-tdt-0.6b-v3-int8",
        displayName = "Parakeet v3 600M",
        shortName = "Parakeet v3",
        capabilityLabel = "Multilingual · 25 languages",
        detail = "Fast, reliable dictation in 25 languages.",
        kind = SpeechModelKind.NEMO_TRANSDUCER,
        files = listOf(
            ModelManager.ModelFile(
                "tokens.txt",
                "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/main/tokens.txt",
                103_936L,
            ),
            ModelManager.ModelFile(
                "joiner.int8.onnx",
                "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/main/joiner.int8.onnx",
                6_000_000L,
            ),
            ModelManager.ModelFile(
                "decoder.int8.onnx",
                "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/main/decoder.int8.onnx",
                11_000_000L,
            ),
            ModelManager.ModelFile(
                "encoder.int8.onnx",
                "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/main/encoder.int8.onnx",
                651_000_000L,
            ),
        ),
        family = SpeechModelFamily.PARAKEET,
        languages = PARAKEET_V3_LANGUAGES,
        license = "CC BY 4.0",
        encoderFile = "encoder.int8.onnx",
        decoderFile = "decoder.int8.onnx",
        joinerFile = "joiner.int8.onnx",
        tokensFile = "tokens.txt",
        sherpaModelType = "nemo_transducer",
    )

    /**
     * iOS parity: Parakeet 110M English (the iOS default). Distributed only as
     * a tar.bz2 on the sherpa-onnx GitHub release (the HuggingFace mirror has
     * no per-file downloads), so it is extracted after download.
     */
    val PARAKEET_110M = SpeechModel(
        id = "parakeet-tdt-ctc-110m-en-36000-int8",
        displayName = "Parakeet 110M",
        shortName = "Parakeet 110M",
        capabilityLabel = "English only",
        detail = "English dictation with the fastest setup and a small download.",
        kind = SpeechModelKind.NEMO_CTC,
        files = listOf(
            ModelManager.ModelFile(
                "model.tar.bz2",
                "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-nemo-parakeet_tdt_ctc_110m-en-36000-int8.tar.bz2",
                126_000_000L,
            ),
        ),
        packagedAsTarBz2 = true,
        requiredOutputs = listOf("tokens.txt", "model.int8.onnx"),
        family = SpeechModelFamily.PARAKEET,
        languages = listOf("English"),
        license = "CC BY 4.0",
        tokensFile = "tokens.txt",
        sherpaModelType = "nemo_ctc",
    )

    /**
     * Whisper Tiny English (int8) from official k2-fsa/sherpa-onnx `asr-models` release.
     * Archive verified HTTP 200 (118,071,777 bytes).
     */
    val WHISPER_TINY_EN = SpeechModel(
        id = "whisper-tiny-en-int8",
        displayName = "Whisper Tiny English",
        shortName = "Whisper Tiny",
        capabilityLabel = "English only",
        detail = "The quickest English-only Whisper option for lightweight notes.",
        kind = SpeechModelKind.WHISPER,
        files = listOf(
            ModelManager.ModelFile(
                "model.tar.bz2",
                "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-tiny.en.tar.bz2",
                118_071_777L,
            ),
        ),
        packagedAsTarBz2 = true,
        requiredOutputs = listOf(
            "tiny.en-encoder.int8.onnx",
            "tiny.en-decoder.int8.onnx",
            "tiny.en-tokens.txt",
        ),
        family = SpeechModelFamily.WHISPER,
        languages = listOf("English"),
        license = "MIT",
        encoderFile = "tiny.en-encoder.int8.onnx",
        decoderFile = "tiny.en-decoder.int8.onnx",
        tokensFile = "tiny.en-tokens.txt",
        sherpaModelType = "whisper",
        whisperLanguage = "en",
    )

    /**
     * Whisper Small English (int8) from official k2-fsa/sherpa-onnx `asr-models` release.
     * Archive verified HTTP 200 (635,693,775 bytes).
     */
    val WHISPER_SMALL_EN = SpeechModel(
        id = "whisper-small-en-int8",
        displayName = "Whisper Small English",
        shortName = "Whisper Small",
        capabilityLabel = "English only",
        detail = "A balanced English-only Whisper option for everyday dictation.",
        kind = SpeechModelKind.WHISPER,
        files = listOf(
            ModelManager.ModelFile(
                "model.tar.bz2",
                "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-small.en.tar.bz2",
                635_693_775L,
            ),
        ),
        packagedAsTarBz2 = true,
        requiredOutputs = listOf(
            "small.en-encoder.int8.onnx",
            "small.en-decoder.int8.onnx",
            "small.en-tokens.txt",
        ),
        family = SpeechModelFamily.WHISPER,
        languages = listOf("English"),
        license = "MIT",
        encoderFile = "small.en-encoder.int8.onnx",
        decoderFile = "small.en-decoder.int8.onnx",
        tokensFile = "small.en-tokens.txt",
        sherpaModelType = "whisper",
        whisperLanguage = "en",
    )

    /**
     * Whisper Large v3 Turbo (int8) from official k2-fsa/sherpa-onnx `asr-models` release.
     * Archive verified HTTP 200 (563,790,207 bytes). Auto-detects language across 99+ languages.
     */
    val WHISPER_TURBO = SpeechModel(
        id = "whisper-large-v3-turbo-int8",
        displayName = "Whisper Large v3 Turbo",
        shortName = "Whisper Turbo",
        capabilityLabel = "Multilingual · 99+ languages",
        detail = "Whisper's strongest multilingual option, for mixed languages and difficult audio.",
        kind = SpeechModelKind.WHISPER,
        files = listOf(
            ModelManager.ModelFile(
                "model.tar.bz2",
                "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-turbo.tar.bz2",
                563_790_207L,
            ),
        ),
        packagedAsTarBz2 = true,
        requiredOutputs = listOf(
            "turbo-encoder.int8.onnx",
            "turbo-decoder.int8.onnx",
            "turbo-tokens.txt",
        ),
        family = SpeechModelFamily.WHISPER,
        languages = WHISPER_MULTILINGUAL_LANGUAGES,
        license = "MIT",
        encoderFile = "turbo-encoder.int8.onnx",
        decoderFile = "turbo-decoder.int8.onnx",
        tokensFile = "turbo-tokens.txt",
        sherpaModelType = "whisper",
        whisperLanguage = "",
    )

    /**
     * Streaming Zipformer English 20M (Apache 2.0) via OnlineRecognizer.
     * Archive verified HTTP 200 (127,887,156 bytes).
     */
    val STREAMING_ZIPFORMER_EN_20M = SpeechModel(
        id = "streaming-zipformer-en-20m-int8",
        displayName = "Streaming Zipformer 20M",
        shortName = "Zipformer 20M",
        capabilityLabel = "English realtime",
        detail = "Live English text as you speak, for voice notes and meetings.",
        kind = SpeechModelKind.ONLINE_TRANSDUCER,
        files = listOf(
            ModelManager.ModelFile(
                "model.tar.bz2",
                "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17.tar.bz2",
                127_887_156L,
            ),
        ),
        packagedAsTarBz2 = true,
        requiredOutputs = listOf(
            "encoder-epoch-99-avg-1.int8.onnx",
            "decoder-epoch-99-avg-1.onnx",
            "joiner-epoch-99-avg-1.int8.onnx",
            "tokens.txt",
        ),
        family = SpeechModelFamily.STREAMING,
        languages = listOf("English"),
        license = "Apache 2.0",
        encoderFile = "encoder-epoch-99-avg-1.int8.onnx",
        decoderFile = "decoder-epoch-99-avg-1.onnx",
        joinerFile = "joiner-epoch-99-avg-1.int8.onnx",
        tokensFile = "tokens.txt",
        sherpaModelType = "zipformer",
    )

    /**
     * Streaming Zipformer English Kroko (ultra-compact 57 MB, CC BY-SA) via OnlineRecognizer.
     * Archive verified HTTP 200 (57,267,600 bytes).
     */
    val STREAMING_ZIPFORMER_EN_KROKO = SpeechModel(
        id = "streaming-zipformer-en-kroko",
        displayName = "Streaming Zipformer Kroko",
        shortName = "Zipformer Kroko",
        capabilityLabel = "English realtime",
        detail = "Compact live English text as you speak.",
        kind = SpeechModelKind.ONLINE_TRANSDUCER,
        files = listOf(
            ModelManager.ModelFile(
                "model.tar.bz2",
                "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-streaming-zipformer-en-kroko-2025-08-06.tar.bz2",
                57_267_600L,
            ),
        ),
        packagedAsTarBz2 = true,
        requiredOutputs = listOf(
            "encoder.onnx",
            "decoder.onnx",
            "joiner.onnx",
            "tokens.txt",
        ),
        family = SpeechModelFamily.STREAMING,
        languages = listOf("English"),
        license = "CC BY-SA",
        encoderFile = "encoder.onnx",
        decoderFile = "decoder.onnx",
        joinerFile = "joiner.onnx",
        tokensFile = "tokens.txt",
        sherpaModelType = "zipformer2",
    )

    val all: List<SpeechModel> = listOf(
        PARAKEET_110M,
        PARAKEET_V3,
        WHISPER_TINY_EN,
        WHISPER_SMALL_EN,
        WHISPER_TURBO,
        STREAMING_ZIPFORMER_EN_20M,
        STREAMING_ZIPFORMER_EN_KROKO,
    )

    val families: List<SpeechModelFamily> = SpeechModelFamily.entries

    /** Existing installs already have v3 downloaded, so it stays the default. */
    const val DEFAULT_ID = "parakeet-tdt-0.6b-v3-int8"

    fun byFamily(family: SpeechModelFamily): List<SpeechModel> =
        all.filter { it.family == family }

    fun byId(id: String?): SpeechModel = all.firstOrNull { it.id == id } ?: PARAKEET_V3

    /**
     * Pure selection resolver for existing and fresh installs:
     * explicit stored selection always wins; otherwise prefer already-downloaded
     * models (v3, then 110M, then any catalog model), falling back to 110M.
     */
    fun resolveSelected(storedId: String?, downloadedIds: Set<String>): SpeechModel {
        if (!storedId.isNullOrBlank()) return byId(storedId)
        if (PARAKEET_V3.id in downloadedIds) return PARAKEET_V3
        if (PARAKEET_110M.id in downloadedIds) return PARAKEET_110M
        all.firstOrNull { it.id in downloadedIds }?.let { return it }
        return PARAKEET_110M
    }

    fun selected(context: Context): SpeechModel {
        val appContext = context.applicationContext
        val storedId = SharedStore(appContext).selectedModelId
        if (storedId.isNotBlank()) return byId(storedId)
        val downloadedIds = all
            .filter { ModelManager(appContext, it).isDownloaded() }
            .map { it.id }
            .toSet()
        return resolveSelected(storedId, downloadedIds)
    }
}
