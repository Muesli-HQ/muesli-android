package com.phequals7.muesli.ui.dashboard.meetings

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import com.phequals7.muesli.data.SharedStore
import com.phequals7.muesli.data.entity.RecordingSession
import com.phequals7.muesli.meetings.MeetingRecordingController
import com.phequals7.muesli.meetings.MeetingTemplate
import com.phequals7.muesli.model.ModelManager
import com.phequals7.muesli.model.SpeechModels
import com.phequals7.muesli.theme.LocalMuesliBottomBarClearance
import com.phequals7.muesli.theme.MuesliCorners
import com.phequals7.muesli.theme.MuesliSpacing
import com.phequals7.muesli.theme.MuesliTheme
import com.phequals7.muesli.theme.MuesliTypography
import com.phequals7.muesli.ui.components.MuesliElapsedBadge
import com.phequals7.muesli.ui.components.MuesliHaptics
import com.phequals7.muesli.ui.components.MuesliInlineWaveform
import com.phequals7.muesli.ui.components.MuesliPrimaryButton
import com.phequals7.muesli.ui.components.MuesliSurfaceCard
import com.phequals7.muesli.ui.components.MuesliWaveformMode
import com.phequals7.muesli.ui.components.muesliPressable
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Meetings home — port of the muesli-ios MeetingsView:
 * start-a-new-meeting card (title + template), the live recording surface,
 * and searchable recent meetings with compact status capsules.
 */
@Composable
fun MeetingsTab(
    store: SharedStore,
    onNavigateToSettings: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val colors = MuesliTheme.colors
    val bottomBarClearance = LocalMuesliBottomBarClearance.current

    var meetings by remember { mutableStateOf(emptyList<RecordingSession>()) }
    var selectedMeetingId by remember { mutableStateOf<String?>(null) }

    var titleInput by remember { mutableStateOf("") }
    var selectedTemplate by remember { mutableStateOf(MeetingTemplate.fromId(store.defaultMeetingTemplate)) }
    var searchQuery by remember { mutableStateOf("") }

    val modelReady = remember { ModelManager(context.applicationContext).isDownloaded() }

    LaunchedEffect(Unit) {
        store.getRecordingSessionsFlow().collect { meetings = it.filter { s -> s.kind == "meeting" } }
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
        MeetingRecordingController.start(context, UUID.randomUUID().toString(), title, selectedTemplate.id)
        titleInput = ""
    }

    val selectedMeeting = selectedMeetingId?.let { id -> meetings.firstOrNull { it.id == id } }
    if (selectedMeeting != null) {
        MeetingDetailView(
            store = store,
            meeting = selectedMeeting,
            onBack = { selectedMeetingId = null },
            onDeleted = { selectedMeetingId = null },
        )
        return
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

        // ── Active recording surface ────────────────────────────────────
        if (MeetingRecordingController.isActive) {
            item {
                ActiveMeetingCard(
                    onStop = {
                        MuesliHaptics.dictationStop(view)
                        MeetingRecordingController.stop(context)
                    },
                    onDiscard = { MeetingRecordingController.discard(context) },
                )
            }
        }

        // ── Start a new meeting ─────────────────────────────────────────
        if (!MeetingRecordingController.isActive) {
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

                        if (!modelReady) {
                            Text(
                                text = "Requires the ${SpeechModels.selected(context).shortName} model — download it from Settings first.",
                                style = MuesliTypography.caption,
                                color = colors.destructive,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(MuesliCorners.small))
                                    .clickable { onNavigateToSettings() }
                                    .padding(vertical = 2.dp),
                            )
                        }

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

        // ── Recent meetings ─────────────────────────────────────────────
        item {
            Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s4)) {
                Text(
                    text = "Recent Meetings",
                    style = MuesliTypography.title3,
                    color = colors.textPrimary,
                )
                Text(
                    text = if (meetings.isEmpty()) "No saved meetings" else "${meetings.size} saved",
                    style = MuesliTypography.caption,
                    color = colors.textTertiary,
                )
            }
        }

        item {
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
                    .fillMaxWidth()
                    .border(0.5.dp, colors.surfaceBorder, searchShape),
            )
        }

        val filtered = meetings.filter {
            searchQuery.isBlank() ||
                it.title.contains(searchQuery, ignoreCase = true) ||
                it.manualNotes.contains(searchQuery, ignoreCase = true)
        }

        if (filtered.isEmpty()) {
            item {
                MuesliSurfaceCard {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(MuesliSpacing.s24),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Groups,
                            contentDescription = null,
                            tint = colors.textTertiary,
                            modifier = Modifier.size(32.dp),
                        )
                        Text(
                            text = if (meetings.isEmpty()) "No meetings recorded" else "No matches",
                            style = MuesliTypography.headline,
                            color = colors.textPrimary,
                        )
                        if (meetings.isEmpty()) {
                            Text(
                                text = "Start a meeting above to capture notes.",
                                style = MuesliTypography.callout,
                                color = colors.textSecondary,
                            )
                        }
                    }
                }
            }
        } else {
            items(filtered, key = { it.id }) { meeting ->
                MeetingRow(
                    meeting = meeting,
                    onClick = { selectedMeetingId = meeting.id },
                )
            }
        }
    }
}

