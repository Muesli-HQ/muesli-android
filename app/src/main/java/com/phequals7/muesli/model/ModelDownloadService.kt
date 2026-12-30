package com.phequals7.muesli.model

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.phequals7.muesli.MainActivity
import com.phequals7.muesli.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Foreground service (`dataSync` type) that downloads and extracts on-device
 * sherpa-onnx speech models so transfers continue across tab switches and
 * leaving onboarding.
 *
 * UI screens observe [states] for live progress, speed, ETA, and status.
 */
class ModelDownloadService : Service() {

    sealed interface DownloadPhase {
        data object Queued : DownloadPhase
        data object Downloading : DownloadPhase
        data object Extracting : DownloadPhase
        data object Completed : DownloadPhase
        data class Failed(val message: String) : DownloadPhase
        data object Cancelled : DownloadPhase

        val isActive: Boolean
            get() = this === Queued || this === Downloading || this === Extracting
    }

    data class DownloadState(
        val modelId: String,
        val phase: DownloadPhase,
        val progress: ModelManager.DownloadProgress? = null,
        val updatedAtMs: Long = System.currentTimeMillis(),
    )

    companion object {
        private const val TAG = "ModelDownloadService"
        const val ACTION_START = "com.phequals7.muesli.model.DOWNLOAD_START"
        const val ACTION_CANCEL = "com.phequals7.muesli.model.DOWNLOAD_CANCEL"
        const val EXTRA_MODEL_ID = "model_id"

        private const val CHANNEL_ID = "model_downloads"
        private const val NOTIFICATION_ID = 73
        private const val NOTIFICATION_UPDATE_INTERVAL_MS = 300L

        private val _states = MutableStateFlow<Map<String, DownloadState>>(emptyMap())

        /** Live download states keyed by [SpeechModel.id]. */
        val states: StateFlow<Map<String, DownloadState>> = _states.asStateFlow()

        private val activeJobs = ConcurrentHashMap<String, Job>()

        /** Returns true when [modelId] is queued, downloading, or extracting. */
        fun isDownloading(modelId: String): Boolean =
            _states.value[modelId]?.phase?.isActive == true

        /** Starts (or brings to foreground) a background download for [model]. */
        fun start(context: Context, model: SpeechModel) {
            if (activeJobs.containsKey(model.id)) return
            updateState(
                DownloadState(
                    modelId = model.id,
                    phase = DownloadPhase.Queued,
                    progress = null,
                )
            )
            val intent = Intent(context.applicationContext, ModelDownloadService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_MODEL_ID, model.id)
            }
            try {
                ContextCompat.startForegroundService(context.applicationContext, intent)
            } catch (t: Throwable) {
                val msg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && t is ForegroundServiceStartNotAllowedException) {
                    "Could not start download in the background. Try again from the app."
                } else {
                    "Could not start download service: ${t.message}"
                }
                Log.w(TAG, msg, t)
                updateState(
                    DownloadState(
                        modelId = model.id,
                        phase = DownloadPhase.Failed(msg),
                    )
                )
            }
        }

        /** Requests cancellation of an active download for [modelId]. */
        fun cancel(context: Context, modelId: String) {
            val job = activeJobs.remove(modelId)
            job?.cancel()
            updateState(
                DownloadState(
                    modelId = modelId,
                    phase = DownloadPhase.Cancelled,
                    progress = null,
                )
            )
            val intent = Intent(context.applicationContext, ModelDownloadService::class.java).apply {
                action = ACTION_CANCEL
                putExtra(EXTRA_MODEL_ID, modelId)
            }
            runCatching { context.applicationContext.startService(intent) }
        }

        /** Removes a finished/failed/cancelled entry from [states]. */
        fun clearTerminalState(modelId: String) {
            _states.update { current ->
                val existing = current[modelId] ?: return@update current
                if (existing.phase.isActive) current else current - modelId
            }
        }

        private fun updateState(state: DownloadState) {
            _states.update { it + (state.modelId to state) }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var lastNotificationAtMs = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        val modelId = intent?.getStringExtra(EXTRA_MODEL_ID)

        when (action) {
            ACTION_START -> {
                if (modelId == null) {
                    stopIfIdle()
                    return START_NOT_STICKY
                }
                val model = SpeechModels.all.firstOrNull { it.id == modelId }
                if (model == null) {
                    updateState(DownloadState(modelId, DownloadPhase.Failed("Unknown model: $modelId")))
                    stopIfIdle()
                    return START_NOT_STICKY
                }
                promoteToForeground(buildNotification(model, null, extracting = false))
                launchDownload(model)
            }
            ACTION_CANCEL -> {
                if (modelId != null) {
                    activeJobs.remove(modelId)?.cancel()
                    updateState(DownloadState(modelId, DownloadPhase.Cancelled))
                } else {
                    activeJobs.keys.toList().forEach { id ->
                        activeJobs.remove(id)?.cancel()
                        updateState(DownloadState(id, DownloadPhase.Cancelled))
                    }
                }
                refreshNotificationOrStop()
            }
            else -> stopIfIdle()
        }
        return START_NOT_STICKY
    }

    private fun launchDownload(model: SpeechModel) {
        if (activeJobs.containsKey(model.id)) return
        val manager = ModelManager(applicationContext, model)

        val job = serviceScope.launch {
            updateState(DownloadState(model.id, DownloadPhase.Downloading, progress = null))
            notifyThrottled(model, null, extracting = false, force = true)
            try {
                manager.download { progress ->
                    val phase = if (progress.extracting) {
                        DownloadPhase.Extracting
                    } else {
                        DownloadPhase.Downloading
                    }
                    updateState(
                        DownloadState(
                            modelId = model.id,
                            phase = phase,
                            progress = progress,
                            updatedAtMs = System.currentTimeMillis(),
                        )
                    )
                    notifyThrottled(
                        model = model,
                        progress = progress,
                        extracting = progress.extracting,
                        force = progress.extracting,
                    )
                }
                updateState(
                    DownloadState(
                        modelId = model.id,
                        phase = DownloadPhase.Completed,
                        progress = null,
                        updatedAtMs = System.currentTimeMillis(),
                    )
                )
            } catch (_: CancellationException) {
                updateState(
                    DownloadState(
                        modelId = model.id,
                        phase = DownloadPhase.Cancelled,
                        progress = null,
                        updatedAtMs = System.currentTimeMillis(),
                    )
                )
            } catch (t: Throwable) {
                Log.e(TAG, "Download failed for ${model.id}", t)
                updateState(
                    DownloadState(
                        modelId = model.id,
                        phase = DownloadPhase.Failed(t.message ?: "Download failed"),
                        progress = null,
                        updatedAtMs = System.currentTimeMillis(),
                    )
                )
            } finally {
                activeJobs.remove(model.id)
                refreshNotificationOrStop()
            }
        }
        activeJobs[model.id] = job
    }

    private fun promoteToForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun notifyThrottled(
        model: SpeechModel,
        progress: ModelManager.DownloadProgress?,
        extracting: Boolean,
        force: Boolean = false,
    ) {
        val now = System.currentTimeMillis()
        if (!force && now - lastNotificationAtMs < NOTIFICATION_UPDATE_INTERVAL_MS) return
        lastNotificationAtMs = now
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.notify(NOTIFICATION_ID, buildNotification(model, progress, extracting))
    }

    private fun refreshNotificationOrStop() {
        val remainingId = activeJobs.keys.firstOrNull()
        if (remainingId == null) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        val model = SpeechModels.all.firstOrNull { it.id == remainingId } ?: return
        val state = _states.value[remainingId]
        notifyThrottled(
            model = model,
            progress = state?.progress,
            extracting = state?.phase === DownloadPhase.Extracting,
            force = true,
        )
    }

    private fun stopIfIdle() {
        if (activeJobs.isEmpty()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun buildNotification(
        model: SpeechModel,
        progress: ModelManager.DownloadProgress?,
        extracting: Boolean,
    ): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val cancelIntent = PendingIntent.getService(
            this,
            model.id.hashCode(),
            Intent(this, ModelDownloadService::class.java).apply {
                action = ACTION_CANCEL
                putExtra(EXTRA_MODEL_ID, model.id)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val percent = progress?.let { (it.fraction * 100f).toInt().coerceIn(0, 100) } ?: 0
        val title = if (extracting) {
            "Extracting ${model.shortName}…"
        } else if (progress != null) {
            "Downloading ${model.shortName} · $percent%"
        } else {
            "Preparing ${model.shortName}…"
        }

        val contentText = when {
            extracting && progress != null -> "Unpacking ${progress.currentFile}"
            progress != null -> buildString {
                append(ModelManager.formatBytes(progress.totalBytesDone))
                append(" / ")
                append(ModelManager.formatBytes(progress.totalBytes))
                if (progress.bytesPerSecond > 0L) {
                    append(" · ")
                    append(ModelManager.formatRate(progress.bytesPerSecond))
                }
                ModelManager.formatEta(progress.estimatedSecondsRemaining)?.let { eta ->
                    append(" · ")
                    append(eta)
                    append(" left")
                }
            }
            else -> "Starting download…"
        }

        val indeterminate = extracting || progress == null
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_muesli_logo)
            .setContentTitle(title)
            .setContentText(contentText)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setProgress(100, percent, indeterminate)
            .addAction(0, "Cancel", cancelIntent)
            .build()
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Model Downloads",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Progress for on-device speech model downloads"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    override fun onDestroy() {
        activeJobs.values.forEach { it.cancel() }
        activeJobs.clear()
        serviceScope.cancel()
        super.onDestroy()
    }
}
