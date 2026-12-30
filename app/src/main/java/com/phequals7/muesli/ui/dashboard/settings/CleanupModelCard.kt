package com.phequals7.muesli.ui.dashboard.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.phequals7.muesli.cleanup.CleanupDeviceCompatibility
import com.phequals7.muesli.cleanup.CleanupModelRelease
import com.phequals7.muesli.cleanup.CleanupModelStore
import com.phequals7.muesli.theme.MuesliCorners
import com.phequals7.muesli.theme.MuesliSpacing
import com.phequals7.muesli.theme.MuesliTheme
import com.phequals7.muesli.theme.MuesliTypography
import com.phequals7.muesli.ui.components.MuesliPrimaryButton
import com.phequals7.muesli.ui.components.MuesliSurfaceCard
import com.phequals7.muesli.ui.components.muesliPressable
import kotlinx.coroutines.launch

/**
 * Mac-style settings card for the optional on-device cleanup model,
 * matching iOS `CleanupModelCard.swift` and Android `SpeechModelCard`.
 *
 * Shows full Download / Progress / Verify / Delete / Retry controls whenever
 * the runtime and device support the model, and an honest status panel (with
 * RAM compatibility and zero fake/broken download buttons) when unsupported.
 */
@Composable
fun CleanupModelCard(
    modifier: Modifier = Modifier,
    store: CleanupModelStore? = null,
) {
    val context = LocalContext.current
    val resolvedStore = store ?: remember(context) { CleanupModelStore.getInstance(context) }
    val state by resolvedStore.state.collectAsState()
    val colors = MuesliTheme.colors
    val scope = rememberCoroutineScope()
    var showRemoveConfirmation by remember { mutableStateOf(false) }

    val release = resolvedStore.release
    val ramLabel = CleanupDeviceCompatibility.formatRamGb(resolvedStore.totalRamBytes)
    val isRamOk = resolvedStore.isRamSupported

    val badgeLabel: String?
    val badgeTint: Color
    when (val current = state) {
        is CleanupModelStore.State.Ready -> {
            badgeLabel = "Downloaded"
            badgeTint = colors.success
        }
        is CleanupModelStore.State.Unsupported -> {
            badgeLabel = if (current.isRamLimited) "Needs 5.5 GB+" else "Runtime Pending"
            badgeTint = colors.textTertiary
        }
        else -> {
            badgeLabel = null
            badgeTint = colors.textTertiary
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
    ) {
        Text(
            text = "Optional pass after transcription that removes filler words, follows spoken corrections, formats lists, and fixes obvious dictation errors. Turn it on in Voice Notes settings.",
            style = MuesliTypography.caption,
            color = colors.textSecondary,
        )

        MuesliSurfaceCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(MuesliSpacing.s16),
                verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
            ) {
                // Header row: icon tile + title + badge + description
                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(MuesliCorners.small))
                            .background(
                                when (state) {
                                    is CleanupModelStore.State.Ready -> colors.success.copy(alpha = 0.14f)
                                    is CleanupModelStore.State.Unsupported -> colors.surfacePrimary
                                    else -> colors.accentSubtle
                                },
                            )
                            .border(0.5.dp, colors.surfaceBorder, RoundedCornerShape(MuesliCorners.small)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = when (state) {
                                is CleanupModelStore.State.Ready -> Icons.Default.CheckCircle
                                is CleanupModelStore.State.Unsupported -> Icons.Default.Memory
                                else -> Icons.Default.AutoAwesome
                            },
                            contentDescription = null,
                            tint = when (state) {
                                is CleanupModelStore.State.Ready -> colors.success
                                is CleanupModelStore.State.Unsupported -> colors.textSecondary
                                else -> colors.accent
                            },
                            modifier = Modifier.size(20.dp),
                        )
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s4),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = release.name,
                                style = MuesliTypography.headline,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (badgeLabel != null) {
                                Text(
                                    text = badgeLabel,
                                    style = MuesliTypography.captionMedium,
                                    color = badgeTint,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(
                                            if (state is CleanupModelStore.State.Ready) {
                                                colors.success.copy(alpha = 0.15f)
                                            } else {
                                                colors.surfacePrimary
                                            },
                                        )
                                        .padding(horizontal = MuesliSpacing.s8, vertical = 2.dp),
                                )
                            }
                        }
                        Text(
                            text = "Runs on this phone. Your words aren't sent anywhere to be cleaned.",
                            style = MuesliTypography.caption,
                            color = colors.textSecondary,
                        )
                    }
                }

                // Size, format, and RAM compatibility chips
                Row(
                    horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    CleanupInfoChip(CleanupDeviceCompatibility.formatBytes(release.totalBytes))
                    CleanupInfoChip(release.format)
                    CleanupInfoChip(
                        text = if (isRamOk) "RAM ok · $ramLabel" else "RAM $ramLabel / 5.5 GB",
                        tint = if (isRamOk) colors.success else colors.destructive,
                    )
                }

                // License & upstream repo info
                Text(
                    text = "${release.languagesNote} · License: ${release.license} · ${release.repo}",
                    style = MuesliTypography.caption,
                    color = colors.textTertiary,
                )

                // State-driven controls
                when (val current = state) {
                    is CleanupModelStore.State.NotDownloaded -> {
                        MuesliPrimaryButton(
                            onClick = { resolvedStore.download() },
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                            modifier = Modifier.heightIn(min = 44.dp),
                        ) {
                            Icon(
                                Icons.Default.CloudDownload,
                                contentDescription = null,
                                tint = colors.onAccent,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.size(MuesliSpacing.s8))
                            Text(
                                text = "Download",
                                style = MuesliTypography.captionMedium,
                                color = colors.onAccent,
                            )
                        }
                    }

                    is CleanupModelStore.State.Downloading -> {
                        Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s8)) {
                            LinearProgressIndicator(
                                progress = { resolvedStore.progress },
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
                                    text = "${CleanupDeviceCompatibility.formatBytes(current.receivedBytes)} of ${CleanupDeviceCompatibility.formatBytes(current.totalBytes)}",
                                    style = MuesliTypography.caption,
                                    color = colors.textSecondary,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = { resolvedStore.cancelDownload() }) {
                                    Text(
                                        text = "Cancel",
                                        style = MuesliTypography.captionMedium,
                                        color = colors.textSecondary,
                                    )
                                }
                            }
                        }
                    }

                    is CleanupModelStore.State.Verifying -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                            modifier = Modifier.heightIn(min = 44.dp),
                        ) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                color = colors.accent,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = "Checking the download…",
                                style = MuesliTypography.caption,
                                color = colors.textSecondary,
                            )
                        }
                    }

                    is CleanupModelStore.State.Ready -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "Ready for Voice Notes",
                                style = MuesliTypography.captionMedium,
                                color = colors.success,
                                modifier = Modifier.weight(1f),
                            )
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(44.dp)
                                    .muesliPressable(scale = 0.92f)
                                    .clip(RoundedCornerShape(MuesliCorners.small))
                                    .clickable { showRemoveConfirmation = true },
                            ) {
                                Icon(
                                    Icons.Outlined.Delete,
                                    contentDescription = "Delete ${release.name}",
                                    tint = colors.destructive,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }

                    is CleanupModelStore.State.Failed -> {
                        Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s8)) {
                            Text(
                                text = current.message,
                                style = MuesliTypography.caption,
                                color = colors.destructive,
                            )
                            MuesliPrimaryButton(
                                onClick = { resolvedStore.download() },
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                                modifier = Modifier.heightIn(min = 44.dp),
                            ) {
                                Text(
                                    text = "Try again",
                                    style = MuesliTypography.captionMedium,
                                    color = colors.onAccent,
                                )
                            }
                        }
                    }

                    is CleanupModelStore.State.Unsupported -> {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(MuesliCorners.small))
                                .background(colors.surfacePrimary)
                                .border(0.5.dp, colors.surfaceBorder, RoundedCornerShape(MuesliCorners.small))
                                .padding(MuesliSpacing.s12),
                        ) {
                            Row(
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                            ) {
                                Icon(
                                    Icons.Default.Info,
                                    contentDescription = null,
                                    tint = if (current.isRamLimited) colors.destructive else colors.textSecondary,
                                    modifier = Modifier
                                        .padding(top = 1.dp)
                                        .size(16.dp),
                                )
                                Text(
                                    text = current.reason,
                                    style = MuesliTypography.caption,
                                    color = colors.textSecondary,
                                )
                            }
                            Text(
                                text = CleanupModelRelease.UPSTREAM_STATUS_NOTE,
                                style = MuesliTypography.caption,
                                color = colors.textTertiary,
                            )
                        }
                    }
                }
            }
        }
    }

    if (showRemoveConfirmation) {
        AlertDialog(
            onDismissRequest = { showRemoveConfirmation = false },
            containerColor = colors.backgroundRaised,
            title = {
                Text(
                    text = "Delete the cleanup model?",
                    style = MuesliTypography.title3,
                    color = colors.textPrimary,
                )
            },
            text = {
                Text(
                    text = "Cleanup stops until you download it again.",
                    style = MuesliTypography.callout,
                    color = colors.textSecondary,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showRemoveConfirmation = false
                        scope.launch { resolvedStore.remove() }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.destructive,
                        contentColor = Color.White,
                    ),
                    shape = RoundedCornerShape(MuesliCorners.small),
                ) {
                    Text("Delete", style = MuesliTypography.captionMedium)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRemoveConfirmation = false }) {
                    Text("Cancel", style = MuesliTypography.captionMedium, color = colors.textSecondary)
                }
            },
        )
    }
}

@Composable
private fun CleanupInfoChip(
    text: String,
    tint: Color? = null,
) {
    val colors = MuesliTheme.colors
    val shape = RoundedCornerShape(6.dp)
    val bg = tint?.copy(alpha = 0.12f) ?: colors.surfacePrimary
    val border = tint?.copy(alpha = 0.30f) ?: colors.surfaceBorder
    Text(
        text = text,
        style = MuesliTypography.caption,
        color = tint ?: colors.textSecondary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .clip(shape)
            .background(bg, shape)
            .border(0.5.dp, border, shape)
            .padding(horizontal = MuesliSpacing.s8, vertical = 3.dp),
    )
}
