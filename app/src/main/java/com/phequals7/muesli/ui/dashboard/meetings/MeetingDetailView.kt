package com.phequals7.muesli.ui.dashboard.meetings

import android.content.Intent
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.phequals7.muesli.data.SharedStore
import com.phequals7.muesli.data.entity.RecordingSession
import com.phequals7.muesli.meetings.MeetingTemplate
import com.phequals7.muesli.theme.LocalMuesliBottomBarClearance
import com.phequals7.muesli.theme.MuesliCorners
import com.phequals7.muesli.theme.MuesliSpacing
import com.phequals7.muesli.theme.MuesliTheme
import com.phequals7.muesli.theme.MuesliTypography
import com.phequals7.muesli.ui.components.MuesliGlassIconButton
import com.phequals7.muesli.ui.components.MuesliSurfaceCard
import com.phequals7.muesli.ui.components.muesliPressable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Meeting detail — summary (markdown), speaker-attributed transcript,
 * manual notes, interactive WAV playback, and share/delete with confirmation.
 */
@Composable
fun MeetingDetailView(
    store: SharedStore,
    meeting: RecordingSession,
    onBack: () -> Unit,
    onDeleted: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MuesliTheme.colors
    val bottomBarClearance = LocalMuesliBottomBarClearance.current

    var transcriptText by remember { mutableStateOf<String?>(null) }
    var notes by remember { mutableStateOf(meeting.manualNotes) }
    var showDeleteConfirmation by remember { mutableStateOf(false) }
    var activeSection by remember {
        mutableStateOf(if (meeting.summaryText.isNotBlank()) MeetingSection.SUMMARY else MeetingSection.TRANSCRIPT)
    }

    LaunchedEffect(meeting.id) {
        store.getTranscriptForSessionFlow(meeting.id).collect { transcriptText = it?.text }
    }

    // Debounced notes persistence
    LaunchedEffect(notes) {
        if (notes == meeting.manualNotes) return@LaunchedEffect
        delay(600)
        store.updateRecordingSession(meeting.copy(manualNotes = notes))
    }

    val template = MeetingTemplate.fromId(meeting.templateId)
    // Retained meeting audio file, if audio retention kept one on disk.
    val audioFile = remember(meeting.audioFileName) {
        meeting.audioFileName?.let { File(context.filesDir, "meetings/$it") }
    }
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

    fun shareMeeting() {
        val body = buildString {
            append(meeting.title).append("\n").append(dateLine).append("\n\n")
            if (meeting.summaryText.isNotBlank()) append(meeting.summaryText).append("\n\n")
            if (notes.isNotBlank()) append("## Written Notes\n").append(notes).append("\n\n")
            if (!transcriptText.isNullOrBlank()) append("## Transcript\n").append(transcriptText)
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, meeting.title)
            putExtra(Intent.EXTRA_TEXT, body)
        }
        context.startActivity(Intent.createChooser(intent, "Share meeting"))
    }

    if (showDeleteConfirmation) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirmation = false },
            containerColor = colors.backgroundRaised,
            titleContentColor = colors.textPrimary,
            textContentColor = colors.textSecondary,
            shape = RoundedCornerShape(MuesliCorners.large),
            title = {
                Text(
                    text = "Delete this meeting?",
                    style = MuesliTypography.headline,
                    color = colors.textPrimary,
                )
            },
            text = {
                Text(
                    text = "This removes the meeting, transcript, notes, and any retained audio from local history.",
                    style = MuesliTypography.callout,
                    color = colors.textSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirmation = false
                        scope.launch {
                            store.deleteRecordingSession(meeting)
                            onDeleted()
                        }
                    },
                ) {
                    Text(
                        text = "Delete Meeting",
                        style = MuesliTypography.headline,
                        color = colors.destructive,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirmation = false }) {
                    Text(
                        text = "Cancel",
                        style = MuesliTypography.callout,
                        color = colors.textSecondary,
                    )
                }
            },
        )
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Top bar: back / share / delete
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = MuesliSpacing.s16, vertical = MuesliSpacing.s8),
        ) {
            MuesliGlassIconButton(
                onClick = onBack,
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
            MuesliGlassIconButton(
                onClick = { shareMeeting() },
                tint = colors.accent,
                contentDescription = "Share meeting",
            ) {
                Icon(
                    imageVector = Icons.Default.Share,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(18.dp),
                )
            }
            MuesliGlassIconButton(
                onClick = { showDeleteConfirmation = true },
                tint = colors.destructive,
                contentDescription = "Delete meeting",
            ) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = null,
                    tint = colors.destructive,
                    modifier = Modifier.size(18.dp),
                )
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
            item {
                Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s4)) {
                    Text(
                        text = meeting.title,
                        style = MuesliTypography.title2,
                        color = colors.textPrimary,
                    )
                    Text(
                        text = dateLine,
                        style = MuesliTypography.caption,
                        color = colors.textSecondary,
                    )
                    if (meeting.errorMessage != null) {
                        Spacer(modifier = Modifier.height(MuesliSpacing.s4))
                        Text(
                            text = meeting.errorMessage,
                            style = MuesliTypography.caption,
                            color = colors.destructive,
                            modifier = Modifier
                                .clip(RoundedCornerShape(MuesliCorners.small))
                                .background(colors.destructiveSubtle)
                                .border(0.5.dp, colors.destructive.copy(alpha = 0.25f), RoundedCornerShape(MuesliCorners.small))
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                }
            }

            // Retained meeting audio playback (only when a WAV was actually kept)
            if (audioFile != null && audioFile.exists()) {
                item { MeetingAudioPlayer(audioFile) }
            }

            // Section picker: Summary / Transcript / Notes
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(CircleShape)
                        .background(colors.surfacePrimary)
                        .border(0.5.dp, colors.surfaceBorder, CircleShape)
                        .padding(MuesliSpacing.s4),
                    horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s4),
                ) {
                    MeetingSection.entries.forEach { section ->
                        val selected = section == activeSection
                        val interactionSource = remember { MutableInteractionSource() }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1f)
                                .muesliPressable(scale = 0.97f, interactionSource = interactionSource)
                                .clip(CircleShape)
                                .background(if (selected) colors.surfaceSelected else Color.Transparent)
                                .clickable(
                                    interactionSource = interactionSource,
                                    indication = null,
                                    role = Role.Tab,
                                    onClick = { activeSection = section },
                                )
                                .padding(vertical = MuesliSpacing.s8),
                        ) {
                            Text(
                                text = section.label,
                                style = MuesliTypography.captionMedium,
                                color = if (selected) colors.accent else colors.textSecondary,
                            )
                        }
                    }
                }
            }

            item {
                when (activeSection) {
                    MeetingSection.SUMMARY -> MuesliSurfaceCard {
                        Column(modifier = Modifier.padding(MuesliSpacing.s16)) {
                            when (meeting.summaryState) {
                                "completed", "failed" -> MarkdownText(text = meeting.summaryText)
                                "generating" -> Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = colors.accent,
                                    )
                                    Text(
                                        text = "Generating meeting notes...",
                                        style = MuesliTypography.callout,
                                        color = colors.textSecondary,
                                    )
                                }
                                else -> Text(
                                    text = "No AI summary for this meeting. Enable Meeting Summaries and sign in from Settings → AI Summaries before your next meeting.",
                                    style = MuesliTypography.callout,
                                    color = colors.textSecondary,
                                )
                            }
                        }
                    }

                    MeetingSection.TRANSCRIPT -> MuesliSurfaceCard {
                        Column(modifier = Modifier.padding(MuesliSpacing.s16)) {
                            if (transcriptText.isNullOrBlank()) {
                                Text(
                                    text = if (meeting.phase == "completed") {
                                        "No speech was transcribed."
                                    } else {
                                        "No transcript yet."
                                    },
                                    style = MuesliTypography.callout,
                                    color = colors.textSecondary,
                                )
                            } else {
                                SpeakerTranscriptView(text = transcriptText!!)
                            }
                        }
                    }

                    MeetingSection.NOTES -> MuesliSurfaceCard {
                        TextField(
                            value = notes,
                            onValueChange = { notes = it },
                            placeholder = {
                                Text(
                                    text = "Write notes for this meeting...",
                                    style = MuesliTypography.body,
                                    color = colors.textTertiary,
                                )
                            },
                            textStyle = MuesliTypography.body.copy(color = colors.textPrimary),
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                                focusedTextColor = colors.textPrimary,
                                unfocusedTextColor = colors.textPrimary,
                                cursorColor = colors.accent,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 200.dp),
                        )
                    }
                }
            }
        }
    }
}

private enum class MeetingSection(val label: String) {
    SUMMARY("Summary"),
    TRANSCRIPT("Transcript"),
    NOTES("Notes"),
}
