package com.phequals7.muesli.ui.onboarding

import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.phequals7.muesli.R
import com.phequals7.muesli.theme.MuesliCorners
import com.phequals7.muesli.theme.MuesliSpacing
import com.phequals7.muesli.theme.MuesliTheme
import com.phequals7.muesli.theme.MuesliTypography
import com.phequals7.muesli.ui.components.MuesliPrimaryButton
import com.phequals7.muesli.ui.components.MuesliSurfaceCard
import com.phequals7.muesli.ui.components.muesliPressable

/** What the user wants Muesli for — tailors the step list (iOS OnboardingUseCase). */
enum class OnboardingUseCase(
    val id: String,
    val label: String,
    val detail: String,
    val icon: ImageVector,
) {
    VOICE_NOTES("voice_notes", "Voice Notes", "Dictate and keep searchable notes", Icons.Default.Mic),
    COPY("copy", "Transcribe & Copy", "Speech straight to your clipboard", Icons.Default.ContentCopy),
    KEYBOARD("keyboard", "Keyboard", "Voice typing in any app", Icons.Default.Keyboard),
    MEETINGS("meetings", "Meetings", "Record and summarize meetings", Icons.Default.Groups),
    EVERYTHING("everything", "Everything", "The full Muesli experience", Icons.Default.GridView),
    ;

    val showsKeyboardStep: Boolean get() = this == KEYBOARD || this == EVERYTHING
    val showsTestStep: Boolean get() = this != MEETINGS
    val showsSummaryStep: Boolean get() = this == MEETINGS || this == EVERYTHING

    companion object {
        fun fromId(id: String?): OnboardingUseCase = entries.firstOrNull { it.id == id } ?: EVERYTHING
    }
}

/** Ordered steps for a use case (iOS OnboardingStep.orderedSteps parity, no sync step). */
enum class OnboardingStep(
    val title: String,
    val headerSubtitle: String,
) {
    PROFILE("Profile", "Tell Muesli how you plan to use it."),
    MICROPHONE("Microphone", "Allow local audio capture."),
    MODEL("Speech Model", "Download local transcription."),
    KEYBOARD("Keyboard", "Enable voice typing in any app."),
    TEST("Try It", "Confirm voice notes work on this device."),
    SUMMARY("AI Summaries", "Connect meeting summary providers."),
    ;

    companion object {
        fun forUseCase(useCase: OnboardingUseCase): List<OnboardingStep> = buildList {
            add(PROFILE)
            add(MICROPHONE)
            add(MODEL)
            if (useCase.showsKeyboardStep) add(KEYBOARD)
            if (useCase.showsTestStep) add(TEST)
            if (useCase.showsSummaryStep) add(SUMMARY)
        }
    }
}

/** Compact model download indicator state shown in the onboarding header. */
internal sealed interface CompactModelIndicatorState {
    data object Hidden : CompactModelIndicatorState
    data class Downloading(val progress: Float) : CompactModelIndicatorState
    data object Extracting : CompactModelIndicatorState
    data object Ready : CompactModelIndicatorState
    data object Failed : CompactModelIndicatorState
}

/** Persistent header with brand icon, title, subtitle, compact model pie indicator, and segmented capsules. */
@Composable
internal fun OnboardingProgressHeader(
    step: OnboardingStep,
    stepIndex: Int,
    stepCount: Int,
    modelIndicator: CompactModelIndicatorState,
) {
    val colors = MuesliTheme.colors
    Column(
        verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.backgroundBase)
            .padding(
                start = MuesliSpacing.s20,
                end = MuesliSpacing.s20,
                top = MuesliSpacing.s20,
                bottom = MuesliSpacing.s12,
            ),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Image(
                painter = painterResource(id = R.drawable.ic_muesli_logo),
                contentDescription = "Muesli logo",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(10.dp)),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    "Set up muesli",
                    style = MuesliTypography.title2,
                    color = colors.textPrimary,
                )
                Text(
                    step.headerSubtitle,
                    style = MuesliTypography.callout,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (modelIndicator != CompactModelIndicatorState.Hidden) {
                CompactModelPreparationIndicator(modelIndicator)
            }
        }

        // Segmented per-step progress capsules (iOS progressHeader parity)
        Row(
            horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
            modifier = Modifier.fillMaxWidth(),
        ) {
            repeat(stepCount) { idx ->
                val fillColor by animateColorAsState(
                    targetValue = if (idx <= stepIndex) colors.accent else colors.surfacePrimary,
                    animationSpec = tween(durationMillis = 260),
                    label = "onboarding-capsule-$idx",
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(fillColor),
                )
            }
        }
    }
}

