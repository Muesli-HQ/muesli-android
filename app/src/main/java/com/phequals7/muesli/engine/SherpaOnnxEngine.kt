package com.phequals7.muesli.engine

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineNemoEncDecCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.phequals7.muesli.audio.AudioInputRouteManager
import com.phequals7.muesli.data.SharedStore
import com.phequals7.muesli.model.ModelManager
import com.phequals7.muesli.model.SpeechModelKind
import com.phequals7.muesli.model.SpeechModels
import com.phequals7.muesli.ui.components.MuesliAudioLevel
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Holds the loaded recognizer for the currently selected speech model
 * (either [OfflineRecognizer] for batch/offline models or [OnlineRecognizer]
 * for true streaming models).
 *
 * Loading a large int8 model takes a few seconds, so the instance is shared
 * and reused across dictations within the process. Switching models in
 * Settings must go through [reset] to drop the old recognizer, and is safely
 * skipped while [isCaptureActive] is true.
 */
object SherpaRecognizerHolder {
    private const val TAG = "SherpaRecognizer"

    enum class WarmState { IDLE, WARMING, READY, FAILED }

    @Volatile
    var warmState = WarmState.IDLE
        private set

    private val prewarmExecutor = Executors.newSingleThreadExecutor()
    private val activeCaptures = AtomicInteger(0)

    @Volatile
    private var offlineRecognizer: OfflineRecognizer? = null

    @Volatile
    private var onlineRecognizer: OnlineRecognizer? = null

    @Volatile
    var loadedModelId: String? = null
        private set

    /** True while at least one engine capture session is actively using a recognizer. */
    val isCaptureActive: Boolean
        get() = activeCaptures.get() > 0

    /** True when it is safe to switch or delete the loaded model. */
    fun canSwitchOrDeleteModel(): Boolean = !isCaptureActive

    /** Marks the start of an audio capture session using the loaded recognizer. */
    fun beginCapture() {
        activeCaptures.incrementAndGet()
    }

    /** Marks the end of an audio capture session (safe against extra calls). */
    fun endCapture() {
        activeCaptures.updateAndGet { current -> if (current > 0) current - 1 else 0 }
    }

    /**
     * Background model prewarm for the launch warmup screen (iOS
     * prewarmModelIfNeeded(reason: "launch_screen") parity). Idempotent.
     */
    fun prewarmAsync(context: Context) {
        synchronized(this) {
            if (warmState != WarmState.IDLE && warmState != WarmState.FAILED) return
            warmState = WarmState.WARMING
        }
        val appContext = context.applicationContext
        prewarmExecutor.execute {
            try {
                val selected = SpeechModels.selected(appContext)
                if (!ModelManager(appContext, selected).isDownloaded()) {
                    synchronized(this) { warmState = WarmState.IDLE }
                    return@execute
                }
                if (selected.supportsRealtimeStreaming) {
                    getOnline(appContext)
                } else {
                    get(appContext)
                }
            } catch (t: Throwable) {
                runCatching { Log.w(TAG, "Prewarm failed: ${t.message}") }
                synchronized(this) {
                    if (warmState == WarmState.WARMING) {
                        warmState = WarmState.FAILED
                    }
                }
            }
        }
    }

    /**
     * Releases any loaded recognizer so the next [get] / [getOnline] reloads
     * the selected model (called when the user switches models in Settings).
     *
     * @return true if released, false if skipped because a recording is active.
     */
    @Synchronized
    fun reset(): Boolean {
        if (isCaptureActive) {
            runCatching { Log.w(TAG, "Ignoring reset() while capture is active") }
            return false
        }
        releaseAllLocked()
        warmState = WarmState.IDLE
        return true
    }

    private fun releaseAllLocked() {
        offlineRecognizer?.release()
        offlineRecognizer = null
        onlineRecognizer?.release()
        onlineRecognizer = null
        loadedModelId = null
    }

