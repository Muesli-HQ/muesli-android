package com.phequals7.muesli.engine

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.phequals7.muesli.audio.AudioInputRouteManager
import com.phequals7.muesli.data.SharedStore
import com.phequals7.muesli.data.entity.CustomWord
import com.phequals7.muesli.model.TinyAsrPack
import com.phequals7.muesli.model.TinyAsrPackCatalog
import com.phequals7.muesli.model.TinyAsrPreferences
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable
import java.io.File
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.log10
import kotlin.math.sqrt

/** JNI bindings to `app/src/main/jniLibs/arm64-v8a/libtinyasr.so`. */
internal object TinyAsrNative {
    @Volatile
    private var loadAttempted = false

    @Volatile
    private var loadError: Throwable? = null

    fun ensureLoaded() {
        if (loadAttempted) {
            loadError?.let { throw UnsatisfiedLinkError("libtinyasr.so failed to load: ${it.message}") }
            return
        }
        synchronized(this) {
            if (!loadAttempted) {
                loadAttempted = true
                try {
                    System.loadLibrary("tinyasr")
                } catch (t: Throwable) {
                    loadError = t
                    throw t
                }
            }
        }
        loadError?.let { throw UnsatisfiedLinkError("libtinyasr.so failed to load: ${it.message}") }
    }

    external fun nativeVersion(): Int
    external fun nativePinToBigCores(): Int
    external fun nativeLoadModel(
        asrPath: String,
        vadPath: String,
        paraPath: String?,
        lidPath: String?,
        requestedThreads: Int,
        errorOut: Array<String>,
    ): Long

    external fun nativeFreeModel(handle: Long)
    external fun nativeChunkMs(handle: Long): Int
    external fun nativeHasPara(handle: Long): Boolean
    external fun nativeHasLid(handle: Long): Boolean
    external fun nativeLanguages(handle: Long): Array<String>
    external fun nativeDetectLanguage(
        handle: Long,
        pcm: FloatArray,
        length: Int,
        candidates: String,
        probOut: FloatArray,
    ): String?

    external fun nativeSessionNew(
        handle: Long,
        lang: String,
        beam: Int,
        lowCpu: Boolean,
        errorOut: Array<String>,
    ): Long

    external fun nativeSessionSetContext(
        sessionHandle: Long,
        title: String?,
        description: String?,
        caption: String?,
        score: Float,
    )

    external fun nativeSessionPush(
        sessionHandle: Long,
        pcm: FloatArray,
        offset: Int,
        length: Int,
    ): String?

    external fun nativeSessionFinish(sessionHandle: Long): String?
    external fun nativeSessionLang(sessionHandle: Long): String?
    external fun nativeSessionFree(sessionHandle: Long)

    external fun nativeFileNew(
        handle: Long,
        lang: String,
        beam: Int,
        errorOut: Array<String>,
    ): Long

    external fun nativeFileSetContext(
        fileHandle: Long,
        title: String?,
        description: String?,
        caption: String?,
        score: Float,
    )

    external fun nativeFilePush(
        fileHandle: Long,
        pcm: FloatArray,
        offset: Int,
        length: Int,
    )

    external fun nativeFileFinish(fileHandle: Long)
    external fun nativeFileNext(fileHandle: Long): String?
    external fun nativeFileProgress(fileHandle: Long): Float
    external fun nativeFilePosition(fileHandle: Long): Float
    external fun nativeFileLang(fileHandle: Long): String?
    external fun nativeFileFree(fileHandle: Long)
}

@Serializable
data class TinyAsrWord(
    val text: String,
    val start: Double = 0.0,
    val end: Double = 0.0,
    val join: Boolean = false,
)

sealed interface TinyAsrEvent {
    data class Commit(val words: List<TinyAsrWord>) : TinyAsrEvent
    data class Replace(val words: List<TinyAsrWord>) : TinyAsrEvent
    data class Partial(val open: List<TinyAsrWord>, val tail: List<TinyAsrWord>) : TinyAsrEvent
    data class Eou(val at: Double, val probability: Double) : TinyAsrEvent
}

data class TinyAsrContext(
    val title: String? = null,
    val description: String? = null,
    val caption: String? = null,
    val score: Float = 0f,
) {
    val isEmpty: Boolean
        get() = listOf(title, description, caption).all { it.isNullOrBlank() }
}

