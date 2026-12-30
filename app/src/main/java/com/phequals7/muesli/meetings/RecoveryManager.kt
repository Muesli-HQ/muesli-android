package com.phequals7.muesli.meetings

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.phequals7.muesli.data.SharedStore
import com.phequals7.muesli.data.entity.Transcript
import com.phequals7.muesli.engine.SherpaRecognizerHolder
import com.phequals7.muesli.model.ModelManager
import com.phequals7.muesli.model.SpeechModels
import com.phequals7.muesli.utils.CustomWordMatcher
import com.phequals7.muesli.utils.FillerWordFilter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

enum class RecoveryAction {
    SKIP_ACTIVE,
    USE_CONTINUOUS_WAV,
    STITCH_CHECKPOINTS,
    MARK_FAILED,
}

data class RecoveryPlan(
    val action: RecoveryAction,
    val continuousFile: File? = null,
    val checkpointFiles: List<File> = emptyList(),
)

/**
 * Pure JVM recovery classification logic (no Android imports) so unit tests
 * can validate interruption detection and audio source selection quickly.
 */
object RecoveryClassifier {
    const val INTERRUPTED_NO_AUDIO_MESSAGE =
        "Recording was interrupted before audio could be saved."

    fun plan(
        sessionId: String,
        activeSessionId: String?,
        phase: String,
        continuousCandidates: List<File>,
        checkpointDirs: List<File>,
    ): RecoveryPlan {
        if (phase != "recording" || sessionId == activeSessionId) {
            return RecoveryPlan(RecoveryAction.SKIP_ACTIVE)
        }

        val playableContinuous = continuousCandidates
            .distinctBy { it.absolutePath }
            .firstOrNull { CheckpointingAudioWriter.hasRecoverableAudio(it) }
        if (playableContinuous != null) {
            return RecoveryPlan(
                action = RecoveryAction.USE_CONTINUOUS_WAV,
                continuousFile = playableContinuous,
            )
        }

        val checkpoints = checkpointDirs
            .distinctBy { it.absolutePath }
            .flatMap { CheckpointingAudioWriter.listCheckpointFiles(it) }
            .distinctBy { it.absolutePath }
            .sortedBy { it.name }
        if (checkpoints.isNotEmpty()) {
            return RecoveryPlan(
                action = RecoveryAction.STITCH_CHECKPOINTS,
                checkpointFiles = checkpoints,
            )
        }

        return RecoveryPlan(RecoveryAction.MARK_FAILED)
    }
}

/**
 * Detects meeting recordings interrupted by an OS kill/crash, stitches
 * surviving checkpoint WAVs when necessary, and transcribes recovered audio
 * off the main thread.
 */
object RecoveryManager {
    private const val TAG = "RecoveryManager"
    private const val SAMPLE_RATE = CheckpointingAudioWriter.DEFAULT_SAMPLE_RATE
    private const val FALLBACK_CHUNK_SECONDS = 30
    private const val VAD_STREAM_CHUNK_FRAMES = SAMPLE_RATE // 1s streaming reads into VAD

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlightSessionIds = ConcurrentHashMap.newKeySet<String>()

    /**
     * Scans Room for `recording_sessions` stuck in `phase == "recording"` that
     * are not currently active in [MeetingRecordingController].
     *
     * Sessions with playable continuous WAV or checkpoint WAVs are stitched (if
     * needed) and moved to `phase = "transcriptionQueued"` with
     * `keepsAudioRecording = true`. Sessions without recoverable audio are
     * marked `phase = "failed"`.
     */
    suspend fun scanAndMarkInterrupted(context: Context): Int = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val store = SharedStore(appContext)
        val meetingsDir = File(appContext.filesDir, "meetings").apply { mkdirs() }
        val activeId = MeetingRecordingController.activeSessionId
        val recordingSessions = store.getRecordingSessionsByPhase("recording")
        var updatedCount = 0

