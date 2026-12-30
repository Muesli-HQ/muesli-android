package com.phequals7.muesli.model

import android.content.Context
import android.content.SharedPreferences
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

/** A downloadable regional TinyASR INT4 model pack from `TelegramMessenger/TinyASR`. */
data class TinyAsrPack(
    /** Stable pack identifier matching the `.tzf` stem (e.g. `"en-ru-uk"`). */
    val id: String,
    /** Concise human-readable title shown in Settings and the pack picker. */
    val title: String,
    /** Language and script codes inside the `.tzf` file (in upstream order). */
    val languageCodes: List<String>,
    /** Human-readable language names for search, badges, and model cards. */
    val languageNames: List<String>,
    /** Approximate compressed `.tzf.gz` size in MB (excluding the ~6.5 MB shared VAD/LID/para assets). */
    val modelSizeMB: Double,
) {
    /** Uncompressed model filename on disk (e.g. `"en-ru-uk.tzf"`). */
    val modelFileName: String get() = "$id.tzf"

    /** Compressed archive filename on Hugging Face (`models/<id>.tzf.gz`). */
    val compressedModelFileName: String get() = "$id.tzf.gz"

    /** Total compressed download size including Silero VAD, TinyLID, and TinyPar (~6.5 MB). */
    val totalDownloadSizeMB: Int get() = (modelSizeMB + TinyAsrPackCatalog.SHARED_ASSETS_SIZE_MB).roundToInt()

    val estimatedSizeLabel: String get() = "~$totalDownloadSizeMB MB"

    /** Required compressed files downloaded from `TelegramMessenger/TinyASR/models/`. */
    val compressedFiles: Set<String>
        get() = setOf(
            compressedModelFileName,
            TinyAsrPackCatalog.VAD_COMPRESSED_FILE_NAME,
            TinyAsrPackCatalog.LID_COMPRESSED_FILE_NAME,
            TinyAsrPackCatalog.PARA_COMPRESSED_FILE_NAME,
        )

    /** Required uncompressed files expected on disk after verified gunzip-on-install. */
    val installedFiles: Set<String>
        get() = setOf(
            modelFileName,
            TinyAsrPackCatalog.VAD_FILE_NAME,
            TinyAsrPackCatalog.LID_FILE_NAME,
            TinyAsrPackCatalog.PARA_FILE_NAME,
        )

    /** True if [query] matches the pack ID, title, or any language name/code. */
    fun matches(query: String): Boolean {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return true
        val needle = trimmed.lowercase(Locale.ROOT)
        if (id.lowercase(Locale.ROOT).contains(needle) || title.lowercase(Locale.ROOT).contains(needle)) {
            return true
        }
        if (languageNames.any { it.lowercase(Locale.ROOT).contains(needle) }) {
            return true
        }
        if (languageCodes.any { it.lowercase(Locale.ROOT).contains(needle) }) {
            return true
        }
        return false
    }
}

/**
 * Complete catalog of all 38 TinyASR packs (covering 75 languages and script variants)
 * hosted on Hugging Face under `TelegramMessenger/TinyASR`.
 */
object TinyAsrPackCatalog {
    const val REPOSITORY = "TelegramMessenger/TinyASR"

    /** Pinned Hugging Face revision matching Apache-2.0 licensed weights. */
    const val REVISION = "72d3693c9cebc8e41cdcf687e4d3c7f7dab0c92e"
    const val REMOTE_SUB_PATH = "models"

    const val VAD_FILE_NAME = "silero_vad.onnx"
    const val VAD_COMPRESSED_FILE_NAME = "silero_vad.onnx.gz"
    const val LID_FILE_NAME = "tinylid.bin"
    const val LID_COMPRESSED_FILE_NAME = "tinylid.bin.gz"
    const val PARA_FILE_NAME = "tinypar.tpar"
    const val PARA_COMPRESSED_FILE_NAME = "tinypar.tpar.gz"

