package com.phequals7.muesli.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import com.phequals7.muesli.data.SharedStore
import com.phequals7.muesli.data.entity.DictationResult
import com.phequals7.muesli.data.entity.RecordingSession
import com.phequals7.muesli.data.entity.Transcript
import com.phequals7.muesli.engine.SherpaRecognizerHolder
import com.phequals7.muesli.model.ModelManager
import com.phequals7.muesli.model.SpeechModel
import com.phequals7.muesli.model.SpeechModels
import com.phequals7.muesli.utils.CustomWordMatcher
import com.phequals7.muesli.utils.FillerWordFilter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlin.math.min

/** Destination library for an imported audio file. */
enum class AudioImportDestination(
    val label: String,
    val folderName: String,
    val sessionKind: String,
) {
    VOICE_NOTE("Voice Note", "voicenotes", "quickDictation"),
    MEETING("Meeting", "meetings", "meeting"),
}

/**
 * Bounded-memory audio importer (Android counterpart of iOS `AudioFileImporter.swift`):
 *
 * 1. Stream-decodes WAV / MP3 / M4A / MP4 audio / OGG / AAC / FLAC from a [Uri] via
 *    [MediaExtractor] + [MediaCodec], downmixes multi-channel PCM to mono, linearly resamples
 *    to 16 kHz, and writes 16-bit PCM WAV with a patched RIFF header.
 * 2. Streams the resulting 16 kHz mono WAV through [SherpaRecognizerHolder] in bounded chunks
 *    (25s), applies filler/custom-word filters, and persists [RecordingSession], [Transcript],
 *    and (for Voice Note imports) [DictationResult].
 */
object AudioFileImporter {
    const val TARGET_SAMPLE_RATE = 16_000
    private const val CHUNK_SECONDS = 25
    private const val CHUNK_SAMPLES = TARGET_SAMPLE_RATE * CHUNK_SECONDS
    private const val MIN_DECODE_SAMPLES = TARGET_SAMPLE_RATE / 10 // 100ms
    private const val CODEC_TIMEOUT_US = 10_000L
    private const val WAV_HEADER_SIZE = 44
    private const val WRITE_BUFFER_BYTES = 64 * 1024

    data class ConvertedAudio(
        val file: File,
        val durationMs: Long,
        val sampleCount: Long,
    )

    data class ImportResult(
        val sessionId: String,
        val transcriptId: String?,
        val dictationResultId: String?,
        val destination: AudioImportDestination,
        val title: String,
        val text: String,
        val durationMs: Long,
        val audioFile: File,
        val phase: String,
        val errorMessage: String? = null,
    )

    class ImportException(
        message: String,
        val details: String? = null,
        cause: Throwable? = null,
    ) : Exception(message, cause)

    private data class WavDataLayout(
        val sampleRate: Int,
        val channels: Int,
        val bitsPerSample: Int,
        val dataOffset: Long,
        val dataSize: Long,
    )

