package com.phequals7.muesli.ui.notepad

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Subject
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.phequals7.muesli.data.SharedStore
import com.phequals7.muesli.data.entity.RecordingSession
import com.phequals7.muesli.model.SpeechModels
import com.phequals7.muesli.theme.MuesliCorners
import com.phequals7.muesli.theme.MuesliSpacing
import com.phequals7.muesli.theme.MuesliTheme
import com.phequals7.muesli.theme.MuesliTypography
import com.phequals7.muesli.ui.components.MuesliGlassIconButton
import com.phequals7.muesli.ui.components.MuesliInlineWaveform
import com.phequals7.muesli.ui.components.MuesliPrimaryButton
import com.phequals7.muesli.ui.components.MuesliSurfaceCard
import com.phequals7.muesli.ui.components.MuesliWaveformMode
import com.phequals7.muesli.ui.components.muesliPressable
import com.phequals7.muesli.ui.dashboard.meetings.MeetingAudioPlayer
import com.phequals7.muesli.voicenotes.VoiceNoteAudioManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

private const val SCRATCHPAD_SAVE_DEBOUNCE_MS = 450L
private val LONG_NOTE_PRESET_SECONDS = listOf(30, 60, 90, 120)
private const val LONG_NOTE_MIN_SECONDS = 30
private const val LONG_NOTE_MAX_SECONDS = 600
private const val LONG_NOTE_STEP_SECONDS = 15

/**
 * Full-screen Long Voice Note experience, ported from muesli-ios `LongVoiceNoteView`.
 *
 * Shows live waveform + editable scratchpad during active recording, and transitions to
 * failure recovery / completed transcript / saved audio playback + re-transcribe when finished.
 */
