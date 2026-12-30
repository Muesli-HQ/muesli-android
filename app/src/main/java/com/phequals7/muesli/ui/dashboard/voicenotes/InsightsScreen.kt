package com.phequals7.muesli.ui.dashboard.voicenotes

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.phequals7.muesli.data.SharedStore
import com.phequals7.muesli.theme.MuesliCorners
import com.phequals7.muesli.theme.MuesliTheme
import com.phequals7.muesli.theme.MuesliTypography
import com.phequals7.muesli.theme.NunitoSansFontFamily
import com.phequals7.muesli.ui.components.MuesliSurfaceCard
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.max
import kotlin.math.roundToInt

private enum class InsightsMetric(val label: String) {
    WORDS("Words"),
    MEETINGS("Meetings"),
}

/**
 * Full-screen local Insights view mirroring iOS `InsightsView.swift`.
 * Shows purely local Android stats (no cross-device breakdown).
 */
@Composable
fun InsightsScreen(
    store: SharedStore,
    onDismiss: () -> Unit,
) {
    BackHandler(onBack = onDismiss)

    val colors = MuesliTheme.colors
    val dictations by store.getDictationResultsFlow().collectAsState(initial = emptyList())
    val sessions by store.getRecordingSessionsFlow().collectAsState(initial = emptyList())

    var selectedRange by rememberSaveable { mutableStateOf(InsightsRange.NINETY_DAYS) }
    var selectedMetric by rememberSaveable { mutableStateOf(InsightsMetric.WORDS) }
    var rangeMenuExpanded by remember { mutableStateOf(false) }
    var showShareSheet by remember { mutableStateOf(false) }

    val timeZone = remember { TimeZone.getDefault() }
    val nowMs = remember(dictations.size, sessions.size, selectedRange) {
        System.currentTimeMillis()
    }
    val snapshot = remember(dictations, sessions, selectedRange, nowMs, timeZone) {
        InsightsSnapshot.compute(
            dictations = dictations,
            sessions = sessions,
            range = selectedRange,
            nowMs = nowMs,
            timeZone = timeZone,
        )
    }
    val intFormat = remember { NumberFormat.getIntegerInstance() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.backgroundBase)
            .statusBarsPadding(),
    ) {
        // Top bar
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .padding(horizontal = 8.dp),
        ) {
            IconButton(
                onClick = { showShareSheet = true },
                modifier = Modifier.align(Alignment.CenterStart),
            ) {
                Icon(
                    imageVector = Icons.Default.Share,
                    contentDescription = "Share activity summary",
                    tint = colors.textPrimary,
                )
            }
            Text(
                text = "Insights",
                style = MuesliTypography.headline,
                color = colors.textPrimary,
                modifier = Modifier.align(Alignment.Center),
            )
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.align(Alignment.CenterEnd),
            ) {
                Text(
                    text = "Done",
                    style = MuesliTypography.headline,
                    color = colors.accent,
                )
            }
        }
        HorizontalDivider(thickness = 0.5.dp, color = colors.surfaceBorder)

        // Scrollable content
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            // Hero header + range picker
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Your time with Muesli",
                    style = MuesliTypography.title3,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.width(12.dp))
                Box {
                    val shape = RoundedCornerShape(MuesliCorners.medium)
                    Row(
                        modifier = Modifier
                            .clip(shape)
                            .background(colors.backgroundRaised, shape)
                            .border(0.5.dp, colors.surfaceBorder, shape)
                            .clickable(role = Role.DropdownList) { rangeMenuExpanded = true }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = selectedRange.label,
                            style = MuesliTypography.captionMedium,
                            color = colors.accent,
                        )
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowDown,
                            contentDescription = "Select time range",
                            tint = colors.accent,
                            modifier = Modifier.size(18.dp),
                        )
                    }

                    DropdownMenu(
                        expanded = rangeMenuExpanded,
                        onDismissRequest = { rangeMenuExpanded = false },
                        containerColor = colors.backgroundRaised,
                    ) {
                        InsightsRange.entries.forEach { range ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = range.label,
                                        style = MuesliTypography.callout,
                                        color = if (range == selectedRange) colors.accent else colors.textPrimary,
                                    )
                                },
                                trailingIcon = {
                                    if (range == selectedRange) {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = null,
                                            tint = colors.accent,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                },
                                onClick = {
                                    selectedRange = range
                                    rangeMenuExpanded = false
                                },
                            )
                        }
                    }
                }
            }

            // Large tabular word count
            Column(
                modifier = Modifier.semantics(mergeDescendants = true) {},
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = intFormat.format(snapshot.words),
                    style = TextStyle(
                        fontFamily = NunitoSansFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 44.sp,
                        lineHeight = 48.sp,
                        letterSpacing = (-1.2).sp,
                        fontFeatureSettings = "tnum",
                    ),
                    color = colors.textPrimary,
                )
                Text(
                    text = "Words dictated · ${selectedRange.label.lowercase(Locale.getDefault())}",
                    style = MuesliTypography.body,
                    color = colors.textSecondary,
                )
            }

            // Activity chart or empty state
            if (snapshot.notes == 0 && snapshot.meetings == 0) {
                MuesliSurfaceCard(
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.BarChart,
                            contentDescription = null,
                            tint = colors.textTertiary,
                            modifier = Modifier.size(36.dp),
                        )
                        Text(
                            text = "No activity in this range",
                            style = MuesliTypography.headline,
                            color = colors.textPrimary,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = "Try another range or record your first note.",
                            style = MuesliTypography.caption,
                            color = colors.textSecondary,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            } else {
                ActivityChartSection(
                    snapshot = snapshot,
                    metric = selectedMetric,
                    onMetricChange = { selectedMetric = it },
                    nowMs = nowMs,
                    timeZone = timeZone,
                )
            }

            // 2x2 stat grid + pace caption
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    InsightsStatCard(
                        title = "Voice notes",
                        value = intFormat.format(snapshot.notes),
                        modifier = Modifier.weight(1f),
                    )
                    InsightsStatCard(
                        title = "Meetings",
                        value = intFormat.format(snapshot.meetings),
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    InsightsStatCard(
                        title = "Active days",
                        value = intFormat.format(snapshot.activeDays),
                        modifier = Modifier.weight(1f),
                    )
                    InsightsStatCard(
                        title = "Speaking pace",
                        value = snapshot.averageWpm?.let { "${it.roundToInt()} WPM" } ?: "—",
                        modifier = Modifier.weight(1f),
                    )
                }
                Text(
                    text = if (snapshot.timedNotes > 0) {
                        val noun = if (snapshot.timedNotes == 1) "note" else "notes"
                        "Pace is based on ${intFormat.format(snapshot.timedNotes)} $noun with recording duration."
                    } else {
                        "Speaking pace appears when recording duration is available."
                    },
                    style = MuesliTypography.caption,
                    color = colors.textSecondary,
                )
            }

            // Streaks section
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "Keep the momentum",
                    style = MuesliTypography.title3,
                    color = colors.textPrimary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    InsightsStatCard(
                        title = "Current streak",
                        value = formatStreakDays(snapshot.currentStreak),
                        modifier = Modifier.weight(1f),
                    )
                    InsightsStatCard(
                        title = "Longest streak",
                        value = formatStreakDays(snapshot.longestStreak),
                        modifier = Modifier.weight(1f),
                    )
                }
                Text(
                    text = "Streaks use all-time local activity. A note or completed meeting keeps your streak going.",
                    style = MuesliTypography.caption,
                    color = colors.textSecondary,
                )
            }

            // Local privacy footer
            Text(
                text = "Calculated on this phone from local history.",
                style = MuesliTypography.caption,
                color = colors.textSecondary,
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }
    }

    if (showShareSheet) {
        InsightsShareSheet(
            snapshot = snapshot,
            rangeLabel = selectedRange.label,
            onDismiss = { showShareSheet = false },
        )
    }
}