    /**
     * Combined compressed size of `silero_vad.onnx.gz` (1.9 MB), `tinylid.bin.gz` (3.9 MB),
     * and `tinypar.tpar.gz` (0.7 MB).
     */
    const val SHARED_ASSETS_SIZE_MB = 6.5

    const val DEFAULT_PACK_ID = "en-ru-uk"

    /** All 38 regional packs from `TelegramMessenger/TinyASR/models/`. */
    val allPacks: List<TinyAsrPack> = listOf(
        TinyAsrPack(
            id = "en-ru-uk",
            title = "English, Russian, Ukrainian",
            languageCodes = listOf("en", "ru", "uk"),
            languageNames = listOf("English", "Russian", "Ukrainian"),
            modelSizeMB = 33.4,
        ),
        TinyAsrPack(
            id = "en-es-it-pt",
            title = "Spanish, Italian, Portuguese",
            languageCodes = listOf("es", "it", "pt"),
            languageNames = listOf("Spanish", "Italian", "Portuguese"),
            modelSizeMB = 32.2,
        ),
        TinyAsrPack(
            id = "fr-de",
            title = "French, German",
            languageCodes = listOf("fr", "de"),
            languageNames = listOf("French", "German"),
            modelSizeMB = 32.3,
        ),
        TinyAsrPack(
            id = "hi-mr-ur",
            title = "Hindi, Marathi, Urdu",
            languageCodes = listOf("hi", "hi-Deva", "mr", "mr-Deva", "ur"),
            languageNames = listOf("Hindi", "Marathi", "Urdu"),
            modelSizeMB = 31.8,
        ),
        TinyAsrPack(
            id = "zh",
            title = "Chinese (Simplified & Traditional)",
            languageCodes = listOf("zh-Hans", "zh-Hant"),
            languageNames = listOf("Chinese (Simplified)", "Chinese (Traditional)"),
            modelSizeMB = 37.2,
        ),
        TinyAsrPack(
            id = "ja",
            title = "Japanese",
            languageCodes = listOf("ja", "ja-Hira", "ja-Kana"),
            languageNames = listOf("Japanese", "Japanese (Hiragana)", "Japanese (Katakana)"),
            modelSizeMB = 37.0,
        ),
        TinyAsrPack(
            id = "ko",
            title = "Korean",
            languageCodes = listOf("ko"),
            languageNames = listOf("Korean"),
            modelSizeMB = 36.0,
        ),
        TinyAsrPack(
            id = "ar",
            title = "Arabic (Standard + 11 dialects)",
            languageCodes = listOf(
                "ar", "ar-EG", "ar-Levantine", "ar-Gulf", "ar-IQ", "ar-MA",
                "ar-DZ", "ar-TN", "ar-LY", "ar-SD", "ar-YE", "ar-MR",
            ),
            languageNames = listOf("Arabic"),
            modelSizeMB = 31.3,
        ),
        TinyAsrPack(
            id = "nl-sv-no-da-is-af",
            title = "Dutch, Swedish, Norwegian, Danish, Icelandic, Afrikaans",
            languageCodes = listOf("nl", "sv", "no-Bokmål", "no-Nynorsk", "da", "is", "af"),
            languageNames = listOf(
                "Dutch", "Swedish", "Norwegian (Bokmål)", "Norwegian (Nynorsk)",
                "Danish", "Icelandic", "Afrikaans",
            ),
            modelSizeMB = 36.5,
        ),
        TinyAsrPack(
            id = "pl-cs-sk",
            title = "Polish, Czech, Slovak",
            languageCodes = listOf("pl", "cs", "sk"),
            languageNames = listOf("Polish", "Czech", "Slovak"),
            modelSizeMB = 31.8,
        ),
        TinyAsrPack(
            id = "bg-sr-hr-bs-sl-mk",
            title = "Bulgarian, Serbian, Croatian, Bosnian, Slovenian, Macedonian",
            languageCodes = listOf("bg", "sr", "sr_latn", "hr", "bs", "sl", "mk"),
            languageNames = listOf(
                "Bulgarian", "Serbian (Cyrillic)", "Serbian (Latin)",
                "Croatian", "Bosnian", "Slovenian", "Macedonian",
            ),
            modelSizeMB = 35.8,
        ),
        TinyAsrPack(
            id = "tr-az",
            title = "Turkish, Azerbaijani",
            languageCodes = listOf("tr", "az"),
            languageNames = listOf("Turkish", "Azerbaijani"),
            modelSizeMB = 31.3,
        ),
        TinyAsrPack(
            id = "id-ms",
            title = "Indonesian, Malay",
            languageCodes = listOf("id", "ms"),
            languageNames = listOf("Indonesian", "Malay"),
            modelSizeMB = 31.3,
        ),
        TinyAsrPack(
            id = "vi",
            title = "Vietnamese",
            languageCodes = listOf("vi"),
            languageNames = listOf("Vietnamese"),
            modelSizeMB = 35.1,
        ),
        TinyAsrPack(
            id = "th-lo",
            title = "Thai, Lao",
            languageCodes = listOf("th", "lo"),
            languageNames = listOf("Thai", "Lao"),
            modelSizeMB = 35.1,
        ),
        TinyAsrPack(
            id = "ta-te-kn-ml",
            title = "Tamil, Telugu, Kannada, Malayalam",
            languageCodes = listOf("ta", "te", "kn", "ml"),
            languageNames = listOf("Tamil", "Telugu", "Kannada", "Malayalam"),
            modelSizeMB = 37.0,
        ),
        TinyAsrPack(
            id = "gu-bn-pa-si-or-as",
            title = "Gujarati, Bengali, Punjabi, Sinhala, Odia, Assamese",
            languageCodes = listOf("gu", "bn", "pa", "si", "or", "as"),
            languageNames = listOf("Gujarati", "Bengali", "Punjabi", "Sinhala", "Odia", "Assamese"),
            modelSizeMB = 36.5,
        ),
        TinyAsrPack(
            id = "bn",
            title = "Bengali (Dedicated)",
            languageCodes = listOf("bn"),
            languageNames = listOf("Bengali"),
            modelSizeMB = 34.2,
        ),
        TinyAsrPack(
            id = "fa",
            title = "Persian",
            languageCodes = listOf("fa"),
            languageNames = listOf("Persian"),
            modelSizeMB = 35.8,
        ),
        TinyAsrPack(
            id = "en-fa",
            title = "English, Persian",
            languageCodes = listOf("en", "fa"),
            languageNames = listOf("English", "Persian"),
            modelSizeMB = 30.1,
        ),
        TinyAsrPack(
            id = "he",
            title = "Hebrew",
            languageCodes = listOf("he"),
            languageNames = listOf("Hebrew"),
            modelSizeMB = 36.1,
        ),
        TinyAsrPack(
            id = "el",
            title = "Greek",
            languageCodes = listOf("el"),
            languageNames = listOf("Greek"),
            modelSizeMB = 34.2,
        ),
        TinyAsrPack(
            id = "hu-fi-et",
            title = "Hungarian, Finnish, Estonian",
            languageCodes = listOf("hu", "fi", "et"),
            languageNames = listOf("Hungarian", "Finnish", "Estonian"),
            modelSizeMB = 36.2,
        ),
        TinyAsrPack(
            id = "ro-sq",
            title = "Romanian, Albanian",
            languageCodes = listOf("ro", "sq"),
            languageNames = listOf("Romanian", "Albanian"),
            modelSizeMB = 35.1,
        ),
        TinyAsrPack(
            id = "lt-lv",
            title = "Lithuanian, Latvian",
            languageCodes = listOf("lt", "lv"),
            languageNames = listOf("Lithuanian", "Latvian"),
            modelSizeMB = 35.1,
        ),
        TinyAsrPack(
            id = "yue",
            title = "Cantonese",
            languageCodes = listOf("yue"),
            languageNames = listOf("Cantonese"),
            modelSizeMB = 37.9,
        ),
        TinyAsrPack(
            id = "uz",
            title = "Uzbek",
            languageCodes = listOf("uz-Latn", "uz-Latin-Russian", "uz-Cyrl"),
            languageNames = listOf("Uzbek (Latin)", "Uzbek (Mixed)", "Uzbek (Cyrillic)"),
            modelSizeMB = 34.2,
        ),
        TinyAsrPack(
            id = "kk-ky",
            title = "Kazakh, Kyrgyz",
            languageCodes = listOf("kk", "ky"),
            languageNames = listOf("Kazakh", "Kyrgyz"),
            modelSizeMB = 36.0,
        ),
        TinyAsrPack(
            id = "ka-hy",
            title = "Georgian, Armenian",
            languageCodes = listOf("ka", "hy"),
            languageNames = listOf("Georgian", "Armenian"),
            modelSizeMB = 35.1,
        ),
        TinyAsrPack(
            id = "ku",
            title = "Kurdish (Kurmanji & Sorani)",
            languageCodes = listOf("ku-Kurmanji", "ku-Sorani"),
            languageNames = listOf("Kurdish (Kurmanji)", "Kurdish (Sorani)"),
            modelSizeMB = 35.1,
        ),
        TinyAsrPack(
            id = "tt-ba",
            title = "Tatar, Bashkir",
            languageCodes = listOf("tt", "ba"),
            languageNames = listOf("Tatar", "Bashkir"),
            modelSizeMB = 36.0,
        ),
        TinyAsrPack(
            id = "be",
            title = "Belarusian",
            languageCodes = listOf("be"),
            languageNames = listOf("Belarusian"),
            modelSizeMB = 35.1,
        ),
        TinyAsrPack(
            id = "am",
            title = "Amharic",
            languageCodes = listOf("am"),
            languageNames = listOf("Amharic"),
            modelSizeMB = 35.0,
        ),
        TinyAsrPack(
            id = "my",
            title = "Burmese",
            languageCodes = listOf("my"),
            languageNames = listOf("Burmese"),
            modelSizeMB = 34.2,
        ),
        TinyAsrPack(
            id = "en-km",
            title = "Khmer",
            languageCodes = listOf("km"),
            languageNames = listOf("Khmer"),
            modelSizeMB = 30.1,
        ),
        TinyAsrPack(
            id = "mn",
            title = "Mongolian",
            languageCodes = listOf("mn"),
            languageNames = listOf("Mongolian"),
            modelSizeMB = 35.0,
        ),
        TinyAsrPack(
            id = "tg",
            title = "Tajik",
            languageCodes = listOf("tg"),
            languageNames = listOf("Tajik"),
            modelSizeMB = 35.0,
        ),
        TinyAsrPack(
            id = "tk",
            title = "Turkmen",
            languageCodes = listOf("tk"),
            languageNames = listOf("Turkmen"),
            modelSizeMB = 35.0,
        ),
    )

