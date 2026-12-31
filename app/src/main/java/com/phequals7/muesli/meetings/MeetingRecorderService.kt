package com.phequals7.muesli.meetings

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.phequals7.muesli.MainActivity
import com.phequals7.muesli.R
import com.phequals7.muesli.audio.AudioInputRouteManager
import com.phequals7.muesli.data.SharedStore
import com.phequals7.muesli.data.entity.RecordingSession
import com.phequals7.muesli.data.entity.Transcript
import com.phequals7.muesli.engine.SherpaRecognizerHolder
import com.phequals7.muesli.model.ModelManager
import com.phequals7.muesli.model.SpeechModels
import com.phequals7.muesli.ui.components.MuesliAudioLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Foreground service that records a meeting and transcribes it on-device.
 *
 * Pipeline (Android counterpart of the iOS StreamingMeetingRecorder):
 *   AudioRecord 16 kHz float → WAV retention (16-bit PCM) → Silero VAD
 *   speech segmentation (bundled model, iOS 3–60 s FluidAudio-VAD parity)
 *   → sequential Parakeet decode per segment → merged live transcript in
 *   [MeetingRecordingController] → Transcript row on stop. When speaker
 *   labels are enabled, the finished WAV is diarized (bundled pyannote +
 *   TitaNet models) and chunks are prefixed with "Speaker N · m:ss".
 *
 * If the VAD cannot be created, chunking falls back to fixed 30 s rotation.
 */
class MeetingRecorderService : Service() {

    companion object {
        private const val TAG = "MeetingRecorder"
        const val ACTION_START = "com.phequals7.muesli.meetings.START"
        const val ACTION_STOP = "com.phequals7.muesli.meetings.STOP"
        const val ACTION_DISCARD = "com.phequals7.muesli.meetings.DISCARD"
        const val EXTRA_SESSION_ID = "session_id"
        const val EXTRA_TITLE = "title"
        const val EXTRA_TEMPLATE_ID = "template_id"

        private const val SAMPLE_RATE = 16000
        private const val CHUNK_SECONDS = 30 // fallback when VAD is unavailable
        private const val PARTIAL_INTERVAL_MS = 5_000L
        private const val CHANNEL_ID = "meeting_recording"
        private const val NOTIFICATION_ID = 42

        // Survives stopSelf()/onDestroy() so Room persistence, diarization, and
        // post-stop AI summaries complete reliably even after teardown.
        private val finalizeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val summaryScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private const val WAKE_LOCK_TIMEOUT_MS = 4 * 60 * 60 * 1000L // 4 hours safety cap
    }

    /** A finished audio chunk ready for decode, with its position in the recording. */
    private data class TimedChunk(val pcm: FloatArray, val startSec: Float, val endSec: Float)

    private data class DiarizationOutcome(val speakerTranscript: String, val state: String)

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val decodeExecutor = Executors.newSingleThreadExecutor()
    private val capturing = AtomicBoolean(false)

    private lateinit var store: SharedStore

    private var sessionId: String? = null
    private var sessionTitle: String = ""
    private var startedAtMs: Long = 0

    private var audioRecord: AudioRecord? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var activeMicPref = AudioInputRouteManager.MicPreference.AUTO
    private var captureThread: Thread? = null
    @Volatile
    private var audioWriter: CheckpointingAudioWriter? = null
    @Volatile
    private var writerFinalized = false
    private var continuousWavFile: File? = null
    private var checkpointDir: File? = null

