package com.phequals7.muesli.ui.dashboard.meetings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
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
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.phequals7.muesli.data.SharedStore
import com.phequals7.muesli.data.entity.RecordingSession
import com.phequals7.muesli.data.entity.Transcript
import com.phequals7.muesli.meetings.MeetingRecordingController
import com.phequals7.muesli.meetings.MeetingReprocessor
import com.phequals7.muesli.meetings.MeetingTemplate
import com.phequals7.muesli.model.SpeechModels
import com.phequals7.muesli.summaries.MeetingSummaryClient
import com.phequals7.muesli.theme.LocalMuesliBottomBarClearance
import com.phequals7.muesli.theme.MuesliCorners
import com.phequals7.muesli.theme.MuesliSpacing
import com.phequals7.muesli.theme.MuesliTheme
import com.phequals7.muesli.theme.MuesliTypography
import com.phequals7.muesli.ui.components.MuesliElapsedBadge
import com.phequals7.muesli.ui.components.MuesliGlassIconButton
import com.phequals7.muesli.ui.components.MuesliHaptics
import com.phequals7.muesli.ui.components.MuesliInlineWaveform
import com.phequals7.muesli.ui.components.MuesliPrimaryButton
import com.phequals7.muesli.ui.components.MuesliSurfaceCard
import com.phequals7.muesli.ui.components.MuesliWaveformMode
import com.phequals7.muesli.ui.components.muesliPressable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Meeting detail — port of muesli-ios `MeetingSessionDetailView`:
 * - Active recording surface (pulsing dot, elapsed badge, live waveform, Stop / Discard)
 *   above live-editable Manual Notes with Saved/Saving capsule badge
 * - Edit Title button + overflow menu (Edit Title, Generate/Re-summarize/Retry Summary, Re-transcribe)
 * - 3 dedicated content tabs: Notes (markdown), Speakers (diarized), Raw (plain selectable)
 * - Manual Notes card (live-editable while recording/queued; Edit/Done toggle when completed)
 * - Copy active tab text + granular Share menu (Notes / Transcript / Full Meeting)
 * - Retained audio card (waveform player + Export Audio via FileProvider + Re-transcribe + Delete Audio Only)
 * - Queued/failed Transcribe Meeting action and inline reprocessing/error banners
 */
