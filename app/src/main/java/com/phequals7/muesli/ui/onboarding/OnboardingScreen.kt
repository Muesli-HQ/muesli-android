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
import com.phequals7.muesli.engine.SherpaRecognizerHolder
import com.phequals7.muesli.model.ModelDownloadService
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * Coordinates model selection and delegates all downloads to [ModelDownloadService]
 * so leaving the Speech Model step ("Continue in Background") or finishing onboarding
 * never cancels an active download.
 */
@Stable
private class OnboardingModelDownloadController(
    private val context: Context,
    private val store: SharedStore,
) {
    private val initialModel: SpeechModel = SpeechModels.selected(context).also { model ->
        if (store.selectedModelId.isBlank()) {
            store.selectedModelId = model.id
        }
    }

    var selectedModel by mutableStateOf(initialModel)
        private set

    var manager by mutableStateOf(ModelManager(context, selectedModel))
        private set

    var userCancelledModelId by mutableStateOf<String?>(null)
        private set

    fun selectModel(
        model: SpeechModel,
        downloadStates: Map<String, ModelDownloadService.DownloadState>,
    ) {
        if (model.id == selectedModel.id) return
        val previousModelId = selectedModel.id
        if (downloadStates[previousModelId]?.phase?.isActive == true ||
            ModelDownloadService.isDownloading(previousModelId)
        ) {
            ModelDownloadService.cancel(context, previousModelId)
        }

        userCancelledModelId = null
        selectedModel = model
        store.selectedModelId = model.id
        manager = ModelManager(context, model)
    }

    fun startDownload() {
        userCancelledModelId = null
        if (manager.isDownloaded()) return
        ModelDownloadService.start(context, selectedModel)
    }

    fun cancelDownload() {
        userCancelledModelId = selectedModel.id
        ModelDownloadService.cancel(context, selectedModel.id)
    }

    fun autoStartIfNeeded(downloadState: ModelDownloadService.DownloadState?) {
        val phase = (downloadState ?: ModelDownloadService.states.value[selectedModel.id])?.phase
        val isDownloaded = manager.isDownloaded() || phase === ModelDownloadService.DownloadPhase.Completed
        val isDownloading = phase?.isActive == true
        val isFailed = phase is ModelDownloadService.DownloadPhase.Failed
        val isUserCancelled = userCancelledModelId == selectedModel.id
        if (!isDownloaded && !isDownloading && !isFailed && !isUserCancelled) {
            ModelDownloadService.start(context, selectedModel)
        }
    }

    fun headerIndicatorState(
        isDownloaded: Boolean,
        isDownloading: Boolean,
        isExtracting: Boolean,
        progress: ModelManager.DownloadProgress?,
        error: String?,
    ): CompactModelIndicatorState = when {
        isExtracting -> CompactModelIndicatorState.Extracting
        isDownloading -> CompactModelIndicatorState.Downloading(progress?.fraction ?: 0f)
        error != null -> CompactModelIndicatorState.Failed
        isDownloaded -> CompactModelIndicatorState.Ready
        else -> CompactModelIndicatorState.Hidden
    }
}

/**
 * Multi-step onboarding mirroring muesli-ios OnboardingView.swift (no sync step):
 * Profile → Microphone → Speech Model → Keyboard → Try It → AI Summaries,
 * tailored by the selected use case.
 */
