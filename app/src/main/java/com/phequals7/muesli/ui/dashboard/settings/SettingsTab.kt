package com.phequals7.muesli.ui.dashboard.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.phequals7.muesli.audio.AudioInputRouteManager
import com.phequals7.muesli.bubble.BubbleService
import com.phequals7.muesli.data.SharedStore
import com.phequals7.muesli.data.entity.CustomWord
import com.phequals7.muesli.engine.SherpaRecognizerHolder
import com.phequals7.muesli.meetings.MeetingTemplate
import com.phequals7.muesli.model.ModelManager
import com.phequals7.muesli.model.SpeechModel
import com.phequals7.muesli.model.SpeechModelKind
import com.phequals7.muesli.model.SpeechModels
import com.phequals7.muesli.summaries.ChatGptAuthManager
import com.phequals7.muesli.summaries.MeetingSummaryClient
import com.phequals7.muesli.theme.AppearanceController
import com.phequals7.muesli.theme.LocalMuesliBottomBarClearance
import com.phequals7.muesli.theme.MuesliAccentTheme
import com.phequals7.muesli.theme.MuesliCorners
import com.phequals7.muesli.theme.MuesliDarkColors
import com.phequals7.muesli.theme.MuesliLightColors
import com.phequals7.muesli.theme.MuesliSpacing
import com.phequals7.muesli.theme.MuesliTheme
import com.phequals7.muesli.theme.MuesliTypography
import com.phequals7.muesli.ui.components.MuesliPrimaryButton
import com.phequals7.muesli.ui.components.MuesliSurfaceCard
import com.phequals7.muesli.ui.components.muesliPressable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Settings hub — mirrored from muesli-ios SettingsView.swift (excluding sync):
 * Keyboard, Voice Notes, Meetings (with AI Summaries inline), Vocabulary,
 * Models, Appearance, and About.
 */
@Composable
fun SettingsTab(store: SharedStore) {
    val context = LocalContext.current
    val reduceMotion = remember(context) { isReduceMotionEnabled(context) }
    var section by remember { mutableStateOf<SettingsSection?>(null) }

    AnimatedContent(
        targetState = section,
        transitionSpec = {
            if (reduceMotion) {
                fadeIn(tween(150)) togetherWith fadeOut(tween(150))
            } else if (targetState != null) {
                (slideInHorizontally(tween(220)) { it / 4 } + fadeIn(tween(220))) togetherWith
                    (slideOutHorizontally(tween(180)) { -it / 8 } + fadeOut(tween(180)))
            } else {
                (slideInHorizontally(tween(220)) { -it / 4 } + fadeIn(tween(220))) togetherWith
                    (slideOutHorizontally(tween(180)) { it / 8 } + fadeOut(tween(180)))
            }
        },
        label = "settings-section-transition",
    ) { current ->
        when (current) {
            null -> SettingsHub(onOpenSection = { section = it })
            SettingsSection.KEYBOARD -> SettingsScaffold(current, onBack = { section = null }) {
                KeyboardSettings(store)
            }
            SettingsSection.VOICE_NOTES -> SettingsScaffold(current, onBack = { section = null }) {
                VoiceNotesSettings(store)
            }
            SettingsSection.MEETINGS -> SettingsScaffold(current, onBack = { section = null }) {
                MeetingsSettings(store)
            }
            SettingsSection.VOCABULARY -> SettingsScaffold(current, onBack = { section = null }) {
                VocabularySettings(store)
            }
            SettingsSection.MODELS -> SettingsScaffold(current, onBack = { section = null }, showDetailSubtitle = false) {
                ModelsSettings(store)
            }
            SettingsSection.APPEARANCE -> SettingsScaffold(current, onBack = { section = null }) {
                AppearanceSettings()
            }
            SettingsSection.ABOUT -> SettingsScaffold(current, onBack = { section = null }) {
                AboutSettings(store)
            }
        }
    }
}

private enum class SettingsSection(
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
) {
    KEYBOARD("Keyboard", "Mic readiness and dictation keyboard setup.", Icons.Default.Keyboard),
    VOICE_NOTES("Voice Notes", "Recording microphone and quick-capture bubble.", Icons.Default.Mic),
    MEETINGS("Meetings", "Default template, speaker labels, audio, and AI summaries.", Icons.Default.Groups),
    VOCABULARY("Vocabulary", "Filler word removal, custom phrases, names, and acronyms.", Icons.Default.Book),
    MODELS("Models", "Choose and download on-device Parakeet models.", Icons.Default.Memory),
    APPEARANCE("Appearance", "Light and dark mode, and app accent.", Icons.Default.Palette),
    ABOUT("About", "Version, profile, source code, and open-source libraries.", Icons.Default.Info),
}

// ───────────────────────────── hub ─────────────────────────────

