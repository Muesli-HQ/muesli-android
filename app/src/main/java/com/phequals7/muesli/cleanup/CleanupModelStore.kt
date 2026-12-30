package com.phequals7.muesli.cleanup

import android.app.ActivityManager
import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.Locale

/**
 * Preference helper mirroring iOS `TranscriptCleanupPreferences`.
 * Reads/writes the existing `clean_up_voice_notes` key inside `muesli_prefs`
 * so it matches `SharedStore.cleanUpVoiceNotes`.
 */
object TranscriptCleanupPreferences {
    const val PREFS_NAME = "muesli_prefs"
    const val VOICE_NOTES_KEY = "clean_up_voice_notes"

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(VOICE_NOTES_KEY, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(VOICE_NOTES_KEY, enabled)
            .apply()
    }
}

/**
 * Device RAM compatibility gate for local cleanup models.
 * Threshold is 5.5 GB (`5_500_000_000` bytes) so ~6 GB devices (e.g. POCO C71)
 * qualify while lower-RAM phones show an honest incompatibility note.
 */
object CleanupDeviceCompatibility {
    const val MIN_REQUIRED_RAM_BYTES: Long = 5_500_000_000L

    fun totalRamBytes(context: Context): Long {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return 0L
        val info = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(info)
        return info.totalMem
    }

    fun isRamSupported(totalRamBytes: Long): Boolean = totalRamBytes >= MIN_REQUIRED_RAM_BYTES

    fun isDeviceSupported(context: Context): Boolean = isRamSupported(totalRamBytes(context))

    fun formatRamGb(bytes: Long): String =
        if (bytes <= 0L) "Unknown" else String.format(Locale.US, "%.1f GB", bytes / 1_000_000_000.0)

    fun formatBytes(bytes: Long): String = when {
        bytes >= 1_000_000_000L -> String.format(Locale.US, "%.2f GB", bytes / 1_000_000_000.0)
        bytes >= 1_000_000L -> String.format(Locale.US, "%.0f MB", bytes / 1_000_000.0)
        else -> String.format(Locale.US, "%.0f KB", bytes / 1_000.0)
    }
}

/**
 * Pinned cleanup model release metadata. Files are verified against their
 * exact byte sizes and SHA-256 digests before being marked installed.
 */
data class CleanupModelRelease(
    val name: String,
    val repo: String,
    val revision: String,
    val format: String,
    val files: List<ModelFile>,
    val license: String = "Apache 2.0",
    val languagesNote: String = "Languages: English",
) {
    data class ModelFile(
        val path: String,
        val size: Long,
        val sha256: String,
    )

    val totalBytes: Long get() = files.sumOf { it.size }
    val folderName: String get() = repo.substringAfterLast('/')

    fun remoteUrl(file: ModelFile): String =
        "https://huggingface.co/$repo/resolve/$revision/${file.path}"

    companion object {
        /**
         * Newer upstream Qwen3.5 0.8B cleanup releases (v15 used by iOS, v16
         * vocab-pruned) are published as Apple MLX weights only (plus v15 bf16
         * safetensors). No ONNX cleanup release exists under `Muesli-HQ`.
         */
        const val UPSTREAM_MLX_V15_REPO = "Muesli-HQ/qwen35-0.8b-muesli-cleanup-v15-mlx-8bit"
        const val UPSTREAM_MLX_V16_REPO = "Muesli-HQ/qwen35-0.8b-muesli-cleanup-v16-mlx-8bit"
        const val UPSTREAM_STATUS_NOTE =
            "Pinned GGUF weights exist for v12 (Q4_K_M, 529 MB). Newer v15/v16 releases are Apple MLX-only upstream and no ONNX cleanup model is published."

        /**
         * Muesli Cleanup Lite v12 (Q4_K_M GGUF): Qwen3.5 0.8B fine-tuned on
         * Muesli dictation cleanup, verified from HuggingFace API (`blobs=true`).
         * Same ChatML prompt and output guards as v15/v16.
         */
        val qwen08V12Gguf = CleanupModelRelease(
            name = "Muesli Cleanup Lite",
            repo = "Muesli-HQ/qwen35-0.8b-muesli-cleanup-v12-gguf",
            revision = "0e6b7446a64b170881bfe1af4b3ba892d18ecf3a",
            format = "GGUF · Q4_K_M",
            files = listOf(
                ModelFile(
                    path = "qwen35-0.8b-muesli-v12-Q4_K_M.gguf",
                    size = 529_296_832L,
                    sha256 = "3e3eabc91542e66f672230b7361917f5fa3a1e06ace61e8157c7a34d121abf8a",
                ),
            ),
        )
    }
}