data class TinyAsrLanguageDetection(
    val code: String,
    val probability: Float,
    val didDetectSpeech: Boolean,
)

data class TinyAsrTranscription(
    val text: String,
    val words: List<TinyAsrWord>,
    val language: String,
)

object TinyAsrTextFormatting {
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class RawEvent(
        val type: String,
        val words: List<TinyAsrWord>? = null,
        val open: List<TinyAsrWord>? = null,
        val tail: List<TinyAsrWord>? = null,
        val at: Double? = null,
        val p: Double? = null,
    )

    /**
     * Formats TinyASR word tokens honoring `join` (for CJK characters, Khmer syllables,
     * and paragraph markers) without inserting stray spaces after line breaks.
     */
    fun format(words: List<TinyAsrWord>): String {
        if (words.isEmpty()) return ""
        val sb = StringBuilder()
        for (word in words) {
            if (word.text == "\n" || word.text == "\n\n") {
                sb.append(word.text)
                continue
            }
            if (sb.isNotEmpty() && !word.join && !sb.endsWith("\n")) {
                sb.append(' ')
            }
            sb.append(word.text)
        }
        return sb.toString().trim()
    }

    fun parseEvents(rawJson: String): List<TinyAsrEvent> {
        if (rawJson.isBlank()) return emptyList()
        val parsed = runCatching {
            json.decodeFromString<List<RawEvent>>(rawJson)
        }.getOrElse { return emptyList() }
        return parsed.mapNotNull { raw ->
            when (raw.type) {
                "commit" -> TinyAsrEvent.Commit(raw.words.orEmpty())
                "replace" -> TinyAsrEvent.Replace(raw.words.orEmpty())
                "partial" -> TinyAsrEvent.Partial(raw.open.orEmpty(), raw.tail.orEmpty())
                "eou" -> TinyAsrEvent.Eou(raw.at ?: 0.0, raw.p ?: 0.0)
                else -> null
            }
        }
    }

    fun parseWords(rawJson: String): List<TinyAsrWord> {
        if (rawJson.isBlank()) return emptyList()
        return runCatching {
            json.decodeFromString<List<TinyAsrWord>>(rawJson)
        }.getOrElse { emptyList() }
    }
}

/**
 * Immutable loaded TinyASR model bundle (`.tzf` recognizer + Silero VAD + optional
 * `tinypar` paragraph formatter + optional `tinylid` spoken language identifier).
 *
 * Uses ref-counting so active streaming/file sessions keep the native handle alive
 * even if a caller swaps or resets the shared model holder.
 */