@Composable
fun LongVoiceNoteScreen(
    store: SharedStore,
    sessionId: String,
    activeElapsedSeconds: Int = 0,
    activeLevel: Float = 0f,
    isActivelyRecording: Boolean = false,
    onStopRecording: () -> Unit = {},
    onDiscardRecording: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val colors = MuesliTheme.colors
    val scrollState = rememberScrollState()

    val retranscribingIds by VoiceNoteAudioManager.retranscribingIds.collectAsState()
    val errorsBySessionId by VoiceNoteAudioManager.errorsBySessionId.collectAsState()
    val isRetranscribing = sessionId in retranscribingIds
    val reprocessError = errorsBySessionId[sessionId]

    var session by remember(sessionId) { mutableStateOf<RecordingSession?>(null) }
    var transcriptText by remember(sessionId) { mutableStateOf("") }
    var scratchpadText by remember(sessionId) { mutableStateOf("") }
    var hasLoadedInitial by remember(sessionId) { mutableStateOf(false) }
    var saveJob by remember(sessionId) { mutableStateOf<Job?>(null) }

    var showDiscardConfirm by remember { mutableStateOf(false) }
    var showDeleteAudioConfirm by remember { mutableStateOf(false) }
    var showRetranscribeConfirm by remember { mutableStateOf(false) }

    val selectedModel = remember { SpeechModels.selected(context) }
    val audioFile = remember(session?.audioFileName, session?.updatedAt) {
        session?.let { VoiceNoteAudioManager.audioFileFor(context, it) }
    }
    val hasDurableAudio = audioFile != null
    val hasAudioReference = session?.audioFileName != null

    val elapsedSeconds = remember(isActivelyRecording, activeElapsedSeconds, session, audioFile) {
        if (isActivelyRecording) {
            activeElapsedSeconds.coerceAtLeast(0)
        } else {
            val s = session
            val fromBounds = if (s?.startedAt != null && s.endedAt != null && s.endedAt > s.startedAt) {
                ((s.endedAt - s.startedAt) / 1000L).toInt()
            } else {
                0
            }
            if (fromBounds > 0) fromBounds else ((audioFile?.let { VoiceNoteAudioManager.wavDurationMs(it) } ?: 0L) / 1000L).toInt()
        }
    }

    val statusCopy = remember(isActivelyRecording, session?.phase, hasDurableAudio, hasAudioReference) {
        if (isActivelyRecording) {
            "Audio saved locally"
        } else {
            when (session?.phase) {
                "recording" -> "Recovered recording"
                "transcriptionQueued" -> "Waiting to transcribe"
                "transcribing" -> "Transcribing"
                "completed" -> "Transcript ready"
                "failed" -> when {
                    hasDurableAudio -> "Audio saved locally"
                    hasAudioReference -> "Audio needs recovery"
                    else -> "Audio unavailable"
                }
                "cancelled" -> "Cancelled"
                null -> "Loading voice note"
                else -> "Ready"
            }
        }
    }

    val statusColor = when {
        session?.phase == "failed" && !isActivelyRecording -> colors.destructive
        isActivelyRecording || session?.phase == "completed" -> colors.success
        else -> colors.accent
    }

    suspend fun refreshSession() {
        val loaded = store.getRecordingSessionById(sessionId)
        session = loaded
        val tr = store.getTranscriptForSession(sessionId)?.text
            ?: store.getDictationResultBySessionId(sessionId)?.text
            ?: ""
        transcriptText = tr
        if (!hasLoadedInitial) {
            scratchpadText = loaded?.scratchpadText.orEmpty()
            hasLoadedInitial = true
        }
    }

    suspend fun persistScratchpadNow(text: String) {
        val existing = store.getRecordingSessionById(sessionId) ?: return
        if (existing.scratchpadText == text) return
        val updated = existing.copy(
            scratchpadText = text,
            isLongForm = true,
            updatedAt = System.currentTimeMillis(),
        )
        store.updateRecordingSession(updated)
        session = updated
    }

    fun scheduleScratchpadSave(text: String) {
        if (!hasLoadedInitial) return
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(SCRATCHPAD_SAVE_DEBOUNCE_MS)
            persistScratchpadNow(text)
        }
    }

    fun flushScratchpad() {
        saveJob?.cancel()
        saveJob = null
        if (!hasLoadedInitial) return
        val snapshot = scratchpadText
        scope.launch { persistScratchpadNow(snapshot) }
    }

    LaunchedEffect(sessionId) {
        refreshSession()
    }

    LaunchedEffect(isRetranscribing) {
        if (!isRetranscribing && hasLoadedInitial) {
            refreshSession()
        }
    }

    BackHandler {
        if (isActivelyRecording) {
            showDiscardConfirm = true
        } else {
            flushScratchpad()
            onDismiss()
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                flushScratchpad()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            saveJob?.cancel()
            if (hasLoadedInitial) {
                val snapshot = scratchpadText
                CoroutineScope(Dispatchers.IO).launch {
                    runCatching {
                        val existing = store.getRecordingSessionById(sessionId) ?: return@runCatching
                        if (existing.scratchpadText != snapshot) {
                            store.updateRecordingSession(
                                existing.copy(
                                    scratchpadText = snapshot,
                                    isLongForm = true,
                                    updatedAt = System.currentTimeMillis(),
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.backgroundBase)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(horizontal = MuesliSpacing.s20)
                .padding(
                    top = MuesliSpacing.s16,
                    bottom = if (isActivelyRecording) 108.dp else 40.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s16),
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s4),
                ) {
                    Text(
                        text = "Long Voice Note",
                        style = MuesliTypography.title2,
                        color = colors.textPrimary,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(statusColor),
                        )
                        Text(
                            text = statusCopy,
                            style = MuesliTypography.captionMedium,
                            color = statusColor,
                        )
                    }
                    Text(
                        text = formatPaddedMmSs(elapsedSeconds),
                        style = MuesliTypography.title3.copy(
                            fontFamily = FontFamily.Monospace,
                            fontFeatureSettings = "tnum",
                        ),
                        color = if (isActivelyRecording) colors.textPrimary else colors.textSecondary,
                        modifier = Modifier.padding(top = MuesliSpacing.s4),
                    )
                }

                if (isActivelyRecording) {
                    MuesliGlassIconButton(
                        onClick = { showDiscardConfirm = true },
                        tint = colors.destructive,
                        contentDescription = "Discard voice note",
                    ) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = null,
                            tint = colors.destructive,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                } else {
                    TextButton(
                        onClick = {
                            flushScratchpad()
                            onDismiss()
                        },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 64.dp, minHeight = 44.dp)
                            .clip(CircleShape)
                            .background(colors.accent.copy(alpha = 0.12f), CircleShape)
                            .border(0.5.dp, colors.surfaceBorder, CircleShape),
                    ) {
                        Text(
                            text = "Done",
                            style = MuesliTypography.headline,
                            color = colors.accent,
                        )
                    }
                }
            }

            if (isActivelyRecording) {
                // Live waveform card
                MuesliSurfaceCard(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = MuesliCorners.medium,
                ) {
                    MuesliInlineWaveform(
                        mode = MuesliWaveformMode.Level,
                        color = colors.accent,
                        level = activeLevel,
                        isActive = true,
                        barCount = 44,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(96.dp)
                            .padding(MuesliSpacing.s16)
                            .semantics { contentDescription = "Live audio waveform" },
                    )
                }

                ScratchpadCard(
                    text = scratchpadText,
                    minHeight = 210.dp,
                    onTextChange = {
                        scratchpadText = it
                        scheduleScratchpadSave(it)
                    },
                )
            } else {
                // Failure recovery panel
                if (session?.phase == "failed") {
                    MuesliSurfaceCard(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = MuesliCorners.medium,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(MuesliSpacing.s16),
                            verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                        ) {
                            Text(
                                text = if (hasDurableAudio) "Transcription failed" else "Recovery unavailable",
                                style = MuesliTypography.headline,
                                color = colors.textPrimary,
                            )
                            val errorMsg = reprocessError ?: session?.errorMessage
                            if (!errorMsg.isNullOrBlank()) {
                                Text(
                                    text = errorMsg,
                                    style = MuesliTypography.callout,
                                    color = colors.textSecondary,
                                )
                            }
                            if (!hasDurableAudio && hasAudioReference) {
                                Text(
                                    text = "A durable audio file is not available, so this transcription cannot be retried safely.",
                                    style = MuesliTypography.callout,
                                    color = colors.textSecondary,
                                )
                            }
                            if (hasDurableAudio) {
                                MuesliPrimaryButton(
                                    onClick = {
                                        scope.launch {
                                            VoiceNoteAudioManager.retranscribe(context, sessionId, store)
                                            refreshSession()
                                        }
                                    },
                                    enabled = !isRetranscribing,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    if (isRetranscribing) {
                                        CircularProgressIndicator(
                                            color = colors.onAccent,
                                            strokeWidth = 2.dp,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(Modifier.width(MuesliSpacing.s8))
                                        Text("Retrying\u2026", style = MuesliTypography.headline)
                                    } else {
                                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(MuesliSpacing.s8))
                                        Text("Retry Transcript", style = MuesliTypography.headline)
                                    }
                                }
                            }
                            if (hasAudioReference || hasDurableAudio) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                                ) {
                                    val chipShape = RoundedCornerShape(MuesliCorners.small)
                                    Row(
                                        modifier = Modifier
                                            .weight(1f)
                                            .defaultMinSize(minHeight = 44.dp)
                                            .clip(chipShape)
                                            .background(colors.accent.copy(alpha = 0.10f), chipShape)
                                            .border(0.5.dp, colors.surfaceBorder, chipShape)
                                            .clickable {
                                                scope.launch {
                                                    session?.let { s ->
                                                        val updated = s.copy(
                                                            keepsAudioRecording = true,
                                                            updatedAt = System.currentTimeMillis(),
                                                        )
                                                        store.updateRecordingSession(updated)
                                                        session = updated
                                                        Toast.makeText(context, "Saved audio kept", Toast.LENGTH_SHORT).show()
                                                    }
                                                }
                                            },
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.Center,
                                    ) {
                                        Icon(Icons.Default.PushPin, contentDescription = null, tint = colors.accent, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Keep Audio", style = MuesliTypography.captionMedium, color = colors.accent)
                                    }
                                    Row(
                                        modifier = Modifier
                                            .weight(1f)
                                            .defaultMinSize(minHeight = 44.dp)
                                            .clip(chipShape)
                                            .background(colors.destructive.copy(alpha = 0.10f), chipShape)
                                            .border(0.5.dp, colors.destructive.copy(alpha = 0.25f), chipShape)
                                            .clickable { showDeleteAudioConfirm = true },
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.Center,
                                    ) {
                                        Icon(Icons.Default.Delete, contentDescription = null, tint = colors.destructive, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Delete Audio", style = MuesliTypography.captionMedium, color = colors.destructive)
                                    }
                                }
                            }
                        }
                    }
                }

                // Completed Transcript card
                if (session?.phase == "completed" && transcriptText.isNotBlank()) {
                    MuesliSurfaceCard(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = MuesliCorners.medium,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(MuesliSpacing.s16),
                            verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.Subject,
                                    contentDescription = null,
                                    tint = colors.accent,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = "Transcript",
                                    style = MuesliTypography.headline,
                                    color = colors.textPrimary,
                                )
                            }
                            SelectionContainer {
                                Text(
                                    text = transcriptText,
                                    style = MuesliTypography.body,
                                    color = colors.textPrimary,
                                )
                            }
                        }
                    }
                }

                // Editable Scratchpad card
                ScratchpadCard(
                    text = scratchpadText,
                    minHeight = 130.dp,
                    onTextChange = {
                        scratchpadText = it
                        scheduleScratchpadSave(it)
                    },
                )

                // Saved Audio card
                if (audioFile != null) {
                    MuesliSurfaceCard(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = MuesliCorners.medium,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(MuesliSpacing.s16),
                            verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                        ) {
                            Text(
                                text = "Saved Audio",
                                style = MuesliTypography.headline,
                                color = colors.textPrimary,
                            )
                            MeetingAudioPlayer(audioFile = audioFile)

                            if (isRetranscribing) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                                ) {
                                    CircularProgressIndicator(
                                        color = colors.accent,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = "Re-transcribing with ${selectedModel.shortName}\u2026",
                                        style = MuesliTypography.captionMedium,
                                        color = colors.textSecondary,
                                    )
                                }
                            }

                            if (!reprocessError.isNullOrBlank()) {
                                Text(
                                    text = reprocessError,
                                    style = MuesliTypography.caption,
                                    color = colors.destructive,
                                )
                            }

                            if (session?.phase == "completed") {
                                val buttonShape = RoundedCornerShape(MuesliCorners.medium)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(44.dp)
                                        .muesliPressable(scale = 0.97f)
                                        .alpha(if (isRetranscribing) 0.55f else 1f)
                                        .clip(buttonShape)
                                        .background(colors.accent.copy(alpha = 0.12f), buttonShape)
                                        .border(0.5.dp, colors.surfaceBorder, buttonShape)
                                        .clickable(
                                            enabled = !isRetranscribing,
                                            role = Role.Button,
                                            onClick = { showRetranscribeConfirm = true },
                                        ),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.GraphicEq,
                                        contentDescription = null,
                                        tint = colors.accent,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(MuesliSpacing.s8))
                                    Text(
                                        text = "Re-transcribe",
                                        style = MuesliTypography.headline,
                                        color = colors.accent,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Sticky bottom Stop Recording bar
        if (isActivelyRecording) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(colors.backgroundBase.copy(alpha = 0.92f))
                    .border(0.5.dp, colors.surfaceBorder)
                    .padding(horizontal = MuesliSpacing.s20, vertical = MuesliSpacing.s12),
            ) {
                MuesliPrimaryButton(
                    onClick = {
                        flushScratchpad()
                        onStopRecording()
                    },
                    containerColor = colors.accent,
                    contentColor = colors.onAccent,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp),
                ) {
                    Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(MuesliSpacing.s8))
                    Text("Stop Recording", style = MuesliTypography.headline)
                }
            }
        }
    }

    if (showDiscardConfirm) {
        AlertDialog(
            onDismissRequest = { showDiscardConfirm = false },
            containerColor = colors.backgroundRaised,
            title = { Text("Discard this voice note?", style = MuesliTypography.title3, color = colors.textPrimary) },
            text = {
                Text(
                    "The recording, saved audio, and scratchpad will be deleted.",
                    style = MuesliTypography.callout,
                    color = colors.textSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDiscardConfirm = false
                        saveJob?.cancel()
                        onDiscardRecording()
                    },
                ) {
                    Text("Discard Voice Note", color = colors.destructive, style = MuesliTypography.headline)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardConfirm = false }) {
                    Text("Keep Recording", color = colors.textPrimary, style = MuesliTypography.callout)
                }
            },
        )
    }

    if (showDeleteAudioConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteAudioConfirm = false },
            containerColor = colors.backgroundRaised,
            title = { Text("Delete saved audio?", style = MuesliTypography.title3, color = colors.textPrimary) },
            text = {
                Text(
                    "The transcript and scratchpad will remain, but this audio cannot be recovered.",
                    style = MuesliTypography.callout,
                    color = colors.textSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteAudioConfirm = false
                        scope.launch {
                            session?.let { current ->
                                VoiceNoteAudioManager.deleteAudio(context, current, store)
                                refreshSession()
                                Toast.makeText(context, "Saved audio deleted", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                ) {
                    Text("Delete Audio", color = colors.destructive, style = MuesliTypography.headline)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteAudioConfirm = false }) {
                    Text("Cancel", color = colors.textPrimary, style = MuesliTypography.callout)
                }
            },
        )
    }

    if (showRetranscribeConfirm) {
        AlertDialog(
            onDismissRequest = { showRetranscribeConfirm = false },
            containerColor = colors.backgroundRaised,
            title = {
                Text(
                    "Re-transcribe with ${selectedModel.shortName}?",
                    style = MuesliTypography.title3,
                    color = colors.textPrimary,
                )
            },
            text = {
                Text(
                    "Replaces the current transcript from the saved recording. Your scratchpad and saved audio stay in place.",
                    style = MuesliTypography.callout,
                    color = colors.textSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRetranscribeConfirm = false
                        scope.launch {
                            VoiceNoteAudioManager.retranscribe(context, sessionId, store)
                            refreshSession()
                        }
                    },
                ) {
                    Text("Re-transcribe", color = colors.accent, style = MuesliTypography.headline)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRetranscribeConfirm = false }) {
                    Text("Cancel", color = colors.textPrimary, style = MuesliTypography.callout)
                }
            },
        )
    }
}