/**
 * On-disk layout, installation marker, and streaming SHA-256 verification
 * mirroring iOS `CleanupModelFiles`.
 */
object CleanupModelFiles {
    const val MARKER_NAME = ".muesli-installed"

    fun rootDir(context: Context): File = File(context.filesDir, "cleanup_models")

    fun directory(release: CleanupModelRelease, rootDir: File): File =
        File(rootDir, release.folderName)

    /** Checked files collect here until the full release is present. */
    fun stagingDirectory(release: CleanupModelRelease, rootDir: File): File =
        File(rootDir, "${release.folderName}.partial")

    /**
     * Installed means every file exists at its exact pinned size and the
     * marker written after SHA-256 verification matches `release.revision`.
     */
    fun isInstalled(release: CleanupModelRelease, rootDir: File): Boolean {
        val dir = directory(release, rootDir)
        val markerFile = File(dir, MARKER_NAME)
        val marker = runCatching { markerFile.readText(Charsets.UTF_8) }.getOrNull() ?: return false
        if (marker != release.revision) return false
        return release.files.all { hasPinnedSize(it, dir) }
    }

    fun hasPinnedSize(file: CleanupModelRelease.ModelFile, directory: File): Boolean {
        val target = File(directory, file.path)
        return target.isFile && target.length() == file.size
    }

    fun removeAll(release: CleanupModelRelease, rootDir: File) {
        directory(release, rootDir).deleteRecursively()
        stagingDirectory(release, rootDir).deleteRecursively()
    }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(4 * 1024 * 1024)
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

/**
 * Download and installation state machine for the on-device cleanup model.
 *
 * States: [State.NotDownloaded], [State.Downloading], [State.Verifying],
 * [State.Ready], [State.Failed], and [State.Unsupported].
 *
 * Supports resumable HTTP Range downloads with `hf-mirror.com` DNS fallback,
 * streaming SHA-256 digest verification, atomic staging-to-live promotion, and
 * device RAM gating (`>= 5.5 GB`).
 */
class CleanupModelStore internal constructor(
    val rootDir: File,
    val totalRamBytes: Long,
    val release: CleanupModelRelease = CleanupModelRelease.qwen08V12Gguf,
    val runtimeAvailable: Boolean = QwenCleanupEngine.isRuntimeAvailable,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val urlResolver: (CleanupModelRelease.ModelFile) -> String = release::remoteUrl,
) {
    sealed interface State {
        data object NotDownloaded : State
        data class Downloading(val receivedBytes: Long, val totalBytes: Long) : State
        data object Verifying : State
        data object Ready : State
        data class Failed(val message: String) : State
        data class Unsupported(val reason: String, val isRamLimited: Boolean = false) : State
    }

    private val _state = MutableStateFlow(computeInitialState())
    val state: StateFlow<State> = _state.asStateFlow()

    private var downloadJob: Job? = null

    val isReady: Boolean get() = _state.value is State.Ready
    val isRamSupported: Boolean get() = CleanupDeviceCompatibility.isRamSupported(totalRamBytes)
    val directory: File get() = CleanupModelFiles.directory(release, rootDir)

    val progress: Float
        get() {
            val current = _state.value as? State.Downloading ?: return 0f
            return if (current.totalBytes > 0L) {
                (current.receivedBytes.toFloat() / current.totalBytes.toFloat()).coerceIn(0f, 1f)
            } else {
                0f
            }
        }

    fun refreshState() {
        if (downloadJob?.isActive == true) return
        _state.value = computeInitialState()
    }

    fun download() {
        when (_state.value) {
            is State.NotDownloaded, is State.Failed -> Unit
            is State.Downloading, is State.Verifying, is State.Ready, is State.Unsupported -> return
        }
        if (!isRamSupported) {
            _state.value = ramUnsupportedState()
            return
        }
        if (!runtimeAvailable) {
            _state.value = runtimeUnsupportedState()
            return
        }
        _state.value = State.Downloading(receivedBytes = 0L, totalBytes = release.totalBytes)
        downloadJob = scope.launch {
            try {
                downloadAndVerify()
                _state.value = State.Ready
            } catch (e: CancellationException) {
                if (_state.value !is State.Ready) {
                    _state.value = State.NotDownloaded
                }
                throw e
            } catch (e: Exception) {
                if (_state.value !is State.Ready) {
                    _state.value = State.Failed(e.message ?: "The download stopped. Try again to continue.")
                }
            } finally {
                downloadJob = null
            }
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
        downloadJob = null
        CleanupModelFiles.stagingDirectory(release, rootDir).deleteRecursively()
        if (_state.value !is State.Ready) {
            _state.value = computeInitialState()
        }
    }

    suspend fun remove() {
        downloadJob?.cancel()
        downloadJob = null
        QwenCleanupEngine.unload()
        withContext(Dispatchers.IO) {
            CleanupModelFiles.removeAll(release, rootDir)
        }
        _state.value = computeInitialState()
    }

    private fun computeInitialState(): State = when {
        !isRamSupported -> ramUnsupportedState()
        CleanupModelFiles.isInstalled(release, rootDir) -> State.Ready
        !runtimeAvailable -> runtimeUnsupportedState()
        else -> State.NotDownloaded
    }

    private fun ramUnsupportedState(): State.Unsupported = State.Unsupported(
        reason = "On-device cleanup needs at least 5.5 GB of RAM (this phone reports ${CleanupDeviceCompatibility.formatRamGb(totalRamBytes)}).",
        isRamLimited = true,
    )

    private fun runtimeUnsupportedState(): State.Unsupported = State.Unsupported(
        reason = "On-device GGUF runtime (llama.cpp) isn't bundled in this build yet. Verified v12 Q4_K_M weights (529 MB) are pinned for when runtime support lands; v15/v16 remain MLX-only upstream.",
        isRamLimited = false,
    )

    private suspend fun downloadAndVerify() = withContext(Dispatchers.IO) {
        if (CleanupModelFiles.isInstalled(release, rootDir)) return@withContext
        val staging = CleanupModelFiles.stagingDirectory(release, rootDir)
        staging.mkdirs()

        var completedBytes = release.files
            .filter { CleanupModelFiles.hasPinnedSize(it, staging) }
            .sumOf { it.size }

        for (file in release.files) {
            ensureActive()
            val dest = File(staging, file.path)
            if (CleanupModelFiles.hasPinnedSize(file, staging)) continue
            dest.parentFile?.mkdirs()

            val part = File(staging, "${file.path}.part")
            var existing = if (part.isFile) part.length() else 0L
            val conn = openWithFallback(urlResolver(file), rangeFrom = existing)
            try {
                val code = conn.responseCode
                if (code == HttpURLConnection.HTTP_OK && existing > 0L) {
                    part.delete()
                    existing = 0L
                } else if (code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL) {
                    throw IllegalStateException("The download failed (HTTP $code). Try again.")
                }

                val append = existing > 0L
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
                            _state.value = State.Downloading(
                                receivedBytes = (completedBytes + fileDone).coerceAtMost(release.totalBytes),
                                totalBytes = release.totalBytes,
                            )
                        }
                        output.flush()
                    }
                }

                ensureActive()
                if (part.length() != file.size) {
                    part.delete()
                    throw IllegalStateException("The download was incomplete. Try again.")
                }

                _state.value = State.Verifying
                val actualHash = CleanupModelFiles.sha256(part)
                if (!actualHash.equals(file.sha256, ignoreCase = true)) {
                    part.delete()
                    throw IllegalStateException("The download was damaged (checksum mismatch). Try again.")
                }

                if (dest.exists()) dest.delete()
                if (!part.renameTo(dest)) {
                    throw IllegalStateException("Couldn't save the model. Check your free space.")
                }
                completedBytes += file.size
            } finally {
                conn.disconnect()
            }
        }

