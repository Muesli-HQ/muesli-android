package com.phequals7.muesli.ui.dashboard.meetings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.outlined.CheckBoxOutlineBlank
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.phequals7.muesli.theme.MuesliSpacing
import com.phequals7.muesli.theme.MuesliTheme
import com.phequals7.muesli.theme.MuesliTypography

/**
 * Pure block representation for lightweight meeting-summary markdown rendering.
 */
internal sealed interface MarkdownBlock {
    data class Title(val text: String) : MarkdownBlock
    data class Heading(val text: String, val level: Int) : MarkdownBlock
    data class Checkbox(val text: String, val checked: Boolean) : MarkdownBlock
    data class Bullet(val text: String) : MarkdownBlock
    data class Paragraph(val text: String) : MarkdownBlock
    data object BlankLine : MarkdownBlock
}

/**
 * Parses summary markdown lines into typed blocks while preserving blank-line spacing.
 */
internal fun parseMarkdownBlocks(raw: String): List<MarkdownBlock> {
    if (raw.isEmpty()) return emptyList()
    val blocks = mutableListOf<MarkdownBlock>()
    for (line in raw.lines()) {
        val trimmed = line.trim()
        val block = when {
            trimmed.isEmpty() -> MarkdownBlock.BlankLine
            trimmed.startsWith("### ") -> MarkdownBlock.Heading(trimmed.drop(4).trim(), level = 3)
            trimmed.startsWith("## ") -> MarkdownBlock.Heading(trimmed.drop(3).trim(), level = 2)
            trimmed.startsWith("# ") -> MarkdownBlock.Title(trimmed.drop(2).trim())
            trimmed.startsWith("- [x] ", ignoreCase = true) || trimmed.startsWith("* [x] ", ignoreCase = true) ->
                MarkdownBlock.Checkbox(trimmed.drop(6).trim(), checked = true)
            trimmed.startsWith("- [ ] ") || trimmed.startsWith("* [ ] ") ->
                MarkdownBlock.Checkbox(trimmed.drop(6).trim(), checked = false)
            trimmed.startsWith("- ") || trimmed.startsWith("* ") ->
                MarkdownBlock.Bullet(trimmed.drop(2).trim())
            else -> MarkdownBlock.Paragraph(trimmed)
        }
        // Collapse consecutive blank lines to keep vertical rhythm clean.
        if (block === MarkdownBlock.BlankLine && (blocks.isEmpty() || blocks.last() === MarkdownBlock.BlankLine)) {
            continue
        }
        blocks.add(block)
    }
    while (blocks.lastOrNull() === MarkdownBlock.BlankLine) {
        blocks.removeAt(blocks.lastIndex)
    }
    return blocks
}

/**
 * Parses inline `**bold**` spans without dropping unmatched markers.
 */
internal fun parseInlineMarkdown(text: String): AnnotatedString {
    if (!text.contains("**")) return AnnotatedString(text)
    return buildAnnotatedString {
        var cursor = 0
        while (cursor < text.length) {
            val open = text.indexOf("**", startIndex = cursor)
            if (open == -1) {
                append(text.substring(cursor))
                break
            }
            val close = text.indexOf("**", startIndex = open + 2)
            if (close == -1) {
                append(text.substring(cursor))
                break
            }
            if (open > cursor) {
                append(text.substring(cursor, open))
            }
            val boldStart = length
            append(text.substring(open + 2, close))
            if (length > boldStart) {
                addStyle(SpanStyle(fontWeight = FontWeight.SemiBold), boldStart, length)
            }
            cursor = close + 2
        }
    }
}

/**
 * Lightweight Compose renderer for AI meeting summaries.
 * Supports `#` titles, `##`/`###` headings, task checkboxes, bullets,
 * inline `**bold**` spans, blank-line spacing, and text selection.
 */
@Composable
fun MarkdownText(
    text: String,
    modifier: Modifier = Modifier,
) {
    val colors = MuesliTheme.colors
    val blocks = remember(text) { parseMarkdownBlocks(text) }

    SelectionContainer(modifier = modifier) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
        ) {
            blocks.forEachIndexed { index, block ->
                val isFirst = index == 0
                when (block) {
                    is MarkdownBlock.Title -> {
                        Text(
                            text = parseInlineMarkdown(block.text),
                            style = MuesliTypography.title3,
                            color = colors.textPrimary,
                            modifier = Modifier.padding(top = if (isFirst) 0.dp else MuesliSpacing.s8),
                        )
                    }

                    is MarkdownBlock.Heading -> {
                        Text(
                            text = parseInlineMarkdown(block.text),
                            style = if (block.level == 2) MuesliTypography.headline else MuesliTypography.callout.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.textPrimary,
                            modifier = Modifier.padding(top = if (isFirst) 0.dp else MuesliSpacing.s4),
                        )
                    }

                    is MarkdownBlock.Checkbox -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                        ) {
                            Icon(
                                imageVector = if (block.checked) {
                                    Icons.Filled.CheckBox
                                } else {
                                    Icons.Outlined.CheckBoxOutlineBlank
                                },
                                contentDescription = if (block.checked) "Completed" else "Pending",
                                tint = if (block.checked) colors.accent else colors.textTertiary,
                                modifier = Modifier
                                    .padding(top = 2.dp)
                                    .size(18.dp),
                            )
                            Text(
                                text = parseInlineMarkdown(block.text),
                                style = if (block.checked) {
                                    MuesliTypography.body.copy(textDecoration = TextDecoration.LineThrough)
                                } else {
                                    MuesliTypography.body
                                },
                                color = if (block.checked) colors.textSecondary else colors.textPrimary,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    is MarkdownBlock.Bullet -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                        ) {
                            Text(
                                text = "•",
                                style = MuesliTypography.body.copy(fontWeight = FontWeight.Bold),
                                color = colors.accent,
                                modifier = Modifier.padding(start = 2.dp),
                            )
                            Text(
                                text = parseInlineMarkdown(block.text),
                                style = MuesliTypography.body,
                                color = colors.textPrimary,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    is MarkdownBlock.Paragraph -> {
                        Text(
                            text = parseInlineMarkdown(block.text),
                            style = MuesliTypography.body,
                            color = colors.textPrimary,
                        )
                    }

                    MarkdownBlock.BlankLine -> {
                        Spacer(modifier = Modifier.height(MuesliSpacing.s4))
                    }
                }
            }
        }
    }
}
