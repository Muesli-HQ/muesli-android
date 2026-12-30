package com.phequals7.muesli.ui.dashboard.meetings

import android.media.MediaPlayer
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.phequals7.muesli.theme.MuesliCorners
import com.phequals7.muesli.theme.MuesliSpacing
import com.phequals7.muesli.theme.MuesliTheme
import com.phequals7.muesli.theme.MuesliTypography
import com.phequals7.muesli.ui.components.MuesliPrimaryButton
import com.phequals7.muesli.ui.components.MuesliSurfaceCard
import com.phequals7.muesli.ui.components.muesliPressable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private const val WAVEFORM_BAR_COUNT = 72
private const val MIN_BAR_AMPLITUDE = 0.12f

/**
 * Streaming O(1)-memory 16-bit PCM WAV amplitude sampler (mirrors iOS AudioWaveformSampler).
 * Seeks directly with [RandomAccessFile] and reuses a single small buffer so long meetings
 * never allocate the whole recording in memory.
 */
internal object AudioWaveformSampler {
    private val PLACEHOLDER_PATTERN = floatArrayOf(
        0.24f, 0.38f, 0.56f, 0.78f, 0.62f, 0.34f,
        0.46f, 0.84f, 0.70f, 0.42f, 0.28f, 0.52f,
    )

    fun placeholderSamples(count: Int = WAVEFORM_BAR_COUNT): List<Float> =
        List(count.coerceAtLeast(0)) { index -> PLACEHOLDER_PATTERN[index % PLACEHOLDER_PATTERN.size] }

    suspend fun sampleWav(file: File, count: Int = WAVEFORM_BAR_COUNT): List<Float> =
        withContext(Dispatchers.IO) {
            runCatching { readNormalizedSamples(file, count) }
                .getOrNull()
                ?.takeIf { it.size == count }
                ?: placeholderSamples(count)
        }