/** Circular pie progress indicator shown in the header while model prepares in background. */
@Composable
private fun CompactModelPreparationIndicator(state: CompactModelIndicatorState) {
    val colors = MuesliTheme.colors
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(38.dp)
            .clip(CircleShape)
            .background(colors.backgroundRaised.copy(alpha = 0.88f), CircleShape)
            .border(0.5.dp, colors.surfaceBorder, CircleShape),
    ) {
        when (state) {
            is CompactModelIndicatorState.Downloading -> {
                val fraction = state.progress.coerceIn(0f, 1f)
                val accent = colors.accent
                Canvas(modifier = Modifier.size(22.dp)) {
                    drawCircle(
                        color = accent.copy(alpha = 0.40f),
                        style = Stroke(width = 1.5.dp.toPx()),
                    )
                    drawArc(
                        color = accent,
                        startAngle = -90f,
                        sweepAngle = fraction * 360f,
                        useCenter = true,
                    )
                }
            }
            CompactModelIndicatorState.Extracting -> {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = colors.accent,
                    trackColor = colors.surfacePrimary,
                )
            }
            CompactModelIndicatorState.Ready -> {
                Icon(
                    Icons.Default.Check,
                    contentDescription = "Model ready",
                    tint = colors.success,
                    modifier = Modifier.size(16.dp),
                )
            }
            CompactModelIndicatorState.Failed -> {
                Icon(
                    Icons.Default.PriorityHigh,
                    contentDescription = "Model download failed",
                    tint = colors.destructive,
                    modifier = Modifier.size(16.dp),
                )
            }
            CompactModelIndicatorState.Hidden -> Unit
        }
    }
}

/** Floating bottom footer with back chevron button + primary CTA overlaid over scrollable content. */
@Composable
internal fun OnboardingFloatingFooter(
    onBack: (() -> Unit)?,
    primaryLabel: String,
    primaryEnabled: Boolean,
    onPrimary: () -> Unit,
    skipLabel: String? = null,
    onSkip: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = MuesliTheme.colors
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        colors.backgroundBase.copy(alpha = 0f),
                        colors.backgroundBase.copy(alpha = 0.90f),
                        colors.backgroundBase,
                    ),
                ),
            )
            .padding(
                start = MuesliSpacing.s20,
                end = MuesliSpacing.s20,
                top = MuesliSpacing.s20,
                bottom = MuesliSpacing.s16,
            ),
    ) {
        if (skipLabel != null && onSkip != null) {
            TextButton(
                onClick = onSkip,
                modifier = Modifier.padding(bottom = MuesliSpacing.s4),
            ) {
                Text(skipLabel, style = MuesliTypography.callout, color = colors.textSecondary)
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (onBack != null) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(width = 44.dp, height = 48.dp)
                        .muesliPressable(scale = 0.94f)
                        .clip(RoundedCornerShape(MuesliCorners.medium))
                        .background(colors.backgroundRaised.copy(alpha = 0.94f), RoundedCornerShape(MuesliCorners.medium))
                        .border(0.5.dp, colors.surfaceBorder, RoundedCornerShape(MuesliCorners.medium))
                        .clickable(onClick = onBack),
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                        contentDescription = "Back",
                        tint = colors.textPrimary,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            MuesliPrimaryButton(
                onClick = onPrimary,
                enabled = primaryEnabled,
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    primaryLabel,
                    style = MuesliTypography.headline,
                    color = if (primaryEnabled) colors.onAccent else colors.textSecondary,
                )
            }
        }
    }
}