class TinyAsrRuntime private constructor(
    internal val handle: Long,
    val languages: List<String>,
    val chunkMs: Int,
    val hasParagraphFormatter: Boolean,
    val hasLanguageIdentifier: Boolean,
) : Closeable {

    companion object {
        const val SAMPLE_RATE = 16_000

        val libraryVersion: Int
            get() {
                TinyAsrNative.ensureLoaded()
                return TinyAsrNative.nativeVersion()
            }

        fun load(
            asrFile: File,
            vadFile: File,
            paraFile: File? = null,
            lidFile: File? = null,
            threads: Int = 0,
        ): TinyAsrRuntime {
            TinyAsrNative.ensureLoaded()
            val errorOut = arrayOf("")
            val handle = TinyAsrNative.nativeLoadModel(
                asrPath = asrFile.absolutePath,
                vadPath = vadFile.absolutePath,
                paraPath = paraFile?.takeIf { it.isFile && it.length() > 0L }?.absolutePath,
                lidPath = lidFile?.takeIf { it.isFile && it.length() > 0L }?.absolutePath,
                requestedThreads = threads,
                errorOut = errorOut,
            )
            if (handle == 0L) {
                throw IllegalStateException(
                    errorOut[0].ifBlank { "TinyASR failed to load ${asrFile.name}" },
                )
            }
            val langs = TinyAsrNative.nativeLanguages(handle).toList()
            if (langs.isEmpty()) {
                TinyAsrNative.nativeFreeModel(handle)
                throw IllegalStateException("TinyASR model reports no languages: ${asrFile.name}")
            }
            return TinyAsrRuntime(
                handle = handle,
                languages = langs,
                chunkMs = TinyAsrNative.nativeChunkMs(handle),
                hasParagraphFormatter = TinyAsrNative.nativeHasPara(handle),
                hasLanguageIdentifier = TinyAsrNative.nativeHasLid(handle),
            )
        }
    }

    private val refCount = AtomicInteger(1)

    internal fun retain(): Boolean {
        while (true) {
            val current = refCount.get()
            if (current <= 0) return false
            if (refCount.compareAndSet(current, current + 1)) return true
        }
    }

    override fun close() {
        release()
    }

    fun release() {
        if (refCount.decrementAndGet() == 0) {
            TinyAsrNative.nativeFreeModel(handle)
        }
    }

    fun preferredLanguage(
        preferredLocales: List<String> = listOf(Locale.getDefault().toLanguageTag()),
    ): String = TinyAsrPackCatalog.preferredLanguage(languages, preferredLocales)

    fun resolvedLanguageCode(code: String): String? =
        TinyAsrPackCatalog.resolveLanguageCode(languages, code)

    /**
     * Detects the spoken language among [candidates] (or this model's languages) using `tinylid`.
     */
    fun detectLanguage(
        samples: FloatArray,
        length: Int = samples.size,
        candidates: List<String>? = null,
        fallback: String? = null,
    ): TinyAsrLanguageDetection {
        val allowed = if (!candidates.isNullOrEmpty()) candidates else languages
        val defaultCode = fallback?.let { resolvedLanguageCode(it) } ?: preferredLanguage()
        val effectiveLen = length.coerceIn(0, samples.size)

        if (allowed.size <= 1 ||
            TinyAsrPackCatalog.distinctSpokenLanguageKeys(allowed).size <= 1 ||
            !hasLanguageIdentifier ||
            effectiveLen == 0
        ) {
            return TinyAsrLanguageDetection(
                code = defaultCode,
                probability = 1.0f,
                didDetectSpeech = effectiveLen > 0,
            )
        }

        val cappedLen = minOf(effectiveLen, SAMPLE_RATE * 60)
        val ordered = TinyAsrPackCatalog.orderedCandidates(allowed)
        val probOut = floatArrayOf(0f)
        val detected = TinyAsrNative.nativeDetectLanguage(
            handle = handle,
            pcm = samples,
            length = cappedLen,
            candidates = ordered.joinToString(","),
            probOut = probOut,
        )
        if (detected != null) {
            resolvedLanguageCode(detected)?.let { resolved ->
                return TinyAsrLanguageDetection(
                    code = resolved,
                    probability = probOut[0],
                    didDetectSpeech = true,
                )
            }
        }
        return TinyAsrLanguageDetection(code = defaultCode, probability = 0f, didDetectSpeech = false)
    }

    /**
     * Full-context chunked transcription over a 16 kHz mono float buffer (`tinyasr_file`).
     * Keeps working audio RAM bounded (~2–3 MiB) even for long recordings.
     */
    fun transcribeFile(
        samples: FloatArray,
        language: String? = null,
        beam: Int = 0,
        context: TinyAsrContext? = null,
        isCancelled: () -> Boolean = { false },
        onProgress: ((Float) -> Unit)? = null,
    ): TinyAsrTranscription {
        if (samples.isEmpty()) {
            val lang = language?.let { resolvedLanguageCode(it) } ?: preferredLanguage()
            return TinyAsrTranscription(text = "", words = emptyList(), language = lang)
        }

        val resolvedLang = language?.let { resolvedLanguageCode(it) }
            ?: detectLanguage(samples).code

        val errorOut = arrayOf("")
        val fileHandle = TinyAsrNative.nativeFileNew(handle, resolvedLang, beam, errorOut)
        if (fileHandle == 0L) {
            throw IllegalStateException(
                errorOut[0].ifBlank { "Unable to create TinyASR file transcriber" },
            )
        }
        try {
            if (context != null && !context.isEmpty) {
                TinyAsrNative.nativeFileSetContext(
                    fileHandle,
                    context.title,
                    context.description,
                    context.caption,
                    context.score,
                )
            }

            val chunkSamples = SAMPLE_RATE * 5
            val allWords = mutableListOf<TinyAsrWord>()

            fun drain() {
                while (true) {
                    val piece = TinyAsrNative.nativeFileNext(fileHandle) ?: break
                    allWords.addAll(TinyAsrTextFormatting.parseWords(piece))
                }
            }

            var offset = 0
            while (offset < samples.size) {
                if (isCancelled()) return TinyAsrTranscription("", emptyList(), resolvedLang)
                val count = minOf(chunkSamples, samples.size - offset)
                TinyAsrNative.nativeFilePush(fileHandle, samples, offset, count)
                drain()
                val progress = TinyAsrNative.nativeFileProgress(fileHandle)
                if (progress >= 0f) {
                    val end = offset + count
                    onProgress?.invoke((end.toFloat() / samples.size * progress.coerceAtLeast(0.01f)).coerceIn(0f, 1f))
                }
                offset += count
            }

            if (isCancelled()) return TinyAsrTranscription("", emptyList(), resolvedLang)
            TinyAsrNative.nativeFileFinish(fileHandle)
            drain()
            onProgress?.invoke(1f)

            val actualLang = TinyAsrNative.nativeFileLang(fileHandle) ?: resolvedLang
            return TinyAsrTranscription(
                text = TinyAsrTextFormatting.format(allWords),
                words = allWords,
                language = actualLang,
            )
        } finally {
            TinyAsrNative.nativeFileFree(fileHandle)
        }
    }
}

