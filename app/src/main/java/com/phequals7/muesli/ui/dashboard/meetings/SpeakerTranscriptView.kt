package com.phequals7.muesli.ui.dashboard.meetings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.phequals7.muesli.theme.MuesliCorners
import com.phequals7.muesli.theme.MuesliSpacing
import com.phequals7.muesli.theme.MuesliTheme
import com.phequals7.muesli.theme.MuesliTypography

/**
 * One speaker-attributed turn parsed from either Android or iOS transcript formatting.
 */
internal data class SpeakerTurn(
    val speaker: String,
    val timestamp: String,
    val text: String,
)

private val ANDROID_HEADER_REGEX = Regex("""^(.+?)\s*·\s*(\d+:\d{2}(?::\d{2})?)$""")
private val IOS_TURN_REGEX = Regex("""^\[(\d+:\d{2}(?::\d{2})?)\]\s+([^:]+):\s*(.*)$""")

/**
 * Parses speaker-grouped transcripts in BOTH formats:
 * - Android (`SpeakerLabeler`):
 *     Speaker 1 · 0:04
 *     First paragraph...
 *
 *     Second paragraph...
 * - iOS:
 *     [0:04] Speaker 1: First paragraph...
 *
 * Returns an empty list when no speaker headers match so callers can fall back to plain text.
 */
internal fun parseSpeakerTurns(raw: String): List<SpeakerTurn> {
    if (raw.isBlank()) return emptyList()

    val turns = mutableListOf<SpeakerTurn>()
    var currentSpeaker: String? = null
    var currentTimestamp: String? = null
    val bodyLines = mutableListOf<String>()

    fun flushCurrent() {
        val speaker = currentSpeaker ?: return
        val timestamp = currentTimestamp ?: return
        val text = bodyLines.joinToString("\n").trim()
        if (text.isNotEmpty()) {
            turns.add(SpeakerTurn(speaker = speaker, timestamp = timestamp, text = text))
        }
        currentSpeaker = null
        currentTimestamp = null
        bodyLines.clear()
    }

    for (line in raw.lines()) {
        val trimmed = line.trim()

        val iosMatch = IOS_TURN_REGEX.matchEntire(trimmed)
        if (iosMatch != null) {
            flushCurrent()
            currentTimestamp = iosMatch.groupValues[1].trim()
            currentSpeaker = iosMatch.groupValues[2].trim()
            val inlineText = iosMatch.groupValues[3].trim()
            if (inlineText.isNotEmpty()) {
                bodyLines.add(inlineText)
            }
            continue
        }

        val androidMatch = ANDROID_HEADER_REGEX.matchEntire(trimmed)
        if (androidMatch != null) {
            flushCurrent()
            currentSpeaker = androidMatch.groupValues[1].trim()
            currentTimestamp = androidMatch.groupValues[2].trim()
            continue
        }

        if (currentSpeaker != null) {
            if (trimmed.isEmpty()) {
                if (bodyLines.isNotEmpty() && bodyLines.last().isNotEmpty()) {
                    bodyLines.add("")
                }
            } else {
                bodyLines.add(trimmed)
            }
        }
    }

    flushCurrent()
    return turns
}

/**
 * Renders a speaker-grouped transcript as tinted `surfacePrimary` turn cards
 * (`8.dp` radius), falling back gracefully to plain selectable text when no
 * speaker headers are detected.
 */
@Composable
fun SpeakerTranscriptView(
    text: String,
    modifier: Modifier = Modifier,
) {
    val colors = MuesliTheme.colors
    val turns = remember(text) { parseSpeakerTurns(text) }

    SelectionContainer(modifier = modifier) {
        if (turns.isEmpty()) {
            Text(
                text = text,
                style = MuesliTypography.body,
                color = colors.textPrimary,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
            ) {
                turns.forEach { turn ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(MuesliCorners.small))
                            .background(colors.surfacePrimary)
                            .border(0.5.dp, colors.surfaceBorder, RoundedCornerShape(MuesliCorners.small))
                            .padding(MuesliSpacing.s12),
                        verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s4),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                        ) {
                            Text(
                                text = turn.speaker,
                                style = MuesliTypography.captionMedium,
                                color = colors.accent,
                            )
                            Text(
                                text = turn.timestamp,
                                style = MuesliTypography.caption.copy(fontFeatureSettings = "tnum"),
                                color = colors.textTertiary,
                            )
                        }
                        Text(
                            text = turn.text,
                            style = MuesliTypography.body,
                            color = colors.textPrimary,
                        )
                    }
                }
            }
        }
    }
}