@Composable
private fun ScratchpadCard(
    text: String,
    minHeight: androidx.compose.ui.unit.Dp,
    onTextChange: (String) -> Unit,
) {
    val colors = MuesliTheme.colors
    MuesliSurfaceCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = MuesliCorners.medium,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(MuesliSpacing.s16),
            verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
            ) {
                Icon(
                    imageVector = Icons.Default.EditNote,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "Scratchpad",
                    style = MuesliTypography.headline,
                    color = colors.textPrimary,
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = minHeight)
                    .clip(RoundedCornerShape(MuesliCorners.small))
                    .background(colors.backgroundBase.copy(alpha = 0.72f))
                    .padding(MuesliSpacing.s12),
            ) {
                if (text.isEmpty()) {
                    Text(
                        text = "Add notes while speaking\u2026",
                        style = MuesliTypography.body,
                        color = colors.textTertiary,
                    )
                }
                BasicTextField(
                    value = text,
                    onValueChange = onTextChange,
                    textStyle = MuesliTypography.body.copy(color = colors.textPrimary),
                    cursorBrush = SolidColor(colors.accent),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = minHeight - 24.dp)
                        .semantics { contentDescription = "Voice note scratchpad" },
                )
            }
        }
    }
}

/**
 * Self-contained settings row for `SettingsTab -> Voice Notes`.
 * Provides the Long Voice Note Mode toggle, threshold preset dropdown (`30s / 1m / 90s / 2m`),
 * and fine-grained stepper clamped to `30..600s`.
 */