/** Loads an uncompressed TinyASR pack directory and builds vocabulary context-biasing payloads. */
object TinyAsrModelLoader {
    fun loadRuntime(
        directory: File,
        packId: String? = null,
        threads: Int = 0,
    ): TinyAsrRuntime {
        val asrFile = when {
            packId != null -> {
                val candidate = File(directory, "$packId.tzf")
                if (candidate.isFile) candidate else firstModelFile(directory)
            }
            else -> firstModelFile(directory)
        } ?: throw IllegalStateException(
            if (packId != null) "Missing TinyASR model file $packId.tzf" else "Missing TinyASR .tzf model file",
        )

        val vadFile = File(directory, TinyAsrPackCatalog.VAD_FILE_NAME)
        if (!vadFile.isFile) {
            throw IllegalStateException("Missing ${TinyAsrPackCatalog.VAD_FILE_NAME}")
        }

        val paraFile = File(directory, TinyAsrPackCatalog.PARA_FILE_NAME).takeIf { it.isFile }
        val lidFile = File(directory, TinyAsrPackCatalog.LID_FILE_NAME).takeIf { it.isFile }

        return TinyAsrRuntime.load(
            asrFile = asrFile,
            vadFile = vadFile,
            paraFile = paraFile,
            lidFile = lidFile,
            threads = threads,
        )
    }

    /**
     * Builds a TinyASR context-biasing payload from enabled vocabulary entries.
     * Shortcuts are excluded so expansions aren't fed into acoustic biasing.
     */
    fun contextBiasing(customWords: List<CustomWord>, enabled: Boolean): TinyAsrContext? {
        if (!enabled) return null
        val terms = customWords
            .filter { it.isEnabled && it.kind == "vocabulary" }
            .map { it.word.trim() }
            .filter { it.isNotEmpty() }
            .take(128)
        if (terms.isEmpty()) return null
        return TinyAsrContext(title = terms.joinToString(", "))
    }

    private fun firstModelFile(directory: File): File? =
        directory.listFiles()
            ?.filter { it.isFile && it.extension.equals("tzf", ignoreCase = true) }
            ?.minByOrNull { it.name }
}

/**
 * Shared process-wide cache of the loaded [TinyAsrRuntime] for the active pack.
 * Switching packs in Settings must call [reset].
 */
object TinyAsrModelHolder {
    private const val TAG = "TinyAsrModelHolder"

    @Volatile
    private var runtime: TinyAsrRuntime? = null

    @Volatile
    private var loadedPackId: String? = null

    @Synchronized
    fun reset() {
        runtime?.release()
        runtime = null
        loadedPackId = null
    }

