package com.phequals7.muesli.meetings

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.phequals7.muesli.data.SharedStore
import com.phequals7.muesli.data.entity.RecordingSession
import com.phequals7.muesli.data.entity.Transcript
import com.phequals7.muesli.engine.SherpaRecognizerHolder
import com.phequals7.muesli.model.ModelManager
import com.phequals7.muesli.model.SpeechModels
import com.phequals7.muesli.summaries.MeetingSummaryClient
import com.phequals7.muesli.utils.CustomWordMatcher
import com.phequals7.muesli.utils.FillerWordFilter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import kotlin.math.min

/**
 * Detached reprocessing pipeline for meetings (Android counterpart of
 * muesli-ios `DictationCoordinator+Reprocess.swift`):
 * - AI re-summarization preserving raw transcript & manual notes
 * - Bounded-memory streaming re-transcription from retained WAV via Silero VAD
 *   (falling back to fixed 30 s chunks) + optional speaker diarization
 * - Audio-only deletion preserving transcript, summary, and manual notes
 *
 * Jobs run on an application-scoped supervisor scope so navigating away from
 * the detail screen never cancels an in-flight summary or transcription.
 */
object MeetingReprocessor {
    private const val TAG = "MeetingReprocessor"
    private const val TARGET_SAMPLE_RATE = 16_000
    private const val CHUNK_SECONDS = 30
    private const val STREAM_FRAME_SAMPLES = 1_600 // 100 ms at 16 kHz
    private const val READ_BUFFER_BYTES = 16 * 1024
    // Cap whole-array diarization at 30 minutes (~115 MB float) to prevent OOM on low-heap devices.
    private const val MAX_DIARIZATION_SECONDS = 30 * 60

