package com.phequals7.muesli.ui.dashboard.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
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
import com.phequals7.muesli.cleanup.CleanupModelStore
import com.phequals7.muesli.data.SharedStore
import com.phequals7.muesli.data.entity.CustomWord
import com.phequals7.muesli.diagnostics.CopyDiagnosticsRow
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
import com.phequals7.muesli.ui.notepad.LongVoiceNoteSettingsRow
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

    BackHandler(enabled = section != null) { section = null }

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
    KEYBOARD("Keyboard", "Dictation from the Muesli keyboard in any app.", Icons.Default.Keyboard),
    VOICE_NOTES("Voice Notes", "Voice notes recorded in Muesli.", Icons.Default.Mic),
    MEETINGS("Meetings", "Recording, audio retention, templates, and AI summaries.", Icons.Default.Groups),
    VOCABULARY("Vocabulary", "Filler word removal, custom phrases, names, and acronyms.", Icons.Default.Book),
    MODELS("Models", "Transcription and cleanup models.", Icons.Default.Memory),
    APPEARANCE("Appearance", "Color theme, light and dark mode, and app accent.", Icons.Default.Palette),
    ABOUT("About", "Version, source code, privacy, and open-source acknowledgements.", Icons.Default.Info),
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
                    "Voice notes, meetings, local models, and privacy.",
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
    enabled: Boolean = true,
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
                tint = if (enabled) colors.accent else colors.textTertiary,
                modifier = Modifier.size(20.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                title,
                style = MuesliTypography.headline,
                color = if (enabled) colors.textPrimary else colors.textTertiary,
            )
            Text(subtitle, style = MuesliTypography.caption, color = colors.textSecondary)
        }
        Switch(
            checked = checked,
            enabled = enabled,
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
    var showLiveTranscript by remember { mutableStateOf(store.inKeyboardLiveTranscript) }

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
            ToggleRow(
                icon = Icons.Default.Subtitles,
                title = "Show live transcript",
                subtitle = "Display streaming partial words inside the keyboard strip while recording.",
                checked = showLiveTranscript,
                onCheckedChange = {
                    showLiveTranscript = it
                    store.inKeyboardLiveTranscript = it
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
    val cleanupStore = remember(context) { CleanupModelStore.getInstance(context) }
    val cleanupState by cleanupStore.state.collectAsState()
    val cleanupReady = cleanupState is CleanupModelStore.State.Ready
    var cleanUpVoiceNotes by remember { mutableStateOf(store.cleanUpVoiceNotes && cleanupReady) }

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
            HorizontalDivider(thickness = 0.5.dp, color = colors.surfaceBorder)
            ToggleRow(
                icon = Icons.Default.AutoFixHigh,
                title = "Clean up voice notes",
                subtitle = if (cleanupReady) {
                    "Polish dictated text locally with the Qwen cleanup model."
                } else {
                    "Download the cleanup model in Models first."
                },
                checked = cleanUpVoiceNotes,
                enabled = cleanupReady,
                onCheckedChange = {
                    cleanUpVoiceNotes = it
                    store.cleanUpVoiceNotes = it
                },
            )
            HorizontalDivider(thickness = 0.5.dp, color = colors.surfaceBorder)
            LongVoiceNoteSettingsRow(store = store)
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
        SummarySettingsSection(store = store)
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
    ModelsSettingsSection(
        store = store,
        cleanupContent = { CleanupModelCard() },
    )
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
            HorizontalDivider(thickness = 0.5.dp, color = colors.surfaceBorder)
            CopyDiagnosticsRow(store = store)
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
