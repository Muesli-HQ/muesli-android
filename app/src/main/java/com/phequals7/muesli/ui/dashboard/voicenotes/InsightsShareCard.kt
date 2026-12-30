package com.phequals7.muesli.ui.dashboard.voicenotes

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BrokenImage
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import com.phequals7.muesli.R
import com.phequals7.muesli.theme.MuesliCorners
import com.phequals7.muesli.theme.MuesliTheme
import com.phequals7.muesli.theme.MuesliTypography
import com.phequals7.muesli.ui.components.MuesliPrimaryButton
import com.phequals7.muesli.ui.components.MuesliSurfaceCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToInt

private const val SHARE_CARD_WIDTH = 1200
private const val SHARE_CARD_HEIGHT = 630
private const val SHARE_DIR_NAME = "share"
private const val SHARE_FILE_NAME = "muesli-activity.png"

/**
 * In-app preview sheet for the branded 1200×630 Insights share card.
 * Mirrors iOS `InsightsShareSheet`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InsightsShareSheet(
    snapshot: InsightsSnapshot,
    rangeLabel: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val colors = MuesliTheme.colors
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var previewBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var failed by remember { mutableStateOf(false) }
    var isSharing by remember { mutableStateOf(false) }
    var renderAttempt by remember { mutableIntStateOf(0) }

    LaunchedEffect(snapshot, rangeLabel, renderAttempt) {
        failed = false
        val previous = previewBitmap
        previewBitmap = null
        previous?.recycle()
        val rendered = withContext(Dispatchers.Default) {
            runCatching { InsightsShareCardRenderer.render(context, snapshot, rangeLabel) }.getOrNull()
        }
        if (rendered != null) {
            previewBitmap = rendered
        } else {
            failed = true
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            previewBitmap?.recycle()
            previewBitmap = null
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.backgroundBase,
        contentColor = colors.textPrimary,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Share your activity",
                    style = MuesliTypography.title3,
                    color = colors.textPrimary,
                )
                TextButton(onClick = onDismiss) {
                    Text(
                        text = "Done",
                        style = MuesliTypography.headline,
                        color = colors.accent,
                    )
                }
            }

            val bitmap = previewBitmap
            when {
                bitmap != null -> {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = buildShareCardDescription(snapshot, rangeLabel),
                        contentScale = ContentScale.FillWidth,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(SHARE_CARD_WIDTH.toFloat() / SHARE_CARD_HEIGHT.toFloat())
                            .clip(RoundedCornerShape(MuesliCorners.medium))
                            .border(0.5.dp, colors.surfaceBorder, RoundedCornerShape(MuesliCorners.medium)),
                    )

                    MuesliPrimaryButton(
                        onClick = {
                            if (isSharing) return@MuesliPrimaryButton
                            isSharing = true
                            scope.launch {
                                val savedFile = withContext(Dispatchers.IO) {
                                    runCatching {
                                        InsightsShareCardRenderer.savePng(context, bitmap)
                                    }.getOrNull()
                                }
                                isSharing = false
                                if (savedFile != null) {
                                    InsightsShareCardRenderer.launchShareIntent(
                                        context = context,
                                        file = savedFile,
                                        snapshot = snapshot,
                                        rangeLabel = rangeLabel,
                                    )
                                } else {
                                    Toast.makeText(
                                        context,
                                        "Couldn't save share card",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            }
                        },
                        enabled = !isSharing,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(if (isSharing) "Preparing…" else "Share Card")
                    }
                }

                failed -> {
                    MuesliSurfaceCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(SHARE_CARD_WIDTH.toFloat() / SHARE_CARD_HEIGHT.toFloat()),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.BrokenImage,
                                    contentDescription = null,
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(32.dp),
                                )
                                Text(
                                    text = "Couldn't create card",
                                    style = MuesliTypography.headline,
                                    color = colors.textPrimary,
                                )
                                TextButton(onClick = { renderAttempt += 1 }) {
                                    Text("Try Again", color = colors.accent)
                                }
                            }
                        }
                    }
                }

                else -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(SHARE_CARD_WIDTH.toFloat() / SHARE_CARD_HEIGHT.toFloat())
                            .clip(RoundedCornerShape(MuesliCorners.medium))
                            .background(colors.backgroundRaised),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            CircularProgressIndicator(
                                color = colors.accent,
                                strokeWidth = 2.5.dp,
                                modifier = Modifier.size(28.dp),
                            )
                            Text(
                                text = "Creating card…",
                                style = MuesliTypography.caption,
                                color = colors.textSecondary,
                            )
                        }
                    }
                }
            }

            Text(
                text = "Only your stats are shared. No transcripts or account details.",
                style = MuesliTypography.caption,
                color = colors.textSecondary,
                textAlign = TextAlign.Center,
            )
        }
    }
}

private fun buildShareCardDescription(snapshot: InsightsSnapshot, rangeLabel: String): String {
    val words = NumberFormat.getIntegerInstance().format(snapshot.words)
    return "$rangeLabel: $words words dictated, ${snapshot.notes} voice notes, " +
        "${snapshot.meetings} meetings. All-time local streaks: current streak " +
        "${snapshot.currentStreak} days, longest streak ${snapshot.longestStreak} days."
}

/**
 * Renders and shares the dark branded 1200×630 Insights PNG using [Canvas],
 * bundled Nunito Sans fonts, and `FileProvider`.
 */
