package com.phequals7.muesli.ui.components

import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.phequals7.muesli.theme.MuesliSpacing
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Fluid time-scrolling & amplitude-vibrating waveform (inspired by macOS
 * `IndicatorWaveformDynamics` and iOS `MuesliInlineWaveformView`).
 */

enum class MuesliWaveformMode {
    /** Live input level driven (recording). */
    Level,

    /** Idle shimmer while waiting (transcribing / connecting). */
    Waiting,
}

/**
 * Shared perceptual RMS -> 0..1 audio level mapping for all capture pipelines.
 */
object MuesliAudioLevel {
    private const val FLOOR_DB = -54f
    private const val CEILING_DB = -12f
    private const val RANGE_DB = CEILING_DB - FLOOR_DB
    private const val GAMMA = 1.35f

    fun fromRms(rms: Float): Float {
        if (!rms.isFinite() || rms <= 1e-6f) return 0f
        val db = 20f * log10(rms)
        if (db <= FLOOR_DB) return 0f
        val normalized = ((db - FLOOR_DB) / RANGE_DB).coerceIn(0f, 1f)
        return normalized.pow(GAMMA)
    }
}

/**
 * Pure Kotlin, zero-allocation ring-buffer waveform simulation engine.
 * Scrolls captured audio envelope from right (`barCount - 1`) toward left (`0`)
 * with subtle live micro-vibration when speaking and frame-rate-independent
 * attack/release/display smoothing.
 */
class FluidWaveformEngine(barCount: Int) {
    val barCount: Int = max(12, barCount)

    private val history = FloatArray(this.barCount + 2)
    private val displayedHeights = FloatArray(this.barCount)
    private val displayedAlphas = FloatArray(this.barCount) { RESTING_ALPHA }

    private var writeIndex = 0
    private var scrollFraction = 0f
    private var smoothedEnvelope = 0f
    private var elapsedSec = 0f

    fun reset() {
        history.fill(0f)
        displayedHeights.fill(0f)
        displayedAlphas.fill(RESTING_ALPHA)
        writeIndex = 0
        scrollFraction = 0f
        smoothedEnvelope = 0f
        elapsedSec = 0f
    }

    fun step(
        dtSec: Float,
        mode: MuesliWaveformMode,
        rawLevel: Float?,
        reduceMotion: Boolean = false,
    ) {
        val dt = dtSec.coerceIn(0.001f, 0.05f)
        elapsedSec += dt
        val ease = 1f - exp(-dt * DISPLAY_EASE_RATE)

        when (mode) {
            MuesliWaveformMode.Level -> {
                val target = (rawLevel ?: 0f).coerceIn(0f, 1f)
                val envRate = if (target > smoothedEnvelope) ATTACK_RATE else RELEASE_RATE
                val envAlpha = 1f - exp(-dt * envRate)
                smoothedEnvelope += (target - smoothedEnvelope) * envAlpha

                if (reduceMotion) {
                    val center = (barCount - 1) / 2f
                    val denom = max(1f, center)
                    for (i in 0 until barCount) {
                        val normDist = (abs(i - center) / denom).coerceIn(0f, 1f)
                        val weight = 0.35f + 0.65f * (0.5f + 0.5f * cos(normDist * PI.toFloat()))
                        val targetH = (smoothedEnvelope * weight).coerceIn(0f, 1f)
                        val targetA = RESTING_ALPHA + 0.54f * (targetH / 0.18f).coerceIn(0f, 1f)
                        displayedHeights[i] += (targetH - displayedHeights[i]) * ease
                        displayedAlphas[i] += (targetA - displayedAlphas[i]) * ease
                    }
                } else {
                    scrollFraction += dt * SCROLL_BARS_PER_SEC
                    while (scrollFraction >= 1f) {
                        val contour = if (smoothedEnvelope > VOICE_THRESHOLD) {
                            (smoothedEnvelope * (0.86f + 0.14f * sin(elapsedSec * 13.5f))).coerceIn(0f, 1f)
                        } else {
                            0f
                        }
                        history[writeIndex] = contour
                        writeIndex = (writeIndex + 1) % history.size
                        scrollFraction -= 1f
                    }

                    val speaking = smoothedEnvelope > VOICE_THRESHOLD
                    val denom = max(1f, (barCount - 1).toFloat())
                    for (i in 0 until barCount) {
                        val older = historySlot(i)
                        val newer = historySlot(i + 1)
                        val scrolled = older + (newer - older) * scrollFraction
                        val liveVibe = if (speaking) {
                            1f + 0.14f * smoothedEnvelope * sin(elapsedSec * 14f - i * 0.65f)
                        } else {
                            1f
                        }
                        val u = i / denom
                        val edgeDist = min(u, 1f - u)
                        val edgeTaper = if (edgeDist >= EDGE_TAPER_FRACTION) {
                            1f
                        } else {
                            val t = (edgeDist / EDGE_TAPER_FRACTION).coerceIn(0f, 1f)
                            0.35f + 0.65f * (0.5f - 0.5f * cos(t * PI.toFloat()))
                        }
                        val targetH = (scrolled * liveVibe * edgeTaper).coerceIn(0f, 1f)
                        val targetA = RESTING_ALPHA + 0.54f * (targetH / 0.18f).coerceIn(0f, 1f)
                        displayedHeights[i] += (targetH - displayedHeights[i]) * ease
                        displayedAlphas[i] += (targetA - displayedAlphas[i]) * ease
                    }
                }
            }

            MuesliWaveformMode.Waiting -> {
                val envDecay = 1f - exp(-dt * RELEASE_RATE)
                smoothedEnvelope += (0f - smoothedEnvelope) * envDecay

                val progress = (1f - cos(elapsedSec * 2f * PI.toFloat() / PROCESSING_SWEEP_PERIOD)) / 2f
                val center = (barCount - 1) * progress
                val width = max(2.2f, barCount * 0.24f)

                for (i in 0 until barCount) {
                    val dist = abs(i - center)
                    val highlight = (1f - dist / width).coerceIn(0f, 1f)
                    val ripple = 0.04f * (sin(elapsedSec * 4.5f - i * 0.45f) + 1f)
                    val targetH = if (reduceMotion) {
                        0.14f
                    } else {
                        (0.06f + 0.38f * highlight * highlight + ripple).coerceIn(0f, 0.65f)
                    }
                    val targetA = if (reduceMotion) {
                        0.55f
                    } else {
                        (0.34f + 0.58f * highlight).coerceIn(0.3f, 0.95f)
                    }
                    displayedHeights[i] += (targetH - displayedHeights[i]) * ease
                    displayedAlphas[i] += (targetA - displayedAlphas[i]) * ease
                }
            }
        }
    }