    @Synchronized
    fun get(context: Context): OfflineRecognizer {
        val models = ModelManager(context.applicationContext)
        check(!models.model.supportsRealtimeStreaming) {
            "${models.model.shortName} is a streaming model; use getOnline()"
        }

        offlineRecognizer?.let {
            if (loadedModelId == models.model.id) {
                warmState = WarmState.READY
                return it
            }
            check(!isCaptureActive) { "Cannot switch speech model while capture is active" }
            releaseAllLocked()
        }
        if (onlineRecognizer != null) {
            check(!isCaptureActive) { "Cannot switch speech model while capture is active" }
            releaseAllLocked()
        }

        check(models.isDownloaded()) { "${models.model.shortName} model is not downloaded" }

        val model = models.model
        val modelConfig = when (model.kind) {
            SpeechModelKind.NEMO_TRANSDUCER -> OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = models.modelFile(model.encoderFile).absolutePath,
                    decoder = models.modelFile(model.decoderFile).absolutePath,
                    joiner = models.modelFile(model.joinerFile).absolutePath,
                ),
                tokens = models.modelFile(model.tokensFile).absolutePath,
                modelType = model.sherpaModelType.ifEmpty { "nemo_transducer" },
                numThreads = 4,
                provider = "cpu",
                debug = false,
            )
            SpeechModelKind.NEMO_CTC -> OfflineModelConfig(
                nemo = OfflineNemoEncDecCtcModelConfig(
                    model = models.modelFile("model.int8.onnx").absolutePath,
                ),
                tokens = models.modelFile(model.tokensFile).absolutePath,
                modelType = model.sherpaModelType.ifEmpty { "nemo_ctc" },
                numThreads = 4,
                provider = "cpu",
                debug = false,
            )
            SpeechModelKind.WHISPER -> OfflineModelConfig(
                whisper = OfflineWhisperModelConfig(
                    encoder = models.modelFile(model.encoderFile).absolutePath,
                    decoder = models.modelFile(model.decoderFile).absolutePath,
                    language = model.whisperLanguage,
                    task = "transcribe",
                ),
                tokens = models.modelFile(model.tokensFile).absolutePath,
                modelType = model.sherpaModelType.ifEmpty { "whisper" },
                numThreads = 4,
                provider = "cpu",
                debug = false,
            )
            SpeechModelKind.ONLINE_TRANSDUCER -> error("Unreachable: handled above")
        }
        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
            modelConfig = modelConfig,
            decodingMethod = "greedy_search",
        )

        Log.i(TAG, "Loading offline model ${model.displayName} from ${models.modelDir}")
        val start = System.currentTimeMillis()
        val created = OfflineRecognizer(assetManager = null, config = config)
        Log.i(TAG, "Offline model loaded in ${System.currentTimeMillis() - start} ms")
        offlineRecognizer = created
        loadedModelId = model.id
        warmState = WarmState.READY
        return created
    }

    @Synchronized
    fun getOnline(context: Context): OnlineRecognizer {
        val models = ModelManager(context.applicationContext)
        check(models.model.kind == SpeechModelKind.ONLINE_TRANSDUCER) {
            "${models.model.shortName} is not a streaming model; use get()"
        }

        onlineRecognizer?.let {
            if (loadedModelId == models.model.id) {
                warmState = WarmState.READY
                return it
            }
            check(!isCaptureActive) { "Cannot switch speech model while capture is active" }
            releaseAllLocked()
        }
        if (offlineRecognizer != null) {
            check(!isCaptureActive) { "Cannot switch speech model while capture is active" }
            releaseAllLocked()
        }

        check(models.isDownloaded()) { "${models.model.shortName} model is not downloaded" }

        val model = models.model
        val config = OnlineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = models.modelFile(model.encoderFile).absolutePath,
                    decoder = models.modelFile(model.decoderFile).absolutePath,
                    joiner = models.modelFile(model.joinerFile).absolutePath,
                ),
                tokens = models.modelFile(model.tokensFile).absolutePath,
                modelType = model.sherpaModelType,
                numThreads = 4,
                provider = "cpu",
                debug = false,
            ),
            enableEndpoint = true,
            decodingMethod = "greedy_search",
        )

        Log.i(TAG, "Loading streaming model ${model.displayName} from ${models.modelDir}")
        val start = System.currentTimeMillis()
        val created = OnlineRecognizer(assetManager = null, config = config)
        Log.i(TAG, "Streaming model loaded in ${System.currentTimeMillis() - start} ms")
        onlineRecognizer = created
        loadedModelId = model.id
        warmState = WarmState.READY
        return created
    }
}