object InsightsShareCardRenderer {

    private val bgBase = AndroidColor.parseColor("#0E1217")
    private val bgCardOverlay = AndroidColor.argb(122, 9, 13, 17)
    private val badgeOverlay = AndroidColor.argb(112, 9, 13, 17)
    private val pale = AndroidColor.rgb(232, 242, 250)
    private val paleSoft = AndroidColor.argb(212, 232, 242, 250)
    private val paleFooter = AndroidColor.argb(226, 232, 242, 250)
    private val muted = AndroidColor.rgb(156, 173, 189)
    private val cyan = AndroidColor.rgb(51, 199, 232)
    private val borderWhite16 = AndroidColor.argb(41, 255, 255, 255)
    private val borderWhite12 = AndroidColor.argb(31, 255, 255, 255)
    private val dividerWhite11 = AndroidColor.argb(28, 255, 255, 255)

    fun render(
        context: Context,
        snapshot: InsightsSnapshot,
        rangeLabel: String,
    ): Bitmap {
        val w = SHARE_CARD_WIDTH.toFloat()
        val h = SHARE_CARD_HEIGHT.toFloat()
        val bitmap = Bitmap.createBitmap(SHARE_CARD_WIDTH, SHARE_CARD_HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val bold = loadFont(context, R.font.nunito_sans_bold, Typeface.DEFAULT_BOLD)
        val semibold = loadFont(context, R.font.nunito_sans_semibold, Typeface.DEFAULT_BOLD)
        val medium = loadFont(context, R.font.nunito_sans_medium, Typeface.DEFAULT)
        val regular = loadFont(context, R.font.nunito_sans_regular, Typeface.DEFAULT)

        drawBackground(canvas, w, h)

        val pad = 54f
        val innerRight = w - pad

        // Header: range label + subtitle
        val rangePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = paleSoft
            typeface = semibold
            textSize = 15f
            letterSpacing = 0.13f
        }
        canvas.drawText(rangeLabel.uppercase(Locale.getDefault()), pad, pad + 18f, rangePaint)

        val headerSubPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = paleSoft
            typeface = regular
            textSize = 15f
        }
        canvas.drawText("Streaks reflect all-time local activity.", pad, pad + 44f, headerSubPaint)

        // Header right: Muesli icon + wordmark badge
        drawBrandBadge(canvas, context, innerRight, pad, bold)