    fun barHeightFraction(index: Int): Float =
        displayedHeights[index.coerceIn(0, barCount - 1)]

    fun barAlpha(index: Int): Float =
        displayedAlphas[index.coerceIn(0, barCount - 1)]

    private fun historySlot(offset: Int): Float =
        history[(writeIndex + offset + 1) % history.size]

    companion object {
        const val SCROLL_BARS_PER_SEC = 10.5f
        const val ATTACK_RATE = 22f
        const val RELEASE_RATE = 8.5f
        const val DISPLAY_EASE_RATE = 24f
        const val VOICE_THRESHOLD = 0.03f
        const val PROCESSING_SWEEP_PERIOD = 1.25f
        private const val EDGE_TAPER_FRACTION = 0.12f
        private const val RESTING_ALPHA = 0.42f
    }
}

/**
 * The inline fluid waveform used across voice notes, meetings, notepad, bubble,
 * and keyboard strip. Animates inside `Canvas` draw phase via `frameTick` so
 * live audio updates incur zero parent recompositions per frame.
 */
@Composable
fun MuesliInlineWaveform(
    mode: MuesliWaveformMode,
    color: Color,
    level: Float?,
    modifier: Modifier = Modifier,
    isActive: Boolean = true,
    barCount: Int = 24,
    spacing: Dp = 3.dp,
    levelProvider: (() -> Float?)? = null,
) {
    val context = LocalContext.current
    val count = max(12, barCount)
    val reduceMotion = remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        }.getOrDefault(false)
    }

    val currentMode by rememberUpdatedState(mode)
    val currentLevel by rememberUpdatedState(level)
    val currentLevelProvider by rememberUpdatedState(levelProvider)

    val engine = remember(count) { FluidWaveformEngine(count) }
    var frameTick by remember { mutableLongStateOf(0L) }

    LaunchedEffect(isActive, count, reduceMotion) {
        if (!isActive) return@LaunchedEffect
        engine.reset()
        frameTick = 0L
        var lastFrameNanos = 0L
        while (true) {
            withFrameNanos { now ->
                val dt = if (lastFrameNanos == 0L) {
                    1f / 60f
                } else {
                    (now - lastFrameNanos) / 1_000_000_000f
                }
                lastFrameNanos = now
                val sample = currentLevelProvider?.invoke() ?: currentLevel
                engine.step(dt, currentMode, sample, reduceMotion)
                frameTick++
            }
        }
    }

    Canvas(modifier = modifier) {
        @Suppress("UNUSED_VARIABLE")
        val tick = frameTick
        val spacingPx = spacing.toPx()
        val totalSpacing = spacingPx * (count - 1)
        val barWidth = max(2f, min(5.dp.toPx(), (size.width - totalSpacing) / count))
        val xOffset = max((size.width - (barWidth * count + totalSpacing)) / 2f, 0f)
        val centerY = size.height / 2f
        val minH = min(size.height, barWidth)

        for (index in 0 until count) {
            val fraction = engine.barHeightFraction(index)
            val height = min(size.height, max(minH, minH + (size.height - minH) * fraction))
            val alpha = engine.barAlpha(index)
            drawRoundRect(
                color = color.copy(alpha = alpha),
                topLeft = Offset(xOffset + index * (barWidth + spacingPx), centerY - height / 2f),
                size = Size(barWidth, height),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
            )
        }
    }
}

/**
 * Monospaced elapsed-time pill shown while recording
 * (port of iOS VoiceNoteElapsedBadge).
 */
@Composable
fun MuesliElapsedBadge(
    elapsedSeconds: Int,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val text = "%d:%02d".format(elapsedSeconds / 60, elapsedSeconds % 60)
    Box(
        modifier = modifier
            .background(color.copy(alpha = 0.13f), CircleShape)
            .padding(horizontal = MuesliSpacing.s8, vertical = MuesliSpacing.s4)
    ) {
        Text(
            text = text,
            color = color,
            style = MaterialTheme.typography.labelMedium,
            fontFamily = FontFamily.Monospace,
        )
    }
}