    @Synchronized
    fun acquire(context: Context, pack: TinyAsrPack = TinyAsrPreferences.selectedPack(context)): TinyAsrRuntime {
        val current = runtime
        if (current != null && loadedPackId == pack.id && current.retain()) {
            return current
        }
        current?.release()
        runtime = null
        loadedPackId = null

        check(TinyAsrPreferences.isPackInstalled(context, pack)) {
            "TinyASR pack '${pack.id}' is not downloaded"
        }
        val dir = TinyAsrPreferences.packDirectory(context, pack)
        Log.i(TAG, "Loading TinyASR pack ${pack.id} from $dir")
        val start = System.currentTimeMillis()
        val loaded = TinyAsrModelLoader.loadRuntime(directory = dir, packId = pack.id)
        Log.i(TAG, "Loaded TinyASR pack ${pack.id} in ${System.currentTimeMillis() - start} ms")
        runtime = loaded
        loadedPackId = pack.id
        // Retain an extra reference for the caller (cache holds the initial ref).
        check(loaded.retain()) { "Freshly loaded TinyAsrRuntime could not be retained" }
        return loaded
    }
}

/**
 * Live streaming on-device transcription engine backed by `dkaraush/tinyasr` (`libtinyasr.so`).
 *
 * Audio is captured in fixed 100 ms chunks and fed directly into the native `tinyasr_session`
 * with **bounded memory** — full PCM arrays are never concatenated or accumulated. When auto-detect
 * is active on a multi-language pack with `tinylid.bin`, only a fixed 4.0 s opening ring buffer
 * (256 KB) is retained briefly until language detection locks, then released immediately.
 */