    val defaultPack: TinyAsrPack = checkNotNull(pack(DEFAULT_PACK_ID))

    fun pack(id: String): TinyAsrPack? = allPacks.firstOrNull { it.id == id }

    /** All distinct language/script names covered across all 38 packs. */
    val allLanguageNames: List<String> by lazy {
        allPacks.flatMap { it.languageNames }.distinct().sorted()
    }

    /** Returns the pinned Hugging Face resolve URL for a file under `models/`. */
    fun remoteUrl(fileName: String): String =
        "https://huggingface.co/$REPOSITORY/resolve/$REVISION/$REMOTE_SUB_PATH/$fileName"

    /** Chooses the best default pack for the user's preferred locales, falling back to `en-ru-uk`. */
    fun recommendedPack(
        preferredLanguages: List<String> = listOf(Locale.getDefault().toLanguageTag()),
    ): TinyAsrPack {
        for (raw in preferredLanguages) {
            val normalized = raw.replace('_', '-').lowercase(Locale.ROOT)
            val base = normalized.substringBefore('-')
            if (base == "nb" || base == "nn" || base == "no") {
                pack("nl-sv-no-da-is-af")?.let { return it }
            }
            if (base == "yue") {
                pack("yue")?.let { return it }
            }
            if (base == "bn") {
                pack("bn")?.let { return it }
            }
            if (base == "fa") {
                pack("fa")?.let { return it }
            }
            allPacks.firstOrNull { pack ->
                pack.languageCodes.any { code ->
                    val c = code.replace('_', '-').lowercase(Locale.ROOT)
                    c == normalized || c.substringBefore('-') == base
                }
            }?.let { return it }
        }
        return defaultPack
    }

