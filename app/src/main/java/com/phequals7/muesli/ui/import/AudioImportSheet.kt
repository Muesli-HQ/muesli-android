package com.phequals7.muesli.ui.`import`

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.phequals7.muesli.audio.AudioFileImporter
import com.phequals7.muesli.audio.AudioImportDestination
import com.phequals7.muesli.data.SharedStore
import com.phequals7.muesli.engine.SherpaRecognizerHolder
import com.phequals7.muesli.model.ModelManager
import com.phequals7.muesli.model.SpeechModel
import com.phequals7.muesli.model.SpeechModels
import com.phequals7.muesli.theme.MuesliCorners
import com.phequals7.muesli.theme.MuesliSpacing
import com.phequals7.muesli.theme.MuesliTheme
import com.phequals7.muesli.theme.MuesliTypography
import com.phequals7.muesli.ui.components.MuesliPrimaryButton
import com.phequals7.muesli.ui.components.MuesliSurfaceCard
import com.phequals7.muesli.ui.components.muesliPressable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * Audio import modal sheet mirroring iOS `AudioImportView.swift`.
 *
 * Allows choosing an audio/MP4 file (when [initialUri] is null), selecting destination
 * (Voice Note or Meeting), choosing among downloaded speech models, and running
 * bounded-memory conversion + on-device transcription with cancellation and error details.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AudioImportSheet(
    store: SharedStore,
    initialUri: Uri? = null,
    initialDestination: AudioImportDestination = AudioImportDestination.VOICE_NOTE,
    onImported: (AudioFileImporter.ImportResult) -> Unit = {},
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val colors = MuesliTheme.colors
    val scope = rememberCoroutineScope()

    val downloadedModels = remember {
        SpeechModels.all.filter { ModelManager(context.applicationContext, it).isDownloaded() }
    }

    var selectedModel by remember {
        val current = SpeechModels.selected(context)
        mutableStateOf(
            if (downloadedModels.any { it.id == current.id }) current
            else downloadedModels.firstOrNull() ?: current
        )
    }
    var modelMenuExpanded by remember { mutableStateOf(false) }

    var selectedUri by remember(initialUri) { mutableStateOf(initialUri) }
    var fileName by remember { mutableStateOf("") }
    var destination by remember(initialDestination) { mutableStateOf(initialDestination) }

    var isImporting by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("Converting audio…") }
    var progressFraction by remember { mutableStateOf<Float?>(null) }
    var activeJob by remember { mutableStateOf<Job?>(null) }

    var errorMessage by remember { mutableStateOf<String?>(null) }
    var errorDetails by remember { mutableStateOf<String?>(null) }
    var showErrorDetails by remember { mutableStateOf(false) }

    // Retained converted WAV for retrying a failed transcription without re-decoding.
    var retrySessionId by remember { mutableStateOf<String?>(null) }
    var retryWavFile by remember { mutableStateOf<File?>(null) }
    var retryDurationMs by remember { mutableStateOf(0L) }
    var retryTitle by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(selectedUri) {
        val uri = selectedUri
        fileName = if (uri == null) {
            ""
        } else {
            withContext(Dispatchers.IO) {
                AudioFileImporter.resolveDisplayName(context.applicationContext, uri)
            }
        }
    }

    fun resetErrorAndRetry() {
        errorMessage = null
        errorDetails = null
        showErrorDetails = false
        retrySessionId = null
        retryWavFile = null
        retryDurationMs = 0L
        retryTitle = null
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            resetErrorAndRetry()
            selectedUri = uri
        }
    }

    fun launchFilePicker() {
        filePickerLauncher.launch(arrayOf("audio/*", "video/mp4"))
    }

    fun selectModel(model: SpeechModel) {
        if (selectedModel.id != model.id) {
            selectedModel = model
            store.selectedModelId = model.id
            SherpaRecognizerHolder.reset()
        }
        modelMenuExpanded = false
    }

    fun startImport() {
        val uri = selectedUri ?: return
        if (isImporting || downloadedModels.isEmpty()) return

        // Ensure the recognizer holder loads the chosen model.
        if (store.selectedModelId != selectedModel.id) {
            store.selectedModelId = selectedModel.id
            SherpaRecognizerHolder.reset()
        }

        errorMessage = null
        errorDetails = null
        showErrorDetails = false
        isImporting = true

        val existingWav = retryWavFile?.takeIf { it.exists() }
        val existingSessionId = retrySessionId
        val targetDestination = destination
        val targetTitle = retryTitle ?: AudioFileImporter.displayTitle(fileName)
        val modelToUse = selectedModel

        activeJob = scope.launch {
            var sessionId = existingSessionId ?: UUID.randomUUID().toString()
            var wavFile = existingWav
            var durationMs = retryDurationMs

            try {
                if (wavFile == null) {
                    statusText = "Converting audio…"
                    progressFraction = null
                    val destFile = AudioFileImporter.destinationFile(
                        context.applicationContext,
                        targetDestination,
                        sessionId,
                    )
                    val converted = AudioFileImporter.convertToWav(
                        context = context.applicationContext,
                        sourceUri = uri,
                        destinationFile = destFile,
                        onProgress = { fraction -> progressFraction = fraction },
                    )
                    wavFile = converted.file
                    durationMs = converted.durationMs
                    // Save in case transcription fails so retry reuses the converted WAV.
                    retrySessionId = sessionId
                    retryWavFile = wavFile
                    retryDurationMs = durationMs
                    retryTitle = targetTitle
                }

                statusText = "Transcribing…"
                progressFraction = 0f
                val result = AudioFileImporter.transcribeWav(
                    context = context.applicationContext,
                    wavFile = wavFile,
                    destination = targetDestination,
                    title = targetTitle,
                    sessionId = sessionId,
                    durationMs = durationMs,
                    selectedModel = modelToUse,
                    cleanupAudioOnCancel = existingWav == null,
                    onProgress = { fraction -> progressFraction = fraction },
                )

                resetErrorAndRetry()
                isImporting = false
                activeJob = null
                onImported(result)
            } catch (_: CancellationException) {
                if (existingWav == null) {
                    resetErrorAndRetry()
                }
                isImporting = false
                activeJob = null
            } catch (ie: AudioFileImporter.ImportException) {
                errorMessage = ie.message ?: "Could not import audio."
                errorDetails = ie.details
                isImporting = false
                activeJob = null
            } catch (t: Throwable) {
                errorMessage = "Could not import audio. ${t.message ?: "Unknown error."}"
                errorDetails = t.stackTraceToString()
                isImporting = false
                activeJob = null
            }
        }
    }

    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { !isImporting },
    )

    ModalBottomSheet(
        onDismissRequest = { if (!isImporting) onDismiss() },
        sheetState = sheetState,
        containerColor = colors.backgroundBase,
        contentColor = colors.textPrimary,
        dragHandle = null,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = MuesliSpacing.s20, vertical = MuesliSpacing.s16),
            verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s16),
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Import Audio",
                    style = MuesliTypography.title3,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onDismiss,
                    enabled = !isImporting,
                ) {
                    Text(
                        text = "Done",
                        style = MuesliTypography.headline,
                        color = if (isImporting) colors.textTertiary else colors.accent,
                    )
                }
            }

            // Ready model selector
            MuesliSurfaceCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(MuesliSpacing.s12),
                    verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                ) {
                    Text(
                        text = "Transcription Model",
                        style = MuesliTypography.captionMedium,
                        color = colors.textSecondary,
                    )
                    if (downloadedModels.isEmpty()) {
                        Text(
                            text = "No speech model is downloaded yet. Download a model from Settings before importing audio.",
                            style = MuesliTypography.callout,
                            color = colors.destructive,
                        )
                    } else {
                        val pickerShape = RoundedCornerShape(MuesliCorners.medium)
                        val interactionSource = remember { MutableInteractionSource() }
                        Box {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .alpha(if (isImporting) 0.55f else 1f)
                                    .muesliPressable(
                                        scale = 0.99f,
                                        interactionSource = if (!isImporting) interactionSource else null,
                                    )
                                    .clip(pickerShape)
                                    .background(colors.surfacePrimary, pickerShape)
                                    .border(0.5.dp, colors.surfaceBorder, pickerShape)
                                    .clickable(
                                        interactionSource = interactionSource,
                                        indication = null,
                                        enabled = !isImporting,
                                        role = Role.DropdownList,
                                        onClick = { modelMenuExpanded = true },
                                    )
                                    .padding(MuesliSpacing.s12),
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = selectedModel.displayName,
                                        style = MuesliTypography.headline,
                                        color = colors.textPrimary,
                                    )
                                    Text(
                                        text = selectedModel.capabilityLabel,
                                        style = MuesliTypography.caption,
                                        color = colors.textSecondary,
                                    )
                                }
                                Icon(
                                    imageVector = Icons.Default.ArrowDropDown,
                                    contentDescription = "Choose model",
                                    tint = colors.textSecondary,
                                )
                            }
                            DropdownMenu(
                                expanded = modelMenuExpanded,
                                onDismissRequest = { modelMenuExpanded = false },
                                modifier = Modifier.background(colors.backgroundRaised),
                            ) {
                                downloadedModels.forEach { model ->
                                    DropdownMenuItem(
                                        text = {
                                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                Text(
                                                    text = model.displayName,
                                                    style = MuesliTypography.callout.copy(fontWeight = FontWeight.SemiBold),
                                                    color = colors.textPrimary,
                                                )
                                                Text(
                                                    text = model.capabilityLabel,
                                                    style = MuesliTypography.caption,
                                                    color = colors.textSecondary,
                                                )
                                            }
                                        },
                                        onClick = { selectModel(model) },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Selected file / picker + destination + action
            if (selectedUri == null) {
                MuesliSurfaceCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(MuesliSpacing.s20),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                    ) {
                        Icon(
                            imageVector = Icons.Default.AudioFile,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(36.dp),
                        )
                        Text(
                            text = "Select an audio file to transcribe",
                            style = MuesliTypography.headline,
                            color = colors.textPrimary,
                        )
                        Text(
                            text = "Supports WAV, MP3, M4A, MP4, OGG, AAC, and FLAC.",
                            style = MuesliTypography.caption,
                            color = colors.textSecondary,
                        )
                        MuesliPrimaryButton(
                            onClick = ::launchFilePicker,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Choose Audio File")
                        }
                    }
                }
            } else {
                val hasRetryAudio = retryWavFile?.exists() == true
                MuesliSurfaceCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(MuesliSpacing.s16),
                        verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                        ) {
                            Icon(
                                imageVector = Icons.Default.AudioFile,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(22.dp),
                            )
                            Text(
                                text = fileName.ifBlank { "Selected Audio" },
                                style = MuesliTypography.headline,
                                color = colors.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }

                        // Voice Note | Meeting segmented picker
                        DestinationSegmentedPicker(
                            selected = destination,
                            enabled = !isImporting && !hasRetryAudio,
                            onSelect = { destination = it },
                        )

                        MuesliPrimaryButton(
                            onClick = ::startImport,
                            enabled = !isImporting && downloadedModels.isNotEmpty(),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(if (hasRetryAudio) "Retry Transcription" else "Transcribe")
                        }

                        TextButton(
                            onClick = ::launchFilePicker,
                            enabled = !isImporting,
                            modifier = Modifier.align(Alignment.CenterHorizontally),
                        ) {
                            Text(
                                text = "Choose Another File",
                                style = MuesliTypography.callout,
                                color = if (isImporting) colors.textTertiary else colors.textSecondary,
                            )
                        }
                    }
                }
            }

            // Progress + Cancel Import
            AnimatedVisibility(visible = isImporting) {
                MuesliSurfaceCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(MuesliSpacing.s16),
                        verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                    ) {
                        val fraction = progressFraction
                        if (fraction != null) {
                            LinearProgressIndicator(
                                progress = { fraction.coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth(),
                                color = colors.accent,
                                trackColor = colors.surfacePrimary,
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth(),
                                color = colors.accent,
                                trackColor = colors.surfacePrimary,
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = statusText,
                                style = MuesliTypography.callout,
                                color = colors.textSecondary,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = { activeJob?.cancel() },
                            ) {
                                Text(
                                    text = "Cancel Import",
                                    style = MuesliTypography.captionMedium,
                                    color = colors.destructive,
                                )
                            }
                        }
                    }
                }
            }

            // Error display with expandable details
            val currentError = errorMessage
            if (currentError != null) {
                MuesliSurfaceCard(
                    borderColor = colors.destructive.copy(alpha = 0.4f),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(MuesliSpacing.s16),
                        verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                    ) {
                        Text(
                            text = currentError,
                            style = MuesliTypography.callout,
                            color = colors.destructive,
                        )

                        val details = errorDetails
                        if (!details.isNullOrBlank()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(MuesliCorners.small))
                                    .clickable { showErrorDetails = !showErrorDetails }
                                    .padding(vertical = MuesliSpacing.s4),
                            ) {
                                Text(
                                    text = "Error Details",
                                    style = MuesliTypography.captionMedium,
                                    color = colors.textSecondary,
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Icon(
                                    imageVector = if (showErrorDetails) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = null,
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            AnimatedVisibility(visible = showErrorDetails) {
                                SelectionContainer {
                                    Text(
                                        text = details,
                                        style = MuesliTypography.caption.copy(fontFamily = FontFamily.Monospace),
                                        color = colors.textSecondary,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(MuesliCorners.small))
                                            .background(colors.surfacePrimary)
                                            .padding(MuesliSpacing.s8),
                                    )
                                }
                            }
                        }

                        TextButton(
                            onClick = ::launchFilePicker,
                            modifier = Modifier.align(Alignment.Start),
                        ) {
                            Text(
                                text = "Choose Another File",
                                style = MuesliTypography.captionMedium,
                                color = colors.accent,
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(MuesliSpacing.s4))
        }
    }
}

