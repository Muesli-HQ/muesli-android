package com.phequals7.muesli.voicenotes

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import com.phequals7.muesli.audio.AudioInputRouteManager
import com.phequals7.muesli.data.SharedStore
import com.phequals7.muesli.data.entity.DictationResult
import com.phequals7.muesli.data.entity.RecordingSession
import com.phequals7.muesli.data.entity.Transcript
import com.phequals7.muesli.engine.SherpaRecognizerHolder
import com.phequals7.muesli.model.ModelManager
import com.phequals7.muesli.model.SpeechModels
import com.phequals7.muesli.ui.components.MuesliAudioLevel
import com.phequals7.muesli.utils.CustomWordMatcher
import com.phequals7.muesli.utils.FillerWordFilter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Manages Quick Note audio capture, disk-backed WAV retention, bounded-memory
 * streaming re-transcription, Stop Transcription recovery, and audio deletion.
 *
 * Audio is written directly to `filesDir/voicenotes/<sessionId>.wav` as 16 kHz
 * mono 16-bit PCM while recording, and decoded in 10-second chunks so long voice
 * notes never allocate a single giant float array on low-RAM devices (POCO C71).
 */
object VoiceNoteAudioManager {

    private const val TAG = "VoiceNoteAudioManager"
    const val VOICENOTES_DIR = "voicenotes"
    const val SAMPLE_RATE = 16_000
    const val DECODE_CHUNK_SECONDS = 10
    const val WAV_HEADER_SIZE = 44
    private const val HEADER_PATCH_INTERVAL_MS = 5_000L
    private const val MIN_AUDIO_SAMPLES = SAMPLE_RATE / 2 // 0.5 s

    /** Current state of the Quick Note capture pipeline. */
    sealed interface CaptureState {
        data object Idle : CaptureState

        data class Recording(
            val sessionId: String,
            val startedAtMs: Long,
            val elapsedSeconds: Int = 0,
            val inputLevel: Float = 0f,
        ) : CaptureState

        data class Transcribing(
            val sessionId: String,
            val startedAtMs: Long,
            val elapsedSeconds: Int,
            val audioFileName: String,
        ) : CaptureState
    }

    internal data class WavDataInfo(
        val sampleRate: Int,
        val numChannels: Int,
        val bitsPerSample: Int,
        val dataOffset: Long,
        val dataSize: Long,
    ) {
        val bytesPerFrame: Int get() = numChannels * (bitsPerSample / 8)
        val totalFrames: Long get() = if (bytesPerFrame > 0) dataSize / bytesPerFrame else 0L
        val durationMs: Long get() = if (sampleRate > 0) (totalFrames * 1000L) / sampleRate else 0L
    }