class TinyAsrEngine(
    private val context: Context,
    private val packOverride: TinyAsrPack? = null,
    private val languageOverride: String? = null,
    private val beam: Int = 0,
    private val lowCpu: Boolean = false,
    private val contextBiasing: TinyAsrContext? = null,
) : TranscriptionEngine {

    companion object {
        private const val TAG = "TinyAsrEngine"
        private const val SAMPLE_RATE = TinyAsrRuntime.SAMPLE_RATE
        private const val CHUNK_SAMPLES = SAMPLE_RATE / 10 // 100 ms
        private const val LID_MIN_SAMPLES = SAMPLE_RATE * 2 // 2.0 s
        private const val LID_RETRY_STEP_SAMPLES = SAMPLE_RATE * 4 / 5 // 0.8 s
        private const val LID_MAX_BUFFER_SAMPLES = SAMPLE_RATE * 4 // 4.0 s (~256 KB max)
        private const val LID_FINISH_MIN_SAMPLES = SAMPLE_RATE / 2 // 0.5 s
        private const val LID_SWITCH_THRESHOLD = 0.72f
        private const val LID_FINISH_SWITCH_THRESHOLD = 0.75f
    }

    private val workerExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "tinyasr-worker").apply { priority = Thread.MAX_PRIORITY - 1 }
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val recording = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)
    private val started = AtomicBoolean(false)

    @Volatile
    private var audioRecord: AudioRecord? = null

    @Volatile
    private var onPartial: ((String) -> Unit)? = null

    @Volatile
    private var onFinal: ((String) -> Unit)? = null

    @Volatile
    private var onErr: ((String) -> Unit)? = null

    @Volatile
    private var amplitudeListener: ((Float) -> Unit)? = null

    private var activeMicPref = AudioInputRouteManager.MicPreference.AUTO
    private val routeManager by lazy { AudioInputRouteManager(context.applicationContext) }

    override fun setAmplitudeListener(listener: ((Float) -> Unit)?) {
        amplitudeListener = listener
    }

    override fun startListening(
        onPartialResult: (String) -> Unit,
        onFinalResult: (String) -> Unit,
        onError: (String) -> Unit,
    ) {
        onPartial = onPartialResult
        onFinal = onFinalResult
        onErr = onError
        cancelled.set(false)

        val pack = packOverride ?: TinyAsrPreferences.selectedPack(context)
        if (!TinyAsrPreferences.isPackInstalled(context, pack)) {
            emitError("The selected TinyASR pack (${pack.title}) is not downloaded.")
            return
        }
        if (!started.compareAndSet(false, true)) return

        workerExecutor.execute {
            runSessionLoop(pack)
        }
    }

    override fun stopListening() {
        recording.set(false)
    }

    override fun cancel() {
        cancelled.set(true)
        recording.set(false)
        try {
            audioRecord?.stop()
        } catch (_: Throwable) {
        }
    }

    private fun emitPartial(text: String) {
        mainHandler.post { onPartial?.invoke(text) }
    }

    private fun emitFinal(text: String) {
        mainHandler.post { onFinal?.invoke(text) }
    }

    private fun emitError(message: String) {
        mainHandler.post { onErr?.invoke(message) }
    }

    @SuppressLint("MissingPermission") // RECORD_AUDIO is granted before entry points reach here
    private fun runSessionLoop(pack: TinyAsrPack) {
        var runtime: TinyAsrRuntime? = null
        var sessionHandle = 0L
        var record: AudioRecord? = null

        val committedWords = mutableListOf<TinyAsrWord>()
        var openWords: List<TinyAsrWord> = emptyList()
        var tailWords: List<TinyAsrWord> = emptyList()
        var lastEmittedPartial = ""

        fun applyEvents(rawJson: String?) {
            if (rawJson.isNullOrBlank()) return
            for (event in TinyAsrTextFormatting.parseEvents(rawJson)) {
                when (event) {
                    is TinyAsrEvent.Commit -> committedWords.addAll(event.words)
                    is TinyAsrEvent.Replace -> {
                        committedWords.clear()
                        committedWords.addAll(event.words)
                        openWords = emptyList()
                        tailWords = emptyList()
                    }
                    is TinyAsrEvent.Partial -> {
                        openWords = event.open
                        tailWords = event.tail
                    }
                    is TinyAsrEvent.Eou -> Unit
                }
            }
        }

        fun currentFormattedText(): String {
            val total = committedWords.size + openWords.size + tailWords.size
            if (total == 0) return ""
            val all = ArrayList<TinyAsrWord>(total)
            all.addAll(committedWords)
            all.addAll(openWords)
            all.addAll(tailWords)
            return TinyAsrTextFormatting.format(all)
        }

        fun createSession(rt: TinyAsrRuntime, lang: String): Long {
            val errorOut = arrayOf("")
            val handle = TinyAsrNative.nativeSessionNew(rt.handle, lang, beam, lowCpu, errorOut)
            if (handle == 0L) {
                throw IllegalStateException(
                    errorOut[0].ifBlank { "Unable to start TinyASR streaming session" },
                )
            }
            if (contextBiasing != null && !contextBiasing.isEmpty) {
                TinyAsrNative.nativeSessionSetContext(
                    handle,
                    contextBiasing.title,
                    contextBiasing.description,
                    contextBiasing.caption,
                    contextBiasing.score,
                )
            }
            return handle
        }

        try {
            // Pin worker thread to big cores before loading/starting session so built-in
            // TinyASR worker threads inherit big-core CPU affinity (per tinyasr.h).
            TinyAsrNative.ensureLoaded()
            TinyAsrNative.nativePinToBigCores()

            val rt = TinyAsrModelHolder.acquire(context, pack)
            runtime = rt

            val explicitLang = languageOverride ?: TinyAsrPreferences.languageOverride(context, pack)
            val resolvedExplicit = explicitLang?.let { rt.resolvedLanguageCode(it) }
            var currentLanguage = resolvedExplicit ?: rt.preferredLanguage()
            var autoDetectLocked = resolvedExplicit != null ||
                !rt.hasLanguageIdentifier ||
                TinyAsrPackCatalog.distinctSpokenLanguageKeys(rt.languages).size <= 1
            var autoDetectBuffer: FloatArray? = if (autoDetectLocked) null else FloatArray(LID_MAX_BUFFER_SAMPLES)
            var autoDetectCount = 0
            var lastLidCheckCount = 0

            sessionHandle = createSession(rt, currentLanguage)

            fun maybeSwitchLanguage(threshold: Float, forceLock: Boolean): Boolean {
                val buf = autoDetectBuffer ?: return false
                val detection = rt.detectLanguage(buf, length = autoDetectCount, fallback = currentLanguage)
                val isConfident = detection.didDetectSpeech && detection.probability >= threshold
                if (isConfident || forceLock) {
                    autoDetectLocked = true
                }
                val switched = isConfident &&
                    TinyAsrPackCatalog.spokenLanguageKey(detection.code) !=
                    TinyAsrPackCatalog.spokenLanguageKey(currentLanguage)
                if (switched) {
                    val replacement = runCatching { createSession(rt, detection.code) }.getOrNull()
                    if (replacement != null) {
                        TinyAsrNative.nativeSessionFree(sessionHandle)
                        sessionHandle = replacement
                        currentLanguage = detection.code
                        committedWords.clear()
                        openWords = emptyList()
                        tailWords = emptyList()
                        val replayJson = TinyAsrNative.nativeSessionPush(sessionHandle, buf, 0, autoDetectCount)
                        applyEvents(replayJson)
                    }
                }
                if (autoDetectLocked) {
                    autoDetectBuffer = null
                    autoDetectCount = 0
                }
                return switched
            }

            if (cancelled.get()) return

            val minBuffer = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_FLOAT,
            )
            val pref = AudioInputRouteManager.MicPreference.fromId(SharedStore(context).micPreference)
            activeMicPref = pref
            routeManager.startBluetoothSco(pref)

            record = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .build(),
                )
                .setBufferSizeInBytes(maxOf(minBuffer, SAMPLE_RATE * 4)) // ~1s float buffer
                .build()
            check(record.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord failed to initialize" }
            routeManager.resolveDevice(pref)?.let { record.setPreferredDevice(it) }

            audioRecord = record
            record.startRecording()
            recording.set(true)

            val chunk = FloatArray(CHUNK_SAMPLES)
            while (recording.get() && !cancelled.get()) {
                val read = record.read(chunk, 0, chunk.size, AudioRecord.READ_BLOCKING)
                if (read <= 0) continue

                publishLevel(chunk, read)

                if (!autoDetectLocked) {
                    val buf = autoDetectBuffer
                    if (buf != null) {
                        val copyLen = minOf(read, buf.size - autoDetectCount)
                        if (copyLen > 0) {
                            System.arraycopy(chunk, 0, buf, autoDetectCount, copyLen)
                            autoDetectCount += copyLen
                        }
                    }
                }

                val pushJson = TinyAsrNative.nativeSessionPush(sessionHandle, chunk, 0, read)
                applyEvents(pushJson)

                if (!autoDetectLocked && autoDetectCount >= LID_MIN_SAMPLES) {
                    val reachedLimit = autoDetectCount >= LID_MAX_BUFFER_SAMPLES
                    val readyForRetry = lastLidCheckCount == 0 ||
                        (autoDetectCount - lastLidCheckCount) >= LID_RETRY_STEP_SAMPLES
                    if (reachedLimit || readyForRetry) {
                        lastLidCheckCount = autoDetectCount
                        maybeSwitchLanguage(threshold = LID_SWITCH_THRESHOLD, forceLock = reachedLimit)
                    }
                }

                if (!cancelled.get()) {
                    val partial = currentFormattedText()
                    if (partial.isNotEmpty() && partial != lastEmittedPartial) {
                        lastEmittedPartial = partial
                        emitPartial(partial)
                    }
                }
            }

            if (cancelled.get()) return

            // Run LID once before finalizing short recordings (<2 s) on multi-language packs.
            if (!autoDetectLocked && autoDetectCount >= LID_FINISH_MIN_SAMPLES) {
                maybeSwitchLanguage(threshold = LID_FINISH_SWITCH_THRESHOLD, forceLock = true)
            }
            autoDetectBuffer = null
            autoDetectCount = 0

            val finishJson = TinyAsrNative.nativeSessionFinish(sessionHandle)
            applyEvents(finishJson)
            if (!cancelled.get()) {
                emitFinal(currentFormattedText())
            }
        } catch (t: Throwable) {
            Log.e(TAG, "TinyASR session failed", t)
            if (!cancelled.get()) {
                emitError("TinyASR error: ${t.message ?: t.javaClass.simpleName}")
            }
        } finally {
            recording.set(false)
            try {
                record?.stop()
            } catch (_: Throwable) {
            }
            try {
                record?.release()
            } catch (_: Throwable) {
            }
            audioRecord = null
            routeManager.stopBluetoothSco(activeMicPref)
            if (sessionHandle != 0L) {
                TinyAsrNative.nativeSessionFree(sessionHandle)
            }
            runtime?.release()
            started.set(false)
        }
    }

    /** RMS of the latest capture chunk mapped to a 0..1 waveform level. */
    private fun publishLevel(chunk: FloatArray, read: Int) {
        val listener = amplitudeListener ?: return
        var sum = 0.0
        for (i in 0 until read) {
            val s = chunk[i]
            sum += s * s
        }
        val rms = sqrt(sum / read).toFloat()
        val db = 20f * log10(rms + 1e-8f)
        listener(((db + 45f) / 35f).coerceIn(0f, 1f))
    }
}
