package com.phequals7.muesli.ui.dashboard.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.outlined.TextSnippet
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.SpaceBar
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.phequals7.muesli.data.SharedStore
import com.phequals7.muesli.data.entity.CustomWord
import com.phequals7.muesli.theme.MuesliCorners
import com.phequals7.muesli.theme.MuesliSpacing
import com.phequals7.muesli.theme.MuesliTheme
import com.phequals7.muesli.theme.MuesliTypography
import com.phequals7.muesli.ui.components.MuesliPrimaryButton
import com.phequals7.muesli.ui.components.MuesliSurfaceCard
import com.phequals7.muesli.ui.components.muesliPressable
import com.phequals7.muesli.utils.CustomWordMatcher
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Vocabulary & spoken shortcuts settings content, mirroring iOS
 * `DictionarySettingsContent` (muesli-ios/Muesli/DictionaryView.swift).
 */
@Composable
fun VocabularySettings(store: SharedStore) {
    val colors = MuesliTheme.colors
    val scope = rememberCoroutineScope()

    var fillerWordRemoval by remember { mutableStateOf(store.isFillerWordRemovalEnabled) }
    var customDictionary by remember { mutableStateOf(store.isCustomDictionaryEnabled) }
    var customWords by remember { mutableStateOf(emptyList<CustomWord>()) }
    var selectedKind by remember { mutableStateOf(CustomWordMatcher.KIND_VOCABULARY) }
    var newWord by remember { mutableStateOf("") }
    var newReplacement by remember { mutableStateOf("") }
    var dictionaryError by remember { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<CustomWord?>(null) }

    LaunchedEffect(Unit) {
        store.getCustomWordsFlow().collect { customWords = it }
    }

    val isShortcut = selectedKind == CustomWordMatcher.KIND_SHORTCUT
    val visibleWords = remember(customWords, selectedKind) {
        customWords.filter { it.kind == selectedKind }
    }
    val canAdd = newWord.trim().isNotEmpty() && (!isShortcut || newReplacement.trim().isNotEmpty())
    val savedCountText = remember(visibleWords.size, isShortcut) {
        val count = visibleWords.size
        if (isShortcut) {
            if (count == 1) "1 shortcut" else "$count shortcuts"
        } else {
            if (count == 1) "1 word" else "$count words"
        }
    }

    fun submitEntry() {
        if (!canAdd) return
        val trimmedWord = newWord.trim()
        val key = vocabularyMergeKey(selectedKind, trimmedWord)
        val existing = customWords.firstOrNull { vocabularyMergeKey(it.kind, it.word) == key }
        if (existing != null) {
            val heardAs = newReplacement.trim()
            val existingAliases = CustomWordMatcher.decodeAliases(existing.aliasesJson)
            val isNewHeardAs = !isShortcut &&
                heardAs.isNotEmpty() &&
                !heardAs.equals(existing.word, ignoreCase = true) &&
                existingAliases.none { it.equals(heardAs, ignoreCase = true) }

            if (!isNewHeardAs) {
                dictionaryError = if (isShortcut) {
                    "You already have a shortcut for \u201C$trimmedWord\u201D."
                } else {
                    "\u201C$trimmedWord\u201D is already in your words."
                }
                return
            }

            val updated = existing.copy(
                aliasesJson = CustomWordMatcher.encodeAliases(existingAliases + heardAs),
            )
            scope.launch {
                runCatching { store.updateCustomWord(updated) }
                    .onSuccess {
                        newWord = ""
                        newReplacement = ""
                        dictionaryError = null
                    }
                    .onFailure { dictionaryError = it.localizedMessage ?: "Failed to update entry." }
            }
            return
        }

        val entry = if (isShortcut) {
            // A shortcut's expansion is inserted literally, preserving newlines and whitespace.
            CustomWord(
                word = trimmedWord,
                replacement = newReplacement,
                kind = CustomWordMatcher.KIND_SHORTCUT,
            )
        } else {
            val heardAs = newReplacement.trim()
            val aliases = if (heardAs.isEmpty()) emptyList() else listOf(heardAs)
            CustomWord(
                word = trimmedWord,
                replacement = null,
                kind = CustomWordMatcher.KIND_VOCABULARY,
                aliasesJson = CustomWordMatcher.encodeAliases(aliases),
            )
        }

        scope.launch {
            runCatching { store.insertCustomWord(entry) }
                .onSuccess {
                    newWord = ""
                    newReplacement = ""
                    dictionaryError = null
                }
                .onFailure { dictionaryError = it.localizedMessage ?: "Failed to add entry." }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s20)) {
        // Cleanup toggles card
        MuesliSurfaceCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(MuesliSpacing.s16),
                verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
            ) {
                VocabularyToggleRow(
                    icon = Icons.Default.SpaceBar,
                    title = "Remove Filler Words",
                    detail = "Remove common speech fillers before voice notes and meeting transcripts are saved.",
                    checked = fillerWordRemoval,
                    onCheckedChange = {
                        fillerWordRemoval = it
                        store.isFillerWordRemovalEnabled = it
                    },
                )
                HorizontalDivider(thickness = 0.5.dp, color = colors.surfaceBorder)
                VocabularyToggleRow(
                    icon = Icons.AutoMirrored.Filled.MenuBook,
                    title = "Use Vocabulary",
                    detail = "Apply your word and phrase corrections after local transcription.",
                    checked = customDictionary,
                    onCheckedChange = {
                        customDictionary = it
                        store.isCustomDictionaryEnabled = it
                    },
                )
            }
        }

        // Words | Shortcuts card
        MuesliSurfaceCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(MuesliSpacing.s16),
                verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s16),
            ) {
                VocabularySegmentedPicker(
                    selectedKind = selectedKind,
                    onSelect = { kind ->
                        if (selectedKind != kind) {
                            selectedKind = kind
                            dictionaryError = null
                        }
                    },
                )

                Text(
                    text = savedCountText,
                    style = MuesliTypography.caption,
                    color = colors.textTertiary,
                )

                Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s8)) {
                    OutlinedTextField(
                        value = newWord,
                        onValueChange = {
                            newWord = it
                            if (dictionaryError != null) dictionaryError = null
                        },
                        placeholder = {
                            Text(
                                text = if (isShortcut) "When I say" else "Word or phrase",
                                color = colors.textTertiary,
                            )
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.None,
                            autoCorrectEnabled = false,
                        ),
                        colors = vocabularyTextFieldColors(),
                        shape = RoundedCornerShape(MuesliCorners.small),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    OutlinedTextField(
                        value = newReplacement,
                        onValueChange = {
                            newReplacement = it
                            if (dictionaryError != null) dictionaryError = null
                        },
                        placeholder = {
                            Text(
                                text = if (isShortcut) "Insert" else "Often heard as (optional)",
                                color = colors.textTertiary,
                            )
                        },
                        singleLine = !isShortcut,
                        minLines = 1,
                        maxLines = if (isShortcut) 4 else 1,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.None,
                            autoCorrectEnabled = false,
                        ),
                        colors = vocabularyTextFieldColors(),
                        shape = RoundedCornerShape(MuesliCorners.small),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    MuesliPrimaryButton(
                        onClick = { submitEntry() },
                        enabled = canAdd,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(MuesliSpacing.s8))
                        Text(
                            text = if (isShortcut) "Add Shortcut" else "Add Word",
                            style = MuesliTypography.headline,
                        )
                    }
                }

                dictionaryError?.let { errorText ->
                    Text(
                        text = errorText,
                        style = MuesliTypography.caption,
                        color = colors.destructive,
                    )
                }

                if (visibleWords.isEmpty()) {
                    VocabularyEmptyState(isShortcut = isShortcut)
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s8)) {
                        visibleWords.forEach { entry ->
                            VocabularyEntryRow(
                                customWord = entry,
                                onRequestDelete = { pendingDelete = entry },
                            )
                        }
                    }
                }
            }
        }
    }

    pendingDelete?.let { target ->
        val deletingShortcut = target.kind == CustomWordMatcher.KIND_SHORTCUT
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = colors.backgroundRaised,
            title = {
                Text(
                    text = if (deletingShortcut) "Delete shortcut?" else "Delete word?",
                    style = MuesliTypography.title3,
                    color = colors.textPrimary,
                )
            },
            text = {
                Text(
                    text = if (deletingShortcut) {
                        "Remove the shortcut \u201C${target.word}\u201D from your vocabulary?"
                    } else {
                        "Remove \u201C${target.word}\u201D from your words?"
                    },
                    style = MuesliTypography.body,
                    color = colors.textSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val id = target.id
                        pendingDelete = null
                        scope.launch {
                            runCatching { store.deleteCustomWordById(id) }
                                .onFailure { dictionaryError = it.localizedMessage ?: "Failed to delete entry." }
                        }
                    },
                ) {
                    Text(
                        text = "Delete",
                        style = MuesliTypography.headline,
                        color = colors.destructive,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text(
                        text = "Cancel",
                        style = MuesliTypography.headline,
                        color = colors.textSecondary,
                    )
                }
            },
        )
    }
}