@Composable
private fun SettingsHub(onOpenSection: (SettingsSection) -> Unit) {
    val colors = MuesliTheme.colors
    val bottomClearance = LocalMuesliBottomBarClearance.current

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = MuesliSpacing.s16,
            end = MuesliSpacing.s16,
            top = MuesliSpacing.s16,
            bottom = MuesliSpacing.s20 + bottomClearance,
        ),
        verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s16),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s4)) {
                Text(
                    "Settings",
                    style = MuesliTypography.title1,
                    color = colors.textPrimary,
                )
                Text(
                    "Keyboard, voice notes, meetings, and local models.",
                    style = MuesliTypography.callout,
                    color = colors.textSecondary,
                )
            }
        }

        item {
            MuesliSurfaceCard {
                Column {
                    SettingsSection.entries.forEachIndexed { index, section ->
                        SettingsHubRow(
                            section = section,
                            onClick = { onOpenSection(section) },
                        )
                        if (index < SettingsSection.entries.lastIndex) {
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = colors.surfaceBorder,
                                modifier = Modifier.padding(start = 60.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsHubRow(
    section: SettingsSection,
    onClick: () -> Unit,
) {
    val colors = MuesliTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
        modifier = Modifier
            .fillMaxWidth()
            .muesliPressable(scale = 0.985f)
            .clickable { onClick() }
            .padding(horizontal = MuesliSpacing.s16, vertical = 14.dp),
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(MuesliCorners.small))
                .background(colors.accentSubtle),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                section.icon,
                contentDescription = null,
                tint = colors.accent,
                modifier = Modifier.size(18.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                section.title,
                style = MuesliTypography.headline,
                color = colors.textPrimary,
            )
            Text(
                section.subtitle,
                style = MuesliTypography.caption,
                color = colors.textSecondary,
            )
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = colors.textTertiary,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun SettingsScaffold(
    section: SettingsSection,
    onBack: () -> Unit,
    showDetailSubtitle: Boolean = true,
    content: @Composable () -> Unit,
) {
    val colors = MuesliTheme.colors
    val bottomClearance = LocalMuesliBottomBarClearance.current

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = MuesliSpacing.s16,
            end = MuesliSpacing.s16,
            top = MuesliSpacing.s12,
            bottom = MuesliSpacing.s24 + bottomClearance,
        ),
        verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s16),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s12)) {
                // iOS-style floating pill back button
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier
                        .muesliPressable(scale = 0.96f)
                        .clip(CircleShape)
                        .background(colors.backgroundRaised.copy(alpha = 0.9f), CircleShape)
                        .border(0.5.dp, colors.surfaceBorder, CircleShape)
                        .clickable(onClick = onBack)
                        .padding(start = 8.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                        contentDescription = "Back to Settings",
                        tint = colors.accent,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        "Settings",
                        style = MuesliTypography.headline,
                        color = colors.accent,
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s4)) {
                    Text(
                        section.title,
                        style = MuesliTypography.title1,
                        color = colors.textPrimary,
                    )
                    if (showDetailSubtitle) {
                        Text(
                            section.subtitle,
                            style = MuesliTypography.callout,
                            color = colors.textSecondary,
                        )
                    }
                }
            }
        }

        item { content() }
    }
}

// ─────────────────────── shared row components ───────────────────────

@Composable
private fun SettingsSectionLabel(text: String) {
    Text(
        text = text.uppercase(),
        style = MuesliTypography.captionMedium,
        color = MuesliTheme.colors.textTertiary,
        modifier = Modifier.padding(start = MuesliSpacing.s4),
    )
}

@Composable
private fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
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

@Composable
private fun ToggleRow(
    icon: ImageVector? = null,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = MuesliTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (icon != null) {
            Icon(
                icon,
                contentDescription = null,
                tint = colors.accent,
                modifier = Modifier.size(20.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(title, style = MuesliTypography.headline, color = colors.textPrimary)
            Text(subtitle, style = MuesliTypography.caption, color = colors.textSecondary)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = colors.onAccent,
                checkedTrackColor = colors.accent,
                uncheckedThumbColor = colors.textSecondary,
                uncheckedTrackColor = colors.surfacePrimary,
                uncheckedBorderColor = colors.surfaceBorder,
            ),
        )
    }
}

@Composable
private fun ChoiceRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    accentWhenSelected: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = MuesliTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .muesliPressable(scale = 0.985f)
            .clip(RoundedCornerShape(MuesliCorners.small))
            .clickable { onClick() }
            .padding(vertical = MuesliSpacing.s8, horizontal = MuesliSpacing.s4),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                title,
                style = if (selected) MuesliTypography.headline else MuesliTypography.callout,
                color = if (selected && accentWhenSelected) colors.accent else colors.textPrimary,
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

@Composable
private fun settingsTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = MuesliTheme.colors.surfacePrimary,
    unfocusedContainerColor = MuesliTheme.colors.surfacePrimary,
    focusedTextColor = MuesliTheme.colors.textPrimary,
    unfocusedTextColor = MuesliTheme.colors.textPrimary,
    cursorColor = MuesliTheme.colors.accent,
    focusedBorderColor = MuesliTheme.colors.accent,
    unfocusedBorderColor = MuesliTheme.colors.surfaceBorder,
    focusedLabelColor = MuesliTheme.colors.accent,
    unfocusedLabelColor = MuesliTheme.colors.textSecondary,
)

// ─────────────────────── Keyboard ───────────────────────

