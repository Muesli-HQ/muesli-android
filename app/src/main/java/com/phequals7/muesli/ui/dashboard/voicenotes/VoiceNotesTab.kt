package com.phequals7.muesli.ui.dashboard.voicenotes

import androidx.activity.compose.BackHandler
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.provider.Settings
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.phequals7.muesli.audio.AudioInputRouteManager
import com.phequals7.muesli.data.SharedStore
import com.phequals7.muesli.data.entity.DictationResult
import com.phequals7.muesli.data.entity.RecordingSession
import com.phequals7.muesli.engine.SherpaRecognizerHolder
import com.phequals7.muesli.model.ModelDownloadService
import com.phequals7.muesli.model.ModelManager
import com.phequals7.muesli.model.SpeechModels
import com.phequals7.muesli.theme.LocalMuesliBottomBarClearance
import com.phequals7.muesli.theme.MuesliCorners
import com.phequals7.muesli.theme.MuesliSpacing
import com.phequals7.muesli.theme.MuesliTheme
import com.phequals7.muesli.theme.MuesliTypography
import com.phequals7.muesli.theme.NunitoSansFontFamily
import com.phequals7.muesli.ui.components.MuesliElapsedBadge
import com.phequals7.muesli.ui.components.MuesliHaptics
import com.phequals7.muesli.ui.components.MuesliInlineWaveform
import com.phequals7.muesli.ui.components.MuesliPrimaryButton
import com.phequals7.muesli.ui.components.MuesliWaveformMode
import com.phequals7.muesli.ui.components.ModelReadinessBanner
import com.phequals7.muesli.ui.components.muesliPressable
import com.phequals7.muesli.ui.components.rememberSelectedSpeechModel
import com.phequals7.muesli.voicenotes.VoiceNoteAudioManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class CaptureMode(val title: String) {
    QUICK_NOTE("Quick Note"),
    NOTEPAD("Notepad"),
}

/**
 * Voice Notes home — port of the muesli-ios main screen (DictationView):
 * flat raised stats row, hero recorder card with Quick Note / Notepad mode
 * switcher, inline model + microphone capsules, smooth idle/recording controls,
 * and recent voice notes with expandable 4-line previews.
 */