@Composable
fun MeetingDetailView(
    store: SharedStore,
    meeting: RecordingSession,
    onBack: () -> Unit,
    onDeleted: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val colors = MuesliTheme.colors
    val bottomBarClearance = LocalMuesliBottomBarClearance.current

    val resummarizingIds by MeetingReprocessor.resummarizingIds.collectAsState()
    val retranscribingIds by MeetingReprocessor.retranscribingIds.collectAsState()
    val errorsBySessionId by MeetingReprocessor.errorsBySessionId.collectAsState()

    var transcript by remember(meeting.id) { mutableStateOf<Transcript?>(null) }
    var editedTitle by remember(meeting.id) { mutableStateOf<String?>(null) }
    var titleDraft by remember(meeting.id) { mutableStateOf("") }
    var showEditTitleDialog by remember { mutableStateOf(false) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showShareMenu by remember { mutableStateOf(false) }

    var showDeleteConfirmation by remember { mutableStateOf(false) }
    var showDeleteAudioConfirmation by remember { mutableStateOf(false) }
    var showDiscardConfirmation by remember { mutableStateOf(false) }
    var showRetranscribeConfirmation by remember { mutableStateOf(false) }

    var manualNotesDraft by remember(meeting.id) { mutableStateOf(meeting.manualNotes) }
    var manualNotesSaveState by remember(meeting.id) { mutableStateOf(ManualNotesSaveState.SAVED) }
    var isEditingCompletedNotes by remember(meeting.id) { mutableStateOf(false) }
    var isLeavingDestructively by remember(meeting.id) { mutableStateOf(false) }

    var selectedTab by remember(meeting.id) { mutableStateOf(MeetingContentTab.NOTES) }

    val latestMeeting by rememberUpdatedState(meeting)
    val latestNotesDraft by rememberUpdatedState(manualNotesDraft)
    val latestLeaving by rememberUpdatedState(isLeavingDestructively)

    LaunchedEffect(meeting.id) {
        store.getTranscriptForSessionFlow(meeting.id).collect { transcript = it }
    }

    // Keep local draft synced with external updates when not mid-save.
    LaunchedEffect(meeting.manualNotes) {
        if (manualNotesSaveState != ManualNotesSaveState.SAVING && manualNotesDraft != meeting.manualNotes) {
            manualNotesDraft = meeting.manualNotes
        }
    }

    val persistScope = remember { CoroutineScope(SupervisorJob() + Dispatchers.IO) }

    suspend fun persistManualNotes(draft: String) {
        val current = store.getRecordingSessionById(meeting.id) ?: return
        if (current.manualNotes == draft) {
            manualNotesSaveState = ManualNotesSaveState.SAVED
            return
        }
        store.updateRecordingSession(
            current.copy(
                manualNotes = draft,
                updatedAt = System.currentTimeMillis(),
            )
        )
        manualNotesSaveState = ManualNotesSaveState.SAVED
    }

    fun flushManualNotes() {
        val draft = latestNotesDraft
        if (draft == latestMeeting.manualNotes) {
            manualNotesSaveState = ManualNotesSaveState.SAVED
            return
        }
        persistScope.launch { persistManualNotes(draft) }
    }

    // Debounced manual notes persistence.
    LaunchedEffect(manualNotesDraft) {
        if (manualNotesDraft == latestMeeting.manualNotes) {
            manualNotesSaveState = ManualNotesSaveState.SAVED
            return@LaunchedEffect
        }
        manualNotesSaveState = ManualNotesSaveState.SAVING
        delay(650)
        persistManualNotes(manualNotesDraft)
    }

    DisposableEffect(meeting.id) {
        onDispose {
            if (!latestLeaving && latestNotesDraft != latestMeeting.manualNotes) {
                val draft = latestNotesDraft
                persistScope.launch { persistManualNotes(draft) }
            }
        }
    }

    BackHandler {
        flushManualNotes()
        onBack()
    }

    val isThisActiveSession = MeetingRecordingController.activeSessionId == meeting.id
    val isLiveRecording = isThisActiveSession && MeetingRecordingController.isRecording
    val isFinalizing = isThisActiveSession && MeetingRecordingController.isFinalizing
    val isProcessing = isFinalizing || meeting.phase == "transcribing"
    val isCompleted = meeting.phase == "completed" && !isThisActiveSession
    val isQueued = meeting.phase == "transcriptionQueued" && !isThisActiveSession
    val isFailed = meeting.phase == "failed" && !isThisActiveSession

    val isRetranscribing = meeting.id in retranscribingIds
    val isSummarizing = meeting.id in resummarizingIds ||
        transcript?.summaryState == "generating" ||
        meeting.summaryState == "generating"
    val reprocessError = errorsBySessionId[meeting.id]

    val modelName = remember(context) { SpeechModels.selected(context).shortName }
    val summaryClient = remember(context) { MeetingSummaryClient(context) }
    val isSummaryConfigured = remember(store.summaryBackend, store.openRouterApiKey) {
        summaryClient.isConfigured()
    }
    val summaryBackendLabel = if (store.summaryBackend == "openrouter") "OpenRouter" else "ChatGPT"
    val summaryConfigHint = if (!isSummaryConfigured) {
        "Configure $summaryBackendLabel in Settings → AI Summaries to generate meeting summaries."
    } else {
        null
    }

    val audioFile = remember(meeting.audioFileName) { MeetingReprocessor.audioFileFor(context, meeting) }
    val hasAudioOnDisk = audioFile?.exists() == true && audioFile.length() > 44L

    val hasValidSummary = remember(meeting.summaryText, meeting.summaryState, transcript) {
        MeetingReprocessor.hasValidLegacySummary(meeting, transcript)
    }
    val effectiveSummaryText = remember(meeting.summaryText, transcript?.summaryText) {
        val tSummary = transcript?.summaryText?.trim().orEmpty()
        if (tSummary.isNotEmpty()) tSummary else meeting.summaryText.trim()
    }
    val effectiveSummaryState = remember(meeting.summaryState, transcript?.summaryState) {
        val tState = transcript?.summaryState
        if (!tState.isNullOrBlank() && tState != "notStarted") tState else meeting.summaryState
    }
    val effectiveSummaryError = transcript?.summaryErrorMessage?.takeIf { it.isNotBlank() }

    val availableTabs = remember(isCompleted, hasValidSummary, transcript) {
        buildList {
            if (isCompleted || hasValidSummary) {
                add(MeetingContentTab.NOTES)
            }
            if (transcript?.speakerTranscript?.isNotBlank() == true) {
                add(MeetingContentTab.SPEAKERS)
            }
            if (transcript != null) {
                add(MeetingContentTab.RAW)
            }
        }
    }
    val resolvedTab = if (selectedTab in availableTabs) {
        selectedTab
    } else {
        availableTabs.firstOrNull() ?: MeetingContentTab.RAW
    }

    // Auto-focus Notes when a valid summary arrives.
    LaunchedEffect(hasValidSummary, isCompleted) {
        if (hasValidSummary && isCompleted && selectedTab != MeetingContentTab.NOTES && !isSummarizing) {
            selectedTab = MeetingContentTab.NOTES
        }
    }

    val canEditManualNotes = isLiveRecording ||
        isFinalizing ||
        isQueued ||
        isProcessing ||
        isEditingCompletedNotes

    val canResummarize = isCompleted &&
        !isSummarizing &&
        !isRetranscribing &&
        transcript != null &&
        MeetingReprocessor.preferredSummarySource(transcript!!).isNotBlank()

    val canRetranscribe = hasAudioOnDisk &&
        !isLiveRecording &&
        !isProcessing &&
        !isSummarizing &&
        !isRetranscribing &&
        !MeetingRecordingController.isActive

    val displayTitle = (editedTitle ?: meeting.title).trim().ifEmpty { "Meeting" }
    val template = MeetingTemplate.fromId(meeting.templateId)
    val dateLine = remember(meeting.createdAt, meeting.startedAt, meeting.endedAt, template) {
        buildString {
            append(SimpleDateFormat("h:mm a · d MMM yyyy", Locale.getDefault()).format(Date(meeting.createdAt)))
            if (meeting.startedAt != null && meeting.endedAt != null) {
                val mins = (meeting.endedAt - meeting.startedAt) / 60_000L
                append(if (mins >= 1) " · $mins min" else " · <1 min")
            }
            append(" · ${template.label}")
        }
    }

    val phaseLabel = when {
        isLiveRecording -> "Live"
        isFinalizing -> "Finishing"
        isRetranscribing -> "Re-transcribing"
        isCompleted -> "Complete"
        isQueued -> "Queued"
        meeting.phase == "transcribing" -> "Processing"
        meeting.phase == "failed" -> "Failed"
        meeting.phase == "cancelled" -> "Cancelled"
        else -> meeting.phase
    }
    val phaseColor = when {
        isLiveRecording -> colors.recording
        isFinalizing || isRetranscribing || isQueued || meeting.phase == "transcribing" -> colors.transcribing
        isCompleted -> colors.success
        meeting.phase == "failed" -> colors.destructive
        else -> colors.textSecondary
    }

    val summaryActionLabel = when {
        effectiveSummaryState == "failed" -> "Retry Summary"
        hasValidSummary -> "Re-summarize"
        else -> "Generate Summary"
    }

    fun triggerResummarize() {
        flushManualNotes()
        selectedTab = MeetingContentTab.NOTES
        MeetingReprocessor.resummarize(context, meeting.id, store)
    }

    fun triggerRetranscribe() {
        flushManualNotes()
        MeetingReprocessor.retranscribe(context, meeting.id, store)
    }

    fun copyActiveTabText() {
        val text = when (resolvedTab) {
            MeetingContentTab.NOTES -> effectiveSummaryText
            MeetingContentTab.SPEAKERS -> transcript?.speakerTranscript.orEmpty()
            MeetingContentTab.RAW -> transcript?.text.orEmpty()
        }.trim()
        if (text.isEmpty()) {
            Toast.makeText(context, "Nothing to copy", Toast.LENGTH_SHORT).show()
            return
        }
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(resolvedTab.copyLabel, text))
        Toast.makeText(context, "${resolvedTab.copyLabel} copied", Toast.LENGTH_SHORT).show()
    }

    fun shareMeeting(kind: MeetingShareKind) {
        val body = formatMeetingShareText(
            kind = kind,
            title = displayTitle,
            dateLine = dateLine,
            summaryText = effectiveSummaryText,
            manualNotes = manualNotesDraft,
            speakerTranscript = transcript?.speakerTranscript.orEmpty(),
            rawTranscript = transcript?.text.orEmpty(),
        )
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, displayTitle)
            putExtra(Intent.EXTRA_TEXT, body)
        }
        context.startActivity(Intent.createChooser(intent, kind.label))
    }

    fun exportAudio() {
        val file = audioFile ?: return
        if (!file.exists()) {
            Toast.makeText(context, "Audio file is unavailable", Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "audio/wav"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, displayTitle)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "Export Audio"))
        }.onFailure {
            Toast.makeText(context, "Unable to export audio: ${it.message}", Toast.LENGTH_SHORT).show()
        }
    }

    // ── Dialogs ─────────────────────────────────────────────────────────

    if (showEditTitleDialog) {
        AlertDialog(
            onDismissRequest = { showEditTitleDialog = false },
            containerColor = colors.backgroundRaised,
            titleContentColor = colors.textPrimary,
            textContentColor = colors.textSecondary,
            shape = RoundedCornerShape(MuesliCorners.large),
            title = {
                Text("Edit Meeting Title", style = MuesliTypography.headline, color = colors.textPrimary)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s8)) {
                    Text(
                        text = "Updates the saved meeting title without changing the transcript or notes.",
                        style = MuesliTypography.caption,
                        color = colors.textSecondary,
                    )
                    val fieldShape = RoundedCornerShape(MuesliCorners.medium)
                    TextField(
                        value = titleDraft,
                        onValueChange = { titleDraft = it },
                        placeholder = {
                            Text("Meeting title", style = MuesliTypography.body, color = colors.textTertiary)
                        },
                        singleLine = true,
                        textStyle = MuesliTypography.body.copy(color = colors.textPrimary),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = colors.surfacePrimary,
                            unfocusedContainerColor = colors.surfacePrimary,
                            focusedTextColor = colors.textPrimary,
                            unfocusedTextColor = colors.textPrimary,
                            cursorColor = colors.accent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                        ),
                        shape = fieldShape,
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(0.5.dp, colors.surfaceBorder, fieldShape),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val resolved = titleDraft.trim().ifEmpty { "Meeting" }
                        editedTitle = resolved
                        showEditTitleDialog = false
                        scope.launch {
                            val latest = store.getRecordingSessionById(meeting.id) ?: meeting
                            store.updateRecordingSession(
                                latest.copy(
                                    title = resolved,
                                    updatedAt = System.currentTimeMillis(),
                                )
                            )
                        }
                    },
                ) {
                    Text("Save", style = MuesliTypography.headline, color = colors.accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { showEditTitleDialog = false }) {
                    Text("Cancel", style = MuesliTypography.callout, color = colors.textSecondary)
                }
            },
        )
    }

    if (showDeleteConfirmation) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirmation = false },
            containerColor = colors.backgroundRaised,
            shape = RoundedCornerShape(MuesliCorners.large),
            title = {
                Text("Delete this meeting?", style = MuesliTypography.headline, color = colors.textPrimary)
            },
            text = {
                Text(
                    "This removes the meeting, transcript, notes, and any retained audio from local history.",
                    style = MuesliTypography.callout,
                    color = colors.textSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirmation = false
                        isLeavingDestructively = true
                        scope.launch {
                            audioFile?.takeIf { it.exists() }?.delete()
                            store.deleteTranscriptBySessionId(meeting.id)
                            store.deleteRecordingSession(meeting)
                            onDeleted()
                        }
                    },
                ) {
                    Text("Delete Meeting", style = MuesliTypography.headline, color = colors.destructive)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirmation = false }) {
                    Text("Cancel", style = MuesliTypography.callout, color = colors.textSecondary)
                }
            },
        )
    }

    if (showDeleteAudioConfirmation) {
        AlertDialog(
            onDismissRequest = { showDeleteAudioConfirmation = false },
            containerColor = colors.backgroundRaised,
            shape = RoundedCornerShape(MuesliCorners.large),
            title = {
                Text("Delete retained audio?", style = MuesliTypography.headline, color = colors.textPrimary)
            },
            text = {
                Text(
                    "This removes the saved meeting audio file. The transcript, summary, and manual notes stay in place.",
                    style = MuesliTypography.callout,
                    color = colors.textSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteAudioConfirmation = false
                        scope.launch {
                            val ok = MeetingReprocessor.deleteAudioOnly(context, meeting, store)
                            if (!ok) {
                                Toast.makeText(context, "Could not delete audio file", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                ) {
                    Text("Delete Audio", style = MuesliTypography.headline, color = colors.destructive)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteAudioConfirmation = false }) {
                    Text("Cancel", style = MuesliTypography.callout, color = colors.textSecondary)
                }
            },
        )
    }

    if (showDiscardConfirmation) {
        AlertDialog(
            onDismissRequest = { showDiscardConfirmation = false },
            containerColor = colors.backgroundRaised,
            shape = RoundedCornerShape(MuesliCorners.large),
            title = {
                Text("Discard this meeting recording?", style = MuesliTypography.headline, color = colors.textPrimary)
            },
            text = {
                Text(
                    "This deletes the in-progress audio recording and meeting notes from local history.",
                    style = MuesliTypography.callout,
                    color = colors.textSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDiscardConfirmation = false
                        isLeavingDestructively = true
                        MeetingRecordingController.discard(context)
                        onDeleted()
                    },
                ) {
                    Text("Discard Recording", style = MuesliTypography.headline, color = colors.destructive)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardConfirmation = false }) {
                    Text("Cancel", style = MuesliTypography.callout, color = colors.textSecondary)
                }
            },
        )
    }

    if (showRetranscribeConfirmation) {
        AlertDialog(
            onDismissRequest = { showRetranscribeConfirmation = false },
            containerColor = colors.backgroundRaised,
            shape = RoundedCornerShape(MuesliCorners.large),
            title = {
                Text("Re-transcribe with $modelName?", style = MuesliTypography.headline, color = colors.textPrimary)
            },
            text = {
                Text(
                    "Replaces the current transcript from the saved audio. Written notes and saved audio stay in place.",
                    style = MuesliTypography.callout,
                    color = colors.textSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRetranscribeConfirmation = false
                        triggerRetranscribe()
                    },
                ) {
                    Text("Re-transcribe", style = MuesliTypography.headline, color = colors.accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRetranscribeConfirmation = false }) {
                    Text("Cancel", style = MuesliTypography.callout, color = colors.textSecondary)
                }
            },
        )
    }

    // ── Layout ──────────────────────────────────────────────────────────

    val showOverflowButton = !isLiveRecording && !isProcessing && (isCompleted || hasAudioOnDisk)

    Column(modifier = Modifier.fillMaxSize()) {
        // Top navigation bar
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = MuesliSpacing.s16, vertical = MuesliSpacing.s8),
        ) {
            MuesliGlassIconButton(
                onClick = {
                    flushManualNotes()
                    onBack()
                },
                contentDescription = "Back",
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = null,
                    tint = colors.textPrimary,
                    modifier = Modifier.size(20.dp),
                )
            }

            Spacer(modifier = Modifier.weight(1f))

            if (showOverflowButton) {
                Box {
                    MuesliGlassIconButton(
                        onClick = { showOverflowMenu = true },
                        tint = colors.accent,
                        contentDescription = "Meeting actions",
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(20.dp),
                        )
                    }

                    DropdownMenu(
                        expanded = showOverflowMenu,
                        onDismissRequest = { showOverflowMenu = false },
                        modifier = Modifier.background(colors.backgroundRaised),
                    ) {
                        DropdownMenuItem(
                            text = { Text("Edit Title", style = MuesliTypography.callout, color = colors.textPrimary) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Edit,
                                    contentDescription = null,
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            onClick = {
                                showOverflowMenu = false
                                titleDraft = displayTitle
                                showEditTitleDialog = true
                            },
                        )

                        if (isCompleted) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = summaryActionLabel,
                                        style = MuesliTypography.callout,
                                        color = if (canResummarize) colors.textPrimary else colors.textTertiary,
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.AutoAwesome,
                                        contentDescription = null,
                                        tint = if (canResummarize) colors.accent else colors.textTertiary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                },
                                enabled = canResummarize,
                                onClick = {
                                    showOverflowMenu = false
                                    triggerResummarize()
                                },
                            )
                        }

                        if (hasAudioOnDisk) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "Re-transcribe",
                                        style = MuesliTypography.callout,
                                        color = if (canRetranscribe) colors.textPrimary else colors.textTertiary,
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.GraphicEq,
                                        contentDescription = null,
                                        tint = if (canRetranscribe) colors.accent else colors.textTertiary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                },
                                enabled = canRetranscribe,
                                onClick = {
                                    showOverflowMenu = false
                                    showRetranscribeConfirmation = true
                                },
                            )
                        }
                    }
                }
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = MuesliSpacing.s16,
                end = MuesliSpacing.s16,
                top = MuesliSpacing.s8,
                bottom = MuesliSpacing.s16 + bottomBarClearance,
            ),
            verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s16),
        ) {
            // ── Detail Header ───────────────────────────────────────────
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(MuesliCorners.small))
                                .background(phaseColor.copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Default.Groups,
                                contentDescription = null,
                                tint = phaseColor,
                                modifier = Modifier.size(18.dp),
                            )
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = displayTitle,
                                style = MuesliTypography.title3,
                                color = colors.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(phaseColor),
                                )
                                Text(
                                    text = "$phaseLabel · $dateLine",
                                    style = MuesliTypography.captionMedium,
                                    color = phaseColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        MuesliGlassIconButton(
                            onClick = {
                                titleDraft = displayTitle
                                showEditTitleDialog = true
                            },
                            size = 38.dp,
                            contentDescription = "Edit meeting title",
                        ) {
                            Icon(
                                imageVector = Icons.Default.Edit,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }

                    // Compact artifact badges
                    val hasSpeakers = transcript?.speakerTranscript?.isNotBlank() == true
                    if (!isLiveRecording && !isProcessing && (hasAudioOnDisk || hasSpeakers || hasValidSummary)) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                        ) {
                            if (hasAudioOnDisk) {
                                DetailBadge(label = "Audio", icon = Icons.Default.GraphicEq)
                            }
                            if (hasSpeakers) {
                                DetailBadge(label = "Speakers", icon = Icons.Default.Forum)
                            }
                            if (hasValidSummary) {
                                DetailBadge(label = "Notes", icon = Icons.Default.AutoAwesome)
                            }
                        }
                    }
                }
            }

            // ── Re-transcribing & Error Banners ─────────────────────────
            if (isRetranscribing) {
                item {
                    MuesliSurfaceCard(borderColor = colors.transcribing.copy(alpha = 0.4f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(MuesliSpacing.s12),
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = colors.transcribing,
                            )
                            Text(
                                text = "Re-transcribing with $modelName…",
                                style = MuesliTypography.captionMedium,
                                color = colors.textPrimary,
                            )
                        }
                    }
                }
            }

            if (reprocessError != null) {
                item {
                    MuesliSurfaceCard(borderColor = colors.destructive.copy(alpha = 0.4f)) {
                        Row(
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(MuesliSpacing.s12),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = null,
                                tint = colors.destructive,
                                modifier = Modifier
                                    .padding(top = 2.dp)
                                    .size(16.dp),
                            )
                            Text(
                                text = reprocessError,
                                style = MuesliTypography.caption,
                                color = colors.textPrimary,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(
                                onClick = { MeetingReprocessor.clearError(meeting.id) },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Dismiss error",
                                    tint = colors.textTertiary,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    }
                }
            }

            if (meeting.errorMessage != null && !isRetranscribing && !isLiveRecording) {
                item {
                    Text(
                        text = meeting.errorMessage,
                        style = MuesliTypography.caption,
                        color = colors.destructive,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(MuesliCorners.small))
                            .background(colors.destructiveSubtle)
                            .border(0.5.dp, colors.destructive.copy(alpha = 0.25f), RoundedCornerShape(MuesliCorners.small))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }

            if (isCompleted) {
                // ── Completed Meeting Layout ────────────────────────────
                item {
                    ContentSectionCard(
                        hasValidSummary = hasValidSummary,
                        isCompleted = true,
                        isLiveOrProcessing = false,
                        hasTranscript = transcript != null,
                        isSummarizing = isSummarizing,
                        canResummarize = canResummarize,
                        availableTabs = availableTabs,
                        selectedTab = resolvedTab,
                        onSelectTab = { selectedTab = it },
                        effectiveSummaryText = effectiveSummaryText,
                        effectiveSummaryState = effectiveSummaryState,
                        effectiveSummaryError = effectiveSummaryError,
                        summaryConfigHint = summaryConfigHint,
                        transcript = transcript,
                        liveTranscript = "",
                        hasAudioOnDisk = hasAudioOnDisk,
                        canRetranscribe = canRetranscribe,
                        placeholder = "No transcript yet.",
                        onResummarize = ::triggerResummarize,
                        onRetranscribe = { showRetranscribeConfirmation = true },
                    )
                }

                if (transcript != null || effectiveSummaryText.isNotBlank() || manualNotesDraft.isNotBlank()) {
                    item {
                        CopyAndShareBar(
                            onCopy = ::copyActiveTabText,
                            shareKinds = availableShareKinds(effectiveSummaryText, manualNotesDraft, transcript),
                            shareMenuExpanded = showShareMenu,
                            onSetShareMenuExpanded = { showShareMenu = it },
                            onShareKind = { kind ->
                                showShareMenu = false
                                shareMeeting(kind)
                            },
                        )
                    }
                }

                item {
                    ManualNotesCard(
                        notes = manualNotesDraft,
                        onNotesChange = { manualNotesDraft = it },
                        isCompleted = true,
                        canEdit = canEditManualNotes,
                        isEditingCompleted = isEditingCompletedNotes,
                        saveState = manualNotesSaveState,
                        minHeightDp = 140,
                        onToggleEditCompleted = {
                            if (isEditingCompletedNotes) {
                                flushManualNotes()
                            }
                            isEditingCompletedNotes = !isEditingCompletedNotes
                        },
                    )
                }

                if (hasAudioOnDisk) {
                    item {
                        RetainedAudioCard(
                            audioFile = checkNotNull(audioFile),
                            canRetranscribe = canRetranscribe,
                            isRetranscribing = isRetranscribing,
                            onExportAudio = ::exportAudio,
                            onRetranscribe = { showRetranscribeConfirmation = true },
                            onDeleteAudio = { showDeleteAudioConfirmation = true },
                        )
                    }
                }

                item {
                    DeleteMeetingButton(
                        enabled = !isSummarizing && !isRetranscribing,
                        onClick = { showDeleteConfirmation = true },
                    )
                }
            } else {
                // ── Live / Queued / Processing / Failed Layout ──────────
                if (isLiveRecording || isProcessing) {
                    item {
                        LiveCaptureCard(
                            isLiveRecording = isLiveRecording,
                            isFinalizing = isFinalizing,
                            onStop = {
                                flushManualNotes()
                                MuesliHaptics.dictationStop(view)
                                MeetingRecordingController.stop(context)
                            },
                            onDiscard = { showDiscardConfirmation = true },
                        )
                    }
                }

                // Live-editable Manual Notes directly beneath capture controls
                item {
                    ManualNotesCard(
                        notes = manualNotesDraft,
                        onNotesChange = { manualNotesDraft = it },
                        isCompleted = false,
                        canEdit = canEditManualNotes,
                        isEditingCompleted = false,
                        saveState = manualNotesSaveState,
                        minHeightDp = if (isLiveRecording) 220 else 140,
                        onToggleEditCompleted = {},
                    )
                }

                // Queued / Failed / Interrupted transcription action
                if ((isQueued || isFailed) && hasAudioOnDisk && !isRetranscribing && !isProcessing) {
                    item {
                        MuesliPrimaryButton(
                            onClick = ::triggerRetranscribe,
                            enabled = !MeetingRecordingController.isActive,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(
                                imageVector = Icons.Default.GraphicEq,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(MuesliSpacing.s8))
                            Text(
                                text = "Transcribe Meeting",
                                style = MuesliTypography.headline,
                            )
                        }
                    }
                }

                // Live transcript / post-processing content section
                item {
                    val liveText = if (isThisActiveSession) MeetingRecordingController.liveTranscript else ""
                    val placeholder = when {
                        isLiveRecording -> "Transcript and generated notes will appear after the meeting is processed."
                        isProcessing -> "Creating transcript and notes…"
                        isQueued -> "Tap Transcribe Meeting above to transcribe the saved audio."
                        isFailed -> "Transcription did not complete. Use Transcribe Meeting if audio was saved."
                        else -> "No transcript yet."
                    }
                    ContentSectionCard(
                        hasValidSummary = hasValidSummary,
                        isCompleted = false,
                        isLiveOrProcessing = isLiveRecording || isProcessing,
                        hasTranscript = transcript != null,
                        isSummarizing = isSummarizing,
                        canResummarize = canResummarize,
                        availableTabs = availableTabs,
                        selectedTab = resolvedTab,
                        onSelectTab = { selectedTab = it },
                        effectiveSummaryText = effectiveSummaryText,
                        effectiveSummaryState = effectiveSummaryState,
                        effectiveSummaryError = effectiveSummaryError,
                        summaryConfigHint = summaryConfigHint,
                        transcript = transcript,
                        liveTranscript = liveText,
                        hasAudioOnDisk = hasAudioOnDisk,
                        canRetranscribe = canRetranscribe,
                        placeholder = placeholder,
                        onResummarize = ::triggerResummarize,
                        onRetranscribe = { showRetranscribeConfirmation = true },
                    )
                }

                if (!isLiveRecording && !isProcessing && hasAudioOnDisk) {
                    item {
                        RetainedAudioCard(
                            audioFile = checkNotNull(audioFile),
                            canRetranscribe = canRetranscribe,
                            isRetranscribing = isRetranscribing,
                            onExportAudio = ::exportAudio,
                            onRetranscribe = { showRetranscribeConfirmation = true },
                            onDeleteAudio = { showDeleteAudioConfirmation = true },
                        )
                    }
                }

                if (!isLiveRecording && !isProcessing) {
                    if (transcript != null || manualNotesDraft.isNotBlank()) {
                        item {
                            CopyAndShareBar(
                                onCopy = ::copyActiveTabText,
                                shareKinds = availableShareKinds(effectiveSummaryText, manualNotesDraft, transcript),
                                shareMenuExpanded = showShareMenu,
                                onSetShareMenuExpanded = { showShareMenu = it },
                                onShareKind = { kind ->
                                    showShareMenu = false
                                    shareMeeting(kind)
                                },
                            )
                        }
                    }

                    item {
                        DeleteMeetingButton(
                            enabled = !isSummarizing && !isRetranscribing,
                            onClick = { showDeleteConfirmation = true },
                        )
                    }
                }
            }
        }
    }
}