@Composable
private fun DestinationSegmentedPicker(
    selected: AudioImportDestination,
    enabled: Boolean,
    onSelect: (AudioImportDestination) -> Unit,
) {
    val colors = MuesliTheme.colors
    val containerShape = RoundedCornerShape(MuesliCorners.medium)
    val itemShape = RoundedCornerShape(MuesliCorners.small)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.6f)
            .clip(containerShape)
            .background(colors.surfacePrimary, containerShape)
            .border(0.5.dp, colors.surfaceBorder, containerShape)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        AudioImportDestination.entries.forEach { option ->
            val isSelected = option == selected
            val icon = when (option) {
                AudioImportDestination.VOICE_NOTE -> Icons.Default.GraphicEq
                AudioImportDestination.MEETING -> Icons.Default.Groups
            }
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(40.dp)
                    .clip(itemShape)
                    .background(
                        if (isSelected) colors.accent.copy(alpha = 0.16f) else Color.Transparent,
                        itemShape,
                    )
                    .clickable(
                        enabled = enabled,
                        role = Role.RadioButton,
                        onClick = { onSelect(option) },
                    ),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (isSelected) colors.textPrimary else colors.textSecondary,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = option.label,
                    style = MuesliTypography.captionMedium,
                    color = if (isSelected) colors.textPrimary else colors.textSecondary,
                    maxLines = 1,
                )
            }
        }
    }
}
