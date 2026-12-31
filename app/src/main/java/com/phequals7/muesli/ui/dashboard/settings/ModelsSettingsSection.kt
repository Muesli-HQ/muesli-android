package com.phequals7.muesli.ui.dashboard.settings

import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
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
import androidx.compose.material.icons.filled.ArrowCircleDown
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material.icons.outlined.ArrowCircleDown
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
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
 * Whisper, Streaming) with compact variant dropdown pickers, collapsible
 * language lists, live background download progress, cancel/resume, and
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
    var selectedModelId by remember { mutableStateOf(SpeechModels.selected(context).id) }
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
            Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s12)) {
                if (captureActive) {
                    Text(
                        text = "Finish the current recording or transcription before removing a model.",
                        style = MuesliTypography.caption,
                        color = colors.textTertiary,
                    )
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

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(CircleShape)
            .background(colors.surfacePrimary, CircleShape)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        ModelsTab.entries.forEach { tab ->
            val isSelected = tab == selected
            val containerColor by animateColorAsState(
                targetValue = if (isSelected) colors.backgroundRaised else Color.Transparent,
                animationSpec = tween(durationMillis = 150),
                label = "models-tab-bg",
            )
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 34.dp)
                    .clip(CircleShape)
                    .background(containerColor, CircleShape)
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
    val hasVariants = variants.size > 1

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
            // Header row: logo + title (and size for single-variant families) + detail + status badge
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            when {
                                isActive -> colors.success.copy(alpha = 0.14f)
                                isDownloaded -> colors.accentSubtle
                                else -> colors.surfacePrimary
                            },
                        )
                        .border(0.5.dp, colors.surfaceBorder, RoundedCornerShape(10.dp)),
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
                    Text(
                        text = buildAnnotatedString {
                            withStyle(MuesliTypography.headline.copy(color = colors.textPrimary).toSpanStyle()) {
                                append(if (hasVariants) family.title else model.displayName)
                            }
                            if (!hasVariants) {
                                withStyle(MuesliTypography.caption.copy(color = colors.textTertiary).toSpanStyle()) {
                                    append("  ${ModelManager.formatBytes(model.totalSizeBytes)}")
                                }
                            }
                        },
                    )
                    Text(
                        model.detail,
                        style = MuesliTypography.caption,
                        color = colors.textSecondary,
                    )
                }

                if (badgeLabel != null) {
                    Text(
                        badgeLabel,
                        style = MuesliTypography.captionMedium,
                        color = if (isActive) colors.success else colors.textTertiary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(
                                if (isActive) colors.success.copy(alpha = 0.15f) else colors.surfacePrimary,
                            )
                            .padding(horizontal = MuesliSpacing.s8, vertical = 3.dp),
                    )
                }
            }

            // Compact Variant picker (matching iOS SettingsView.variantPicker)
            if (hasVariants) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        "Variant",
                        style = MuesliTypography.caption,
                        color = colors.textSecondary,
                    )
                    Box(modifier = Modifier.weight(1f, fill = false)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s4),
                            modifier = Modifier
                                .heightIn(min = 32.dp)
                                .clip(RoundedCornerShape(MuesliCorners.small))
                                .background(colors.accentSubtle)
                                .clickable { dropdownExpanded = true }
                                .padding(horizontal = MuesliSpacing.s12),
                        ) {
                            Text(
                                model.displayName,
                                style = MuesliTypography.captionMedium,
                                color = colors.accent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Icon(
                                Icons.Default.UnfoldMore,
                                contentDescription = "Choose ${family.title} variant",
                                tint = colors.accent,
                                modifier = Modifier.size(14.dp),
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
                                    leadingIcon = {
                                        Icon(
                                            imageVector = when {
                                                variantActive -> Icons.Default.CheckCircle
                                                variantDownloaded -> Icons.Default.ArrowCircleDown
                                                else -> Icons.Outlined.ArrowCircleDown
                                            },
                                            contentDescription = null,
                                            tint = when {
                                                variantActive -> colors.success
                                                variantDownloaded -> colors.accent
                                                else -> colors.textTertiary
                                            },
                                            modifier = Modifier.size(18.dp),
                                        )
                                    },
                                    text = {
                                        Text(
                                            variant.displayName,
                                            style = MuesliTypography.callout,
                                            color = colors.textPrimary,
                                        )
                                    },
                                    trailingIcon = {
                                        Text(
                                            ModelManager.formatBytes(variant.totalSizeBytes),
                                            style = MuesliTypography.caption,
                                            color = colors.textTertiary,
                                        )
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
                    Text(
                        "~${ModelManager.formatBytes(model.totalSizeBytes)}",
                        style = MuesliTypography.caption,
                        color = colors.textTertiary,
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

            model.license?.let { license ->
                Text(
                    "License: $license",
                    style = MuesliTypography.caption,
                    color = colors.textTertiary,
                )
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
                    Text(
                        failurePhase.message,
                        style = MuesliTypography.caption,
                        color = colors.destructive,
                    )
                }
                !isDownloaded && partialBytes > 0L -> {
                    Text(
                        "Partially downloaded · ${ModelManager.formatBytes(partialBytes)} / ${ModelManager.formatBytes(model.totalSizeBytes)}",
                        style = MuesliTypography.caption,
                        color = colors.textTertiary,
                    )
                }
            }

            deleteBlockedMessage?.let { msg ->
                Text(msg, style = MuesliTypography.caption, color = colors.destructive)
            }

            // Controls row (directly below metadata, no divider)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                modifier = Modifier.fillMaxWidth(),
            ) {
                when {
                    isDownloading -> {
                        TextButton(
                            onClick = { onCancelDownload(model) },
                            modifier = Modifier.heightIn(min = 36.dp),
                        ) {
                            Text(
                                "Cancel",
                                style = MuesliTypography.captionMedium,
                                color = colors.textSecondary,
                            )
                        }
                    }
                    !isDownloaded -> {
                        val failed = downloadState?.phase is ModelDownloadService.DownloadPhase.Failed
                        ModelCardButton(
                            label = when {
                                failed -> "Retry"
                                partialBytes > 0L -> "Resume Download"
                                else -> "Download"
                            },
                            icon = Icons.Default.CloudDownload,
                            onClick = {
                                deleteBlockedMessage = null
                                onDownload(model)
                            },
                        )
                    }
                    else -> {
                        if (!isActive) {
                            ModelCardButton(
                                label = "Set Active",
                                enabled = !captureActive,
                                onClick = { onActivate(model) },
                            )
                        }
                        ModelCardDeleteButton(
                            modelName = model.displayName,
                            enabled = !captureActive,
                            onClick = { showDeleteConfirm = true },
                        )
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

/** Tinted compact action button matching iOS `ModelCardButton`. */
@Composable
internal fun ModelCardButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val colors = MuesliTheme.colors
    val shape = RoundedCornerShape(MuesliCorners.small)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier
            .heightIn(min = 36.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .then(if (enabled) Modifier.muesliPressable(scale = 0.96f) else Modifier)
            .clip(shape)
            .background(colors.accentSubtle, shape)
            .border(1.dp, colors.accent.copy(alpha = 0.3f), shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = MuesliSpacing.s12),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = colors.accent, modifier = Modifier.size(16.dp))
        }
        Text(label, style = MuesliTypography.captionMedium, color = colors.accent)
    }
}

/** 44dp destructive trash button matching iOS `ModelCardDeleteButton`. */
@Composable
internal fun ModelCardDeleteButton(
    modelName: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = MuesliTheme.colors
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(44.dp)
            .alpha(if (enabled) 1f else 0.4f)
            .then(if (enabled) Modifier.muesliPressable(scale = 0.92f) else Modifier)
            .clip(RoundedCornerShape(MuesliCorners.small))
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Icon(
            Icons.Outlined.Delete,
            contentDescription = "Remove $modelName",
            tint = colors.destructive,
            modifier = Modifier.size(20.dp),
        )
    }
}