    private val DEFAULT_DATE_TITLE_REGEX = Regex(
        """^meeting\s+[a-z]{3,4}\.?\s+\d{1,2},?\s+\d{1,2}:\d{2}(?:\s*[ap]m)?$""",
        RegexOption.IGNORE_CASE,
    )
    private val DEFAULT_ISO_TITLE_REGEX = Regex(
        """^meeting\s+\d{4}-\d{2}-\d{2}\b.*$""",
        RegexOption.IGNORE_CASE,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _resummarizingIds = MutableStateFlow<Set<String>>(emptySet())
    val resummarizingIds: StateFlow<Set<String>> = _resummarizingIds.asStateFlow()

    private val _retranscribingIds = MutableStateFlow<Set<String>>(emptySet())
    val retranscribingIds: StateFlow<Set<String>> = _retranscribingIds.asStateFlow()

    private val _errorsBySessionId = MutableStateFlow<Map<String, String>>(emptyMap())
    val errorsBySessionId: StateFlow<Map<String, String>> = _errorsBySessionId.asStateFlow()

    fun clearError(sessionId: String) {
        _errorsBySessionId.update { it - sessionId }
    }

    fun audioFileFor(context: Context, session: RecordingSession): File? {
        val name = session.audioFileName?.takeIf { it.isNotBlank() } ?: return null
        return File(context.applicationContext.filesDir, "meetings/$name")
    }

    fun hasRetainedAudioOnDisk(context: Context, session: RecordingSession): Boolean {
        if (session.startedAsNotepad) return false
        val file = audioFileFor(context, session) ?: return false
        return file.exists() && file.length() > 44L
    }

    fun isDefaultMeetingTitle(title: String?): Boolean {
        val trimmed = title?.trim().orEmpty()
        if (trimmed.isEmpty()) return true
        val normalized = trimmed.lowercase()
        return normalized == "meeting" ||
            normalized == "untitled meeting" ||
            normalized == "new meeting" ||
            DEFAULT_DATE_TITLE_REGEX.matches(trimmed) ||
            DEFAULT_ISO_TITLE_REGEX.matches(trimmed)
    }

    fun hasValidMeetingSummary(transcript: Transcript?): Boolean {
        val text = transcript?.summaryText?.trim().orEmpty()
        if (text.isEmpty()) return false
        if (transcript?.summaryState == "failed" && text.startsWith("## Summary failed")) {
            return false
        }
        return true
    }

    fun hasValidLegacySummary(session: RecordingSession, transcript: Transcript?): Boolean {
        if (hasValidMeetingSummary(transcript)) return true
        val legacy = session.summaryText.trim()
        if (legacy.isEmpty()) return false
        if (session.summaryState == "failed" && legacy.startsWith("## Summary failed")) {
            return false
        }
        return true
    }

    fun preferredSummarySource(transcript: Transcript): String {
        val speaker = transcript.speakerTranscript.trim()
        return if (speaker.isNotEmpty()) speaker else transcript.text.trim()
    }

    // ── Re-summarize / Generate Summary ─────────────────────────────────

    /**
     * Generates (or regenerates) AI meeting notes from the session transcript.
     * Prefers `speakerTranscript` when available and falls back to plain `text`.
     * Writes `summaryState = "generating"` to both [Transcript] and
     * [RecordingSession] before running the provider request.
     */
    fun resummarize(
        context: Context,
        sessionId: String,
        store: SharedStore,
        templateOverride: MeetingTemplate? = null,
    ): Job {
        val appContext = context.applicationContext
        if (sessionId in _resummarizingIds.value || sessionId in _retranscribingIds.value) {
            return Job().apply { complete() }
        }
        _resummarizingIds.update { it + sessionId }
        clearError(sessionId)

        return scope.launch {
            try {
                val session = store.getRecordingSessionById(sessionId) ?: return@launch
                if (session.kind != "meeting") return@launch

                val existingTranscript = store.getTranscriptForSession(sessionId) ?: return@launch
                val summarySource = preferredSummarySource(existingTranscript)
                if (summarySource.isEmpty()) return@launch

                // Snapshot provider config and prompt inputs up front.
                val client = MeetingSummaryClient(appContext)
                if (!client.isConfigured()) {
                    val backendLabel = if (store.summaryBackend == "openrouter") "OpenRouter" else "ChatGPT"
                    val msg = "$backendLabel is not configured. Configure it in Settings → AI Summaries."
                    recordSummaryFailure(store, sessionId, summarySource, msg)
                    _errorsBySessionId.update { it + (sessionId to msg) }
                    return@launch
                }

                val template = templateOverride ?: MeetingTemplate.fromId(session.templateId)
                val promptTitle = if (isDefaultMeetingTitle(session.title)) "Meeting" else session.title
                val manualNotes = session.manualNotes.ifBlank { null }
                val startNow = System.currentTimeMillis()

                store.updateTranscript(
                    existingTranscript.copy(
                        summaryState = "generating",
                        summaryErrorMessage = null,
                        updatedAt = startNow,
                    )
                )
                store.updateRecordingSession(
                    session.copy(
                        summaryState = "generating",
                        updatedAt = startNow,
                    )
                )

                try {
                    val result = client.summarize(
                        transcript = summarySource,
                        meetingTitle = promptTitle,
                        template = template,
                        manualNotesToRetain = manualNotes,
                    )

                    val latestTranscript = store.getTranscriptForSession(sessionId) ?: return@launch
                    val latestSession = store.getRecordingSessionById(sessionId) ?: return@launch
                    val doneAt = System.currentTimeMillis()

                    // Guard against overwriting if the transcript changed mid-flight.
                    if (preferredSummarySource(latestTranscript) != summarySource) {
                        return@launch
                    }

                    val updatedTranscript = latestTranscript.copy(
                        summaryText = result.notes,
                        summaryState = "completed",
                        summaryErrorMessage = null,
                        updatedAt = doneAt,
                    )
                    store.updateTranscript(updatedTranscript)

                    val candidateTitle = result.title.trim()
                    val resolvedTitle = if (isDefaultMeetingTitle(latestSession.title) && candidateTitle.isNotEmpty()) {
                        candidateTitle
                    } else {
                        latestSession.title
                    }

                    store.updateRecordingSession(
                        latestSession.copy(
                            title = resolvedTitle,
                            transcriptID = updatedTranscript.id,
                            summaryText = result.notes,
                            summaryState = "completed",
                            updatedAt = doneAt,
                        )
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Log.e(TAG, "Re-summarize failed for $sessionId", t)
                    val msg = t.message?.takeIf { it.isNotBlank() } ?: "Summary generation failed."
                    recordSummaryFailure(store, sessionId, summarySource, msg)
                    _errorsBySessionId.update { it + (sessionId to msg) }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.e(TAG, "Unexpected resummarize error for $sessionId", t)
                val msg = t.message?.takeIf { it.isNotBlank() } ?: "Summary generation failed."
                _errorsBySessionId.update { it + (sessionId to msg) }
            } finally {
                _resummarizingIds.update { it - sessionId }
            }
        }
    }

    private suspend fun recordSummaryFailure(
        store: SharedStore,
        sessionId: String,
        expectedSource: String,
        errorMessage: String,
    ) {
        val now = System.currentTimeMillis()
        val latestTranscript = store.getTranscriptForSession(sessionId)
        if (latestTranscript != null && preferredSummarySource(latestTranscript) == expectedSource) {
            val preservedSummary = if (hasValidMeetingSummary(latestTranscript)) {
                latestTranscript.summaryText
            } else {
                ""
            }
            store.updateTranscript(
                latestTranscript.copy(
                    summaryText = preservedSummary,
                    summaryState = "failed",
                    summaryErrorMessage = errorMessage,
                    updatedAt = now,
                )
            )
        }
        val latestSession = store.getRecordingSessionById(sessionId)
        if (latestSession != null) {
            val preservedSessionSummary = if (hasValidLegacySummary(latestSession, latestTranscript)) {
                latestTranscript?.summaryText?.takeIf { it.isNotBlank() } ?: latestSession.summaryText
            } else {
                ""
            }
            store.updateRecordingSession(
                latestSession.copy(
                    summaryText = preservedSessionSummary,
                    summaryState = "failed",
                    updatedAt = now,
                )
            )
        }
    }

    // ── Retained-Audio Retranscription ──────────────────────────────────

    /**
     * Streams the retained meeting WAV file through Silero VAD (falling back
     * to fixed 30 s chunks) and the selected Sherpa recognizer in bounded
     * memory. Saves plain raw text to `Transcript.text`, optionally runs
     * speaker diarization into `Transcript.speakerTranscript`, and preserves
     * `manualNotes` and retained audio.
     */
    fun retranscribe(
        context: Context,
        sessionId: String,
        store: SharedStore,
    ): Job {
        val appContext = context.applicationContext
        if (sessionId in _retranscribingIds.value || sessionId in _resummarizingIds.value) {
            return Job().apply { complete() }
        }
        if (MeetingRecordingController.isActive) {
            _errorsBySessionId.update {
                it + (sessionId to "Stop the active recording before re-transcribing.")
            }
            return Job().apply { complete() }
        }

        _retranscribingIds.update { it + sessionId }
        clearError(sessionId)

        return scope.launch {
            try {
                val initialSession = store.getRecordingSessionById(sessionId) ?: return@launch
                if (initialSession.kind != "meeting") return@launch

                val wavFile = audioFileFor(appContext, initialSession)
                if (wavFile == null || !wavFile.exists() || wavFile.length() <= 44L) {
                    _errorsBySessionId.update {
                        it + (sessionId to "The saved audio file is no longer available on this device.")
                    }
                    return@launch
                }

                val selectedModel = SpeechModels.selected(appContext)
                if (!ModelManager(appContext, selectedModel).isDownloaded()) {
                    _errorsBySessionId.update {
                        it + (sessionId to "${selectedModel.shortName} model is not downloaded. Download it from Settings first.")
                    }
                    return@launch
                }

                val wavInfo = parseWavHeader(wavFile)
                    ?: throw IllegalStateException("Unsupported or corrupted WAV file.")

                val applyFillers = store.isFillerWordRemovalEnabled
                val customWords = if (store.isCustomDictionaryEnabled) {
                    store.getCustomWords()
                } else {
                    emptyList()
                }

                val recognizer = SherpaRecognizerHolder.get(appContext)
                val timedChunks = streamTranscribeWav(
                    appContext = appContext,
                    wavFile = wavFile,
                    wavInfo = wavInfo,
                    decodeSegment = { pcm ->
                        val stream = recognizer.createStream()
                        val raw = try {
                            stream.acceptWaveform(pcm, TARGET_SAMPLE_RATE)
                            recognizer.decode(stream)
                            recognizer.getResult(stream).text.trim()
                        } finally {
                            stream.release()
                        }
                        postProcess(raw, applyFillers, customWords)
                    },
                )

                val plainText = timedChunks.joinToString("\n\n") { it.text }.trim()
                if (plainText.isBlank()) {
                    _errorsBySessionId.update {
                        it + (sessionId to "No speech was detected in the saved recording. The existing transcript was kept.")
                    }
                    return@launch
                }

                var speakerTranscript = ""
                var diarizationState = "notStarted"
                if (store.speakerLabelsEnabled) {
                    val totalDurationSec = wavInfo.totalFrames.toDouble() / wavInfo.sampleRate.toDouble()
                    if (totalDurationSec > MAX_DIARIZATION_SECONDS) {
                        Log.w(TAG, "Skipping diarization for ${totalDurationSec.toInt()}s file (exceeds memory cap)")
                        diarizationState = "failed"
                    } else {
                        try {
                            val pcm = readWavSamplesStreaming(wavFile, wavInfo)
                            if (pcm.size >= TARGET_SAMPLE_RATE) {
                                val segments = SpeakerDiarizer(appContext).diarize(pcm)
                                val rendered = if (segments.isNotEmpty()) {
                                    SpeakerLabeler.render(timedChunks, segments)
                                } else {
                                    ""
                                }
                                if (rendered.isNotBlank()) {
                                    speakerTranscript = rendered
                                    diarizationState = "completed"
                                } else {
                                    diarizationState = "failed"
                                }
                            } else {
                                diarizationState = "failed"
                            }
                        } catch (t: Throwable) {
                            Log.w(TAG, "Diarization failed during re-transcribe: ${t.message}")
                            diarizationState = "failed"
                        }
                    }
                }

                // Reload after all slow work so concurrent user edits to title and
                // manualNotes are strictly preserved.
                val freshSession = store.getRecordingSessionById(sessionId) ?: return@launch
                val existingTranscript = store.getTranscriptForSession(sessionId)
                val now = System.currentTimeMillis()

                val updatedTranscript = if (existingTranscript != null) {
                    existingTranscript.copy(
                        text = plainText,
                        engineIdentifier = selectedModel.id,
                        speakerTranscript = speakerTranscript,
                        diarizationState = diarizationState,
                        updatedAt = now,
                    )
                } else {
                    Transcript(
                        sessionID = sessionId,
                        text = plainText,
                        createdAt = freshSession.createdAt,
                        engineIdentifier = selectedModel.id,
                        speakerTranscript = speakerTranscript,
                        diarizationState = diarizationState,
                        updatedAt = now,
                    )
                }

                if (existingTranscript != null) {
                    store.updateTranscript(updatedTranscript)
                } else {
                    store.insertTranscript(updatedTranscript)
                }

                store.updateRecordingSession(
                    freshSession.copy(
                        phase = "completed",
                        transcriptID = updatedTranscript.id,
                        engineIdentifier = selectedModel.id,
                        errorMessage = null,
                        keepsAudioRecording = true,
                        audioFileName = initialSession.audioFileName,
                        updatedAt = now,
                    )
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.e(TAG, "Retranscribe failed for $sessionId", t)
                val msg = t.message?.takeIf { it.isNotBlank() } ?: "Could not re-transcribe audio."
                _errorsBySessionId.update { it + (sessionId to msg) }
            } finally {
                _retranscribingIds.update { it - sessionId }
            }
        }
    }

    // ── Delete Audio Only ───────────────────────────────────────────────

    /**
     * Deletes the retained WAV file from disk and clears audio metadata on the
     * session while preserving the transcript, summary, and manual notes.
     */
    suspend fun deleteAudioOnly(
        context: Context,
        session: RecordingSession,
        store: SharedStore,
    ): Boolean = withContext(Dispatchers.IO) {
        val file = audioFileFor(context, session)
        val deletedOrMissing = file == null || !file.exists() || file.delete()
        if (!deletedOrMissing) {
            Log.w(TAG, "Failed to delete retained audio file: ${file.absolutePath}")
            return@withContext false
        }
        val latest = store.getRecordingSessionById(session.id) ?: session
        store.updateRecordingSession(
            latest.copy(
                audioFileName = null,
                keepsAudioRecording = false,
                updatedAt = System.currentTimeMillis(),
            )
        )
        true
    }

    // ── Streaming WAV helpers ───────────────────────────────────────────

    private data class WavInfo(
        val sampleRate: Int,
        val numChannels: Int,
        val bitsPerSample: Int,
        val dataOffset: Long,
        val dataSize: Long,
    ) {
        val bytesPerSample: Int get() = bitsPerSample / 8
        val bytesPerFrame: Int get() = numChannels * bytesPerSample
        val totalFrames: Long get() = if (bytesPerFrame > 0) dataSize / bytesPerFrame else 0L
    }

    private fun parseWavHeader(file: File): WavInfo? {
        if (!file.exists() || file.length() < 44L) return null
        return RandomAccessFile(file, "r").use { raf ->
            val header = ByteArray(12)
            raf.readFully(header)
            if (ascii(header, 0, 4) != "RIFF" || ascii(header, 8, 4) != "WAVE") return@use null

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
                val chunkSize = readUInt32LE(chunkHeader, 4)
                val chunkDataStart = raf.filePointer

                when (chunkId) {
                    "fmt " -> {
                        if (chunkSize < 16L || chunkDataStart + 16L > fileLength) return@use null
                        val fmt = ByteArray(16)
                        raf.readFully(fmt)
                        audioFormat = readUInt16LE(fmt, 0)
                        numChannels = readUInt16LE(fmt, 2)
                        sampleRate = readUInt32LE(fmt, 4).toInt()
                        bitsPerSample = readUInt16LE(fmt, 14)
                    }
                    "data" -> {
                        dataOffset = chunkDataStart
                        dataSize = min(chunkSize, fileLength - chunkDataStart)
                        break
                    }
                }

                val nextPos = chunkDataStart + chunkSize + (chunkSize and 1L)
                if (nextPos <= chunkDataStart || nextPos > fileLength) break
                raf.seek(nextPos)
            }

            if (audioFormat != 1 || numChannels <= 0 || sampleRate <= 0 || bitsPerSample != 16 ||
                dataOffset < 0L || dataSize <= 0L
            ) {
                null
            } else {
                WavInfo(
                    sampleRate = sampleRate,
                    numChannels = numChannels,
                    bitsPerSample = bitsPerSample,
                    dataOffset = dataOffset,
                    dataSize = dataSize,
                )
            }
        }
    }

    private fun streamTranscribeWav(
        appContext: Context,
        wavFile: File,
        wavInfo: WavInfo,
        decodeSegment: (FloatArray) -> String,
    ): List<SpeakerLabeler.TimedText> {
        val parts = mutableListOf<SpeakerLabeler.TimedText>()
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
                        maxSpeechDuration = CHUNK_SECONDS.toFloat(),
                    ),
                    sampleRate = TARGET_SAMPLE_RATE,
                    numThreads = 1,
                    provider = "cpu",
                ),
            )
        } catch (t: Throwable) {
            Log.w(TAG, "VAD unavailable for re-transcribe, using fixed ${CHUNK_SECONDS}s chunks: ${t.message}")
            null
        }