// ─────────────────────────── enums & formatters ───────────────────────────

private enum class MeetingContentTab(val label: String, val copyLabel: String) {
    NOTES("Notes", "Notes"),
    SPEAKERS("Speakers", "Speaker Transcript"),
    RAW("Raw", "Raw Transcript"),
}

private enum class ManualNotesSaveState(val label: String) {
    SAVED("Saved"),
    SAVING("Saving"),
}

private enum class MeetingShareKind(val label: String) {
    NOTES("Share Notes"),
    TRANSCRIPT("Share Transcript"),
    FULL("Share Full Meeting"),
}

private fun availableShareKinds(
    summaryText: String,
    manualNotes: String,
    transcript: Transcript?,
): List<MeetingShareKind> = buildList {
    if (summaryText.isNotBlank() || manualNotes.isNotBlank()) {
        add(MeetingShareKind.NOTES)
    }
    if (transcript?.text?.isNotBlank() == true || transcript?.speakerTranscript?.isNotBlank() == true) {
        add(MeetingShareKind.TRANSCRIPT)
    }
    add(MeetingShareKind.FULL)
}

private fun formatMeetingShareText(
    kind: MeetingShareKind,
    title: String,
    dateLine: String,
    summaryText: String,
    manualNotes: String,
    speakerTranscript: String,
    rawTranscript: String,
): String = when (kind) {
    MeetingShareKind.NOTES -> buildString {
        append("# ").append(title).append("\n\n").append(dateLine).append("\n\n")
        when {
            summaryText.isNotBlank() && manualNotes.isNotBlank() -> {
                append(summaryText.trim()).append("\n\n## Written Notes\n").append(manualNotes.trim())
            }
            summaryText.isNotBlank() -> append(summaryText.trim())
            manualNotes.isNotBlank() -> append(manualNotes.trim())
            else -> append("No meeting notes available.")
        }
    }
    MeetingShareKind.TRANSCRIPT -> buildString {
        append("# ").append(title).append(" Transcript\n\n").append(dateLine).append("\n\n")
        val body = speakerTranscript.trim().ifEmpty { rawTranscript.trim() }
        append(body.ifEmpty { "No transcript available." })
    }
    MeetingShareKind.FULL -> buildString {
        append("# ").append(title).append("\n\n").append(dateLine).append("\n\n")
        append("## Notes\n").append(summaryText.trim().ifEmpty { "None available." }).append("\n\n")
        append("## Written Notes\n").append(manualNotes.trim().ifEmpty { "None available." }).append("\n\n")
        append("## Speaker Transcript\n").append(speakerTranscript.trim().ifEmpty { "None available." }).append("\n\n")
        append("## Raw Transcript\n").append(rawTranscript.trim().ifEmpty { "None available." })
    }
}

