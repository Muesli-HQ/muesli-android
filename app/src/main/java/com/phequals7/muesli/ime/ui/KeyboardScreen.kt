package com.phequals7.muesli.ime.ui

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.inputmethodservice.InputMethodService
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.phequals7.muesli.MainActivity
import com.phequals7.muesli.R
import com.phequals7.muesli.ime.KeyboardController
import com.phequals7.muesli.ime.KeyboardState
import com.phequals7.muesli.theme.MuesliCorners
import com.phequals7.muesli.theme.MuesliSpacing
import com.phequals7.muesli.theme.MuesliTheme
import com.phequals7.muesli.theme.MuesliTypography
import com.phequals7.muesli.ui.components.MuesliInlineWaveform
import com.phequals7.muesli.ui.components.MuesliWaveformMode
import com.phequals7.muesli.ui.components.muesliPressable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Muesli dictation keyboard. Layout mirrors muesli-ios KeyboardRootView.swift:
 * grab handle pill, brand header with dismiss chevron, refined listening strip,
 * Cancel/Stop actions, punctuation row, utility row, and settings/globe/colon bar.
 */
@Composable
fun KeyboardScreen(
    controller: KeyboardController,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val state = controller.state
    val statusText = controller.statusText
    val partialText = controller.transcriptionText

    val colors = MuesliTheme.colors
    val isRecording = state == KeyboardState.RECORDING
    val isTranscribing = state == KeyboardState.TRANSCRIBING
    val isActive = isRecording || isTranscribing

    val statusColor = when {
        isRecording -> colors.recording
        isTranscribing -> colors.transcribing
        else -> colors.accent
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.backgroundDeep)
            .padding(horizontal = MuesliSpacing.s8, vertical = MuesliSpacing.s8),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(MuesliCorners.large))
                    .background(colors.backgroundRaised)
                    .border(0.5.dp, colors.surfaceBorder, RoundedCornerShape(MuesliCorners.large))
                    .padding(horizontal = MuesliSpacing.s12, vertical = MuesliSpacing.s8),
            ) {
                // Top grab handle pill (iOS KeyboardRootView parity)
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(bottom = 6.dp)
                        .size(width = 40.dp, height = 4.dp)
                        .clip(CircleShape)
                        .background(colors.textSecondary.copy(alpha = 0.55f)),
                )

                // Brand header: icon + wordmark + status + dismiss chevron
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.ic_muesli_logo),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(26.dp)
                            .clip(RoundedCornerShape(7.dp)),
                    )
                    Text(
                        text = "muesli",
                        style = MuesliTypography.title3.copy(fontWeight = FontWeight.Bold),
                        color = colors.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    if (!isActive) {
                        Text(
                            text = statusText,
                            style = MuesliTypography.caption,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    // Dismiss keyboard chevron button
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(34.dp)
                            .muesliPressable(scale = 0.92f)
                            .clip(RoundedCornerShape(MuesliCorners.medium))
                            .background(colors.surfacePrimary.copy(alpha = 0.85f))
                            .border(0.5.dp, colors.surfaceBorder, RoundedCornerShape(MuesliCorners.medium))
                            .clickable { context.findInputMethodService()?.requestHideSelf(0) },
                    ) {
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowDown,
                            contentDescription = "Dismiss keyboard",
                            tint = colors.textPrimary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                // Refined active waveform strip (status dot/spinner + label + waveform)
                if (isActive) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = MuesliSpacing.s8)
                            .clip(RoundedCornerShape(14.dp))
                            .background(colors.surfacePrimary.copy(alpha = 0.40f))
                            .border(0.5.dp, statusColor.copy(alpha = 0.24f), RoundedCornerShape(14.dp))
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.widthIn(min = 84.dp),
                        ) {
                            if (isTranscribing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(12.dp),
                                    strokeWidth = 1.8.dp,
                                    color = statusColor,
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(statusColor),
                                )
                            }
                            Text(
                                text = if (isRecording) "Listening" else "Transcribing",
                                style = MuesliTypography.captionMedium,
                                color = statusColor,
                                maxLines = 1,
                            )
                        }
                        MuesliInlineWaveform(
                            mode = if (isRecording) MuesliWaveformMode.Level else MuesliWaveformMode.Waiting,
                            color = statusColor,
                            level = if (isRecording) controller.inputLevel else null,
                            barCount = 34,
                            modifier = Modifier
                                .weight(1f)
                                .height(28.dp),
                        )
                    }
                }

                // Real-time partial results
                AnimatedVisibility(visible = partialText.isNotEmpty()) {
                    Text(
                        text = partialText,
                        style = MuesliTypography.callout,
                        color = colors.textPrimary,
                        modifier = Modifier
                            .padding(top = MuesliSpacing.s8)
                            .fillMaxWidth(),
                    )
                }

                Spacer(modifier = Modifier.height(MuesliSpacing.s8))

                // Primary actions: Cancel + Stop while recording, Start Dictation otherwise
                if (isRecording) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .muesliPressable(scale = 0.96f)
                                .clip(RoundedCornerShape(MuesliCorners.medium))
                                .background(colors.destructive.copy(alpha = 0.12f))
                                .border(0.5.dp, colors.destructive.copy(alpha = 0.28f), RoundedCornerShape(MuesliCorners.medium))
                                .clickable { controller.cancelDictation() },
                        ) {
                            Text("Cancel", style = MuesliTypography.headline, color = colors.destructive)
                        }
                        Row(
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .muesliPressable(scale = 0.96f)
                                .clip(RoundedCornerShape(MuesliCorners.medium))
                                .background(colors.destructive)
                                .clickable { controller.stopDictation() },
                        ) {
                            Icon(
                                imageVector = Icons.Default.Stop,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Stop", style = MuesliTypography.headline, color = Color.White)
                        }
                    }
                } else {
                    val enabled = !isTranscribing
                    val bg = if (enabled) statusColor else colors.surfacePrimary
                    val fg = if (enabled) colors.onAccent else colors.textTertiary
                    Row(
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                            .then(if (enabled) Modifier.muesliPressable(scale = 0.97f) else Modifier)
                            .clip(RoundedCornerShape(MuesliCorners.medium))
                            .background(bg)
                            .clickable(enabled = enabled) {
                                if (state == KeyboardState.IDLE || state == KeyboardState.ERROR || state == KeyboardState.FINISHED) {
                                    controller.startDictation()
                                }
                            },
                    ) {
                        Icon(
                            imageVector = Icons.Default.Mic,
                            contentDescription = null,
                            tint = fg,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(MuesliSpacing.s8))
                        Text(
                            text = if (isTranscribing) "Transcribing…" else "Start Dictation",
                            style = MuesliTypography.headline,
                            color = fg,
                        )
                    }
                }
            }

            // Punctuation row: . , ? ! ' backspace
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                listOf(".", ",", "?", "!", "'").forEach { mark ->
                    KeyboardKey(
                        title = mark,
                        onClick = { controller.insertPunctuation(mark) },
                        modifier = Modifier.weight(1f),
                    )
                }
                KeyboardKey(
                    title = "⌫",
                    onClick = { controller.backspace() },
                    modifier = Modifier.weight(1f),
                    repeatable = true,
                )
            }

            // Utility row: Clear Last / space / return
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                KeyboardKey(
                    title = "Clear Last",
                    onClick = { controller.clearLastInserted() },
                    modifier = Modifier.weight(1f),
                )
                KeyboardKey(
                    title = "space",
                    onClick = { controller.insertSpace() },
                    modifier = Modifier.weight(1.2f),
                    repeatable = true,
                )
                KeyboardKey(
                    title = "return ↵",
                    onClick = { controller.insertReturn() },
                    modifier = Modifier.weight(1f),
                )
            }

            // System helper row (iOS parity): settings launcher, globe switcher, subtle hint, ':' key
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                KeyboardIconKey(
                    icon = Icons.Default.Settings,
                    contentDescription = "Open Muesli settings",
                    onClick = {
                        val intent = Intent(context, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        runCatching { context.startActivity(intent) }
                    },
                )
                KeyboardIconKey(
                    icon = Icons.Default.Public,
                    contentDescription = "Switch keyboard",
                    onClick = { controller.switchKeyboard() },
                )
                Text(
                    "dictation-only · switch for QWERTY",
                    style = MuesliTypography.caption,
                    color = colors.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = MuesliSpacing.s4),
                )
                KeyboardKey(
                    title = ":",
                    onClick = { controller.insertPunctuation(":") },
                    modifier = Modifier.width(52.dp),
                )
            }
        }
    }
}

