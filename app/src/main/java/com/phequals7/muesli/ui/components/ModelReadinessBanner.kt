package com.phequals7.muesli.ui.components

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.phequals7.muesli.data.SharedStore
import com.phequals7.muesli.model.ModelDownloadService
import com.phequals7.muesli.model.ModelManager
import com.phequals7.muesli.model.SpeechModel
import com.phequals7.muesli.model.SpeechModels
import com.phequals7.muesli.theme.MuesliCorners
import com.phequals7.muesli.theme.MuesliSpacing
import com.phequals7.muesli.theme.MuesliTheme
import com.phequals7.muesli.theme.MuesliTypography
import kotlinx.coroutines.delay

private const val MUESLI_PREFS_NAME = "muesli_prefs"
private const val KEY_SELECTED_MODEL_ID = "selected_model_id"
private const val STALL_THRESHOLD_MS = 10_000L

/**
 * Observes the currently selected [SpeechModel] reactively across preference changes
 * (Settings / Onboarding / capsule switcher) and lifecycle resumes.
 */
@Composable
fun rememberSelectedSpeechModel(store: SharedStore): SpeechModel {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext }
    val lifecycleOwner = LocalLifecycleOwner.current
    val prefs = remember(appContext) {
        appContext.getSharedPreferences(MUESLI_PREFS_NAME, Context.MODE_PRIVATE)
    }

    var selectedModel by remember(appContext, store) {
        mutableStateOf(SpeechModels.selected(appContext))
    }

    DisposableEffect(prefs, lifecycleOwner, appContext) {
        val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == KEY_SELECTED_MODEL_ID) {
                selectedModel = SpeechModels.selected(appContext)
            }
        }
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                selectedModel = SpeechModels.selected(appContext)
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
        lifecycleOwner.lifecycle.addObserver(lifecycleObserver)
        // Re-sync in case a change happened between initial composition and listener registration.
        selectedModel = SpeechModels.selected(appContext)

        onDispose {
            prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
            lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
        }
    }

    return selectedModel
}

/**
 * Inline model readiness banner mirroring iOS `ModelReadinessView.swift`.
 * Renders nothing when [isDownloaded] is true; otherwise shows inline download progress,
 * failure recovery with Retry, or a prompt with a Download button.
 */
