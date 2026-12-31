package com.phequals7.muesli.ui.dashboard.meetings

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.phequals7.muesli.data.SharedStore
import com.phequals7.muesli.data.entity.RecordingSession
import com.phequals7.muesli.data.entity.Transcript
import com.phequals7.muesli.meetings.MeetingRecordingController
import com.phequals7.muesli.meetings.MeetingReprocessor
import com.phequals7.muesli.meetings.MeetingTemplate
import com.phequals7.muesli.model.ModelDownloadService
import com.phequals7.muesli.model.ModelManager
import com.phequals7.muesli.theme.LocalMuesliBottomBarClearance
import com.phequals7.muesli.theme.MuesliCorners
import com.phequals7.muesli.theme.MuesliSpacing
import com.phequals7.muesli.theme.MuesliTheme
import com.phequals7.muesli.theme.MuesliTypography
import com.phequals7.muesli.ui.components.MuesliElapsedBadge
import com.phequals7.muesli.ui.components.MuesliHaptics
import com.phequals7.muesli.ui.components.MuesliPrimaryButton
import com.phequals7.muesli.ui.components.MuesliSurfaceCard
import com.phequals7.muesli.ui.components.ModelReadinessBanner
import com.phequals7.muesli.ui.components.muesliPressable
import com.phequals7.muesli.ui.components.rememberSelectedSpeechModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Meetings home — port of the muesli-ios MeetingsView (excluding cross-device sync):
 * optional audio import entry point, start-a-new-meeting card (auto-opens detail view),
 * compact Return-to-Meeting banner while recording, full-text transcript search, and
 * status filter / sort controls.
 */
