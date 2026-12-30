package com.phequals7.muesli.ui.dashboard.voicenotes

import com.phequals7.muesli.data.entity.DictationResult
import com.phequals7.muesli.data.entity.RecordingSession
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.max

/** Time window options for local Insights (mirrors iOS InsightsRange + 7 days). */
enum class InsightsRange(val label: String) {
    SEVEN_DAYS("7 days"),
    THIRTY_DAYS("30 days"),
    NINETY_DAYS("90 days"),
    TWELVE_MONTHS("12 months"),
    ALL_TIME("All time");

    val usesMonthlyBuckets: Boolean
        get() = this == TWELVE_MONTHS || this == ALL_TIME

    /**
     * Inclusive local start-of-day timestamp for this range, or null for [ALL_TIME].
     * Uses [Calendar] so it remains API 24+ safe without java.time desugaring.
     */
    fun startMs(nowMs: Long, timeZone: TimeZone = TimeZone.getDefault()): Long? {
        val cal = startOfDayCalendar(nowMs, timeZone)
        return when (this) {
            SEVEN_DAYS -> {
                moveByDays(cal, -6)
                cal.timeInMillis
            }
            THIRTY_DAYS -> {
                moveByDays(cal, -29)
                cal.timeInMillis
            }
            NINETY_DAYS -> {
                moveByDays(cal, -89)
                cal.timeInMillis
            }
            TWELVE_MONTHS -> {
                cal.set(Calendar.HOUR_OF_DAY, 12)
                cal.add(Calendar.YEAR, -1)
                normalizeToStartOfDay(cal)
                cal.timeInMillis
            }
            ALL_TIME -> null
        }
    }
}

/** Aggregated word and meeting counts for a single day or month bucket. */
data class DayBucket(
    val dateMs: Long,
    val words: Int = 0,
    val meetings: Int = 0,
)

/**
 * Pure-JVM local insights snapshot computed solely from on-device Room history.
 * No cross-device sync or device breakdown fields.
 */
data class InsightsSnapshot(
    val range: InsightsRange,
    val words: Int,
    val notes: Int,
    val meetings: Int,
    val activeDays: Int,
    val timedNotes: Int,
    val averageWpm: Double?,
    val currentStreak: Int,
    val longestStreak: Int,
    val daily: List<DayBucket>,
    val monthly: List<DayBucket>,
) {
    companion object {
        fun compute(
            dictations: List<DictationResult>,
            sessions: List<RecordingSession>,
            range: InsightsRange = InsightsRange.NINETY_DAYS,
            nowMs: Long = System.currentTimeMillis(),
            timeZone: TimeZone = TimeZone.getDefault(),
        ): InsightsSnapshot {
            val rangeStart = range.startMs(nowMs, timeZone) ?: Long.MIN_VALUE

            // Deduplicate by primary key so refreshed records are never double-counted.
            val uniqueDictations = LinkedHashMap<String, DictationResult>(dictations.size)
            for (result in dictations) {
                uniqueDictations[result.id] = result
            }
            val sessionsById = LinkedHashMap<String, RecordingSession>(sessions.size)
            for (session in sessions) {
                sessionsById[session.id] = session
            }

            val validNotes = uniqueDictations.values.filter { result ->
                if (result.createdAt > nowMs || result.text.isBlank()) return@filter false
                val session = result.sessionID?.let { sessionsById[it] }
                if (session != null) {
                    session.kind != "meeting" &&
                        session.phase != "cancelled" &&
                        session.phase != "failed"
                } else {
                    true
                }
            }

            val countedMeetings = sessionsById.values.filter { session ->
                session.kind == "meeting" &&
                    session.phase != "cancelled" &&
                    session.createdAt <= nowMs
            }

            val completedMeetings = sessionsById.values.filter { session ->
                session.kind == "meeting" &&
                    session.phase == "completed" &&
                    session.createdAt <= nowMs
            }

            val dayWords = LinkedHashMap<LocalDay, Int>()
            val dayMeetings = LinkedHashMap<LocalDay, Int>()
            val allActivityDays = HashSet<LocalDay>()

            var totalWords = 0
            var totalNotes = 0
            var timedWords = 0
            var timedNotes = 0
            var totalTimedMs = 0L

            for (result in validNotes) {
                val day = localDayOf(result.createdAt, timeZone)
                allActivityDays.add(day)
                if (result.createdAt < rangeStart) continue

                val count = wordCount(result.text)
                totalWords += count
                totalNotes += 1
                dayWords[day] = (dayWords[day] ?: 0) + count

                val durationMs = resolveDurationMs(result, sessionsById)
                if (durationMs != null && durationMs > 0L) {
                    totalTimedMs += durationMs
                    timedWords += count
                    timedNotes += 1
                }
            }

            for (meeting in completedMeetings) {
                allActivityDays.add(localDayOf(meeting.createdAt, timeZone))
            }

            var totalMeetings = 0
            for (meeting in countedMeetings) {
                if (meeting.createdAt < rangeStart) continue
                val day = localDayOf(meeting.createdAt, timeZone)
                dayMeetings[day] = (dayMeetings[day] ?: 0) + 1
                totalMeetings += 1
            }

            val activeDayKeys = LinkedHashSet<LocalDay>().apply {
                addAll(dayWords.keys)
                addAll(dayMeetings.keys)
            }
            val sortedActiveDays = activeDayKeys.sorted()

            val dailyBuckets = sortedActiveDays.map { day ->
                DayBucket(
                    dateMs = day.toStartMs(timeZone),
                    words = dayWords[day] ?: 0,
                    meetings = dayMeetings[day] ?: 0,
                )
            }

            val monthlyWords = LinkedHashMap<LocalMonth, Int>()
            val monthlyMeetings = LinkedHashMap<LocalMonth, Int>()
            for (day in sortedActiveDays) {
                val month = LocalMonth(day.year, day.month)
                monthlyWords[month] = (monthlyWords[month] ?: 0) + (dayWords[day] ?: 0)
                monthlyMeetings[month] = (monthlyMeetings[month] ?: 0) + (dayMeetings[day] ?: 0)
            }
            val monthlyBuckets = monthlyWords.keys
                .union(monthlyMeetings.keys)
                .sorted()
                .map { month ->
                    DayBucket(
                        dateMs = month.toStartMs(timeZone),
                        words = monthlyWords[month] ?: 0,
                        meetings = monthlyMeetings[month] ?: 0,
                    )
                }

            val today = localDayOf(nowMs, timeZone)
            val yesterday = today.plusDays(-1, timeZone)
            var currentStreak = 0
            var cursor = when {
                today in allActivityDays -> today
                yesterday in allActivityDays -> yesterday
                else -> null
            }
            while (cursor != null && cursor in allActivityDays) {
                currentStreak += 1
                val prev = cursor.plusDays(-1, timeZone)
                cursor = if (prev in allActivityDays) prev else null
            }

            var longestStreak = 0
            var run = 0
            var previousDay: LocalDay? = null
            for (day in allActivityDays.sorted()) {
                run = if (previousDay != null && previousDay.plusDays(1, timeZone) == day) {
                    run + 1
                } else {
                    1
                }
                longestStreak = max(longestStreak, run)
                previousDay = day
            }

            val averageWpm = if (totalTimedMs > 0L) {
                (timedWords.toDouble() * 60_000.0) / totalTimedMs.toDouble()
            } else {
                null
            }

            return InsightsSnapshot(
                range = range,
                words = totalWords,
                notes = totalNotes,
                meetings = totalMeetings,
                activeDays = sortedActiveDays.size,
                timedNotes = timedNotes,
                averageWpm = averageWpm,
                currentStreak = currentStreak,
                longestStreak = longestStreak,
                daily = dailyBuckets,
                monthly = monthlyBuckets,
            )
        }

        private fun resolveDurationMs(
            result: DictationResult,
            sessionsById: Map<String, RecordingSession>,
        ): Long? {
            if (result.durationMs > 0L) return result.durationMs
            val session = result.sessionID?.let { sessionsById[it] } ?: return null
            val startedAt = session.startedAt ?: return null
            val endedAt = session.endedAt ?: return null
            return if (session.phase == "completed" && endedAt > startedAt) {
                endedAt - startedAt
            } else {
                null
            }
        }
    }
}

