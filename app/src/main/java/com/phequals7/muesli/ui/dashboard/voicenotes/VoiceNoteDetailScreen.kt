package com.phequals7.muesli.ui.dashboard.voicenotes

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.phequals7.muesli.data.SharedStore
import com.phequals7.muesli.data.entity.DictationResult
import com.phequals7.muesli.data.entity.RecordingSession
import com.phequals7.muesli.model.SpeechModels
import com.phequals7.muesli.theme.LocalMuesliBottomBarClearance
import com.phequals7.muesli.theme.MuesliCorners
import com.phequals7.muesli.theme.MuesliSpacing
import com.phequals7.muesli.theme.MuesliTheme
import com.phequals7.muesli.theme.MuesliTypography
import com.phequals7.muesli.ui.components.MuesliGlassIconButton
import com.phequals7.muesli.ui.components.MuesliSurfaceCard
import com.phequals7.muesli.ui.dashboard.meetings.MeetingAudioPlayer
import com.phequals7.muesli.voicenotes.VoiceNoteAudioManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Voice note detail screen — Android counterpart of iOS `DictationAudioDetailView`.
 * Hosts the reusable 72-bar `MeetingAudioPlayer`, Share Audio (`FileProvider`),
 * Save to Device (`CreateDocument`), Re-transcribe with confirmation, Delete Audio
 * Only with confirmation, and selectable transcript card with Copy.
 */