@Composable
private fun InsightsStatCard(
    title: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    val colors = MuesliTheme.colors
    MuesliSurfaceCard(
        modifier = modifier.semantics(mergeDescendants = true) {},
        cornerRadius = MuesliCorners.large,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = value,
                style = MuesliTypography.title3.copy(fontFeatureSettings = "tnum"),
                color = colors.textPrimary,
            )
            Text(
                text = title,
                style = MuesliTypography.caption,
                color = colors.textSecondary,
            )
        }
    }
}

@Composable
private fun ActivityChartSection(
    snapshot: InsightsSnapshot,
    metric: InsightsMetric,
    onMetricChange: (InsightsMetric) -> Unit,
    nowMs: Long,
    timeZone: TimeZone,
) {
    val colors = MuesliTheme.colors
    val monthly = snapshot.range.usesMonthlyBuckets
    val buckets = if (monthly) snapshot.monthly else snapshot.daily

    val chartSlots = remember(snapshot, nowMs, timeZone, monthly) {
        buildChartSlots(
            range = snapshot.range,
            buckets = buckets,
            nowMs = nowMs,
            timeZone = timeZone,
            monthly = monthly,
        )
    }
    val values = remember(chartSlots, metric) {
        chartSlots.map { if (metric == InsightsMetric.WORDS) it.words else it.meetings }
    }
    val maxValue = remember(values) { values.maxOrNull() ?: 0 }
    val totalValue = remember(values) { values.sum() }
    val axisLabels = remember(chartSlots, monthly, timeZone) {
        buildAxisLabels(chartSlots, monthly, timeZone)
    }
    val intFormat = remember { NumberFormat.getIntegerInstance() }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = "Activity",
            style = MuesliTypography.title3,
            color = colors.textPrimary,
        )

        // Words | Meetings segmented picker
        SegmentedMetricPicker(
            selected = metric,
            onSelect = onMetricChange,
        )

        MuesliSurfaceCard(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = MuesliCorners.large,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (maxValue > 0) {
                    Text(
                        text = intFormat.format(maxValue),
                        style = MuesliTypography.caption.copy(
                            fontFeatureSettings = "tnum",
                            fontSize = 11.sp,
                        ),
                        color = colors.textTertiary,
                    )
                }

                val accentColor = colors.accent
                val gridColor = colors.surfaceBorder
                val baselineColor = colors.surfaceBorder
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp)
                        .clearAndSetSemantics {
                            contentDescription =
                                "${metric.label} activity chart over ${snapshot.range.label}: " +
                                "${intFormat.format(totalValue)} total ${metric.label.lowercase(Locale.getDefault())}"
                        },
                ) {
                    val width = size.width
                    val height = size.height
                    val stroke = 1.dp.toPx()

                    // Subtle top, middle, and baseline gridlines
                    drawLine(
                        color = gridColor.copy(alpha = 0.5f),
                        start = Offset(0f, 0f),
                        end = Offset(width, 0f),
                        strokeWidth = stroke,
                    )
                    drawLine(
                        color = gridColor.copy(alpha = 0.5f),
                        start = Offset(0f, height * 0.5f),
                        end = Offset(width, height * 0.5f),
                        strokeWidth = stroke,
                    )
                    drawLine(
                        color = baselineColor,
                        start = Offset(0f, height - stroke / 2f),
                        end = Offset(width, height - stroke / 2f),
                        strokeWidth = stroke,
                    )

                    if (maxValue > 0 && values.isNotEmpty()) {
                        val slotCount = values.size
                        val slotWidth = width / slotCount.toFloat()
                        val gapPx = when {
                            slotCount <= 12 -> 6.dp.toPx()
                            slotCount <= 31 -> 3.dp.toPx()
                            else -> 1.dp.toPx()
                        }
                        val barWidth = max(2.dp.toPx(), (slotWidth - gapPx).coerceAtMost(28.dp.toPx()))
                        val cornerPx = 3.dp.toPx().coerceAtMost(barWidth / 2f)
                        val maxBarHeight = height - 4.dp.toPx()

                        values.forEachIndexed { index, value ->
                            if (value <= 0) return@forEachIndexed
                            val fraction = value.toFloat() / maxValue.toFloat()
                            val barHeight = max(4.dp.toPx(), fraction * maxBarHeight)
                            val left = index * slotWidth + (slotWidth - barWidth) / 2f
                            val top = height - barHeight
                            drawRoundRect(
                                color = accentColor,
                                topLeft = Offset(left, top),
                                size = Size(barWidth, barHeight),
                                cornerRadius = CornerRadius(cornerPx, cornerPx),
                            )
                        }
                    }
                }

                if (axisLabels.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        axisLabels.forEach { label ->
                            Text(
                                text = label,
                                style = MuesliTypography.caption.copy(fontSize = 11.sp),
                                color = colors.textTertiary,
                            )
                        }
                    }
                }
            }
        }

        Text(
            text = if (monthly) "Monthly totals" else "Daily totals",
            style = MuesliTypography.caption,
            color = colors.textSecondary,
        )
    }
}