private data class LocalDay(
    val year: Int,
    val month: Int, // 0-indexed (Calendar.MONTH)
    val dayOfMonth: Int,
) : Comparable<LocalDay> {
    override fun compareTo(other: LocalDay): Int {
        val y = year.compareTo(other.year)
        if (y != 0) return y
        val m = month.compareTo(other.month)
        if (m != 0) return m
        return dayOfMonth.compareTo(other.dayOfMonth)
    }

    fun plusDays(delta: Int, timeZone: TimeZone): LocalDay {
        val cal = Calendar.getInstance(timeZone).apply {
            clear()
            set(year, month, dayOfMonth, 12, 0, 0)
            add(Calendar.DAY_OF_YEAR, delta)
        }
        return LocalDay(
            year = cal.get(Calendar.YEAR),
            month = cal.get(Calendar.MONTH),
            dayOfMonth = cal.get(Calendar.DAY_OF_MONTH),
        )
    }

    fun toStartMs(timeZone: TimeZone): Long =
        Calendar.getInstance(timeZone).apply {
            clear()
            set(year, month, dayOfMonth, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
}

private data class LocalMonth(
    val year: Int,
    val month: Int, // 0-indexed (Calendar.MONTH)
) : Comparable<LocalMonth> {
    override fun compareTo(other: LocalMonth): Int {
        val y = year.compareTo(other.year)
        if (y != 0) return y
        return month.compareTo(other.month)
    }

    fun toStartMs(timeZone: TimeZone): Long =
        Calendar.getInstance(timeZone).apply {
            clear()
            set(year, month, 1, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
}

internal fun localStartOfDayMs(timeMs: Long, timeZone: TimeZone): Long =
    startOfDayCalendar(timeMs, timeZone).timeInMillis

internal fun localStartOfMonthMs(timeMs: Long, timeZone: TimeZone): Long =
    Calendar.getInstance(timeZone).apply {
        timeInMillis = timeMs
        set(Calendar.DAY_OF_MONTH, 1)
        normalizeToStartOfDay(this)
    }.timeInMillis

private fun localDayOf(timeMs: Long, timeZone: TimeZone): LocalDay {
    val cal = Calendar.getInstance(timeZone).apply { timeInMillis = timeMs }
    return LocalDay(
        year = cal.get(Calendar.YEAR),
        month = cal.get(Calendar.MONTH),
        dayOfMonth = cal.get(Calendar.DAY_OF_MONTH),
    )
}

private fun startOfDayCalendar(timeMs: Long, timeZone: TimeZone): Calendar =
    Calendar.getInstance(timeZone).apply {
        timeInMillis = timeMs
        normalizeToStartOfDay(this)
    }

private fun moveByDays(cal: Calendar, delta: Int) {
    cal.set(Calendar.HOUR_OF_DAY, 12)
    cal.add(Calendar.DAY_OF_YEAR, delta)
    normalizeToStartOfDay(cal)
}

private fun normalizeToStartOfDay(cal: Calendar) {
    cal.set(Calendar.HOUR_OF_DAY, 0)
    cal.set(Calendar.MINUTE, 0)
    cal.set(Calendar.SECOND, 0)
    cal.set(Calendar.MILLISECOND, 0)
}
