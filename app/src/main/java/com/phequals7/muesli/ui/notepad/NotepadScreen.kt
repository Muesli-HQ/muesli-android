package com.phequals7.muesli.ui.notepad

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.phequals7.muesli.data.SharedStore
import com.phequals7.muesli.data.entity.DictationResult
import com.phequals7.muesli.data.entity.RecordingSession
import com.phequals7.muesli.model.ModelManager
import com.phequals7.muesli.model.SpeechModels
import com.phequals7.muesli.theme.MuesliCorners
import com.phequals7.muesli.theme.MuesliSpacing
import com.phequals7.muesli.theme.MuesliTheme
import com.phequals7.muesli.theme.MuesliTypography
import com.phequals7.muesli.theme.NunitoSansFontFamily
import com.phequals7.muesli.ui.components.MuesliHaptics
import com.phequals7.muesli.ui.components.MuesliInlineWaveform
import com.phequals7.muesli.ui.components.MuesliWaveformMode
import com.phequals7.muesli.ui.components.muesliPressable
import com.phequals7.muesli.voicenotes.NotepadDocumentComposer
import com.phequals7.muesli.voicenotes.VoiceNoteAudioManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val NOTEPAD_SAVE_DEBOUNCE_MS = 450L

/**
 * Full-screen voice + typing Notepad editor, ported from muesli-ios `NotepadView`.
 *
 * Persists a canonical [RecordingSession] (`startedAsNotepad = true`, `isLongForm = true`,
 * `scratchpadText`) and keeps a linked [DictationResult] row in sync so Recent Voice Notes
 * and Global Search always reflect the live document.
 */