// ─────────────────────────── subcomponents ───────────────────────────

@Composable
private fun DetailBadge(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
) {
    val colors = MuesliTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .clip(CircleShape)
            .background(colors.surfacePrimary)
            .padding(horizontal = MuesliSpacing.s8, vertical = MuesliSpacing.s4),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.textSecondary,
            modifier = Modifier.size(12.dp),
        )
        Text(
            text = label,
            style = MuesliTypography.captionMedium,
            color = colors.textSecondary,
            maxLines = 1,
        )
    }
}

@Composable
private fun LiveCaptureCard(
    isLiveRecording: Boolean,
    isFinalizing: Boolean,
    onStop: () -> Unit,
    onDiscard: () -> Unit,
) {
    val colors = MuesliTheme.colors
    val tint = if (isLiveRecording) colors.recording else colors.transcribing

    val infiniteTransition = rememberInfiniteTransition(label = "live-meeting-pulse")
    val dotAlpha by infiniteTransition.animateFloat(
        initialValue = 0.32f,
        targetValue = 0.95f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "live-meeting-dot",
    )

    MuesliSurfaceCard(borderColor = tint.copy(alpha = 0.4f)) {
        Column(
            modifier = Modifier.padding(MuesliSpacing.s16),
            verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s16),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(tint.copy(alpha = if (isLiveRecording) dotAlpha else 0.65f)),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = if (isLiveRecording) "Listening" else "Processing audio",
                        style = MuesliTypography.headline,
                        color = colors.textPrimary,
                    )
                    Text(
                        text = if (isLiveRecording) {
                            "Audio is being captured locally"
                        } else {
                            "Transcribing remaining audio"
                        },
                        style = MuesliTypography.captionMedium,
                        color = colors.textSecondary,
                    )
                }

                MuesliElapsedBadge(
                    elapsedSeconds = MeetingRecordingController.elapsedSeconds,
                    color = tint,
                )

                if (isLiveRecording) {
                    val discardInteraction = remember { MutableInteractionSource() }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(38.dp)
                            .muesliPressable(scale = 0.94f, interactionSource = discardInteraction)
                            .clip(CircleShape)
                            .background(colors.destructiveSubtle)
                            .border(0.5.dp, colors.destructive.copy(alpha = 0.3f), CircleShape)
                            .clickable(
                                interactionSource = discardInteraction,
                                indication = null,
                                role = Role.Button,
                                onClick = onDiscard,
                            ),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = "Discard meeting",
                            tint = colors.destructive,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(MuesliCorners.medium))
                    .background(colors.surfacePrimary)
                    .border(0.5.dp, tint.copy(alpha = 0.22f), RoundedCornerShape(MuesliCorners.medium))
                    .padding(horizontal = MuesliSpacing.s12, vertical = MuesliSpacing.s12),
            ) {
                MuesliInlineWaveform(
                    mode = if (isLiveRecording) MuesliWaveformMode.Level else MuesliWaveformMode.Waiting,
                    color = tint,
                    level = null,
                    levelProvider = { if (isLiveRecording) MeetingRecordingController.inputLevel else null },
                    barCount = 34,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp),
                )
            }

            val buttonShape = RoundedCornerShape(MuesliCorners.medium)
            val stopInteraction = remember { MutableInteractionSource() }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .muesliPressable(
                        scale = 0.97f,
                        interactionSource = if (isLiveRecording) stopInteraction else null,
                    )
                    .alpha(if (isLiveRecording) 1f else 0.65f)
                    .clip(buttonShape)
                    .background(colors.recordingStop, buttonShape)
                    .clickable(
                        interactionSource = stopInteraction,
                        indication = null,
                        enabled = isLiveRecording && !isFinalizing,
                        role = Role.Button,
                        onClick = onStop,
                    )
                    .padding(vertical = MuesliSpacing.s12),
            ) {
                Icon(
                    imageVector = Icons.Default.Stop,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (isFinalizing) "Finishing..." else "Stop Meeting",
                    style = MuesliTypography.headline,
                    color = Color.White,
                )
            }
        }
    }
}