@Composable
private fun KeyboardSettings(store: SharedStore) {
    val context = LocalContext.current
    val colors = MuesliTheme.colors
    var keepMicReady by remember { mutableStateOf(store.keepMicReady) }

    Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s16)) {
        SettingsCard {
            ToggleRow(
                icon = Icons.Default.Mic,
                title = "Keep mic ready",
                subtitle = "The keyboard prewarms the speech model when it opens — recording still only starts when you tap the mic.",
                checked = keepMicReady,
                onCheckedChange = {
                    keepMicReady = it
                    store.keepMicReady = it
                },
            )
            HorizontalDivider(thickness = 0.5.dp, color = colors.surfaceBorder)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                modifier = Modifier
                    .fillMaxWidth()
                    .muesliPressable(scale = 0.985f)
                    .clip(RoundedCornerShape(MuesliCorners.small))
                    .clickable { context.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
                    .padding(vertical = MuesliSpacing.s8),
            ) {
                Icon(
                    Icons.Default.Keyboard,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(20.dp),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text("Keyboard setup", style = MuesliTypography.headline, color = colors.textPrimary)
                    Text(
                        "Enable or switch to the Muesli keyboard in Android settings.",
                        style = MuesliTypography.caption,
                        color = colors.textSecondary,
                    )
                }
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = colors.textTertiary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

// ─────────────────────── Voice Notes ───────────────────────

@Composable
private fun VoiceNotesSettings(store: SharedStore) {
    val context = LocalContext.current
    val colors = MuesliTheme.colors
    var bubbleEnabled by remember { mutableStateOf(store.bubbleEnabled) }
    var micPreference by remember {
        mutableStateOf(AudioInputRouteManager.MicPreference.fromId(store.micPreference))
    }
    val routeManager = remember { AudioInputRouteManager(context) }
    var retainVoiceNoteAudio by remember { mutableStateOf(store.retainVoiceNoteAudio) }

    Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s16)) {
        SettingsCard {
            ToggleRow(
                icon = Icons.Default.GraphicEq,
                title = "Save voice note audio",
                subtitle = "Keep WAV recordings on this device so you can play them back, export, or re-transcribe later.",
                checked = retainVoiceNoteAudio,
                onCheckedChange = {
                    retainVoiceNoteAudio = it
                    store.retainVoiceNoteAudio = it
                },
            )
        }

        SettingsCard {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
            ) {
                Icon(Icons.Default.Mic, contentDescription = null, tint = colors.accent, modifier = Modifier.size(18.dp))
                Text("Recording Microphone", style = MuesliTypography.headline, color = colors.textPrimary)
            }
            AudioInputRouteManager.MicPreference.entries.forEachIndexed { index, option ->
                ChoiceRow(
                    title = option.label,
                    subtitle = micPreferenceSubtitle(routeManager, option),
                    selected = micPreference == option,
                    onClick = {
                        micPreference = option
                        store.micPreference = option.id
                    },
                )
                if (index < AudioInputRouteManager.MicPreference.entries.lastIndex) {
                    HorizontalDivider(thickness = 0.5.dp, color = colors.surfaceBorder)
                }
            }
        }

        SettingsCard {
            Text("Quick Capture", style = MuesliTypography.headline, color = colors.textPrimary)
            ToggleRow(
                icon = Icons.Default.BubbleChart,
                title = "Floating mic bubble",
                subtitle = "A draggable bubble floats over other apps. Tap it to dictate — the note is saved and copied to your clipboard.",
                checked = bubbleEnabled && Settings.canDrawOverlays(context),
                onCheckedChange = { enabled ->
                    if (enabled && !Settings.canDrawOverlays(context)) {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:${context.packageName}"),
                            ),
                        )
                    } else {
                        bubbleEnabled = enabled
                        store.bubbleEnabled = enabled
                        val intent = Intent(context, BubbleService::class.java)
                        if (enabled) context.startService(intent) else context.stopService(intent)
                    }
                },
            )
        }
    }
}

// ─────────────────────── Meetings + AI Summaries ───────────────────────

@Composable
private fun MeetingsSettings(store: SharedStore) {
    val colors = MuesliTheme.colors
    var defaultTemplate by remember { mutableStateOf(MeetingTemplate.fromId(store.defaultMeetingTemplate)) }
    var retainAudio by remember { mutableStateOf(store.retainMeetingAudio) }
    var speakerLabels by remember { mutableStateOf(store.speakerLabelsEnabled) }

    Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s16)) {
        SettingsCard {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
            ) {
                Icon(Icons.Default.Description, contentDescription = null, tint = colors.accent, modifier = Modifier.size(18.dp))
                Text("Default Template", style = MuesliTypography.headline, color = colors.textPrimary)
            }
            MeetingTemplate.entries.forEachIndexed { index, template ->
                ChoiceRow(
                    title = template.label,
                    subtitle = template.detail,
                    selected = template == defaultTemplate,
                    onClick = {
                        defaultTemplate = template
                        store.defaultMeetingTemplate = template.id
                    },
                )
                if (index < MeetingTemplate.entries.lastIndex) {
                    HorizontalDivider(thickness = 0.5.dp, color = colors.surfaceBorder)
                }
            }
        }

        SettingsCard {
            Text("Recording", style = MuesliTypography.headline, color = colors.textPrimary)
            ToggleRow(
                icon = Icons.Default.RecordVoiceOver,
                title = "Speaker labels",
                subtitle = "Diarizes the meeting on-device after you stop and groups the transcript by speaker. Adds a short processing step.",
                checked = speakerLabels,
                onCheckedChange = {
                    speakerLabels = it
                    store.speakerLabelsEnabled = it
                },
            )
            HorizontalDivider(thickness = 0.5.dp, color = colors.surfaceBorder)
            ToggleRow(
                icon = Icons.Default.GraphicEq,
                title = "Retain meeting audio",
                subtitle = "Keeps the WAV file on device for future playback and speaker separation.",
                checked = retainAudio,
                onCheckedChange = {
                    retainAudio = it
                    store.retainMeetingAudio = it
                },
            )
        }

        // AI Summaries merged directly into Meetings (matching iOS SettingsView.swift)
        SettingsSectionLabel("AI Summaries")
        AiSummariesSettingsContent(store)
    }
}