@Composable
fun VoiceNotesTab(
    store: SharedStore,
    onNavigateToSettings: () -> Unit,
    onOpenInsights: () -> Unit = {},
    onStartNotepad: (() -> Unit)? = null,
    initialDictationId: String? = null,
    onInitialDictationConsumed: () -> Unit = {},
) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val colors = MuesliTheme.colors
    val bottomClearance = LocalMuesliBottomBarClearance.current

    var dictationsList by remember { mutableStateOf(emptyList<DictationResult>()) }
    var sessionsList by remember { mutableStateOf(emptyList<RecordingSession>()) }

    // Capture mode & model selection state
    var captureMode by remember { mutableStateOf(CaptureMode.QUICK_NOTE) }
    val selectedModel = rememberSelectedSpeechModel(store)
    val downloadStates by ModelDownloadService.states.collectAsState()
    val selectedDownloadState = downloadStates[selectedModel.id]
    val isSelectedModelReady = remember(selectedModel.id, selectedDownloadState?.phase) {
        ModelManager(context.applicationContext, selectedModel).isDownloaded()
    }
    var selectedDetailDictationId by remember { mutableStateOf<String?>(null) }

    // Disk-backed voice note capture & re-transcription state
    val captureState by VoiceNoteAudioManager.captureState.collectAsState()
    val retranscribingIds by VoiceNoteAudioManager.retranscribingIds.collectAsState()
    val errorsBySessionId by VoiceNoteAudioManager.errorsBySessionId.collectAsState()

    val isRecording = captureState is VoiceNoteAudioManager.CaptureState.Recording
    val isTranscribing = captureState is VoiceNoteAudioManager.CaptureState.Transcribing
    val elapsedSeconds = when (val state = captureState) {
        is VoiceNoteAudioManager.CaptureState.Recording -> state.elapsedSeconds
        is VoiceNoteAudioManager.CaptureState.Transcribing -> state.elapsedSeconds
        VoiceNoteAudioManager.CaptureState.Idle -> 0
    }

    LaunchedEffect(initialDictationId) {
        if (!initialDictationId.isNullOrBlank()) {
            selectedDetailDictationId = initialDictationId
            onInitialDictationConsumed()
        }
    }

    LaunchedEffect(Unit) {
        launch { store.getDictationResultsFlow().collect { dictationsList = it } }
        launch { store.getRecordingSessionsFlow().collect { sessionsList = it } }
    }

    val sessionsById = remember(sessionsList) { sessionsList.associateBy { it.id } }
    val recoverableSessions = remember(sessionsList) {
        sessionsList.filter {
            it.kind == "quickDictation" &&
                (it.phase == "failed" || it.phase == "transcriptionQueued")
        }
    }
    val selectedModelShortName = selectedModel.shortName

    // Show detail screen inline when a voice note with retained audio is selected
    val selectedDictation = selectedDetailDictationId?.let { id ->
        dictationsList.firstOrNull { it.id == id }
    }
    val selectedSession = selectedDictation?.sessionID?.let { sessionsById[it] }
    if (selectedDictation != null && selectedSession != null) {
        BackHandler { selectedDetailDictationId = null }
        VoiceNoteDetailScreen(
            store = store,
            dictation = selectedDictation,
            session = selectedSession,
            onBack = { selectedDetailDictationId = null },
            onAudioDeleted = { selectedDetailDictationId = null },
        )
        return
    }

    fun startDictation() {
        if (isRecording || isTranscribing) return
        MuesliHaptics.dictationStart(view)
        VoiceNoteAudioManager.startRecording(
            context = context,
            store = store,
            onError = { err -> Toast.makeText(context, err, Toast.LENGTH_SHORT).show() },
        )
    }

    fun stopDictation() {
        if (!isRecording || isTranscribing) return
        MuesliHaptics.dictationStop(view)
        VoiceNoteAudioManager.stopRecording(
            context = context,
            store = store,
            onCompleted = { result ->
                if (result == null) {
                    Toast.makeText(context, "No speech detected", Toast.LENGTH_SHORT).show()
                }
            },
            onError = { err -> Toast.makeText(context, err, Toast.LENGTH_SHORT).show() },
        )
    }

    fun stopTranscription() {
        if (!isTranscribing) return
        VoiceNoteAudioManager.stopTranscription(store = store) {
            Toast.makeText(
                context,
                "Transcription stopped — audio saved to retry later",
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    fun cancelDictation() {
        VoiceNoteAudioManager.discardRecording()
    }

    fun handlePrimaryStart() {
        when (captureMode) {
            CaptureMode.QUICK_NOTE -> startDictation()
            CaptureMode.NOTEPAD -> {
                if (onStartNotepad != null) {
                    MuesliHaptics.dictationStart(view)
                    onStartNotepad()
                } else {
                    Toast.makeText(
                        context,
                        "Notepad mode is coming in the next step",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = MuesliSpacing.s16,
            end = MuesliSpacing.s16,
            top = MuesliSpacing.s16,
            bottom = MuesliSpacing.s16 + bottomClearance,
        ),
        verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s16),
    ) {
        // ── Stats row (tap opens Insights) ─────────────────────────────
        item {
            val stats = remember(dictationsList, sessionsList) {
                computeStats(dictationsList, sessionsList)
            }
            val wpmText = if (stats.wpm > 0) "${stats.wpm}" else "—"
            val rowInteraction = remember { MutableInteractionSource() }
            Row(
                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                modifier = Modifier
                    .fillMaxWidth()
                    .muesliPressable(scale = 0.98f, interactionSource = rowInteraction)
                    .clickable(
                        interactionSource = rowInteraction,
                        indication = null,
                        role = Role.Button,
                        onClick = onOpenInsights,
                    )
                    .semantics(mergeDescendants = true) {
                        contentDescription =
                            "Stats: ${stats.streakDays} day streak, ${formatWordCount(stats.totalWords)} words, $wpmText words per minute, ${stats.meetingCount} meetings. Tap for insights."
                    },
            ) {
                StatTile(
                    icon = Icons.Default.LocalFireDepartment,
                    iconTint = Color(0xFFFF9F2D),
                    value = "${stats.streakDays}",
                    label = "streak",
                    modifier = Modifier.weight(1f),
                )
                StatTile(
                    icon = Icons.Default.GraphicEq,
                    iconTint = colors.accent,
                    value = formatWordCount(stats.totalWords),
                    label = "words",
                    modifier = Modifier.weight(1f),
                )
                StatTile(
                    icon = Icons.Default.Speed,
                    iconTint = colors.success,
                    value = wpmText,
                    label = "WPM",
                    modifier = Modifier.weight(1f),
                )
                StatTile(
                    icon = Icons.Default.Groups,
                    iconTint = colors.accent,
                    value = "${stats.meetingCount}",
                    label = "meetings",
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // ── Hero recorder card ─────────────────────────────────────────
        item {
            val isCaptureActive = isRecording || isTranscribing
            MuesliSurfaceCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(MuesliSpacing.s16),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                ) {
                    CaptureModeSelector(
                        selected = captureMode,
                        enabled = !isCaptureActive,
                        onSelect = { captureMode = it },
                    )

                    if (!isCaptureActive) {
                        ModelReadinessBanner(
                            model = selectedModel,
                            isDownloaded = isSelectedModelReady,
                            downloadState = selectedDownloadState,
                            onDownloadOrRetry = { ModelDownloadService.start(context, selectedModel) },
                            onCancel = { ModelDownloadService.cancel(context, selectedModel.id) },
                        )
                    }

                    AnimatedContent(
                        targetState = isCaptureActive,
                        transitionSpec = {
                            (fadeIn(tween(200)) + scaleIn(tween(220), initialScale = 0.97f))
                                .togetherWith(fadeOut(tween(150)) + scaleOut(tween(150), targetScale = 0.98f))
                        },
                        label = "hero-recorder-state",
                    ) { active ->
                        if (!active) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                            ) {
                                // Inline readiness model switcher + mic route capsules
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 40.dp),
                                ) {
                                    ReadyModelCapsule(
                                        selectedModelId = selectedModel.id,
                                        isSelectedModelReady = isSelectedModelReady,
                                        onModelSelected = { modelId ->
                                            store.selectedModelId = modelId
                                            SherpaRecognizerHolder.reset()
                                        },
                                        onNavigateToSettings = onNavigateToSettings,
                                    )
                                    Spacer(modifier = Modifier.weight(1f))
                                    MicSourcePill(store = store)
                                }

                                // Primary 56dp rounded-rect Start button
                                MuesliPrimaryButton(
                                    onClick = ::handlePrimaryStart,
                                    enabled = isSelectedModelReady,
                                    containerColor = colors.accent,
                                    contentColor = colors.onAccent,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 56.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Mic,
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Spacer(modifier = Modifier.width(MuesliSpacing.s12))
                                    Text(
                                        text = when (captureMode) {
                                            CaptureMode.QUICK_NOTE -> "Start Quick Note"
                                            CaptureMode.NOTEPAD -> "Start Notepad"
                                        },
                                        style = MuesliTypography.headline,
                                        maxLines = 1,
                                    )
                                }
                            }
                        } else {
                            val activeStatusColor = if (isTranscribing) colors.transcribing else colors.recording
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s16),
                            ) {
                                // Raised waveform + elapsed badge surface
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(MuesliCorners.medium))
                                        .background(colors.surfacePrimary)
                                        .padding(
                                            horizontal = MuesliSpacing.s12,
                                            vertical = MuesliSpacing.s12,
                                        ),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(
                                            text = if (isTranscribing) "Transcribing" else "Recording",
                                            style = MuesliTypography.captionMedium,
                                            color = activeStatusColor,
                                        )
                                        Spacer(modifier = Modifier.weight(1f))
                                        MuesliElapsedBadge(
                                            elapsedSeconds = elapsedSeconds,
                                            color = activeStatusColor,
                                        )
                                    }

                                    Spacer(modifier = Modifier.height(MuesliSpacing.s8))

                                    MuesliInlineWaveform(
                                        mode = if (isTranscribing) MuesliWaveformMode.Waiting else MuesliWaveformMode.Level,
                                        color = if (isTranscribing) colors.transcribing else colors.brandBlue,
                                        level = null,
                                        levelProvider = { if (isTranscribing) null else VoiceNoteAudioManager.inputLevel.value },
                                        barCount = 36,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(48.dp),
                                    )

                                    Spacer(modifier = Modifier.height(MuesliSpacing.s8))

                                    Text(
                                        text = when {
                                            isTranscribing -> "Transcribing saved audio…"
                                            else -> "Listening"
                                        },
                                        style = MuesliTypography.captionMedium,
                                        color = colors.textSecondary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }

                                // Controls: Discard + Stop Recording while capturing,
                                // or Stop Transcription (keeps audio for retry) while decoding.
                                if (isTranscribing) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s4),
                                        modifier = Modifier.padding(top = MuesliSpacing.s4),
                                    ) {
                                        RecordingCircleControl(
                                            title = "Stop Transcription",
                                            icon = Icons.Default.Stop,
                                            containerColor = colors.destructive,
                                            pulses = false,
                                            enabled = true,
                                            onClick = ::stopTranscription,
                                        )
                                        Text(
                                            text = "Keeps the recording so you can retry later",
                                            style = MuesliTypography.caption,
                                            color = colors.textTertiary,
                                        )
                                    }
                                } else {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s24),
                                        verticalAlignment = Alignment.Top,
                                        modifier = Modifier.padding(top = MuesliSpacing.s4),
                                    ) {
                                        RecordingCircleControl(
                                            title = "Discard",
                                            icon = Icons.Default.Close,
                                            containerColor = colors.destructive,
                                            pulses = false,
                                            enabled = true,
                                            onClick = ::cancelDictation,
                                        )
                                        RecordingCircleControl(
                                            title = "Stop Recording",
                                            icon = Icons.Default.Stop,
                                            containerColor = colors.recordingStop,
                                            pulses = isRecording,
                                            enabled = true,
                                            onClick = ::stopDictation,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // ── Recoverable failed / queued voice notes ────────────────────
        if (recoverableSessions.isNotEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Needs Attention",
                        style = MuesliTypography.title3,
                        color = colors.textPrimary,
                    )
                    Text(
                        text = "${recoverableSessions.size} saved recording${if (recoverableSessions.size == 1) "" else "s"} ready to retry",
                        style = MuesliTypography.caption,
                        color = colors.textSecondary,
                    )
                }
            }
            items(recoverableSessions, key = { "recover-${it.id}" }) { session ->
                val hasAudio = remember(session.id, session.audioFileName, session.updatedAt) {
                    VoiceNoteAudioManager.audioFileFor(context, session) != null
                }
                val isRetrying = session.id in retranscribingIds
                val errorText = errorsBySessionId[session.id] ?: session.errorMessage
                RecoverableVoiceNoteRow(
                    session = session,
                    hasRecoverableAudio = hasAudio,
                    isRetrying = isRetrying,
                    errorText = errorText,
                    onRetry = {
                        scope.launch {
                            val result = VoiceNoteAudioManager.retranscribe(context, session.id, store)
                            result.onSuccess { text ->
                                if (text.isBlank()) {
                                    Toast.makeText(context, "No speech detected", Toast.LENGTH_SHORT).show()
                                }
                            }.onFailure { err ->
                                Toast.makeText(
                                    context,
                                    err.message ?: "Retry failed",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        }
                    },
                    onDelete = {
                        scope.launch {
                            VoiceNoteAudioManager.deleteRecoverableSession(context, session, store)
                        }
                    },
                )
            }
        }

        // ── Recent voice notes ─────────────────────────────────────────
        item {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Recent Voice Notes",
                    style = MuesliTypography.title3,
                    color = colors.textPrimary,
                )
                Text(
                    text = "${dictationsList.size} saved",
                    style = MuesliTypography.caption,
                    color = colors.textSecondary,
                )
            }
        }

        if (dictationsList.isEmpty()) {
            item {
                MuesliSurfaceCard {
                    Column(
                        horizontalAlignment = Alignment.Start,
                        verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(MuesliSpacing.s20),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                        ) {
                            Icon(
                                imageVector = Icons.Default.GraphicEq,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(22.dp),
                            )
                            Text(
                                text = "No voice notes yet",
                                style = MuesliTypography.headline,
                                color = colors.textPrimary,
                            )
                        }
                        Text(
                            text = "Tap Start Quick Note to record your first note.",
                            style = MuesliTypography.caption,
                            color = colors.textSecondary,
                        )
                    }
                }
            }
        } else {
            items(dictationsList, key = { it.id }) { item ->
                val linkedSession = item.sessionID?.let { sessionsById[it] }
                val hasAudio = remember(linkedSession?.id, linkedSession?.audioFileName, linkedSession?.updatedAt) {
                    linkedSession != null && VoiceNoteAudioManager.audioFileFor(context, linkedSession) != null
                }
                val isRetranscribingRow = linkedSession != null && linkedSession.id in retranscribingIds
                VoiceNoteRow(
                    item = item,
                    hasAudio = hasAudio,
                    isRetranscribing = isRetranscribingRow,
                    selectedModelShortName = selectedModelShortName,
                    onOpenDetail = if (hasAudio) {
                        { selectedDetailDictationId = item.id }
                    } else {
                        null
                    },
                    onRetranscribe = if (hasAudio && linkedSession != null) {
                        {
                            scope.launch {
                                VoiceNoteAudioManager.retranscribe(context, linkedSession.id, store)
                                    .onFailure { err ->
                                        Toast.makeText(
                                            context,
                                            err.message ?: "Re-transcription failed",
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    }
                            }
                        }
                    } else {
                        null
                    },
                    onDelete = {
                        scope.launch {
                            VoiceNoteAudioManager.deleteDictationWithAudio(context, item, store)
                        }
                    },
                )
            }
        }
    }
}