@Composable
private fun SegmentedMetricPicker(
    selected: InsightsMetric,
    onSelect: (InsightsMetric) -> Unit,
) {
    val colors = MuesliTheme.colors
    val containerShape = RoundedCornerShape(MuesliCorners.medium)
    val pillShape = RoundedCornerShape(9.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(containerShape)
            .background(colors.surfacePrimary, containerShape)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        InsightsMetric.entries.forEach { metric ->
            val isSelected = metric == selected
            val interactionSource = remember { MutableInteractionSource() }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(34.dp)
                    .clip(pillShape)
                    .background(
                        if (isSelected) colors.backgroundRaised else androidx.compose.ui.graphics.Color.Transparent,
                        pillShape,
                    )
                    .then(
                        if (isSelected) {
                            Modifier.border(0.5.dp, colors.surfaceBorder, pillShape)
                        } else {
                            Modifier
                        }
                    )
                    .clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        role = Role.Tab,
                        onClick = { onSelect(metric) },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = metric.label,
                    style = MuesliTypography.captionMedium,
                    color = if (isSelected) colors.textPrimary else colors.textSecondary,
                )
            }
        }
    }
}

private fun buildChartSlots(
    range: InsightsRange,
    buckets: List<DayBucket>,
    nowMs: Long,
    timeZone: TimeZone,
    monthly: Boolean,
): List<DayBucket> {
    val byDate = buckets.associateBy { it.dateMs }
    val endMs = if (monthly) localStartOfMonthMs(nowMs, timeZone) else localStartOfDayMs(nowMs, timeZone)
    val startBase = range.startMs(nowMs, timeZone) ?: buckets.firstOrNull()?.dateMs ?: endMs
    val startMs = if (monthly) localStartOfMonthMs(startBase, timeZone) else localStartOfDayMs(startBase, timeZone)

    val cal = Calendar.getInstance(timeZone).apply {
        timeInMillis = startMs
    }
    val slots = ArrayList<DayBucket>()
    var safety = 0
    while (cal.timeInMillis <= endMs && safety < 500) {
        val key = cal.timeInMillis
        slots.add(byDate[key] ?: DayBucket(dateMs = key))
        if (monthly) {
            cal.set(Calendar.HOUR_OF_DAY, 12)
            cal.add(Calendar.MONTH, 1)
            cal.set(Calendar.DAY_OF_MONTH, 1)
        } else {
            cal.set(Calendar.HOUR_OF_DAY, 12)
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        safety += 1
    }
    return if (slots.isEmpty()) buckets else slots
}

private fun buildAxisLabels(
    slots: List<DayBucket>,
    monthly: Boolean,
    timeZone: TimeZone,
): List<String> {
    if (slots.isEmpty()) return emptyList()
    val formatter = SimpleDateFormat(
        if (monthly) "MMM yy" else "MMM d",
        Locale.getDefault(),
    ).apply { this.timeZone = timeZone }

    if (slots.size <= 4) {
        return slots.map { formatter.format(Date(it.dateMs)) }
    }
    val indices = listOf(
        0,
        ((slots.size - 1) / 3f).roundToInt(),
        (((slots.size - 1) * 2) / 3f).roundToInt(),
        slots.size - 1,
    ).distinct()
    return indices.map { formatter.format(Date(slots[it].dateMs)) }
}

private fun formatStreakDays(days: Int): String =
    "$days ${if (days == 1) "day" else "days"}"