@Composable
private fun AiSummariesSettingsContent(store: SharedStore) {
    val context = LocalContext.current
    val colors = MuesliTheme.colors
    val scope = rememberCoroutineScope()
    val authManager = remember { ChatGptAuthManager(context.applicationContext) }

    var summariesEnabled by remember { mutableStateOf(store.summariesEnabled) }
    var backend by remember { mutableStateOf(store.summaryBackend) }
    var chatGptModel by remember { mutableStateOf(store.chatGptModel) }
    var openRouterModel by remember { mutableStateOf(store.openRouterModel) }
    var apiKeyInput by remember { mutableStateOf(store.openRouterApiKey) }
    var isSignedIn by remember { mutableStateOf(authManager.isAuthenticated) }
    var signInInProgress by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s16)) {
        SettingsCard {
            ToggleRow(
                icon = Icons.Default.AutoAwesome,
                title = "Meeting Summaries",
                subtitle = "Structured notes after local transcription. Transcript text is sent to the selected provider only when this is on.",
                checked = summariesEnabled,
                onCheckedChange = {
                    summariesEnabled = it
                    store.summariesEnabled = it
                },
            )
        }

        SettingsCard {
            Text("Summary Backend", style = MuesliTypography.headline, color = colors.textPrimary)
            ChoiceRow(
                title = "ChatGPT",
                subtitle = "Sign in with your ChatGPT account (primary)",
                selected = backend == "chatgpt",
                onClick = {
                    backend = "chatgpt"
                    store.summaryBackend = "chatgpt"
                },
            )
            HorizontalDivider(thickness = 0.5.dp, color = colors.surfaceBorder)
            ChoiceRow(
                title = "OpenRouter",
                subtitle = "Bring your own API key",
                selected = backend == "openrouter",
                onClick = {
                    backend = "openrouter"
                    store.summaryBackend = "openrouter"
                },
            )
        }

        if (backend == "chatgpt") {
            SettingsCard {
                Text("ChatGPT Account", style = MuesliTypography.headline, color = colors.textPrimary)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(if (isSignedIn) colors.success else colors.textTertiary),
                    )
                    Spacer(modifier = Modifier.width(MuesliSpacing.s8))
                    Text(
                        if (isSignedIn) "Signed in" else "Not signed in",
                        style = MuesliTypography.callout,
                        color = if (isSignedIn) colors.success else colors.textSecondary,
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

                if (!isSignedIn) {
                    MuesliPrimaryButton(
                        onClick = {
                            signInInProgress = true
                            statusMessage = null
                            scope.launch {
                                val error = authManager.signIn { intent -> context.startActivity(intent) }
                                signInInProgress = false
                                if (error == null) {
                                    isSignedIn = true
                                    statusMessage = null
                                } else {
                                    statusMessage = error
                                }
                            }
                        },
                        enabled = !signInInProgress,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Sign in with ChatGPT", color = colors.onAccent)
                    }
                    Text(
                        "Opens auth.openai.com in your browser. Times out after 5 minutes. Tokens stay on this device.",
                        style = MuesliTypography.caption,
                        color = colors.textSecondary,
                    )
                } else {
                    TextButton(onClick = {
                        authManager.signOut()
                        isSignedIn = false
                    }) {
                        Text("Sign Out", style = MuesliTypography.captionMedium, color = colors.destructive)
                    }
                }

                statusMessage?.let {
                    Text(it, style = MuesliTypography.caption, color = colors.destructive)
                }
            }

            SettingsCard {
                Text("Summary Model", style = MuesliTypography.headline, color = colors.textPrimary)
                MeetingSummaryClient.CHATGPT_MODEL_PRESETS.forEachIndexed { index, preset ->
                    ChoiceRow(
                        title = preset,
                        subtitle = if (preset == "gpt-5.5") "Default" else "Faster, cheaper",
                        selected = chatGptModel == preset,
                        onClick = {
                            chatGptModel = preset
                            store.chatGptModel = preset
                        },
                    )
                    if (index < MeetingSummaryClient.CHATGPT_MODEL_PRESETS.lastIndex) {
                        HorizontalDivider(thickness = 0.5.dp, color = colors.surfaceBorder)
                    }
                }
            }
        } else {
            SettingsCard {
                Text("OpenRouter API Key", style = MuesliTypography.headline, color = colors.textPrimary)
                OutlinedTextField(
                    value = apiKeyInput,
                    onValueChange = {
                        apiKeyInput = it
                        store.openRouterApiKey = it.trim()
                    },
                    placeholder = { Text("sk-or-...", color = colors.textTertiary) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    colors = settingsTextFieldColors(),
                    shape = RoundedCornerShape(MuesliCorners.small),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    if (store.openRouterApiKey.isNotBlank()) "Key saved on this device." else "Get a key at openrouter.ai/keys",
                    style = MuesliTypography.caption,
                    color = colors.textSecondary,
                )
            }

            SettingsCard {
                Text("Summary Model", style = MuesliTypography.headline, color = colors.textPrimary)
                MeetingSummaryClient.OPENROUTER_MODEL_PRESETS.forEachIndexed { index, preset ->
                    ChoiceRow(
                        title = preset.substringAfter('/').substringBefore(':'),
                        subtitle = preset,
                        selected = openRouterModel == preset,
                        onClick = {
                            openRouterModel = preset
                            store.openRouterModel = preset
                        },
                    )
                    if (index < MeetingSummaryClient.OPENROUTER_MODEL_PRESETS.lastIndex) {
                        HorizontalDivider(thickness = 0.5.dp, color = colors.surfaceBorder)
                    }
                }
            }
        }
    }
}

// ─────────────────────── Vocabulary ───────────────────────