@Composable
fun NotepadScreen(
    store: SharedStore,
    sessionId: String,
    onClose: () -> Unit,
    onDiscarded: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val colors = MuesliTheme.colors
    val focusRequester = remember { FocusRequester() }
    val scrollState = rememberScrollState()

    val captureState by VoiceNoteAudioManager.captureState.collectAsState()
    val retranscribingIds by VoiceNoteAudioManager.retranscribingIds.collectAsState()

    var session by remember(sessionId) { mutableStateOf<RecordingSession?>(null) }
    var documentText by remember(sessionId) { mutableStateOf("") }
    var hasLoadedInitial by remember(sessionId) { mutableStateOf(false) }
    var createdAtMs by remember(sessionId) { mutableLongStateOf(System.currentTimeMillis()) }
    var accumulatedDurationMs by remember(sessionId) { mutableLongStateOf(0L) }
    var saveJob by remember(sessionId) { mutableStateOf<Job?>(null) }

    var activeBurstSessionId by remember(sessionId) { mutableStateOf<String?>(null) }
    var failedBurstSessionId by remember(sessionId) { mutableStateOf<String?>(null) }
    var burstErrorMessage by remember(sessionId) { mutableStateOf<String?>(null) }
    var isStartingBurst by remember(sessionId) { mutableStateOf(false) }
    var isDiscarding by remember(sessionId) { mutableStateOf(false) }

    var showOverflowMenu by remember { mutableStateOf(false) }
    var showDiscardConfirm by remember { mutableStateOf(false) }
    var showDeleteAudioConfirm by remember { mutableStateOf(false) }

    var selectedModel by remember { mutableStateOf(SpeechModels.selected(context)) }
    var isModelDownloaded by remember(selectedModel.id) {
        mutableStateOf(ModelManager(context, selectedModel).isDownloaded())
    }

    val isBurstRecording = captureState is VoiceNoteAudioManager.CaptureState.Recording &&
        (captureState as VoiceNoteAudioManager.CaptureState.Recording).sessionId == activeBurstSessionId
    val isBurstTranscribing = captureState is VoiceNoteAudioManager.CaptureState.Transcribing &&
        (captureState as VoiceNoteAudioManager.CaptureState.Transcribing).sessionId == activeBurstSessionId
    val isRetryingFailure = failedBurstSessionId != null && failedBurstSessionId in retranscribingIds
    val isTranscribing = isBurstTranscribing || isRetryingFailure
    val recordingLevel = (captureState as? VoiceNoteAudioManager.CaptureState.Recording)
        ?.takeIf { it.sessionId == activeBurstSessionId }
        ?.inputLevel
        ?: 0f

    val hasAudio = session?.audioFileName != null || failedBurstSessionId != null
    val hasFailure = burstErrorMessage != null || session?.phase == "failed"
    val canRetry = failedBurstSessionId != null ||
        (session?.phase == "failed" && session?.audioFileName != null)
    val showMenuButton = documentText.trim().isNotEmpty() || hasAudio || hasFailure || isBurstRecording
    val documentTitle = remember(documentText, createdAtMs) {
        NotepadDocumentComposer.title(document = documentText, fallbackDateMs = createdAtMs)
    }

    suspend fun persistDocumentNow(
        text: String,
        extraAudioFileName: String? = null,
        forceKeepAudio: Boolean? = null,
        engineId: String? = null,
        clearFailurePhase: Boolean = false,
    ) {
        if (isDiscarding) return
        val now = System.currentTimeMillis()
        val existing = store.getRecordingSessionById(sessionId) ?: session
        val title = NotepadDocumentComposer.title(document = text, fallbackDateMs = existing?.createdAt ?: createdAtMs)
        val audioFileName = extraAudioFileName ?: existing?.audioFileName
        val keepsAudio = forceKeepAudio ?: (existing?.keepsAudioRecording == true || audioFileName != null)
        val resolvedEngine = engineId ?: existing?.engineIdentifier ?: selectedModel.id
        val resolvedPhase = when {
            clearFailurePhase -> "completed"
            existing?.phase == "failed" -> "failed"
            else -> "completed"
        }
        val resolvedError = if (clearFailurePhase) null else existing?.errorMessage

        val updatedSession = if (existing != null) {
            existing.copy(
                title = title,
                phase = resolvedPhase,
                audioFileName = audioFileName,
                engineIdentifier = resolvedEngine,
                errorMessage = resolvedError,
                keepsAudioRecording = keepsAudio,
                isLongForm = true,
                startedAsNotepad = true,
                scratchpadText = text,
                endedAt = if (text.isNotBlank()) now else existing.endedAt,
                updatedAt = now,
            )
        } else {
            RecordingSession(
                id = sessionId,
                kind = "quickDictation",
                title = title,
                createdAt = createdAtMs,
                startedAt = createdAtMs,
                endedAt = now,
                phase = resolvedPhase,
                audioFileName = audioFileName,
                engineIdentifier = resolvedEngine,
                errorMessage = resolvedError,
                keepsAudioRecording = keepsAudio,
                isLongForm = true,
                startedAsNotepad = true,
                scratchpadText = text,
                source = "app",
                updatedAt = now,
            )
        }

        if (existing != null) {
            store.updateRecordingSession(updatedSession)
        } else {
            store.insertRecordingSession(updatedSession)
        }
        session = updatedSession

        val existingResult = store.getDictationResultBySessionId(sessionId)
        val trimmed = text.trim()
        if (trimmed.isNotEmpty()) {
            if (existingResult != null) {
                store.updateDictationResult(
                    existingResult.copy(
                        text = text,
                        engineIdentifier = resolvedEngine,
                        durationMs = maxOf(existingResult.durationMs, accumulatedDurationMs),
                    ),
                )
            } else {
                store.insertDictationResult(
                    DictationResult(
                        sessionID = sessionId,
                        text = text,
                        createdAt = createdAtMs,
                        engineIdentifier = resolvedEngine,
                        durationMs = accumulatedDurationMs,
                        source = "app",
                    ),
                )
            }
        } else if (existingResult != null) {
            store.deleteDictationResult(existingResult.id)
        }
    }

    fun scheduleDocumentSave(text: String) {
        if (!hasLoadedInitial || isDiscarding) return
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(NOTEPAD_SAVE_DEBOUNCE_MS)
            if (isDiscarding) return@launch
            persistDocumentNow(text)
        }
    }

    fun flushDocument() {
        saveJob?.cancel()
        saveJob = null
        if (!hasLoadedInitial || isDiscarding) return
        val snapshot = documentText
        if (snapshot.isBlank() && session == null) return
        scope.launch {
            persistDocumentNow(snapshot)
        }
    }

    suspend fun absorbBurstSession(
        burstSessionId: String?,
        burstResultId: String?,
        mergedText: String,
        burstDurationMs: Long,
        burstEngineId: String?,
    ) {
        if (burstDurationMs > 0L) {
            accumulatedDurationMs += burstDurationMs
        }
        var retainedAudioFileName: String? = null
        var keepAudioFlag: Boolean? = null
        if (burstSessionId != null && burstSessionId != sessionId) {
            val burstSession = store.getRecordingSessionById(burstSessionId)
            if (burstSession != null) {
                if (VoiceNoteAudioManager.audioFileFor(context, burstSession) != null) {
                    retainedAudioFileName = burstSession.audioFileName
                    keepAudioFlag = true
                }
                // Remove duplicate standalone row; canonical Notepad entry owns the merged text & audio.
                store.deleteTranscriptBySessionId(burstSessionId)
                store.deleteRecordingSession(burstSession)
            }
        }
        if (burstResultId != null) {
            store.deleteDictationResult(burstResultId)
        }
        persistDocumentNow(
            text = mergedText,
            extraAudioFileName = retainedAudioFileName,
            forceKeepAudio = keepAudioFlag,
            engineId = burstEngineId,
            clearFailurePhase = true,
        )
    }

    fun startDictationBurst() {
        if (isBurstRecording || isTranscribing || isStartingBurst) return
        if (!isModelDownloaded) {
            Toast.makeText(
                context,
                "${selectedModel.shortName} model is not downloaded. Download it from Settings.",
                Toast.LENGTH_SHORT,
            ).show()
            return
        }
        if (VoiceNoteAudioManager.captureState.value !is VoiceNoteAudioManager.CaptureState.Idle) {
            Toast.makeText(context, "Another voice note recording is active.", Toast.LENGTH_SHORT).show()
            return
        }

        flushDocument()
        isStartingBurst = true
        MuesliHaptics.dictationStart(view)

        VoiceNoteAudioManager.startRecording(
            context = context,
            store = store,
            onError = { message ->
                isStartingBurst = false
                burstErrorMessage = message
                val failedId = activeBurstSessionId
                if (failedId != null) {
                    failedBurstSessionId = failedId
                }
                activeBurstSessionId = null
            },
        )
        val started = VoiceNoteAudioManager.captureState.value as? VoiceNoteAudioManager.CaptureState.Recording
        if (started != null) {
            activeBurstSessionId = started.sessionId
            isStartingBurst = false
        } else {
            isStartingBurst = false
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            startDictationBurst()
        } else {
            Toast.makeText(context, "Microphone permission is required for dictation.", Toast.LENGTH_SHORT).show()
        }
    }

    fun onMicTap() {
        val hasMicPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (hasMicPermission) {
            startDictationBurst()
        } else {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    fun stopDictationBurst() {
        val burstId = activeBurstSessionId ?: return
        flushDocument()
        MuesliHaptics.dictationStop(view)

        VoiceNoteAudioManager.stopRecording(
            context = context,
            store = store,
            onCompleted = { result ->
                activeBurstSessionId = null
                isStartingBurst = false
                if (result != null && result.text.isNotBlank()) {
                    val merged = NotepadDocumentComposer.appending(result.text, documentText)
                    documentText = merged
                    burstErrorMessage = null
                    failedBurstSessionId = null
                    scope.launch {
                        absorbBurstSession(
                            burstSessionId = result.sessionID,
                            burstResultId = result.id,
                            mergedText = merged,
                            burstDurationMs = result.durationMs,
                            burstEngineId = result.engineIdentifier,
                        )
                    }
                } else if (result?.sessionID != null && result.sessionID != sessionId) {
                    scope.launch {
                        absorbBurstSession(
                            burstSessionId = result.sessionID,
                            burstResultId = result.id,
                            mergedText = documentText,
                            burstDurationMs = result.durationMs,
                            burstEngineId = result.engineIdentifier,
                        )
                    }
                }
            },
            onError = { message ->
                activeBurstSessionId = null
                isStartingBurst = false
                failedBurstSessionId = burstId
                burstErrorMessage = message
            },
        )
    }

    fun discardDictationBurst() {
        if (!isBurstRecording && !isBurstTranscribing) return
        saveJob?.cancel()
        isStartingBurst = false
        activeBurstSessionId = null
        VoiceNoteAudioManager.discardRecording()
        MuesliHaptics.dictationStop(view)
    }

    fun retryFailedDictation() {
        val targetId = failedBurstSessionId
            ?: session?.takeIf { it.phase == "failed" && it.audioFileName != null }?.id
            ?: return
        scope.launch {
            val outcome = VoiceNoteAudioManager.retranscribe(context, targetId, store)
            outcome.onSuccess { text ->
                val merged = if (text.isNotBlank()) {
                    NotepadDocumentComposer.appending(text, documentText)
                } else {
                    documentText
                }
                documentText = merged
                burstErrorMessage = null
                failedBurstSessionId = null
                val standaloneResult = if (targetId != sessionId) {
                    store.getDictationResultBySessionId(targetId)
                } else {
                    null
                }
                absorbBurstSession(
                    burstSessionId = targetId.takeIf { it != sessionId },
                    burstResultId = standaloneResult?.id,
                    mergedText = merged,
                    burstDurationMs = standaloneResult?.durationMs ?: 0L,
                    burstEngineId = selectedModel.id,
                )
            }.onFailure { err ->
                burstErrorMessage = err.message ?: "Retry failed. Your existing text is safe."
            }
        }
    }

    fun keepSavedAudio() {
        scope.launch {
            val targetSession = session ?: return@launch
            val updated = targetSession.copy(
                keepsAudioRecording = true,
                updatedAt = System.currentTimeMillis(),
            )
            store.updateRecordingSession(updated)
            session = updated
            Toast.makeText(context, "Saved audio kept", Toast.LENGTH_SHORT).show()
        }
    }

    fun deleteSavedAudio() {
        scope.launch {
            session?.let { current ->
                if (current.audioFileName != null) {
                    VoiceNoteAudioManager.deleteAudio(context, current, store)
                    session = store.getRecordingSessionById(sessionId) ?: current.copy(
                        audioFileName = null,
                        keepsAudioRecording = false,
                    )
                }
            }
            val failedId = failedBurstSessionId
            if (failedId != null && failedId != sessionId) {
                store.getRecordingSessionById(failedId)?.let { failedSession ->
                    VoiceNoteAudioManager.deleteRecoverableSession(context, failedSession, store)
                }
            }
            failedBurstSessionId = null
            burstErrorMessage = null
            Toast.makeText(context, "Saved audio deleted", Toast.LENGTH_SHORT).show()
        }
    }

    fun discardNotepad() {
        isDiscarding = true
        saveJob?.cancel()
        saveJob = null
        if (isBurstRecording || isBurstTranscribing) {
            VoiceNoteAudioManager.discardRecording()
        }
        activeBurstSessionId = null
        scope.launch {
            val failedId = failedBurstSessionId
            if (failedId != null && failedId != sessionId) {
                store.getRecordingSessionById(failedId)?.let { failedSession ->
                    VoiceNoteAudioManager.deleteRecoverableSession(context, failedSession, store)
                }
            }
            store.getDictationResultBySessionId(sessionId)?.let { result ->
                store.deleteDictationResult(result.id)
            }
            val existing = store.getRecordingSessionById(sessionId) ?: session
            if (existing != null) {
                VoiceNoteAudioManager.deleteRecoverableSession(context, existing, store)
            }
            onDiscarded()
        }
    }

    fun handleClose() {
        when {
            isBurstRecording -> showDiscardConfirm = true
            isTranscribing -> {
                Toast.makeText(context, "Finishing dictation…", Toast.LENGTH_SHORT).show()
            }
            else -> {
                flushDocument()
                onClose()
            }
        }
    }

    LaunchedEffect(sessionId) {
        val loaded = store.getRecordingSessionById(sessionId)
        val existingResult = store.getDictationResultBySessionId(sessionId)
        if (loaded != null) {
            session = loaded
            createdAtMs = loaded.createdAt
            accumulatedDurationMs = existingResult?.durationMs ?: 0L
            documentText = if (loaded.scratchpadText.isNotBlank()) {
                loaded.scratchpadText
            } else {
                existingResult?.text.orEmpty()
            }
            if (loaded.phase == "failed" && !loaded.errorMessage.isNullOrBlank()) {
                burstErrorMessage = loaded.errorMessage
                if (loaded.audioFileName != null) {
                    failedBurstSessionId = loaded.id
                }
            }
        } else if (existingResult != null) {
            createdAtMs = existingResult.createdAt
            accumulatedDurationMs = existingResult.durationMs
            documentText = existingResult.text
        }
        hasLoadedInitial = true
    }

    LaunchedEffect(captureState) {
        if (captureState is VoiceNoteAudioManager.CaptureState.Recording &&
            (captureState as VoiceNoteAudioManager.CaptureState.Recording).sessionId == activeBurstSessionId
        ) {
            isStartingBurst = false
        }
    }

    BackHandler(onBack = ::handleClose)

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    val refreshed = SpeechModels.selected(context)
                    selectedModel = refreshed
                    isModelDownloaded = ModelManager(context, refreshed).isDownloaded()
                }
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> flushDocument()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            saveJob?.cancel()
            if (!isDiscarding && hasLoadedInitial && (documentText.isNotBlank() || session != null)) {
                val snapshot = documentText
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                    runCatching {
                        val existing = store.getRecordingSessionById(sessionId)
                        if (existing != null) {
                            val now = System.currentTimeMillis()
                            store.updateRecordingSession(
                                existing.copy(
                                    title = NotepadDocumentComposer.title(snapshot, existing.createdAt),
                                    scratchpadText = snapshot,
                                    isLongForm = true,
                                    startedAsNotepad = true,
                                    updatedAt = now,
                                ),
                            )
                            val res = store.getDictationResultBySessionId(sessionId)
                            if (snapshot.isNotBlank()) {
                                if (res != null) {
                                    store.updateDictationResult(res.copy(text = snapshot))
                                } else {
                                    store.insertDictationResult(
                                        DictationResult(
                                            sessionID = sessionId,
                                            text = snapshot,
                                            createdAt = existing.createdAt,
                                            engineIdentifier = existing.engineIdentifier ?: selectedModel.id,
                                            durationMs = accumulatedDurationMs,
                                            source = "app",
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.backgroundBase)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        // Top Bar
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = MuesliSpacing.s12, vertical = MuesliSpacing.s8),
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .size(44.dp)
                    .clip(CircleShape)
                    .clickable(
                        role = Role.Button,
                        onClick = ::handleClose,
                    )
                    .semantics { contentDescription = "Close Notepad" },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    contentDescription = null,
                    tint = colors.textPrimary,
                    modifier = Modifier.size(28.dp),
                )
            }

            Row(
                modifier = Modifier
                    .align(Alignment.Center)
                    .widthIn(max = 220.dp)
                    .clip(RoundedCornerShape(MuesliCorners.small))
                    .clickable { focusRequester.requestFocus() }
                    .padding(horizontal = MuesliSpacing.s8, vertical = MuesliSpacing.s8)
                    .semantics { contentDescription = "Edit Notepad title and text" },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
            ) {
                Text(
                    text = documentTitle,
                    style = MuesliTypography.headline,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Icon(
                    imageVector = Icons.Default.Edit,
                    contentDescription = null,
                    tint = colors.textSecondary,
                    modifier = Modifier.size(15.dp),
                )
            }

            if (showMenuButton) {
                Box(modifier = Modifier.align(Alignment.CenterEnd)) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .clickable(
                                role = Role.Button,
                                onClick = { showOverflowMenu = true },
                            )
                            .semantics { contentDescription = "Notepad options" },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = null,
                            tint = colors.textPrimary,
                            modifier = Modifier.size(22.dp),
                        )
                    }

                    DropdownMenu(
                        expanded = showOverflowMenu,
                        onDismissRequest = { showOverflowMenu = false },
                        containerColor = colors.backgroundRaised,
                    ) {
                        if (hasFailure && canRetry) {
                            DropdownMenuItem(
                                text = { Text("Retry Dictation", style = MuesliTypography.callout, color = colors.textPrimary) },
                                leadingIcon = {
                                    Icon(Icons.Default.Refresh, contentDescription = null, tint = colors.accent)
                                },
                                onClick = {
                                    showOverflowMenu = false
                                    retryFailedDictation()
                                },
                            )
                        }
                        if (hasAudio) {
                            DropdownMenuItem(
                                text = { Text("Keep Saved Audio", style = MuesliTypography.callout, color = colors.textPrimary) },
                                leadingIcon = {
                                    Icon(Icons.Default.PushPin, contentDescription = null, tint = colors.textPrimary)
                                },
                                onClick = {
                                    showOverflowMenu = false
                                    keepSavedAudio()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Delete Saved Audio", style = MuesliTypography.callout, color = colors.destructive) },
                                leadingIcon = {
                                    Icon(Icons.Default.Delete, contentDescription = null, tint = colors.destructive)
                                },
                                onClick = {
                                    showOverflowMenu = false
                                    showDeleteAudioConfirm = true
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Discard Notepad", style = MuesliTypography.callout, color = colors.destructive) },
                            leadingIcon = {
                                Icon(Icons.Default.Delete, contentDescription = null, tint = colors.destructive)
                            },
                            onClick = {
                                showOverflowMenu = false
                                showDiscardConfirm = true
                            },
                        )
                    }
                }
            }
        }

        HorizontalDivider(thickness = 0.5.dp, color = colors.surfaceBorder)

        // Document Editor + Floating Voice Control
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .clickable { focusRequester.requestFocus() }
                    .padding(horizontal = MuesliSpacing.s20)
                    .padding(top = MuesliSpacing.s20, bottom = 120.dp),
            ) {
                if (hasFailure) {
                    NotepadFailureBanner(
                        message = burstErrorMessage ?: session?.errorMessage ?: "Your existing text is safe.",
                        canRetry = canRetry && !isRetryingFailure,
                        onRetry = ::retryFailedDictation,
                        modifier = Modifier.padding(bottom = MuesliSpacing.s16),
                    )
                }

                Box(modifier = Modifier.fillMaxWidth()) {
                    if (documentText.isEmpty()) {
                        Text(
                            text = "Tap the mic to start taking a note with Muesli",
                            style = TextStyle(
                                fontFamily = NunitoSansFontFamily,
                                fontWeight = FontWeight.Normal,
                                fontSize = 20.sp,
                                lineHeight = 28.sp,
                            ),
                            color = colors.textTertiary,
                        )
                    }
                    BasicTextField(
                        value = documentText,
                        onValueChange = { updated ->
                            documentText = updated
                            scheduleDocumentSave(updated)
                        },
                        textStyle = TextStyle(
                            fontFamily = NunitoSansFontFamily,
                            fontWeight = FontWeight.Normal,
                            fontSize = 20.sp,
                            lineHeight = 28.sp,
                            color = colors.textPrimary,
                        ),
                        cursorBrush = SolidColor(colors.accent),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester)
                            .semantics { contentDescription = "Notepad text" },
                    )
                }
            }

            // Floating bottom voice control
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = MuesliSpacing.s20, vertical = MuesliSpacing.s16),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    isBurstRecording -> {
                        NotepadActiveVoicePill(
                            level = recordingLevel,
                            onDiscard = ::discardDictationBurst,
                            onStop = ::stopDictationBurst,
                        )
                    }
                    isStartingBurst || isTranscribing -> {
                        NotepadProcessingPill(
                            label = if (isStartingBurst) "Starting\u2026" else "Adding text\u2026",
                        )
                    }
                    else -> {
                        NotepadMicButton(
                            enabled = isModelDownloaded,
                            onClick = ::onMicTap,
                        )
                    }
                }
            }
        }
    }

    if (showDiscardConfirm) {
        AlertDialog(
            onDismissRequest = { showDiscardConfirm = false },
            containerColor = colors.backgroundRaised,
            title = { Text("Discard this Notepad?", style = MuesliTypography.title3, color = colors.textPrimary) },
            text = {
                Text(
                    "The current recording and any text in this Notepad will be deleted.",
                    style = MuesliTypography.callout,
                    color = colors.textSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDiscardConfirm = false
                        discardNotepad()
                    },
                ) {
                    Text("Discard Notepad", color = colors.destructive, style = MuesliTypography.headline)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardConfirm = false }) {
                    Text("Keep Writing", color = colors.textPrimary, style = MuesliTypography.callout)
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
                    "Your Notepad text will remain, but this audio cannot be recovered.",
                    style = MuesliTypography.callout,
                    color = colors.textSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteAudioConfirm = false
                        deleteSavedAudio()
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
}

@Composable
private fun NotepadFailureBanner(
    message: String,
    canRetry: Boolean,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MuesliTheme.colors
    val shape = RoundedCornerShape(MuesliCorners.small)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.backgroundRaised, shape)
            .border(1.dp, colors.destructive.copy(alpha = 0.28f), shape)
            .padding(MuesliSpacing.s12),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
    ) {
        Icon(
            imageVector = Icons.Default.Error,
            contentDescription = null,
            tint = colors.destructive,
            modifier = Modifier.size(20.dp),
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = "Dictation wasn\u2019t added",
                style = MuesliTypography.captionMedium,
                color = colors.textPrimary,
            )
            Text(
                text = message,
                style = MuesliTypography.caption,
                color = colors.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (canRetry) {
            TextButton(onClick = onRetry) {
                Text("Retry", style = MuesliTypography.captionMedium, color = colors.accent)
            }
        }
    }
}

