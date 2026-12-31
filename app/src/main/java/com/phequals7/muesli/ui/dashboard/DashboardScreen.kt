package com.phequals7.muesli.ui.dashboard

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.core.content.ContextCompat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import com.phequals7.muesli.R
import com.phequals7.muesli.data.SharedStore
import com.phequals7.muesli.theme.LocalMuesliBottomBarClearance
import com.phequals7.muesli.theme.MuesliCorners
import com.phequals7.muesli.theme.MuesliNavigation
import com.phequals7.muesli.theme.MuesliSpacing
import com.phequals7.muesli.theme.MuesliTheme
import com.phequals7.muesli.theme.MuesliTypography
import com.phequals7.muesli.ui.components.MuesliGlassIconButton
import com.phequals7.muesli.ui.components.MuesliHaptics
import com.phequals7.muesli.ui.components.muesliPressable
import com.phequals7.muesli.audio.AudioImportDestination
import com.phequals7.muesli.data.entity.RecordingSession
import com.phequals7.muesli.ui.`import`.AudioImportSheet
import com.phequals7.muesli.ui.dashboard.meetings.MeetingsTab
import com.phequals7.muesli.ui.dashboard.settings.SettingsTab
import com.phequals7.muesli.ui.dashboard.voicenotes.InsightsScreen
import com.phequals7.muesli.ui.dashboard.voicenotes.VoiceNotesTab
import com.phequals7.muesli.ui.notepad.LongVoiceNoteScreen
import com.phequals7.muesli.ui.notepad.NotepadScreen
import com.phequals7.muesli.ui.search.GlobalSearchScreen
import com.phequals7.muesli.voicenotes.VoiceNoteAudioManager
import kotlinx.coroutines.launch
import java.util.UUID

enum class DashboardTab(
    val label: String,
    val icon: ImageVector,
    val subtitle: String,
) {
    DICTATIONS("Voice Notes", Icons.Default.GraphicEq, "Quick voice notes"),
    MEETINGS("Meetings", Icons.Default.Groups, "Record and summarize"),
    SETTINGS("Settings", Icons.Default.Settings, "Preferences"),
    ;

    companion object {
        const val MAX_PINNED_SECTIONS = 3
        val defaultPinned: List<DashboardTab> = listOf(DICTATIONS, MEETINGS, SETTINGS)

        fun fromStorage(raw: String?): List<DashboardTab> {
            if (raw.isNullOrBlank()) return defaultPinned
            val parsed =
                raw.split(",")
                    .mapNotNull { name -> entries.firstOrNull { it.name == name.trim() } }
                    .distinct()
                    .take(MAX_PINNED_SECTIONS)
            return parsed.ifEmpty { defaultPinned }
        }

        fun toStorage(tabs: List<DashboardTab>): String =
            tabs.take(MAX_PINNED_SECTIONS).joinToString(",") { it.name }
    }
}

private const val NAV_PREFS_NAME = "muesli_nav_prefs"
private const val KEY_PINNED_SECTIONS = "pinned_sections"
private val WIDE_BREAKPOINT = 700.dp

/**
 * Adaptive app shell mirroring muesli-ios `RootView.swift` (without sync):
 * - Wide (`>= 700.dp`): persistent left sidebar + content pane with search button.
 * - Compact (`< 700.dp`): persistent compact top header, slide-out drawer with pinnable
 *   sections (up to 3 persisted in SharedPreferences), `HorizontalPager`, and a floating
 *   translucent bottom tab bar overlaid so content scrolls underneath.
 *
 * Scrollable tab contents on compact layouts should apply
 * [LocalMuesliBottomBarClearance] (72.dp) as bottom content padding.
 */