@Composable
fun MeetingsTab(
    store: SharedStore,
    onNavigateToSettings: () -> Unit,
    onImportAudioClick: (() -> Unit)? = null,
    initialMeetingId: String? = null,
    onInitialMeetingConsumed: () -> Unit = {},
) {
    val context = LocalContext.current
    val view = LocalView.current
    val colors = MuesliTheme.colors
    val bottomBarClearance = LocalMuesliBottomBarClearance.current

    var meetings by remember { mutableStateOf(emptyList<RecordingSession>()) }
    var transcripts by remember { mutableStateOf(emptyList<Transcript>()) }
    var selectedMeetingId by remember { mutableStateOf<String?>(null) }
    var pendingSession by remember { mutableStateOf<RecordingSession?>(null) }

    var titleInput by remember { mutableStateOf("") }
    var selectedTemplate by remember { mutableStateOf(MeetingTemplate.fromId(store.defaultMeetingTemplate)) }
    var searchQuery by remember { mutableStateOf("") }
    var statusFilter by remember { mutableStateOf(MeetingStatusFilter.ALL) }
    var sortOrder by remember { mutableStateOf(MeetingSortOrder.NEWEST) }
    var filterMenuExpanded by remember { mutableStateOf(false) }

    val resummarizingIds by MeetingReprocessor.resummarizingIds.collectAsState()
    val retranscribingIds by MeetingReprocessor.retranscribingIds.collectAsState()

    val selectedModel = rememberSelectedSpeechModel(store)
    val downloadStates by ModelDownloadService.states.collectAsState()
    val selectedDownloadState = downloadStates[selectedModel.id]
    val appContext = remember(context) { context.applicationContext }
    val initialModelReady = remember(selectedModel.id) {
        ModelManager(appContext, selectedModel).isDownloaded()
    }
    val modelReady by produceState(
        initialValue = initialModelReady,
        key1 = selectedModel.id,
        key2 = selectedDownloadState?.phase,
    ) {
        value = withContext(Dispatchers.IO) {
            ModelManager(appContext, selectedModel).isDownloaded()
        }
    }

    LaunchedEffect(initialMeetingId) {
        if (!initialMeetingId.isNullOrBlank()) {
            selectedMeetingId = initialMeetingId
            onInitialMeetingConsumed()
        }
    }

    LaunchedEffect(Unit) {
        store.getRecordingSessionsFlow().collect { list ->
            val filteredMeetings = list.filter { s -> s.kind == "meeting" }
            meetings = filteredMeetings
            pendingSession?.let { pending ->
                if (filteredMeetings.any { it.id == pending.id }) {
                    pendingSession = null
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        store.getAllTranscriptsFlow().collect { transcripts = it }
    }

    val transcriptsBySessionId = remember(transcripts) {
        transcripts.associateBy { it.sessionID }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    fun startMeeting() {
        MuesliHaptics.dictationStart(view)
        if (Build.VERSION.SDK_INT >= 33) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val title = titleInput.ifBlank {
            "Meeting ${SimpleDateFormat("MMM dd, HH:mm", Locale.getDefault()).format(Date())}"
        }
        val newSessionId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        pendingSession = RecordingSession(
            id = newSessionId,
            kind = "meeting",
            title = title,
            createdAt = now,
            startedAt = now,
            phase = "recording",
            templateId = selectedTemplate.id,
        )
        MeetingRecordingController.start(context, newSessionId, title, selectedTemplate.id)
        titleInput = ""
        selectedMeetingId = newSessionId
    }

    fun openActiveMeeting() {
        val activeId = MeetingRecordingController.activeSessionId ?: return
        if (meetings.none { it.id == activeId }) {
            pendingSession = RecordingSession(
                id = activeId,
                kind = "meeting",
                title = MeetingRecordingController.meetingTitle.ifBlank { "Meeting" },
                startedAt = System.currentTimeMillis() - (MeetingRecordingController.elapsedSeconds * 1000L),
                phase = if (MeetingRecordingController.isFinalizing) "transcribing" else "recording",
                templateId = selectedTemplate.id,
            )
        }
        selectedMeetingId = activeId
    }

    val selectedMeeting = selectedMeetingId?.let { id ->
        meetings.firstOrNull { it.id == id } ?: pendingSession?.takeIf { it.id == id }
    }
    if (selectedMeeting != null) {
        MeetingDetailView(
            store = store,
            meeting = selectedMeeting,
            onBack = {
                selectedMeetingId = null
                pendingSession = null
            },
            onDeleted = {
                selectedMeetingId = null
                pendingSession = null
            },
        )
        return
    }

    val normalizedQuery = searchQuery.trim()
    val filtered = remember(meetings, transcriptsBySessionId, normalizedQuery, statusFilter, sortOrder) {
        meetings
            .filter { session ->
                statusFilter.includes(session) &&
                    (normalizedQuery.isEmpty() || matchesQuery(session, transcriptsBySessionId[session.id], normalizedQuery))
            }
            .let { list ->
                when (sortOrder) {
                    MeetingSortOrder.NEWEST -> list.sortedByDescending { it.createdAt }
                    MeetingSortOrder.OLDEST -> list.sortedBy { it.createdAt }
                }
            }
    }

    val resultSummary = when {
        meetings.isEmpty() -> "No saved meetings"
        filtered.size == meetings.size -> "${meetings.size} saved"
        else -> "${filtered.size} of ${meetings.size}"
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = MuesliSpacing.s16,
            end = MuesliSpacing.s16,
            top = MuesliSpacing.s16,
            bottom = MuesliSpacing.s16 + bottomBarClearance,
        ),
        verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s16),
    ) {
        // ── Header ──────────────────────────────────────────────────────
        item {
            Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s4)) {
                Text(
                    text = "Meetings",
                    style = MuesliTypography.title1,
                    color = colors.textPrimary,
                )
                Text(
                    text = "Record, write, review.",
                    style = MuesliTypography.callout,
                    color = colors.textSecondary,
                )
            }
        }

        // ── Optional Import Audio from Files action ─────────────────────
        if (onImportAudioClick != null) {
            item {
                val interactionSource = remember { MutableInteractionSource() }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                    modifier = Modifier
                        .muesliPressable(scale = 0.97f, interactionSource = interactionSource)
                        .clickable(
                            interactionSource = interactionSource,
                            indication = null,
                            role = Role.Button,
                            onClick = onImportAudioClick,
                        )
                        .padding(vertical = 4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.FileOpen,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Import Audio from Files",
                        style = MuesliTypography.callout.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.accent,
                    )
                }
            }
        }

        // ── Active recording Return-to-Meeting banner ───────────────────
        if (MeetingRecordingController.isActive) {
            item {
                ReturnToMeetingBanner(
                    onReturn = { openActiveMeeting() },
                )
            }
        } else {
            // ── Start a new meeting ─────────────────────────────────────
            item {
                MuesliSurfaceCard {
                    Column(
                        modifier = Modifier.padding(MuesliSpacing.s16),
                        verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(MuesliCorners.small))
                                    .background(colors.accentSubtle),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Mic,
                                    contentDescription = null,
                                    tint = colors.accent,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Text(
                                text = "Start a new meeting",
                                style = MuesliTypography.headline,
                                color = colors.accent,
                            )
                        }

                        val inputShape = RoundedCornerShape(MuesliCorners.medium)
                        TextField(
                            value = titleInput,
                            onValueChange = { titleInput = it },
                            placeholder = {
                                Text(
                                    text = "Meeting title",
                                    style = MuesliTypography.body,
                                    color = colors.textTertiary,
                                )
                            },
                            textStyle = MuesliTypography.body.copy(color = colors.textPrimary),
                            singleLine = true,
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = colors.surfacePrimary,
                                unfocusedContainerColor = colors.surfacePrimary,
                                focusedTextColor = colors.textPrimary,
                                unfocusedTextColor = colors.textPrimary,
                                cursorColor = colors.accent,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent,
                            ),
                            shape = inputShape,
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(0.5.dp, colors.surfaceBorder, inputShape),
                        )

                        TemplatePicker(
                            selected = selectedTemplate,
                            onSelected = { selectedTemplate = it },
                        )

                        ModelReadinessBanner(
                            model = selectedModel,
                            isDownloaded = modelReady,
                            downloadState = selectedDownloadState,
                            onDownloadOrRetry = { ModelDownloadService.start(context, selectedModel) },
                            onCancel = { ModelDownloadService.cancel(context, selectedModel.id) },
                        )

                        MuesliPrimaryButton(
                            onClick = { startMeeting() },
                            enabled = modelReady,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Mic,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(MuesliSpacing.s8))
                            Text(
                                text = "Start Meeting",
                                style = MuesliTypography.headline,
                            )
                        }
                    }
                }
            }
        }

        // ── Recent meetings header ──────────────────────────────────────
        item {
            Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s4)) {
                Text(
                    text = "Recent Meetings",
                    style = MuesliTypography.title3,
                    color = colors.textPrimary,
                )
                Text(
                    text = resultSummary,
                    style = MuesliTypography.caption,
                    color = colors.textTertiary,
                )
            }
        }

        // ── Search + Status filter & Sort controls ──────────────────────
        item {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                modifier = Modifier.fillMaxWidth(),
            ) {
                val searchShape = RoundedCornerShape(MuesliCorners.medium)
                TextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = {
                        Text(
                            text = "Search meetings",
                            style = MuesliTypography.body,
                            color = colors.textTertiary,
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            tint = colors.textTertiary,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    trailingIcon = if (searchQuery.isNotEmpty()) {
                        {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Clear search",
                                    tint = colors.textTertiary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    } else {
                        null
                    },
                    textStyle = MuesliTypography.body.copy(color = colors.textPrimary),
                    singleLine = true,
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = colors.surfacePrimary,
                        unfocusedContainerColor = colors.surfacePrimary,
                        focusedTextColor = colors.textPrimary,
                        unfocusedTextColor = colors.textPrimary,
                        cursorColor = colors.accent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                    ),
                    shape = searchShape,
                    modifier = Modifier
                        .weight(1f)
                        .border(0.5.dp, colors.surfaceBorder, searchShape),
                )

                Box {
                    val hasActiveFilter = statusFilter != MeetingStatusFilter.ALL || sortOrder != MeetingSortOrder.NEWEST
                    val filterInteraction = remember { MutableInteractionSource() }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(44.dp)
                            .muesliPressable(scale = 0.95f, interactionSource = filterInteraction)
                            .clip(CircleShape)
                            .background(if (hasActiveFilter) colors.accentSubtle else colors.backgroundRaised)
                            .border(
                                0.5.dp,
                                if (hasActiveFilter) colors.accent.copy(alpha = 0.4f) else colors.surfaceBorder,
                                CircleShape,
                            )
                            .semantics { contentDescription = "Filter and sort meetings" }
                            .clickable(
                                interactionSource = filterInteraction,
                                indication = null,
                                role = Role.Button,
                                onClick = { filterMenuExpanded = true },
                            ),
                    ) {
                        Icon(
                            imageVector = Icons.Default.FilterList,
                            contentDescription = null,
                            tint = if (hasActiveFilter) colors.accent else colors.textPrimary,
                            modifier = Modifier.size(20.dp),
                        )
                    }

                    DropdownMenu(
                        expanded = filterMenuExpanded,
                        onDismissRequest = { filterMenuExpanded = false },
                        modifier = Modifier.background(colors.backgroundRaised),
                    ) {
                        MeetingStatusFilter.entries.forEach { filter ->
                            val isSelected = filter == statusFilter
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = filter.label,
                                        style = MuesliTypography.callout.copy(
                                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                        ),
                                        color = if (isSelected) colors.accent else colors.textPrimary,
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = if (isSelected) Icons.Default.Check else filter.icon,
                                        contentDescription = null,
                                        tint = if (isSelected) colors.accent else colors.textSecondary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                },
                                onClick = {
                                    statusFilter = filter
                                    filterMenuExpanded = false
                                },
                            )
                        }

                        HorizontalDivider(color = colors.surfaceBorder)

                        MeetingSortOrder.entries.forEach { order ->
                            val isSelected = order == sortOrder
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = order.label,
                                        style = MuesliTypography.callout.copy(
                                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                        ),
                                        color = if (isSelected) colors.accent else colors.textPrimary,
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = if (isSelected) Icons.Default.Check else order.icon,
                                        contentDescription = null,
                                        tint = if (isSelected) colors.accent else colors.textSecondary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                },
                                onClick = {
                                    sortOrder = order
                                    filterMenuExpanded = false
                                },
                            )
                        }
                    }
                }
            }
        }

        if (filtered.isEmpty()) {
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
                                imageVector = Icons.Default.Groups,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(22.dp),
                            )
                            Text(
                                text = if (meetings.isEmpty()) "No meetings yet" else "No matches",
                                style = MuesliTypography.headline,
                                color = colors.textPrimary,
                            )
                        }
                        Text(
                            text = if (meetings.isEmpty()) {
                                "Recorded meetings stay on this phone and can be transcribed with the local model."
                            } else {
                                "Adjust the search or filter to find another meeting."
                            },
                            style = MuesliTypography.callout,
                            color = colors.textSecondary,
                        )
                    }
                }
            }
        } else {
            items(filtered, key = { it.id }) { meeting ->
                MeetingRow(
                    meeting = meeting,
                    isRetranscribing = meeting.id in retranscribingIds,
                    isResummarizing = meeting.id in resummarizingIds,
                    onClick = { selectedMeetingId = meeting.id },
                )
            }
        }
    }
}