@Composable
private fun NotepadMicButton(
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = MuesliTheme.colors
    val containerColor = if (enabled) colors.accent else colors.surfacePrimary
    val contentColor = if (enabled) colors.onAccent else colors.textTertiary

    Box(
        modifier = Modifier
            .size(68.dp)
            .muesliPressable(scale = 0.94f)
            .shadow(
                elevation = if (enabled) 12.dp else 0.dp,
                shape = CircleShape,
                ambientColor = colors.accent.copy(alpha = 0.35f),
                spotColor = colors.accent.copy(alpha = 0.35f),
            )
            .clip(CircleShape)
            .background(containerColor, CircleShape)
            .border(1.dp, Color.White.copy(alpha = if (enabled) 0.2f else 0.08f), CircleShape)
            .clickable(
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { contentDescription = "Start dictation" },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Default.Mic,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(28.dp),
        )
    }
}

@Composable
private fun NotepadActiveVoicePill(
    level: Float,
    onDiscard: () -> Unit,
    onStop: () -> Unit,
) {
    val colors = MuesliTheme.colors
    val stopIconTint = if (colors.accent.luminance() > 0.6f) colors.onAccent else colors.accent

    Row(
        modifier = Modifier
            .shadow(
                elevation = 12.dp,
                shape = CircleShape,
                ambientColor = colors.accent.copy(alpha = 0.30f),
                spotColor = colors.accent.copy(alpha = 0.30f),
            )
            .clip(CircleShape)
            .background(colors.accent, CircleShape)
            .padding(horizontal = MuesliSpacing.s8, vertical = MuesliSpacing.s8),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .muesliPressable(scale = 0.92f)
                .clip(CircleShape)
                .background(colors.destructive, CircleShape)
                .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)
                .clickable(role = Role.Button, onClick = onDiscard)
                .semantics { contentDescription = "Discard current dictation" },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(18.dp),
            )
        }

        MuesliInlineWaveform(
            mode = MuesliWaveformMode.Level,
            color = colors.onAccent,
            level = level,
            isActive = true,
            barCount = 24,
            spacing = 2.dp,
            modifier = Modifier
                .width(116.dp)
                .height(30.dp)
                .semantics { contentDescription = "Live audio waveform" },
        )

        Box(
            modifier = Modifier
                .size(42.dp)
                .muesliPressable(scale = 0.92f)
                .clip(CircleShape)
                .background(Color.White, CircleShape)
                .clickable(role = Role.Button, onClick = onStop)
                .semantics { contentDescription = "Stop dictation" },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Default.Stop,
                contentDescription = null,
                tint = stopIconTint,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun NotepadProcessingPill(label: String) {
    val colors = MuesliTheme.colors
    Row(
        modifier = Modifier
            .height(52.dp)
            .shadow(
                elevation = 10.dp,
                shape = CircleShape,
                ambientColor = colors.accent.copy(alpha = 0.24f),
                spotColor = colors.accent.copy(alpha = 0.24f),
            )
            .clip(CircleShape)
            .background(colors.accent, CircleShape)
            .padding(horizontal = MuesliSpacing.s16)
            .semantics { contentDescription = label },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        CircularProgressIndicator(
            color = colors.onAccent,
            strokeWidth = 2.dp,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = label,
            style = MuesliTypography.captionMedium,
            color = colors.onAccent,
        )
    }
}