        val fallbackParts = mutableListOf<FloatArray>()
        var fallbackSize = 0
        var fallbackStartSec = 0f
        var samplesProcessed = 0L

        fun drainVad(v: Vad) {
            while (!v.empty()) {
                val segment = v.front()
                v.pop()
                if (segment.samples.size < TARGET_SAMPLE_RATE / 2) continue
                val startSec = segment.start.toFloat() / TARGET_SAMPLE_RATE
                val endSec = startSec + segment.samples.size.toFloat() / TARGET_SAMPLE_RATE
                val text = decodeSegment(segment.samples)
                if (text.isNotBlank()) {
                    parts.add(SpeakerLabeler.TimedText(startSec, endSec, text))
                }
            }
        }

        fun flushFallback() {
            if (fallbackSize < TARGET_SAMPLE_RATE / 2) {
                fallbackParts.clear()
                fallbackSize = 0
                return
            }
            val merged = FloatArray(fallbackSize)
            var offset = 0
            for (p in fallbackParts) {
                System.arraycopy(p, 0, merged, offset, p.size)
                offset += p.size
            }
            fallbackParts.clear()
            val endSec = fallbackStartSec + fallbackSize.toFloat() / TARGET_SAMPLE_RATE
            fallbackSize = 0
            val text = decodeSegment(merged)
            if (text.isNotBlank()) {
                parts.add(SpeakerLabeler.TimedText(fallbackStartSec, endSec, text))
            }
        }