@Composable
private fun KeyboardIconKey(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MuesliTheme.colors
    val shape = RoundedCornerShape(MuesliCorners.small)
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(width = 48.dp, height = 40.dp)
            .muesliPressable(scale = 0.94f)
            .clip(shape)
            .background(colors.surfacePrimary, shape)
            .border(0.5.dp, colors.surfaceBorder, shape)
            .clickable(onClick = onClick),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = colors.textSecondary,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun KeyboardKey(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    repeatable: Boolean = false,
) {
    val colors = MuesliTheme.colors
    val shape = RoundedCornerShape(MuesliCorners.small)
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .height(40.dp)
            .muesliPressable(scale = 0.96f)
            .clip(shape)
            .background(colors.surfacePrimary, shape)
            .border(0.5.dp, colors.surfaceBorder, shape)
            .then(
                if (repeatable) {
                    Modifier.repeatableClickable(onClick = onClick)
                } else {
                    Modifier.clickable { onClick() }
                },
            ),
    ) {
        Text(
            text = title,
            style = MuesliTypography.captionMedium,
            color = colors.textPrimary,
            maxLines = 1,
        )
    }
}

private tailrec fun Context.findInputMethodService(): InputMethodService? = when (this) {
    is InputMethodService -> this
    is ContextWrapper -> baseContext.findInputMethodService()
    else -> null
}

/**
 * Fires [onClick] immediately, then repeats after a 400 ms hold at ~16/s,
 * matching how backspace/space behave on system keyboards.
 */
private fun Modifier.repeatableClickable(
    initialDelayMs: Long = 400,
    repeatDelayMs: Long = 60,
    onClick: () -> Unit,
): Modifier = composed {
    val scope = rememberCoroutineScope()
    pointerInput(Unit) {
        detectTapGestures(
            onPress = {
                onClick()
                val repeatJob = scope.launch {
                    delay(initialDelayMs)
                    while (true) {
                        onClick()
                        delay(repeatDelayMs)
                    }
                }
                tryAwaitRelease()
                repeatJob.cancel()
            },
        )
    }
}