// ─────────────────────────── components ───────────────────────────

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
                imageVector = Icons.Default.ArrowDropDown,
                contentDescription = "Choose template",
                tint = colors.textSecondary,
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
private fun ActiveMeetingCard(
    onStop: () -> Unit,
    onDiscard: () -> Unit,
) {
    val colors = MuesliTheme.colors
    val isFinalizing = MeetingRecordingController.isFinalizing
    val discardInteraction = remember { MutableInteractionSource() }
    val stopInteraction = remember { MutableInteractionSource() }

    MuesliSurfaceCard(
        borderColor = (if (isFinalizing) colors.transcribing else colors.recording).copy(alpha = 0.4f),
    ) {
        Column(
            modifier = Modifier.padding(MuesliSpacing.s20),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = MeetingRecordingController.meetingTitle,
                        style = MuesliTypography.headline,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = if (isFinalizing) "Finishing" else "Recording",
                        style = MuesliTypography.captionMedium,
                        color = if (isFinalizing) colors.transcribing else colors.recording,
                    )
                }
                MuesliElapsedBadge(
                    elapsedSeconds = MeetingRecordingController.elapsedSeconds,
                    color = colors.recording,
                )
            }

            // Live waveform surface
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = MuesliSpacing.s16)
                    .clip(RoundedCornerShape(MuesliCorners.large))
                    .background(colors.surfacePrimary)
                    .border(0.5.dp, colors.surfaceBorder, RoundedCornerShape(MuesliCorners.large))
                    .padding(vertical = MuesliSpacing.s16, horizontal = MuesliSpacing.s12),
            ) {
                MuesliInlineWaveform(
                    mode = if (isFinalizing) MuesliWaveformMode.Waiting else MuesliWaveformMode.Level,
                    color = colors.brandBlue,
                    level = if (isFinalizing) null else MeetingRecordingController.inputLevel,
                    barCount = 32,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                )
                Spacer(modifier = Modifier.height(MuesliSpacing.s8))
                Text(
                    text = if (isFinalizing) "Transcribing remaining audio" else "Listening",
                    style = MuesliTypography.caption,
                    color = colors.textSecondary,
                )
            }

            // Discard + Stop controls
            val buttonShape = RoundedCornerShape(MuesliCorners.medium)
            Row(
                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .muesliPressable(
                            scale = 0.97f,
                            interactionSource = if (!isFinalizing) discardInteraction else null,
                        )
                        .alpha(if (isFinalizing) 0.5f else 1f)
                        .clip(buttonShape)
                        .background(colors.destructiveSubtle, buttonShape)
                        .border(0.5.dp, colors.destructive.copy(alpha = 0.35f), buttonShape)
                        .clickable(
                            interactionSource = discardInteraction,
                            indication = null,
                            enabled = !isFinalizing,
                            role = Role.Button,
                            onClick = onDiscard,
                        )
                        .padding(vertical = MuesliSpacing.s12),
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = null,
                        tint = colors.destructive,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Discard",
                        style = MuesliTypography.captionMedium,
                        color = colors.destructive,
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .weight(2f)
                        .defaultMinSize(minHeight = 48.dp)
                        .muesliPressable(
                            scale = 0.97f,
                            interactionSource = if (!isFinalizing) stopInteraction else null,
                        )
                        .alpha(if (isFinalizing) 0.65f else 1f)
                        .clip(buttonShape)
                        .background(colors.recordingStop, buttonShape)
                        .clickable(
                            interactionSource = stopInteraction,
                            indication = null,
                            enabled = !isFinalizing,
                            role = Role.Button,
                            onClick = onStop,
                        )
                        .padding(vertical = MuesliSpacing.s12),
                ) {
                    Icon(
                        imageVector = Icons.Default.Stop,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(16.dp),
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
}

@Composable
private fun MeetingRow(
    meeting: RecordingSession,
    onClick: () -> Unit,
) {
    val colors = MuesliTheme.colors
    val interactionSource = remember { MutableInteractionSource() }

    val (badgeText, badgeColor) = when (meeting.phase) {
        "completed" -> "Complete" to colors.success
        "recording" -> "Live" to colors.recording
        "transcribing" -> "Processing" to colors.transcribing
        "failed" -> "Failed" to colors.destructive
        "cancelled" -> "Cancelled" to colors.textTertiary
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