    internal fun readNormalizedSamples(file: File, count: Int): List<Float> {
        if (count <= 0 || !file.exists() || file.length() < 44L) {
            return placeholderSamples(count)
        }
        RandomAccessFile(file, "r").use { raf ->
            val header = ByteArray(12)
            raf.readFully(header)
            if (ascii(header, 0, 4) != "RIFF" || ascii(header, 8, 4) != "WAVE") {
                return placeholderSamples(count)
            }

            var audioFormat = -1
            var numChannels = 0
            var bitsPerSample = 0
            var dataOffset = -1L
            var dataSize = 0L

            val chunkHeader = ByteArray(8)
            val fileLength = raf.length()
            while (raf.filePointer + 8L <= fileLength) {
                raf.readFully(chunkHeader)
                val chunkId = ascii(chunkHeader, 0, 4)
                val chunkSize = readUInt32LE(chunkHeader, 4)
                val chunkDataStart = raf.filePointer

                when (chunkId) {
                    "fmt " -> {
                        if (chunkSize < 16L || chunkDataStart + 16L > fileLength) {
                            return placeholderSamples(count)
                        }
                        val fmt = ByteArray(16)
                        raf.readFully(fmt)
                        audioFormat = readUInt16LE(fmt, 0)
                        numChannels = readUInt16LE(fmt, 2)
                        bitsPerSample = readUInt16LE(fmt, 14)
                    }

                    "data" -> {
                        dataOffset = chunkDataStart
                        dataSize = min(chunkSize, fileLength - chunkDataStart)
                        break
                    }
                }

                // RIFF chunks are word-aligned (padded to an even byte boundary).
                val nextPos = chunkDataStart + chunkSize + (chunkSize and 1L)
                if (nextPos <= chunkDataStart || nextPos > fileLength) break
                raf.seek(nextPos)
            }

            if (audioFormat != 1 || numChannels <= 0 || bitsPerSample != 16 || dataOffset < 0L || dataSize <= 0L) {
                return placeholderSamples(count)
            }

            val bytesPerSample = 2
            val bytesPerFrame = numChannels * bytesPerSample
            val totalFrames = dataSize / bytesPerFrame
            if (totalFrames <= 0L) return placeholderSamples(count)

            val windowFrames = (totalFrames / count.toLong()).coerceIn(512L, 4096L)
            val buffer = ByteArray((windowFrames * bytesPerFrame).toInt())
            val rawValues = FloatArray(count)
            var peak = 0f

            for (index in 0 until count) {
                val fraction = if (count == 1) 0.0 else index.toDouble() / (count - 1).toDouble()
                val framePos = ((totalFrames - 1L).coerceAtLeast(0L).toDouble() * fraction).toLong()
                val framesAvailable = max(0L, totalFrames - framePos)
                val framesToRead = min(windowFrames, framesAvailable)
                val bytesToRead = (framesToRead * bytesPerFrame).toInt()
                if (bytesToRead < bytesPerSample) {
                    rawValues[index] = 0f
                    continue
                }

                raf.seek(dataOffset + framePos * bytesPerFrame)
                var totalRead = 0
                while (totalRead < bytesToRead) {
                    val read = raf.read(buffer, totalRead, bytesToRead - totalRead)
                    if (read <= 0) break
                    totalRead += read
                }

                val sampleCount = totalRead / bytesPerSample
                if (sampleCount <= 0) {
                    rawValues[index] = 0f
                    continue
                }

                var magnitudeSum = 0.0
                var offset = 0
                while (offset + 1 < totalRead) {
                    val lo = buffer[offset].toInt() and 0xFF
                    val hi = buffer[offset + 1].toInt()
                    val sample = ((hi shl 8) or lo).toShort().toInt()
                    magnitudeSum += abs(sample).toDouble() / 32768.0
                    offset += 2
                }
                val avg = (magnitudeSum / sampleCount.toDouble()).toFloat()
                rawValues[index] = avg
                if (avg > peak) peak = avg
            }

            if (peak <= 0f) return placeholderSamples(count)
            return rawValues.map { (it / peak).coerceIn(MIN_BAR_AMPLITUDE, 1f) }
        }
    }

    private fun ascii(bytes: ByteArray, offset: Int, length: Int): String =
        String(bytes, offset, length, Charsets.US_ASCII)

    private fun readUInt16LE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun readUInt32LE(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFFL) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFFL) shl 24)
}

/**
 * Interactive 72-bar scrubbable PCM WAV player for a meeting's retained audio file,
 * mirroring iOS `SavedAudioPlayerView`.
 */