@Composable
private fun ManualNotesCard(
    notes: String,
    onNotesChange: (String) -> Unit,
    isCompleted: Boolean,
    canEdit: Boolean,
    isEditingCompleted: Boolean,
    saveState: ManualNotesSaveState,
    minHeightDp: Int,
    onToggleEditCompleted: () -> Unit,
) {
    val colors = MuesliTheme.colors
    val cardBorder = if (canEdit && !isCompleted) colors.accent.copy(alpha = 0.35f) else colors.surfaceBorder

    MuesliSurfaceCard(borderColor = cardBorder) {
        Column(
            modifier = Modifier.padding(MuesliSpacing.s16),
            verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(MuesliCorners.small))
                        .background(colors.accentSubtle),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Default.Edit,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(16.dp),
                    )
                }

                Text(
                    text = "Manual Notes",
                    style = MuesliTypography.title3,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f),
                )

                if (canEdit && (!isCompleted || isEditingCompleted)) {
                    val badgeColor = if (saveState == ManualNotesSaveState.SAVED) colors.success else colors.textTertiary
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .height(26.dp)
                            .clip(CircleShape)
                            .background(badgeColor.copy(alpha = 0.12f))
                            .padding(horizontal = MuesliSpacing.s8),
                    ) {
                        Text(
                            text = saveState.label,
                            style = MuesliTypography.captionMedium,
                            color = badgeColor,
                        )
                    }
                }

                if (isCompleted) {
                    val interaction = remember { MutableInteractionSource() }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .height(30.dp)
                            .muesliPressable(scale = 0.96f, interactionSource = interaction)
                            .clip(CircleShape)
                            .background(colors.accentSubtle)
                            .border(0.5.dp, colors.accent.copy(alpha = 0.28f), CircleShape)
                            .clickable(
                                interactionSource = interaction,
                                indication = null,
                                role = Role.Button,
                                onClick = onToggleEditCompleted,
                            )
                            .padding(horizontal = 12.dp),
                    ) {
                        Text(
                            text = if (isEditingCompleted) "Done" else "Edit",
                            style = MuesliTypography.captionMedium,
                            color = colors.accent,
                        )
                    }
                }
            }

            val innerShape = RoundedCornerShape(MuesliCorners.medium)
            if (canEdit) {
                TextField(
                    value = notes,
                    onValueChange = onNotesChange,
                    placeholder = {
                        Text(
                            text = "Start typing meeting notes...",
                            style = MuesliTypography.body,
                            color = colors.textTertiary,
                        )
                    },
                    textStyle = MuesliTypography.body.copy(color = colors.textPrimary),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = colors.surfacePrimary,
                        unfocusedContainerColor = colors.surfacePrimary,
                        focusedTextColor = colors.textPrimary,
                        unfocusedTextColor = colors.textPrimary,
                        cursorColor = colors.accent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                    ),
                    shape = innerShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = minHeightDp.dp)
                        .border(0.5.dp, colors.accent.copy(alpha = 0.2f), innerShape),
                )
            } else {
                val displayNotes = notes.trim()
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(innerShape)
                        .background(colors.surfacePrimary)
                        .border(0.5.dp, colors.surfaceBorder, innerShape)
                        .padding(MuesliSpacing.s16),
                ) {
                    SelectionContainer {
                        Text(
                            text = displayNotes.ifEmpty { "No manual notes." },
                            style = MuesliTypography.body,
                            color = if (displayNotes.isEmpty()) colors.textTertiary else colors.textPrimary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ContentSectionCard(
    hasValidSummary: Boolean,
    isCompleted: Boolean,
    isLiveOrProcessing: Boolean,
    hasTranscript: Boolean,
    isSummarizing: Boolean,
    canResummarize: Boolean,
    availableTabs: List<MeetingContentTab>,
    selectedTab: MeetingContentTab,
    onSelectTab: (MeetingContentTab) -> Unit,
    effectiveSummaryText: String,
    effectiveSummaryState: String,
    effectiveSummaryError: String?,
    summaryConfigHint: String?,
    transcript: Transcript?,
    liveTranscript: String,
    hasAudioOnDisk: Boolean,
    canRetranscribe: Boolean,
    placeholder: String,
    onResummarize: () -> Unit,
    onRetranscribe: () -> Unit,
) {
    val colors = MuesliTheme.colors
    val sectionTitle = when {
        hasValidSummary -> "Generated Notes"
        isLiveOrProcessing || hasTranscript -> "Live Transcript"
        else -> "Meeting Notes"
    }

    MuesliSurfaceCard(
        borderColor = if (isCompleted) colors.syncGreen.copy(alpha = 0.3f) else colors.surfaceBorder,
    ) {
        Column(
            modifier = Modifier.padding(MuesliSpacing.s16),
            verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (isCompleted) {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = colors.syncGreen,
                        modifier = Modifier.size(16.dp),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(if (isLiveOrProcessing) colors.recording else colors.accent),
                    )
                }
                Text(
                    text = sectionTitle,
                    style = MuesliTypography.title3,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f),
                )

                if (isCompleted && hasValidSummary && !isSummarizing) {
                    val interaction = remember { MutableInteractionSource() }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .height(30.dp)
                            .muesliPressable(scale = 0.96f, interactionSource = if (canResummarize) interaction else null)
                            .alpha(if (canResummarize) 1f else 0.5f)
                            .clip(CircleShape)
                            .background(colors.accentSubtle)
                            .border(0.5.dp, colors.accent.copy(alpha = 0.28f), CircleShape)
                            .clickable(
                                interactionSource = interaction,
                                indication = null,
                                enabled = canResummarize,
                                role = Role.Button,
                                onClick = onResummarize,
                            )
                            .padding(horizontal = 10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = "Re-summarize",
                            style = MuesliTypography.captionMedium,
                            color = colors.accent,
                        )
                    }
                }
            }

            if (transcript != null) {
                if (availableTabs.size > 1) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(CircleShape)
                            .background(colors.surfacePrimary)
                            .border(0.5.dp, colors.surfaceBorder, CircleShape)
                            .padding(MuesliSpacing.s4),
                        horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s4),
                    ) {
                        availableTabs.forEach { tab ->
                            val selected = tab == selectedTab
                            val interaction = remember { MutableInteractionSource() }
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .muesliPressable(scale = 0.97f, interactionSource = interaction)
                                    .clip(CircleShape)
                                    .background(if (selected) colors.surfaceSelected else Color.Transparent)
                                    .clickable(
                                        interactionSource = interaction,
                                        indication = null,
                                        role = Role.Tab,
                                        onClick = { onSelectTab(tab) },
                                    )
                                    .padding(vertical = MuesliSpacing.s8),
                            ) {
                                Text(
                                    text = tab.label,
                                    style = MuesliTypography.captionMedium,
                                    color = if (selected) colors.accent else colors.textSecondary,
                                )
                            }
                        }
                    }
                }

                when (selectedTab) {
                    MeetingContentTab.NOTES -> NotesTabContent(
                        isSummarizing = isSummarizing,
                        summaryState = effectiveSummaryState,
                        summaryText = effectiveSummaryText,
                        hasValidSummary = hasValidSummary,
                        summaryError = effectiveSummaryError,
                        summaryConfigHint = summaryConfigHint,
                        canResummarize = canResummarize,
                        onResummarize = onResummarize,
                    )
                    MeetingContentTab.SPEAKERS -> Column(
                        verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                    ) {
                        SpeakerTranscriptView(text = transcript.speakerTranscript)
                        if (hasAudioOnDisk) {
                            RetranscribeFooterButton(enabled = canRetranscribe, onClick = onRetranscribe)
                        }
                    }
                    MeetingContentTab.RAW -> Column(
                        verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                    ) {
                        SelectionContainer {
                            Text(
                                text = transcript.text.ifBlank { "No speech detected." },
                                style = MuesliTypography.body,
                                color = colors.textPrimary,
                            )
                        }
                        if (hasAudioOnDisk) {
                            RetranscribeFooterButton(enabled = canRetranscribe, onClick = onRetranscribe)
                        }
                    }
                }

                if (selectedTab != MeetingContentTab.NOTES && transcript.diarizationState == "running") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                    ) {
                        CircularProgressIndicator(
                            color = colors.accent,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = "Labeling speakers in background…",
                            style = MuesliTypography.caption,
                            color = colors.textTertiary,
                        )
                    }
                } else if (selectedTab != MeetingContentTab.NOTES && transcript.diarizationState == "failed") {
                    Text(
                        text = "Speaker labeling was unavailable for this meeting.",
                        style = MuesliTypography.caption,
                        color = colors.textTertiary,
                    )
                }
            } else if (liveTranscript.isNotBlank()) {
                SelectionContainer {
                    Text(
                        text = liveTranscript,
                        style = MuesliTypography.body,
                        color = colors.textPrimary,
                    )
                }
            } else {
                Text(
                    text = placeholder,
                    style = MuesliTypography.body,
                    color = colors.textSecondary,
                )
            }
        }
    }
}

