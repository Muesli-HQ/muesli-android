package com.phequals7.muesli.ui.dashboard.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.phequals7.muesli.R
import com.phequals7.muesli.cleanup.CleanupDeviceCompatibility
import com.phequals7.muesli.cleanup.CleanupModelStore
import com.phequals7.muesli.theme.MuesliCorners
import com.phequals7.muesli.theme.MuesliSpacing
import com.phequals7.muesli.theme.MuesliTheme
import com.phequals7.muesli.theme.MuesliTypography
import com.phequals7.muesli.ui.components.MuesliSurfaceCard
import kotlinx.coroutines.launch

/**
 * Settings card for the optional on-device cleanup model, laid out to match
 * iOS `CleanupModelCard.swift` and the dictation model cards.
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
                // Header row: logo + title/size + description + optional Downloaded badge
                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.ic_muesli_logo),
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(10.dp)),
                    )

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s4),
                    ) {
                        Text(
                            text = buildAnnotatedString {
                                withStyle(MuesliTypography.headline.copy(color = colors.textPrimary).toSpanStyle()) {
                                    append(release.name)
                                }
                                withStyle(MuesliTypography.caption.copy(color = colors.textTertiary).toSpanStyle()) {
                                    append("  ${CleanupDeviceCompatibility.formatBytes(release.totalBytes)}")
                                }
                            },
                        )
                        Text(
                            text = "Runs on this phone. Your words aren't sent anywhere to be cleaned.",
                            style = MuesliTypography.caption,
                            color = colors.textSecondary,
                        )
                    }

                    if (state is CleanupModelStore.State.Ready) {
                        Text(
                            text = "Downloaded",
                            style = MuesliTypography.captionMedium,
                            color = colors.success,
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(colors.success.copy(alpha = 0.15f))
                                .padding(horizontal = MuesliSpacing.s8, vertical = 3.dp),
                        )
                    }
                }

                // Metadata
                Text(
                    text = release.languagesNote,
                    style = MuesliTypography.caption,
                    color = colors.textSecondary,
                )
                Text(
                    text = "License: ${release.license}",
                    style = MuesliTypography.caption,
                    color = colors.textTertiary,
                )

                // State-driven controls
                when (val current = state) {
                    is CleanupModelStore.State.NotDownloaded -> {
                        ModelCardButton(
                            label = "Download",
                            icon = Icons.Default.CloudDownload,
                            onClick = { resolvedStore.download() },
                        )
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
                                    style = MuesliTypography.caption.copy(fontFeatureSettings = "tnum"),
                                    color = colors.textSecondary,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(
                                    onClick = { resolvedStore.cancelDownload() },
                                    modifier = Modifier.heightIn(min = 44.dp),
                                ) {
                                    Text(
                                        text = "Cancel",
                                        style = MuesliTypography.caption,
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
                        ModelCardDeleteButton(
                            modelName = release.name,
                            onClick = { showRemoveConfirmation = true },
                        )
                    }

                    is CleanupModelStore.State.Failed -> {
                        Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s8)) {
                            Text(
                                text = current.message,
                                style = MuesliTypography.caption,
                                color = colors.destructive,
                            )
                            ModelCardButton(
                                label = "Try again",
                                icon = Icons.Default.Refresh,
                                onClick = { resolvedStore.download() },
                            )
                        }
                    }

                    is CleanupModelStore.State.Unsupported -> {
                        Text(
                            text = if (current.isRamLimited) {
                                "Requires at least 5.5 GB of RAM."
                            } else {
                                "Coming soon on Android."
                            },
                            style = MuesliTypography.caption,
                            color = colors.textTertiary,
                        )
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