@Composable
fun MeetingAudioPlayer(audioFile: File, modifier: Modifier = Modifier) {
    val colors = MuesliTheme.colors

    if (!audioFile.exists()) {
        AudioUnavailableRow(modifier)
        return
    }

    var samples by remember(audioFile) { mutableStateOf(AudioWaveformSampler.placeholderSamples()) }
    var player by remember(audioFile) { mutableStateOf<MediaPlayer?>(null) }
    var prepareFailed by remember(audioFile) { mutableStateOf(false) }
    var isPlaying by remember(audioFile) { mutableStateOf(false) }
    var positionMs by remember(audioFile) { mutableIntStateOf(0) }
    var scrubPositionMs by remember(audioFile) { mutableStateOf<Int?>(null) }
    var durationMs by remember(audioFile) { mutableIntStateOf(0) }

    LaunchedEffect(audioFile) {
        samples = AudioWaveformSampler.sampleWav(audioFile, WAVEFORM_BAR_COUNT)
    }

    DisposableEffect(audioFile) {
        var disposed = false
        val created = try {
            MediaPlayer().apply {
                setDataSource(audioFile.absolutePath)
                setOnPreparedListener { mp ->
                    if (!disposed) {
                        prepareFailed = false
                        player = mp
                        durationMs = mp.duration.coerceAtLeast(0)
                    }
                }
                setOnErrorListener { _, _, _ ->
                    if (!disposed) {
                        prepareFailed = true
                        isPlaying = false
                        player = null
                        durationMs = 0
                    }
                    true
                }
                setOnCompletionListener { mp ->
                    if (!disposed) {
                        isPlaying = false
                        positionMs = 0
                        scrubPositionMs = null
                    }
                    try {
                        mp.pause()
                        mp.seekTo(0)
                    } catch (_: Exception) {
                    }
                }
                prepareAsync()
            }
        } catch (_: Exception) {
            null
        }

        if (created == null) {
            prepareFailed = true
            player = null
            durationMs = 0
        }

        onDispose {
            disposed = true
            isPlaying = false
            created?.let { mp ->
                try {
                    if (mp.isPlaying) mp.pause()
                } catch (_: Exception) {
                }
                try {
                    mp.release()
                } catch (_: Exception) {
                }
            }
            if (player === created) {
                player = null
            }
        }
    }

    LaunchedEffect(player, isPlaying) {
        val activePlayer = player ?: return@LaunchedEffect
        while (isPlaying) {
            val pos = try {
                activePlayer.currentPosition
            } catch (_: Exception) {
                break
            }
            if (scrubPositionMs == null) {
                positionMs = pos
            }
            delay(200)
        }
    }

    if (prepareFailed) {
        AudioUnavailableRow(modifier)
        return
    }

    fun togglePlayPause() {
        val activePlayer = player ?: return
        try {
            if (activePlayer.isPlaying) {
                activePlayer.pause()
                isPlaying = false
            } else {
                if (durationMs > 0 && positionMs >= (durationMs - 200).coerceAtLeast(0)) {
                    activePlayer.seekTo(0)
                    positionMs = 0
                }
                activePlayer.start()
                isPlaying = true
                positionMs = activePlayer.currentPosition
            }
        } catch (_: Exception) {
            isPlaying = false
        }
    }

    fun stopPlayback() {
        val activePlayer = player ?: return
        try {
            if (activePlayer.isPlaying) {
                activePlayer.pause()
            }
            activePlayer.seekTo(0)
        } catch (_: Exception) {
        }
        isPlaying = false
        positionMs = 0
        scrubPositionMs = null
    }

    fun seekToMs(targetMs: Int) {
        val activePlayer = player ?: return
        val clamped = targetMs.coerceIn(0, durationMs)
        try {
            activePlayer.seekTo(clamped)
            positionMs = clamped
        } catch (_: Exception) {
        }
    }

    val shownPositionMs = (scrubPositionMs ?: positionMs).coerceIn(0, durationMs)
    val progress = if (durationMs > 0) (shownPositionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
    val canStop = shownPositionMs > 0 || isPlaying
    val stopInteraction = remember { MutableInteractionSource() }
    val timeStyle = MuesliTypography.captionMedium.copy(fontFeatureSettings = "tnum")

    MuesliSurfaceCard(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(MuesliSpacing.s16),
            verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
        ) {
            // Interactive 72-bar waveform
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(78.dp)
                    .clip(RoundedCornerShape(MuesliCorners.small))
                    .background(colors.accent.copy(alpha = 0.08f))
                    .padding(horizontal = MuesliSpacing.s12, vertical = MuesliSpacing.s12)
                    .semantics {
                        contentDescription = "Audio waveform, ${formatMillis(shownPositionMs)} of ${formatMillis(durationMs)}"
                    }
                    .pointerInput(player, durationMs) {
                        detectTapGestures { offset ->
                            if (durationMs <= 0 || size.width <= 0) return@detectTapGestures
                            val fraction = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                            seekToMs((fraction * durationMs).toInt())
                        }
                    }
                    .pointerInput(player, durationMs) {
                        detectHorizontalDragGestures(
                            onDragStart = { offset ->
                                if (durationMs <= 0 || size.width <= 0) return@detectHorizontalDragGestures
                                val fraction = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                                scrubPositionMs = (fraction * durationMs).toInt()
                            },
                            onHorizontalDrag = { change, _ ->
                                change.consume()
                                if (durationMs <= 0 || size.width <= 0) return@detectHorizontalDragGestures
                                val fraction = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                                scrubPositionMs = (fraction * durationMs).toInt()
                            },
                            onDragEnd = {
                                scrubPositionMs?.let { seekToMs(it) }
                                scrubPositionMs = null
                            },
                            onDragCancel = {
                                scrubPositionMs?.let { seekToMs(it) }
                                scrubPositionMs = null
                            },
                        )
                    },
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val count = samples.size
                    if (count == 0) return@Canvas
                    val spacingPx = 2.dp.toPx()
                    val totalSpacing = spacingPx * (count - 1)
                    val barWidth = max(1.2.dp.toPx(), (size.width - totalSpacing) / count)
                    val totalBarsWidth = barWidth * count + totalSpacing
                    val xOffset = max((size.width - totalBarsWidth) / 2f, 0f)
                    val centerY = size.height / 2f
                    val minHeight = 4.dp.toPx()
                    val denominator = max(count - 1, 1).toFloat()
                    val playedColor = colors.accent
                    val unplayedColor = colors.accent.copy(alpha = 0.32f)

                    for (index in 0 until count) {
                        val barFraction = index.toFloat() / denominator
                        val isPlayed = barFraction <= progress
                        val barHeight = max(minHeight, size.height * samples[index])
                        drawRoundRect(
                            color = if (isPlayed) playedColor else unplayedColor,
                            topLeft = Offset(
                                x = xOffset + index * (barWidth + spacingPx),
                                y = centerY - barHeight / 2f,
                            ),
                            size = Size(barWidth, barHeight),
                            cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
                        )
                    }
                }
            }

            // Play/Pause + Stop controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
            ) {
                MuesliPrimaryButton(
                    onClick = { togglePlayPause() },
                    enabled = player != null,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (isPlaying) "Pause" else "Play",
                        style = MuesliTypography.headline,
                    )
                }

                val stopShape = RoundedCornerShape(MuesliCorners.medium)
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .muesliPressable(scale = 0.97f, interactionSource = if (canStop) stopInteraction else null)
                        .alpha(if (canStop) 1f else 0.55f)
                        .clip(stopShape)
                        .background(colors.surfacePrimary, stopShape)
                        .border(0.5.dp, colors.surfaceBorder, stopShape)
                        .clickable(
                            interactionSource = stopInteraction,
                            indication = null,
                            enabled = canStop,
                            role = Role.Button,
                            onClick = { stopPlayback() },
                        )
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Stop,
                        contentDescription = null,
                        tint = colors.textPrimary,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Stop",
                        style = MuesliTypography.headline,
                        color = colors.textPrimary,
                    )
                }
            }

            // Tabular mm:ss elapsed / total timestamps
            Row(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = formatMillis(shownPositionMs),
                    color = colors.textTertiary,
                    style = timeStyle,
                )
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = formatMillis(durationMs),
                    color = colors.textTertiary,
                    style = timeStyle,
                )
            }
        }
    }
}

@Composable
private fun AudioUnavailableRow(modifier: Modifier = Modifier) {
    val colors = MuesliTheme.colors
    MuesliSurfaceCard(modifier = modifier) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
            modifier = Modifier
                .fillMaxWidth()
                .padding(MuesliSpacing.s12),
        ) {
            Icon(
                imageVector = Icons.Filled.PlayArrow,
                contentDescription = null,
                tint = colors.textTertiary,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = "Audio unavailable",
                color = colors.textSecondary,
                style = MuesliTypography.caption,
            )
        }
    }
}

private fun formatMillis(ms: Int): String {
    val totalSeconds = (ms / 1000).coerceAtLeast(0)
    return String.format(Locale.US, "%d:%02d", totalSeconds / 60, totalSeconds % 60)
}