    /** Resolves a user-visible filename for a content/file URI. */
    fun resolveDisplayName(context: Context, uri: Uri): String {
        val queried = runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
            }
        }.getOrNull()

        return queried?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "Imported Audio"
    }

    /** Strips the file extension for use as the session title. */
    fun displayTitle(fileName: String): String {
        val trimmed = fileName.trim()
        val dot = trimmed.lastIndexOf('.')
        val stem = if (dot > 0) trimmed.substring(0, dot).trim() else trimmed
        return stem.ifBlank { "Imported Audio" }
    }

    /** Builds the destination WAV path under `filesDir/voicenotes` or `filesDir/meetings`. */
    fun destinationFile(
        context: Context,
        destination: AudioImportDestination,
        sessionId: String,
    ): File {
        val dir = File(context.applicationContext.filesDir, destination.folderName)
        dir.mkdirs()
        return File(dir, "$sessionId.wav")
    }

    /**
     * End-to-end import: converts [sourceUri] to a 16 kHz mono WAV and transcribes it into Room.
     *
     * Cancellation cleans up partial/in-progress audio files. A non-cancellation transcription
     * failure retains the converted WAV on disk and marks the session `phase = "failed"` so the
     * user can retry without re-converting.
     */
    suspend fun importAudioFile(
        context: Context,
        sourceUri: Uri,
        destination: AudioImportDestination,
        titleOverride: String? = null,
        selectedModel: SpeechModel = SpeechModels.selected(context),
        onStage: (stage: String, progress: Float?) -> Unit = { _, _ -> },
    ): ImportResult {
        val appContext = context.applicationContext
        val sessionId = UUID.randomUUID().toString()
        val title = titleOverride?.takeIf { it.isNotBlank() }
            ?: displayTitle(resolveDisplayName(appContext, sourceUri))
        val wavFile = destinationFile(appContext, destination, sessionId)

        onStage("Converting audio…", null)
        val converted = convertToWav(
            context = appContext,
            sourceUri = sourceUri,
            destinationFile = wavFile,
            onProgress = { fraction -> onStage("Converting audio…", fraction) },
        )

        onStage("Transcribing…", 0f)
        return transcribeWav(
            context = appContext,
            wavFile = converted.file,
            destination = destination,
            title = title,
            sessionId = sessionId,
            durationMs = converted.durationMs,
            selectedModel = selectedModel,
            cleanupAudioOnCancel = true,
            onProgress = { fraction -> onStage("Transcribing…", fraction) },
        )
    }

    /**
     * Stream-decodes [sourceUri] to a 16 kHz mono 16-bit PCM WAV at [destinationFile].
     * Memory usage stays bounded regardless of recording length. Deletes [destinationFile]
     * if decoding fails or the coroutine is cancelled.
     */
    suspend fun convertToWav(
        context: Context,
        sourceUri: Uri,
        destinationFile: File,
        onProgress: (Float?) -> Unit = {},
    ): ConvertedAudio = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        destinationFile.parentFile?.mkdirs()

        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var outputStream: BufferedOutputStream? = null
        var completed = false
        var totalSamples = 0L

        try {
            try {
                extractor.setDataSource(context.applicationContext, sourceUri, null)
            } catch (t: Throwable) {
                throw ImportException(
                    message = "Could not open the selected audio file.",
                    details = t.stackTraceToString(),
                    cause = t,
                )
            }

            val audioTrackIndex = findAudioTrackIndex(extractor)
            if (audioTrackIndex < 0) {
                throw ImportException("This file does not contain readable audio.")
            }

            extractor.selectTrack(audioTrackIndex)
            val trackFormat = extractor.getTrackFormat(audioTrackIndex)
            val mime = trackFormat.getString(MediaFormat.KEY_MIME)
                ?: throw ImportException("This file does not contain readable audio.")
            val durationUs = if (trackFormat.containsKey(MediaFormat.KEY_DURATION)) {
                trackFormat.getLong(MediaFormat.KEY_DURATION)
            } else {
                0L
            }

            outputStream = BufferedOutputStream(FileOutputStream(destinationFile), WRITE_BUFFER_BYTES)
            // Reserve 44-byte RIFF/WAVE header; patched after all samples are written.
            outputStream.write(ByteArray(WAV_HEADER_SIZE))

            val initialSampleRate = trackFormat.getIntOrDefault(MediaFormat.KEY_SAMPLE_RATE, TARGET_SAMPLE_RATE)
            val initialChannels = trackFormat.getIntOrDefault(MediaFormat.KEY_CHANNEL_COUNT, 1)
            val initialPcmEncoding = trackFormat.getPcmEncodingOrDefault()

            val createdCodec = try {
                MediaCodec.createDecoderByType(mime).also {
                    it.configure(trackFormat, null, null, 0)
                    it.start()
                }
            } catch (t: Throwable) {
                if (mime.equals(MediaFormat.MIMETYPE_AUDIO_RAW, ignoreCase = true)) {
                    null
                } else {
                    throw ImportException(
                        message = "Could not decode this audio format ($mime).",
                        details = t.stackTraceToString(),
                        cause = t,
                    )
                }
            }

            if (createdCodec == null) {
                // Direct streaming path for raw PCM when a platform decoder isn't registered.
                totalSamples = decodeRawExtractorToWav(
                    extractor = extractor,
                    outputStream = outputStream,
                    sampleRate = initialSampleRate,
                    channels = initialChannels,
                    pcmEncoding = initialPcmEncoding,
                    durationUs = durationUs,
                    onProgress = onProgress,
                )
            } else {
                codec = createdCodec
                totalSamples = decodeWithCodecToWav(
                    extractor = extractor,
                    codec = createdCodec,
                    outputStream = outputStream,
                    initialSampleRate = initialSampleRate,
                    initialChannels = initialChannels,
                    initialPcmEncoding = initialPcmEncoding,
                    durationUs = durationUs,
                    onProgress = onProgress,
                )
            }

            coroutineContext.ensureActive()
            outputStream.flush()
            outputStream.close()
            outputStream = null

            if (totalSamples <= 0L) {
                throw ImportException("This file does not contain readable audio.")
            }

            writeWavHeader(destinationFile, totalSamples * 2L, TARGET_SAMPLE_RATE)
            completed = true
            ConvertedAudio(
                file = destinationFile,
                durationMs = (totalSamples * 1000L) / TARGET_SAMPLE_RATE,
                sampleCount = totalSamples,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (ie: ImportException) {
            throw ie
        } catch (t: Throwable) {
            throw ImportException(
                message = "Could not import audio. ${t.message ?: "Unknown decode error."}",
                details = t.stackTraceToString(),
                cause = t,
            )
        } finally {
            runCatching { outputStream?.close() }
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
            if (!completed) {
                runCatching { destinationFile.delete() }
            }
        }
    }

    /**
     * Streams a 16 kHz mono 16-bit PCM WAV file through [SherpaRecognizerHolder] in bounded
     * ~25s chunks, applies filler/custom-word post-processing, and persists Room rows.
     *
     * On non-cancellation failure, retains [wavFile] on disk and updates the session to
     * `phase = "failed"` so the user can retry transcription.
     */
    suspend fun transcribeWav(
        context: Context,
        wavFile: File,
        destination: AudioImportDestination,
        title: String,
        sessionId: String = UUID.randomUUID().toString(),
        durationMs: Long = 0L,
        selectedModel: SpeechModel = SpeechModels.selected(context),
        source: String = "import",
        cleanupAudioOnCancel: Boolean = false,
        onProgress: (Float) -> Unit = {},
    ): ImportResult = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val store = SharedStore(appContext)
        val now = System.currentTimeMillis()
        val resolvedTitle = title.ifBlank { "Imported Audio" }

        val existing = store.getRecordingSessionById(sessionId)
        val session = existing?.copy(
            title = resolvedTitle,
            phase = "transcribing",
            audioFileName = wavFile.name,
            keepsAudioRecording = true,
            engineIdentifier = selectedModel.id,
            errorMessage = null,
            updatedAt = now,
        ) ?: RecordingSession(
            id = sessionId,
            requestID = sessionId,
            kind = destination.sessionKind,
            title = resolvedTitle,
            createdAt = now,
            startedAt = now,
            phase = "transcribing",
            audioFileName = wavFile.name,
            engineIdentifier = selectedModel.id,
            keepsAudioRecording = true,
            source = source,
            updatedAt = now,
        )
        if (existing == null) {
            store.insertRecordingSession(session)
        } else {
            store.updateRecordingSession(session)
        }

        var computedDurationMs = durationMs
        try {
            coroutineContext.ensureActive()
            if (!wavFile.exists() || wavFile.length() <= WAV_HEADER_SIZE) {
                throw ImportException("Converted audio file is missing or empty.")
            }
            if (!ModelManager(appContext, selectedModel).isDownloaded()) {
                throw ImportException("${selectedModel.shortName} model is not downloaded.")
            }

            val layout = readWavLayout(wavFile)
            if (layout.sampleRate != TARGET_SAMPLE_RATE || layout.channels != 1 || layout.bitsPerSample != 16) {
                throw ImportException(
                    message = "Unexpected WAV format (${layout.sampleRate} Hz, ${layout.channels}ch, ${layout.bitsPerSample}-bit).",
                )
            }

            val totalSamples = layout.dataSize / 2L
            if (computedDurationMs <= 0L && totalSamples > 0L) {
                computedDurationMs = (totalSamples * 1000L) / TARGET_SAMPLE_RATE
            }
            if (totalSamples <= 0L) {
                throw ImportException("This file does not contain readable audio.")
            }

            val recognizer = SherpaRecognizerHolder.get(appContext)
            val customWords = if (store.isCustomDictionaryEnabled) store.getCustomWords() else emptyList()
            val removeFillers = store.isFillerWordRemovalEnabled
            val chunkTexts = mutableListOf<String>()

            RandomAccessFile(wavFile, "r").use { raf ->
                raf.seek(layout.dataOffset)
                var samplesRemaining = totalSamples
                var samplesProcessed = 0L
                val byteBuffer = ByteArray(CHUNK_SAMPLES * 2)
                val floatBuffer = FloatArray(CHUNK_SAMPLES)

                while (samplesRemaining > 0L) {
                    coroutineContext.ensureActive()
                    val wantSamples = min(CHUNK_SAMPLES.toLong(), samplesRemaining).toInt()
                    val wantBytes = wantSamples * 2
                    var totalRead = 0
                    while (totalRead < wantBytes) {
                        val read = raf.read(byteBuffer, totalRead, wantBytes - totalRead)
                        if (read <= 0) break
                        totalRead += read
                    }
                    val actualSamples = totalRead / 2
                    if (actualSamples <= 0) break

                    for (i in 0 until actualSamples) {
                        val lo = byteBuffer[i * 2].toInt() and 0xFF
                        val hi = byteBuffer[i * 2 + 1].toInt()
                        val sample = ((hi shl 8) or lo).toShort()
                        floatBuffer[i] = sample / 32768f
                    }

                    if (actualSamples >= MIN_DECODE_SAMPLES || samplesProcessed == 0L) {
                        val inputSlice = if (actualSamples == floatBuffer.size) {
                            floatBuffer
                        } else {
                            floatBuffer.copyOf(actualSamples)
                        }
                        val stream = recognizer.createStream()
                        val raw = try {
                            stream.acceptWaveform(inputSlice, TARGET_SAMPLE_RATE)
                            recognizer.decode(stream)
                            recognizer.getResult(stream).text.trim()
                        } finally {
                            stream.release()
                        }
                        val processed = postProcess(raw, removeFillers, customWords)
                        if (processed.isNotBlank()) {
                            chunkTexts.add(processed)
                        }
                    }

                    samplesRemaining -= actualSamples
                    samplesProcessed += actualSamples
                    onProgress((samplesProcessed.toFloat() / totalSamples.toFloat()).coerceIn(0f, 1f))
                }
            }

            coroutineContext.ensureActive()
            val separator = if (destination == AudioImportDestination.MEETING) "\n\n" else " "
            val finalText = chunkTexts.joinToString(separator).trim()
            val endedAt = System.currentTimeMillis()

            val transcript = Transcript(
                sessionID = sessionId,
                text = finalText,
                createdAt = endedAt,
                engineIdentifier = selectedModel.id,
                updatedAt = endedAt,
            )
            store.insertTranscript(transcript)

            var dictationResultId: String? = null
            if (destination == AudioImportDestination.VOICE_NOTE) {
                val existingResult = store.getDictationResultBySessionId(sessionId)
                if (existingResult != null) {
                    dictationResultId = existingResult.id
                    store.updateDictationResult(
                        existingResult.copy(
                            text = finalText,
                            engineIdentifier = selectedModel.id,
                            durationMs = computedDurationMs,
                        )
                    )
                } else {
                    val result = DictationResult(
                        requestID = sessionId,
                        sessionID = sessionId,
                        text = finalText,
                        createdAt = endedAt,
                        engineIdentifier = selectedModel.id,
                        durationMs = computedDurationMs,
                        source = source,
                    )
                    dictationResultId = result.id
                    store.insertDictationResult(result)
                }
            }

            store.updateRecordingSession(
                session.copy(
                    phase = "completed",
                    endedAt = endedAt,
                    audioFileName = wavFile.name,
                    keepsAudioRecording = true,
                    transcriptID = transcript.id,
                    errorMessage = null,
                    updatedAt = endedAt,
                )
            )

            ImportResult(
                sessionId = sessionId,
                transcriptId = transcript.id,
                dictationResultId = dictationResultId,
                destination = destination,
                title = resolvedTitle,
                text = finalText,
                durationMs = computedDurationMs,
                audioFile = wavFile,
                phase = "completed",
            )
        } catch (ce: CancellationException) {
            val cancelledAt = System.currentTimeMillis()
            runCatching {
                store.updateRecordingSession(
                    session.copy(
                        phase = "cancelled",
                        endedAt = cancelledAt,
                        audioFileName = if (cleanupAudioOnCancel) null else wavFile.name,
                        keepsAudioRecording = !cleanupAudioOnCancel,
                        updatedAt = cancelledAt,
                    )
                )
            }
            if (cleanupAudioOnCancel) {
                runCatching { wavFile.delete() }
            }
            throw ce
        } catch (t: Throwable) {
            val failedAt = System.currentTimeMillis()
            val errorMsg = t.message?.takeIf { it.isNotBlank() } ?: "Transcription failed."
            // Retain converted WAV on disk so the user can retry transcription.
            runCatching {
                store.updateRecordingSession(
                    session.copy(
                        phase = "failed",
                        endedAt = failedAt,
                        audioFileName = wavFile.name,
                        keepsAudioRecording = true,
                        errorMessage = errorMsg,
                        updatedAt = failedAt,
                    )
                )
            }
            if (t is ImportException) throw t
            throw ImportException(
                message = "Could not transcribe audio. $errorMsg",
                details = t.stackTraceToString(),
                cause = t,
            )
        }
    }

    // ─────────────────────────── decoding helpers ───────────────────────────

    private suspend fun decodeWithCodecToWav(
        extractor: MediaExtractor,
        codec: MediaCodec,
        outputStream: BufferedOutputStream,
        initialSampleRate: Int,
        initialChannels: Int,
        initialPcmEncoding: Int,
        durationUs: Long,
        onProgress: (Float?) -> Unit,
    ): Long {
        var sampleRate = initialSampleRate
        var channels = initialChannels
        var pcmEncoding = initialPcmEncoding
        var resampler = StreamingResampler(sampleRate, TARGET_SAMPLE_RATE)
        val bufferInfo = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        var totalSamples = 0L
        var lastReportedProgress = -1f
        val pcmOutScratch = ByteArray(16 * 1024)

        while (!outputDone) {
            coroutineContext.ensureActive()

            if (!inputDone) {
                val inputIndex = codec.dequeueInputBuffer(CODEC_TIMEOUT_US)
                if (inputIndex >= 0) {
                    val inputBuffer = codec.getInputBuffer(inputIndex)
                    if (inputBuffer != null) {
                        inputBuffer.clear()
                        val sampleSize = extractor.readSampleData(inputBuffer, 0)
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(
                                inputIndex,
                                0,
                                0,
                                0L,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputDone = true
                        } else {
                            val pts = extractor.sampleTime.coerceAtLeast(0L)
                            codec.queueInputBuffer(inputIndex, 0, sampleSize, pts, 0)
                            extractor.advance()
                        }
                    }
                }
            }

            val outputIndex = codec.dequeueOutputBuffer(bufferInfo, CODEC_TIMEOUT_US)
            when {
                outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val outFormat = codec.outputFormat
                    sampleRate = outFormat.getIntOrDefault(MediaFormat.KEY_SAMPLE_RATE, sampleRate)
                    channels = outFormat.getIntOrDefault(MediaFormat.KEY_CHANNEL_COUNT, channels)
                    pcmEncoding = outFormat.getPcmEncodingOrDefault(pcmEncoding)
                    resampler = StreamingResampler(sampleRate, TARGET_SAMPLE_RATE)
                }

                outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    // Wait for codec to produce output or finish EOS drain.
                }

                outputIndex >= 0 -> {
                    try {
                        if (bufferInfo.size > 0) {
                            val outBuffer = codec.getOutputBuffer(outputIndex)
                            if (outBuffer != null) {
                                outBuffer.position(bufferInfo.offset)
                                outBuffer.limit(bufferInfo.offset + bufferInfo.size)
                                val mono = downmixBufferToMono(outBuffer, channels, pcmEncoding)
                                totalSamples += writeResampled(
                                    mono = mono,
                                    resampler = resampler,
                                    outputStream = outputStream,
                                    scratch = pcmOutScratch,
                                )
                            }
                        }

                        if (durationUs > 0L) {
                            val fraction = (bufferInfo.presentationTimeUs.toFloat() / durationUs.toFloat())
                                .coerceIn(0f, 1f)
                            if (fraction - lastReportedProgress >= 0.02f || fraction >= 1f) {
                                lastReportedProgress = fraction
                                onProgress(fraction)
                            }
                        }

                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    } finally {
                        codec.releaseOutputBuffer(outputIndex, false)
                    }
                }
            }
        }

        return totalSamples
    }

    private suspend fun decodeRawExtractorToWav(
        extractor: MediaExtractor,
        outputStream: BufferedOutputStream,
        sampleRate: Int,
        channels: Int,
        pcmEncoding: Int,
        durationUs: Long,
        onProgress: (Float?) -> Unit,
    ): Long {
        val resampler = StreamingResampler(sampleRate, TARGET_SAMPLE_RATE)
        val inputBuffer = ByteBuffer.allocateDirect(64 * 1024).order(ByteOrder.LITTLE_ENDIAN)
        val pcmOutScratch = ByteArray(16 * 1024)
        var totalSamples = 0L
        var lastReportedProgress = -1f

        while (true) {
            coroutineContext.ensureActive()
            inputBuffer.clear()
            val sampleSize = extractor.readSampleData(inputBuffer, 0)
            if (sampleSize < 0) break
            if (sampleSize > 0) {
                inputBuffer.position(0)
                inputBuffer.limit(sampleSize)
                val mono = downmixBufferToMono(inputBuffer, channels, pcmEncoding)
                totalSamples += writeResampled(mono, resampler, outputStream, pcmOutScratch)
            }
            if (durationUs > 0L) {
                val fraction = (extractor.sampleTime.coerceAtLeast(0L).toFloat() / durationUs.toFloat())
                    .coerceIn(0f, 1f)
                if (fraction - lastReportedProgress >= 0.02f) {
                    lastReportedProgress = fraction
                    onProgress(fraction)
                }
            }
            if (!extractor.advance()) break
        }
        return totalSamples
    }

    private fun findAudioTrackIndex(extractor: MediaExtractor): Int {
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) return i
        }
        return -1
    }

    private fun downmixBufferToMono(
        buffer: ByteBuffer,
        channels: Int,
        pcmEncoding: Int,
    ): FloatArray {
        val ch = channels.coerceAtLeast(1)
        val le = buffer.slice().order(ByteOrder.LITTLE_ENDIAN)
        val bytesPerSample = when (pcmEncoding) {
            AudioFormat.ENCODING_PCM_8BIT -> 1
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
            AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_FLOAT -> 4
            else -> 2
        }
        val frameSize = bytesPerSample * ch
        val frameCount = le.remaining() / frameSize
        if (frameCount <= 0) return FloatArray(0)

        val mono = FloatArray(frameCount)
        val invChannels = 1f / ch.toFloat()

        when (pcmEncoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> {
                for (f in 0 until frameCount) {
                    var sum = 0f
                    for (c in 0 until ch) {
                        sum += le.float
                    }
                    mono[f] = (sum * invChannels).coerceIn(-1f, 1f)
                }
            }

            AudioFormat.ENCODING_PCM_8BIT -> {
                for (f in 0 until frameCount) {
                    var sum = 0f
                    for (c in 0 until ch) {
                        val unsigned = le.get().toInt() and 0xFF
                        sum += (unsigned - 128) / 128f
                    }
                    mono[f] = (sum * invChannels).coerceIn(-1f, 1f)
                }
            }

            AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
                for (f in 0 until frameCount) {
                    var sum = 0f
                    for (c in 0 until ch) {
                        val b0 = le.get().toInt() and 0xFF
                        val b1 = le.get().toInt() and 0xFF
                        val b2 = le.get().toInt() // sign-extended MSB
                        val sample = (b2 shl 16) or (b1 shl 8) or b0
                        sum += sample / 8_388_608f
                    }
                    mono[f] = (sum * invChannels).coerceIn(-1f, 1f)
                }
            }

            AudioFormat.ENCODING_PCM_32BIT -> {
                for (f in 0 until frameCount) {
                    var sum = 0f
                    for (c in 0 until ch) {
                        sum += le.int / 2_147_483_648f
                    }
                    mono[f] = (sum * invChannels).coerceIn(-1f, 1f)
                }
            }

            else -> {
                for (f in 0 until frameCount) {
                    var sum = 0f
                    for (c in 0 until ch) {
                        sum += le.short / 32_768f
                    }
                    mono[f] = (sum * invChannels).coerceIn(-1f, 1f)
                }
            }
        }
        return mono
    }

    private fun writeResampled(
        mono: FloatArray,
        resampler: StreamingResampler,
        outputStream: BufferedOutputStream,
        scratch: ByteArray,
    ): Long {
        if (mono.isEmpty()) return 0L
        var scratchPos = 0
        var writtenSamples = 0L

        resampler.process(mono) { sample ->
            val pcm16 = (sample.coerceIn(-1f, 1f) * 32_767f).toInt().toShort().toInt()
            scratch[scratchPos++] = (pcm16 and 0xFF).toByte()
            scratch[scratchPos++] = ((pcm16 ushr 8) and 0xFF).toByte()
            writtenSamples++
            if (scratchPos >= scratch.size) {
                outputStream.write(scratch, 0, scratchPos)
                scratchPos = 0
            }
        }

        if (scratchPos > 0) {
            outputStream.write(scratch, 0, scratchPos)
        }
        return writtenSamples
    }

    /**
     * Stateful linear resampler that maintains continuity across decoded buffer boundaries.
     */
    private class StreamingResampler(
        private val inputRate: Int,
        private val outputRate: Int,
    ) {
        private val step = inputRate.toDouble() / outputRate.toDouble()
        private var position = 0.0
        private var hasPrevious = false
        private var previousSample = 0f

        inline fun process(input: FloatArray, emit: (Float) -> Unit) {
            if (input.isEmpty()) return
            if (inputRate == outputRate) {
                for (sample in input) emit(sample)
                return
            }

            while (position < input.size.toDouble()) {
                val index = position.toInt()
                val frac = (position - index.toDouble()).toFloat()
                val sample = if (position < 0.0) {
                    val prev = if (hasPrevious) previousSample else input[0]
                    val t = (position + 1.0).toFloat().coerceIn(0f, 1f)
                    prev + (input[0] - prev) * t
                } else {
                    val s0 = input[index]
                    val s1 = if (index + 1 < input.size) input[index + 1] else {
                        break
                    }
                    s0 + (s1 - s0) * frac
                }
                emit(sample)
                position += step
            }

            previousSample = input.last()
            hasPrevious = true
            position -= input.size.toDouble()
        }
    }

    // ─────────────────────────── WAV helpers ────────────────────────────────

    internal fun writeWavHeader(file: File, dataBytes: Long, sampleRate: Int = TARGET_SAMPLE_RATE) {
        RandomAccessFile(file, "rw").use { raf ->
            val byteRate = sampleRate * 2L
            val header = ByteArray(WAV_HEADER_SIZE)
            fun putStr(off: Int, s: String) {
                for (i in s.indices) header[off + i] = s[i].code.toByte()
            }
            fun putInt(off: Int, v: Long) {
                header[off] = (v and 0xFF).toByte()
                header[off + 1] = ((v shr 8) and 0xFF).toByte()
                header[off + 2] = ((v shr 16) and 0xFF).toByte()
                header[off + 3] = ((v shr 24) and 0xFF).toByte()
            }
            fun putShort(off: Int, v: Int) {
                header[off] = (v and 0xFF).toByte()
                header[off + 1] = ((v shr 8) and 0xFF).toByte()
            }
            putStr(0, "RIFF"); putInt(4, 36L + dataBytes); putStr(8, "WAVE")
            putStr(12, "fmt "); putInt(16, 16L); putShort(20, 1); putShort(22, 1)
            putInt(24, sampleRate.toLong()); putInt(28, byteRate)
            putShort(32, 2); putShort(34, 16)
            putStr(36, "data"); putInt(40, dataBytes)
            raf.seek(0L)
            raf.write(header)
        }
    }

    private fun readWavLayout(file: File): WavDataLayout {
        RandomAccessFile(file, "r").use { raf ->
            val fileLength = raf.length()
            if (fileLength < WAV_HEADER_SIZE) {
                throw ImportException("Audio file header is incomplete.")
            }
            val header = ByteArray(12)
            raf.readFully(header)
            if (String(header, 0, 4, Charsets.US_ASCII) != "RIFF" ||
                String(header, 8, 4, Charsets.US_ASCII) != "WAVE"
            ) {
                throw ImportException("Converted audio is not a valid WAV file.")
            }

            var audioFormat = -1
            var sampleRate = 0
            var channels = 0
            var bitsPerSample = 0
            var dataOffset = -1L
            var dataSize = 0L

            val chunkHeader = ByteArray(8)
            while (raf.filePointer + 8L <= fileLength) {
                raf.readFully(chunkHeader)
                val chunkId = String(chunkHeader, 0, 4, Charsets.US_ASCII)
                val chunkSize = readUInt32LE(chunkHeader, 4)
                val chunkStart = raf.filePointer

                when (chunkId) {
                    "fmt " -> {
                        if (chunkSize < 16L || chunkStart + 16L > fileLength) {
                            throw ImportException("WAV format chunk is truncated.")
                        }
                        val fmt = ByteArray(16)
                        raf.readFully(fmt)
                        audioFormat = readUInt16LE(fmt, 0)
                        channels = readUInt16LE(fmt, 2)
                        sampleRate = readUInt32LE(fmt, 4).toInt()
                        bitsPerSample = readUInt16LE(fmt, 14)
                    }

                    "data" -> {
                        dataOffset = chunkStart
                        dataSize = min(chunkSize, fileLength - chunkStart)
                        break
                    }
                }

                val nextPos = chunkStart + chunkSize + (chunkSize and 1L)
                if (nextPos <= chunkStart || nextPos > fileLength) break
                raf.seek(nextPos)
            }

            if (audioFormat != 1 || dataOffset < 0L) {
                throw ImportException("Unsupported WAV encoding (expected PCM).")
            }

            return WavDataLayout(
                sampleRate = sampleRate,
                channels = channels,
                bitsPerSample = bitsPerSample,
                dataOffset = dataOffset,
                dataSize = dataSize,
            )
        }
    }

    private fun postProcess(
        text: String,
        removeFillers: Boolean,
        customWords: List<com.phequals7.muesli.data.entity.CustomWord>,
    ): String {
        if (text.isBlank()) return text
        var processed = text
        if (removeFillers) {
            processed = FillerWordFilter.apply(processed)
        }
        if (customWords.isNotEmpty()) {
            processed = CustomWordMatcher.apply(processed, customWords)
        }
        return processed.trim()
    }

    private fun readUInt16LE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun readUInt32LE(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFFL) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFFL) shl 24)

    private fun MediaFormat.getIntOrDefault(key: String, default: Int): Int =
        if (containsKey(key)) getInteger(key) else default

    private fun MediaFormat.getPcmEncodingOrDefault(default: Int = AudioFormat.ENCODING_PCM_16BIT): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && containsKey(MediaFormat.KEY_PCM_ENCODING)) {
            getInteger(MediaFormat.KEY_PCM_ENCODING)
        } else {
            default
        }
    }
}
