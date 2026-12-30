package com.phequals7.muesli.ui.search

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.phequals7.muesli.data.SharedStore
import com.phequals7.muesli.data.entity.DictationResult
import com.phequals7.muesli.data.entity.RecordingSession
import com.phequals7.muesli.data.entity.Transcript
import com.phequals7.muesli.theme.MuesliCorners
import com.phequals7.muesli.theme.MuesliSpacing
import com.phequals7.muesli.theme.MuesliTheme
import com.phequals7.muesli.theme.MuesliTypography
import com.phequals7.muesli.ui.components.MuesliSurfaceCard
import com.phequals7.muesli.ui.components.muesliPressable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

/** One matching search result item (pure JVM model, mirrors iOS `HistorySearchMatch`). */
data class SearchMatch(
    val kind: String, // "Voice Note", "Dictation", or "Meeting"
    val title: String,
    val date: Long,
    val excerpt: String,
    val resultId: String? = null,
    val sessionId: String? = null,
) {
    val stableKey: String
        get() = if (resultId != null) "result:$resultId" else "session:${sessionId.orEmpty()}"
}

/**
 * Pure, unit-testable search matcher mirroring iOS `HistorySearchInput.matches()`
 * (with cross-device sync logic intentionally excluded).
 */
object GlobalSearchMatcher {
    private const val EXCERPT_BEFORE = 36
    private const val EXCERPT_AFTER = 144

    fun search(
        query: String,
        dictations: List<DictationResult>,
        sessions: List<RecordingSession>,
        transcripts: List<Transcript>,
        deletedResultSessionIds: Set<String> = emptySet(),
    ): List<SearchMatch> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val normalizedQuery = normalizeText(trimmed)
        if (normalizedQuery.isEmpty()) return emptyList()

        val sessionsById = sessions.associateBy { it.id }
        val sessionsByRequest = buildMap {
            for (session in sessions) {
                val requestId = session.requestID
                if (!requestId.isNullOrEmpty()) put(requestId, session)
            }
        }
        val transcriptsBySessionId = transcripts.associateBy { it.sessionID }
        val represented = deletedResultSessionIds.toMutableSet()
        val matches = mutableListOf<SearchMatch>()

        fun appendIfMatched(
            kind: String,
            title: String?,
            date: Long,
            fields: List<String?>,
            resultId: String?,
            sessionId: String?,
        ) {
            val candidates = ArrayList<String?>(fields.size + 1)
            candidates.add(title)
            candidates.addAll(fields)

            for (field in candidates) {
                if (field.isNullOrEmpty()) continue
                val range = findNormalizedRange(field, normalizedQuery) ?: continue
                val excerpt = buildExcerpt(field, range)
                matches.add(
                    SearchMatch(
                        kind = kind,
                        title = title?.takeIf { it.isNotBlank() } ?: kind,
                        date = date,
                        excerpt = excerpt,
                        resultId = resultId,
                        sessionId = sessionId,
                    )
                )
                return
            }
        }

        for (result in dictations) {
            val session = result.sessionID?.let { sessionsById[it] } ?: sessionsByRequest[result.requestID]
            if (session?.phase == "cancelled") continue
            if (session != null) represented.add(session.id)
            val transcript = session?.let { transcriptsBySessionId[it.id] }
            appendIfMatched(
                kind = resultSearchKind(result, session),
                title = session?.title,
                date = result.createdAt,
                fields = noteTextFields(result, session, transcript),
                resultId = result.id,
                sessionId = session?.id ?: result.sessionID,
            )
        }

        for (session in sessions) {
            if (session.phase == "cancelled") continue
            if (session.kind != "meeting" && represented.contains(session.id)) continue
            val transcript = transcriptsBySessionId[session.id]
            val kind = when (session.kind) {
                "meeting" -> "Meeting"
                "keyboardDictation" -> "Dictation"
                else -> "Voice Note"
            }
            val fields = if (session.kind == "meeting") {
                listOf(
                    session.manualNotes,
                    session.scratchpadText,
                    transcript?.summaryText,
                    transcript?.text,
                    transcript?.speakerTranscript,
                )
            } else {
                noteTextFields(result = null, session = session, transcript = transcript)
            }
            appendIfMatched(
                kind = kind,
                title = session.title,
                date = session.createdAt,
                fields = fields,
                resultId = null,
                sessionId = session.id,
            )
        }