// ─────────────────────────── helpers & enums ───────────────────────────

private fun matchesQuery(
    session: RecordingSession,
    transcript: Transcript?,
    query: String,
): Boolean {
    if (session.title.contains(query, ignoreCase = true)) return true
    if (session.manualNotes.contains(query, ignoreCase = true)) return true
    if (session.phase.contains(query, ignoreCase = true)) return true
    if (session.errorMessage?.contains(query, ignoreCase = true) == true) return true
    if (transcript != null) {
        if (transcript.text.contains(query, ignoreCase = true)) return true
        if (transcript.speakerTranscript.contains(query, ignoreCase = true)) return true
        if (transcript.summaryText.contains(query, ignoreCase = true)) return true
    }
    return false
}

private enum class MeetingStatusFilter(
    val label: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
) {
    ALL("All Statuses", Icons.Default.Groups),
    PROCESSING("Processing", Icons.Default.Mic),
    NEEDS_REVIEW("Needs Review", Icons.Default.Warning),
    ;

    fun includes(session: RecordingSession): Boolean = when (this) {
        ALL -> true
        PROCESSING -> session.phase == "recording" ||
            session.phase == "transcriptionQueued" ||
            session.phase == "transcribing"
        NEEDS_REVIEW -> session.phase == "failed" || session.phase == "cancelled"
    }
}

