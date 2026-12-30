package com.phequals7.muesli.meetings

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.Locale

enum class CheckpointingAudioWriterFailure {
    CONTINUOUS_WRITE,
    CHECKPOINT_WRITE,
    CHECKPOINT_ROTATION,
}

data class AudioChunk(
    val index: Int,
    val file: File,
    val startTimeSec: Double,
    val durationSec: Double,
    val frameCount: Long,
)

data class CheckpointingAudioWriterResult(
    val finalCheckpoint: AudioChunk?,
    val continuousAudioFile: File?,
    val failure: CheckpointingAudioWriterFailure?,
    val totalFrames: Long,
    val completedCheckpoints: List<AudioChunk>,
)

/**
 * Streaming, append-only 16 kHz mono 16-bit PCM WAV writer that writes both a
 * continuous audio file (when provided) and rotating checkpoint WAV files
 * (`chunk-0000.wav`, `chunk-0001.wav`, ...).
 *
 * Headers are periodically patched so an abrupt OS process kill leaves playable
 * WAV files on disk. Pure JVM (no Android imports) so unit tests run quickly
 * without Robolectric.
 */
class CheckpointingAudioWriter(
    private val continuousAudioFile: File?,
    private val checkpointDirectory: File,
    val sampleRate: Int = DEFAULT_SAMPLE_RATE,
    val headerPatchIntervalFrames: Long = sampleRate * DEFAULT_HEADER_PATCH_SECONDS,
    val checkpointDurationFrames: Long = sampleRate * DEFAULT_CHECKPOINT_SECONDS,
    var onFailure: ((CheckpointingAudioWriterFailure) -> Unit)? = null,
) : AutoCloseable {

    companion object {
        const val DEFAULT_SAMPLE_RATE = 16_000
        const val CHANNELS = 1
        const val BITS_PER_SAMPLE = 16
        const val BYTES_PER_SAMPLE = BITS_PER_SAMPLE / 8
        const val WAV_HEADER_SIZE = 44
        const val DEFAULT_HEADER_PATCH_SECONDS = 5L
        const val DEFAULT_CHECKPOINT_SECONDS = 30L
        private const val IO_BUFFER_BYTES = 32 * 1024

        fun checkpointFile(directory: File, index: Int): File =
            File(directory, "chunk-${String.format(Locale.US, "%04d", index)}.wav")

        /** Lists non-empty checkpoint WAV files in sorted order (`chunk-0000.wav`, ...). */
        fun listCheckpointFiles(directory: File): List<File> {
            if (!directory.exists() || !directory.isDirectory) return emptyList()
            val files = directory.listFiles { file ->
                file.isFile &&
                    file.name.startsWith("chunk-") &&
                    file.name.endsWith(".wav") &&
                    hasRecoverableAudio(file)
            } ?: return emptyList()
            return files.sortedBy { it.name }
        }

        /**
         * Returns true if [file] exists, starts with a RIFF/WAVE header, and
         * contains at least one PCM sample frame beyond the header (even if the
         * header's data length was not yet patched before an abrupt kill).
         */
        fun hasRecoverableAudio(file: File): Boolean {
            if (!file.exists() || !file.isFile || file.length() <= WAV_HEADER_SIZE + BYTES_PER_SAMPLE - 1) {
                return false
            }
            return try {
                val (offset, dataSize) = readWavDataOffsetAndSize(file, trustActualLength = true)
                    ?: return false
                offset >= WAV_HEADER_SIZE && dataSize >= BYTES_PER_SAMPLE
            } catch (_: IOException) {
                false
            }
        }

        /**
         * Returns true if [file] has a valid RIFF/WAVE header whose declared
         * data size is non-empty and fits within the file.
         */
        fun isPlayableWav(file: File): Boolean {
            if (!file.exists() || !file.isFile || file.length() <= WAV_HEADER_SIZE) return false
            return try {
                val (offset, dataSize) = readWavDataOffsetAndSize(file, trustActualLength = false)
                    ?: return false
                offset >= WAV_HEADER_SIZE && dataSize >= BYTES_PER_SAMPLE
            } catch (_: IOException) {
                false
            }
        }

        /**
         * Parses the RIFF/WAVE header and returns `(dataOffset, dataSizeBytes)`.
         * When [trustActualLength] is true and the `data` chunk size is 0 or
         * smaller than the remaining bytes (for example after an abrupt kill
         * between header patches), falls back to the actual remaining bytes
         * aligned to 2-byte PCM frames.
         */
        fun readWavDataOffsetAndSize(
            file: File,
            trustActualLength: Boolean = true,
        ): Pair<Long, Long>? {
            val fileLength = file.length()
            if (fileLength < WAV_HEADER_SIZE) return null
            RandomAccessFile(file, "r").use { raf ->
                val riffHeader = ByteArray(12)
                if (raf.read(riffHeader) != 12) return null
                if (!matchesAscii(riffHeader, 0, "RIFF") || !matchesAscii(riffHeader, 8, "WAVE")) {
                    return null
                }

                var pos = 12L
                val chunkHeader = ByteArray(8)
                while (pos + 8 <= fileLength) {
                    raf.seek(pos)
                    if (raf.read(chunkHeader) != 8) break
                    val declaredSize = readUInt32LE(chunkHeader, 4)
                    val payloadOffset = pos + 8
                    if (matchesAscii(chunkHeader, 0, "data")) {
                        val available = (fileLength - payloadOffset).coerceAtLeast(0L)
                        val rawSize = if (trustActualLength) {
                            if (declaredSize == 0L || declaredSize < available) available
                            else minOf(declaredSize, available)
                        } else {
                            if (declaredSize == 0L) 0L else minOf(declaredSize, available)
                        }
                        val alignedSize = rawSize and 1L.inv()
                        return payloadOffset to alignedSize
                    }
                    // Advance to next chunk (chunks are word-aligned).
                    val paddedSize = declaredSize + (declaredSize and 1L)
                    if (paddedSize < 0L || payloadOffset + paddedSize <= pos) break
                    pos = payloadOffset + paddedSize
                }
                return null
            }
        }

        /**
         * Repairs the RIFF and `data` chunk sizes in a standard 44-byte PCM WAV
         * header when the file has extra audio bytes written after the last
         * header patch. Returns true if the file header was updated.
         */
        fun repairWavHeaderIfNeeded(file: File, sampleRate: Int = DEFAULT_SAMPLE_RATE): Boolean {
            if (!file.exists() || !file.isFile || file.length() < WAV_HEADER_SIZE) return false
            val fileLength = file.length()
            RandomAccessFile(file, "rw").use { raf ->
                val header = ByteArray(WAV_HEADER_SIZE)
                if (raf.read(header) != WAV_HEADER_SIZE) return false
                if (!matchesAscii(header, 0, "RIFF") ||
                    !matchesAscii(header, 8, "WAVE") ||
                    !matchesAscii(header, 36, "data")
                ) {
                    return false
                }
                val declaredRiff = readUInt32LE(header, 4)
                val declaredData = readUInt32LE(header, 40)
                val actualData = (fileLength - WAV_HEADER_SIZE).coerceAtLeast(0L) and 1L.inv()
                val expectedRiff = 36L + actualData
                if (declaredData == actualData && declaredRiff == expectedRiff) {
                    return false
                }
                writeWavHeader(raf, actualData, readUInt32LE(header, 24).toInt().takeIf { it > 0 } ?: sampleRate)
                return true
            }
        }

        /**
         * Concatenates valid 16 kHz mono 16-bit PCM WAV files into [dest] using
         * bounded streaming I/O (fixed 32 KB buffer). Returns total PCM data
         * bytes written; deletes the temp file and returns 0 if no playable
         * audio was found.
         */
        fun concatWavsTo(
            sources: List<File>,
            dest: File,
            sampleRate: Int = DEFAULT_SAMPLE_RATE,
        ): Long {
            val validSources = sources.filter { hasRecoverableAudio(it) }
            if (validSources.isEmpty()) return 0L

            dest.parentFile?.mkdirs()
            val tempDest = File(dest.parentFile, ".concat-${dest.name}.tmp")
            val buffer = ByteArray(IO_BUFFER_BYTES)
            var totalDataBytes = 0L

            try {
                RandomAccessFile(tempDest, "rw").use { out ->
                    out.setLength(0L)
                    writeWavHeader(out, 0L, sampleRate)
                    out.seek(WAV_HEADER_SIZE.toLong())

                    for (src in validSources) {
                        val (dataOffset, dataSize) = readWavDataOffsetAndSize(
                            src,
                            trustActualLength = true,
                        ) ?: continue
                        if (dataSize < BYTES_PER_SAMPLE) continue

                        RandomAccessFile(src, "r").use { input ->
                            input.seek(dataOffset)
                            var remaining = dataSize
                            while (remaining > 0L) {
                                val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                                val read = input.read(buffer, 0, toRead)
                                if (read <= 0) break
                                val aligned = read and 1.inv()
                                if (aligned <= 0) break
                                out.write(buffer, 0, aligned)
                                totalDataBytes += aligned
                                remaining -= aligned
                            }
                        }
                    }

                    writeWavHeader(out, totalDataBytes, sampleRate)
                }

                if (totalDataBytes <= 0L) {
                    tempDest.delete()
                    return 0L
                }

                if (dest.exists() && !dest.delete()) {
                    throw IOException("Could not replace destination file: ${dest.absolutePath}")
                }
                if (!tempDest.renameTo(dest)) {
                    // Fallback copy in case rename across mounts/states fails.
                    tempDest.inputStream().use { input ->
                        dest.outputStream().use { output ->
                            input.copyTo(output, IO_BUFFER_BYTES)
                        }
                    }
                    tempDest.delete()
                }
                return totalDataBytes
            } catch (t: Throwable) {
                tempDest.delete()
                throw t
            }
        }

        /** Writes a canonical 44-byte 16-bit mono PCM WAV header at offset 0. */
        fun writeWavHeader(
            raf: RandomAccessFile,
            dataBytes: Long,
            sampleRate: Int = DEFAULT_SAMPLE_RATE,
        ) {
            val byteRate = sampleRate.toLong() * CHANNELS * BYTES_PER_SAMPLE
            val blockAlign = CHANNELS * BYTES_PER_SAMPLE
            val header = ByteArray(WAV_HEADER_SIZE)
            putAscii(header, 0, "RIFF")
            putUInt32LE(header, 4, 36L + dataBytes)
            putAscii(header, 8, "WAVE")
            putAscii(header, 12, "fmt ")
            putUInt32LE(header, 16, 16L)
            putUInt16LE(header, 20, 1) // PCM
            putUInt16LE(header, 22, CHANNELS)
            putUInt32LE(header, 24, sampleRate.toLong())
            putUInt32LE(header, 28, byteRate)
            putUInt16LE(header, 32, blockAlign)
            putUInt16LE(header, 34, BITS_PER_SAMPLE)
            putAscii(header, 36, "data")
            putUInt32LE(header, 40, dataBytes)
            raf.seek(0L)
            raf.write(header)
        }

        /** Streams a 16-bit mono PCM WAV in bounded float chunks without loading the whole file. */
        fun streamWavChunks(
            file: File,
            chunkFrames: Int,
            sampleRate: Int = DEFAULT_SAMPLE_RATE,
            onChunk: (pcm: FloatArray, startSec: Float, endSec: Float) -> Unit,
        ) {
            require(chunkFrames > 0) { "chunkFrames must be positive" }
            val (dataOffset, dataSize) = readWavDataOffsetAndSize(file, trustActualLength = true)
                ?: return
            val totalFrames = dataSize / BYTES_PER_SAMPLE
            if (totalFrames <= 0L) return

            val byteBuf = ByteArray(minOf(chunkFrames * BYTES_PER_SAMPLE, IO_BUFFER_BYTES))
            val frameBuf = FloatArray(chunkFrames)
            var framePos = 0
            var framesEmitted = 0L

            RandomAccessFile(file, "r").use { raf ->
                raf.seek(dataOffset)
                var remainingBytes = totalFrames * BYTES_PER_SAMPLE
                while (remainingBytes > 0L) {
                    val spaceBytes = (chunkFrames - framePos) * BYTES_PER_SAMPLE
                    val toRead = minOf(byteBuf.size.toLong(), remainingBytes, spaceBytes.toLong()).toInt()
                    val read = raf.read(byteBuf, 0, toRead)
                    if (read <= 1) break
                    val pairs = read / BYTES_PER_SAMPLE
                    for (i in 0 until pairs) {
                        val lo = byteBuf[i * 2].toInt() and 0xFF
                        val hi = byteBuf[i * 2 + 1].toInt()
                        frameBuf[framePos++] = ((hi shl 8) or lo).toShort() / 32768f
                    }
                    remainingBytes -= pairs * BYTES_PER_SAMPLE
                    if (framePos == chunkFrames) {
                        val startSec = framesEmitted.toFloat() / sampleRate
                        framesEmitted += framePos
                        val endSec = framesEmitted.toFloat() / sampleRate
                        onChunk(frameBuf, startSec, endSec)
                        framePos = 0
                    }
                }
                if (framePos > 0) {
                    val startSec = framesEmitted.toFloat() / sampleRate
                    framesEmitted += framePos
                    val endSec = framesEmitted.toFloat() / sampleRate
                    onChunk(frameBuf.copyOf(framePos), startSec, endSec)
                }
            }
        }

        /**
         * Reads a 16-bit mono PCM WAV directly into a single [FloatArray]
         * without allocating an intermediate whole-file byte array.
         */
        fun readWavToFloatArray(file: File): FloatArray {
            val (dataOffset, dataSize) = readWavDataOffsetAndSize(file, trustActualLength = true)
                ?: return FloatArray(0)
            val sampleCount = (dataSize / BYTES_PER_SAMPLE).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            if (sampleCount <= 0) return FloatArray(0)

            val out = FloatArray(sampleCount)
            val buf = ByteArray(IO_BUFFER_BYTES)
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(dataOffset)
                var sampleIdx = 0
                var remaining = sampleCount.toLong() * BYTES_PER_SAMPLE
                while (remaining > 0L && sampleIdx < sampleCount) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val read = raf.read(buf, 0, toRead)
                    if (read <= 1) break
                    val pairs = read / BYTES_PER_SAMPLE
                    var b = 0
                    while (b < pairs && sampleIdx < sampleCount) {
                        val lo = buf[b * 2].toInt() and 0xFF
                        val hi = buf[b * 2 + 1].toInt()
                        out[sampleIdx++] = ((hi shl 8) or lo).toShort() / 32768f
                        b++
                    }
                    remaining -= pairs * BYTES_PER_SAMPLE
                }
                return if (sampleIdx == sampleCount) out else out.copyOf(sampleIdx)
            }
        }

        private fun putAscii(buf: ByteArray, offset: Int, text: String) {
            for (i in text.indices) buf[offset + i] = text[i].code.toByte()
        }

        private fun putUInt32LE(buf: ByteArray, offset: Int, value: Long) {
            buf[offset] = (value and 0xFF).toByte()
            buf[offset + 1] = ((value shr 8) and 0xFF).toByte()
            buf[offset + 2] = ((value shr 16) and 0xFF).toByte()
            buf[offset + 3] = ((value shr 24) and 0xFF).toByte()
        }

        private fun putUInt16LE(buf: ByteArray, offset: Int, value: Int) {
            buf[offset] = (value and 0xFF).toByte()
            buf[offset + 1] = ((value shr 8) and 0xFF).toByte()
        }

        private fun readUInt32LE(buf: ByteArray, offset: Int): Long {
            return (buf[offset].toLong() and 0xFF) or
                ((buf[offset + 1].toLong() and 0xFF) shl 8) or
                ((buf[offset + 2].toLong() and 0xFF) shl 16) or
                ((buf[offset + 3].toLong() and 0xFF) shl 24)
        }

        private fun matchesAscii(buf: ByteArray, offset: Int, text: String): Boolean {
            if (offset + text.length > buf.size) return false
            for (i in text.indices) {
                if (buf[offset + i] != text[i].code.toByte()) return false
            }
            return true
        }
    }

    private val lock = Any()
    private var continuousRaf: RandomAccessFile? = null
    private var checkpointRaf: RandomAccessFile? = null
    private var currentCheckpointFile: File? = null
    private var checkpointIndex = 0
    private var checkpointStartFrame = 0L
    private var checkpointFrames = 0L
    private var continuousFrames = 0L
    private var totalFrames = 0L
    private var framesSinceContinuousPatch = 0L
    private var framesSinceCheckpointPatch = 0L
    private var failure: CheckpointingAudioWriterFailure? = null
    private var isClosed = false
    private val completedCheckpoints = mutableListOf<AudioChunk>()
    private var pcmScratch = ByteArray(sampleRate / 5 * BYTES_PER_SAMPLE) // reusable small buffer

    init {
        continuousAudioFile?.let { file ->
            file.parentFile?.mkdirs()
            continuousRaf = openNewWav(file)
        }
        checkpointDirectory.mkdirs()
        val firstChunk = checkpointFile(checkpointDirectory, 0)
        currentCheckpointFile = firstChunk
        checkpointRaf = openNewWav(firstChunk)
    }

    /** Appends [count] float PCM samples in `[-1, 1]`, auto-rotating and patching headers. */
    fun append(samples: FloatArray, count: Int = samples.size) {
        val safeCount = count.coerceAtMost(samples.size)
        if (safeCount <= 0) return

        var offset = 0
        var failureToNotify: CheckpointingAudioWriterFailure? = null

        synchronized(lock) {
            if (isClosed) return

            while (offset < safeCount) {
                val remainingInBuffer = safeCount - offset
                val framesToWrite = if (checkpointDurationFrames > 0L) {
                    val remainingInChunk = (checkpointDurationFrames - checkpointFrames)
                        .coerceAtLeast(1L)
                    minOf(remainingInBuffer.toLong(), remainingInChunk).toInt()
                } else {
                    remainingInBuffer
                }

                val byteCount = framesToWrite * BYTES_PER_SAMPLE
                if (pcmScratch.size < byteCount) {
                    pcmScratch = ByteArray(byteCount)
                }
                for (i in 0 until framesToWrite) {
                    val s = (samples[offset + i].coerceIn(-1f, 1f) * 32767f).toInt()
                    pcmScratch[i * 2] = (s and 0xFF).toByte()
                    pcmScratch[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
                }

                var wroteFrames = false

                continuousRaf?.let { raf ->
                    try {
                        raf.write(pcmScratch, 0, byteCount)
                        continuousFrames += framesToWrite
                        framesSinceContinuousPatch += framesToWrite
                        wroteFrames = true
                    } catch (_: IOException) {
                        closeQuietly(raf)
                        continuousRaf = null
                        failureToNotify = recordFailureLocked(CheckpointingAudioWriterFailure.CONTINUOUS_WRITE)
                    }
                }

                checkpointRaf?.let { raf ->
                    try {
                        raf.write(pcmScratch, 0, byteCount)
                        checkpointFrames += framesToWrite
                        framesSinceCheckpointPatch += framesToWrite
                        wroteFrames = true
                    } catch (_: IOException) {
                        closeQuietly(raf)
                        checkpointRaf = null
                        val f = recordFailureLocked(CheckpointingAudioWriterFailure.CHECKPOINT_WRITE)
                        if (failureToNotify == null) failureToNotify = f
                    }
                }

                if (wroteFrames) {
                    totalFrames += framesToWrite
                }

                if (headerPatchIntervalFrames > 0L) {
                    if (framesSinceContinuousPatch >= headerPatchIntervalFrames) {
                        patchContinuousHeaderLocked()
                    }
                    if (framesSinceCheckpointPatch >= headerPatchIntervalFrames) {
                        patchCheckpointHeaderLocked()
                    }
                }

                if (checkpointDurationFrames > 0L && checkpointFrames >= checkpointDurationFrames) {
                    val rotFailure = rotateCheckpointLocked().second
                    if (failureToNotify == null) failureToNotify = rotFailure
                }

                offset += framesToWrite
            }
        }

        failureToNotify?.let { onFailure?.invoke(it) }
    }

    /** Patches WAV headers of both the continuous file and current checkpoint. */
    fun flush() {
        synchronized(lock) {
            if (isClosed) return
            patchContinuousHeaderLocked()
            patchCheckpointHeaderLocked()
        }
    }

    /**
     * Closes the current checkpoint (if non-empty), patches its header and the
     * continuous file header, and opens the next numbered checkpoint file.
     */
    fun rotateCheckpoint(): AudioChunk? {
        val (chunk, failureToNotify) = synchronized(lock) {
            if (isClosed) return null
            rotateCheckpointLocked()
        }
        failureToNotify?.let { onFailure?.invoke(it) }
        return chunk
    }

    /** Patches headers and closes both files, leaving them on disk. Idempotent. */
    fun finish(): CheckpointingAudioWriterResult {
        synchronized(lock) {
            if (isClosed) {
                return CheckpointingAudioWriterResult(
                    finalCheckpoint = null,
                    continuousAudioFile = continuousAudioFile,
                    failure = failure,
                    totalFrames = totalFrames,
                    completedCheckpoints = completedCheckpoints.toList(),
                )
            }
            isClosed = true

            patchContinuousHeaderLocked()
            patchCheckpointHeaderLocked()

            val finalCheckpoint = currentCheckpointFile?.let { file ->
                if (checkpointFrames > 0L) {
                    AudioChunk(
                        index = checkpointIndex,
                        file = file,
                        startTimeSec = checkpointStartFrame.toDouble() / sampleRate,
                        durationSec = checkpointFrames.toDouble() / sampleRate,
                        frameCount = checkpointFrames,
                    )
                } else {
                    null
                }
            }
            finalCheckpoint?.let { completedCheckpoints.add(it) }

            closeQuietly(continuousRaf)
            continuousRaf = null
            closeQuietly(checkpointRaf)
            checkpointRaf = null

            // Remove an empty trailing checkpoint created right before finish().
            if (checkpointFrames == 0L) {
                currentCheckpointFile?.delete()
            }

            return CheckpointingAudioWriterResult(
                finalCheckpoint = finalCheckpoint,
                continuousAudioFile = continuousAudioFile,
                failure = failure,
                totalFrames = totalFrames,
                completedCheckpoints = completedCheckpoints.toList(),
            )
        }
    }

    /**
     * Closes handles and removes only the audio files created by this startup
     * attempt, preserving [checkpointDirectory] itself (iOS parity).
     */
    fun discardFailedStart() {
        discardAudio(removeCheckpointDirectory = false)
    }

    /** Closes handles and deletes the continuous file and entire checkpoint directory. */
    fun cancel() {
        discardAudio(removeCheckpointDirectory = true)
    }

    override fun close() {
        finish()
    }

    private fun discardAudio(removeCheckpointDirectory: Boolean) {
        val filesToDelete = synchronized(lock) {
            isClosed = true
            closeQuietly(checkpointRaf)
            checkpointRaf = null
            closeQuietly(continuousRaf)
            continuousRaf = null
            listOfNotNull(currentCheckpointFile, continuousAudioFile)
        }
        for (file in filesToDelete) {
            if (file.exists()) file.delete()
        }
        if (removeCheckpointDirectory && checkpointDirectory.exists()) {
            checkpointDirectory.deleteRecursively()
        }
    }

    private fun rotateCheckpointLocked(): Pair<AudioChunk?, CheckpointingAudioWriterFailure?> {
        val completedFile = currentCheckpointFile ?: return null to null
        if (checkpointFrames <= 0L) return null to null

        patchContinuousHeaderLocked()
        patchCheckpointHeaderLocked()
        closeQuietly(checkpointRaf)
        checkpointRaf = null

        val completed = AudioChunk(
            index = checkpointIndex,
            file = completedFile,
            startTimeSec = checkpointStartFrame.toDouble() / sampleRate,
            durationSec = checkpointFrames.toDouble() / sampleRate,
            frameCount = checkpointFrames,
        )
        completedCheckpoints.add(completed)

        val nextIndex = checkpointIndex + 1
        val nextFile = checkpointFile(checkpointDirectory, nextIndex)
        var rotFailure: CheckpointingAudioWriterFailure? = null
        try {
            checkpointRaf = openNewWav(nextFile)
            currentCheckpointFile = nextFile
            checkpointIndex = nextIndex
            checkpointStartFrame = totalFrames
            checkpointFrames = 0L
            framesSinceCheckpointPatch = 0L
        } catch (_: IOException) {
            currentCheckpointFile = null
            checkpointFrames = 0L
            framesSinceCheckpointPatch = 0L
            rotFailure = recordFailureLocked(CheckpointingAudioWriterFailure.CHECKPOINT_ROTATION)
        }
        return completed to rotFailure
    }

    private fun patchContinuousHeaderLocked() {
        val raf = continuousRaf ?: return
        val dataBytes = continuousFrames * BYTES_PER_SAMPLE
        try {
            writeWavHeader(raf, dataBytes, sampleRate)
            raf.seek(WAV_HEADER_SIZE + dataBytes)
            framesSinceContinuousPatch = 0L
        } catch (_: IOException) {
            closeQuietly(raf)
            continuousRaf = null
            recordFailureLocked(CheckpointingAudioWriterFailure.CONTINUOUS_WRITE)
        }
    }

    private fun patchCheckpointHeaderLocked() {
        val raf = checkpointRaf ?: return
        val dataBytes = checkpointFrames * BYTES_PER_SAMPLE
        try {
            writeWavHeader(raf, dataBytes, sampleRate)
            raf.seek(WAV_HEADER_SIZE + dataBytes)
            framesSinceCheckpointPatch = 0L
        } catch (_: IOException) {
            closeQuietly(raf)
            checkpointRaf = null
            recordFailureLocked(CheckpointingAudioWriterFailure.CHECKPOINT_WRITE)
        }
    }

    private fun openNewWav(file: File): RandomAccessFile {
        val raf = RandomAccessFile(file, "rw")
        try {
            raf.setLength(0L)
            writeWavHeader(raf, 0L, sampleRate)
            raf.seek(WAV_HEADER_SIZE.toLong())
            return raf
        } catch (t: Throwable) {
            closeQuietly(raf)
            throw t
        }
    }

    private fun recordFailureLocked(
        kind: CheckpointingAudioWriterFailure,
    ): CheckpointingAudioWriterFailure? {
        if (failure == null) {
            failure = kind
            return kind
        }
        return null
    }

    private fun closeQuietly(raf: RandomAccessFile?) {
        try {
            raf?.close()
        } catch (_: IOException) {
        }
    }
}