        for (session in recordingSessions) {
            if (session.id == activeId) continue

            val continuousCandidates = buildContinuousCandidates(meetingsDir, session.id, session.audioFileName)
            val checkpointDirs = buildCheckpointDirs(appContext, session.id, session.checkpointDir)
            val plan = RecoveryClassifier.plan(
                sessionId = session.id,
                activeSessionId = activeId,
                phase = session.phase,
                continuousCandidates = continuousCandidates,
                checkpointDirs = checkpointDirs,
            )

            val now = System.currentTimeMillis()
            when (plan.action) {
                RecoveryAction.SKIP_ACTIVE -> Unit

                RecoveryAction.USE_CONTINUOUS_WAV -> {
                    val source = plan.continuousFile ?: continue
                    val target = File(meetingsDir, "${session.id}.wav")
                    val finalWav = try {
                        CheckpointingAudioWriter.repairWavHeaderIfNeeded(source, SAMPLE_RATE)
                        if (source.absolutePath != target.absolutePath) {
                            promoteWavFile(source, target)
                        } else {
                            source
                        }
                    } catch (t: Throwable) {
                        Log.w(TAG, "Failed to finalize recovered WAV for ${session.id}: ${t.message}")
                        source
                    }

                    store.updateRecordingSession(
                        session.copy(
                            phase = "transcriptionQueued",
                            audioFileName = finalWav.name,
                            keepsAudioRecording = true,
                            errorMessage = null,
                            updatedAt = now,
                        )
                    )
                    updatedCount++
                    Log.i(TAG, "Marked session ${session.id} queued for recovery using ${finalWav.name}")
                }

                RecoveryAction.STITCH_CHECKPOINTS -> {
                    val target = File(meetingsDir, "${session.id}.wav")
                    val stitchedBytes = try {
                        CheckpointingAudioWriter.concatWavsTo(plan.checkpointFiles, target, SAMPLE_RATE)
                    } catch (t: Throwable) {
                        Log.e(TAG, "Failed to stitch checkpoints for ${session.id}", t)
                        0L
                    }

                    if (stitchedBytes > 0L) {
                        store.updateRecordingSession(
                            session.copy(
                                phase = "transcriptionQueued",
                                audioFileName = target.name,
                                keepsAudioRecording = true,
                                errorMessage = null,
                                updatedAt = now,
                            )
                        )
                        Log.i(
                            TAG,
                            "Stitched ${plan.checkpointFiles.size} checkpoints ($stitchedBytes bytes) for ${session.id}"
                        )
                    } else {
                        store.updateRecordingSession(
                            session.copy(
                                phase = "failed",
                                errorMessage = RecoveryClassifier.INTERRUPTED_NO_AUDIO_MESSAGE,
                                updatedAt = now,
                            )
                        )
                    }
                    updatedCount++
                }

                RecoveryAction.MARK_FAILED -> {
                    store.updateRecordingSession(
                        session.copy(
                            phase = "failed",
                            errorMessage = RecoveryClassifier.INTERRUPTED_NO_AUDIO_MESSAGE,
                            updatedAt = now,
                        )
                    )
                    updatedCount++
                    Log.i(TAG, "Marked session ${session.id} failed (no recoverable audio)")
                }
            }
        }
        updatedCount
    }

    /**
     * Transcribes a recovered session off the main thread using Silero VAD (or
     * 30s fixed-chunk fallback), [SherpaRecognizerHolder], filler/custom-word
     * post-processing, and optional diarization.
     *
     * Plain raw text is stored in [Transcript.text] and speaker-labeled output
     * is stored separately in [Transcript.speakerTranscript]. On error, audio is
     * preserved and the session is marked `phase = "failed"`.
     */
    fun recoverAndTranscribe(
        context: Context,
        sessionId: String,
        onComplete: ((Boolean) -> Unit)? = null,
    ) {
        val appContext = context.applicationContext
        if (!inFlightSessionIds.add(sessionId)) {
            Log.i(TAG, "Recovery already in flight for $sessionId")
            return
        }

        scope.launch {
            var success = false
            try {
                success = runRecovery(appContext, sessionId)
            } catch (t: Throwable) {
                Log.e(TAG, "Unexpected recovery failure for $sessionId", t)
                success = false
            } finally {
                inFlightSessionIds.remove(sessionId)
                withContext(Dispatchers.Main) {
                    onComplete?.invoke(success)
                }
            }
        }
    }

    /** Deletes checkpoint directory and WAV files, marking the session cancelled. */
    suspend fun discardRecovery(context: Context, sessionId: String) = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val store = SharedStore(appContext)
        val meetingsDir = File(appContext.filesDir, "meetings")
        val existing = store.getRecordingSessionById(sessionId)

        buildCheckpointDirs(appContext, sessionId, existing?.checkpointDir).forEach { dir ->
            if (dir.exists()) dir.deleteRecursively()
        }
        buildContinuousCandidates(meetingsDir, sessionId, existing?.audioFileName).forEach { file ->
            if (file.exists()) file.delete()
        }

        if (existing != null) {
            val now = System.currentTimeMillis()
            store.updateRecordingSession(
                existing.copy(
                    phase = "cancelled",
                    audioFileName = null,
                    keepsAudioRecording = false,
                    checkpointDir = null,
                    endedAt = existing.endedAt ?: now,
                    updatedAt = now,
                )
            )
        }
    }

    private suspend fun runRecovery(appContext: Context, sessionId: String): Boolean {
        val store = SharedStore(appContext)
        val meetingsDir = File(appContext.filesDir, "meetings").apply { mkdirs() }
        val session = store.getRecordingSessionById(sessionId) ?: return false

        val startNow = System.currentTimeMillis()
        store.updateRecordingSession(
            session.copy(
                phase = "transcribing",
                errorMessage = null,
                updatedAt = startNow,
            )
        )

        val checkpointDirs = buildCheckpointDirs(appContext, sessionId, session.checkpointDir)
        val continuousCandidates = buildContinuousCandidates(meetingsDir, sessionId, session.audioFileName)
        var wavFile = continuousCandidates.firstOrNull { CheckpointingAudioWriter.hasRecoverableAudio(it) }

        if (wavFile == null) {
            val checkpoints = checkpointDirs
                .flatMap { CheckpointingAudioWriter.listCheckpointFiles(it) }
                .distinctBy { it.absolutePath }
                .sortedBy { it.name }
            if (checkpoints.isNotEmpty()) {
                val stitchedTarget = File(meetingsDir, "$sessionId.wav")
                val bytes = CheckpointingAudioWriter.concatWavsTo(checkpoints, stitchedTarget, SAMPLE_RATE)
                if (bytes > 0L) {
                    wavFile = stitchedTarget
                }
            }
        } else {
            CheckpointingAudioWriter.repairWavHeaderIfNeeded(wavFile, SAMPLE_RATE)
        }

        if (wavFile == null || !CheckpointingAudioWriter.hasRecoverableAudio(wavFile)) {
            val failNow = System.currentTimeMillis()
            store.updateRecordingSession(
                session.copy(
                    phase = "failed",
                    errorMessage = RecoveryClassifier.INTERRUPTED_NO_AUDIO_MESSAGE,
                    updatedAt = failNow,
                )
            )
            return false
        }

        val targetWav = File(meetingsDir, "$sessionId.wav")
        if (wavFile.absolutePath != targetWav.absolutePath) {
            wavFile = try {
                promoteWavFile(wavFile, targetWav)
            } catch (t: Throwable) {
                Log.w(TAG, "Could not rename recovered WAV to ${targetWav.name}: ${t.message}")
                wavFile
            }
        }

        val selectedModel = SpeechModels.all.firstOrNull { it.id == session.engineIdentifier }
            ?.takeIf { ModelManager(appContext, it).isDownloaded() }
            ?: SpeechModels.selected(appContext)
        if (!ModelManager(appContext, selectedModel).isDownloaded()) {
            val failNow = System.currentTimeMillis()
            store.updateRecordingSession(
                session.copy(
                    phase = "failed",
                    audioFileName = wavFile.name,
                    keepsAudioRecording = true,
                    errorMessage = "${selectedModel.shortName} model is not downloaded.",
                    updatedAt = failNow,
                )
            )
            return false
        }

        return try {
            val parts = transcribeWavStreaming(appContext, store, wavFile)
            val plainText = parts.joinToString("\n\n") { it.text }.trim()

            var speakerTranscript = ""
            var diarizationState = "notStarted"
            if (store.speakerLabelsEnabled && plainText.isNotBlank()) {
                val (labeled, state) = runDiarization(appContext, wavFile, parts)
                speakerTranscript = labeled
                diarizationState = state
            }

            val finishNow = System.currentTimeMillis()
            val existingTranscript = store.getTranscriptForSession(sessionId)
            val transcript = if (existingTranscript != null) {
                existingTranscript.copy(
                    text = plainText,
                    engineIdentifier = selectedModel.id,
                    speakerTranscript = speakerTranscript,
                    diarizationState = diarizationState,
                    updatedAt = finishNow,
                ).also { store.updateTranscript(it) }
            } else {
                Transcript(
                    sessionID = sessionId,
                    text = plainText,
                    engineIdentifier = selectedModel.id,
                    speakerTranscript = speakerTranscript,
                    diarizationState = diarizationState,
                    updatedAt = finishNow,
                ).also { store.insertTranscript(it) }
            }

            store.updateRecordingSession(
                session.copy(
                    phase = "completed",
                    endedAt = session.endedAt ?: finishNow,
                    audioFileName = wavFile.name,
                    keepsAudioRecording = true,
                    transcriptID = transcript.id,
                    checkpointDir = null,
                    errorMessage = null,
                    updatedAt = finishNow,
                )
            )

            // Delete checkpoints only after final WAV and Transcript are committed.
            checkpointDirs.forEach { dir ->
                if (dir.exists()) dir.deleteRecursively()
            }
            Log.i(TAG, "Recovered session $sessionId (${plainText.length} chars, diarization=$diarizationState)")
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Recovery transcription failed for $sessionId", t)
            val failNow = System.currentTimeMillis()
            store.updateRecordingSession(
                session.copy(
                    phase = "failed",
                    audioFileName = wavFile.name,
                    keepsAudioRecording = true,
                    errorMessage = "Recovery failed: ${t.message ?: t::class.simpleName}",
                    updatedAt = failNow,
                )
            )
            false
        }
    }

    private fun transcribeWavStreaming(
        appContext: Context,
        store: SharedStore,
        wavFile: File,
    ): List<SpeakerLabeler.TimedText> {
        val recognizer = SherpaRecognizerHolder.get(appContext)
        val fillerEnabled = store.isFillerWordRemovalEnabled
        val customDictEnabled = store.isCustomDictionaryEnabled
        val customWords = if (customDictEnabled) {
            runBlocking { store.getCustomWords() }
        } else {
            emptyList()
        }

        val parts = mutableListOf<SpeakerLabeler.TimedText>()

        fun decodeAndAppend(pcm: FloatArray, startSec: Float, endSec: Float) {
            if (pcm.size < SAMPLE_RATE / 2) return
            val stream = recognizer.createStream()
            val raw = try {
                stream.acceptWaveform(pcm, SAMPLE_RATE)
                recognizer.decode(stream)
                recognizer.getResult(stream).text.trim()
            } finally {
                stream.release()
            }
            if (raw.isBlank()) return
            var processed = raw
            if (fillerEnabled) processed = FillerWordFilter.apply(processed)
            if (customDictEnabled && customWords.isNotEmpty()) {
                processed = CustomWordMatcher.apply(processed, customWords)
            }
            processed = processed.trim()
            if (processed.isNotBlank()) {
                parts.add(SpeakerLabeler.TimedText(startSec, endSec, processed))
            }
        }

        var vad: Vad? = try {
            Vad(
                assetManager = appContext.assets,
                config = VadModelConfig(
                    sileroVadModelConfig = SileroVadModelConfig(
                        model = "models/silero_vad.onnx",
                        threshold = 0.5f,
                        minSilenceDuration = 0.5f,
                        minSpeechDuration = 0.5f,
                        windowSize = 512,
                        maxSpeechDuration = 30f,
                    ),
                    sampleRate = SAMPLE_RATE,
                    numThreads = 1,
                    provider = "cpu",
                ),
            )
        } catch (t: Throwable) {
            Log.w(TAG, "VAD unavailable for recovery, using ${FALLBACK_CHUNK_SECONDS}s chunks: ${t.message}")
            null
        }

        if (vad != null) {
            try {
                CheckpointingAudioWriter.streamWavChunks(
                    file = wavFile,
                    chunkFrames = VAD_STREAM_CHUNK_FRAMES,
                    sampleRate = SAMPLE_RATE,
                ) { pcm, _, _ ->
                    val currentVad = vad ?: return@streamWavChunks
                    try {
                        currentVad.acceptWaveform(pcm)
                        while (!currentVad.empty()) {
                            val segment = currentVad.front()
                            currentVad.pop()
                            val startSec = segment.start.toFloat() / SAMPLE_RATE
                            val endSec = startSec + segment.samples.size.toFloat() / SAMPLE_RATE
                            decodeAndAppend(segment.samples, startSec, endSec)
                        }
                    } catch (t: Throwable) {
                        Log.w(TAG, "VAD failed during recovery: ${t.message}")
                        throw t
                    }
                }
                vad.let { v ->
                    v.flush()
                    while (!v.empty()) {
                        val segment = v.front()
                        v.pop()
                        val startSec = segment.start.toFloat() / SAMPLE_RATE
                        val endSec = startSec + segment.samples.size.toFloat() / SAMPLE_RATE
                        decodeAndAppend(segment.samples, startSec, endSec)
                    }
                }
                return parts
            } catch (t: Throwable) {
                Log.w(TAG, "Falling back to fixed ${FALLBACK_CHUNK_SECONDS}s recovery chunks: ${t.message}")
                parts.clear()
            } finally {
                try {
                    vad.release()
                } catch (_: Throwable) {
                }
                vad = null
            }
        }

        CheckpointingAudioWriter.streamWavChunks(
            file = wavFile,
            chunkFrames = SAMPLE_RATE * FALLBACK_CHUNK_SECONDS,
            sampleRate = SAMPLE_RATE,
        ) { pcm, startSec, endSec ->
            decodeAndAppend(pcm, startSec, endSec)
        }
        return parts
    }

    private fun runDiarization(
        appContext: Context,
        wavFile: File,
        chunks: List<SpeakerLabeler.TimedText>,
    ): Pair<String, String> {
        return try {
            val pcm = CheckpointingAudioWriter.readWavToFloatArray(wavFile)
            if (pcm.size < SAMPLE_RATE) {
                return "" to "notStarted"
            }
            val segments = SpeakerDiarizer(appContext).diarize(pcm)
            if (segments.isEmpty()) {
                return "" to "failed"
            }
            val labeled = SpeakerLabeler.render(chunks, segments)
            if (labeled.isBlank()) "" to "failed" else labeled to "completed"
        } catch (t: Throwable) {
            Log.w(TAG, "Recovery diarization failed: ${t.message}")
            "" to "failed"
        }
    }

    private fun buildContinuousCandidates(
        meetingsDir: File,
        sessionId: String,
        audioFileName: String?,
    ): List<File> = buildList {
        if (!audioFileName.isNullOrBlank()) {
            add(File(meetingsDir, audioFileName))
        }
        add(File(meetingsDir, "$sessionId.wav"))
        add(File(meetingsDir, ".tmp-$sessionId.wav"))
    }.distinctBy { it.absolutePath }

    private fun buildCheckpointDirs(
        context: Context,
        sessionId: String,
        storedCheckpointDir: String?,
    ): List<File> = buildList {
        if (!storedCheckpointDir.isNullOrBlank()) {
            add(File(storedCheckpointDir))
        }
        add(File(context.filesDir, "checkpoints/$sessionId"))
    }.distinctBy { it.absolutePath }

    private fun promoteWavFile(source: File, target: File): File {
        if (source.absolutePath == target.absolutePath) return source
        if (target.exists() && target.length() <= CheckpointingAudioWriter.WAV_HEADER_SIZE) {
            target.delete()
        }
        if (target.exists()) return target
        if (source.renameTo(target)) return target
        source.copyTo(target, overwrite = true)
        source.delete()
        return target
    }
}