    private val lock = Object()
    // Fixed-chunk fallback accumulation as append-only parts (concatenated
    // once at rotation — the old per-100ms copyOf churned quadratically and
    // contributed to OOM on low-heap devices). VAD mode leaves this empty.
    private val currentChunkParts = mutableListOf<FloatArray>()
    private var currentChunkSize = 0
    private var currentChunkStartSec = 0f
    private var samplesCaptured = 0L
    private var vad: Vad? = null
    private val finishedChunks = LinkedBlockingQueue<TimedChunk>()
    private val transcriptParts = mutableListOf<SpeakerLabeler.TimedText>()
    private var lastTranscriptPartCount = -1
    private var lastTranscriptJoined = ""
    private val decodeBusy = AtomicBoolean(false)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        store = SharedStore(applicationContext)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val id = intent.getStringExtra(EXTRA_SESSION_ID) ?: UUID.randomUUID().toString()
                val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
                val templateId = intent.getStringExtra(EXTRA_TEMPLATE_ID) ?: MeetingTemplate.GENERAL.id
                startRecording(id, title, templateId)
            }
            ACTION_STOP -> stopRecording(discard = false)
            ACTION_DISCARD -> stopRecording(discard = true)
        }
        return START_NOT_STICKY
    }

    // ── lifecycle ────────────────────────────────────────────────────────

    private fun startRecording(id: String, title: String, templateId: String) {
        if (capturing.get()) return

        val selectedModel = SpeechModels.selected(this)
        if (!ModelManager(this, selectedModel).isDownloaded()) {
            failSession(id, title, templateId, "${selectedModel.shortName} model is not downloaded")
            return
        }

        val retainAudio = store.retainMeetingAudio
        val contFile = if (retainAudio) {
            File(filesDir, "meetings/$id.wav")
        } else {
            File(filesDir, "meetings/.tmp-$id.wav")
        }
        val cpDir = File(filesDir, "checkpoints/$id")

        sessionId = id
        sessionTitle = title
        startedAtMs = System.currentTimeMillis()
        continuousWavFile = contFile
        checkpointDir = cpDir
        writerFinalized = false
        transcriptParts.clear()
        lastTranscriptPartCount = -1
        lastTranscriptJoined = ""
        synchronized(lock) {
            currentChunkParts.clear()
            currentChunkSize = 0
            currentChunkStartSec = 0f
            samplesCaptured = 0L
        }
        finishedChunks.clear()
        vad = try {
            Vad(
                assetManager = assets,
                config = VadModelConfig(
                    sileroVadModelConfig = SileroVadModelConfig(
                        model = "models/silero_vad.onnx",
                        threshold = 0.5f,
                        minSilenceDuration = 0.5f,
                        minSpeechDuration = 0.5f,
                        windowSize = 512,
                        // iOS rotates VAD chunks at 3–60 s; 30 s caps decode latency per chunk.
                        maxSpeechDuration = 30f,
                    ),
                    sampleRate = SAMPLE_RATE,
                    numThreads = 1,
                    provider = "cpu",
                ),
            )
        } catch (t: Throwable) {
            Log.w(TAG, "VAD unavailable, falling back to fixed ${CHUNK_SECONDS}s chunks: ${t.message}")
            null
        }

        // Set activeSessionId before inserting the "recording" DB row so
        // RecoveryManager cannot mistake a freshly-started session as orphaned.
        acquireWakeLock()
        startForegroundWithNotification(title)
        MeetingRecordingController.onCaptureStarted(id, title)

        finalizeScope.launch {
            store.insertRecordingSession(
                RecordingSession(
                    id = id,
                    kind = "meeting",
                    title = title,
                    startedAt = startedAtMs,
                    phase = "recording",
                    audioFileName = contFile.name,
                    engineIdentifier = selectedModel.id,
                    templateId = templateId,
                    keepsAudioRecording = retainAudio,
                    isLongForm = true,
                    checkpointDir = cpDir.absolutePath,
                    updatedAt = startedAtMs,
                )
            )
        }

        try {
            // Warm the recognizer in parallel with capture startup.
            decodeExecutor.execute {
                try {
                    SherpaRecognizerHolder.get(applicationContext)
                } catch (t: Throwable) {
                    Log.e(TAG, "Recognizer warm-up failed", t)
                }
            }
            // Flip capturing true BEFORE launching captureThread so the loop never exits early.
            capturing.set(true)
            startCaptureThread()
        } catch (t: Throwable) {
            capturing.set(false)
            Log.e(TAG, "Failed to start capture", t)
            audioWriter?.discardFailedStart()
            audioWriter = null
            writerFinalized = true
            cpDir.deleteRecursively()
            failSession(id, title, templateId, "Could not start microphone: ${t.message}")
            teardown()
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "Foreground service timeout reached (fgsType=$fgsType); finalizing meeting cleanly")
        if (capturing.get()) {
            stopRecording(discard = false)
        } else {
            MeetingRecordingController.onFinished()
            finalizeScope.launch {
                runCatching { RecoveryManager.scanAndMarkInterrupted(applicationContext) }
            }
            teardown()
        }
    }

    private fun stopRecording(discard: Boolean) {
        if (!capturing.compareAndSet(true, false)) {
            Log.w(TAG, "stopRecording called while not capturing; clearing state and scanning recovery")
            MeetingRecordingController.onFinished()
            finalizeScope.launch {
                runCatching { RecoveryManager.scanAndMarkInterrupted(applicationContext) }
            }
            teardown()
            return
        }
        MeetingRecordingController.onFinalizing()

        // Immediately unblock AudioRecord.read(READ_BLOCKING) before joining captureThread.
        try {
            audioRecord?.stop()
        } catch (_: Throwable) {
        }

        decodeExecutor.execute {
            try {
                captureThread?.join(3_000)
            } catch (_: InterruptedException) {
            }
            try {
                audioRecord?.release()
            } catch (_: Throwable) {
            }
            audioRecord = null
            AudioInputRouteManager(applicationContext).stopBluetoothSco(activeMicPref)

            if (!discard) {
                // Flush trailing speech out of the VAD, then rotate any
                // remaining fixed-fallback chunk.
                vad?.let { v ->
                    try {
                        v.flush()
                        drainVadSegments(v)
                    } catch (t: Throwable) {
                        Log.w(TAG, "VAD flush failed: ${t.message}")
                    }
                }
                synchronized(lock) {
                    if (currentChunkSize > 0) {
                        val endSec = samplesCaptured.toFloat() / SAMPLE_RATE
                        finishedChunks.offer(TimedChunk(concatParts(), currentChunkStartSec, endSec))
                        currentChunkParts.clear()
                        currentChunkSize = 0
                    }
                }
                drainChunkQueue()
            }

            val writer = audioWriter
            audioWriter = null
            val writeResult = if (discard) {
                writer?.cancel()
                null
            } else {
                writer?.finish()
            }
            writerFinalized = true

            val id = sessionId
            val cpDir = checkpointDir
            val retainAudio = store.retainMeetingAudio
            val chunksSnapshot = synchronized(transcriptParts) { transcriptParts.toList() }
            val plainText = chunksSnapshot.joinToString("\n\n") { it.text }.trim()
            val endedAt = System.currentTimeMillis()
            val appContext = applicationContext
            val persistStore = SharedStore(appContext)
            val speakersEnabled = persistStore.speakerLabelsEnabled

            var finalWavFile = if (discard) null else (writeResult?.continuousAudioFile ?: continuousWavFile)
            if (!discard && id != null) {
                // If continuous writes failed or left an empty file, stitch checkpoints.
                if (finalWavFile == null || !CheckpointingAudioWriter.hasRecoverableAudio(finalWavFile)) {
                    val checkpoints = cpDir?.let { CheckpointingAudioWriter.listCheckpointFiles(it) }.orEmpty()
                    if (checkpoints.isNotEmpty()) {
                        val fallbackTarget = File(filesDir, "meetings/$id.wav")
                        try {
                            val bytes = CheckpointingAudioWriter.concatWavsTo(checkpoints, fallbackTarget, SAMPLE_RATE)
                            if (bytes > 0L) finalWavFile = fallbackTarget
                        } catch (t: Throwable) {
                            Log.w(TAG, "Failed to stitch checkpoints on stop: ${t.message}")
                        }
                    }
                } else {
                    try {
                        CheckpointingAudioWriter.repairWavHeaderIfNeeded(finalWavFile, SAMPLE_RATE)
                    } catch (_: Throwable) {
                    }
                }
            }

            val hasUsableWav = finalWavFile != null && CheckpointingAudioWriter.hasRecoverableAudio(finalWavFile)
            val retainedWavName = if (retainAudio && hasUsableWav) finalWavFile.name else null
            val willDiarize = !discard && speakersEnabled && hasUsableWav && plainText.isNotBlank()
            releaseVad()

            // Persist the meeting, audio reference, and plain transcript FIRST on
            // finalizeScope (survives service teardown) BEFORE running slow diarization.
            finalizeScope.launch {
                var savedTranscript: Transcript? = null
                try {
                    if (id != null) {
                        val existing = persistStore.getRecordingSessionById(id)
                        if (existing != null) {
                            if (discard) {
                                finalWavFile?.delete()
                                cpDir?.let { if (it.exists()) it.deleteRecursively() }
                                persistStore.updateRecordingSession(
                                    existing.copy(
                                        phase = "cancelled",
                                        endedAt = endedAt,
                                        audioFileName = null,
                                        keepsAudioRecording = false,
                                        checkpointDir = null,
                                        updatedAt = endedAt,
                                    )
                                )
                            } else {
                                val transcript = Transcript(
                                    sessionID = id,
                                    text = plainText,
                                    engineIdentifier = existing.engineIdentifier
                                        ?: SpeechModels.selected(appContext).id,
                                    speakerTranscript = "",
                                    diarizationState = if (willDiarize) "running" else "notStarted",
                                    updatedAt = endedAt,
                                )
                                persistStore.insertTranscript(transcript)
                                savedTranscript = transcript
                                persistStore.updateRecordingSession(
                                    existing.copy(
                                        phase = "completed",
                                        endedAt = endedAt,
                                        audioFileName = retainedWavName,
                                        keepsAudioRecording = retainedWavName != null,
                                        transcriptID = transcript.id,
                                        checkpointDir = null,
                                        updatedAt = endedAt,
                                    )
                                )
                                // Remove checkpoints only after final WAV and Transcript are persisted.
                                cpDir?.let { if (it.exists()) it.deleteRecursively() }
                            }
                        } else if (discard) {
                            cpDir?.let { if (it.exists()) it.deleteRecursively() }
                        }
                    }
                } catch (t: Throwable) {
                    Log.e(TAG, "Failed persisting finalized meeting $id", t)
                }

                // Mark meeting finished immediately so UI displays the audio & raw transcript
                // while optional speaker diarization runs in the background.
                MeetingRecordingController.onFinished()

                var finalSpeakerTranscript = ""
                if (!discard && savedTranscript != null && id != null) {
                    if (willDiarize) {
                        updateNotificationText("Labeling speakers…")
                        val wavForDiarization = finalWavFile!!
                        val diarization = try {
                            diarizeAndLabel(wavForDiarization, chunksSnapshot)
                        } catch (t: Throwable) {
                            Log.w(TAG, "Diarization failed, keeping unlabeled transcript: ${t.message}")
                            DiarizationOutcome("", "failed")
                        } finally {
                            if (!retainAudio) {
                                wavForDiarization.delete()
                            }
                        }
                        finalSpeakerTranscript = diarization.speakerTranscript
                        runCatching {
                            val latest = persistStore.getTranscriptForSession(id) ?: savedTranscript
                            persistStore.updateTranscript(
                                latest.copy(
                                    speakerTranscript = diarization.speakerTranscript,
                                    diarizationState = diarization.state,
                                    updatedAt = System.currentTimeMillis(),
                                )
                            )
                        }.onFailure { t ->
                            Log.w(TAG, "Failed updating diarized transcript for $id: ${t.message}")
                        }
                    } else if (!retainAudio) {
                        finalWavFile?.delete()
                    }

                    maybeRunSummary(
                        sessionId = id,
                        transcriptId = savedTranscript.id,
                        plainText = plainText,
                        speakerTranscript = finalSpeakerTranscript,
                    )
                }

                teardown()
            }
        }
    }

    /** Runs memory-bounded diarization on the recorded WAV and renders a
     * speaker-grouped transcript separately from the plain raw transcript text. */
    private fun diarizeAndLabel(
        wav: File,
        chunks: List<SpeakerLabeler.TimedText>,
    ): DiarizationOutcome {
        val segments = SpeakerDiarizer(applicationContext).diarizeWavFile(wav)
        if (segments.isEmpty()) return DiarizationOutcome("", "failed")
        val labeled = SpeakerLabeler.render(chunks, segments)
        return if (labeled.isBlank()) {
            DiarizationOutcome("", "failed")
        } else {
            DiarizationOutcome(labeled, "completed")
        }
    }

    private fun releaseVad() {
        try {
            vad?.release()
        } catch (_: Throwable) {
        }
        vad = null
    }

    /**
     * AI meeting notes (iOS finalizeMeetingTranscript parity): runs after the
     * transcript is saved when summaries are enabled and the selected backend
     * has credentials. On failure the raw transcript is preserved inside
     * failureNotes, mirroring iOS.
     */
    private fun maybeRunSummary(
        sessionId: String,
        transcriptId: String,
        plainText: String,
        speakerTranscript: String,
    ) {
        if (!store.summariesEnabled) return

        val appContext = applicationContext
        val summaryStore = SharedStore(appContext)
        val client = com.phequals7.muesli.summaries.MeetingSummaryClient(appContext)
        val transcriptForSummary = speakerTranscript.ifBlank { plainText }

        summaryScope.launch {
            val session = summaryStore.getRecordingSessionById(sessionId) ?: return@launch
            val existingTranscript = summaryStore.getTranscriptForSession(sessionId)

            if (transcriptForSummary.isBlank() || !client.isConfigured()) {
                val now = System.currentTimeMillis()
                existingTranscript?.let {
                    summaryStore.updateTranscript(
                        it.copy(
                            summaryState = "unavailable",
                            summaryErrorMessage = null,
                            updatedAt = now,
                        )
                    )
                }
                summaryStore.updateRecordingSession(
                    session.copy(summaryState = "unavailable", updatedAt = now)
                )
                return@launch
            }

            val genNow = System.currentTimeMillis()
            existingTranscript?.let {
                summaryStore.updateTranscript(
                    it.copy(
                        summaryState = "generating",
                        summaryErrorMessage = null,
                        updatedAt = genNow,
                    )
                )
            }
            summaryStore.updateRecordingSession(
                session.copy(summaryState = "generating", updatedAt = genNow)
            )
            try {
                val result = client.summarize(
                    transcript = transcriptForSummary,
                    meetingTitle = session.title,
                    template = MeetingTemplate.fromId(session.templateId),
                    manualNotesToRetain = session.manualNotes.ifBlank { null },
                )
                val doneNow = System.currentTimeMillis()
                val latestSession = summaryStore.getRecordingSessionById(sessionId) ?: return@launch
                val latestTranscript = summaryStore.getTranscriptForSession(sessionId)
                    ?.takeIf { it.id == transcriptId }
                    ?: summaryStore.getTranscriptForSession(sessionId)
                latestTranscript?.let {
                    summaryStore.updateTranscript(
                        it.copy(
                            summaryText = result.notes,
                            summaryState = "completed",
                            summaryErrorMessage = null,
                            updatedAt = doneNow,
                        )
                    )
                }
                summaryStore.updateRecordingSession(
                    latestSession.copy(
                        summaryText = result.notes,
                        summaryState = "completed",
                        title = result.title,
                        updatedAt = doneNow,
                    )
                )
            } catch (t: Throwable) {
                Log.e(TAG, "summary generation failed", t)
                val failNow = System.currentTimeMillis()
                val latestSession = summaryStore.getRecordingSessionById(sessionId) ?: return@launch
                val failureNotes = client.failureNotes(
                    transcript = transcriptForSummary,
                    meetingTitle = latestSession.title,
                    error = t,
                    manualNotes = latestSession.manualNotes.ifBlank { null },
                )
                val errorMsg = t.message ?: "Summary generation failed"
                val latestTranscript = summaryStore.getTranscriptForSession(sessionId)
                    ?.takeIf { it.id == transcriptId }
                    ?: summaryStore.getTranscriptForSession(sessionId)
                latestTranscript?.let {
                    summaryStore.updateTranscript(
                        it.copy(
                            summaryText = failureNotes,
                            summaryState = "failed",
                            summaryErrorMessage = errorMsg,
                            updatedAt = failNow,
                        )
                    )
                }
                summaryStore.updateRecordingSession(
                    latestSession.copy(
                        summaryText = failureNotes,
                        summaryState = "failed",
                        updatedAt = failNow,
                    )
                )
            }
        }
    }

    private fun failSession(id: String, title: String, templateId: String, message: String) {
        serviceScope.launch {
            store.insertRecordingSession(
                RecordingSession(
                    id = id,
                    kind = "meeting",
                    title = title.ifEmpty { "Untitled Meeting" },
                    phase = "failed",
                    errorMessage = message,
                    engineIdentifier = SpeechModels.selected(this@MeetingRecorderService).id,
                    templateId = templateId,
                )
            )
            MeetingRecordingController.onFinished()
        }
    }

    private fun teardown() {
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun acquireWakeLock() {
        try {
            if (wakeLock?.isHeld == true) return
            val pm = getSystemService(PowerManager::class.java) ?: return
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "muesli:meeting_recording").apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_TIMEOUT_MS)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to acquire wake lock: ${t.message}")
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Throwable) {
        }
        wakeLock = null
    }

    private fun updateNotificationText(statusText: String) {
        try {
            val openApp = PendingIntent.getActivity(
                this, 0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )
            val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(statusText)
                .setContentText(sessionTitle.ifEmpty { "Muesli" })
                .setContentIntent(openApp)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setProgress(0, 0, true)
                .build()
            getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification)
        } catch (_: Throwable) {
        }
    }

    override fun onDestroy() {
        capturing.set(false)
        releaseWakeLock()
        try {
            audioRecord?.stop()
        } catch (_: Throwable) {
        }
        audioRecord?.release()
        audioRecord = null
        AudioInputRouteManager(applicationContext).stopBluetoothSco(activeMicPref)
        // On abrupt service teardown, patch headers and close handles while
        // preserving checkpoints and continuous WAV on disk for RecoveryManager.
        if (!writerFinalized) {
            audioWriter?.finish()
            audioWriter = null
            writerFinalized = true
        }
        releaseVad()
        decodeExecutor.shutdown()
        serviceScope.cancel()
        super.onDestroy()
    }

    // ── capture ──────────────────────────────────────────────────────────

    @SuppressLint("MissingPermission") // RECORD_AUDIO granted before reaching here
    private fun startCaptureThread() {
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT
        )
        val pref = AudioInputRouteManager.MicPreference.fromId(store.micPreference)
        activeMicPref = pref
        val routeManager = AudioInputRouteManager(applicationContext)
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
            .setBufferSizeInBytes(maxOf(minBuffer, SAMPLE_RATE))
            .build()
        check(record.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord failed to initialize" }
        routeManager.resolveDevice(pref)?.let { record.setPreferredDevice(it) }
        audioRecord = record

        // Both a continuous WAV and rotating 30s checkpoints are streamed to
        // disk via CheckpointingAudioWriter so an OS kill leaves playable
        // audio for RecoveryManager.
        val contFile = continuousWavFile ?: (if (store.retainMeetingAudio) {
            File(filesDir, "meetings/${sessionId}.wav")
        } else {
            File(filesDir, "meetings/.tmp-${sessionId}.wav")
        }).also { continuousWavFile = it }
        val cpDir = checkpointDir ?: File(filesDir, "checkpoints/${sessionId}").also {
            checkpointDir = it
        }
        audioWriter = CheckpointingAudioWriter(
            continuousAudioFile = contFile,
            checkpointDirectory = cpDir,
            sampleRate = SAMPLE_RATE,
            headerPatchIntervalFrames = SAMPLE_RATE * CheckpointingAudioWriter.DEFAULT_HEADER_PATCH_SECONDS,
            checkpointDurationFrames = SAMPLE_RATE * CheckpointingAudioWriter.DEFAULT_CHECKPOINT_SECONDS,
            onFailure = { failure ->
                Log.w(TAG, "CheckpointingAudioWriter failure: $failure")
            },
        )

        record.startRecording()

        captureThread = Thread {
            val chunk = FloatArray(SAMPLE_RATE / 25) // 40 ms (25 Hz)
            var lastPartialAt = System.currentTimeMillis()

            while (capturing.get()) {
                val read = record.read(chunk, 0, chunk.size, AudioRecord.READ_BLOCKING)
                if (read <= 0) continue

                audioWriter?.append(chunk, read)
                publishLevel(chunk, read)

                val frame = chunk.copyOf(read)
                val frameStartSec: Float
                synchronized(lock) {
                    frameStartSec = samplesCaptured.toFloat() / SAMPLE_RATE
                    samplesCaptured += read
                }

                val v = vad
                if (v != null) {
                    try {
                        v.acceptWaveform(frame)
                        drainVadSegments(v)
                    } catch (t: Throwable) {
                        Log.w(TAG, "VAD failed mid-capture, using fixed chunks: ${t.message}")
                        try { v.release() } catch (_: Throwable) {}
                        vad = null
                    }
                } else {
                    synchronized(lock) {
                        if (currentChunkSize == 0) currentChunkStartSec = frameStartSec
                        currentChunkParts.add(frame)
                        currentChunkSize += read
                        if (currentChunkSize >= SAMPLE_RATE * CHUNK_SECONDS) {
                            finishedChunks.offer(
                                TimedChunk(
                                    concatParts(),
                                    currentChunkStartSec,
                                    currentChunkStartSec + currentChunkSize.toFloat() / SAMPLE_RATE
                                )
                            )
                            currentChunkParts.clear()
                            currentChunkSize = 0
                        }
                    }
                }
                scheduleChunkDecode()

                val elapsedSec = ((System.currentTimeMillis() - startedAtMs) / 1000L).toInt()
                val now = System.currentTimeMillis()
                if (now - lastPartialAt >= PARTIAL_INTERVAL_MS) {
                    lastPartialAt = now
                    schedulePartial()
                }
                val transcriptJoined = synchronized(transcriptParts) {
                    if (transcriptParts.size != lastTranscriptPartCount) {
                        lastTranscriptPartCount = transcriptParts.size
                        lastTranscriptJoined = transcriptParts.joinToString("\n\n") { it.text }
                    }
                    lastTranscriptJoined
                }
                MeetingRecordingController.onProgress(
                    elapsedSec,
                    lastLevel,
                    lastPartial,
                    transcriptJoined,
                )
            }
        }.also { it.start() }
    }

    /** Concatenates the fallback chunk parts once (call with [lock] held). */
    private fun concatParts(): FloatArray {
        val out = FloatArray(currentChunkSize)
        var offset = 0
        for (part in currentChunkParts) {
            System.arraycopy(part, 0, out, offset, part.size)
            offset += part.size
        }
        return out
    }

    /** Pops every completed speech segment out of the VAD into the decode
     * queue. Must be called after acceptWaveform/flush. */
    private fun drainVadSegments(v: Vad) {
        while (!v.empty()) {
            val segment = v.front()
            v.pop()
            if (segment.samples.size < SAMPLE_RATE / 2) continue
            val startSec = segment.start.toFloat() / SAMPLE_RATE
            val endSec = startSec + segment.samples.size.toFloat() / SAMPLE_RATE
            finishedChunks.offer(TimedChunk(segment.samples, startSec, endSec))
        }
        scheduleChunkDecode()
    }

    @Volatile
    private var lastLevel = 0f

    @Volatile
    private var lastPartial = ""

    private fun publishLevel(chunk: FloatArray, read: Int) {
        var sum = 0.0
        for (i in 0 until read) sum += chunk[i] * chunk[i]
        val rms = kotlin.math.sqrt(sum / read).toFloat()
        lastLevel = MuesliAudioLevel.fromRms(rms)
    }

    // ── transcription ────────────────────────────────────────────────────

    private fun scheduleChunkDecode() {
        if (!decodeBusy.compareAndSet(false, true)) return
        decodeExecutor.execute {
            try {
                drainChunkQueue()
            } finally {
                decodeBusy.set(false)
            }
        }
    }

    /** Decodes every finished chunk currently queued. Must run on decodeExecutor. */
    private fun drainChunkQueue() {
        while (true) {
            val chunk = finishedChunks.poll() ?: break
            if (chunk.pcm.size < SAMPLE_RATE / 2) continue
            try {
                val text = decode(chunk.pcm)
                if (text.isNotBlank()) {
                    synchronized(transcriptParts) {
                        transcriptParts.add(SpeakerLabeler.TimedText(chunk.startSec, chunk.endSec, text))
                    }
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Chunk decode failed", t)
            }
        }
    }

    /** Re-decodes the in-progress chunk for live feedback. Disabled: the
     * re-decode doubles CPU use and the flickering preview tested poorly. */
    private fun schedulePartial() = Unit

    private fun decode(pcm: FloatArray): String {
        val recognizer = SherpaRecognizerHolder.get(applicationContext)
        val stream = recognizer.createStream()
        val raw = try {
            stream.acceptWaveform(pcm, SAMPLE_RATE)
            recognizer.decode(stream)
            recognizer.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
        return postProcess(raw)
    }

    /** Filler-word removal + custom dictionary, same pipeline as dictation
     * (iOS applies TranscriptPostProcessor to meeting chunks too). */
    private fun postProcess(text: String): String {
        if (text.isBlank()) return text
        var processed = text
        if (store.isFillerWordRemovalEnabled) {
            processed = com.phequals7.muesli.utils.FillerWordFilter.apply(processed)
        }
        if (store.isCustomDictionaryEnabled) {
            processed = kotlinx.coroutines.runBlocking {
                com.phequals7.muesli.utils.CustomWordMatcher.apply(processed, store.getCustomWords())
            }
        }
        return processed.trim()
    }

    // ── notification ─────────────────────────────────────────────────────

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Meeting Recording",
            NotificationManager.IMPORTANCE_LOW
        ).apply { description = "Shown while Muesli records a meeting" }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun startForegroundWithNotification(title: String) {
        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, MeetingRecorderService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val discardIntent = PendingIntent.getService(
            this, 2,
            Intent(this, MeetingRecorderService::class.java).setAction(ACTION_DISCARD),
            PendingIntent.FLAG_IMMUTABLE
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Recording meeting")
            .setContentText(title.ifEmpty { "Muesli" })
            .setContentIntent(openApp)
            .setOngoing(true)
            .setWhen(startedAtMs)
            .setUsesChronometer(true)
            .addAction(0, "Stop", stopIntent)
            .addAction(0, "Discard", discardIntent)
            .build()

        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }
}