        try {
            streamWavChunks16kMono(wavFile, wavInfo, STREAM_FRAME_SAMPLES) { frame ->
                val frameStartSec = samplesProcessed.toFloat() / TARGET_SAMPLE_RATE
                samplesProcessed += frame.size

                val v = vad
                if (v != null) {
                    try {
                        v.acceptWaveform(frame)
                        drainVad(v)
                    } catch (t: Throwable) {
                        Log.w(TAG, "VAD failed during re-transcribe, falling back to fixed chunks: ${t.message}")
                        try { v.release() } catch (_: Throwable) {}
                        vad = null
                        fallbackStartSec = frameStartSec
                        fallbackParts.add(frame)
                        fallbackSize += frame.size
                    }
                } else {
                    if (fallbackSize == 0) fallbackStartSec = frameStartSec
                    fallbackParts.add(frame)
                    fallbackSize += frame.size
                    if (fallbackSize >= TARGET_SAMPLE_RATE * CHUNK_SECONDS) {
                        flushFallback()
                    }
                }
            }

            vad?.let { v ->
                try {
                    v.flush()
                    drainVad(v)
                } catch (t: Throwable) {
                    Log.w(TAG, "VAD flush failed during re-transcribe: ${t.message}")
                }
            }
            if (fallbackSize > 0) {
                flushFallback()
            }
        } finally {
            try { vad?.release() } catch (_: Throwable) {}
        }