@Composable
fun ModelReadinessBanner(
    model: SpeechModel,
    isDownloaded: Boolean,
    downloadState: ModelDownloadService.DownloadState?,
    onDownloadOrRetry: () -> Unit,
    onCancel: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    if (isDownloaded) return

    val colors = MuesliTheme.colors
    val cardShape = RoundedCornerShape(MuesliCorners.small)
    val phase = downloadState?.phase

    when {
        phase?.isActive == true -> {
            val extracting = phase === ModelDownloadService.DownloadPhase.Extracting
            val queued = phase === ModelDownloadService.DownloadPhase.Queued
            val progress = downloadState.progress
            val percent = progress?.let { (it.fraction * 100f).toInt().coerceIn(0, 100) } ?: 0

            var nowMs by remember(downloadState.updatedAtMs) {
                mutableLongStateOf(System.currentTimeMillis())
            }
            LaunchedEffect(phase, downloadState.updatedAtMs) {
                while (true) {
                    nowMs = System.currentTimeMillis()
                    delay(1_000L)
                }
            }

            val stalled = !extracting &&
                phase === ModelDownloadService.DownloadPhase.Downloading &&
                (nowMs - downloadState.updatedAtMs) >= STALL_THRESHOLD_MS

            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = modifier
                    .fillMaxWidth()
                    .clip(cardShape)
                    .background(colors.accentSubtle, cardShape)
                    .border(0.5.dp, colors.accent.copy(alpha = 0.24f), cardShape)
                    .padding(MuesliSpacing.s12),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    CircularProgressIndicator(
                        color = colors.accent,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = when {
                            extracting -> "Extracting ${model.shortName}\u2026"
                            queued -> "Preparing ${model.shortName}\u2026"
                            else -> "Downloading ${model.shortName}\u2026"
                        },
                        style = MuesliTypography.captionMedium,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (!extracting && progress != null) {
                        Text(
                            text = "$percent%",
                            style = MuesliTypography.captionMedium.copy(fontFamily = FontFamily.Monospace),
                            color = colors.textPrimary,
                        )
                    }
                }

                if (extracting || progress == null) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(CircleShape),
                        color = colors.accent,
                        trackColor = colors.surfacePrimary,
                    )
                } else {
                    LinearProgressIndicator(
                        progress = { progress.fraction.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(CircleShape),
                        color = colors.accent,
                        trackColor = colors.surfacePrimary,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "${ModelManager.formatBytes(progress.totalBytesDone)} / ${ModelManager.formatBytes(progress.totalBytes)}",
                            style = MuesliTypography.caption.copy(fontFamily = FontFamily.Monospace),
                            color = colors.textSecondary,
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        if (!stalled && progress.bytesPerSecond > 0L) {
                            Text(
                                text = ModelManager.formatRate(progress.bytesPerSecond),
                                style = MuesliTypography.caption.copy(fontFamily = FontFamily.Monospace),
                                color = colors.textSecondary,
                            )
                        }
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    val statusDetail = when {
                        extracting -> "Unpacking model files\u2026"
                        progress == null -> "Starting download\u2026"
                        progress.totalBytesDone >= progress.totalBytes -> "Checking download\u2026"
                        stalled -> "Waiting for download\u2026"
                        else -> ModelManager.formatEta(progress.estimatedSecondsRemaining)
                            ?.let { "About $it remaining" }
                            ?: "Estimating time remaining\u2026"
                    }
                    Text(
                        text = statusDetail,
                        style = MuesliTypography.caption.copy(fontFamily = FontFamily.Monospace),
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (onCancel != null) {
                        BannerCompactButton(
                            label = "Cancel",
                            containerColor = colors.surfacePrimary,
                            contentColor = colors.textSecondary,
                            onClick = onCancel,
                        )
                    }
                }
            }
        }

        phase is ModelDownloadService.DownloadPhase.Failed -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                modifier = modifier
                    .fillMaxWidth()
                    .clip(cardShape)
                    .background(colors.accentSubtle, cardShape)
                    .border(0.5.dp, colors.destructive.copy(alpha = 0.28f), cardShape)
                    .padding(MuesliSpacing.s12),
            ) {
                Icon(
                    imageVector = Icons.Default.ErrorOutline,
                    contentDescription = null,
                    tint = colors.destructive,
                    modifier = Modifier.size(18.dp),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "Model setup needs attention",
                        style = MuesliTypography.captionMedium,
                        color = colors.textPrimary,
                    )
                    Text(
                        text = phase.message,
                        style = MuesliTypography.caption,
                        color = colors.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BannerCompactButton(
                    label = "Retry",
                    containerColor = colors.accent,
                    contentColor = colors.onAccent,
                    onClick = onDownloadOrRetry,
                )
            }
        }

        else -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                modifier = modifier
                    .fillMaxWidth()
                    .clip(cardShape)
                    .background(colors.accentSubtle, cardShape)
                    .border(0.5.dp, colors.accent.copy(alpha = 0.24f), cardShape)
                    .padding(MuesliSpacing.s12),
            ) {
                Icon(
                    imageVector = Icons.Default.CloudDownload,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "${model.shortName} needs a download",
                    style = MuesliTypography.captionMedium,
                    color = colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                BannerCompactButton(
                    label = "Download",
                    containerColor = colors.accent,
                    contentColor = colors.onAccent,
                    onClick = onDownloadOrRetry,
                )
            }
        }
    }
}

@Composable
private fun BannerCompactButton(
    label: String,
    containerColor: androidx.compose.ui.graphics.Color,
    contentColor: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(MuesliCorners.small)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .muesliPressable(scale = 0.96f)
            .clip(shape)
            .background(containerColor, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = MuesliSpacing.s12, vertical = 6.dp),
    ) {
        Text(
            text = label,
            style = MuesliTypography.captionMedium,
            color = contentColor,
            maxLines = 1,
        )
    }
}