private enum class MeetingSortOrder(
    val label: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
) {
    NEWEST("Newest", Icons.Default.ArrowDownward),
    OLDEST("Oldest", Icons.Default.ArrowUpward),
}

// ─────────────────────────── components ───────────────────────────

@Composable
private fun ReturnToMeetingBanner(
    onReturn: () -> Unit,
) {
    val colors = MuesliTheme.colors
    val isFinalizing = MeetingRecordingController.isFinalizing
    val tint = if (isFinalizing) colors.transcribing else colors.recording

    val infiniteTransition = rememberInfiniteTransition(label = "meeting-banner-pulse")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.95f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "meeting-banner-dot",
    )

    val interactionSource = remember { MutableInteractionSource() }
    MuesliSurfaceCard(
        borderColor = tint.copy(alpha = 0.4f),
        modifier = Modifier.muesliPressable(scale = 0.98f, interactionSource = interactionSource),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    role = Role.Button,
                    enabled = MeetingRecordingController.activeSessionId != null,
                    onClick = onReturn,
                )
                .padding(MuesliSpacing.s12),
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(tint.copy(alpha = if (isFinalizing) 0.7f else pulseAlpha)),
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = MeetingRecordingController.meetingTitle.ifBlank { "Live meeting" },
                    style = MuesliTypography.headline,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (isFinalizing) "Finishing transcription" else "Recording · Tap to return",
                    style = MuesliTypography.captionMedium,
                    color = tint,
                    maxLines = 1,
                )
            }

            MuesliElapsedBadge(
                elapsedSeconds = MeetingRecordingController.elapsedSeconds,
                color = tint,
            )

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .defaultMinSize(minHeight = 36.dp)
                    .clip(RoundedCornerShape(MuesliCorners.small))
                    .background(tint)
                    .padding(horizontal = MuesliSpacing.s12, vertical = 6.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "Return",
                        style = MuesliTypography.captionMedium,
                        color = Color.White,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TemplatePicker(
    selected: MeetingTemplate,
    onSelected: (MeetingTemplate) -> Unit,
) {
    val colors = MuesliTheme.colors
    var expanded by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(MuesliCorners.medium)
    val interactionSource = remember { MutableInteractionSource() }

    Box {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
            modifier = Modifier
                .fillMaxWidth()
                .muesliPressable(scale = 0.99f, interactionSource = interactionSource)
                .clip(shape)
                .background(colors.surfacePrimary, shape)
                .border(0.5.dp, colors.surfaceBorder, shape)
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    role = Role.DropdownList,
                    onClick = { expanded = true },
                )
                .padding(MuesliSpacing.s12),
        ) {
            Icon(
                imageVector = Icons.Default.Description,
                contentDescription = null,
                tint = colors.accent,
                modifier = Modifier.size(20.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = selected.label,
                    style = MuesliTypography.headline,
                    color = colors.textPrimary,
                )
                Text(
                    text = selected.detail,
                    style = MuesliTypography.caption,
                    color = colors.textSecondary,
                )
            }
            Icon(
                imageVector = Icons.Default.UnfoldMore,
                contentDescription = "Choose template",
                tint = colors.textTertiary,
                modifier = Modifier.size(18.dp),
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.background(colors.backgroundRaised),
        ) {
            MeetingTemplate.entries.forEach { template ->
                DropdownMenuItem(
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = template.label,
                                style = MuesliTypography.callout.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.textPrimary,
                            )
                            Text(
                                text = template.detail,
                                style = MuesliTypography.caption,
                                color = colors.textSecondary,
                            )
                        }
                    },
                    onClick = {
                        onSelected(template)
                        expanded = false
                    },
                )
            }
        }
    }
}

