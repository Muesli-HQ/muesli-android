package com.phequals7.muesli.ui.onboarding

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.phequals7.muesli.data.SharedStore
import com.phequals7.muesli.data.entity.DictationResult
import com.phequals7.muesli.engine.SherpaOnnxEngine
import com.phequals7.muesli.model.ModelManager
import com.phequals7.muesli.model.SpeechModel
import com.phequals7.muesli.model.SpeechModels
import com.phequals7.muesli.summaries.ChatGptAuthManager
import com.phequals7.muesli.theme.MuesliCorners
import com.phequals7.muesli.theme.MuesliSpacing
import com.phequals7.muesli.theme.MuesliTheme
import com.phequals7.muesli.theme.MuesliTypography
import com.phequals7.muesli.ui.components.MuesliInlineWaveform
import com.phequals7.muesli.ui.components.MuesliPrimaryButton
import com.phequals7.muesli.ui.components.MuesliWaveformMode
import com.phequals7.muesli.utils.CustomWordMatcher
import com.phequals7.muesli.utils.FillerWordFilter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Holds model download state at OnboardingScreen scope so leaving the Speech Model
 * step ("Continue in Background") never cancels the active download.
 */
@Stable
private class OnboardingModelDownloadController(
    private val context: Context,
    private val store: SharedStore,
    private val scope: CoroutineScope,
) {
    var selectedModel by mutableStateOf(
        if (store.selectedModelId.isBlank() &&
            SpeechModels.all.none { ModelManager(context, it).isDownloaded() }
        ) {
            SpeechModels.PARAKEET_110M
        } else {
            SpeechModels.byId(store.selectedModelId)
        },
    )
        private set

    var manager by mutableStateOf(ModelManager(context, selectedModel))
        private set

    var downloaded by mutableStateOf(manager.isDownloaded())
        private set

    var downloading by mutableStateOf(false)
        private set

    var progress by mutableStateOf<ModelManager.DownloadProgress?>(null)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    private var downloadJob: Job? = null

    fun selectModel(model: SpeechModel) {
        if (model.id == selectedModel.id) return
        downloadJob?.cancel()
        downloadJob = null
        downloading = false
        progress = null
        error = null

        selectedModel = model
        store.selectedModelId = model.id
        manager = ModelManager(context, model)
        downloaded = manager.isDownloaded()
    }

    fun startDownload() {
        if (downloading || downloaded) return
        error = null
        downloading = true
        val activeManager = manager
        val activeModelId = selectedModel.id
        downloadJob = scope.launch {
            try {
                activeManager.download { p ->
                    if (selectedModel.id == activeModelId) {
                        progress = p
                    }
                }
                if (selectedModel.id == activeModelId) {
                    downloaded = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (selectedModel.id == activeModelId) {
                    error = "Download failed: ${t.message}"
                }
            } finally {
                if (selectedModel.id == activeModelId) {
                    downloading = false
                }
            }
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
        downloadJob = null
        downloading = false
        progress = null
    }

    fun headerIndicatorState(): CompactModelIndicatorState = when {
        downloading && progress?.extracting == true -> CompactModelIndicatorState.Extracting
        downloading -> CompactModelIndicatorState.Downloading(progress?.fraction ?: 0f)
        error != null -> CompactModelIndicatorState.Failed
        downloaded -> CompactModelIndicatorState.Ready
        else -> CompactModelIndicatorState.Hidden
    }
}

/**
 * Multi-step onboarding mirroring muesli-ios OnboardingView.swift (no sync step):
 * Profile → Microphone → Keyboard → Speech Model → Try It → AI Summaries,
 * tailored by the selected use case.
 */
@Composable
fun OnboardingScreen(
    onFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val store = remember { SharedStore(context) }
    val appScope = rememberCoroutineScope()
    val reduceMotion = rememberReduceMotion()
    val modelController = remember {
        OnboardingModelDownloadController(context.applicationContext, store, appScope)
    }

    var useCase by remember { mutableStateOf(OnboardingUseCase.EVERYTHING) }
    val steps = remember(useCase) { OnboardingStep.forUseCase(useCase) }
    var stepIndex by remember { mutableIntStateOf(0) }
    var isMovingForward by remember { mutableStateOf(true) }

    // Keep index clamped when switching use cases
    val safeIndex = stepIndex.coerceIn(0, steps.lastIndex)
    val step = steps[safeIndex]

    var profileName by remember { mutableStateOf(store.userProfileName) }
    var micGranted by remember {
        mutableStateOf(
            context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var keyboardEnabled by remember { mutableStateOf(isMuesliKeyboardEnabled(context)) }
    var summarySignInInProgress by remember { mutableStateOf(false) }
    var summaryActionHandler by remember { mutableStateOf<(() -> Unit)?>(null) }
    var summaryPrimaryLabel by remember { mutableStateOf("Finish without summaries") }

    fun finish() {
        store.userProfileName = profileName.trim()
        store.onboardingUseCase = useCase.id
        store.isOnboardingCompleted = true
        onFinished()
    }

    fun goNext() {
        isMovingForward = true
        if (safeIndex < steps.lastIndex) {
            stepIndex = safeIndex + 1
        } else {
            finish()
        }
    }

    fun goBack() {
        if (safeIndex > 0) {
            isMovingForward = false
            stepIndex = safeIndex - 1
        }
    }

    val footerPrimaryLabel: String = when (step) {
        OnboardingStep.MODEL -> if (modelController.downloading && !modelController.downloaded) "Continue in Background" else "Continue"
        OnboardingStep.TEST -> "Looks good"
        OnboardingStep.SUMMARY -> summaryPrimaryLabel
        else -> "Continue"
    }

    val footerPrimaryEnabled: Boolean = when (step) {
        OnboardingStep.PROFILE -> profileName.isNotBlank()
        OnboardingStep.MICROPHONE -> micGranted
        OnboardingStep.KEYBOARD -> keyboardEnabled
        OnboardingStep.MODEL -> modelController.downloaded || modelController.downloading
        OnboardingStep.TEST -> true
        OnboardingStep.SUMMARY -> !summarySignInInProgress
    }

    val footerSkipLabel: String? = when (step) {
        OnboardingStep.KEYBOARD -> if (!keyboardEnabled) "Skip for now" else null
        OnboardingStep.MODEL -> if (!modelController.downloaded && !modelController.downloading) "Skip for now" else null
        OnboardingStep.TEST -> "Skip"
        else -> null
    }

    val footerOnPrimary: () -> Unit = {
        if (step == OnboardingStep.SUMMARY) {
            summaryActionHandler?.invoke()
        } else {
            goNext()
        }
    }

    val footerOnSkip: (() -> Unit)? = if (footerSkipLabel != null) ({ goNext() }) else null

    val colors = MuesliTheme.colors
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.backgroundBase),
    ) {
        OnboardingProgressHeader(
            step = step,
            stepIndex = safeIndex,
            stepCount = steps.size,
            modelIndicator = modelController.headerIndicatorState(),
        )

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            AnimatedContent(
                targetState = step,
                transitionSpec = {
                    if (reduceMotion) {
                        fadeIn(tween(180)) togetherWith fadeOut(tween(180))
                    } else if (isMovingForward) {
                        (slideInHorizontally(tween(260)) { it / 3 } + fadeIn(tween(220))) togetherWith
                            (slideOutHorizontally(tween(220)) { -it / 6 } + fadeOut(tween(180)))
                    } else {
                        (slideInHorizontally(tween(260)) { -it / 3 } + fadeIn(tween(220))) togetherWith
                            (slideOutHorizontally(tween(220)) { it / 6 } + fadeOut(tween(180)))
                    }
                },
                label = "onboarding-step-transition",
            ) { activeStep ->
                when (activeStep) {
                    OnboardingStep.PROFILE -> ProfileStep(
                        name = profileName,
                        onNameChange = { profileName = it },
                        useCase = useCase,
                        onUseCaseChange = { useCase = it },
                    )
                    OnboardingStep.MICROPHONE -> MicrophoneStep(
                        granted = micGranted,
                        onGrantedChange = { micGranted = it },
                    )
                    OnboardingStep.KEYBOARD -> KeyboardStep(
                        enabled = keyboardEnabled,
                        onEnabledChange = { keyboardEnabled = it },
                    )
                    OnboardingStep.MODEL -> ModelStep(controller = modelController)
                    OnboardingStep.TEST -> TestDictationStep(
                        store = store,
                        modelController = modelController,
                    )
                    OnboardingStep.SUMMARY -> SummaryStep(
                        store = store,
                        onPrimaryStateChange = { label, inProgress, handler ->
                            summaryPrimaryLabel = label
                            summarySignInInProgress = inProgress
                            summaryActionHandler = handler
                        },
                        onFinish = ::finish,
                    )
                }
            }

            OnboardingFloatingFooter(
                onBack = if (safeIndex > 0) (::goBack) else null,
                primaryLabel = footerPrimaryLabel,
                primaryEnabled = footerPrimaryEnabled,
                onPrimary = footerOnPrimary,
                skipLabel = footerSkipLabel,
                onSkip = footerOnSkip,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

// ── 1. Profile ──────────────────────────────────────────────────────────

@Composable
private fun ProfileStep(
    name: String,
    onNameChange: (String) -> Unit,
    useCase: OnboardingUseCase,
    onUseCaseChange: (OnboardingUseCase) -> Unit,
) {
    val colors = MuesliTheme.colors
    OnboardingStepBody(
        title = "Welcome",
        subtitle = "A few details help Muesli choose the right first-run setup.",
        hasSkipButton = false,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s8)) {
            Text("Your name", style = MuesliTypography.captionMedium, color = colors.textTertiary)
            OutlinedTextField(
                value = name,
                onValueChange = onNameChange,
                placeholder = { Text("Enter your name", color = colors.textTertiary) },
                singleLine = true,
                textStyle = MuesliTypography.body,
                colors = onboardingTextFieldColors(),
                shape = RoundedCornerShape(MuesliCorners.small),
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s12)) {
            Text(
                "What will you use Muesli for?",
                style = MuesliTypography.captionMedium,
                color = colors.textTertiary,
            )
            // 2-column grid implemented with Rows (safe inside verticalScroll)
            val rows = OnboardingUseCase.entries.chunked(2)
            rows.forEach { rowItems ->
                Row(
                    horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    rowItems.forEach { option ->
                        OnboardingUseCaseCard(
                            useCase = option,
                            selected = option == useCase,
                            onClick = { onUseCaseChange(option) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (rowItems.size == 1) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

// ── 2. Microphone ───────────────────────────────────────────────────────

@Composable
private fun MicrophoneStep(
    granted: Boolean,
    onGrantedChange: (Boolean) -> Unit,
) {
    val colors = MuesliTheme.colors
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { onGrantedChange(it) }

    OnboardingStepBody(
        title = "Microphone",
        subtitle = "Muesli transcribes on this phone, so it needs the microphone. Audio never leaves the device for transcription.",
        hasSkipButton = false,
    ) {
        OnboardingCard {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                modifier = Modifier.fillMaxWidth(),
            ) {
                OnboardingStatusTile(done = granted, icon = Icons.Default.Mic)
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text("Microphone access", style = MuesliTypography.headline, color = colors.textPrimary)
                    Text(
                        if (granted) "Granted" else "Required for dictation and meetings",
                        style = MuesliTypography.caption,
                        color = if (granted) colors.success else colors.textSecondary,
                    )
                }
                if (!granted) {
                    Button(
                        onClick = { launcher.launch(android.Manifest.permission.RECORD_AUDIO) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accent,
                            contentColor = colors.onAccent,
                        ),
                        shape = RoundedCornerShape(MuesliCorners.medium),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Text("Grant", style = MuesliTypography.captionMedium)
                    }
                }
            }
        }
    }
}

// ── 3. Keyboard ─────────────────────────────────────────────────────────

@Composable
private fun KeyboardStep(
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val colors = MuesliTheme.colors
    var verificationText by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        while (true) {
            onEnabledChange(isMuesliKeyboardEnabled(context))
            delay(1_200)
        }
    }

    OnboardingStepBody(
        title = "Keyboard",
        subtitle = "The Muesli keyboard lets you dictate into any text field, in any app. Enable it once in system settings, then try it right here.",
        hasSkipButton = !enabled,
    ) {
        OnboardingCard {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                modifier = Modifier.fillMaxWidth(),
            ) {
                OnboardingStatusTile(done = enabled, icon = Icons.Default.Keyboard)
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text("Muesli Dictation Keyboard", style = MuesliTypography.headline, color = colors.textPrimary)
                    Text(
                        if (enabled) "Enabled" else "Settings → Keyboards → Muesli",
                        style = MuesliTypography.caption,
                        color = if (enabled) colors.success else colors.textSecondary,
                    )
                }
                if (!enabled) {
                    Button(
                        onClick = { context.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accent,
                            contentColor = colors.onAccent,
                        ),
                        shape = RoundedCornerShape(MuesliCorners.medium),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Text("Setup", style = MuesliTypography.captionMedium)
                    }
                }
            }
        }

        // Interactive verification field matching iOS KeyboardSetupVerificationView
        OnboardingCard {
            Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s4)) {
                Text("Try the keyboard", style = MuesliTypography.headline, color = colors.textPrimary)
                Text(
                    "Tap below, switch to Muesli Keyboard with the globe or keyboard-picker button, and try a quick dictation.",
                    style = MuesliTypography.caption,
                    color = colors.textSecondary,
                )
            }
            OutlinedTextField(
                value = verificationText,
                onValueChange = { verificationText = it },
                placeholder = { Text("Tap to try Muesli Keyboard", color = colors.textTertiary) },
                textStyle = MuesliTypography.body,
                colors = onboardingTextFieldColors(),
                shape = RoundedCornerShape(MuesliCorners.small),
                minLines = 2,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

// ── 4. Speech model ─────────────────────────────────────────────────────

@Composable
private fun ModelStep(controller: OnboardingModelDownloadController) {
    val colors = MuesliTheme.colors
    val selected = controller.selectedModel
    val manager = controller.manager
    val downloaded = controller.downloaded
    val downloading = controller.downloading
    val progress = controller.progress
    val error = controller.error

    OnboardingStepBody(
        title = "Speech Model",
        subtitle = "Pick the on-device model that transcribes your voice. Downloads once and runs completely offline.",
        hasSkipButton = !downloaded && !downloading,
    ) {
        OnboardingCard {
            SpeechModels.all.forEach { model: SpeechModel ->
                OnboardingChoiceRow(
                    title = if (model == SpeechModels.PARAKEET_110M) "${model.displayName} · recommended" else model.displayName,
                    subtitle = "${model.capabilityLabel} · ${manager.formatBytes(model.totalSizeBytes)}",
                    selected = model.id == selected.id,
                    onClick = { controller.selectModel(model) },
                )
            }
        }

        OnboardingCard {
            Text(
                when {
                    downloaded -> "${selected.shortName} is ready"
                    downloading && progress?.extracting == true -> "Extracting…"
                    downloading && progress != null ->
                        "${(progress.fraction * 100).toInt()}% · ${manager.formatBytes(progress.totalBytesDone)} of ${manager.formatBytes(progress.totalBytes)}"
                    downloading -> "Starting download…"
                    else -> "${selected.shortName} needs a one-time download"
                },
                style = MuesliTypography.headline,
                color = if (downloaded) colors.success else colors.textPrimary,
            )

            if (downloading) {
                if (progress != null && !progress.extracting) {
                    LinearProgressIndicator(
                        progress = { progress.fraction.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(CircleShape),
                        color = colors.accent,
                        trackColor = colors.surfacePrimary,
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(CircleShape),
                        color = colors.accent,
                        trackColor = colors.surfacePrimary,
                    )
                }
                Text(
                    "Model setup will continue in the background after you leave this step.",
                    style = MuesliTypography.caption,
                    color = colors.accent,
                )
                TextButton(onClick = { controller.cancelDownload() }) {
                    Text("Cancel download", style = MuesliTypography.captionMedium, color = colors.textSecondary)
                }
            }

            error?.let { Text(it, style = MuesliTypography.caption, color = colors.destructive) }

            if (!downloaded && !downloading) {
                MuesliPrimaryButton(
                    onClick = { controller.startDownload() },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        Icons.Default.CloudDownload,
                        contentDescription = null,
                        tint = colors.onAccent,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(MuesliSpacing.s8))
                    Text(
                        if (manager.downloadedBytes() > 0) "Resume download" else "Download ${selected.shortName}",
                        color = colors.onAccent,
                    )
                }
            }
        }
    }
}

// ── 5. Try it ───────────────────────────────────────────────────────────

@Composable
private fun TestDictationStep(
    store: SharedStore,
    modelController: OnboardingModelDownloadController,
) {
    val context = LocalContext.current
    val colors = MuesliTheme.colors
    val scope = rememberCoroutineScope()
    val engine = remember { SherpaOnnxEngine(context.applicationContext) }

    var recording by remember { mutableStateOf(false) }
    var transcribing by remember { mutableStateOf(false) }
    var level by remember { mutableFloatStateOf(0f) }
    var transcript by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        onDispose { engine.cancel() }
    }

    val modelReady = modelController.downloaded
    OnboardingStepBody(
        title = "Try It",
        subtitle = if (modelReady) {
            "Say something — watch it become text, entirely on this phone."
        } else {
            "Your speech model is still preparing in the background. You can skip this test for now."
        },
        hasSkipButton = true,
    ) {
        OnboardingCard {
            if (!modelReady) {
                val p = modelController.progress
                Text(
                    when {
                        modelController.downloading && p?.extracting == true -> "Extracting ${modelController.selectedModel.shortName}…"
                        modelController.downloading && p != null ->
                            "Downloading ${modelController.selectedModel.shortName} · ${(p.fraction * 100).toInt()}%"
                        modelController.downloading -> "Preparing ${modelController.selectedModel.shortName}…"
                        modelController.error != null -> modelController.error ?: "Download failed."
                        else -> "Download ${modelController.selectedModel.shortName} to test live dictation here."
                    },
                    style = MuesliTypography.callout,
                    color = if (modelController.error != null) colors.destructive else colors.textSecondary,
                )
                if (modelController.downloading) {
                    if (p != null && !p.extracting) {
                        LinearProgressIndicator(
                            progress = { p.fraction.coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(5.dp)
                                .clip(CircleShape),
                            color = colors.accent,
                            trackColor = colors.surfacePrimary,
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(5.dp)
                                .clip(CircleShape),
                            color = colors.accent,
                            trackColor = colors.surfacePrimary,
                        )
                    }
                } else {
                    MuesliPrimaryButton(
                        onClick = { modelController.startDownload() },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Download ${modelController.selectedModel.shortName}", color = colors.onAccent)
                    }
                }
            } else {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = MuesliSpacing.s8),
                ) {
                    MuesliInlineWaveform(
                        mode = if (transcribing) MuesliWaveformMode.Waiting else MuesliWaveformMode.Level,
                        color = if (transcribing) colors.transcribing else colors.brandBlue,
                        level = if (recording) level else 0f,
                        barCount = 32,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                    )
                }
                if (transcript.isNotBlank()) {
                    Text(transcript, style = MuesliTypography.body, color = colors.textPrimary)
                }
                errorText?.let { Text(it, style = MuesliTypography.caption, color = colors.destructive) }

                MuesliPrimaryButton(
                    onClick = {
                        if (recording) {
                            recording = false
                            transcribing = true
                            engine.stopListening()
                        } else {
                            transcript = ""
                            errorText = null
                            engine.setAmplitudeListener { level = it }
                            engine.startListening(
                                onPartialResult = { },
                                onFinalResult = { text ->
                                    transcribing = false
                                    if (text.isBlank()) {
                                        errorText = "No speech detected — try again."
                                    } else {
                                        scope.launch {
                                            var processed = text
                                            if (store.isFillerWordRemovalEnabled) {
                                                processed = FillerWordFilter.apply(processed)
                                            }
                                            if (store.isCustomDictionaryEnabled) {
                                                processed = CustomWordMatcher.apply(processed, store.getCustomWords())
                                            }
                                            transcript = processed
                                            store.insertDictationResult(
                                                DictationResult(
                                                    text = processed,
                                                    engineIdentifier = SpeechModels.selected(context).id,
                                                ),
                                            )
                                        }
                                    }
                                },
                                onError = { err ->
                                    transcribing = false
                                    errorText = err
                                },
                            )
                            recording = true
                        }
                    },
                    enabled = !transcribing,
                    containerColor = if (recording) colors.destructive else colors.accent,
                    contentColor = if (recording) Color.White else colors.onAccent,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        if (recording) Icons.Default.Stop else Icons.Default.Mic,
                        contentDescription = null,
                        tint = if (recording) Color.White else colors.onAccent,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(MuesliSpacing.s8))
                    Text(
                        when {
                            recording -> "Stop"
                            transcribing -> "Transcribing…"
                            else -> "Start talking"
                        },
                        color = if (recording) Color.White else colors.onAccent,
                    )
                }
            }
        }
        if (transcript.isNotBlank()) {
            Text(
                "Saved as your first voice note — it will be waiting in Voice Notes.",
                style = MuesliTypography.caption,
                color = colors.success,
            )
        }
    }
}

// ── 6. AI summaries ─────────────────────────────────────────────────────

@Composable
private fun SummaryStep(
    store: SharedStore,
    onPrimaryStateChange: (label: String, inProgress: Boolean, handler: () -> Unit) -> Unit,
    onFinish: () -> Unit,
) {
    val context = LocalContext.current
    val colors = MuesliTheme.colors
    val scope = rememberCoroutineScope()
    val authManager = remember { ChatGptAuthManager(context.applicationContext) }

    var signedIn by remember { mutableStateOf(authManager.isAuthenticated) }
    var signInInProgress by remember { mutableStateOf(false) }
    var apiKey by remember { mutableStateOf(store.openRouterApiKey) }
    var statusMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(signedIn, apiKey, signInInProgress) {
        val label = if (signedIn || apiKey.isNotBlank()) "Finish" else "Finish without summaries"
        onPrimaryStateChange(label, signInInProgress) {
            store.openRouterApiKey = apiKey.trim()
            store.summariesEnabled = signedIn || apiKey.isNotBlank()
            onFinish()
        }
    }

    OnboardingStepBody(
        title = "AI Summaries",
        subtitle = "Optionally connect a provider to turn meeting transcripts into structured notes. You can do this later in Settings.",
        hasSkipButton = false,
    ) {
        OnboardingCard {
            Text("ChatGPT (recommended)", style = MuesliTypography.headline, color = colors.textPrimary)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(if (signedIn) colors.success else colors.textTertiary),
                )
                Spacer(modifier = Modifier.width(MuesliSpacing.s8))
                Text(
                    if (signedIn) "Signed in" else "Not signed in",
                    style = MuesliTypography.callout,
                    color = if (signedIn) colors.success else colors.textSecondary,
                    modifier = Modifier.weight(1f),
                )
                if (signInInProgress) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = colors.accent,
                    )
                }
            }
            if (!signedIn) {
                MuesliPrimaryButton(
                    onClick = {
                        signInInProgress = true
                        statusMessage = null
                        scope.launch {
                            val error = authManager.signIn { intent -> context.startActivity(intent) }
                            signInInProgress = false
                            if (error == null) signedIn = true else statusMessage = error
                        }
                    },
                    enabled = !signInInProgress,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Sign in with ChatGPT", color = colors.onAccent)
                }
            }
        }
        OnboardingCard {
            Text("Or bring an OpenRouter key", style = MuesliTypography.headline, color = colors.textPrimary)
            OutlinedTextField(
                value = apiKey,
                onValueChange = { apiKey = it },
                placeholder = { Text("sk-or-…", color = colors.textTertiary) },
                singleLine = true,
                textStyle = MuesliTypography.body,
                colors = onboardingTextFieldColors(),
                shape = RoundedCornerShape(MuesliCorners.small),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        statusMessage?.let { Text(it, style = MuesliTypography.caption, color = colors.destructive) }
    }
}

@Composable
private fun onboardingTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = MuesliTheme.colors.surfacePrimary,
    unfocusedContainerColor = MuesliTheme.colors.surfacePrimary,
    focusedTextColor = MuesliTheme.colors.textPrimary,
    unfocusedTextColor = MuesliTheme.colors.textPrimary,
    cursorColor = MuesliTheme.colors.accent,
    focusedBorderColor = MuesliTheme.colors.accent,
    unfocusedBorderColor = MuesliTheme.colors.surfaceBorder,
)

private fun isMuesliKeyboardEnabled(context: Context): Boolean {
    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
    return imm.enabledInputMethodList.any { it.packageName == context.packageName }
}