/**
 * On-device transcription engine backed by sherpa-onnx running the selected
 * catalog model (Parakeet TDT/CTC, Whisper, or Streaming Zipformer) — the
 * Android counterpart of the FluidAudio/WhisperKit runtimes used by muesli-ios.
 *
 * - Non-streaming models (`NEMO_TRANSDUCER`, `NEMO_CTC`, `WHISPER`) buffer
 *   captured audio as append-only 100 ms chunks and re-decode periodically
 *   for pseudo-live partial results, then decode cleanly on stop.
 * - Streaming models (`ONLINE_TRANSDUCER`) feed 100 ms chunks directly into
 *   an [OnlineStream] and emit true word-by-word live partial transcripts
 *   with zero full re-decoding.
 */
class SherpaOnnxEngine(private val context: Context) : TranscriptionEngine {

    companion object {
        private const val TAG = "SherpaOnnxEngine"
        private const val SAMPLE_RATE = 16000
        private const val PARTIAL_INTERVAL_MS = 4_000L
    }

    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val recording = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)
    private val stopRequested = AtomicBoolean(false)
    private val stopEnqueued = AtomicBoolean(false)
    private val captureRegistered = AtomicBoolean(false)

    /** Prevents partial re-decode backlog: on slow chips a full re-decode of
     * the accumulated audio takes longer than the 4s interval, so queued
     * partials would starve the final decode indefinitely. */
    private val partialBusy = AtomicBoolean(false)

    /** Engine callbacks always land on the main thread (callers may Toasts/UI). */
    private fun emitPartial(text: String) = mainHandler.post { onPartial?.invoke(text) }
    private fun emitFinal(text: String) = mainHandler.post { onFinal?.invoke(text) }
    private fun emitError(message: String) = mainHandler.post { onErr?.invoke(message) }

    private var audioRecord: AudioRecord? = null
    private val lock = Any()

    /**
     * Captured audio as an append-only list of 100 ms chunks (used for offline
     * models only). Avoids quadratic copyOf churn and OOM on devices with small
     * heap caps (POCO C71, ~256 MB large-heap). sherpa's stream accepts multiple
     * acceptWaveform calls, so no large concatenation is ever needed.
     */
    private val chunks = mutableListOf<FloatArray>()

    // Streaming session state (guarded by streamLock)
    private val streamLock = Any()
    private var activeOnlineRecognizer: OnlineRecognizer? = null
    private var activeOnlineStream: OnlineStream? = null
    private val committedSegments = mutableListOf<String>()
    private var lastStreamingText = ""
    private var usingStreamingModel = false

    private var activeMicPref = AudioInputRouteManager.MicPreference.AUTO
    private val routeManager by lazy { AudioInputRouteManager(context) }

    private var onPartial: ((String) -> Unit)? = null
    private var onFinal: ((String) -> Unit)? = null
    private var onErr: ((String) -> Unit)? = null
    private var amplitudeListener: ((Float) -> Unit)? = null

    override fun setAmplitudeListener(listener: ((Float) -> Unit)?) {
        amplitudeListener = listener
    }

    private fun markCaptureStarted() {
        if (captureRegistered.compareAndSet(false, true)) {
            SherpaRecognizerHolder.beginCapture()
        }
    }

    private fun markCaptureEnded() {
        if (captureRegistered.compareAndSet(true, false)) {
            SherpaRecognizerHolder.endCapture()
        }
    }

    override fun startListening(
        onPartialResult: (String) -> Unit,
        onFinalResult: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        onPartial = onPartialResult
        onFinal = onFinalResult
        onErr = onError
        cancelled.set(false)
        stopRequested.set(false)
        stopEnqueued.set(false)
        synchronized(lock) { chunks.clear() }
        synchronized(streamLock) {
            committedSegments.clear()
            lastStreamingText = ""
        }

        val models = ModelManager(context)
        if (!models.isDownloaded()) {
            onError("The selected speech model is not downloaded. Download it from Settings.")
            return
        }

        usingStreamingModel = models.model.supportsRealtimeStreaming
        markCaptureStarted()

        executor.execute {
            if (cancelled.get() || stopRequested.get()) {
                markCaptureEnded()
                return@execute
            }
            try {
                if (usingStreamingModel) {
                    val online = SherpaRecognizerHolder.getOnline(context)
                    if (cancelled.get() || stopRequested.get()) {
                        markCaptureEnded()
                        return@execute
                    }
                    synchronized(streamLock) {
                        activeOnlineRecognizer = online
                        activeOnlineStream?.release()
                        activeOnlineStream = online.createStream()
                    }
                    startStreamingCapture(online)
                } else {
                    // Warm the recognizer asynchronously so the mic activates immediately.
                    SherpaRecognizerHolder.prewarmAsync(context)
                    if (cancelled.get() || stopRequested.get()) {
                        markCaptureEnded()
                        return@execute
                    }
                    startOfflineCapture()
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to start", t)
                releaseOnlineStream()
                markCaptureEnded()
                if (!cancelled.get()) emitError("Could not start on-device engine: ${t.message}")
            }
        }
    }

    override fun stopListening() {
        stopRequested.set(true)
        if (!stopEnqueued.compareAndSet(false, true)) return
        val wasRecording = recording.compareAndSet(true, false)
        if (!wasRecording && !captureRegistered.get()) return
        executor.execute {
            try {
                releaseAudioRecord()
                routeManager.stopBluetoothSco(activeMicPref)

                if (cancelled.get()) {
                    releaseOnlineStream()
                    return@execute
                }

                if (usingStreamingModel) {
                    val finalText = finalizeStreaming()
                    if (!cancelled.get()) emitFinal(finalText)
                } else {
                    val audio = synchronized(lock) { chunks.toList() }
                    if (audio.sumOf { it.size } < SAMPLE_RATE / 2) {
                        emitFinal("")
                        return@execute
                    }
                    val text = decodeOffline(audio)
                    if (!cancelled.get()) emitFinal(text)
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Final decode failed", t)
                if (!cancelled.get()) emitError("Transcription failed: ${t.message}")
            } finally {
                releaseOnlineStream()
                markCaptureEnded()
            }
        }
    }

    override fun cancel() {
        cancelled.set(true)
        stopRequested.set(true)
        recording.set(false)
        releaseAudioRecord()
        routeManager.stopBluetoothSco(activeMicPref)
        synchronized(lock) { chunks.clear() }
        synchronized(streamLock) {
            committedSegments.clear()
            lastStreamingText = ""
        }
        releaseOnlineStream()
        markCaptureEnded()
    }

    private fun releaseAudioRecord() {
        val record = synchronized(lock) {
            val current = audioRecord
            audioRecord = null
            current
        } ?: return
        try {
            record.stop()
        } catch (_: Throwable) {
        }
        try {
            record.release()
        } catch (_: Throwable) {
        }
    }

    @SuppressLint("MissingPermission") // RECORD_AUDIO is granted before entry points reach here
    private fun createAndStartAudioRecord(): AudioRecord {
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_FLOAT
        )
        val pref = AudioInputRouteManager.MicPreference.fromId(SharedStore(context).micPreference)
        activeMicPref = pref
        // Best-effort BT SCO bring-up for the Bluetooth preference; SCO
        // support varies by OEM, so failures fall back to the default route.
        routeManager.startBluetoothSco(pref)
        val record = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minBuffer, SAMPLE_RATE)) // ~1s buffer
            .build()
        check(record.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord failed to initialize" }
        routeManager.resolveDevice(pref)?.let { record.setPreferredDevice(it) }

        synchronized(lock) { audioRecord = record }
        record.startRecording()
        recording.set(true)
        return record
    }

    private fun startOfflineCapture() {
        if (stopRequested.get() || cancelled.get()) return
        val record = createAndStartAudioRecord()
        if (stopRequested.get() || cancelled.get()) {
            recording.set(false)
            releaseAudioRecord()
            routeManager.stopBluetoothSco(activeMicPref)
            return
        }
        val chunk = FloatArray(SAMPLE_RATE / 25) // 40 ms reads (25 Hz)
        var lastPartialAt = System.currentTimeMillis()

        while (recording.get() && !stopRequested.get() && !cancelled.get()) {
            val read = record.read(chunk, 0, chunk.size, AudioRecord.READ_BLOCKING)
            if (read <= 0) continue
            synchronized(lock) {
                chunks.add(chunk.copyOf(read))
            }
            publishLevel(chunk, read)

            val now = System.currentTimeMillis()
            if (now - lastPartialAt >= PARTIAL_INTERVAL_MS &&
                SherpaRecognizerHolder.warmState == SherpaRecognizerHolder.WarmState.READY
            ) {
                lastPartialAt = now
                schedulePartial()
            }
        }
    }

    private fun startStreamingCapture(recognizer: OnlineRecognizer) {
        if (stopRequested.get() || cancelled.get()) return
        val record = createAndStartAudioRecord()
        if (stopRequested.get() || cancelled.get()) {
            recording.set(false)
            releaseAudioRecord()
            routeManager.stopBluetoothSco(activeMicPref)
            return
        }
        val chunk = FloatArray(SAMPLE_RATE / 25) // 40 ms reads (25 Hz)

        while (recording.get() && !stopRequested.get() && !cancelled.get()) {
            val read = record.read(chunk, 0, chunk.size, AudioRecord.READ_BLOCKING)
            if (read <= 0) continue
            val samples = if (read == chunk.size) chunk.copyOf() else chunk.copyOf(read)
            publishLevel(samples, read)

            var textToEmit: String? = null
            synchronized(streamLock) {
                val stream = activeOnlineStream ?: return@synchronized
                stream.acceptWaveform(samples, SAMPLE_RATE)
                while (recognizer.isReady(stream)) {
                    recognizer.decode(stream)
                }
                val current = recognizer.getResult(stream).text.trim()
                if (recognizer.isEndpoint(stream)) {
                    if (current.isNotBlank()) committedSegments.add(current)
                    recognizer.reset(stream)
                    val combined = committedSegments.joinToString(" ").trim()
                    if (combined != lastStreamingText && combined.isNotBlank()) {
                        lastStreamingText = combined
                        textToEmit = combined
                    }
                } else {
                    val combined = buildString {
                        if (committedSegments.isNotEmpty()) {
                            append(committedSegments.joinToString(" "))
                            if (current.isNotBlank()) append(" ")
                        }
                        append(current)
                    }.trim()
                    if (combined != lastStreamingText && combined.isNotBlank()) {
                        lastStreamingText = combined
                        textToEmit = combined
                    }
                }
            }
            if (!cancelled.get() && textToEmit != null) {
                emitPartial(textToEmit)
            }
        }
    }

    private fun finalizeStreaming(): String = synchronized(streamLock) {
        val recognizer = activeOnlineRecognizer
        val stream = activeOnlineStream
        if (recognizer != null && stream != null) {
            stream.inputFinished()
            while (recognizer.isReady(stream)) {
                recognizer.decode(stream)
            }
            val tail = recognizer.getResult(stream).text.trim()
            if (tail.isNotBlank()) committedSegments.add(tail)
        }
        committedSegments.joinToString(" ").trim()
    }

    private fun releaseOnlineStream() = synchronized(streamLock) {
        activeOnlineStream?.release()
        activeOnlineStream = null
        activeOnlineRecognizer = null
    }

    /** RMS of the latest capture chunk mapped via [MuesliAudioLevel.fromRms] to a 0..1 waveform level. */
    private fun publishLevel(chunk: FloatArray, read: Int) {
        val listener = amplitudeListener ?: return
        var sum = 0.0
        for (i in 0 until read) sum += chunk[i] * chunk[i]
        val rms = kotlin.math.sqrt(sum / read).toFloat()
        listener(MuesliAudioLevel.fromRms(rms))
    }

    /** Re-decodes the audio captured so far to emulate a live partial result. */
    private fun schedulePartial() {
        if (!partialBusy.compareAndSet(false, true)) return
        val snapshot = synchronized(lock) { chunks.toList() }
        if (snapshot.sumOf { it.size } < SAMPLE_RATE) {
            partialBusy.set(false)
            return
        }
        executor.execute {
            try {
                if (!recording.get() || cancelled.get()) return@execute
                try {
                    val text = decodeOffline(snapshot)
                    if (!cancelled.get() && text.isNotBlank()) emitPartial(text)
                } catch (t: Throwable) {
                    Log.w(TAG, "Partial decode failed: ${t.message}")
                }
            } finally {
                partialBusy.set(false)
            }
        }
    }

    /** Feeds chunks into the recognizer stream one by one (no concatenation)
     * and decodes. */
    private fun decodeOffline(audio: List<FloatArray>): String {
        val recognizer = SherpaRecognizerHolder.get(context)
        val stream = recognizer.createStream()
        return try {
            for (chunk in audio) {
                stream.acceptWaveform(chunk, SAMPLE_RATE)
            }
            recognizer.decode(stream)
            recognizer.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }
}
