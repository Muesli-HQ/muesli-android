package com.phequals7.muesli.ui.dashboard.settings

import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.phequals7.muesli.data.SharedStore
import com.phequals7.muesli.engine.SherpaRecognizerHolder
import com.phequals7.muesli.model.ModelDownloadService
import com.phequals7.muesli.model.ModelManager
import com.phequals7.muesli.model.SpeechModel
import com.phequals7.muesli.model.SpeechModelFamily
import com.phequals7.muesli.model.SpeechModels
import com.phequals7.muesli.theme.MuesliCorners
import com.phequals7.muesli.theme.MuesliSpacing
import com.phequals7.muesli.theme.MuesliTheme
import com.phequals7.muesli.theme.MuesliTypography
import com.phequals7.muesli.ui.components.MuesliSurfaceCard
import com.phequals7.muesli.ui.components.muesliPressable
import kotlinx.coroutines.delay

/**
 * Full Settings -> Models section mirroring iOS SettingsView.modelSettings,
 * ModelCard.swift, and ModelReadinessView.swift.
 *
 * Includes segmented Dictation | Cleanup tabs, family cards (Parakeet,
 * Whisper, Streaming) with variant dropdown pickers, collapsible language
 * lists, live background download progress (speed + ETA), cancel/resume, and
 * delete confirmation guarded against active recordings.
 */
@Composable
fun ModelsSettingsSection(
    store: SharedStore,
    cleanupContent: @Composable () -> Unit = {},
) {
    val colors = MuesliTheme.colors
    val context = LocalContext.current
    val downloadStates by ModelDownloadService.states.collectAsState()

    var selectedTab by remember { mutableStateOf(ModelsTab.DICTATION) }
    var selectedModelId by remember { mutableStateOf(SpeechModels.byId(store.selectedModelId).id) }
    var captureActive by remember { mutableStateOf(SherpaRecognizerHolder.isCaptureActive) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    // Keep recording guard and stall timer fresh while this section is visible.
    LaunchedEffect(Unit) {
        while (true) {
            captureActive = SherpaRecognizerHolder.isCaptureActive
            nowMs = System.currentTimeMillis()
            delay(1_000L)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s16)) {
        ModelsSegmentedTabs(
            selected = selectedTab,
            onSelect = { selectedTab = it },
        )

        if (selectedTab == ModelsTab.CLEANUP) {
            cleanupContent()
        } else {
            if (captureActive) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(MuesliCorners.small))
                        .background(colors.accentSubtle)
                        .border(0.5.dp, colors.accent.copy(alpha = 0.28f), RoundedCornerShape(MuesliCorners.small))
                        .padding(horizontal = MuesliSpacing.s12, vertical = MuesliSpacing.s8),
                ) {
                    Icon(
                        Icons.Default.RecordVoiceOver,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        "Recording in progress — model switching and removal are paused until you stop.",
                        style = MuesliTypography.caption,
                        color = colors.textSecondary,
                    )
                }
            }

            SpeechModels.families.forEach { family ->
                ModelFamilyCard(
                    family = family,
                    activeModelId = selectedModelId,
                    downloadStates = downloadStates,
                    captureActive = captureActive,
                    nowMs = nowMs,
                    onActivate = { model ->
                        if (SherpaRecognizerHolder.canSwitchOrDeleteModel()) {
                            selectedModelId = model.id
                            store.selectedModelId = model.id
                            SherpaRecognizerHolder.reset()
                        }
                    },
                    onDownload = { model ->
                        ModelDownloadService.start(context, model)
                    },
                    onCancelDownload = { model ->
                        ModelDownloadService.cancel(context, model.id)
                    },
                )
            }

            MuesliSurfaceCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(MuesliSpacing.s16),
                    verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                ) {
                    Text(
                        "About on-device models",
                        style = MuesliTypography.headline,
                        color = colors.textPrimary,
                    )
                    Text(
                        "All dictation models run fully on-device via sherpa-onnx — audio never leaves this phone. " +
                            "Streaming Zipformer emits live word-by-word captions as you speak. " +
                            "Downloads continue in the background if you leave this screen.",
                        style = MuesliTypography.caption,
                        color = colors.textSecondary,
                    )
                }
            }
        }
    }
}