@Composable
private fun NotesTabContent(
    isSummarizing: Boolean,
    summaryState: String,
    summaryText: String,
    hasValidSummary: Boolean,
    summaryError: String?,
    summaryConfigHint: String?,
    canResummarize: Boolean,
    onResummarize: () -> Unit,
) {
    val colors = MuesliTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s12)) {
        if (isSummarizing) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(MuesliCorners.medium))
                    .background(colors.surfacePrimary)
                    .padding(MuesliSpacing.s12),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = colors.accent,
                )
                Text(
                    text = "Summarizing…",
                    style = MuesliTypography.captionMedium,
                    color = colors.textSecondary,
                )
            }
        }

        if (summaryState == "failed" && !isSummarizing) {
            Column(
                verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(MuesliCorners.medium))
                    .background(colors.surfacePrimary)
                    .padding(MuesliSpacing.s12),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                ) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = null,
                        tint = colors.destructive,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "Summary failed",
                        style = MuesliTypography.headline,
                        color = colors.destructive,
                    )
                }
                if (!summaryError.isNullOrBlank()) {
                    Text(
                        text = summaryError,
                        style = MuesliTypography.caption,
                        color = colors.textSecondary,
                    )
                }
                if (summaryConfigHint != null) {
                    Text(
                        text = summaryConfigHint,
                        style = MuesliTypography.caption,
                        color = colors.textTertiary,
                    )
                }
                MuesliPrimaryButton(
                    onClick = onResummarize,
                    enabled = canResummarize,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Retry Summary", style = MuesliTypography.headline)
                }
            }
        }

        if (hasValidSummary) {
            MarkdownText(
                text = summaryText,
                modifier = Modifier.alpha(if (isSummarizing) 0.6f else 1f),
            )
        } else if (!isSummarizing && summaryState != "failed") {
            Column(
                verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(MuesliCorners.medium))
                    .background(colors.surfacePrimary)
                    .padding(MuesliSpacing.s12),
            ) {
                Text(
                    text = "No summary generated yet.",
                    style = MuesliTypography.body,
                    color = colors.textSecondary,
                )
                if (summaryConfigHint != null) {
                    Text(
                        text = summaryConfigHint,
                        style = MuesliTypography.caption,
                        color = colors.textTertiary,
                    )
                }
                MuesliPrimaryButton(
                    onClick = onResummarize,
                    enabled = canResummarize,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Generate Summary", style = MuesliTypography.headline)
                }
            }
        }
    }
}