/** Scrollable step body wrapper leaving clearance for the floating footer. */
@Composable
internal fun OnboardingStepBody(
    title: String,
    subtitle: String,
    hasSkipButton: Boolean,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MuesliTheme.colors
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(
                start = MuesliSpacing.s20,
                end = MuesliSpacing.s20,
                top = MuesliSpacing.s20,
                bottom = if (hasSkipButton) 172.dp else 136.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s16),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s8)) {
            Text(title, style = MuesliTypography.title1, color = colors.textPrimary)
            Text(subtitle, style = MuesliTypography.body, color = colors.textSecondary)
        }
        content()
    }
}

/** Selectable use-case card for the 2-column Profile grid (iOS useCaseCard parity). */
@Composable
internal fun OnboardingUseCaseCard(
    useCase: OnboardingUseCase,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MuesliTheme.colors
    val shape = RoundedCornerShape(MuesliCorners.medium)
    Column(
        verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
        modifier = modifier
            .heightIn(min = 108.dp)
            .muesliPressable(scale = 0.97f)
            .clip(shape)
            .background(if (selected) colors.accentSubtle else colors.backgroundRaised, shape)
            .border(
                width = if (selected) 1.5.dp else 0.5.dp,
                color = if (selected) colors.accent else colors.surfaceBorder,
                shape = shape,
            )
            .clickable(onClick = onClick)
            .padding(MuesliSpacing.s12),
    ) {
        Icon(
            imageVector = useCase.icon,
            contentDescription = null,
            tint = if (selected) colors.accent else colors.textSecondary,
            modifier = Modifier.size(22.dp),
        )
        Text(
            useCase.label,
            style = MuesliTypography.headline,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            useCase.detail,
            style = MuesliTypography.caption,
            color = colors.textTertiary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Card container matching Phase 1 opaque raised surfaces. */
@Composable
internal fun OnboardingCard(content: @Composable ColumnScope.() -> Unit) {
    MuesliSurfaceCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(MuesliSpacing.s16),
            verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
            content = content,
        )
    }
}

/** Selectable option row (model picker). */
@Composable
internal fun OnboardingChoiceRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = MuesliTheme.colors
    val shape = RoundedCornerShape(MuesliCorners.small)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .muesliPressable(scale = 0.985f)
            .clip(shape)
            .background(if (selected) colors.accentSubtle else Color.Transparent, shape)
            .border(
                width = if (selected) 1.dp else 0.5.dp,
                color = if (selected) colors.accent else colors.surfaceBorder,
                shape = shape,
            )
            .clickable { onClick() }
            .padding(MuesliSpacing.s12),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                title,
                style = if (selected) MuesliTypography.headline else MuesliTypography.callout,
                color = if (selected) colors.accent else colors.textPrimary,
            )
            Text(subtitle, style = MuesliTypography.caption, color = colors.textSecondary)
        }
        if (selected) {
            Icon(
                Icons.Default.Check,
                contentDescription = "Selected",
                tint = colors.accent,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/** Status icon tile (granted = green check). */
@Composable
internal fun OnboardingStatusTile(done: Boolean, icon: ImageVector) {
    val colors = MuesliTheme.colors
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(RoundedCornerShape(MuesliCorners.small))
            .background(if (done) colors.syncGreenSubtle else colors.surfacePrimary)
            .border(0.5.dp, if (done) colors.success.copy(alpha = 0.4f) else colors.surfaceBorder, RoundedCornerShape(MuesliCorners.small)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = if (done) Icons.Default.Check else icon,
            contentDescription = null,
            tint = if (done) colors.success else colors.textPrimary,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
internal fun rememberReduceMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        }.getOrDefault(false)
    }
}