@Composable
private fun VocabularySettings(store: SharedStore) {
    val colors = MuesliTheme.colors
    val scope = rememberCoroutineScope()

    var fillerEnabled by remember { mutableStateOf(store.isFillerWordRemovalEnabled) }
    var customDictEnabled by remember { mutableStateOf(store.isCustomDictionaryEnabled) }
    var customWords by remember { mutableStateOf(emptyList<CustomWord>()) }
    var showAddDialog by remember { mutableStateOf(false) }
    var entryWord by remember { mutableStateOf("") }
    var entryReplacement by remember { mutableStateOf("") }
    var entryThreshold by remember { mutableFloatStateOf(0.85f) }

    LaunchedEffect(Unit) {
        store.getCustomWordsFlow().collect { customWords = it }
    }

    Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s16)) {
        SettingsCard {
            Text("Text Processing", style = MuesliTypography.headline, color = colors.textPrimary)
            ToggleRow(
                title = "Filter filler words",
                subtitle = "Removes 'uh', 'um', 'you know', etc.",
                checked = fillerEnabled,
                onCheckedChange = {
                    fillerEnabled = it
                    store.isFillerWordRemovalEnabled = it
                },
            )
            HorizontalDivider(thickness = 0.5.dp, color = colors.surfaceBorder)
            ToggleRow(
                title = "Custom vocabulary",
                subtitle = "Replace matched words on the fly.",
                checked = customDictEnabled,
                onCheckedChange = {
                    customDictEnabled = it
                    store.isCustomDictionaryEnabled = it
                },
            )
        }

        SettingsCard {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    "Custom Words",
                    style = MuesliTypography.headline,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .muesliPressable(scale = 0.96f)
                        .clip(RoundedCornerShape(MuesliCorners.small))
                        .background(colors.accentSubtle)
                        .border(0.5.dp, colors.accent.copy(alpha = 0.35f), RoundedCornerShape(MuesliCorners.small))
                        .clickable { showAddDialog = true }
                        .padding(horizontal = MuesliSpacing.s12, vertical = 8.dp),
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, tint = colors.accent, modifier = Modifier.size(16.dp))
                    Text("Add", style = MuesliTypography.captionMedium, color = colors.accent)
                }
            }

            if (customWords.isEmpty()) {
                Text(
                    "No custom words yet. Add names, acronyms, or terms to match fuzzy inputs using Jaro-Winkler similarity.",
                    style = MuesliTypography.caption,
                    color = colors.textSecondary,
                )
            } else {
                customWords.forEachIndexed { index, word ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(word.word, style = MuesliTypography.headline, color = colors.textPrimary)
                            if (word.replacement != null) {
                                Text("→ ${word.replacement}", style = MuesliTypography.captionMedium, color = colors.accent)
                            }
                            Text(
                                "Threshold: ${"%.2f".format(word.matchingThreshold)}",
                                style = MuesliTypography.caption,
                                color = colors.textTertiary,
                            )
                        }
                        IconButton(onClick = { scope.launch { store.deleteCustomWordById(word.id) } }) {
                            Icon(
                                Icons.Outlined.Delete,
                                contentDescription = "Delete ${word.word}",
                                tint = colors.destructive,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    if (index < customWords.lastIndex) {
                        HorizontalDivider(thickness = 0.5.dp, color = colors.surfaceBorder)
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            containerColor = colors.backgroundRaised,
            title = { Text("Add Custom Word", style = MuesliTypography.title3, color = colors.textPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s12)) {
                    OutlinedTextField(
                        value = entryWord,
                        onValueChange = { entryWord = it },
                        label = { Text("Word or phrase") },
                        singleLine = true,
                        colors = settingsTextFieldColors(),
                        shape = RoundedCornerShape(MuesliCorners.small),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = entryReplacement,
                        onValueChange = { entryReplacement = it },
                        label = { Text("Replacement (optional)") },
                        singleLine = true,
                        colors = settingsTextFieldColors(),
                        shape = RoundedCornerShape(MuesliCorners.small),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Column {
                        Text(
                            "Matching Threshold: ${"%.2f".format(entryThreshold)}",
                            style = MuesliTypography.caption,
                            color = colors.textSecondary,
                        )
                        Slider(
                            value = entryThreshold,
                            onValueChange = { entryThreshold = it },
                            valueRange = 0.5f..1.0f,
                            colors = SliderDefaults.colors(
                                thumbColor = colors.accent,
                                activeTrackColor = colors.accent,
                                inactiveTrackColor = colors.surfacePrimary,
                            ),
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (entryWord.isNotBlank()) {
                            scope.launch {
                                store.insertCustomWord(
                                    CustomWord(
                                        word = entryWord.trim(),
                                        replacement = entryReplacement.trim().ifBlank { null },
                                        matchingThreshold = entryThreshold.toDouble(),
                                    ),
                                )
                            }
                            showAddDialog = false
                            entryWord = ""
                            entryReplacement = ""
                            entryThreshold = 0.85f
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = colors.onAccent,
                    ),
                    shape = RoundedCornerShape(MuesliCorners.small),
                ) {
                    Text("Add", style = MuesliTypography.captionMedium)
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddDialog = false }) {
                    Text("Cancel", style = MuesliTypography.captionMedium, color = colors.textSecondary)
                }
            },
        )
    }
}

private fun micPreferenceSubtitle(
    routeManager: AudioInputRouteManager,
    option: AudioInputRouteManager.MicPreference,
): String = when (option) {
    AudioInputRouteManager.MicPreference.AUTO -> "Follows the system default route"
    AudioInputRouteManager.MicPreference.PHONE -> "Always uses the built-in phone microphone"
    AudioInputRouteManager.MicPreference.BLUETOOTH ->
        if (routeManager.isAvailable(option)) "Connected — uses the Bluetooth mic (e.g. AirPods)" else "Not connected — falls back to the phone mic"
    AudioInputRouteManager.MicPreference.USB ->
        if (routeManager.isAvailable(option)) "Connected — uses the external USB microphone" else "Not connected — falls back to the phone mic"
}

// ─────────────────────── Models ───────────────────────

@Composable
private fun ModelsSettings(store: SharedStore) {
    val colors = MuesliTheme.colors
    var selectedId by remember { mutableStateOf(SpeechModels.byId(store.selectedModelId).id) }

    Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s16)) {
        SpeechModels.all.forEach { model ->
            SpeechModelCard(
                model = model,
                selected = model.id == selectedId,
                onSelect = {
                    selectedId = model.id
                    store.selectedModelId = model.id
                    SherpaRecognizerHolder.reset()
                },
            )
        }
        SettingsCard {
            Text("About on-device models", style = MuesliTypography.headline, color = colors.textPrimary)
            Text(
                "All models run fully on-device via sherpa-onnx — audio never leaves this phone. The selected model is used for voice notes, the keyboard, and meetings.",
                style = MuesliTypography.caption,
                color = colors.textSecondary,
            )
        }
    }
}

// ─────────────────────── Appearance ───────────────────────