    private val managerScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }
    private val decodeMutex = Mutex()

    private val _captureState = MutableStateFlow<CaptureState>(CaptureState.Idle)
    val captureState: StateFlow<CaptureState> = _captureState.asStateFlow()

    private val _inputLevel = MutableStateFlow(0f)
    val inputLevel: StateFlow<Float> = _inputLevel.asStateFlow()

    private val _retranscribingIds = MutableStateFlow<Set<String>>(emptySet())
    val retranscribingIds: StateFlow<Set<String>> = _retranscribingIds.asStateFlow()

    private val _errorsBySessionId = MutableStateFlow<Map<String, String>>(emptyMap())
    val errorsBySessionId: StateFlow<Map<String, String>> = _errorsBySessionId.asStateFlow()

    // Active capture internals
    private val recordingFlag = AtomicBoolean(false)
    private val discardedFlag = AtomicBoolean(false)
    private val decodeCancelledFlag = AtomicBoolean(false)

    private var activeSessionId: String? = null
    private var activeStartedAtMs: Long = 0L
    private var activeEndedAtMs: Long = 0L
    private var activeModelId: String = SpeechModels.DEFAULT_ID
    private var activeWavFile: File? = null
    private var activeAudioRecord: AudioRecord? = null
    private var activeMicPref = AudioInputRouteManager.MicPreference.AUTO
    private var captureThread: Thread? = null
    private var elapsedJob: Job? = null
    private var decodeJob: Job? = null

    @Volatile
    private var activeSamplesWritten: Long = 0L

    fun clearError(sessionId: String) {
        _errorsBySessionId.update { it - sessionId }
    }

    fun voiceNotesDir(context: Context): File =
        File(context.filesDir, VOICENOTES_DIR).apply { mkdirs() }

    private fun rawAudioFile(context: Context, session: RecordingSession): File? {
        val fileName = session.audioFileName
            ?.takeIf { it.isNotBlank() && !it.contains('/') && !it.contains('\\') }
            ?: return null
        return File(File(context.filesDir, VOICENOTES_DIR), fileName)
    }

    /**
     * Returns the retained WAV file for [session] if it exists on disk and contains
     * audio data beyond the 44-byte RIFF header, otherwise null.
     */
    fun audioFileFor(context: Context, session: RecordingSession): File? =
        rawAudioFile(context, session)?.takeIf { it.exists() && it.isFile && it.length() > WAV_HEADER_SIZE.toLong() }

    /** Duration in milliseconds read from the WAV header, or 0 if invalid. */
    fun wavDurationMs(file: File): Long = parseWavDataInfo(file)?.durationMs ?: 0L

    // ─────────────────────────── capture lifecycle ───────────────────────────

    fun startRecording(
        context: Context,
        store: SharedStore,
        onError: (String) -> Unit,
    ) {
        if (_captureState.value !is CaptureState.Idle) return

        val appContext = context.applicationContext
        val selectedModel = SpeechModels.selected(appContext)
        if (!ModelManager(appContext, selectedModel).isDownloaded()) {
            onError("${selectedModel.shortName} model is not downloaded. Download it from Settings.")
            return
        }

        val sessionId = UUID.randomUUID().toString()
        val startedAtMs = System.currentTimeMillis()
        val wavFile = File(voiceNotesDir(appContext), "$sessionId.wav")

        activeSessionId = sessionId
        activeStartedAtMs = startedAtMs
        activeEndedAtMs = 0L
        activeModelId = selectedModel.id
        activeWavFile = wavFile
        activeSamplesWritten = 0L
        discardedFlag.set(false)
        decodeCancelledFlag.set(false)

        _captureState.value = CaptureState.Recording(
            sessionId = sessionId,
            startedAtMs = startedAtMs,
        )

        elapsedJob?.cancel()
        elapsedJob = managerScope.launch {
            while (recordingFlag.get() || _captureState.value is CaptureState.Recording) {
                val current = _captureState.value
                if (current is CaptureState.Recording && current.sessionId == sessionId) {
                    val elapsed = ((System.currentTimeMillis() - startedAtMs) / 1000L).toInt()
                    if (elapsed != current.elapsedSeconds) {
                        _captureState.value = current.copy(elapsedSeconds = elapsed)
                    }
                }
                delay(250L)
            }
        }

        val thread = Thread({
            runCaptureLoop(appContext, store, sessionId, wavFile, onError)
        }, "VoiceNoteCapture-$sessionId")
        captureThread = thread
        recordingFlag.set(true)
        thread.start()
    }

    @SuppressLint("MissingPermission") // RECORD_AUDIO is granted before VoiceNotesTab starts capture.
    private fun runCaptureLoop(
        appContext: Context,
        store: SharedStore,
        sessionId: String,
        wavFile: File,
        onError: (String) -> Unit,
    ) {
        val routeManager = AudioInputRouteManager(appContext)
        var record: AudioRecord? = null
        var raf: RandomAccessFile? = null
        var bytesWritten = 0L

        try {
            // Warm the recognizer before opening the mic so stop feels snappy.
            runCatching { SherpaRecognizerHolder.get(appContext) }
                .onFailure { Log.w(TAG, "Recognizer prewarm failed: ${it.message}") }

            if (!recordingFlag.get() || discardedFlag.get()) return

            val minBuffer = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_FLOAT,
            )
            val pref = AudioInputRouteManager.MicPreference.fromId(store.micPreference)
            activeMicPref = pref
            routeManager.startBluetoothSco(pref)

            record = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuffer, SAMPLE_RATE * 2))
                .build()
            check(record.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord failed to initialize" }
            routeManager.resolveDevice(pref)?.let { record.setPreferredDevice(it) }
            activeAudioRecord = record

            wavFile.parentFile?.mkdirs()
            raf = RandomAccessFile(wavFile, "rw").apply {
                setLength(0L)
                write(buildWavHeader(0L, SAMPLE_RATE))
            }

            record.startRecording()

            val floatChunk = FloatArray(SAMPLE_RATE / 25) // 40 ms (25 Hz)
            val pcmBytes = ByteArray(floatChunk.size * 2)
            var lastHeaderPatchAt = System.currentTimeMillis()

            while (recordingFlag.get() && !discardedFlag.get()) {
                val read = record.read(floatChunk, 0, floatChunk.size, AudioRecord.READ_BLOCKING)
                if (read <= 0) continue

                floatsToPcm16Bytes(floatChunk, read, pcmBytes)
                val byteCount = read * 2
                raf.write(pcmBytes, 0, byteCount)
                bytesWritten += byteCount
                activeSamplesWritten = bytesWritten / 2L

                val level = computeRmsLevel(floatChunk, read)
                _inputLevel.value = level
                val current = _captureState.value
                if (current is CaptureState.Recording && current.sessionId == sessionId) {
                    val elapsed = ((System.currentTimeMillis() - current.startedAtMs) / 1000L).toInt()
                    if (elapsed != current.elapsedSeconds) {
                        _captureState.value = current.copy(elapsedSeconds = elapsed, inputLevel = level)
                    }
                }

                val now = System.currentTimeMillis()
                if (now - lastHeaderPatchAt >= HEADER_PATCH_INTERVAL_MS) {
                    lastHeaderPatchAt = now
                    val endPos = raf.filePointer
                    raf.seek(0L)
                    raf.write(buildWavHeader(bytesWritten, SAMPLE_RATE))
                    raf.seek(endPos)
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Voice note capture failed", t)
            recordingFlag.set(false)
            if (!discardedFlag.get()) {
                val hasAudio = bytesWritten / 2L >= MIN_AUDIO_SAMPLES
                managerScope.launch {
                    if (hasAudio) {
                        persistRecoverableSession(
                            store = store,
                            sessionId = sessionId,
                            startedAtMs = activeStartedAtMs,
                            endedAtMs = System.currentTimeMillis(),
                            audioFileName = wavFile.name,
                            modelId = activeModelId,
                            errorMessage = "Recording interrupted: ${t.message ?: "microphone error"}",
                        )
                    } else {
                        wavFile.delete()
                    }
                    resetActiveRefs()
                    _captureState.value = CaptureState.Idle
                    onError("Could not record voice note: ${t.message ?: "microphone error"}")
                }
            }
        } finally {
            try {
                raf?.let {
                    it.seek(0L)
                    it.write(buildWavHeader(bytesWritten, SAMPLE_RATE))
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Final WAV header patch failed: ${t.message}")
            }
            try {
                raf?.close()
            } catch (_: Throwable) {
            }
            try {
                record?.stop()
            } catch (_: Throwable) {
            }
            try {
                record?.release()
            } catch (_: Throwable) {
            }
            if (activeAudioRecord === record) {
                activeAudioRecord = null
            }
            routeManager.stopBluetoothSco(activeMicPref)
        }
    }

    /**
     * Stops recording and transcribes the captured WAV file from disk.
     * Respects `store.retainVoiceNoteAudio` on success; ALWAYS keeps the WAV
     * and saves a recoverable `RecordingSession` on error or Stop Transcription.
     */
    fun stopRecording(
        context: Context,
        store: SharedStore,
        onCompleted: (DictationResult?) -> Unit = {},
        onError: (String) -> Unit = {},
    ) {
        val state = _captureState.value
        if (state !is CaptureState.Recording) return

        val appContext = context.applicationContext
        val sessionId = state.sessionId
        val startedAtMs = state.startedAtMs
        val endedAtMs = System.currentTimeMillis()
        val modelId = activeModelId
        val wavFile = activeWavFile ?: return
        val elapsedSec = ((endedAtMs - startedAtMs) / 1000L).toInt()
        val threadToJoin = captureThread

        activeEndedAtMs = endedAtMs
        elapsedJob?.cancel()
        recordingFlag.set(false)
        decodeCancelledFlag.set(false)
        _inputLevel.value = 0f

        _captureState.value = CaptureState.Transcribing(
            sessionId = sessionId,
            startedAtMs = startedAtMs,
            elapsedSeconds = elapsedSec,
            audioFileName = wavFile.name,
        )

        decodeJob = managerScope.launch {
            withContext(Dispatchers.IO) {
                try {
                    threadToJoin?.join(2_500L)
                } catch (_: InterruptedException) {
                }
            }

            if (discardedFlag.get() || decodeCancelledFlag.get()) {
                return@launch
            }

            val totalSamples = activeSamplesWritten.takeIf { it > 0L }
                ?: ((wavFile.length() - WAV_HEADER_SIZE).coerceAtLeast(0L) / 2L)

            if (totalSamples < MIN_AUDIO_SAMPLES) {
                wavFile.delete()
                resetActiveRefs()
                _captureState.value = CaptureState.Idle
                onCompleted(null)
                return@launch
            }

            try {
                val rawText = withContext(Dispatchers.IO) {
                    decodeMutex.withLock {
                        if (decodeCancelledFlag.get() || discardedFlag.get()) {
                            throw CancellationException("Transcription stopped")
                        }
                        decodeWavFile(
                            context = appContext,
                            wavFile = wavFile,
                            shouldCancel = { decodeCancelledFlag.get() || discardedFlag.get() },
                        )
                    }
                }

                if (decodeCancelledFlag.get() || discardedFlag.get()) {
                    return@launch
                }

                val processed = applyPostProcessing(rawText, store)
                val durationMs = (endedAtMs - startedAtMs).coerceAtLeast(wavDurationMs(wavFile))
                val retainAudio = store.retainVoiceNoteAudio

                var insertedResult: DictationResult? = null
                if (processed.isNotBlank()) {
                    if (retainAudio) {
                        val title = defaultTitle(startedAtMs)
                        val transcript = Transcript(
                            sessionID = sessionId,
                            text = processed,
                            createdAt = startedAtMs,
                            engineIdentifier = modelId,
                            updatedAt = System.currentTimeMillis(),
                        )
                        val session = RecordingSession(
                            id = sessionId,
                            kind = "quickDictation",
                            title = title,
                            createdAt = startedAtMs,
                            startedAt = startedAtMs,
                            endedAt = endedAtMs,
                            phase = "completed",
                            audioFileName = wavFile.name,
                            transcriptID = transcript.id,
                            engineIdentifier = modelId,
                            keepsAudioRecording = true,
                            updatedAt = System.currentTimeMillis(),
                        )
                        val result = DictationResult(
                            sessionID = sessionId,
                            text = processed,
                            createdAt = startedAtMs,
                            engineIdentifier = modelId,
                            durationMs = durationMs,
                        )
                        store.insertTranscript(transcript)
                        store.insertRecordingSession(session)
                        store.insertDictationResult(result)
                        insertedResult = result
                    } else {
                        val result = DictationResult(
                            sessionID = null,
                            text = processed,
                            createdAt = startedAtMs,
                            engineIdentifier = modelId,
                            durationMs = durationMs,
                        )
                        store.insertDictationResult(result)
                        wavFile.delete()
                        insertedResult = result
                    }
                } else {
                    if (!retainAudio) {
                        wavFile.delete()
                    } else {
                        val transcript = Transcript(
                            sessionID = sessionId,
                            text = "",
                            createdAt = startedAtMs,
                            engineIdentifier = modelId,
                            updatedAt = System.currentTimeMillis(),
                        )
                        store.insertTranscript(transcript)
                        store.insertRecordingSession(
                            RecordingSession(
                                id = sessionId,
                                kind = "quickDictation",
                                title = defaultTitle(startedAtMs),
                                createdAt = startedAtMs,
                                startedAt = startedAtMs,
                                endedAt = endedAtMs,
                                phase = "completed",
                                audioFileName = wavFile.name,
                                transcriptID = transcript.id,
                                engineIdentifier = modelId,
                                keepsAudioRecording = true,
                                updatedAt = System.currentTimeMillis(),
                            )
                        )
                    }
                }

                resetActiveRefs()
                _captureState.value = CaptureState.Idle
                onCompleted(insertedResult)
            } catch (_: CancellationException) {
                // Stop Transcription or Discard already transitioned state and handled the WAV file.
            } catch (t: Throwable) {
                Log.e(TAG, "Voice note transcription failed", t)
                val message = "Transcription failed: ${t.message ?: "unknown error"}"
                persistRecoverableSession(
                    store = store,
                    sessionId = sessionId,
                    startedAtMs = startedAtMs,
                    endedAtMs = endedAtMs,
                    audioFileName = wavFile.name,
                    modelId = modelId,
                    errorMessage = message,
                )
                resetActiveRefs()
                _captureState.value = CaptureState.Idle
                onError(message)
            }
        }
    }

    /**
     * Cancels in-progress transcription WITHOUT deleting the WAV file and marks
     * the `RecordingSession` as `phase = "failed"` with `keepsAudioRecording = true`
     * so the user can retry transcription later from the timeline.
     */
    fun stopTranscription(
        store: SharedStore,
        onStopped: () -> Unit = {},
    ) {
        val state = _captureState.value
        if (state !is CaptureState.Transcribing) return

        decodeCancelledFlag.set(true)
        decodeJob?.cancel()
        decodeJob = null

        val sessionId = state.sessionId
        val startedAtMs = state.startedAtMs
        val endedAtMs = activeEndedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis()
        val audioFileName = state.audioFileName
        val modelId = activeModelId

        resetActiveRefs()
        _captureState.value = CaptureState.Idle

        managerScope.launch {
            persistRecoverableSession(
                store = store,
                sessionId = sessionId,
                startedAtMs = startedAtMs,
                endedAtMs = endedAtMs,
                audioFileName = audioFileName,
                modelId = modelId,
                errorMessage = "Transcription stopped. Tap Retry to transcribe later.",
            )
            onStopped()
        }
    }

    /** Discards the active recording/transcription and removes its temporary WAV file. */
    fun discardRecording() {
        discardedFlag.set(true)
        decodeCancelledFlag.set(true)
        recordingFlag.set(false)
        elapsedJob?.cancel()
        decodeJob?.cancel()

        val record = activeAudioRecord
        val wavFile = activeWavFile
        val thread = captureThread
        val pref = activeMicPref

        resetActiveRefs()
        _captureState.value = CaptureState.Idle

        Thread({
            try {
                record?.stop()
            } catch (_: Throwable) {
            }
            try {
                record?.release()
            } catch (_: Throwable) {
            }
            try {
                thread?.join(1_500L)
            } catch (_: InterruptedException) {
            }
            try {
                wavFile?.delete()
            } catch (_: Throwable) {
            }
        }, "VoiceNoteDiscard").start()

        // Ensure unused variable warning avoided; SCO is torn down by runCaptureLoop finally.
        @Suppress("UNUSED_EXPRESSION")
        pref
    }

    // ─────────────────────────── re-transcribe & delete ───────────────────────────

    /**
     * Re-transcribes (or retries) a retained WAV file on disk in bounded 10s chunks.
     * Updates both `Transcript.text` and the linked `DictationResult.text` +
     * `engineIdentifier` (inserting them if retrying a failed session).
     */
    suspend fun retranscribe(
        context: Context,
        sessionId: String,
        store: SharedStore,
    ): Result<String> {
        var claimed = false
        _retranscribingIds.update { current ->
            if (sessionId in current) {
                current
            } else {
                claimed = true
                current + sessionId
            }
        }
        if (!claimed) {
            return Result.failure(IllegalStateException("Re-transcription is already running"))
        }
        clearError(sessionId)

        val appContext = context.applicationContext
        val selectedModel = SpeechModels.selected(appContext)
        val existingSession = store.getRecordingSessionById(sessionId)
            ?: run {
                _retranscribingIds.update { it - sessionId }
                return Result.failure(IllegalStateException("Voice note session not found"))
            }

        val audioFile = audioFileFor(appContext, existingSession)
            ?: run {
                val msg = "Audio file is unavailable on disk."
                _errorsBySessionId.update { it + (sessionId to msg) }
                _retranscribingIds.update { it - sessionId }
                return Result.failure(IllegalStateException(msg))
            }

        if (!ModelManager(appContext, selectedModel).isDownloaded()) {
            val msg = "${selectedModel.shortName} model is not downloaded. Download it from Settings."
            _errorsBySessionId.update { it + (sessionId to msg) }
            _retranscribingIds.update { it - sessionId }
            return Result.failure(IllegalStateException(msg))
        }

        val wasRecoverable = existingSession.phase == "failed" || existingSession.phase == "transcriptionQueued"

        return try {
            val rawText = withContext(Dispatchers.IO) {
                decodeMutex.withLock {
                    val job = currentCoroutineContext()[Job]
                    decodeWavFile(
                        context = appContext,
                        wavFile = audioFile,
                        shouldCancel = { job?.isActive == false },
                    )
                }
            }

            val processed = applyPostProcessing(rawText, store)
            val now = System.currentTimeMillis()

            val existingTranscript = store.getTranscriptForSession(sessionId)
            val transcriptId = if (existingTranscript != null) {
                store.updateTranscript(
                    existingTranscript.copy(
                        text = processed,
                        engineIdentifier = selectedModel.id,
                        updatedAt = now,
                    )
                )
                existingTranscript.id
            } else {
                val created = Transcript(
                    sessionID = sessionId,
                    text = processed,
                    createdAt = existingSession.createdAt,
                    engineIdentifier = selectedModel.id,
                    updatedAt = now,
                )
                store.insertTranscript(created)
                created.id
            }

            val existingResult = store.getDictationResultBySessionId(sessionId)
            if (existingResult != null) {
                store.updateDictationResult(
                    existingResult.copy(
                        text = processed,
                        engineIdentifier = selectedModel.id,
                    )
                )
            } else if (processed.isNotBlank()) {
                val durationFromSession = if (existingSession.startedAt != null && existingSession.endedAt != null) {
                    (existingSession.endedAt - existingSession.startedAt).coerceAtLeast(0L)
                } else {
                    0L
                }
                val durationMs = durationFromSession.takeIf { it > 0L } ?: wavDurationMs(audioFile)
                store.insertDictationResult(
                    DictationResult(
                        sessionID = sessionId,
                        text = processed,
                        createdAt = existingSession.createdAt,
                        engineIdentifier = selectedModel.id,
                        durationMs = durationMs,
                    )
                )
            }

            store.updateRecordingSession(
                existingSession.copy(
                    phase = "completed",
                    transcriptID = transcriptId,
                    engineIdentifier = selectedModel.id,
                    errorMessage = null,
                    keepsAudioRecording = true,
                    updatedAt = now,
                )
            )
            clearError(sessionId)
            Result.success(processed)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.e(TAG, "Re-transcribe failed for $sessionId", t)
            val msg = "Re-transcription failed: ${t.message ?: "unknown error"}"
            _errorsBySessionId.update { it + (sessionId to msg) }
            if (wasRecoverable) {
                val latest = store.getRecordingSessionById(sessionId) ?: existingSession
                store.updateRecordingSession(
                    latest.copy(
                        phase = "failed",
                        errorMessage = msg,
                        keepsAudioRecording = true,
                        updatedAt = System.currentTimeMillis(),
                    )
                )
            }
            Result.failure(t)
        } finally {
            _retranscribingIds.update { it - sessionId }
        }
    }

    /**
     * Deletes ONLY the retained WAV file for [session], keeping the transcript
     * and linked `DictationResult` intact.
     */
    suspend fun deleteAudio(
        context: Context,
        session: RecordingSession,
        store: SharedStore,
    ): Boolean = withContext(Dispatchers.IO) {
        val file = rawAudioFile(context.applicationContext, session)
        val deleted = if (file != null && file.exists()) file.delete() else true
        if (!deleted) return@withContext false

        val latest = store.getRecordingSessionById(session.id) ?: session
        store.updateRecordingSession(clearedAudioSession(latest))
        clearError(session.id)
        true
    }

    /**
     * Deletes a recoverable failed/queued voice note session and its retained audio
     * file from local history.
     */
    suspend fun deleteRecoverableSession(
        context: Context,
        session: RecordingSession,
        store: SharedStore,
    ) = withContext(Dispatchers.IO) {
        rawAudioFile(context.applicationContext, session)?.let { file ->
            if (file.exists()) file.delete()
        }
        store.deleteTranscriptBySessionId(session.id)
        store.deleteRecordingSession(session)
        clearError(session.id)
    }

    /**
     * Deletes a completed `DictationResult` and, if it owns a retained session WAV,
     * removes the audio file + session + transcript as well.
     */
    suspend fun deleteDictationWithAudio(
        context: Context,
        dictation: DictationResult,
        store: SharedStore,
    ) = withContext(Dispatchers.IO) {
        store.deleteDictationResult(dictation.id)
        val sessionId = dictation.sessionID ?: return@withContext
        val session = store.getRecordingSessionById(sessionId)
        if (session != null) {
            rawAudioFile(context.applicationContext, session)?.let { file ->
                if (file.exists()) file.delete()
            }
            store.deleteTranscriptBySessionId(sessionId)
            store.deleteRecordingSession(session)
            clearError(sessionId)
        }
    }

    // ─────────────────────────── internal helpers ───────────────────────────

    private suspend fun persistRecoverableSession(
        store: SharedStore,
        sessionId: String,
        startedAtMs: Long,
        endedAtMs: Long,
        audioFileName: String,
        modelId: String,
        errorMessage: String,
    ) {
        val existing = store.getRecordingSessionById(sessionId)
        val base = existing ?: RecordingSession(
            id = sessionId,
            kind = "quickDictation",
            title = defaultTitle(startedAtMs),
            createdAt = startedAtMs,
            startedAt = startedAtMs,
            endedAt = endedAtMs,
            engineIdentifier = modelId,
        )
        val updated = recoverableSession(
            existing = base,
            audioFileName = audioFileName,
            errorMessage = errorMessage,
            endedAtMs = endedAtMs,
        )
        if (existing != null) {
            store.updateRecordingSession(updated)
        } else {
            store.insertRecordingSession(updated)
        }
    }

    private fun resetActiveRefs() {
        elapsedJob?.cancel()
        elapsedJob = null
        decodeJob = null
        captureThread = null
        activeSessionId = null
        activeStartedAtMs = 0L
        activeEndedAtMs = 0L
        activeWavFile = null
        activeSamplesWritten = 0L
        _inputLevel.value = 0f
    }

    private fun decodeWavFile(
        context: Context,
        wavFile: File,
        shouldCancel: () -> Boolean,
    ): String {
        val recognizer = SherpaRecognizerHolder.get(context)
        val stream = recognizer.createStream()
        return try {
            var sawSamples = false
            streamWavChunks(
                file = wavFile,
                chunkSamples = SAMPLE_RATE * DECODE_CHUNK_SECONDS,
            ) { samples, sampleRate ->
                if (shouldCancel()) {
                    throw CancellationException("Transcription stopped")
                }
                if (samples.isNotEmpty()) {
                    sawSamples = true
                    stream.acceptWaveform(samples, sampleRate)
                }
            }
            if (!sawSamples) return ""
            if (shouldCancel()) throw CancellationException("Transcription stopped")
            recognizer.decode(stream)
            if (shouldCancel()) throw CancellationException("Transcription stopped")
            recognizer.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    private suspend fun applyPostProcessing(rawText: String, store: SharedStore): String {
        var processed = rawText.trim()
        if (processed.isEmpty()) return processed
        if (store.isFillerWordRemovalEnabled) {
            processed = FillerWordFilter.apply(processed)
        }
        if (store.isCustomDictionaryEnabled) {
            processed = CustomWordMatcher.apply(processed, store.getCustomWords())
        }
        return processed.trim()
    }

    private fun defaultTitle(timestampMs: Long): String =
        "Voice Note · ${SimpleDateFormat("d MMM, h:mm a", Locale.getDefault()).format(Date(timestampMs))}"

    // ─────────────────────────── pure testable helpers ───────────────────────────

    /** Builds a standard 44-byte little-endian PCM RIFF/WAVE header. */
    internal fun buildWavHeader(
        dataBytes: Long,
        sampleRate: Int = SAMPLE_RATE,
        channels: Int = 1,
        bitsPerSample: Int = 16,
    ): ByteArray {
        val safeDataBytes = dataBytes.coerceAtLeast(0L)
        val byteRate = sampleRate.toLong() * channels * (bitsPerSample / 8)
        val blockAlign = channels * (bitsPerSample / 8)
        val header = ByteArray(WAV_HEADER_SIZE)

        fun putAscii(offset: Int, value: String) {
            for (i in value.indices) header[offset + i] = value[i].code.toByte()
        }

        fun putUInt32LE(offset: Int, value: Long) {
            header[offset] = (value and 0xFFL).toByte()
            header[offset + 1] = ((value shr 8) and 0xFFL).toByte()
            header[offset + 2] = ((value shr 16) and 0xFFL).toByte()
            header[offset + 3] = ((value shr 24) and 0xFFL).toByte()
        }

        fun putUInt16LE(offset: Int, value: Int) {
            header[offset] = (value and 0xFF).toByte()
            header[offset + 1] = ((value shr 8) and 0xFF).toByte()
        }

        putAscii(0, "RIFF")
        putUInt32LE(4, 36L + safeDataBytes)
        putAscii(8, "WAVE")
        putAscii(12, "fmt ")
        putUInt32LE(16, 16L)
        putUInt16LE(20, 1) // PCM
        putUInt16LE(22, channels)
        putUInt32LE(24, sampleRate.toLong())
        putUInt32LE(28, byteRate)
        putUInt16LE(32, blockAlign)
        putUInt16LE(34, bitsPerSample)
        putAscii(36, "data")
        putUInt32LE(40, safeDataBytes)
        return header
    }

    /** Writes or patches the 44-byte WAV header at offset 0 of [file]. */
    internal fun writeWavHeader(
        file: File,
        dataBytes: Long,
        sampleRate: Int = SAMPLE_RATE,
        channels: Int = 1,
        bitsPerSample: Int = 16,
    ) {
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(0L)
            raf.write(buildWavHeader(dataBytes, sampleRate, channels, bitsPerSample))
        }
    }

    /** Parses RIFF/WAVE headers (skipping non-fmt/data chunks) for 16-bit PCM WAV files. */
    internal fun parseWavDataInfo(file: File): WavDataInfo? {
        if (!file.exists() || !file.isFile || file.length() < WAV_HEADER_SIZE.toLong()) {
            return null
        }
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val riff = ByteArray(12)
                raf.readFully(riff)
                if (ascii(riff, 0, 4) != "RIFF" || ascii(riff, 8, 4) != "WAVE") {
                    return@use null
                }

                var audioFormat = -1
                var numChannels = 0
                var sampleRate = 0
                var bitsPerSample = 0
                var dataOffset = -1L
                var dataSize = 0L

                val chunkHeader = ByteArray(8)
                val fileLength = raf.length()
                while (raf.filePointer + 8L <= fileLength) {
                    raf.readFully(chunkHeader)
                    val chunkId = ascii(chunkHeader, 0, 4)
                    val rawChunkSize = readUInt32LE(chunkHeader, 4)
                    val chunkStart = raf.filePointer

                    when (chunkId) {
                        "fmt " -> {
                            if (rawChunkSize < 16L || chunkStart + 16L > fileLength) return@use null
                            val fmt = ByteArray(16)
                            raf.readFully(fmt)
                            audioFormat = readUInt16LE(fmt, 0)
                            numChannels = readUInt16LE(fmt, 2)
                            sampleRate = readUInt32LE(fmt, 4).toInt()
                            bitsPerSample = readUInt16LE(fmt, 14)
                        }
                        "data" -> {
                            dataOffset = chunkStart
                            val available = (fileLength - chunkStart).coerceAtLeast(0L)
                            // Treat unpatched 0-size data header (crash recovery) as reading to EOF.
                            dataSize = if (rawChunkSize <= 0L) available else min(rawChunkSize, available)
                            break
                        }
                    }

                    val padded = rawChunkSize + (rawChunkSize and 1L)
                    val nextPos = chunkStart + padded
                    if (nextPos <= chunkStart || nextPos > fileLength) break
                    raf.seek(nextPos)
                }

                if (audioFormat != 1 || numChannels <= 0 || sampleRate <= 0 || bitsPerSample != 16 || dataOffset < 0L) {
                    return@use null
                }
                WavDataInfo(
                    sampleRate = sampleRate,
                    numChannels = numChannels,
                    bitsPerSample = bitsPerSample,
                    dataOffset = dataOffset,
                    dataSize = dataSize,
                )
            }
        }.getOrNull()
    }

    /**
     * Streams a 16-bit PCM WAV file in bounded chunks (averaging multi-channel audio
     * to mono floats in `[-1, 1]`) without loading the full recording into memory.
     */
    internal fun streamWavChunks(
        file: File,
        chunkSamples: Int = SAMPLE_RATE * DECODE_CHUNK_SECONDS,
        onChunk: (samples: FloatArray, sampleRate: Int) -> Unit,
    ): Long {
        val info = parseWavDataInfo(file) ?: return 0L
        if (info.totalFrames <= 0L || chunkSamples <= 0) return 0L

        val bytesPerFrame = info.bytesPerFrame
        val maxChunkBytes = chunkSamples * bytesPerFrame
        val byteBuffer = ByteArray(maxChunkBytes)
        val floatBuffer = FloatArray(chunkSamples)
        var framesStreamed = 0L

        RandomAccessFile(file, "r").use { raf ->
            raf.seek(info.dataOffset)
            var bytesRemaining = info.dataSize

            while (bytesRemaining >= bytesPerFrame) {
                val targetBytes = min(bytesRemaining, maxChunkBytes.toLong()).toInt()
                val alignedTarget = (targetBytes / bytesPerFrame) * bytesPerFrame
                if (alignedTarget <= 0) break

                var bytesRead = 0
                while (bytesRead < alignedTarget) {
                    val read = raf.read(byteBuffer, bytesRead, alignedTarget - bytesRead)
                    if (read <= 0) break
                    bytesRead += read
                }

                val framesRead = bytesRead / bytesPerFrame
                if (framesRead <= 0) break

                if (info.numChannels == 1) {
                    for (i in 0 until framesRead) {
                        val off = i * 2
                        val lo = byteBuffer[off].toInt() and 0xFF
                        val hi = byteBuffer[off + 1].toInt()
                        val sample = ((hi shl 8) or lo).toShort().toInt()
                        floatBuffer[i] = sample / 32768f
                    }
                } else {
                    for (i in 0 until framesRead) {
                        var sum = 0f
                        val frameBase = i * bytesPerFrame
                        for (ch in 0 until info.numChannels) {
                            val off = frameBase + ch * 2
                            val lo = byteBuffer[off].toInt() and 0xFF
                            val hi = byteBuffer[off + 1].toInt()
                            val sample = ((hi shl 8) or lo).toShort().toInt()
                            sum += sample / 32768f
                        }
                        floatBuffer[i] = sum / info.numChannels
                    }
                }

                val chunk = if (framesRead == chunkSamples) {
                    floatBuffer.copyOf()
                } else {
                    floatBuffer.copyOf(framesRead)
                }
                onChunk(chunk, info.sampleRate)

                framesStreamed += framesRead
                bytesRemaining -= (framesRead * bytesPerFrame).toLong()
            }
        }
        return framesStreamed
    }

    /** Converts float samples in `[-1, 1]` to little-endian 16-bit PCM bytes into [out]. */
    internal fun floatsToPcm16Bytes(chunk: FloatArray, read: Int, out: ByteArray) {
        val count = min(read, chunk.size)
        for (i in 0 until count) {
            val s = (chunk[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort().toInt()
            out[i * 2] = (s and 0xFF).toByte()
            out[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
        }
    }

    /** RMS of [chunk] mapped via [MuesliAudioLevel.fromRms] to 0..1. */
    internal fun computeRmsLevel(chunk: FloatArray, read: Int): Float {
        if (read <= 0 || chunk.isEmpty()) return 0f
        val count = min(read, chunk.size)
        var sum = 0.0
        for (i in 0 until count) {
            val s = chunk[i]
            sum += s * s
        }
        val rms = sqrt(sum / count).toFloat()
        return MuesliAudioLevel.fromRms(rms)
    }

    /** Pure state transition used by [deleteAudio] to clear audio metadata while keeping transcript. */
    internal fun clearedAudioSession(
        session: RecordingSession,
        nowMs: Long = System.currentTimeMillis(),
    ): RecordingSession = session.copy(
        audioFileName = null,
        keepsAudioRecording = false,
        updatedAt = nowMs,
    )

    /** Pure state transition marking a session recoverable with retained audio on disk. */
    internal fun recoverableSession(
        existing: RecordingSession,
        audioFileName: String,
        errorMessage: String,
        endedAtMs: Long = System.currentTimeMillis(),
        phase: String = "failed",
        nowMs: Long = System.currentTimeMillis(),
    ): RecordingSession = existing.copy(
        phase = phase,
        endedAt = endedAtMs,
        audioFileName = audioFileName,
        keepsAudioRecording = true,
        errorMessage = errorMessage,
        updatedAt = nowMs,
    )

    private fun ascii(bytes: ByteArray, offset: Int, length: Int): String =
        String(bytes, offset, length, Charsets.US_ASCII)

    private fun readUInt16LE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun readUInt32LE(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFFL) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFFL) shl 24)
}