@Composable
fun DashboardScreen(
    modifier: Modifier = Modifier,
    onSearchClick: (() -> Unit)? = null,
    pendingShortcutAction: String? = null,
    onShortcutActionConsumed: () -> Unit = {},
) {
    val context = LocalContext.current
    val view = LocalView.current
    val store = remember { SharedStore(context) }
    val colors = MuesliTheme.colors
    val navPrefs = remember(context) {
        context.applicationContext.getSharedPreferences(NAV_PREFS_NAME, Context.MODE_PRIVATE)
    }

    var pinnedTabs by remember {
        mutableStateOf(DashboardTab.fromStorage(navPrefs.getString(KEY_PINNED_SECTIONS, null)))
    }
    var activeTab by remember { mutableStateOf(pinnedTabs.first()) }
    var isDrawerOpen by remember { mutableStateOf(false) }
    var showGlobalSearch by remember { mutableStateOf(false) }
    var showAudioImportSheet by remember { mutableStateOf(false) }
    var pendingMeetingId by remember { mutableStateOf<String?>(null) }
    var pendingDictationId by remember { mutableStateOf<String?>(null) }
    var showInsights by remember { mutableStateOf(false) }
    var activeNotepadSessionId by remember { mutableStateOf<String?>(null) }
    var activeLongVoiceNoteSessionId by remember { mutableStateOf<String?>(null) }
    var dismissedLongNoteForSessionId by remember { mutableStateOf<String?>(null) }

    val scope = rememberCoroutineScope()
    val captureState by VoiceNoteAudioManager.captureState.collectAsState()

    // Auto-promote active Quick Note recordings into LongVoiceNoteScreen once past threshold.
    LaunchedEffect(captureState, activeNotepadSessionId) {
        val recording = captureState as? VoiceNoteAudioManager.CaptureState.Recording
        if (recording == null) {
            dismissedLongNoteForSessionId = null
            return@LaunchedEffect
        }
        if (activeNotepadSessionId == null &&
            activeLongVoiceNoteSessionId == null &&
            dismissedLongNoteForSessionId != recording.sessionId &&
            store.longVoiceNoteModeEnabled &&
            recording.elapsedSeconds >= store.longVoiceNoteThresholdSeconds
        ) {
            activeLongVoiceNoteSessionId = recording.sessionId
        }
    }

    fun startNewNotepad() {
        val sessionId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        scope.launch {
            store.insertRecordingSession(
                RecordingSession(
                    id = sessionId,
                    kind = "quickDictation",
                    title = "Notepad",
                    createdAt = now,
                    startedAt = now,
                    phase = "completed",
                    isLongForm = true,
                    startedAsNotepad = true,
                    updatedAt = now,
                ),
            )
            activeNotepadSessionId = sessionId
        }
    }

    val handleSearch: () -> Unit = {
        if (onSearchClick != null) {
            onSearchClick()
        } else {
            showGlobalSearch = true
        }
    }

    fun selectTab(tab: DashboardTab) {
        if (tab != activeTab) {
            activeTab = tab
            MuesliHaptics.tabSelect(view)
        }
    }

    LaunchedEffect(pendingShortcutAction) {
        when (pendingShortcutAction) {
            "com.phequals7.muesli.action.QUICK_NOTE" -> {
                selectTab(DashboardTab.DICTATIONS)
                val hasMicPermission = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.RECORD_AUDIO,
                ) == PackageManager.PERMISSION_GRANTED
                if (hasMicPermission && captureState is VoiceNoteAudioManager.CaptureState.Idle) {
                    VoiceNoteAudioManager.startRecording(
                        context = context,
                        store = store,
                        onError = { err -> Toast.makeText(context, err, Toast.LENGTH_SHORT).show() },
                    )
                }
                onShortcutActionConsumed()
            }
            "com.phequals7.muesli.action.START_MEETING" -> {
                selectTab(DashboardTab.MEETINGS)
                onShortcutActionConsumed()
            }
        }
    }

    fun togglePin(tab: DashboardTab) {
        val current = pinnedTabs.toMutableList()
        if (current.contains(tab)) {
            if (current.size <= 1) return
            current.remove(tab)
        } else {
            if (current.size >= DashboardTab.MAX_PINNED_SECTIONS) {
                current.removeAt(0)
            }
            current.add(tab)
        }
        pinnedTabs = current
        navPrefs.edit().putString(KEY_PINNED_SECTIONS, DashboardTab.toStorage(current)).apply()
        if (!current.contains(activeTab)) {
            activeTab = current.first()
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(colors.backgroundBase),
    ) {
        val containerWidth = maxWidth
        if (containerWidth >= WIDE_BREAKPOINT) {
            Row(modifier = Modifier.fillMaxSize()) {
                MuesliSidebar(
                    activeTab = activeTab,
                    pinnedTabs = pinnedTabs,
                    onSelectTab = ::selectTab,
                    onTogglePin = ::togglePin,
                    modifier = Modifier
                        .width(238.dp)
                        .fillMaxHeight(),
                )

                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(colors.surfaceBorder),
                )

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = MuesliSpacing.s20, vertical = MuesliSpacing.s8),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        SearchIconButton(onClick = handleSearch)
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    ) {
                        CompositionLocalProvider(LocalMuesliBottomBarClearance provides 0.dp) {
                            DashboardSectionContent(
                                tab = activeTab,
                                store = store,
                                onNavigateToSettings = { selectTab(DashboardTab.SETTINGS) },
                                onImportAudioClick = { showAudioImportSheet = true },
                                onOpenInsights = { showInsights = true },
                                onStartNotepad = ::startNewNotepad,
                                pendingMeetingId = pendingMeetingId,
                                onConsumePendingMeetingId = { pendingMeetingId = null },
                                pendingDictationId = pendingDictationId,
                                onConsumePendingDictationId = { pendingDictationId = null },
                            )
                        }
                    }
                }
            }
        } else {
            val pageTabs = remember(pinnedTabs, activeTab) {
                if (pinnedTabs.contains(activeTab)) pinnedTabs else pinnedTabs + activeTab
            }
            val pagerState = rememberPagerState(
                initialPage = pageTabs.indexOf(activeTab).coerceAtLeast(0),
                pageCount = { pageTabs.size },
            )

            // Sync external tab changes (e.g., Settings link, tab bar tap, pin change) into pager.
            LaunchedEffect(activeTab, pageTabs) {
                val targetIndex = pageTabs.indexOf(activeTab)
                if (targetIndex >= 0 && targetIndex != pagerState.currentPage) {
                    pagerState.animateScrollToPage(targetIndex)
                }
            }

            // Sync user swipes back into activeTab with subtle haptic feedback.
            LaunchedEffect(pagerState.settledPage, pageTabs) {
                val settled = pageTabs.getOrNull(pagerState.settledPage)
                if (settled != null && settled != activeTab) {
                    activeTab = settled
                    MuesliHaptics.tabSelect(view)
                }
            }

            Box(modifier = Modifier.fillMaxSize()) {
                Column(modifier = Modifier.fillMaxSize()) {
                    CompactHeader(
                        onOpenDrawer = { isDrawerOpen = true },
                        onSearchClick = handleSearch,
                    )

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    ) {
                        CompositionLocalProvider(
                            LocalMuesliBottomBarClearance provides MuesliNavigation.floatingBarClearance,
                        ) {
                            HorizontalPager(
                                state = pagerState,
                                modifier = Modifier.fillMaxSize(),
                            ) { pageIndex ->
                                val pageTab = pageTabs.getOrNull(pageIndex) ?: return@HorizontalPager
                                DashboardSectionContent(
                                    tab = pageTab,
                                    store = store,
                                    onNavigateToSettings = { selectTab(DashboardTab.SETTINGS) },
                                    onImportAudioClick = { showAudioImportSheet = true },
                                    onOpenInsights = { showInsights = true },
                                    onStartNotepad = ::startNewNotepad,
                                    pendingMeetingId = pendingMeetingId,
                                    onConsumePendingMeetingId = { pendingMeetingId = null },
                                    pendingDictationId = pendingDictationId,
                                    onConsumePendingDictationId = { pendingDictationId = null },
                                )
                            }
                        }

                        // Floating translucent bottom tab bar over the pager so lists scroll underneath.
                        MuesliFloatingTabBar(
                            pinnedTabs = pinnedTabs,
                            activeTab = activeTab,
                            onTabSelected = ::selectTab,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .padding(
                                    start = MuesliNavigation.horizontalInset,
                                    end = MuesliNavigation.horizontalInset,
                                    top = MuesliSpacing.s4,
                                    bottom = MuesliSpacing.s8,
                                ),
                        )
                    }
                }

                CompactDrawerOverlay(
                    isOpen = isDrawerOpen,
                    maxDrawerWidth = min(312.dp, containerWidth * 0.85f),
                    activeTab = activeTab,
                    pinnedTabs = pinnedTabs,
                    onSelectTab = { tab ->
                        selectTab(tab)
                        isDrawerOpen = false
                    },
                    onTogglePin = ::togglePin,
                    onClose = { isDrawerOpen = false },
                )
            }
        }

        if (showGlobalSearch) {
            GlobalSearchScreen(
                store = store,
                onOpenMatch = { match ->
                    showGlobalSearch = false
                    if (match.kind == "Meeting") {
                        pendingMeetingId = match.sessionId
                        selectTab(DashboardTab.MEETINGS)
                    } else {
                        pendingDictationId = match.resultId
                        selectTab(DashboardTab.DICTATIONS)
                    }
                },
                onDismiss = { showGlobalSearch = false },
            )
        }

        BackHandler(enabled = isDrawerOpen) { isDrawerOpen = false }
        BackHandler(enabled = showGlobalSearch) { showGlobalSearch = false }

        if (showAudioImportSheet) {
            AudioImportSheet(
                store = store,
                initialDestination = AudioImportDestination.MEETING,
                onImported = { imported ->
                    showAudioImportSheet = false
                    if (imported.destination == AudioImportDestination.MEETING) {
                        pendingMeetingId = imported.sessionId
                        selectTab(DashboardTab.MEETINGS)
                    } else {
                        pendingDictationId = imported.dictationResultId
                        selectTab(DashboardTab.DICTATIONS)
                    }
                },
                onDismiss = { showAudioImportSheet = false },
            )
        }

        if (showInsights) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.backgroundBase),
            ) {
                InsightsScreen(
                    store = store,
                    onDismiss = { showInsights = false },
                )
            }
        }

        val notepadId = activeNotepadSessionId
        if (notepadId != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.backgroundBase),
            ) {
                NotepadScreen(
                    store = store,
                    sessionId = notepadId,
                    onClose = { activeNotepadSessionId = null },
                    onDiscarded = { activeNotepadSessionId = null },
                )
            }
        }

        val longNoteId = activeLongVoiceNoteSessionId
        if (longNoteId != null) {
            val activeRec = (captureState as? VoiceNoteAudioManager.CaptureState.Recording)
                ?.takeIf { it.sessionId == longNoteId }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.backgroundBase),
            ) {
                LongVoiceNoteScreen(
                    store = store,
                    sessionId = longNoteId,
                    activeElapsedSeconds = activeRec?.elapsedSeconds ?: 0,
                    activeLevel = activeRec?.inputLevel ?: 0f,
                    isActivelyRecording = activeRec != null,
                    onStopRecording = {
                        VoiceNoteAudioManager.stopRecording(
                            context = context,
                            store = store,
                            onCompleted = { result ->
                                if (result == null) {
                                    Toast.makeText(context, "No speech detected", Toast.LENGTH_SHORT).show()
                                }
                            },
                            onError = { err -> Toast.makeText(context, err, Toast.LENGTH_SHORT).show() },
                        )
                    },
                    onDiscardRecording = {
                        VoiceNoteAudioManager.discardRecording()
                        activeLongVoiceNoteSessionId = null
                    },
                    onDismiss = {
                        if (activeRec != null) {
                            dismissedLongNoteForSessionId = longNoteId
                        }
                        activeLongVoiceNoteSessionId = null
                    },
                )
            }
        }
    }
}