        return parts
    }

    /**
     * Reads a 16-bit PCM WAV file sequentially using a small fixed-size byte
     * buffer (bounded memory), downmixing multi-channel audio to mono and
     * linearly resampling to 16 kHz if needed.
     */
    private fun streamWavChunks16kMono(
        wavFile: File,
        wavInfo: WavInfo,
        chunkSamples: Int,
        onChunk: (FloatArray) -> Unit,
    ) {
        val bytesPerFrame = wavInfo.bytesPerFrame
        val framesPerRead = (READ_BUFFER_BYTES / bytesPerFrame).coerceAtLeast(1)
        val byteBuf = ByteArray(framesPerRead * bytesPerFrame)
        val outChunk = FloatArray(chunkSamples)
        var outLen = 0
        var remainingBytes = wavInfo.dataSize

        // Simple linear resampler state when source sample rate != 16 kHz.
        val needsResample = wavInfo.sampleRate != TARGET_SAMPLE_RATE
        val step = wavInfo.sampleRate.toDouble() / TARGET_SAMPLE_RATE.toDouble()
        var resamplePos = 0.0
        var prevSample = 0f
        var hasPrev = false

        fun emitSample(sample: Float) {
            outChunk[outLen++] = sample
            if (outLen == chunkSamples) {
                onChunk(outChunk.copyOf())
                outLen = 0
            }
        }

        BufferedInputStream(FileInputStream(wavFile), READ_BUFFER_BYTES).use { input ->
            skipFully(input, wavInfo.dataOffset)
            while (remainingBytes >= bytesPerFrame) {
                val maxBytesToRead = min(byteBuf.size.toLong(), remainingBytes).toInt()
                val alignedBytes = (maxBytesToRead / bytesPerFrame) * bytesPerFrame
                if (alignedBytes <= 0) break

                val read = readUpTo(input, byteBuf, alignedBytes)
                if (read <= 0) break
                val usableBytes = (read / bytesPerFrame) * bytesPerFrame
                if (usableBytes <= 0) break
                remainingBytes -= usableBytes

                val framesRead = usableBytes / bytesPerFrame
                for (f in 0 until framesRead) {
                    val frameBase = f * bytesPerFrame
                    val mono: Float = if (wavInfo.numChannels == 1) {
                        val lo = byteBuf[frameBase].toInt() and 0xFF
                        val hi = byteBuf[frameBase + 1].toInt()
                        ((hi shl 8) or lo).toShort() / 32768f
                    } else {
                        var sum = 0f
                        for (ch in 0 until wavInfo.numChannels) {
                            val off = frameBase + ch * 2
                            val lo = byteBuf[off].toInt() and 0xFF
                            val hi = byteBuf[off + 1].toInt()
                            sum += ((hi shl 8) or lo).toShort() / 32768f
                        }
                        sum / wavInfo.numChannels
                    }

                    if (!needsResample) {
                        emitSample(mono)
                    } else if (!hasPrev) {
                        prevSample = mono
                        hasPrev = true
                        emitSample(mono)
                    } else {
                        resamplePos += 1.0
                        while (resamplePos >= step) {
                            resamplePos -= step
                            val frac = (1.0 - resamplePos).coerceIn(0.0, 1.0).toFloat()
                            emitSample(prevSample + (mono - prevSample) * frac)
                        }
                        prevSample = mono
                    }
                }
            }
        }

        if (outLen > 0) {
            onChunk(outChunk.copyOf(outLen))
        }
    }

    /**
     * Reads WAV samples into a single FloatArray for diarization by streaming
     * through a small fixed-size byte buffer (never calling `file.readBytes()`).
     */
    private fun readWavSamplesStreaming(wavFile: File, wavInfo: WavInfo): FloatArray {
        val estimatedOutSamples = if (wavInfo.sampleRate == TARGET_SAMPLE_RATE) {
            wavInfo.totalFrames.toInt()
        } else {
            ((wavInfo.totalFrames.toDouble() * TARGET_SAMPLE_RATE.toDouble()) / wavInfo.sampleRate.toDouble())
                .toInt()
                .coerceAtLeast(0)
        }
        val chunks = mutableListOf<FloatArray>()
        var total = 0
        streamWavChunks16kMono(wavFile, wavInfo, STREAM_FRAME_SAMPLES * 10) { chunk ->
            chunks.add(chunk)
            total += chunk.size
        }
        val out = FloatArray(maxOf(total, 0).coerceAtMost(maxOf(estimatedOutSamples + TARGET_SAMPLE_RATE, total)))
        var offset = 0
        for (chunk in chunks) {
            val copyLen = min(chunk.size, out.size - offset)
            if (copyLen <= 0) break
            System.arraycopy(chunk, 0, out, offset, copyLen)
            offset += copyLen
        }
        return if (offset == out.size) out else out.copyOf(offset)
    }

    private fun postProcess(
        text: String,
        applyFillers: Boolean,
        customWords: List<com.phequals7.muesli.data.entity.CustomWord>,
    ): String {
        if (text.isBlank()) return text
        var processed = text
        if (applyFillers) {
            processed = FillerWordFilter.apply(processed)
        }
        if (customWords.isNotEmpty()) {
            processed = CustomWordMatcher.apply(processed, customWords)
        }
        return processed.trim()
    }

    private fun skipFully(input: BufferedInputStream, bytes: Long) {
        var remaining = bytes
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                if (input.read() == -1) break
                remaining -= 1L
            }
        }
    }

    private fun readUpTo(input: BufferedInputStream, buffer: ByteArray, length: Int): Int {
        var total = 0
        while (total < length) {
            val n = input.read(buffer, total, length - total)
            if (n <= 0) break
            total += n
        }
        return total
    }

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