@Composable
private fun MeetingRow(
    meeting: RecordingSession,
    isRetranscribing: Boolean,
    isResummarizing: Boolean,
    onClick: () -> Unit,
) {
    val colors = MuesliTheme.colors
    val interactionSource = remember { MutableInteractionSource() }

    val (badgeText, badgeColor) = when {
        isRetranscribing -> "Processing" to colors.transcribing
        isResummarizing -> "Summarizing" to colors.transcribing
        meeting.phase == "completed" -> "Complete" to colors.success
        meeting.phase == "recording" -> "Live" to colors.recording
        meeting.phase == "transcriptionQueued" -> "Queued" to colors.transcribing
        meeting.phase == "transcribing" -> "Processing" to colors.transcribing
        meeting.phase == "failed" -> "Failed" to colors.destructive
        meeting.phase == "cancelled" -> "Cancelled" to colors.textTertiary
        else -> meeting.phase to colors.textSecondary
    }

    val subtitle = remember(meeting.createdAt) {
        SimpleDateFormat("h:mm a · d MMM yyyy", Locale.getDefault()).format(Date(meeting.createdAt))
    }

    MuesliSurfaceCard(
        modifier = Modifier.muesliPressable(scale = 0.98f, interactionSource = interactionSource),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    role = Role.Button,
                    onClick = onClick,
                )
                .padding(horizontal = MuesliSpacing.s16, vertical = MuesliSpacing.s12),
        ) {
            Icon(
                imageVector = Icons.Default.Groups,
                contentDescription = null,
                tint = colors.accent,
                modifier = Modifier.size(24.dp),
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s4),
            ) {
                Text(
                    text = meeting.title,
                    style = MuesliTypography.headline,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MuesliTypography.caption,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .height(26.dp)
                    .clip(CircleShape)
                    .background(badgeColor.copy(alpha = 0.12f))
                    .border(0.5.dp, badgeColor.copy(alpha = 0.24f), CircleShape)
                    .padding(horizontal = MuesliSpacing.s8),
            ) {
                Text(
                    text = badgeText,
                    style = MuesliTypography.captionMedium,
                    color = badgeColor,
                    maxLines = 1,
                )
            }

            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = colors.textTertiary,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}