private enum class ModelsTab(val label: String) {
    DICTATION("Dictation"),
    CLEANUP("Cleanup"),
}

@Composable
private fun ModelsSegmentedTabs(
    selected: ModelsTab,
    onSelect: (ModelsTab) -> Unit,
) {
    val colors = MuesliTheme.colors
    val outerShape = RoundedCornerShape(MuesliCorners.medium)
    val itemShape = RoundedCornerShape(MuesliCorners.small)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(outerShape)
            .background(colors.surfacePrimary, outerShape)
            .border(0.5.dp, colors.surfaceBorder, outerShape)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ModelsTab.entries.forEach { tab ->
            val isSelected = tab == selected
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 36.dp)
                    .clip(itemShape)
                    .background(if (isSelected) colors.backgroundRaised else Color.Transparent, itemShape)
                    .then(
                        if (isSelected) {
                            Modifier.border(0.5.dp, colors.surfaceBorder, itemShape)
                        } else {
                            Modifier
                        }
                    )
                    .clickable { onSelect(tab) }
                    .padding(horizontal = MuesliSpacing.s12, vertical = 6.dp),
            ) {
                Text(
                    tab.label,
                    style = MuesliTypography.captionMedium,
                    color = if (isSelected) colors.textPrimary else colors.textSecondary,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelFamilyCard(
    family: SpeechModelFamily,
    activeModelId: String,
    downloadStates: Map<String, ModelDownloadService.DownloadState>,
    captureActive: Boolean,
    nowMs: Long,
    onActivate: (SpeechModel) -> Unit,
    onDownload: (SpeechModel) -> Unit,
    onCancelDownload: (SpeechModel) -> Unit,
) {
    val colors = MuesliTheme.colors
    val context = LocalContext.current
    val variants = remember(family) { family.models }
    if (variants.isEmpty()) return

    val initialVariantId = remember(family, activeModelId) {
        variants.firstOrNull { it.id == activeModelId }?.id
            ?: variants.firstOrNull { ModelManager(context.applicationContext, it).isDownloaded() }?.id
            ?: variants.first().id
    }
    var selectedVariantId by remember(family) { mutableStateOf(initialVariantId) }
    val model = variants.firstOrNull { it.id == selectedVariantId } ?: variants.first()

    val modelManager = remember(model.id) { ModelManager(context.applicationContext, model) }
    var deleteRefreshTick by remember(model.id) { mutableIntStateOf(0) }
    var showDeleteConfirm by remember(model.id) { mutableStateOf(false) }
    var deleteBlockedMessage by remember(model.id) { mutableStateOf<String?>(null) }
    var dropdownExpanded by remember(family) { mutableStateOf(false) }
    var languagesExpanded by remember(model.id) { mutableStateOf(false) }

    val downloadState = downloadStates[model.id]
    val isDownloading = downloadState?.phase?.isActive == true
    val isDownloaded = remember(model.id, downloadState?.phase, deleteRefreshTick) {
        modelManager.isDownloaded()
    }
    val partialBytes = remember(model.id, isDownloaded, downloadState?.phase, downloadState?.progress?.totalBytesDone, deleteRefreshTick) {
        if (isDownloaded) 0L else modelManager.downloadedBytes()
    }
    val isActive = model.id == activeModelId && isDownloaded
    val badgeLabel: String? = when {
        isActive -> "Active"
        isDownloaded -> "Downloaded"
        else -> null
    }

    val reduceMotion = remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        }.getOrDefault(false)
    }

    MuesliSurfaceCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(MuesliSpacing.s16),
            verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
        ) {
            // Header row: logo + family title/size/detail + status badge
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
                                isActive -> colors.success.copy(alpha = 0.14f)
                                isDownloaded -> colors.accentSubtle
                                else -> colors.surfacePrimary
                            },
                        )
                        .border(0.5.dp, colors.surfaceBorder, RoundedCornerShape(MuesliCorners.small)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = when {
                            isActive -> Icons.Default.CheckCircle
                            family == SpeechModelFamily.STREAMING -> Icons.Default.Speed
                            family == SpeechModelFamily.WHISPER -> Icons.Default.GraphicEq
                            else -> Icons.Default.Memory
                        },
                        contentDescription = null,
                        tint = when {
                            isActive -> colors.success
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
                            family.title,
                            style = MuesliTypography.headline,
                            color = colors.textPrimary,
                        )
                        Text(
                            ModelManager.formatBytes(model.totalSizeBytes),
                            style = MuesliTypography.caption,
                            color = colors.textTertiary,
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        if (badgeLabel != null) {
                            Text(
                                badgeLabel,
                                style = MuesliTypography.captionMedium,
                                color = if (isActive) colors.success else colors.textTertiary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(
                                        if (isActive) colors.success.copy(alpha = 0.15f) else colors.surfacePrimary,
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

            // Variant dropdown picker
            if (variants.size > 1) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(MuesliCorners.small))
                            .background(colors.surfacePrimary)
                            .border(0.5.dp, colors.surfaceBorder, RoundedCornerShape(MuesliCorners.small))
                            .clickable { dropdownExpanded = true }
                            .padding(horizontal = MuesliSpacing.s12, vertical = 10.dp),
                    ) {
                        Text(
                            "Variant",
                            style = MuesliTypography.caption,
                            color = colors.textTertiary,
                        )
                        Text(
                            model.displayName,
                            style = MuesliTypography.captionMedium,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            Icons.Default.KeyboardArrowDown,
                            contentDescription = "Choose ${family.title} variant",
                            tint = colors.textSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }

                    DropdownMenu(
                        expanded = dropdownExpanded,
                        onDismissRequest = { dropdownExpanded = false },
                        containerColor = colors.backgroundRaised,
                    ) {
                        variants.forEach { variant ->
                            val variantDownloaded = ModelManager(context.applicationContext, variant).isDownloaded()
                            val variantActive = variant.id == activeModelId && variantDownloaded
                            DropdownMenuItem(
                                text = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                variant.displayName,
                                                style = MuesliTypography.callout,
                                                color = colors.textPrimary,
                                            )
                                            Text(
                                                buildString {
                                                    append(ModelManager.formatBytes(variant.totalSizeBytes))
                                                    append(" · ")
                                                    append(variant.capabilityLabel)
                                                    if (variantActive) append(" · Active")
                                                    else if (variantDownloaded) append(" · Downloaded")
                                                },
                                                style = MuesliTypography.caption,
                                                color = if (variantActive) colors.success else colors.textTertiary,
                                            )
                                        }
                                        if (variant.id == model.id) {
                                            Icon(
                                                Icons.Default.Check,
                                                contentDescription = null,
                                                tint = colors.accent,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    }
                                },
                                onClick = {
                                    selectedVariantId = variant.id
                                    dropdownExpanded = false
                                    deleteBlockedMessage = null
                                },
                            )
                        }
                    }
                }
            }

            // Capability / size / architecture / realtime chips
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
            ) {
                SectionInfoChip(ModelManager.formatBytes(model.totalSizeBytes))
                SectionInfoChip(model.capabilityLabel)
                SectionInfoChip(model.architectureLabel)
                if (model.supportsRealtimeStreaming) {
                    SectionInfoChip(
                        text = "Realtime",
                        tint = colors.accent,
                        containerColor = colors.accentSubtle,
                        borderColor = colors.accent.copy(alpha = 0.30f),
                    )
                }
            }

            // Collapsible languages list (matching iOS ModelCard.swift)
            if (model.languages.isNotEmpty()) {
                if (model.languages.size <= 5) {
                    Text(
                        "Languages: ${model.languages.joinToString(", ")}",
                        style = MuesliTypography.caption,
                        color = colors.textSecondary,
                    )
                } else {
                    val chevronRotation by animateFloatAsState(
                        targetValue = if (languagesExpanded) 90f else 0f,
                        animationSpec = tween(durationMillis = if (reduceMotion) 0 else 180),
                        label = "languages-chevron",
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s4)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .heightIn(min = 32.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { languagesExpanded = !languagesExpanded }
                                .padding(end = MuesliSpacing.s8),
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                tint = colors.textSecondary,
                                modifier = Modifier
                                    .size(16.dp)
                                    .rotate(chevronRotation),
                            )
                            Text(
                                "Languages (${model.languages.size})",
                                style = MuesliTypography.caption,
                                color = colors.textSecondary,
                            )
                        }
                        AnimatedVisibility(
                            visible = languagesExpanded,
                            enter = fadeIn(tween(if (reduceMotion) 0 else 150)),
                            exit = fadeOut(tween(if (reduceMotion) 0 else 120)),
                        ) {
                            Text(
                                model.languages.joinToString(", "),
                                style = MuesliTypography.caption,
                                color = colors.textSecondary,
                            )
                        }
                    }
                }
            }

            // Live download status panel (ModelReadinessView-style)
            val failurePhase = downloadState?.phase as? ModelDownloadService.DownloadPhase.Failed
            when {
                isDownloading -> {
                    DownloadReadinessPanel(
                        model = model,
                        state = downloadState,
                        nowMs = nowMs,
                    )
                }
                failurePhase != null && !isDownloaded -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(MuesliCorners.small))
                            .background(colors.destructive.copy(alpha = 0.10f))
                            .border(0.5.dp, colors.destructive.copy(alpha = 0.30f), RoundedCornerShape(MuesliCorners.small))
                            .padding(MuesliSpacing.s12),
                    ) {
                        Icon(
                            Icons.Default.ErrorOutline,
                            contentDescription = null,
                            tint = colors.destructive,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            failurePhase.message,
                            style = MuesliTypography.caption,
                            color = colors.textSecondary,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                !isDownloaded && partialBytes > 0L -> {
                    Text(
                        "Partially downloaded · ${ModelManager.formatBytes(partialBytes)} / ${ModelManager.formatBytes(model.totalSizeBytes)}",
                        style = MuesliTypography.caption,
                        color = colors.textTertiary,
                    )
                }
            }

            model.license?.let { license ->
                Text(
                    "License: $license",
                    style = MuesliTypography.caption,
                    color = colors.textTertiary,
                )
            }

            deleteBlockedMessage?.let { msg ->
                Text(msg, style = MuesliTypography.caption, color = colors.destructive)
            }

            HorizontalDivider(thickness = 0.5.dp, color = colors.surfaceBorder)

            // Controls row
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                modifier = Modifier.fillMaxWidth(),
            ) {
                when {
                    isDownloading -> {
                        SectionActionButton(
                            label = "Cancel",
                            tint = colors.textSecondary,
                            onClick = { onCancelDownload(model) },
                        )
                    }
                    !isDownloaded -> {
                        val failed = downloadState?.phase is ModelDownloadService.DownloadPhase.Failed
                        SectionActionButton(
                            label = when {
                                failed -> "Retry"
                                partialBytes > 0L -> "Resume Download"
                                else -> "Download"
                            },
                            icon = Icons.Default.CloudDownload,
                            tint = colors.accent,
                            onClick = {
                                deleteBlockedMessage = null
                                onDownload(model)
                            },
                        )
                    }
                    else -> {
                        if (!isActive) {
                            SectionActionButton(
                                label = "Set Active",
                                tint = colors.accent,
                                enabled = !captureActive,
                                onClick = { onActivate(model) },
                            )
                        }
                        Spacer(modifier = Modifier.weight(1f))
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(44.dp)
                                .alpha(if (captureActive) 0.4f else 1f)
                                .then(
                                    if (!captureActive) Modifier.muesliPressable(scale = 0.92f) else Modifier
                                )
                                .clip(RoundedCornerShape(MuesliCorners.small))
                                .clickable(enabled = !captureActive) { showDeleteConfirm = true },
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
                val base = "This permanently removes ${model.displayName} from this device and frees " +
                    "${ModelManager.formatBytes(modelManager.downloadedBytes())}."
                val detail = if (model.id == activeModelId) {
                    "$base It remains selected but unavailable until you download it again."
                } else {
                    base
                }
                Text(detail, style = MuesliTypography.callout, color = colors.textSecondary)
            },
            confirmButton = {
                Button(
                    onClick = {
                        val deleted = modelManager.deleteModel()
                        showDeleteConfirm = false
                        if (deleted) {
                            ModelDownloadService.clearTerminalState(model.id)
                            deleteBlockedMessage = null
                            deleteRefreshTick++
                        } else {
                            deleteBlockedMessage = "Cannot remove model while a recording is active."
                        }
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
private fun DownloadReadinessPanel(
    model: SpeechModel,
    state: ModelDownloadService.DownloadState,
    nowMs: Long,
) {
    val colors = MuesliTheme.colors
    val progress = state.progress
    val extracting = state.phase === ModelDownloadService.DownloadPhase.Extracting
    val percent = progress?.let { (it.fraction * 100f).toInt().coerceIn(0, 100) } ?: 0
    val stalled = !extracting && state.phase === ModelDownloadService.DownloadPhase.Downloading &&
        (nowMs - state.updatedAtMs) >= 10_000L

    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MuesliCorners.small))
            .background(colors.accentSubtle)
            .padding(MuesliSpacing.s12),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
        ) {
            Text(
                when {
                    extracting -> "Extracting ${model.shortName}…"
                    state.phase === ModelDownloadService.DownloadPhase.Queued -> "Preparing ${model.shortName}…"
                    else -> "Downloading ${model.shortName}…"
                },
                style = MuesliTypography.captionMedium,
                color = colors.textSecondary,
                modifier = Modifier.weight(1f),
            )
            if (!extracting && progress != null) {
                Text(
                    "$percent%",
                    style = MuesliTypography.captionMedium.copy(fontFamily = FontFamily.Monospace),
                    color = colors.textPrimary,
                )
            }
        }

        if (extracting || progress == null) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(CircleShape),
                color = colors.accent,
                trackColor = colors.surfacePrimary,
            )
        } else {
            LinearProgressIndicator(
                progress = { progress.fraction.coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(CircleShape),
                color = colors.accent,
                trackColor = colors.surfacePrimary,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    "${ModelManager.formatBytes(progress.totalBytesDone)} / ${ModelManager.formatBytes(progress.totalBytes)}",
                    style = MuesliTypography.caption.copy(fontFamily = FontFamily.Monospace),
                    color = colors.textSecondary,
                )
                Spacer(modifier = Modifier.weight(1f))
                if (!stalled && progress.bytesPerSecond > 0L) {
                    Text(
                        ModelManager.formatRate(progress.bytesPerSecond),
                        style = MuesliTypography.caption.copy(fontFamily = FontFamily.Monospace),
                        color = colors.textSecondary,
                    )
                }
            }
            Text(
                text = when {
                    progress.totalBytesDone >= progress.totalBytes -> "Checking download…"
                    stalled -> "Waiting for download…"
                    else -> ModelManager.formatEta(progress.estimatedSecondsRemaining)
                        ?.let { "About $it remaining" }
                        ?: "Estimating time remaining…"
                },
                style = MuesliTypography.caption.copy(fontFamily = FontFamily.Monospace),
                color = colors.textSecondary,
            )
        }
    }
}

@Composable
private fun SectionInfoChip(
    text: String,
    tint: Color? = null,
    containerColor: Color? = null,
    borderColor: Color? = null,
) {
    val colors = MuesliTheme.colors
    Text(
        text = text,
        style = MuesliTypography.caption,
        color = tint ?: colors.textSecondary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(containerColor ?: colors.surfacePrimary)
            .border(0.5.dp, borderColor ?: colors.surfaceBorder, RoundedCornerShape(6.dp))
            .padding(horizontal = MuesliSpacing.s8, vertical = 3.dp),
    )
}

@Composable
private fun SectionActionButton(
    label: String,
    tint: Color,
    onClick: () -> Unit,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val shape = RoundedCornerShape(MuesliCorners.small)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .heightIn(min = 38.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .then(if (enabled) Modifier.muesliPressable(scale = 0.96f) else Modifier)
            .clip(shape)
            .background(tint.copy(alpha = 0.14f), shape)
            .border(0.5.dp, tint.copy(alpha = 0.32f), shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = MuesliSpacing.s12, vertical = 8.dp),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
        }
        Text(label, style = MuesliTypography.captionMedium, color = tint)
    }
}