private fun vocabularyMergeKey(kind: String, word: String): String {
    val collapsed = word
        .lowercase(Locale.ROOT)
        .split(Regex("\\s+"))
        .filter { it.isNotEmpty() }
        .joinToString(" ")
    return "$kind|$collapsed"
}

@Composable
private fun VocabularyToggleRow(
    icon: ImageVector,
    title: String,
    detail: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = MuesliTheme.colors
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.accent,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(20.dp),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s4),
        ) {
            Text(
                text = title,
                style = MuesliTypography.headline,
                color = colors.textPrimary,
            )
            Text(
                text = detail,
                style = MuesliTypography.caption,
                color = colors.textSecondary,
            )
        }
        Switch(
            checked = checked,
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
private fun VocabularySegmentedPicker(
    selectedKind: String,
    onSelect: (String) -> Unit,
) {
    val colors = MuesliTheme.colors
    val options = listOf(
        CustomWordMatcher.KIND_VOCABULARY to "Words",
        CustomWordMatcher.KIND_SHORTCUT to "Shortcuts",
    )
    val trackShape = RoundedCornerShape(MuesliCorners.small)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(trackShape)
            .background(colors.surfacePrimary, trackShape)
            .border(0.5.dp, colors.surfaceBorder, trackShape)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        options.forEach { (kind, label) ->
            val selected = selectedKind == kind
            val pillShape = RoundedCornerShape(6.dp)
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .muesliPressable(scale = 0.97f)
                    .clip(pillShape)
                    .then(
                        if (selected) {
                            Modifier
                                .background(colors.backgroundRaised, pillShape)
                                .border(0.5.dp, colors.surfaceBorder, pillShape)
                        } else {
                            Modifier
                        },
                    )
                    .clickable { onSelect(kind) }
                    .padding(vertical = 8.dp),
            ) {
                Text(
                    text = label,
                    style = if (selected) MuesliTypography.captionMedium else MuesliTypography.caption,
                    color = if (selected) colors.textPrimary else colors.textSecondary,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun VocabularyEmptyState(isShortcut: Boolean) {
    val colors = MuesliTheme.colors
    val shape = RoundedCornerShape(MuesliCorners.small)
    Column(
        verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfacePrimary, shape)
            .border(0.5.dp, colors.surfaceBorder, shape)
            .padding(MuesliSpacing.s16),
    ) {
        Icon(
            imageVector = if (isShortcut) Icons.AutoMirrored.Outlined.TextSnippet else Icons.AutoMirrored.Filled.MenuBook,
            contentDescription = null,
            tint = colors.accent,
            modifier = Modifier.size(22.dp),
        )
        Text(
            text = if (isShortcut) "No shortcuts yet" else "No words yet",
            style = MuesliTypography.headline,
            color = colors.textPrimary,
        )
        Text(
            text = if (isShortcut) {
                "Say a short phrase and Muesli types the longer text, like an address or a sign-off."
            } else {
                "Add terms like product names, people, acronyms, or phrases that the model often mishears."
            },
            style = MuesliTypography.body,
            color = colors.textSecondary,
        )
    }
}

@Composable
private fun VocabularyEntryRow(
    customWord: CustomWord,
    onRequestDelete: () -> Unit,
) {
    val colors = MuesliTheme.colors
    val rowShape = RoundedCornerShape(MuesliCorners.small)
    val subtitle = remember(customWord) { entrySubtitle(customWord) }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
        modifier = Modifier
            .fillMaxWidth()
            .clip(rowShape)
            .background(colors.surfacePrimary, rowShape)
            .border(0.5.dp, colors.surfaceBorder, rowShape)
            .padding(MuesliSpacing.s12),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s4),
        ) {
            Text(
                text = customWord.word,
                style = MuesliTypography.headline,
                color = colors.textPrimary,
            )
            Text(
                text = subtitle,
                style = MuesliTypography.caption,
                color = colors.textSecondary,
            )
        }

        val buttonShape = RoundedCornerShape(MuesliCorners.medium)
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(36.dp)
                .muesliPressable(scale = 0.94f)
                .clip(buttonShape)
                .background(colors.destructive.copy(alpha = 0.10f), buttonShape)
                .border(0.5.dp, colors.surfaceBorder, buttonShape)
                .clickable(onClick = onRequestDelete),
        ) {
            Icon(
                imageVector = Icons.Outlined.Delete,
                contentDescription = "Delete vocabulary entry",
                tint = colors.destructive,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

private fun entrySubtitle(customWord: CustomWord): String {
    if (customWord.kind == CustomWordMatcher.KIND_SHORTCUT) {
        val expansion = customWord.replacement?.trim().orEmpty()
        return if (expansion.isEmpty()) {
            "Shortcut: removes this phrase"
        } else {
            "Shortcut: inserts $expansion"
        }
    }
    val aliases = CustomWordMatcher.decodeAliases(customWord.aliasesJson)
    if (aliases.isNotEmpty()) {
        return "Also heard as ${aliases.joinToString(", ")}"
    }
    val replacement = customWord.replacement?.trim()
    return if (replacement.isNullOrEmpty() || replacement == customWord.word) {
        "Keep spelling as ${customWord.word}"
    } else {
        "Replace with $replacement"
    }
}

@Composable
private fun vocabularyTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = MuesliTheme.colors.surfacePrimary,
    unfocusedContainerColor = MuesliTheme.colors.surfacePrimary,
    focusedTextColor = MuesliTheme.colors.textPrimary,
    unfocusedTextColor = MuesliTheme.colors.textPrimary,
    cursorColor = MuesliTheme.colors.accent,
    focusedBorderColor = MuesliTheme.colors.accent,
    unfocusedBorderColor = MuesliTheme.colors.surfaceBorder,
    focusedPlaceholderColor = MuesliTheme.colors.textTertiary,
    unfocusedPlaceholderColor = MuesliTheme.colors.textTertiary,
)
