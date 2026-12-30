package com.phequals7.muesli.diagnostics

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.phequals7.muesli.data.SharedStore
import com.phequals7.muesli.theme.MuesliCorners
import com.phequals7.muesli.theme.MuesliSpacing
import com.phequals7.muesli.theme.MuesliTheme
import com.phequals7.muesli.theme.MuesliTypography
import com.phequals7.muesli.ui.components.muesliPressable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Counts of retained audio files on disk vs. database session ownership.
 * Never holds filenames — totals only.
 */
data class AudioFileAudit(
    val onDisk: Int,
    val owned: Int,
    val orphaned: Int,
) {
    fun format(): String = "audio: $onDisk files, $owned owned, $orphaned orphaned"
}

/**
 * Thread-safe bounded ring buffer of content-free lifecycle diagnostic entries.
 *
 * Mirrors muesli-ios `KeyboardDiagnosticsLog.swift`: strictly never accepts
 * dictated text, transcript text, or filenames.
 */
class DiagnosticsRingBuffer(
    val entryLimit: Int = DiagnosticsLog.entryLimit,
) {
    private val lock = Any()
    private val entries = ArrayDeque<String>(entryLimit.coerceAtLeast(1))

    fun record(
        component: String,
        event: String,
        id: String? = null,
        durationMs: Long? = null,
        modelId: String? = null,
        timestampMs: Long = System.currentTimeMillis(),
    ) {
        val line = DiagnosticsLog.formatEntry(
            timestampMs = timestampMs,
            component = component,
            event = event,
            id = id,
            durationMs = durationMs,
            modelId = modelId,
        )
        synchronized(lock) {
            if (entryLimit <= 0) return
            while (entries.size >= entryLimit) {
                entries.removeFirst()
            }
            entries.addLast(line)
        }
    }

    fun size(): Int = synchronized(lock) { entries.size }

    fun clear() {
        synchronized(lock) { entries.clear() }
    }

    fun exportText(maxBytes: Int = DiagnosticsLog.DEFAULT_MAX_BYTES): String {
        val raw = synchronized(lock) {
            if (entries.isEmpty()) return ""
            buildString {
                for (entry in entries) {
                    append(entry)
                    append('\n')
                }
            }
        }
        return DiagnosticsLog.newestLines(raw, maxBytes)
    }
}

/**
 * Process-wide bounded ring buffer of content-free IME and engine lifecycle events,
 * plus optional Android helpers for audio-file auditing and Settings diagnostics copy.
 */
object DiagnosticsLog {
    const val entryLimit = 200
    const val DEFAULT_MAX_BYTES = 60_000
    private const val MAX_FIELD_LENGTH = 64

    private val buffer = DiagnosticsRingBuffer(entryLimit)

    /**
     * Records a single content-free lifecycle event.
     *
     * Never pass dictated text, transcript content, or file paths/names.
     */
    fun record(
        component: String,
        event: String,
        id: String? = null,
        durationMs: Long? = null,
        modelId: String? = null,
        timestampMs: Long = System.currentTimeMillis(),
    ) {
        buffer.record(
            component = component,
            event = event,
            id = id,
            durationMs = durationMs,
            modelId = modelId,
            timestampMs = timestampMs,
        )
    }

    /** Number of entries currently stored in the ring buffer. */
    fun size(): Int = buffer.size()

    /** Exports entries oldest-first, dropping oldest whole lines so UTF-8 size <= [maxBytes]. */
    fun exportText(maxBytes: Int = DEFAULT_MAX_BYTES): String = buffer.exportText(maxBytes)

    /** Clears all entries from the ring buffer. */
    fun clear() = buffer.clear()

    /**
     * Formats one tab-separated diagnostic line with UTC ISO-8601 timestamp
     * (API 24 compatible; no java.time dependency).
     */
    fun formatEntry(
        timestampMs: Long,
        component: String,
        event: String,
        id: String? = null,
        durationMs: Long? = null,
        modelId: String? = null,
    ): String {
        val ts = formatTimestampUtc(timestampMs)
        val cleanComponent = sanitize(component)
        val cleanEvent = sanitize(event)
        val details = buildList {
            if (!id.isNullOrBlank()) add("id=${sanitize(id)}")
            if (durationMs != null) add("duration_ms=$durationMs")
            if (!modelId.isNullOrBlank()) add("model=${sanitize(modelId)}")
        }.joinToString(" ")

        return if (details.isEmpty()) {
            "$ts\t$cleanComponent\t$cleanEvent"
        } else {
            "$ts\t$cleanComponent\t$cleanEvent\t$details"
        }
    }

    /**
     * Keeps the newest whole lines whose UTF-8 byte length fits in [maxBytes],
     * preserving original chronological order and prepending an omission notice
     * when older lines were dropped (mirrors `KeyboardDiagnosticsLog.newestLines`).
     */
    fun newestLines(text: String, maxBytes: Int): String {
        if (maxBytes <= 0) return ""
        val totalBytes = text.toByteArray(Charsets.UTF_8).size
        if (totalBytes <= maxBytes) return text

        val lines = text.split('\n').filter { it.isNotEmpty() }
        if (lines.isEmpty()) return ""

        // Reserve room for the longest possible omission line (every line omitted).
        val noteBudget = "(${lines.size} older entries omitted)\n".toByteArray(Charsets.UTF_8).size
        val contentBudget = (maxBytes - noteBudget).coerceAtLeast(0)

        val kept = ArrayList<String>()
        var used = 0
        for (i in lines.lastIndex downTo 0) {
            val line = lines[i]
            val lineBytes = line.toByteArray(Charsets.UTF_8).size + 1 // + '\n'
            if (used + lineBytes > contentBudget) break
            kept.add(line)
            used += lineBytes
        }

        val omitted = lines.size - kept.size
        val header = "($omitted older entries omitted)\n"
        val result = buildString {
            append(header)
            for (i in kept.lastIndex downTo 0) {
                append(kept[i])
                append('\n')
            }
        }
        return if (result.toByteArray(Charsets.UTF_8).size <= maxBytes) result else ""
    }