@Composable
private fun RetranscribeFooterButton(
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = MuesliTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(MuesliCorners.small)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .height(34.dp)
            .muesliPressable(scale = 0.96f, interactionSource = if (enabled) interaction else null)
            .alpha(if (enabled) 1f else 0.5f)
            .clip(shape)
            .background(colors.accentSubtle, shape)
            .border(0.5.dp, colors.accent.copy(alpha = 0.25f), shape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp),
    ) {
        Icon(
            imageVector = Icons.Default.GraphicEq,
            contentDescription = null,
            tint = colors.accent,
            modifier = Modifier.size(15.dp),
        )
        Text(
            text = "Re-transcribe",
            style = MuesliTypography.captionMedium,
            color = colors.accent,
        )
    }
}

@Composable
private fun CopyAndShareBar(
    onCopy: () -> Unit,
    shareKinds: List<MeetingShareKind>,
    shareMenuExpanded: Boolean,
    onSetShareMenuExpanded: (Boolean) -> Unit,
    onShareKind: (MeetingShareKind) -> Unit,
) {
    val colors = MuesliTheme.colors
    val shape = RoundedCornerShape(MuesliCorners.medium)
    val copyInteraction = remember { MutableInteractionSource() }
    val shareInteraction = remember { MutableInteractionSource() }

    MuesliSurfaceCard {
        Row(
            horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
            modifier = Modifier
                .fillMaxWidth()
                .padding(MuesliSpacing.s8),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp)
                    .muesliPressable(scale = 0.97f, interactionSource = copyInteraction)
                    .clip(shape)
                    .background(colors.accentSubtle, shape)
                    .border(0.5.dp, colors.accent.copy(alpha = 0.25f), shape)
                    .clickable(
                        interactionSource = copyInteraction,
                        indication = null,
                        role = Role.Button,
                        onClick = onCopy,
                    ),
            ) {
                Icon(
                    imageVector = Icons.Default.ContentCopy,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Copy Text", style = MuesliTypography.headline, color = colors.accent)
            }

            Box(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .muesliPressable(scale = 0.97f, interactionSource = shareInteraction)
                        .clip(shape)
                        .background(colors.surfacePrimary, shape)
                        .border(0.5.dp, colors.surfaceBorder, shape)
                        .clickable(
                            interactionSource = shareInteraction,
                            indication = null,
                            role = Role.Button,
                            onClick = { onSetShareMenuExpanded(true) },
                        ),
                ) {
                    Icon(
                        imageVector = Icons.Default.Share,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Share", style = MuesliTypography.headline, color = colors.accent)
                }

                DropdownMenu(
                    expanded = shareMenuExpanded,
                    onDismissRequest = { onSetShareMenuExpanded(false) },
                    modifier = Modifier.background(colors.backgroundRaised),
                ) {
                    shareKinds.forEach { kind ->
                        val icon = when (kind) {
                            MeetingShareKind.NOTES -> Icons.Default.AutoAwesome
                            MeetingShareKind.TRANSCRIPT -> Icons.Default.Forum
                            MeetingShareKind.FULL -> Icons.Default.Description
                        }
                        DropdownMenuItem(
                            text = { Text(kind.label, style = MuesliTypography.callout, color = colors.textPrimary) },
                            leadingIcon = {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    tint = colors.accent,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            onClick = { onShareKind(kind) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RetainedAudioCard(
    audioFile: java.io.File,
    canRetranscribe: Boolean,
    isRetranscribing: Boolean,
    onExportAudio: () -> Unit,
    onRetranscribe: () -> Unit,
    onDeleteAudio: () -> Unit,
) {
    val colors = MuesliTheme.colors
    val shape = RoundedCornerShape(MuesliCorners.medium)

    MuesliSurfaceCard {
        Column(
            modifier = Modifier.padding(MuesliSpacing.s16),
            verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
        ) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(MuesliCorners.small))
                        .background(colors.accentSubtle),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Default.GraphicEq,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Audio", style = MuesliTypography.headline, color = colors.textPrimary)
                    Text("Playback and export", style = MuesliTypography.captionMedium, color = colors.textSecondary)
                    Text(
                        text = audioFile.name,
                        style = MuesliTypography.caption,
                        color = colors.textTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            MeetingAudioPlayer(audioFile = audioFile)

            Row(
                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                modifier = Modifier.fillMaxWidth(),
            ) {
                val exportInteraction = remember { MutableInteractionSource() }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .muesliPressable(scale = 0.97f, interactionSource = exportInteraction)
                        .clip(shape)
                        .background(colors.accentSubtle, shape)
                        .border(0.5.dp, colors.accent.copy(alpha = 0.25f), shape)
                            .clickable(
                            interactionSource = exportInteraction,
                            indication = null,
                            role = Role.Button,
                            onClick = onExportAudio,
                        )
                        .padding(horizontal = 6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Share,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "Export Audio",
                        style = MuesliTypography.captionMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                val retranscribeInteraction = remember { MutableInteractionSource() }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .weight(1.25f)
                        .height(44.dp)
                        .muesliPressable(
                            scale = 0.97f,
                            interactionSource = if (canRetranscribe) retranscribeInteraction else null,
                        )
                        .alpha(if (canRetranscribe) 1f else 0.5f)
                        .clip(shape)
                        .background(colors.surfacePrimary, shape)
                        .border(0.5.dp, colors.surfaceBorder, shape)
                        .clickable(
                            interactionSource = retranscribeInteraction,
                            indication = null,
                            enabled = canRetranscribe,
                            role = Role.Button,
                            onClick = onRetranscribe,
                        )
                        .padding(horizontal = MuesliSpacing.s8),
                ) {
                    Icon(
                        imageVector = Icons.Default.GraphicEq,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "Re-transcribe",
                        style = MuesliTypography.captionMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                val deleteInteraction = remember { MutableInteractionSource() }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(width = 48.dp, height = 44.dp)
                        .muesliPressable(
                            scale = 0.95f,
                            interactionSource = if (!isRetranscribing) deleteInteraction else null,
                        )
                        .alpha(if (!isRetranscribing) 1f else 0.5f)
                        .clip(shape)
                        .background(colors.destructiveSubtle, shape)
                        .border(0.5.dp, colors.destructive.copy(alpha = 0.28f), shape)
                        .clickable(
                            interactionSource = deleteInteraction,
                            indication = null,
                            enabled = !isRetranscribing,
                            role = Role.Button,
                            onClick = onDeleteAudio,
                        ),
                ) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "Delete meeting audio",
                        tint = colors.destructive,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun DeleteMeetingButton(
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = MuesliTheme.colors
    val shape = RoundedCornerShape(MuesliCorners.medium)
    val interaction = remember { MutableInteractionSource() }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .muesliPressable(scale = 0.97f, interactionSource = if (enabled) interaction else null)
            .alpha(if (enabled) 1f else 0.5f)
            .clip(shape)
            .background(colors.destructiveSubtle, shape)
            .border(0.5.dp, colors.destructive.copy(alpha = 0.28f), shape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            ),
    ) {
        Icon(
            imageVector = Icons.Default.Delete,
            contentDescription = null,
            tint = colors.destructive,
            modifier = Modifier.size(16.dp),
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = "Delete Meeting",
            style = MuesliTypography.headline,
            color = colors.destructive,
        )
    }
}
