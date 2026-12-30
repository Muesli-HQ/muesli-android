package com.phequals7.muesli.model

import android.content.Context
import com.phequals7.muesli.engine.SherpaRecognizerHolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.UnknownHostException
import java.security.MessageDigest

/**
 * Downloads and manages one on-device sherpa-onnx ASR model from the
 * [SpeechModels] catalog (Android counterpart of the iOS
 * ModelBackgroundDownloadService).
 *
 * Files are fetched individually over HTTP (no archive extraction) unless the
 * model is only distributed as a tar.bz2 — in that case the archive is
 * downloaded once and extracted ([SpeechModel.packagedAsTarBz2]).
 * Downloads are resumable: completed files are skipped and a partial file
 * resumes from its `.part` marker via an HTTP Range request.
 */
class ModelManager private constructor(
    private val context: Context?,
    val model: SpeechModel,
    private val testRootDir: File?,
) {

    constructor(context: Context, model: SpeechModel = SpeechModels.selected(context)) :
        this(context, model, null)

    /** Test-only: serves a model from an arbitrary directory without a Context. */
    internal constructor(model: SpeechModel, testRootDir: File) :
        this(null, model, testRootDir)

    data class ModelFile(
        val name: String,
        val url: String,
        val sizeBytes: Long,
        val sha256: String? = null,
    )

    data class DownloadProgress(
        val currentFile: String,
        val fileBytesDone: Long,
        val totalBytesDone: Long,
        val totalBytes: Long,
        val extracting: Boolean = false,
        val bytesPerSecond: Long = 0L,
        val estimatedSecondsRemaining: Long? = null,
    ) {
        val fraction: Float
            get() = if (totalBytes > 0) (totalBytesDone.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
    }

    val modelDir: File
        get() = testRootDir ?: File(context!!.filesDir, "models/${model.id}")

    fun modelFile(name: String): File = File(modelDir, name)

    fun isDownloaded(): Boolean =
        model.expectedFiles.all { modelFile(it).let { f -> f.exists() && f.length() > 0 } }

    /** True if any partial download state exists (for "resume/reset" UI). */
    fun hasPartialDownload(): Boolean =
        !isDownloaded() && modelDir.listFiles()?.any { it.name.endsWith(".part") || it.name == "model.tar.bz2" } == true

    fun downloadedBytes(): Long =
        if (isDownloaded()) {
            model.expectedFiles.sumOf { modelFile(it).length() }
        } else {
            model.files.sumOf { f ->
                val done = modelFile(f.name)
                val part = File(modelDir, "${f.name}.part")
                when {
                    done.exists() -> done.length()
                    part.exists() -> part.length()
                    else -> 0L
                }
            }
        }

    /** True when it is safe to delete this model (no active recording is using the recognizer). */
    fun canDelete(captureActive: Boolean = SherpaRecognizerHolder.isCaptureActive): Boolean =
        !captureActive

    /**
     * Deletes the model files on disk if safe to do so.
     *
     * @return true if deleted, false if blocked because a recording is currently active.
     */
    fun deleteModel(captureActive: Boolean = SherpaRecognizerHolder.isCaptureActive): Boolean {
        if (!canDelete(captureActive)) return false
        modelDir.deleteRecursively()
        return true
    }

    /**
     * Downloads all required model files sequentially, verifies optional
     * SHA-256 checksums, then extracts the archive when the model is packaged
     * as tar.bz2. Resumable.
     */
    suspend fun download(
        onProgress: (DownloadProgress) -> Unit,
    ): Unit = withContext(Dispatchers.IO) {
        modelDir.mkdirs()
        val totalBytes = model.totalSizeBytes
        var totalDone = model.files
            .filter { f ->
                val dest = modelFile(f.name)
                dest.exists() && dest.length() > 0 && (f.sha256 == null || verifySha256(dest, f.sha256))
            }
            .sumOf { it.sizeBytes }

        var smoothedBps = 0.0
        var lastEmitAtNs = 0L
        var lastSampleAtNs = System.nanoTime()
        var bytesSinceSample = 0L

        for (file in model.files) {
            ensureActive()
            val dest = modelFile(file.name)
            if (dest.exists() && dest.length() > 0) {
                if (file.sha256 == null || verifySha256(dest, file.sha256)) {
                    continue
                }
                dest.delete()
            }

            val part = File(modelDir, "${file.name}.part")
            var existing = if (part.exists()) part.length() else 0L

            val conn = openWithFallback(file.url, rangeFrom = existing)
            try {
                val code = conn.responseCode
                if (code == HttpURLConnection.HTTP_OK && existing > 0) {
                    // Server ignored the Range request; restart this file.
                    part.delete()
                    existing = 0L
                } else if (code !in intArrayOf(HttpURLConnection.HTTP_OK, HttpURLConnection.HTTP_PARTIAL)) {
                    throw RuntimeException("Download of ${file.name} failed: HTTP $code")
                }

                val append = existing > 0
                var fileDone = existing
                conn.inputStream.use { input ->
                    FileOutputStream(part, append).use { output ->
                        val buffer = ByteArray(256 * 1024)
                        while (true) {
                            ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            fileDone += read
                            bytesSinceSample += read

                            val nowNs = System.nanoTime()
                            val sampleElapsedSec = (nowNs - lastSampleAtNs) / 1_000_000_000.0
                            val shouldEmit = lastEmitAtNs == 0L || (nowNs - lastEmitAtNs) >= PROGRESS_EMIT_INTERVAL_NS
                            if (shouldEmit) {
                                if (sampleElapsedSec >= 0.05 && bytesSinceSample > 0L) {
                                    val instantBps = bytesSinceSample / sampleElapsedSec
                                    smoothedBps = if (smoothedBps <= 0.0) {
                                        instantBps
                                    } else {
                                        smoothedBps * 0.7 + instantBps * 0.3
                                    }
                                    lastSampleAtNs = nowNs
                                    bytesSinceSample = 0L
                                }
                                val currentTotal = (totalDone + fileDone).coerceAtMost(totalBytes)
                                val bpsLong = smoothedBps.toLong()
                                val eta = computeEtaSeconds(totalBytes - currentTotal, bpsLong)
                                onProgress(
                                    DownloadProgress(
                                        currentFile = file.name,
                                        fileBytesDone = fileDone,
                                        totalBytesDone = currentTotal,
                                        totalBytes = totalBytes,
                                        bytesPerSecond = bpsLong,
                                        estimatedSecondsRemaining = eta,
                                    )
                                )
                                lastEmitAtNs = nowNs
                            }
                        }
                        output.flush()
                    }
                }

                if (file.sha256 != null && !verifySha256(part, file.sha256)) {
                    part.delete()
                    throw IOException("Checksum mismatch for ${file.name}")
                }

                if (!part.renameTo(dest)) {
                    dest.delete()
                    if (!part.renameTo(dest)) {
                        throw IOException("Could not finalize ${file.name}")
                    }
                }
                totalDone += file.sizeBytes

                val bpsLong = smoothedBps.toLong()
                val clampedDone = totalDone.coerceAtMost(totalBytes)
                onProgress(
                    DownloadProgress(
                        currentFile = file.name,
                        fileBytesDone = fileDone,
                        totalBytesDone = clampedDone,
                        totalBytes = totalBytes,
                        bytesPerSecond = bpsLong,
                        estimatedSecondsRemaining = computeEtaSeconds(totalBytes - clampedDone, bpsLong),
                    )
                )
            } finally {
                conn.disconnect()
            }
        }

        if (model.packagedAsTarBz2) {
            ModelArchive.extractTarBz2(
                archive = modelFile(model.files.single().name),
                outDir = modelDir,
                wanted = model.requiredOutputs.toSet(),
            ) { current ->
                onProgress(
                    DownloadProgress(
                        currentFile = current,
                        fileBytesDone = totalBytes,
                        totalBytesDone = totalBytes,
                        totalBytes = totalBytes,
                        extracting = true,
                    )
                )
            }
        }
    }

    /**
     * Opens a connection, retrying once against hf-mirror.com when
     * huggingface.co cannot be resolved — some ISPs/regions block or
     * hijack its DNS, which otherwise presents as a stalled download.
     */
    private fun openWithFallback(url: String, rangeFrom: Long): HttpURLConnection {
        fun open(u: String): HttpURLConnection {
            val c = URL(u).openConnection() as HttpURLConnection
            c.connectTimeout = 15_000
            c.readTimeout = 60_000
            c.instanceFollowRedirects = true
            if (rangeFrom > 0) c.setRequestProperty("Range", "bytes=$rangeFrom-")
            return c
        }
        return try {
            open(url).also { it.connect() }
        } catch (e: UnknownHostException) {
            val mirror = url.replace("huggingface.co", "hf-mirror.com")
            if (mirror == url) throw e
            open(mirror).also { it.connect() }
        }
    }

    /** Formats bytes as a human readable string, e.g. "638 MB". */
    fun formatBytes(bytes: Long): String = Companion.formatBytes(bytes)

    companion object {
        private const val PROGRESS_EMIT_INTERVAL_NS = 150_000_000L // ~150 ms

        /** Formats bytes as a human readable string, e.g. "638 MB". */
        fun formatBytes(bytes: Long): String = when {
            bytes >= 1_000_000_000L -> "%.2f GB".format(bytes / 1_000_000_000.0)
            bytes >= 1_000_000L -> "%.0f MB".format(bytes / 1_000_000.0)
            else -> "%.0f KB".format(bytes.coerceAtLeast(0L) / 1_000.0)
        }

        /** Formats transfer speed in bytes per second, e.g. "2.4 MB/s". */
        fun formatRate(bytesPerSecond: Long): String {
            val safe = bytesPerSecond.coerceAtLeast(0L)
            return when {
                safe >= 1_000_000_000L -> "%.2f GB/s".format(safe / 1_000_000_000.0)
                safe >= 1_000_000L -> "%.1f MB/s".format(safe / 1_000_000.0)
                safe >= 1_000L -> "%.0f KB/s".format(safe / 1_000.0)
                else -> "$safe B/s"
            }
        }

        /** Formats an ETA duration in seconds, returning null when unknown/invalid. */
        fun formatEta(seconds: Long?): String? {
            if (seconds == null || seconds < 0L) return null
            if (seconds < 1L) return "< 1s"
            val hours = seconds / 3600L
            val minutes = (seconds % 3600L) / 60L
            val secs = seconds % 60L
            return when {
                hours > 0L -> if (minutes > 0L) "${hours}h ${minutes}m" else "${hours}h"
                minutes > 0L -> if (secs > 0L && minutes < 10L) "${minutes}m ${secs}s" else "${minutes}m"
                else -> "${secs}s"
            }
        }

        internal fun computeEtaSeconds(remainingBytes: Long, bytesPerSecond: Long): Long? {
            if (remainingBytes <= 0L || bytesPerSecond <= 0L) return null
            return (remainingBytes + bytesPerSecond - 1L) / bytesPerSecond
        }

        /** Computes the lowercase hex SHA-256 digest of [file]. */
        fun computeSha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        /** Verifies that [file]'s SHA-256 matches [expectedHex] (case-insensitive). */
        fun verifySha256(file: File, expectedHex: String): Boolean {
            if (!file.exists()) return false
            val expected = expectedHex.trim().lowercase()
            if (expected.isEmpty()) return true
            return computeSha256(file) == expected
        }
    }
}