    /**
     * Pure JVM count computation for [audioFileAudit] across `meetings/` and `voicenotes/`.
     */
    internal fun computeAudioAudit(
        meetingsFiles: Collection<String>,
        voiceNotesFiles: Collection<String>,
        meetingsOwned: Set<String>,
        voiceNotesOwned: Set<String>,
    ): AudioFileAudit {
        val onDisk = meetingsFiles.size + voiceNotesFiles.size
        val owned = meetingsFiles.count { it in meetingsOwned } +
            voiceNotesFiles.count { it in voiceNotesOwned }
        return AudioFileAudit(
            onDisk = onDisk,
            owned = owned,
            orphaned = (onDisk - owned).coerceAtLeast(0),
        )
    }

    /**
     * Audits retained audio files across `filesDir/meetings/` and `filesDir/voicenotes/`
     * against `RecordingSession` rows in [store]. Returns counts only — never filenames.
     */
    suspend fun audioFileAudit(context: Context, store: SharedStore): String =
        withContext(Dispatchers.IO) {
            val filesDir = context.applicationContext.filesDir
            val meetingFiles = File(filesDir, "meetings")
                .listFiles()
                ?.filter { it.isFile }
                ?.map { it.name }
                .orEmpty()
            val voiceNoteFiles = File(filesDir, "voicenotes")
                .listFiles()
                ?.filter { it.isFile }
                ?.map { it.name }
                .orEmpty()

            val sessions = store.getRecordingSessions()
            val meetingsOwned = sessions
                .asSequence()
                .filter { it.kind == "meeting" }
                .mapNotNull { cleanFileName(it.audioFileName) }
                .toSet()
            val voiceNotesOwned = sessions
                .asSequence()
                .filter { it.kind != "meeting" }
                .mapNotNull { cleanFileName(it.audioFileName) }
                .toSet()

            computeAudioAudit(
                meetingsFiles = meetingFiles,
                voiceNotesFiles = voiceNoteFiles,
                meetingsOwned = meetingsOwned,
                voiceNotesOwned = voiceNotesOwned,
            ).format()
        }

    /**
     * Builds the copyable diagnostics report: audio file audit counts followed by
     * the newest lifecycle log entries, capped at [maxBytes] UTF-8 bytes.
     */
    suspend fun buildDiagnosticsReport(
        context: Context,
        store: SharedStore,
        maxBytes: Int = DEFAULT_MAX_BYTES,
    ): String {
        val audit = runCatching { audioFileAudit(context, store) }.getOrNull()
        val header = buildString {
            if (audit != null) {
                append(audit)
                append('\n')
            }
            append('\n')
        }
        val headerBytes = header.toByteArray(Charsets.UTF_8).size
        val logBudget = (maxBytes - headerBytes).coerceAtLeast(0)
        val body = exportText(maxBytes = logBudget)
        val combined = header + body
        return if (combined.toByteArray(Charsets.UTF_8).size <= maxBytes) {
            combined
        } else {
            exportText(maxBytes = maxBytes)
        }
    }

    private fun cleanFileName(raw: String?): String? =
        raw?.takeIf { it.isNotBlank() && !it.contains('/') && !it.contains('\\') }

    private fun sanitize(value: String): String {
        val collapsed = value
            .replace('\n', ' ')
            .replace('\r', ' ')
            .replace('\t', ' ')
            .trim()
        return if (collapsed.length <= MAX_FIELD_LENGTH) {
            collapsed
        } else {
            collapsed.take(MAX_FIELD_LENGTH) + "..."
        }
    }

    private fun formatTimestampUtc(timestampMs: Long): String {
        val formatter = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        formatter.timeZone = TimeZone.getTimeZone("UTC")
        return formatter.format(Date(timestampMs))
    }
}

/**
 * Reusable Settings → About row that builds and copies the content-free
 * diagnostics report (audio file counts + bounded lifecycle log).
 */
@Composable
fun CopyDiagnosticsRow(store: SharedStore) {
    val context = LocalContext.current
    val colors = MuesliTheme.colors
    val scope = rememberCoroutineScope()
    var copied by remember { mutableStateOf(false) }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuesliSpacing.s12),
        modifier = Modifier
            .fillMaxWidth()
            .muesliPressable(scale = 0.985f)
            .clip(RoundedCornerShape(MuesliCorners.small))
            .clickable {
                scope.launch {
                    val report = DiagnosticsLog.buildDiagnosticsReport(context, store)
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    clipboard?.setPrimaryClip(ClipData.newPlainText("Muesli diagnostics", report))
                    copied = true
                    delay(2_000L)
                    copied = false
                }
            }
            .padding(vertical = MuesliSpacing.s4),
    ) {
        Icon(
            imageVector = Icons.Default.BugReport,
            contentDescription = null,
            tint = colors.accent,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = "Copy diagnostics",
            style = MuesliTypography.headline,
            color = colors.textPrimary,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = if (copied) "Copied" else "Last ${DiagnosticsLog.entryLimit}",
            style = MuesliTypography.callout,
            color = colors.accent,
        )
    }
}