// ─────────────────────────── components ───────────────────────────

@Composable
private fun CaptureModeSelector(
    selected: CaptureMode,
    enabled: Boolean,
    onSelect: (CaptureMode) -> Unit,
) {
    val colors = MuesliTheme.colors
    val containerShape = CircleShape
    val pillShape = CircleShape
    val modes = CaptureMode.entries
    val selectedIndex = modes.indexOf(selected)

    BoxWithConstraints(
        modifier = Modifier
            .widthIn(max = 240.dp)
            .fillMaxWidth()
            .height(38.dp)
            .alpha(if (enabled) 1f else 0.5f)
            .clip(containerShape)
            .background(colors.surfacePrimary, containerShape)
            .padding(3.dp),
    ) {
        val segmentWidth = maxWidth / modes.size
        val pillOffset by animateDpAsState(
            targetValue = segmentWidth * selectedIndex,
            animationSpec = spring(
                dampingRatio = 0.82f,
                stiffness = Spring.StiffnessMediumLow,
            ),
            label = "capture-mode-pill",
        )

        Box(
            modifier = Modifier
                .offset(x = pillOffset)
                .width(segmentWidth)
                .fillMaxHeight()
                .clip(pillShape)
                .background(colors.backgroundRaised, pillShape),
        )

        Row(modifier = Modifier.fillMaxSize()) {
            modes.forEach { mode ->
                val isSelected = mode == selected
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(pillShape)
                        .clickable(
                            enabled = enabled,
                            role = Role.Tab,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { onSelect(mode) },
                        ),
                ) {
                    Text(
                        text = mode.title,
                        style = MuesliTypography.captionMedium,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (isSelected) colors.textPrimary else colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun ReadyModelCapsule(
    selectedModelId: String,
    isSelectedModelReady: Boolean,
    onModelSelected: (String) -> Unit,
    onNavigateToSettings: () -> Unit,
) {
    val context = LocalContext.current
    val colors = MuesliTheme.colors
    var expanded by remember { mutableStateOf(false) }
    var downloadedModels by remember { mutableStateOf(emptyList<com.phequals7.muesli.model.SpeechModel>()) }

    val selectedModel = remember(selectedModelId) { SpeechModels.byId(selectedModelId) }

    LaunchedEffect(expanded, selectedModelId, isSelectedModelReady) {
        downloadedModels = withContext(Dispatchers.IO) {
            SpeechModels.all.filter { ModelManager(context, it).isDownloaded() }
        }
    }

    Box {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier
                .height(36.dp)
                .muesliPressable(scale = 0.96f)
                .clip(CircleShape)
                .background(colors.accent.copy(alpha = 0.10f), CircleShape)
                .border(1.dp, colors.accent.copy(alpha = 0.28f), CircleShape)
                .clickable {
                    expanded = true
                }
                .padding(horizontal = 10.dp)
                .semantics { contentDescription = "Transcription model: ${selectedModel.displayName}" },
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(if (isSelectedModelReady) colors.success else colors.textTertiary),
            )
            Text(
                text = selectedModel.shortName,
                style = MuesliTypography.captionMedium,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(
                imageVector = Icons.Default.KeyboardArrowDown,
                contentDescription = null,
                tint = colors.textSecondary,
                modifier = Modifier.size(16.dp),
            )
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = colors.backgroundRaised,
        ) {
            if (downloadedModels.isEmpty()) {
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(
                                text = "No models downloaded",
                                style = MuesliTypography.captionMedium,
                                color = colors.textPrimary,
                            )
                            Text(
                                text = "Open Settings to download a model",
                                style = MuesliTypography.caption,
                                color = colors.textSecondary,
                            )
                        }
                    },
                    onClick = {
                        expanded = false
                        onNavigateToSettings()
                    },
                )
            } else {
                Text(
                    text = "Ready models",
                    style = MuesliTypography.caption,
                    color = colors.textTertiary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
                downloadedModels.forEach { model ->
                    val isSelected = model.id == SpeechModels.byId(selectedModelId).id
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = model.displayName,
                                style = MuesliTypography.callout,
                                color = colors.textPrimary,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        },
                        trailingIcon = {
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "Selected",
                                    tint = colors.accent,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        },
                        onClick = {
                            expanded = false
                            onModelSelected(model.id)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun RecordingCircleControl(
    title: String,
    icon: ImageVector,
    containerColor: Color,
    pulses: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val colors = MuesliTheme.colors
    val interactionSource = remember { MutableInteractionSource() }
    val reduceMotion = remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        }.getOrDefault(false)
    }

    val pulseScale = if (pulses && !reduceMotion) {
        val transition = rememberInfiniteTransition(label = "stop-button-pulse")
        val value by transition.animateFloat(
            initialValue = 1f,
            targetValue = 1.08f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "stop-button-halo-scale",
        )
        value
    } else {
        1f
    }

    val haloAlpha = if (pulses && !reduceMotion) {
        val transition = rememberInfiniteTransition(label = "stop-button-halo")
        val value by transition.animateFloat(
            initialValue = 0.24f,
            targetValue = 0.06f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "stop-button-halo-alpha",
        )
        value
    } else {
        0f
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
        modifier = Modifier
            .widthIn(min = 104.dp)
            .alpha(if (enabled) 1f else 0.55f),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(72.dp),
        ) {
            if (haloAlpha > 0f) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .graphicsLayer {
                            scaleX = pulseScale
                            scaleY = pulseScale
                        }
                        .clip(CircleShape)
                        .background(containerColor.copy(alpha = haloAlpha), CircleShape),
                )
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(64.dp)
                    .muesliPressable(
                        scale = 0.92f,
                        interactionSource = if (enabled) interactionSource else null,
                    )
                    .clip(CircleShape)
                    .background(containerColor, CircleShape)
                    .clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        enabled = enabled,
                        role = Role.Button,
                        onClick = onClick,
                    ),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = Color.White,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
        Text(
            text = title,
            style = MuesliTypography.captionMedium,
            color = colors.textPrimary,
            maxLines = 1,
        )
    }
}

/**
 * Mic source capsule shown on the hero card. Displays the live input route from
 * [AudioInputRouteManager] and opens a chooser for the microphone preference.
 */
@Composable
private fun MicSourcePill(
    store: SharedStore,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val colors = MuesliTheme.colors
    val routeManager = remember { AudioInputRouteManager(context) }
    var pref by remember { mutableStateOf(AudioInputRouteManager.MicPreference.fromId(store.micPreference)) }
    var showChooser by remember { mutableStateOf(false) }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier
            .height(36.dp)
            .muesliPressable(scale = 0.96f)
            .clip(CircleShape)
            .background(colors.surfacePrimary, CircleShape)
            .clickable { showChooser = true }
            .padding(horizontal = 10.dp),
    ) {
        Icon(
            imageVector = Icons.Default.Mic,
            contentDescription = null,
            tint = colors.textSecondary,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = routeManager.currentRouteLabel(pref),
            style = MuesliTypography.captionMedium,
            color = colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }

    if (showChooser) {
        AlertDialog(
            onDismissRequest = { showChooser = false },
            containerColor = colors.backgroundRaised,
            title = {
                Text(
                    text = "Recording Microphone",
                    style = MuesliTypography.headline,
                    color = colors.textPrimary,
                )
            },
            text = {
                Column {
                    AudioInputRouteManager.MicPreference.entries.forEach { option ->
                        val available = routeManager.isAvailable(option)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(MuesliCorners.small))
                                .clickable(enabled = available) {
                                    pref = option
                                    store.micPreference = option.id
                                    showChooser = false
                                }
                                .padding(horizontal = MuesliSpacing.s8, vertical = 10.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = option.label,
                                    style = MuesliTypography.callout,
                                    color = if (available) colors.textPrimary else colors.textTertiary,
                                    fontWeight = if (option == pref) FontWeight.SemiBold else FontWeight.Normal,
                                )
                                Text(
                                    text = micOptionSubtitle(routeManager, option),
                                    style = MuesliTypography.caption,
                                    color = colors.textSecondary,
                                )
                            }
                            if (option == pref) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "Selected",
                                    tint = colors.accent,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showChooser = false }) {
                    Text("Cancel", color = colors.textSecondary)
                }
            },
        )
    }
}

private fun micOptionSubtitle(
    routeManager: AudioInputRouteManager,
    option: AudioInputRouteManager.MicPreference,
): String = when (option) {
    AudioInputRouteManager.MicPreference.AUTO -> "Follows the system default route"
    AudioInputRouteManager.MicPreference.PHONE -> "Built-in phone microphone"
    AudioInputRouteManager.MicPreference.BLUETOOTH ->
        if (routeManager.isAvailable(option)) "Connected Bluetooth mic" else "Not connected"
    AudioInputRouteManager.MicPreference.USB ->
        if (routeManager.isAvailable(option)) "Connected USB microphone" else "Not connected"
}

@Composable
private fun StatTile(
    icon: ImageVector,
    iconTint: Color,
    value: String,
    label: String,
    modifier: Modifier = Modifier,
) {
    val colors = MuesliTheme.colors
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s4, Alignment.CenterVertically),
        modifier = modifier
            .heightIn(min = 68.dp)
            .clip(RoundedCornerShape(MuesliCorners.medium))
            .background(colors.backgroundRaised, RoundedCornerShape(MuesliCorners.medium))
            .padding(horizontal = 6.dp, vertical = 8.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(16.dp),
        )
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            AnimatedContent(
                targetState = value,
                transitionSpec = {
                    (slideInVertically(tween(180)) { it / 2 } + fadeIn(tween(180)))
                        .togetherWith(slideOutVertically(tween(140)) { -it / 2 } + fadeOut(tween(120)))
                },
                label = "stat-tile-value",
            ) { displayValue ->
                Text(
                    text = displayValue,
                    color = colors.textPrimary,
                    maxLines = 1,
                    softWrap = false,
                    style = MuesliTypography.title3.copy(
                        fontFamily = NunitoSansFontFamily,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 21.sp,
                        lineHeight = 24.sp,
                        fontFeatureSettings = "tnum",
                    ),
                )
            }
            Text(
                text = label,
                style = MuesliTypography.caption,
                color = colors.textSecondary,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
private fun RecoverableVoiceNoteRow(
    session: RecordingSession,
    hasRecoverableAudio: Boolean,
    isRetrying: Boolean,
    errorText: String?,
    onRetry: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = MuesliTheme.colors
    var showDeleteConfirm by remember { mutableStateOf(false) }

    val statusTitle = when {
        !hasRecoverableAudio -> "Audio unavailable"
        isRetrying -> "Transcribing…"
        else -> "Retry Transcription"
    }
    val dateLabel = remember(session.createdAt) {
        SimpleDateFormat("d MMM yyyy 'at' h:mm a", Locale.getDefault())
            .format(Date(session.createdAt))
    }

    MuesliSurfaceCard {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = hasRecoverableAudio && !isRetrying, onClick = onRetry)
                .padding(MuesliSpacing.s12),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(
                        if (hasRecoverableAudio) colors.accentSubtle else colors.destructiveSubtle,
                    ),
            ) {
                if (isRetrying) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = colors.accent,
                    )
                } else {
                    Icon(
                        imageVector = if (hasRecoverableAudio) Icons.Default.GraphicEq else Icons.Default.Warning,
                        contentDescription = null,
                        tint = if (hasRecoverableAudio) colors.accent else colors.destructive,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            Column(
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = statusTitle,
                    style = MuesliTypography.headline,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = dateLabel,
                    style = MuesliTypography.caption,
                    color = colors.textTertiary,
                    maxLines = 1,
                )
                if (!errorText.isNullOrBlank()) {
                    Text(
                        text = errorText,
                        style = MuesliTypography.caption,
                        color = colors.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else if (session.scratchpadText.isNotBlank()) {
                    Text(
                        text = session.scratchpadText,
                        style = MuesliTypography.caption,
                        color = colors.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (hasRecoverableAudio) {
                TextButton(
                    onClick = onRetry,
                    enabled = !isRetrying,
                    contentPadding = PaddingValues(horizontal = MuesliSpacing.s8, vertical = 4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = null,
                        tint = if (isRetrying) colors.textTertiary else colors.accent,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "Retry",
                        style = MuesliTypography.captionMedium,
                        color = if (isRetrying) colors.textTertiary else colors.accent,
                    )
                }
            }

            IconButton(
                onClick = { showDeleteConfirm = true },
                enabled = !isRetrying,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = "Delete voice note",
                    tint = if (isRetrying) colors.textTertiary else colors.destructive,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            containerColor = colors.backgroundRaised,
            title = {
                Text(
                    text = "Delete this voice note?",
                    style = MuesliTypography.headline,
                    color = colors.textPrimary,
                )
            },
            text = {
                Text(
                    text = if (!hasRecoverableAudio) {
                        "The audio for this voice note is gone, so it cannot be transcribed. This removes it from local history."
                    } else {
                        "This removes the voice note, and its audio, from local history."
                    },
                    style = MuesliTypography.callout,
                    color = colors.textSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirm = false
                        onDelete()
                    },
                ) {
                    Text("Delete", color = colors.destructive, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text("Cancel", color = colors.textSecondary)
                }
            },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VoiceNoteRow(
    item: DictationResult,
    hasAudio: Boolean,
    isRetranscribing: Boolean,
    selectedModelShortName: String,
    onOpenDetail: (() -> Unit)?,
    onRetranscribe: (() -> Unit)?,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val colors = MuesliTheme.colors

    var menuExpanded by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showRetranscribeConfirm by remember { mutableStateOf(false) }
    var expanded by remember(item.id) { mutableStateOf(false) }
    var hasOverflow by remember(item.id, item.text) { mutableStateOf(false) }

    fun copyText() {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("Voice Note", item.text))
        Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
    }

    MuesliSurfaceCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .combinedClickable(
                    onClick = {
                        if (onOpenDetail != null) {
                            onOpenDetail()
                        } else if (hasOverflow || expanded) {
                            expanded = !expanded
                        }
                    },
                    onLongClick = { menuExpanded = true },
                ),
        ) {
            // Inset 3dp rounded accent rail on the leading edge
            Box(
                modifier = Modifier
                    .padding(vertical = MuesliSpacing.s12)
                    .width(3.dp)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(2.dp))
                    .background(colors.accent),
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(
                        start = MuesliSpacing.s12,
                        end = MuesliSpacing.s8,
                        top = MuesliSpacing.s12,
                        bottom = MuesliSpacing.s12,
                    ),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = SimpleDateFormat("d MMM yyyy 'at' h:mm a", Locale.getDefault())
                            .format(Date(item.createdAt)),
                        style = MuesliTypography.captionMedium,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (hasAudio && onOpenDetail != null) {
                        IconButton(
                            onClick = onOpenDetail,
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = "Play voice note audio",
                                tint = colors.accent,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    Box {
                        IconButton(
                            onClick = { menuExpanded = true },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.MoreVert,
                                contentDescription = "Voice note actions",
                                tint = colors.textSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false },
                            containerColor = colors.backgroundRaised,
                        ) {
                            DropdownMenuItem(
                                text = { Text("Copy", color = colors.textPrimary) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.ContentCopy,
                                        contentDescription = null,
                                        tint = colors.textSecondary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    copyText()
                                },
                            )
                            if (hasAudio && onRetranscribe != null) {
                                DropdownMenuItem(
                                    text = { Text("Re-transcribe", color = colors.textPrimary) },
                                    enabled = !isRetranscribing,
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.Refresh,
                                            contentDescription = null,
                                            tint = colors.accent,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        showRetranscribeConfirm = true
                                    },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("Delete", color = colors.destructive) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Delete,
                                        contentDescription = null,
                                        tint = colors.destructive,
                                        modifier = Modifier.size(18.dp),
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    showDeleteConfirm = true
                                },
                            )
                        }
                    }
                }

                if (isRetranscribing) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                        modifier = Modifier.padding(top = 2.dp, bottom = MuesliSpacing.s4),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(12.dp),
                            strokeWidth = 1.5.dp,
                            color = colors.accent,
                        )
                        Text(
                            text = "Re-transcribing…",
                            style = MuesliTypography.caption,
                            color = colors.accent,
                        )
                    }
                }

                Spacer(modifier = Modifier.height(MuesliSpacing.s4))

                Text(
                    text = item.text,
                    style = MuesliTypography.transcript,
                    color = colors.textPrimary,
                    maxLines = if (expanded) Int.MAX_VALUE else 4,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { if (!expanded) hasOverflow = it.hasVisualOverflow },
                    modifier = Modifier.padding(end = MuesliSpacing.s8),
                )

                if (hasOverflow || expanded) {
                    Text(
                        text = if (expanded) "Show less" else "Read more",
                        style = MuesliTypography.captionMedium,
                        color = colors.accent,
                        modifier = Modifier
                            .padding(top = MuesliSpacing.s4)
                            .clip(RoundedCornerShape(MuesliCorners.small))
                            .clickable { expanded = !expanded }
                            .padding(vertical = MuesliSpacing.s4),
                    )
                }
            }
        }
    }

    if (showRetranscribeConfirm && onRetranscribe != null) {
        AlertDialog(
            onDismissRequest = { showRetranscribeConfirm = false },
            containerColor = colors.backgroundRaised,
            title = {
                Text(
                    text = "Re-transcribe with $selectedModelShortName?",
                    style = MuesliTypography.headline,
                    color = colors.textPrimary,
                )
            },
            text = {
                Text(
                    text = "Replaces the current transcript from the saved recording. The saved audio stays in place.",
                    style = MuesliTypography.callout,
                    color = colors.textSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRetranscribeConfirm = false
                        onRetranscribe()
                    },
                ) {
                    Text("Re-transcribe", color = colors.accent, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRetranscribeConfirm = false }) {
                    Text("Cancel", color = colors.textSecondary)
                }
            },
        )
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            containerColor = colors.backgroundRaised,
            title = {
                Text(
                    text = "Delete voice note?",
                    style = MuesliTypography.headline,
                    color = colors.textPrimary,
                )
            },
            text = {
                Text(
                    text = if (hasAudio) {
                        "This removes the voice note and its saved audio from local history."
                    } else {
                        "This removes the voice note from local history."
                    },
                    style = MuesliTypography.callout,
                    color = colors.textSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirm = false
                        onDelete()
                    },
                ) {
                    Text("Delete", color = colors.destructive, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text("Cancel", color = colors.textSecondary)
                }
            },
        )
    }
}

/**
 * Legacy helper kept in `ui.dashboard.voicenotes` so existing callers in
 * MeetingsTab / SettingsTab continue compiling without modification.
 * Delegates to [com.phequals7.muesli.ui.components.MuesliSurfaceCard].
 */
@Composable
fun MuesliSurfaceCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    com.phequals7.muesli.ui.components.MuesliSurfaceCard(
        modifier = modifier.fillMaxWidth(),
        content = { content() },
    )
}