@Composable
fun OnboardingScreen(
    onFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val store = remember { SharedStore(context) }
    val reduceMotion = rememberReduceMotion()
    val modelController = remember {
        OnboardingModelDownloadController(context.applicationContext, store)
    }
    val downloadStates by ModelDownloadService.states.collectAsState()
    val selectedDownloadState = downloadStates[modelController.selectedModel.id]
    val selectedPhase = selectedDownloadState?.phase
    val isModelDownloaded = remember(modelController.selectedModel.id, selectedPhase) {
        modelController.manager.isDownloaded() || selectedPhase === ModelDownloadService.DownloadPhase.Completed
    }
    val isModelDownloading = selectedPhase?.isActive == true
    val modelProgress = selectedDownloadState?.progress
    val isModelExtracting = selectedPhase === ModelDownloadService.DownloadPhase.Extracting
    val modelError = (selectedPhase as? ModelDownloadService.DownloadPhase.Failed)?.message

    LaunchedEffect(isModelDownloaded, modelController.selectedModel.id) {
        if (isModelDownloaded) {
            SherpaRecognizerHolder.prewarmAsync(context.applicationContext)
        }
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
    var testCompleted by remember { mutableStateOf(false) }
    var testActive by remember { mutableStateOf(false) }
    var summarySignInInProgress by remember { mutableStateOf(false) }
    var summaryActionHandler by remember { mutableStateOf<(() -> Unit)?>(null) }
    var summaryPrimaryLabel by remember { mutableStateOf("Finish without summaries") }

    fun finish() {
        store.selectedModelId = modelController.selectedModel.id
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
        OnboardingStep.MODEL -> if (isModelDownloading && !isModelDownloaded) "Continue in Background" else "Continue"
        OnboardingStep.TEST -> when {
            !testCompleted -> "Skip Test"
            safeIndex == steps.lastIndex -> "Finish"
            else -> "Looks good"
        }
        OnboardingStep.SUMMARY -> summaryPrimaryLabel
        else -> "Continue"
    }

    val footerPrimaryEnabled: Boolean = when (step) {
        OnboardingStep.PROFILE -> profileName.isNotBlank()
        OnboardingStep.MICROPHONE -> micGranted
        OnboardingStep.KEYBOARD -> keyboardEnabled
        OnboardingStep.MODEL -> isModelDownloaded || isModelDownloading
        OnboardingStep.TEST -> !testActive
        OnboardingStep.SUMMARY -> !summarySignInInProgress
    }

    val footerSkipLabel: String? = when (step) {
        OnboardingStep.KEYBOARD -> if (!keyboardEnabled) "Skip for now" else null
        OnboardingStep.MODEL -> if (!isModelDownloaded && !isModelDownloading) "Skip for now" else null
        OnboardingStep.TEST -> null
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
            modelIndicator = modelController.headerIndicatorState(
                isDownloaded = isModelDownloaded,
                isDownloading = isModelDownloading,
                isExtracting = isModelExtracting,
                progress = modelProgress,
                error = modelError,
            ),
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
                        isModelDownloaded = isModelDownloaded,
                        isModelDownloading = isModelDownloading,
                        modelShortName = modelController.selectedModel.shortName,
                    )
                    OnboardingStep.MODEL -> ModelStep(
                        controller = modelController,
                        downloadStates = downloadStates,
                        isDownloaded = isModelDownloaded,
                        isDownloading = isModelDownloading,
                        isExtracting = isModelExtracting,
                        progress = modelProgress,
                        error = modelError,
                    )
                    OnboardingStep.TEST -> TestDictationStep(
                        store = store,
                        modelController = modelController,
                        isDownloaded = isModelDownloaded,
                        isDownloading = isModelDownloading,
                        isExtracting = isModelExtracting,
                        progress = modelProgress,
                        error = modelError,
                        onTestStateChange = { active, completed ->
                            testActive = active
                            testCompleted = completed
                        },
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
    isModelDownloaded: Boolean,
    isModelDownloading: Boolean,
    modelShortName: String,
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
                    when {
                        isModelDownloaded -> "Tap below, switch to Muesli Keyboard with the globe or keyboard-picker button, and try a quick dictation."
                        isModelDownloading -> "You can enable Muesli Keyboard now — $modelShortName is finishing in the background so dictation will work as soon as it's ready."
                        else -> "Enable Muesli Keyboard now, then download $modelShortName in Settings → Models to dictate."
                    },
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
private fun ModelStep(
    controller: OnboardingModelDownloadController,
    downloadStates: Map<String, ModelDownloadService.DownloadState>,
    isDownloaded: Boolean,
    isDownloading: Boolean,
    isExtracting: Boolean,
    progress: ModelManager.DownloadProgress?,
    error: String?,
) {
    val colors = MuesliTheme.colors
    val selected = controller.selectedModel
    val manager = controller.manager
    val downloadState = downloadStates[selected.id]

    LaunchedEffect(selected.id) {
        controller.autoStartIfNeeded(downloadState)
    }

    OnboardingStepBody(
        title = "Speech Model",
        subtitle = "Pick the on-device model that transcribes your voice. Downloads once and runs completely offline.",
        hasSkipButton = !isDownloaded && !isDownloading,
    ) {
        OnboardingCard {
            SpeechModels.all.forEach { model: SpeechModel ->
                OnboardingChoiceRow(
                    title = if (model == SpeechModels.PARAKEET_110M) "${model.displayName} · Recommended" else model.displayName,
                    subtitle = "${model.capabilityLabel} · ${manager.formatBytes(model.totalSizeBytes)}",
                    selected = model.id == selected.id,
                    onClick = { controller.selectModel(model, downloadStates) },
                )
            }
        }

        OnboardingCard {
            Text(
                when {
                    isDownloaded -> "${selected.shortName} is ready"
                    isExtracting -> "Extracting…"
                    isDownloading && progress != null ->
                        "${(progress.fraction * 100).toInt()}% · ${manager.formatBytes(progress.totalBytesDone)} of ${manager.formatBytes(progress.totalBytes)}"
                    isDownloading -> "Starting download…"
                    else -> "${selected.shortName} needs a one-time download"
                },
                style = MuesliTypography.headline,
                color = if (isDownloaded) colors.success else colors.textPrimary,
            )

            if (isDownloading) {
                if (progress != null && !isExtracting) {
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

            if (!isDownloaded && !isDownloading) {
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
    isDownloaded: Boolean,
    isDownloading: Boolean,
    isExtracting: Boolean,
    progress: ModelManager.DownloadProgress?,
    error: String?,
    onTestStateChange: (active: Boolean, completed: Boolean) -> Unit,
) {
    val context = LocalContext.current
    val colors = MuesliTheme.colors
    val scope = rememberCoroutineScope()
    val engine = remember { SherpaOnnxEngine(context.applicationContext) }
    val liveLevelFlow = remember { MutableStateFlow(0f) }

    var recording by remember { mutableStateOf(false) }
    var transcribing by remember { mutableStateOf(false) }
    var transcript by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(recording, transcribing, transcript) {
        onTestStateChange(recording || transcribing, transcript.isNotBlank())
    }

    DisposableEffect(Unit) {
        onDispose {
            engine.cancel()
            liveLevelFlow.value = 0f
            onTestStateChange(false, false)
        }
    }

    OnboardingStepBody(
        title = "Try It",
        subtitle = if (isDownloaded) {
            "Try saying: \"testing this one out\""
        } else {
            "Your speech model is still preparing in the background. You can skip this test for now."
        },
        hasSkipButton = false,
    ) {
        OnboardingCard {
            if (!isDownloaded) {
                Text(
                    when {
                        isExtracting -> "Extracting ${modelController.selectedModel.shortName}…"
                        isDownloading && progress != null ->
                            "Downloading ${modelController.selectedModel.shortName} · ${(progress.fraction * 100).toInt()}%"
                        isDownloading -> "Preparing ${modelController.selectedModel.shortName}…"
                        error != null -> error
                        else -> "Download ${modelController.selectedModel.shortName} to test live dictation here."
                    },
                    style = MuesliTypography.callout,
                    color = if (error != null) colors.destructive else colors.textSecondary,
                )
                if (isDownloading) {
                    if (progress != null && !isExtracting) {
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
                        level = null,
                        levelProvider = { if (recording) liveLevelFlow.value else null },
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
                            liveLevelFlow.value = 0f
                            engine.stopListening()
                        } else {
                            transcript = ""
                            errorText = null
                            engine.setAmplitudeListener { liveLevelFlow.value = it }
                            engine.startListening(
                                onPartialResult = { },
                                onFinalResult = { text ->
                                    transcribing = false
                                    liveLevelFlow.value = 0f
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
                                    recording = false
                                    transcribing = false
                                    liveLevelFlow.value = 0f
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
                if (recording) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        TextButton(
                            onClick = {
                                engine.cancel()
                                recording = false
                                liveLevelFlow.value = 0f
                            },
                        ) {
                            Text(
                                "Discard",
                                style = MuesliTypography.captionMedium,
                                color = colors.textSecondary,
                            )
                        }
                    }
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
    LaunchedEffect(Unit) {
        onPrimaryStateChange("Finish", false) {
            onFinish()
        }
    }

    OnboardingStepBody(
        title = "AI Summaries",
        subtitle = "Optionally connect a provider to turn meeting transcripts into structured notes. You can configure this anytime in Settings.",
        hasSkipButton = false,
    ) {
        com.phequals7.muesli.ui.dashboard.settings.SummarySettingsSection(
            store = store,
            showMasterToggle = true,
        )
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