    /** Base language code (before the first `-` or `_`), lowercased. */
    fun baseLanguageCode(code: String): String {
        val lower = code.replace('_', '-').lowercase(Locale.ROOT)
        return lower.substringBefore('-')
    }

    /**
     * Spoken-language identity used by TinyLID. Script-only or dialect variants
     * (`zh-Hans`/`zh-Hant`, `sr`/`sr_latn`, `uz-Latn`/`uz-Cyrl`, `ar-*`) share one
     * spoken identity, while distinct spoken classes under a shared ISO prefix
     * (`ku-Kurmanji` vs `ku-Sorani`, per `tinylid.h`) stay separate.
     */
    fun spokenLanguageKey(code: String): String {
        val lower = code.replace('_', '-').lowercase(Locale.ROOT)
        if (lower == "ku-kurmanji" || lower == "ku-sorani") return lower
        return baseLanguageCode(lower)
    }

    fun distinctSpokenLanguageKeys(codes: Collection<String>): Set<String> =
        codes.mapTo(linkedSetOf()) { spokenLanguageKey(it) }

    /**
     * Resolves an exact, case-insensitive, or base-language match inside [availableLanguages].
     */
    fun resolveLanguageCode(availableLanguages: List<String>, code: String): String? {
        val trimmed = code.trim()
        if (trimmed.isEmpty()) return null
        val target = trimmed.replace('_', '-').lowercase(Locale.ROOT)
        availableLanguages.firstOrNull {
            it.replace('_', '-').lowercase(Locale.ROOT) == target
        }?.let { return it }
        val targetBase = baseLanguageCode(target)
        return availableLanguages.firstOrNull { baseLanguageCode(it) == targetBase }
    }