@Composable
fun LongVoiceNoteSettingsRow(
    store: SharedStore,
    modifier: Modifier = Modifier,
) {
    val colors = MuesliTheme.colors
    var enabled by remember { mutableStateOf(store.longVoiceNoteModeEnabled) }
    var thresholdSeconds by remember { mutableIntStateOf(store.longVoiceNoteThresholdSeconds) }
    var showPresets by remember { mutableStateOf(false) }

    fun updateThreshold(seconds: Int) {
        val clamped = seconds.coerceIn(LONG_NOTE_MIN_SECONDS, LONG_NOTE_MAX_SECONDS)
        thresholdSeconds = clamped
        store.longVoiceNoteThresholdSeconds = clamped
    }

    MuesliSurfaceCard(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(MuesliSpacing.s16),
            verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
            ) {
                Icon(
                    imageVector = Icons.Default.Timer,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(20.dp),
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Long Voice Note Mode",
                        style = MuesliTypography.headline,
                        color = colors.textPrimary,
                    )
                    Text(
                        text = "Open a full-screen scratchpad and local recovery view for longer recordings.",
                        style = MuesliTypography.caption,
                        color = colors.textSecondary,
                    )
                }
                Switch(
                    checked = enabled,
                    onCheckedChange = {
                        enabled = it
                        store.longVoiceNoteModeEnabled = it
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = colors.onAccent,
                        checkedTrackColor = colors.accent,
                        uncheckedThumbColor = colors.textSecondary,
                        uncheckedTrackColor = colors.surfacePrimary,
                        uncheckedBorderColor = colors.surfaceBorder,
                    ),
                )
            }

            if (enabled) {
                HorizontalDivider(thickness = 0.5.dp, color = colors.surfaceBorder)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Switch after",
                            style = MuesliTypography.callout,
                            color = colors.textPrimary,
                        )
                        Text(
                            text = "30s to 10m",
                            style = MuesliTypography.caption,
                            color = colors.textTertiary,
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                    ) {
                        // Preset dropdown chip
                        Box {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(MuesliCorners.small))
                                    .background(colors.surfacePrimary)
                                    .border(0.5.dp, colors.surfaceBorder, RoundedCornerShape(MuesliCorners.small))
                                    .clickable { showPresets = true }
                                    .padding(horizontal = MuesliSpacing.s12, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = formatThresholdLabel(thresholdSeconds),
                                    style = MuesliTypography.captionMedium,
                                    color = colors.textPrimary,
                                )
                                Icon(
                                    imageVector = Icons.Default.KeyboardArrowDown,
                                    contentDescription = "Threshold presets",
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            DropdownMenu(
                                expanded = showPresets,
                                onDismissRequest = { showPresets = false },
                                containerColor = colors.backgroundRaised,
                            ) {
                                LONG_NOTE_PRESET_SECONDS.forEach { preset ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = formatThresholdLabel(preset),
                                                style = MuesliTypography.callout,
                                                color = if (preset == thresholdSeconds) colors.accent else colors.textPrimary,
                                            )
                                        },
                                        onClick = {
                                            showPresets = false
                                            updateThreshold(preset)
                                        },
                                    )
                                }
                            }
                        }

                        // Stepper buttons
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(MuesliCorners.small))
                                .background(colors.surfacePrimary)
                                .border(0.5.dp, colors.surfaceBorder, RoundedCornerShape(MuesliCorners.small)),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clickable(enabled = thresholdSeconds > LONG_NOTE_MIN_SECONDS) {
                                        updateThreshold(thresholdSeconds - LONG_NOTE_STEP_SECONDS)
                                    }
                                    .semantics { contentDescription = "Decrease threshold" },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Remove,
                                    contentDescription = null,
                                    tint = if (thresholdSeconds > LONG_NOTE_MIN_SECONDS) colors.textPrimary else colors.textTertiary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .width(0.5.dp)
                                    .height(20.dp)
                                    .background(colors.surfaceBorder),
                            )
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clickable(enabled = thresholdSeconds < LONG_NOTE_MAX_SECONDS) {
                                        updateThreshold(thresholdSeconds + LONG_NOTE_STEP_SECONDS)
                                    }
                                    .semantics { contentDescription = "Increase threshold" },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Add,
                                    contentDescription = null,
                                    tint = if (thresholdSeconds < LONG_NOTE_MAX_SECONDS) colors.textPrimary else colors.textTertiary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatPaddedMmSs(totalSeconds: Int): String {
    val safe = totalSeconds.coerceAtLeast(0)
    return String.format(Locale.US, "%02d:%02d", safe / 60, safe % 60)
}

private fun formatThresholdLabel(seconds: Int): String = when {
    seconds % 60 == 0 -> "${seconds / 60}m"
    else -> "${seconds}s"
}