        // Hero word count
        val intFmt = NumberFormat.getIntegerInstance()
        val wordsText = intFmt.format(snapshot.words)
        val maxHeroWidth = w - pad * 2f
        val heroPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = pale
            typeface = bold
            textSize = 112f
            letterSpacing = -0.045f
            fontFeatureSettings = "tnum"
        }
        while (heroPaint.textSize > 56f && heroPaint.measureText(wordsText) > maxHeroWidth) {
            heroPaint.textSize -= 4f
        }
        val heroBaseline = 286f
        canvas.drawText(wordsText, pad - 4f, heroBaseline, heroPaint)

        val wordsLabelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = muted
            typeface = bold
            textSize = 18f
            letterSpacing = 0.15f
        }
        canvas.drawText("WORDS DICTATED", pad, heroBaseline + 36f, wordsLabelPaint)

        val notesPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = muted
            typeface = medium
            textSize = 19f
        }
        val notesLabel = "${intFmt.format(snapshot.notes)} ${if (snapshot.notes == 1) "voice note" else "voice notes"}"
        canvas.drawText(notesLabel, pad, heroBaseline + 68f, notesPaint)

        // Stats bar
        val barTop = 412f
        val barHeight = 108f
        val barRect = RectF(pad, barTop, innerRight, barTop + barHeight)
        val barFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bgCardOverlay }
        canvas.drawRoundRect(barRect, 14f, 14f, barFill)

        val barStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = borderWhite16
            style = Paint.Style.STROKE
            strokeWidth = 1.2f
        }
        canvas.drawRoundRect(barRect, 14f, 14f, barStroke)

        val items = listOf(
            intFmt.format(snapshot.meetings) to "MEETINGS",
            (snapshot.averageWpm?.let { "${it.roundToInt()}" } ?: "—") to "DICTATION WPM",
            dayLabel(snapshot.currentStreak) to "CURRENT STREAK",
            dayLabel(snapshot.longestStreak) to "LONGEST STREAK",
        )
        val colWidth = barRect.width() / items.size
        val valPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = pale
            typeface = semibold
            textSize = 31f
            letterSpacing = -0.02f
            fontFeatureSettings = "tnum"
        }
        val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = muted
            typeface = bold
            textSize = 12f
            letterSpacing = 0.14f
        }
        val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = dividerWhite11
            strokeWidth = 1.2f
        }
        items.forEachIndexed { idx, (value, label) ->
            val colLeft = barRect.left + idx * colWidth
            if (idx > 0) {
                canvas.drawLine(colLeft, barTop + 24f, colLeft, barTop + barHeight - 24f, dividerPaint)
            }
            val textX = colLeft + 26f
            canvas.drawText(value, textX, barTop + 53f, valPaint)
            canvas.drawText(label, textX, barTop + 80f, labelPaint)
        }

        // Footer
        val footerY = h - pad
        val footerLeftPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = paleFooter
            typeface = medium
            textSize = 16f
            setShadowLayer(4f, 0f, 1f, AndroidColor.argb(122, 0, 0, 0))
        }
        canvas.drawText("Private by design. Made on this phone.", pad, footerY, footerLeftPaint)

        val footerRightPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = cyan
            typeface = semibold
            textSize = 16f
            textAlign = Paint.Align.RIGHT
            setShadowLayer(4f, 0f, 1f, AndroidColor.argb(122, 0, 0, 0))
        }
        canvas.drawText("muesli.works", innerRight, footerY, footerRightPaint)

        return bitmap
    }

    fun savePng(context: Context, bitmap: Bitmap): File {
        val dir = File(context.filesDir, SHARE_DIR_NAME).apply { mkdirs() }
        val file = File(dir, SHARE_FILE_NAME)
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        return file
    }

    fun launchShareIntent(
        context: Context,
        file: File,
        snapshot: InsightsSnapshot,
        rangeLabel: String,
    ) {
        val uri = try {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        } catch (_: IllegalArgumentException) {
            Toast.makeText(context, "Unable to share activity card", Toast.LENGTH_SHORT).show()
            return
        }
        val words = NumberFormat.getIntegerInstance().format(snapshot.words)
        val intro = if (snapshot.words > 0) {
            "I've been turning thoughts into notes with Muesli. $words words dictated and counting."
        } else {
            "I'm turning thoughts into notes with Muesli. Here's my activity so far."
        }
        val message = "$intro\n\n$rangeLabel\n\nTry thinking out loud: https://muesli.works"
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "My Muesli activity")
            putExtra(Intent.EXTRA_TEXT, message)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            context.startActivity(Intent.createChooser(intent, "Share activity card"))
        }.onFailure {
            Toast.makeText(context, "No app available to share", Toast.LENGTH_SHORT).show()
        }
    }

    private fun drawBackground(canvas: Canvas, w: Float, h: Float) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = LinearGradient(
            0f, 0f, w, h,
            intArrayOf(
                AndroidColor.parseColor("#0C1118"),
                bgBase,
                AndroidColor.parseColor("#0A131C"),
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w, h, paint)

        // Subtle ambient blue glow top-right
        paint.shader = RadialGradient(
            w * 0.86f, h * 0.14f, w * 0.52f,
            intArrayOf(
                AndroidColor.argb(68, 56, 130, 232),
                AndroidColor.argb(24, 51, 199, 232),
                AndroidColor.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w, h, paint)

        // Subtle ambient teal glow bottom-left
        paint.shader = RadialGradient(
            w * 0.16f, h * 0.88f, w * 0.44f,
            intArrayOf(
                AndroidColor.argb(46, 51, 199, 232),
                AndroidColor.TRANSPARENT,
            ),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w, h, paint)

        // Faint decorative waveform horizon line in middle-right
        val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.argb(22, 107, 163, 247)
            strokeWidth = 3f
            strokeCap = Paint.Cap.ROUND
        }
        val heights = floatArrayOf(12f, 26f, 44f, 66f, 48f, 28f, 16f, 34f, 58f, 76f, 52f, 30f, 14f)
        val centerY = 266f
        val startX = w - 340f
        val step = 20f
        heights.forEachIndexed { i, barH ->
            val x = startX + i * step
            canvas.drawLine(x, centerY - barH, x, centerY + barH, wavePaint)
        }
    }

    private fun drawBrandBadge(
        canvas: Canvas,
        context: Context,
        rightX: Float,
        topY: Float,
        bold: Typeface,
    ) {
        val wordPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = pale
            typeface = bold
            textSize = 31f
            letterSpacing = -0.03f
        }
        val wordText = "muesli"
        val wordWidth = wordPaint.measureText(wordText)
        val iconSize = 52f
        val gap = 12f
        val padH = 14f
        val padV = 10f
        val badgeW = padH * 2f + iconSize + gap + wordWidth
        val badgeH = iconSize + padV * 2f
        val badgeRect = RectF(rightX - badgeW, topY - 4f, rightX, topY - 4f + badgeH)

        canvas.drawRoundRect(
            badgeRect,
            14f,
            14f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = badgeOverlay },
        )
        canvas.drawRoundRect(
            badgeRect,
            14f,
            14f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = borderWhite12
                style = Paint.Style.STROKE
                strokeWidth = 1f
            },
        )

        val iconLeft = badgeRect.left + padH
        val iconTop = badgeRect.top + padV
        val iconRect = RectF(iconLeft, iconTop, iconLeft + iconSize, iconTop + iconSize)
        val drawable = ContextCompat.getDrawable(context, R.drawable.ic_muesli_logo)
        if (drawable != null) {
            val saveCount = canvas.save()
            val clipPath = Path().apply {
                addRoundRect(iconRect, 12f, 12f, Path.Direction.CW)
            }
            canvas.clipPath(clipPath)
            drawable.setBounds(
                iconRect.left.roundToInt(),
                iconRect.top.roundToInt(),
                iconRect.right.roundToInt(),
                iconRect.bottom.roundToInt(),
            )
            drawable.draw(canvas)
            canvas.restoreToCount(saveCount)
        }

        val fm = wordPaint.fontMetrics
        val wordBaseline = badgeRect.centerY() - (fm.ascent + fm.descent) / 2f
        canvas.drawText(wordText, iconRect.right + gap, wordBaseline, wordPaint)
    }

    private fun dayLabel(count: Int): String = "$count ${if (count == 1) "DAY" else "DAYS"}"

    private fun loadFont(context: Context, resId: Int, fallback: Typeface): Typeface =
        try {
            ResourcesCompat.getFont(context, resId) ?: fallback
        } catch (_: Exception) {
            fallback
        }
}