@Composable
private fun DashboardSectionContent(
    tab: DashboardTab,
    store: SharedStore,
    onNavigateToSettings: () -> Unit,
    onImportAudioClick: () -> Unit,
    onOpenInsights: () -> Unit,
    onStartNotepad: () -> Unit,
    pendingMeetingId: String?,
    onConsumePendingMeetingId: () -> Unit,
    pendingDictationId: String?,
    onConsumePendingDictationId: () -> Unit,
) {
    when (tab) {
        DashboardTab.DICTATIONS -> VoiceNotesTab(
            store = store,
            onNavigateToSettings = onNavigateToSettings,
            onOpenInsights = onOpenInsights,
            onStartNotepad = onStartNotepad,
            initialDictationId = pendingDictationId,
            onInitialDictationConsumed = onConsumePendingDictationId,
        )
        DashboardTab.MEETINGS -> MeetingsTab(
            store = store,
            onNavigateToSettings = onNavigateToSettings,
            onImportAudioClick = onImportAudioClick,
            initialMeetingId = pendingMeetingId,
            onInitialMeetingConsumed = onConsumePendingMeetingId,
        )
        DashboardTab.SETTINGS -> SettingsTab(store)
    }
}

@Composable
private fun CompactHeader(
    onOpenDrawer: () -> Unit,
    onSearchClick: () -> Unit,
) {
    val colors = MuesliTheme.colors

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.backgroundBase)
            .padding(start = MuesliSpacing.s20, end = MuesliSpacing.s20, top = MuesliSpacing.s16, bottom = MuesliSpacing.s8),
    ) {
        Row(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 52.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
        ) {
            Image(
                painter = painterResource(id = R.drawable.ic_muesli_logo),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(MuesliCorners.small)),
            )
            Text(
                text = "muesli",
                style = MuesliTypography.title2,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        MuesliGlassIconButton(
            onClick = onOpenDrawer,
            tint = colors.accent,
            contentDescription = "Open sidebar",
            modifier = Modifier.align(Alignment.CenterStart),
        ) {
            Icon(
                imageVector = Icons.Rounded.Menu,
                contentDescription = null,
                tint = colors.textPrimary,
                modifier = Modifier.size(20.dp),
            )
        }

        SearchIconButton(
            onClick = onSearchClick,
            modifier = Modifier.align(Alignment.CenterEnd),
        )
    }
}