@Composable
fun VoiceNoteDetailScreen(
    store: SharedStore,
    dictation: DictationResult,
    session: RecordingSession,
    onBack: () -> Unit,
    onAudioDeleted: () -> Unit = onBack,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MuesliTheme.colors
    val bottomClearance = LocalMuesliBottomBarClearance.current

    val retranscribingIds by VoiceNoteAudioManager.retranscribingIds.collectAsState()
    val errorsBySessionId by VoiceNoteAudioManager.errorsBySessionId.collectAsState()
    val isRetranscribing = session.id in retranscribingIds
    val retranscribeError = errorsBySessionId[session.id]

    val selectedModel = remember { SpeechModels.selected(context) }
    val audioFile = remember(session.audioFileName) {
        VoiceNoteAudioManager.audioFileFor(context, session)
    }

    var liveTranscriptText by remember(session.id, dictation.text) {
        mutableStateOf(dictation.text)
    }
    var exportStatus by remember { mutableStateOf<String?>(null) }
    var showRetranscribeConfirm by remember { mutableStateOf(false) }
    var showDeleteAudioConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(session.id) {
        store.getTranscriptForSessionFlow(session.id).collect { transcript ->
            if (transcript != null) {
                liveTranscriptText = transcript.text
            }
        }
    }

    LaunchedEffect(dictation.text) {
        if (liveTranscriptText.isEmpty() && dictation.text.isNotEmpty()) {
            liveTranscriptText = dictation.text
        }
    }

    val durationMs = remember(dictation.durationMs, session.startedAt, session.endedAt, audioFile) {
        when {
            dictation.durationMs > 0L -> dictation.durationMs
            session.startedAt != null && session.endedAt != null && session.endedAt > session.startedAt ->
                session.endedAt - session.startedAt
            audioFile != null -> VoiceNoteAudioManager.wavDurationMs(audioFile)
            else -> 0L
        }
    }

    val dateLine = remember(dictation.createdAt) {
        SimpleDateFormat("d MMM yyyy 'at' h:mm a", Locale.getDefault())
            .format(Date(dictation.createdAt))
    }

    val saveDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("audio/wav"),
    ) { targetUri ->
        val sourceFile = audioFile ?: return@rememberLauncherForActivityResult
        if (targetUri == null) return@rememberLauncherForActivityResult

        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    FileInputStream(sourceFile).use { input ->
                        val out = context.contentResolver.openOutputStream(targetUri)
                            ?: error("Could not open destination stream")
                        out.use { output ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                output.write(buf, 0, read)
                            }
                            output.flush()
                        }
                    }
                }.isSuccess
            }
            exportStatus = if (saved) "Saved to device" else "Save failed"
        }
    }

    fun copyTranscript() {
        val textToCopy = liveTranscriptText.ifBlank { dictation.text }
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("Voice Note", textToCopy))
        Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
    }

    fun shareAudio() {
        val file = audioFile ?: return
        val uri = try {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        } catch (_: IllegalArgumentException) {
            Toast.makeText(context, "Unable to share audio file", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "audio/wav"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            context.startActivity(Intent.createChooser(intent, "Share voice note audio"))
        }.onFailure {
            Toast.makeText(context, "No app available to share audio", Toast.LENGTH_SHORT).show()
        }
    }

    if (showRetranscribeConfirm) {
        AlertDialog(
            onDismissRequest = { showRetranscribeConfirm = false },
            containerColor = colors.backgroundRaised,
            shape = RoundedCornerShape(MuesliCorners.large),
            title = {
                Text(
                    text = "Re-transcribe with ${selectedModel.shortName}?",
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
                        scope.launch {
                            VoiceNoteAudioManager.retranscribe(context, session.id, store)
                        }
                    },
                ) {
                    Text(
                        text = "Re-transcribe",
                        color = colors.accent,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showRetranscribeConfirm = false }) {
                    Text("Cancel", color = colors.textSecondary)
                }
            },
        )
    }

    if (showDeleteAudioConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteAudioConfirm = false },
            containerColor = colors.backgroundRaised,
            shape = RoundedCornerShape(MuesliCorners.large),
            title = {
                Text(
                    text = "Delete saved audio?",
                    style = MuesliTypography.headline,
                    color = colors.textPrimary,
                )
            },
            text = {
                Text(
                    text = "This removes only the local audio recording. The transcript and voice note stay in history.",
                    style = MuesliTypography.callout,
                    color = colors.textSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteAudioConfirm = false
                        scope.launch {
                            val ok = VoiceNoteAudioManager.deleteAudio(context, session, store)
                            if (ok) {
                                Toast.makeText(context, "Saved audio deleted", Toast.LENGTH_SHORT).show()
                                onAudioDeleted()
                            } else {
                                exportStatus = "Audio delete failed"
                            }
                        }
                    },
                ) {
                    Text(
                        text = "Delete Audio Only",
                        color = colors.destructive,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteAudioConfirm = false }) {
                    Text("Cancel", color = colors.textSecondary)
                }
            },
        )
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Top navigation bar
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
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
            Text(
                text = "Voice Note",
                style = MuesliTypography.headline,
                color = colors.textPrimary,
                modifier = Modifier.weight(1f),
            )
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = MuesliSpacing.s16,
                end = MuesliSpacing.s16,
                top = MuesliSpacing.s8,
                bottom = MuesliSpacing.s16 + bottomClearance,
            ),
            verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s16),
        ) {
            // Header
            item {
                Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s4)) {
                    Text(
                        text = session.title.ifBlank { "Quick Note" },
                        style = MuesliTypography.title2,
                        color = colors.textPrimary,
                    )
                    Text(
                        text = dateLine,
                        style = MuesliTypography.callout,
                        color = colors.textSecondary,
                    )
                }
            }

            // Inline re-transcribing banner
            if (isRetranscribing) {
                item {
                    MuesliSurfaceCard(cornerRadius = MuesliCorners.medium) {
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
                                color = colors.accent,
                            )
                            Text(
                                text = "Re-transcribing with ${selectedModel.shortName}…",
                                style = MuesliTypography.captionMedium,
                                color = colors.textPrimary,
                            )
                        }
                    }
                }
            }

            // Dismissible error banner
            if (!retranscribeError.isNullOrBlank()) {
                item {
                    MuesliSurfaceCard(
                        cornerRadius = MuesliCorners.medium,
                        borderColor = colors.destructive.copy(alpha = 0.35f),
                    ) {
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
                                text = retranscribeError,
                                style = MuesliTypography.caption,
                                color = colors.textPrimary,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(
                                onClick = { VoiceNoteAudioManager.clearError(session.id) },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Dismiss error",
                                    tint = colors.textTertiary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }

            // Recording card
            item {
                MuesliSurfaceCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(MuesliSpacing.s16),
                        verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "Recording",
                                style = MuesliTypography.title3,
                                color = colors.textPrimary,
                                modifier = Modifier.weight(1f),
                            )
                            if (durationMs > 0L) {
                                Text(
                                    text = formatDurationMs(durationMs),
                                    style = MuesliTypography.captionMedium.copy(fontFeatureSettings = "tnum"),
                                    color = colors.textTertiary,
                                )
                            }
                        }

                        if (audioFile != null) {
                            MeetingAudioPlayer(audioFile = audioFile)

                            // Share / Save / Delete Audio actions
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s4),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                TextButton(
                                    onClick = ::shareAudio,
                                    contentPadding = PaddingValues(horizontal = MuesliSpacing.s8, vertical = 4.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Share,
                                        contentDescription = null,
                                        tint = colors.accent,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Share", style = MuesliTypography.captionMedium, color = colors.accent)
                                }

                                TextButton(
                                    onClick = { saveDocumentLauncher.launch(audioFile.name) },
                                    contentPadding = PaddingValues(horizontal = MuesliSpacing.s8, vertical = 4.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.FolderOpen,
                                        contentDescription = null,
                                        tint = colors.accent,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Save", style = MuesliTypography.captionMedium, color = colors.accent)
                                }

                                Spacer(modifier = Modifier.weight(1f))

                                TextButton(
                                    onClick = { showDeleteAudioConfirm = true },
                                    enabled = !isRetranscribing,
                                    contentPadding = PaddingValues(horizontal = MuesliSpacing.s8, vertical = 4.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Delete,
                                        contentDescription = null,
                                        tint = if (isRetranscribing) colors.textTertiary else colors.destructive,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = "Delete Audio",
                                        style = MuesliTypography.captionMedium,
                                        color = if (isRetranscribing) colors.textTertiary else colors.destructive,
                                    )
                                }
                            }

                            // Re-transcribe CTA
                            OutlinedButton(
                                onClick = { showRetranscribeConfirm = true },
                                enabled = !isRetranscribing,
                                shape = RoundedCornerShape(MuesliCorners.medium),
                                border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.4f)),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.accent),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.GraphicEq,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(MuesliSpacing.s8))
                                Text(
                                    text = if (isRetranscribing) "Re-transcribing…" else "Re-transcribe",
                                    style = MuesliTypography.headline,
                                )
                            }

                            session.audioFileName?.let { fileName ->
                                Text(
                                    text = fileName,
                                    style = MuesliTypography.caption,
                                    color = colors.textTertiary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            exportStatus?.let { status ->
                                Text(
                                    text = status,
                                    style = MuesliTypography.caption,
                                    color = colors.textSecondary,
                                )
                            }
                        } else {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s4),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = MuesliSpacing.s16),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.GraphicEq,
                                    contentDescription = null,
                                    tint = colors.textTertiary,
                                    modifier = Modifier.size(28.dp),
                                )
                                Text(
                                    text = "Recording unavailable",
                                    style = MuesliTypography.headline,
                                    color = colors.textPrimary,
                                )
                                Text(
                                    text = "This voice note's local audio file has been removed.",
                                    style = MuesliTypography.caption,
                                    color = colors.textSecondary,
                                )
                            }
                        }
                    }
                }
            }

            // Transcript card
            item {
                MuesliSurfaceCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(MuesliSpacing.s16),
                        verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "Transcript",
                                style = MuesliTypography.title3,
                                color = colors.textPrimary,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = ::copyTranscript,
                                contentPadding = PaddingValues(horizontal = MuesliSpacing.s8, vertical = 4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ContentCopy,
                                    contentDescription = null,
                                    tint = colors.accent,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = "Copy",
                                    style = MuesliTypography.captionMedium,
                                    color = colors.accent,
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(MuesliSpacing.s4))

                        val display = liveTranscriptText.ifBlank { dictation.text }
                        SelectionContainer {
                            Text(
                                text = display.ifBlank { "No speech detected." },
                                style = MuesliTypography.transcript,
                                color = if (display.isBlank()) colors.textTertiary else colors.textPrimary,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun formatDurationMs(durationMs: Long): String {
    val totalSeconds = (durationMs / 1000L).coerceAtLeast(0L)
    return String.format(Locale.US, "%d:%02d", totalSeconds / 60L, totalSeconds % 60L)
}