    /**
     * Selects the closest language/script code in [availableLanguages] for [preferredLocales],
     * preserving script subtags (`zh-Hant-TW` -> `zh-Hant`, `sr-Latn-RS` -> `sr_latn`)
     * before falling back to base language codes.
     */
    fun preferredLanguage(
        availableLanguages: List<String>,
        preferredLocales: List<String> = listOf(Locale.getDefault().toLanguageTag()),
    ): String {
        if (availableLanguages.isEmpty()) return ""
        val normalizedAvailable = availableLanguages.map {
            it to it.replace('_', '-').lowercase(Locale.ROOT)
        }

        for (rawLocale in preferredLocales) {
            val normalized = rawLocale.replace('_', '-').lowercase(Locale.ROOT)
            normalizedAvailable.firstOrNull { it.second == normalized }?.let { return it.first }

            val parts = normalized.split('-').filter { it.isNotEmpty() }
            val lang = parts.firstOrNull() ?: continue
            val script = parts.drop(1).firstOrNull { it.length == 4 && it.all { ch -> ch in 'a'..'z' } }
            if (script != null) {
                val langScript = "$lang-$script"
                normalizedAvailable.firstOrNull { it.second == langScript }?.let { return it.first }
            }

            if (lang == "nb" || lang == "nn") {
                availableLanguages.firstOrNull { code ->
                    val lc = code.lowercase(Locale.ROOT)
                    if (lang == "nn") lc.contains("nynorsk") else lc.contains("bokm")
                }?.let { return it }
            }
            if (lang == "kmr") {
                normalizedAvailable.firstOrNull { it.second == "ku-kurmanji" }?.let { return it.first }
            }
            if (lang == "ckb") {
                normalizedAvailable.firstOrNull { it.second == "ku-sorani" }?.let { return it.first }
            }

            availableLanguages.firstOrNull { baseLanguageCode(it) == lang }?.let { return it }
        }
        return availableLanguages.first()
    }