@Composable
private fun SearchIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MuesliTheme.colors
    MuesliGlassIconButton(
        onClick = onClick,
        tint = colors.accent,
        contentDescription = "Search history",
        modifier = modifier,
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = null,
            tint = colors.textPrimary,
            modifier = Modifier.size(20.dp),
        )
    }
}

/**
 * Floating translucent bottom tab bar with animated sliding selection indicator.
 * Matches iOS `MuesliTabSwitcher` (18dp container, 12dp selection, 13sp Nunito Sans labels,
 * `textPrimary` on `accent.copy(alpha = 0.16f)`).
 */
@Composable
private fun MuesliFloatingTabBar(
    pinnedTabs: List<DashboardTab>,
    activeTab: DashboardTab,
    onTabSelected: (DashboardTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MuesliTheme.colors
    val containerShape = RoundedCornerShape(MuesliNavigation.containerCornerRadius)
    val selectionShape = RoundedCornerShape(MuesliNavigation.selectionCornerRadius)
    val selectedIndex = pinnedTabs.indexOf(activeTab)

    BoxWithConstraints(
        modifier = modifier
            .shadow(
                elevation = 10.dp,
                shape = containerShape,
                ambientColor = Color.Black.copy(alpha = 0.35f),
                spotColor = Color.Black.copy(alpha = 0.35f),
            )
            .clip(containerShape)
            .background(colors.backgroundRaised.copy(alpha = 0.97f), containerShape)
            .border(0.75.dp, colors.surfaceBorder, containerShape)
            .padding(MuesliNavigation.containerPadding),
    ) {
        val count = pinnedTabs.size.coerceAtLeast(1)
        val totalSpacing = MuesliNavigation.itemSpacing * (count - 1)
        val itemWidth = ((maxWidth - totalSpacing) / count).coerceAtLeast(0.dp)

        if (selectedIndex >= 0) {
            val indicatorOffset by animateDpAsState(
                targetValue = (itemWidth + MuesliNavigation.itemSpacing) * selectedIndex,
                animationSpec = spring(
                    dampingRatio = 0.78f,
                    stiffness = Spring.StiffnessMedium,
                ),
                label = "nav-selection-offset",
            )

            Box(
                modifier = Modifier
                    .offset(x = indicatorOffset)
                    .width(itemWidth)
                    .height(MuesliNavigation.itemHeight)
                    .clip(selectionShape)
                    .background(colors.accent.copy(alpha = 0.16f), selectionShape),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(MuesliNavigation.itemSpacing),
        ) {
            pinnedTabs.forEach { tab ->
                val isSelected = tab == activeTab
                val interactionSource = remember { MutableInteractionSource() }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .height(MuesliNavigation.itemHeight)
                        .muesliPressable(scale = 0.96f, interactionSource = interactionSource)
                        .clip(selectionShape)
                        .semantics {
                            selected = isSelected
                            contentDescription = tab.label
                        }
                        .clickable(
                            interactionSource = interactionSource,
                            indication = null,
                            role = Role.Tab,
                            onClick = { onTabSelected(tab) },
                        ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = tab.icon,
                        contentDescription = null,
                        tint = if (isSelected) colors.textPrimary else colors.textSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.height(1.dp))
                    Text(
                        text = tab.label,
                        style = MuesliTypography.captionMedium,
                        color = if (isSelected) colors.textPrimary else colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun MuesliSidebar(
    activeTab: DashboardTab,
    pinnedTabs: List<DashboardTab>,
    onSelectTab: (DashboardTab) -> Unit,
    onTogglePin: (DashboardTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MuesliTheme.colors

    Column(
        modifier = modifier
            .background(colors.backgroundDeep)
            .padding(top = MuesliSpacing.s32),
        verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s20),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = MuesliSpacing.s16),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
        ) {
            Image(
                painter = painterResource(id = R.drawable.ic_muesli_logo),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(MuesliCorners.small)),
            )
            Text(
                text = "muesli",
                style = MuesliTypography.title3,
                color = colors.textPrimary,
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = MuesliSpacing.s12),
            verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s4),
        ) {
            DashboardTab.entries.forEach { tab ->
                SidebarSectionRow(
                    tab = tab,
                    isSelected = activeTab == tab,
                    isPinned = pinnedTabs.contains(tab),
                    canUnpin = pinnedTabs.size > 1,
                    onSelect = { onSelectTab(tab) },
                    onTogglePin = { onTogglePin(tab) },
                )
            }
        }

        Spacer(modifier = Modifier.weight(1f))
    }
}

@Composable
private fun CompactDrawerOverlay(
    isOpen: Boolean,
    maxDrawerWidth: androidx.compose.ui.unit.Dp,
    activeTab: DashboardTab,
    pinnedTabs: List<DashboardTab>,
    onSelectTab: (DashboardTab) -> Unit,
    onTogglePin: (DashboardTab) -> Unit,
    onClose: () -> Unit,
) {
    val colors = MuesliTheme.colors

    Box(modifier = Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = isOpen,
            enter = fadeIn(animationSpec = tween(220)),
            exit = fadeOut(animationSpec = tween(200)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.backgroundBase.copy(alpha = 0.58f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onClose,
                    ),
            )
        }

        AnimatedVisibility(
            visible = isOpen,
            enter = slideInHorizontally(animationSpec = tween(240)) { -it },
            exit = slideOutHorizontally(animationSpec = tween(220)) { -it },
        ) {
            Row(modifier = Modifier.fillMaxHeight()) {
                Column(
                    modifier = Modifier
                        .width(maxDrawerWidth)
                        .fillMaxHeight()
                        .background(colors.backgroundDeep)
                        .padding(top = MuesliSpacing.s32),
                    verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s20),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = MuesliSpacing.s16),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.ic_muesli_logo),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(MuesliCorners.small)),
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "muesli",
                                style = MuesliTypography.title3,
                                color = colors.textPrimary,
                            )
                            Text(
                                text = "Pin up to 3 sections",
                                style = MuesliTypography.caption,
                                color = colors.textSecondary,
                            )
                        }
                        MuesliGlassIconButton(
                            onClick = onClose,
                            contentDescription = "Close sidebar",
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = null,
                                tint = colors.textSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = MuesliSpacing.s12),
                        verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s4),
                    ) {
                        DashboardTab.entries.forEach { tab ->
                            SidebarSectionRow(
                                tab = tab,
                                isSelected = activeTab == tab,
                                isPinned = pinnedTabs.contains(tab),
                                canUnpin = pinnedTabs.size > 1,
                                onSelect = { onSelectTab(tab) },
                                onTogglePin = { onTogglePin(tab) },
                            )
                        }
                    }

                    Spacer(modifier = Modifier.weight(1f))
                }

                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(colors.surfaceBorder),
                )
            }
        }
    }
}