        return matches.sortedByDescending { it.date }
    }

    private fun resultSearchKind(result: DictationResult, session: RecordingSession?): String {
        if (session?.kind == "keyboardDictation" ||
            result.source == "keyboard" ||
            result.source == "keyboard_inline"
        ) {
            return "Dictation"
        }
        return "Voice Note"
    }

    private fun noteTextFields(
        result: DictationResult?,
        session: RecordingSession?,
        transcript: Transcript?,
    ): List<String?> {
        if (session?.startedAsNotepad == true) {
            // An empty scratchpad is also an edit; original dictation stays superseded.
            return listOf(session.scratchpadText)
        }
        return listOf(result?.text, session?.scratchpadText, session?.manualNotes, transcript?.text)
    }

    private fun buildExcerpt(field: String, matchRange: IntRange): String {
        val start = (matchRange.first - EXCERPT_BEFORE).coerceAtLeast(0)
        val end = max(matchRange.first + EXCERPT_AFTER, matchRange.last + 1).coerceAtMost(field.length)
        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < field.length) "…" else ""
        return prefix + field.substring(start, end) + suffix
    }

    private fun normalizeText(input: String): String {
        val decomposed = Normalizer.normalize(input, Normalizer.Form.NFD)
        val sb = StringBuilder(decomposed.length)
        for (ch in decomposed) {
            if (!isDiacriticMark(ch)) {
                sb.append(ch)
            }
        }
        return sb.toString().lowercase(Locale.ROOT)
    }

    private fun findNormalizedRange(source: String, normalizedQuery: String): IntRange? {
        val normalized = StringBuilder(source.length)
        val origStarts = ArrayList<Int>(source.length)
        val origEnds = ArrayList<Int>(source.length)

        var i = 0
        while (i < source.length) {
            val codePoint = source.codePointAt(i)
            val charCount = Character.charCount(codePoint)
            val chunk = source.substring(i, i + charCount)
            val stripped = normalizeText(chunk)
            for (normChar in stripped) {
                normalized.append(normChar)
                origStarts.add(i)
                origEnds.add(i + charCount)
            }
            i += charCount
        }

        val matchIndex = normalized.indexOf(normalizedQuery)
        if (matchIndex < 0) return null
        val endIndex = (matchIndex + normalizedQuery.length - 1).coerceAtMost(origEnds.lastIndex)
        if (matchIndex > origStarts.lastIndex || endIndex < matchIndex) return null
        return origStarts[matchIndex] until origEnds[endIndex]
    }

    private fun isDiacriticMark(ch: Char): Boolean {
        val type = Character.getType(ch)
        return type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt()
    }
}

/**
 * Full-screen global search overlay mirroring iOS `DashboardSearchView.swift`.
 * Searches voice notes, dictations, and meetings off the main thread with a 120ms debounce.
 */