        ensureActive()
        val marker = File(staging, CleanupModelFiles.MARKER_NAME)
        marker.writeText(release.revision, Charsets.UTF_8)

        val live = CleanupModelFiles.directory(release, rootDir)
        if (live.exists()) live.deleteRecursively()
        if (!staging.renameTo(live)) {
            throw IllegalStateException("Couldn't finalize the model installation. Check your free space.")
        }
    }

    private fun openWithFallback(url: String, rangeFrom: Long): HttpURLConnection {
        fun open(target: String): HttpURLConnection {
            val conn = URL(target).openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000
            conn.readTimeout = 60_000
            conn.instanceFollowRedirects = true
            if (rangeFrom > 0L) conn.setRequestProperty("Range", "bytes=$rangeFrom-")
            return conn
        }
        return try {
            open(url).also { it.connect() }
        } catch (e: UnknownHostException) {
            val mirror = url.replace("huggingface.co", "hf-mirror.com")
            if (mirror == url) throw e
            open(mirror).also { it.connect() }
        }
    }

    companion object {
        @Volatile
        private var instance: CleanupModelStore? = null

        fun getInstance(context: Context): CleanupModelStore =
            instance ?: synchronized(this) {
                instance ?: run {
                    val appContext = context.applicationContext
                    CleanupModelStore(
                        rootDir = CleanupModelFiles.rootDir(appContext),
                        totalRamBytes = CleanupDeviceCompatibility.totalRamBytes(appContext),
                    ).also { instance = it }
                }
            }
    }
}