@Composable
private fun SidebarSectionRow(
    tab: DashboardTab,
    isSelected: Boolean,
    isPinned: Boolean,
    canUnpin: Boolean,
    onSelect: () -> Unit,
    onTogglePin: () -> Unit,
) {
    val colors = MuesliTheme.colors
    val rowShape = RoundedCornerShape(MuesliCorners.medium)
    val rowInteraction = remember { MutableInteractionSource() }
    val pinEnabled = !isPinned || canUnpin

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .height(52.dp)
                .muesliPressable(scale = 0.98f, interactionSource = rowInteraction)
                .clip(rowShape)
                .background(if (isSelected) colors.accent.copy(alpha = 0.12f) else Color.Transparent, rowShape)
                .clickable(
                    interactionSource = rowInteraction,
                    indication = null,
                    role = Role.Button,
                    onClick = onSelect,
                )
                .padding(horizontal = MuesliSpacing.s12),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
        ) {
            Icon(
                imageVector = tab.icon,
                contentDescription = null,
                tint = if (isSelected) colors.accent else colors.textSecondary,
                modifier = Modifier.size(18.dp),
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = tab.label,
                    style = MuesliTypography.headline,
                    color = if (isSelected) colors.accent else colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = tab.subtitle,
                    style = MuesliTypography.caption,
                    color = colors.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Box(
            modifier = Modifier
                .size(44.dp)
                .alpha(if (pinEnabled) 1f else 0.45f)
                .clip(CircleShape)
                .background(if (isPinned) colors.accent.copy(alpha = 0.15f) else Color.Transparent, CircleShape)
                .semantics {
                    contentDescription = if (isPinned) "Unpin ${tab.label}" else "Pin ${tab.label}"
                }
                .clickable(
                    enabled = pinEnabled,
                    role = Role.Button,
                    onClick = onTogglePin,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (isPinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                contentDescription = null,
                tint = if (isPinned) colors.accent else colors.textTertiary,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}