@Composable
fun GlobalSearchScreen(
    store: SharedStore,
    onOpenMatch: (SearchMatch) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MuesliTheme.colors
    val focusRequester = remember { FocusRequester() }

    val dictations by store.getDictationResultsFlow().collectAsState(initial = emptyList())
    val sessions by store.getRecordingSessionsFlow().collectAsState(initial = emptyList())
    val transcripts by store.getAllTranscriptsFlow().collectAsState(initial = emptyList())

    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<SearchMatch>>(emptyList()) }
    var completedQuery by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    LaunchedEffect(query, dictations, sessions, transcripts) {
        val currentQuery = query
        if (currentQuery.trim().isEmpty()) {
            results = emptyList()
            completedQuery = currentQuery
            return@LaunchedEffect
        }
        delay(120L)
        val found = withContext(Dispatchers.Default) {
            GlobalSearchMatcher.search(
                query = currentQuery,
                dictations = dictations,
                sessions = sessions,
                transcripts = transcripts,
            )
        }
        results = found
        completedQuery = currentQuery
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.backgroundBase)
                .statusBarsPadding(),
        ) {
            // Top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MuesliSpacing.s16, vertical = MuesliSpacing.s8),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Search",
                    style = MuesliTypography.headline,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onDismiss) {
                    Text(
                        text = "Done",
                        style = MuesliTypography.headline,
                        color = colors.accent,
                    )
                }
            }

            // Search input
            val fieldShape = RoundedCornerShape(MuesliCorners.medium)
            TextField(
                value = query,
                onValueChange = { query = it },
                placeholder = {
                    Text(
                        text = "Search notes, dictations, and meetings",
                        style = MuesliTypography.body,
                        color = colors.textTertiary,
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = colors.textTertiary,
                        modifier = Modifier.size(18.dp),
                    )
                },
                trailingIcon = if (query.isNotEmpty()) {
                    {
                        IconButton(onClick = { query = "" }) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Clear search",
                                tint = colors.textTertiary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                } else {
                    null
                },
                textStyle = MuesliTypography.body.copy(color = colors.textPrimary),
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Search,
                ),
                keyboardActions = KeyboardActions(onSearch = {}),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = colors.surfacePrimary,
                    unfocusedContainerColor = colors.surfacePrimary,
                    focusedTextColor = colors.textPrimary,
                    unfocusedTextColor = colors.textPrimary,
                    cursorColor = colors.accent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
                shape = fieldShape,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MuesliSpacing.s16)
                    .border(0.5.dp, colors.surfaceBorder, fieldShape)
                    .focusRequester(focusRequester),
            )

            Spacer(modifier = Modifier.height(MuesliSpacing.s12))

            val trimmed = query.trim()
            when {
                trimmed.isEmpty() -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .padding(horizontal = MuesliSpacing.s32),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                tint = colors.textTertiary,
                                modifier = Modifier.size(32.dp),
                            )
                            Text(
                                text = "Search your history",
                                style = MuesliTypography.headline,
                                color = colors.textPrimary,
                            )
                            Text(
                                text = "Find voice notes, dictations, meeting notes, summaries, and transcripts.",
                                style = MuesliTypography.callout,
                                color = colors.textSecondary,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }

                completedQuery != query -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(
                            color = colors.accent,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                }

                results.isEmpty() -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .padding(horizontal = MuesliSpacing.s32),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                tint = colors.textTertiary,
                                modifier = Modifier.size(32.dp),
                            )
                            Text(
                                text = "No results for \"$trimmed\"",
                                style = MuesliTypography.headline,
                                color = colors.textPrimary,
                                textAlign = TextAlign.Center,
                            )
                            Text(
                                text = "Check the spelling or try a different keyword.",
                                style = MuesliTypography.callout,
                                color = colors.textSecondary,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }

                else -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentPadding = PaddingValues(
                            start = MuesliSpacing.s16,
                            end = MuesliSpacing.s16,
                            top = MuesliSpacing.s4,
                            bottom = MuesliSpacing.s24,
                        ),
                        verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s8),
                    ) {
                        items(results, key = { it.stableKey }) { match ->
                            SearchResultRow(
                                match = match,
                                onClick = { onOpenMatch(match) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchResultRow(
    match: SearchMatch,
    onClick: () -> Unit,
) {
    val colors = MuesliTheme.colors
    val interactionSource = remember { MutableInteractionSource() }
    val dateText = remember(match.date) {
        SimpleDateFormat("MMM d, yyyy · h:mm a", Locale.getDefault()).format(Date(match.date))
    }
    val metaLine = if (match.title == match.kind) dateText else "${match.kind} · $dateText"

    MuesliSurfaceCard(
        modifier = Modifier.muesliPressable(scale = 0.98f, interactionSource = interactionSource),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    role = Role.Button,
                    onClick = onClick,
                )
                .padding(horizontal = MuesliSpacing.s16, vertical = MuesliSpacing.s12),
            verticalArrangement = Arrangement.spacedBy(MuesliSpacing.s4),
        ) {
            Text(
                text = match.title,
                style = MuesliTypography.headline,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (match.excerpt != match.title) {
                Text(
                    text = match.excerpt,
                    style = MuesliTypography.callout,
                    color = colors.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = metaLine,
                style = MuesliTypography.caption,
                color = colors.textTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