    /**
     * Reorders [candidates] so that within each spoken-language group (`no-Bokmål`/`no-Nynorsk`,
     * `sr`/`sr_latn`, `hi`/`hi-Deva`), the variant matching [preferredLocales] appears first.
     * Per `tinylid.h`, `tinylid_detect` always returns the first listed spelling variant for a
     * detected spoken language.
     */
    fun orderedCandidates(
        candidates: List<String>,
        preferredLocales: List<String> = listOf(Locale.getDefault().toLanguageTag()),
    ): List<String> {
        if (candidates.size <= 1) return candidates
        val groups = linkedMapOf<String, MutableList<String>>()
        for (code in candidates) {
            groups.getOrPut(spokenLanguageKey(code)) { mutableListOf() }.add(code)
        }
        val result = ArrayList<String>(candidates.size)
        for (variants in groups.values) {
            if (variants.size > 1) {
                val preferred = preferredLanguage(variants, preferredLocales)
                val idx = variants.indexOf(preferred)
                if (idx > 0) {
                    variants.removeAt(idx)
                    variants.add(0, preferred)
                }
            }
            result.addAll(variants)
        }
        return result
    }

    /**
     * Validates a persisted language override against [pack]'s supported language codes.
     * Returns `null` for automatic selection via TinyLID + locale preference.
     */
    fun validLanguageOverride(savedCode: String?, pack: TinyAsrPack): String? {
        if (savedCode.isNullOrBlank()) return null
        return savedCode.takeIf { pack.languageCodes.contains(it) }
    }
}

/**
 * Persists the user's active TinyASR pack (and optional explicit language code override)
 * in `muesli_prefs`.
 */
object TinyAsrPreferences {
    const val PREFS_NAME = "muesli_prefs"
    const val SELECTED_PACK_KEY = "muesli.tinyasr.selectedPackID"
    const val LANGUAGE_OVERRIDE_PREFIX = "muesli.tinyasr.languageOverride."

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun selectedPack(context: Context): TinyAsrPack {
        val savedId = prefs(context).getString(SELECTED_PACK_KEY, null)
        if (savedId != null) {
            TinyAsrPackCatalog.pack(savedId)?.let { return it }
        }
        return TinyAsrPackCatalog.recommendedPack()
    }

    fun setSelectedPack(context: Context, pack: TinyAsrPack) {
        prefs(context).edit().putString(SELECTED_PACK_KEY, pack.id).apply()
    }

    /**
     * Optional explicit language/script code for [pack] (`null` means automatic via `tinylid`
     * + locale preference).
     */
    fun languageOverride(context: Context, pack: TinyAsrPack): String? {
        val raw = prefs(context).getString(LANGUAGE_OVERRIDE_PREFIX + pack.id, null)
        return TinyAsrPackCatalog.validLanguageOverride(raw, pack)
    }

    fun setLanguageOverride(context: Context, pack: TinyAsrPack, code: String?) {
        val key = LANGUAGE_OVERRIDE_PREFIX + pack.id
        val valid = TinyAsrPackCatalog.validLanguageOverride(code, pack)
        prefs(context).edit().apply {
            if (valid != null) putString(key, valid) else remove(key)
        }.apply()
    }

    /** Local directory where uncompressed files for [pack] are stored. */
    fun packDirectory(context: Context, pack: TinyAsrPack): File =
        File(context.applicationContext.filesDir, "tinyasr/${pack.id}")

    /** Returns true when all required uncompressed files for [pack] exist and are non-empty. */
    fun isPackInstalled(context: Context, pack: TinyAsrPack): Boolean {
        val dir = packDirectory(context, pack)
        if (!dir.isDirectory) return false
        return pack.installedFiles.all { fileName ->
            val file = File(dir, fileName)
            file.isFile && file.length() > 0L
        }
    }
}