@Composable
private fun AppearanceSettings() {
    val context = LocalContext.current
    val colors = MuesliTheme.colors
    val isDark = AppearanceController.appearanceMode == "dark" ||
        (AppearanceController.appearanceMode != "light" && androidx.compose.foundation.isSystemInDarkTheme())
    val selectedMode = AppearanceController.appearanceMode
    val selectedModeLabel = when (selectedMode) {
        "light" -> "Light"
        "dark" -> "Dark"
        else -> "System"
    }
    val selectedAccent = MuesliAccentTheme.fromId(AppearanceController.accentThemeId)

    Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s16)) {
        SettingsCard {
            Text("Theme", style = MuesliTypography.headline, color = colors.textPrimary)
            listOf("system" to "System", "light" to "Light", "dark" to "Dark").forEachIndexed { index, (mode, label) ->
                ChoiceRow(
                    title = label,
                    subtitle = when (mode) {
                        "system" -> "Follow the phone's dark mode setting"
                        "light" -> "Always use the light appearance"
                        else -> "Always use the dark appearance"
                    },
                    selected = selectedMode == mode,
                    onClick = { AppearanceController.setAppearanceMode(context, mode) },
                )
                if (index < 2) {
                    HorizontalDivider(thickness = 0.5.dp, color = colors.surfaceBorder)
                }
            }

            HorizontalDivider(thickness = 0.5.dp, color = colors.surfaceBorder)

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
            ) {
                Icon(Icons.Default.Palette, contentDescription = null, tint = colors.accent, modifier = Modifier.size(18.dp))
                Column {
                    Text("Accent", style = MuesliTypography.headline, color = colors.textPrimary)
                    Text(selectedAccent.label, style = MuesliTypography.caption, color = colors.textSecondary)
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MuesliAccentTheme.entries.forEach { theme ->
                    val isSelected = selectedAccent == theme
                    val swatchColor = theme.color(dark = isDark)
                    val checkTint = if (isDark) MuesliDarkColors.onAccent else MuesliLightColors.onAccent
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(44.dp)
                            .muesliPressable(scale = 0.90f)
                            .clip(CircleShape)
                            .background(swatchColor, CircleShape)
                            .border(
                                width = if (isSelected) 2.dp else 0.5.dp,
                                color = if (isSelected) colors.textPrimary else colors.surfaceBorder,
                                shape = CircleShape,
                            )
                            .clickable { AppearanceController.setAccentTheme(context, theme.id) },
                    ) {
                        if (isSelected) {
                            Icon(
                                Icons.Default.Check,
                                contentDescription = "${theme.label} selected",
                                tint = checkTint,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }

        // Live Preview card mirroring iOS AppearanceSettingsContent
        SettingsCard {
            Text("Preview", style = MuesliTypography.headline, color = colors.textPrimary)

            Column(
                verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(MuesliCorners.small))
                    .background(colors.surfacePrimary)
                    .border(0.5.dp, colors.surfaceBorder, RoundedCornerShape(MuesliCorners.small))
                    .padding(MuesliSpacing.s12),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(colors.accent)
                            .border(0.5.dp, colors.surfaceBorder, CircleShape),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(selectedAccent.label, style = MuesliTypography.headline, color = colors.textPrimary)
                        Text(
                            "$selectedModeLabel appearance",
                            style = MuesliTypography.caption,
                            color = colors.textSecondary,
                        )
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    PreviewMetricTile(
                        value = "3",
                        label = "streak",
                        tint = Color(0xFFFF9F2D),
                        modifier = Modifier.weight(1f),
                    )
                    PreviewMetricTile(
                        value = "152",
                        label = "WPM",
                        tint = colors.success,
                        modifier = Modifier.weight(1f),
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp)
                            .clip(RoundedCornerShape(MuesliCorners.small))
                            .background(colors.accent),
                    ) {
                        Icon(
                            Icons.Default.Mic,
                            contentDescription = null,
                            tint = colors.onAccent,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            "Record",
                            style = MuesliTypography.captionMedium,
                            color = colors.onAccent,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewMetricTile(
    value: String,
    label: String,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    val colors = MuesliTheme.colors
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier
            .height(52.dp)
            .clip(RoundedCornerShape(MuesliCorners.small))
            .background(tint.copy(alpha = 0.12f))
            .border(0.5.dp, tint.copy(alpha = 0.30f), RoundedCornerShape(MuesliCorners.small)),
    ) {
        Text(value, style = MuesliTypography.headline, color = colors.textPrimary)
        Text(label, style = MuesliTypography.caption, color = colors.textSecondary)
    }
}

// ─────────────────────── About ───────────────────────

private data class OpenSourceLibrary(
    val name: String,
    val license: String,
    val detail: String,
    val icon: ImageVector,
    val url: String,
)

private val OpenSourceLibraries = listOf(
    OpenSourceLibrary(
        name = "sherpa-onnx",
        license = "Apache 2.0",
        detail = "On-device speech recognition, VAD, and speaker diarization runtime by k2-fsa.",
        icon = Icons.Default.GraphicEq,
        url = "https://github.com/k2-fsa/sherpa-onnx",
    ),
    OpenSourceLibrary(
        name = "ONNX Runtime",
        license = "MIT",
        detail = "Cross-platform inference accelerator for quantized speech models by Microsoft.",
        icon = Icons.Default.Memory,
        url = "https://github.com/microsoft/onnxruntime",
    ),
    OpenSourceLibrary(
        name = "Parakeet",
        license = "CC BY 4.0",
        detail = "NVIDIA NeMo fast multilingual and English speech recognition models.",
        icon = Icons.Default.Mic,
        url = "https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3",
    ),
    OpenSourceLibrary(
        name = "Silero VAD",
        license = "MIT",
        detail = "Lightweight on-device voice activity detection for speech segmentation.",
        icon = Icons.Default.RecordVoiceOver,
        url = "https://github.com/snakers4/silero-vad",
    ),
    OpenSourceLibrary(
        name = "Pyannote",
        license = "MIT",
        detail = "Speaker diarization embeddings and segmentation models for meeting transcripts.",
        icon = Icons.Default.Groups,
        url = "https://github.com/pyannote/pyannote-audio",
    ),
    OpenSourceLibrary(
        name = "OkHttp",
        license = "Apache 2.0",
        detail = "HTTP client powering optional meeting summary requests.",
        icon = Icons.Default.CloudQueue,
        url = "https://github.com/square/okhttp",
    ),
    OpenSourceLibrary(
        name = "Commons Compress",
        license = "Apache 2.0",
        detail = "Archive extraction for tar.bz2 speech model packages.",
        icon = Icons.Default.FolderZip,
        url = "https://commons.apache.org/proper/commons-compress/",
    ),
)

@Composable
private fun AboutSettings(store: SharedStore) {
    val colors = MuesliTheme.colors
    val context = LocalContext.current
    var profileName by remember { mutableStateOf(store.userProfileName) }
    val versionText = remember(context) {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        "${info.versionName} (${info.longVersionCode})"
    }

    Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s16)) {
        SettingsCard {
            Text("Profile", style = MuesliTypography.headline, color = colors.textPrimary)
            OutlinedTextField(
                value = profileName,
                onValueChange = {
                    profileName = it
                    store.userProfileName = it
                },
                label = { Text("Your name") },
                singleLine = true,
                colors = settingsTextFieldColors(),
                shape = RoundedCornerShape(MuesliCorners.small),
                modifier = Modifier.fillMaxWidth(),
            )
        }

        SettingsCard {
            AboutValueRow(icon = Icons.Default.Info, title = "Version", value = versionText)
            HorizontalDivider(thickness = 0.5.dp, color = colors.surfaceBorder)
            AboutValueRow(icon = Icons.Default.Memory, title = "Runtime", value = "sherpa-onnx 1.13.4")
            HorizontalDivider(thickness = 0.5.dp, color = colors.surfaceBorder)
            AboutValueRow(
                icon = Icons.Default.GraphicEq,
                title = "Model",
                value = SpeechModels.selected(context).displayName,
            )
            HorizontalDivider(thickness = 0.5.dp, color = colors.surfaceBorder)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                modifier = Modifier
                    .fillMaxWidth()
                    .muesliPressable(scale = 0.985f)
                    .clip(RoundedCornerShape(MuesliCorners.small))
                    .clickable { openExternalUrl(context, "https://github.com/Muesli-HQ/muesli-android") }
                    .padding(vertical = MuesliSpacing.s4),
            ) {
                Icon(Icons.Default.Code, contentDescription = null, tint = colors.accent, modifier = Modifier.size(18.dp))
                Text(
                    "Source code",
                    style = MuesliTypography.headline,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f),
                )
                Text("GitHub", style = MuesliTypography.callout, color = colors.accent)
                Icon(
                    Icons.AutoMirrored.Filled.OpenInNew,
                    contentDescription = "Open GitHub",
                    tint = colors.accent,
                    modifier = Modifier.size(16.dp),
                )
            }
        }

        SettingsSectionLabel("Open Source Libraries")

        MuesliSurfaceCard {
            Column(modifier = Modifier.padding(horizontal = MuesliSpacing.s16)) {
                OpenSourceLibraries.forEachIndexed { index, library ->
                    Row(
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                        modifier = Modifier
                            .fillMaxWidth()
                            .muesliPressable(scale = 0.985f)
                            .clickable { openExternalUrl(context, library.url) }
                            .padding(vertical = MuesliSpacing.s12),
                    ) {
                        Icon(
                            library.icon,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier
                                .padding(top = 2.dp)
                                .size(18.dp),
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                            ) {
                                Text(library.name, style = MuesliTypography.headline, color = colors.textPrimary)
                                Text(library.license, style = MuesliTypography.captionMedium, color = colors.textTertiary)
                            }
                            Text(library.detail, style = MuesliTypography.caption, color = colors.textSecondary)
                        }
                        Icon(
                            Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = "Open ${library.name}",
                            tint = colors.textTertiary,
                            modifier = Modifier
                                .padding(top = 2.dp)
                                .size(14.dp),
                        )
                    }
                    if (index < OpenSourceLibraries.lastIndex) {
                        HorizontalDivider(thickness = 0.5.dp, color = colors.surfaceBorder)
                    }
                }
            }
        }
    }
}

@Composable
private fun AboutValueRow(
    icon: ImageVector,
    title: String,
    value: String,
) {
    val colors = MuesliTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(icon, contentDescription = null, tint = colors.accent, modifier = Modifier.size(18.dp))
        Text(title, style = MuesliTypography.headline, color = colors.textPrimary, modifier = Modifier.weight(1f))
        Text(
            value,
            style = MuesliTypography.callout,
            color = colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

// ─────────────────────── shared model card ───────────────────────

/**
 * Mac-style model management card inspired by iOS ModelCard.swift:
 * logo tile, name + description, Active/Downloaded badge, size & capability chips,
 * outlined/tinted Download / Set Active buttons, and trash button with delete confirmation.
 */
@Composable
internal fun SpeechModelCard(
    model: SpeechModel,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    val colors = MuesliTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val modelManager = remember(model.id) { ModelManager(context.applicationContext, model) }

    var isDownloaded by remember(model.id) { mutableStateOf(modelManager.isDownloaded()) }
    var isDownloading by remember(model.id) { mutableStateOf(false) }
    var progress by remember(model.id) { mutableStateOf<ModelManager.DownloadProgress?>(null) }
    var statusMessage by remember(model.id) { mutableStateOf<String?>(null) }
    var downloadJob by remember(model.id) { mutableStateOf<Job?>(null) }
    var showDeleteConfirm by remember(model.id) { mutableStateOf(false) }

    val badgeLabel: String? = when {
        selected && isDownloaded -> "Active"
        isDownloaded -> "Downloaded"
        else -> null
    }

    MuesliSurfaceCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(MuesliSpacing.s16),
            verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
        ) {
            // Header row: icon + title/description + status badge
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(MuesliCorners.small))
                        .background(
                            when {
                                selected && isDownloaded -> colors.success.copy(alpha = 0.14f)
                                isDownloaded -> colors.accentSubtle
                                else -> colors.surfacePrimary
                            },
                        )
                        .border(0.5.dp, colors.surfaceBorder, RoundedCornerShape(MuesliCorners.small)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = when {
                            selected && isDownloaded -> Icons.Default.CheckCircle
                            isDownloaded -> Icons.Default.GraphicEq
                            else -> Icons.Default.CloudDownload
                        },
                        contentDescription = null,
                        tint = when {
                            selected && isDownloaded -> colors.success
                            isDownloaded -> colors.accent
                            else -> colors.textSecondary
                        },
                        modifier = Modifier.size(20.dp),
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s4),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            model.displayName,
                            style = MuesliTypography.headline,
                            color = colors.textPrimary,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (badgeLabel != null) {
                            val isActiveBadge = selected && isDownloaded
                            Text(
                                badgeLabel,
                                style = MuesliTypography.captionMedium,
                                color = if (isActiveBadge) colors.success else colors.textTertiary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(
                                        if (isActiveBadge) colors.success.copy(alpha = 0.15f) else colors.surfacePrimary,
                                    )
                                    .padding(horizontal = MuesliSpacing.s8, vertical = 2.dp),
                            )
                        }
                    }
                    Text(
                        model.detail,
                        style = MuesliTypography.caption,
                        color = colors.textSecondary,
                    )
                }
            }

            // Size + capability chips
            Row(
                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                modifier = Modifier.fillMaxWidth(),
            ) {
                ModelInfoChip(modelManager.formatBytes(model.totalSizeBytes))
                ModelInfoChip(model.capabilityLabel)
                ModelInfoChip(if (model.kind == SpeechModelKind.NEMO_TRANSDUCER) "TDT" else "CTC")
            }

            // Status / download progress
            val partialBytes = remember(isDownloaded, isDownloading, progress) {
                if (isDownloaded) 0L else modelManager.downloadedBytes()
            }
            if (isDownloading && progress != null) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    LinearProgressIndicator(
                        progress = { progress!!.fraction.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(CircleShape),
                        color = colors.accent,
                        trackColor = colors.surfacePrimary,
                    )
                    Text(
                        text = if (progress!!.extracting) {
                            "Extracting ${progress!!.currentFile}…"
                        } else {
                            "${(progress!!.fraction * 100).toInt()}% · ${modelManager.formatBytes(progress!!.totalBytesDone)} of ${modelManager.formatBytes(progress!!.totalBytes)}"
                        },
                        style = MuesliTypography.caption,
                        color = colors.textSecondary,
                    )
                }
            } else if (!isDownloaded && partialBytes > 0) {
                Text(
                    "Partially downloaded · ${modelManager.formatBytes(partialBytes)} / ${modelManager.formatBytes(model.totalSizeBytes)}",
                    style = MuesliTypography.caption,
                    color = colors.textTertiary,
                )
            }

            Text(
                "License: CC BY 4.0 · NVIDIA NeMo",
                style = MuesliTypography.caption,
                color = colors.textTertiary,
            )

            statusMessage?.let {
                Text(it, style = MuesliTypography.caption, color = colors.destructive)
            }

            // Controls row (ModelCardButton + ModelCardDeleteButton style)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
            ) {
                when {
                    isDownloading -> {
                        ModelOutlinedButton(
                            label = "Cancel",
                            tint = colors.textSecondary,
                            onClick = {
                                downloadJob?.cancel()
                                downloadJob = null
                                isDownloading = false
                                progress = null
                            },
                        )
                    }
                    !isDownloaded -> {
                        ModelOutlinedButton(
                            label = if (partialBytes > 0) "Resume Download" else "Download",
                            icon = Icons.Default.CloudDownload,
                            tint = colors.accent,
                            onClick = {
                                statusMessage = null
                                isDownloading = true
                                downloadJob = scope.launch {
                                    try {
                                        modelManager.download { p -> progress = p }
                                        isDownloaded = true
                                        statusMessage = null
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (t: Throwable) {
                                        statusMessage = "Download failed: ${t.message}"
                                    } finally {
                                        isDownloading = false
                                    }
                                }
                            },
                        )
                    }
                    else -> {
                        if (!selected) {
                            ModelOutlinedButton(
                                label = "Set Active",
                                tint = colors.accent,
                                onClick = onSelect,
                            )
                        }
                        Spacer(modifier = Modifier.weight(1f))
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(44.dp)
                                .muesliPressable(scale = 0.92f)
                                .clip(RoundedCornerShape(MuesliCorners.small))
                                .clickable { showDeleteConfirm = true },
                        ) {
                            Icon(
                                Icons.Outlined.Delete,
                                contentDescription = "Remove ${model.displayName}",
                                tint = colors.destructive,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            containerColor = colors.backgroundRaised,
            title = {
                Text(
                    "Remove ${model.shortName}?",
                    style = MuesliTypography.title3,
                    color = colors.textPrimary,
                )
            },
            text = {
                val base = "This permanently removes ${model.displayName} from this device and frees ${modelManager.formatBytes(modelManager.downloadedBytes())}."
                val detail = if (selected) {
                    "$base It remains selected but unavailable until you download it again."
                } else {
                    base
                }
                Text(detail, style = MuesliTypography.callout, color = colors.textSecondary)
            },
            confirmButton = {
                Button(
                    onClick = {
                        modelManager.deleteModel()
                        isDownloaded = false
                        showDeleteConfirm = false
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.destructive,
                        contentColor = Color.White,
                    ),
                    shape = RoundedCornerShape(MuesliCorners.small),
                ) {
                    Text("Remove Download", style = MuesliTypography.captionMedium)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text("Cancel", style = MuesliTypography.captionMedium, color = colors.textSecondary)
                }
            },
        )
    }
}

@Composable
private fun ModelInfoChip(text: String) {
    val colors = MuesliTheme.colors
    Text(
        text = text,
        style = MuesliTypography.caption,
        color = colors.textSecondary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(colors.surfacePrimary)
            .border(0.5.dp, colors.surfaceBorder, RoundedCornerShape(6.dp))
            .padding(horizontal = MuesliSpacing.s8, vertical = 3.dp),
    )
}

@Composable
private fun ModelOutlinedButton(
    label: String,
    tint: Color,
    onClick: () -> Unit,
    icon: ImageVector? = null,
) {
    val shape = RoundedCornerShape(MuesliCorners.small)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .heightIn(min = 38.dp)
            .muesliPressable(scale = 0.96f)
            .clip(shape)
            .background(tint.copy(alpha = 0.14f), shape)
            .border(0.5.dp, tint.copy(alpha = 0.32f), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = MuesliSpacing.s12, vertical = 8.dp),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
        }
        Text(label, style = MuesliTypography.captionMedium, color = tint)
    }
}

private fun openExternalUrl(context: Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
}

private fun isReduceMotionEnabled(context: Context): Boolean =
    runCatching {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        ) == 0f
    }.getOrDefault(false)
