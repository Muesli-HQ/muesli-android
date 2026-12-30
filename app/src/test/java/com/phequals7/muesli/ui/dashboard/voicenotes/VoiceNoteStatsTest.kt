package com.phequals7.muesli.ui.dashboard.voicenotes

import com.phequals7.muesli.data.entity.DictationResult
import com.phequals7.muesli.data.entity.RecordingSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class VoiceNoteStatsTest {

    private val dayMs = 86_400_000L
    private val now = 200_000L * dayMs // arbitrary fixed "now" for determinism

    private fun note(text: String, daysAgo: Long, durationMs: Long = 0) = DictationResult(
        text = text,
        createdAt = now - daysAgo * dayMs,
        engineIdentifier = "parakeet-tdt-ctc-110m-en-36000-int8",
        durationMs = durationMs,
    )

    @Test
    fun `streak counts consecutive days ending today`() {
        val stats = computeStats(
            dictations = listOf(note("a", 0), note("b", 1), note("c", 2), note("d", 4)),
            meetings = emptyList(),
            nowMs = now,
        )
        assertEquals(3, stats.streakDays)
    }

    @Test
    fun `streak anchors on yesterday when today has no note`() {
        val stats = computeStats(
            dictations = listOf(note("a", 1), note("b", 2)),
            meetings = emptyList(),
            nowMs = now,
        )
        assertEquals(2, stats.streakDays)
    }

    @Test
    fun `streak is zero when the latest note is older than yesterday`() {
        val stats = computeStats(listOf(note("a", 3), note("b", 4)), emptyList(), now)
        assertEquals(0, stats.streakDays)
    }

    @Test
    fun `wpm uses only timed notes and rounds`() {
        val stats = computeStats(
            dictations = listOf(
                note("one two three four five", 0, durationMs = 30_000), // 5 words in 0.5 min = 10 wpm
                note("untimed words do not count", 0, durationMs = 0),
            ),
            meetings = emptyList(),
            nowMs = now,
        )
        assertEquals(10, stats.wpm)
        assertEquals(10, stats.totalWords)
    }

    @Test
    fun `meeting count only counts meeting sessions`() {
        val stats = computeStats(
            dictations = emptyList(),
            meetings = listOf(
                RecordingSession(kind = "meeting", title = "a"),
                RecordingSession(kind = "quickDictation", title = "b"),
                RecordingSession(kind = "meeting", title = "c"),
            ),
            nowMs = now,
        )
        assertEquals(2, stats.meetingCount)
    }

    @Test
    fun `wordCount handles blank and repeated whitespace`() {
        assertEquals(0, wordCount("   "))
        assertEquals(1, wordCount("hello"))
        assertEquals(3, wordCount("  one   two\tthree  "))
    }

    @Test
    fun `formatWordCount formats magnitudes`() {
        assertEquals("999", formatWordCount(999))
        assertEquals("1,234", formatWordCount(1234))
        assertEquals("12.3k", formatWordCount(12345))
        assertEquals("1.2M", formatWordCount(1_234_567))
    }

    // --- InsightsSnapshot tests ---

    private val utc: TimeZone = TimeZone.getTimeZone("UTC")

    private fun utcTimeMs(year: Int, month: Int, day: Int, hour: Int = 12, minute: Int = 0): Long =
        Calendar.getInstance(utc).apply {
            clear()
            set(year, month - 1, day, hour, minute, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    private fun utcNote(
        text: String,
        createdAt: Long,
        id: String = java.util.UUID.randomUUID().toString(),
        sessionID: String? = null,
        durationMs: Long = 0,
    ) = DictationResult(
        id = id,
        sessionID = sessionID,
        text = text,
        createdAt = createdAt,
        engineIdentifier = "parakeet-tdt-ctc-110m-en-36000-int8",
        durationMs = durationMs,
    )

    private fun utcMeeting(
        createdAt: Long,
        phase: String = "completed",
        kind: String = "meeting",
        id: String = java.util.UUID.randomUUID().toString(),
        startedAt: Long? = null,
        endedAt: Long? = null,
    ) = RecordingSession(
        id = id,
        kind = kind,
        title = "Session",
        createdAt = createdAt,
        phase = phase,
        startedAt = startedAt,
        endedAt = endedAt,
    )

    @Test
    fun `insights filters dictations and meetings by range`() {
        val anchor = utcTimeMs(2026, 6, 15, 18, 0)
        val notes = listOf(
            utcNote("one two", utcTimeMs(2026, 6, 15)),   // today (in 7d)
            utcNote("three", utcTimeMs(2026, 6, 9)),      // 6 days ago (in 7d)
            utcNote("four five", utcTimeMs(2026, 6, 8)),  // 7 days ago (in 30d)
            utcNote("six", utcTimeMs(2026, 5, 1)),        // 45 days ago (in 90d)
            utcNote("seven", utcTimeMs(2026, 1, 10)),     // ~156 days ago (in 12m)
            utcNote("eight nine", utcTimeMs(2024, 1, 1)), // >2 years ago (all time only)
        )
        val meetings = listOf(
            utcMeeting(utcTimeMs(2026, 6, 14)),
            utcMeeting(utcTimeMs(2026, 5, 10)),
            utcMeeting(utcTimeMs(2024, 1, 2)),
        )

        val seven = InsightsSnapshot.compute(notes, meetings, InsightsRange.SEVEN_DAYS, anchor, utc)
        assertEquals(3, seven.words)
        assertEquals(2, seven.notes)
        assertEquals(1, seven.meetings)
        assertEquals(3, seven.activeDays)

        val thirty = InsightsSnapshot.compute(notes, meetings, InsightsRange.THIRTY_DAYS, anchor, utc)
        assertEquals(5, thirty.words)
        assertEquals(3, thirty.notes)
        assertEquals(1, thirty.meetings)

        val ninety = InsightsSnapshot.compute(notes, meetings, InsightsRange.NINETY_DAYS, anchor, utc)
        assertEquals(6, ninety.words)
        assertEquals(4, ninety.notes)
        assertEquals(2, ninety.meetings)

        val twelveMonths = InsightsSnapshot.compute(notes, meetings, InsightsRange.TWELVE_MONTHS, anchor, utc)
        assertEquals(7, twelveMonths.words)
        assertEquals(5, twelveMonths.notes)
        assertEquals(2, twelveMonths.meetings)

        val allTime = InsightsSnapshot.compute(notes, meetings, InsightsRange.ALL_TIME, anchor, utc)
        assertEquals(9, allTime.words)
        assertEquals(6, allTime.notes)
        assertEquals(3, allTime.meetings)
    }

    @Test
    fun `insights streaks combine notes and completed meetings all time`() {
        val anchor = utcTimeMs(2026, 6, 15, 20, 0)
        val notes = listOf(
            // Current streak anchored on yesterday (no activity today): Jun 14 (meeting), Jun 13 (note), Jun 12 (meeting) -> 3
            utcNote("yesterday-minus-one", utcTimeMs(2026, 6, 13)),
            // Older all-time longest streak outside 7-day window: May 1..5 -> 5
            utcNote("d1", utcTimeMs(2026, 5, 1)),
            utcNote("d3", utcTimeMs(2026, 5, 3)),
            utcNote("d5", utcTimeMs(2026, 5, 5)),
        )
        val meetings = listOf(
            utcMeeting(utcTimeMs(2026, 6, 14), phase = "completed"),
            utcMeeting(utcTimeMs(2026, 6, 12), phase = "completed"),
            // Cancelled and recording meetings must not extend streaks
            utcMeeting(utcTimeMs(2026, 6, 11), phase = "cancelled"),
            utcMeeting(utcTimeMs(2026, 6, 10), phase = "recording"),
            utcMeeting(utcTimeMs(2026, 5, 2), phase = "completed"),
            utcMeeting(utcTimeMs(2026, 5, 4), phase = "completed"),
        )

        val snap = InsightsSnapshot.compute(notes, meetings, InsightsRange.SEVEN_DAYS, anchor, utc)
        assertEquals(3, snap.currentStreak)
        assertEquals(5, snap.longestStreak)
    }

    @Test
    fun `insights excludes cancelled meetings and non-meeting sessions from meeting count`() {
        val anchor = utcTimeMs(2026, 6, 15, 12, 0)
        val sessions = listOf(
            utcMeeting(utcTimeMs(2026, 6, 15), phase = "completed"),
            utcMeeting(utcTimeMs(2026, 6, 14), phase = "recording"),
            utcMeeting(utcTimeMs(2026, 6, 13), phase = "cancelled"),
            utcMeeting(utcTimeMs(2026, 6, 12), phase = "completed", kind = "quickDictation"),
        )
        val snap = InsightsSnapshot.compute(emptyList(), sessions, InsightsRange.THIRTY_DAYS, anchor, utc)
        assertEquals(2, snap.meetings)
        assertEquals(2, snap.activeDays)
        assertEquals(1, snap.currentStreak)
    }

    @Test
    fun `insights aggregates daily and monthly buckets accurately`() {
        val anchor = utcTimeMs(2026, 6, 15, 12, 0)
        val notes = listOf(
            utcNote("alpha beta", utcTimeMs(2026, 5, 2)),
            utcNote("gamma", utcTimeMs(2026, 5, 20)),
            utcNote("delta epsilon zeta", utcTimeMs(2026, 6, 15)),
        )
        val meetings = listOf(
            utcMeeting(utcTimeMs(2026, 5, 20)),
            utcMeeting(utcTimeMs(2026, 6, 10)),
        )

        val snap = InsightsSnapshot.compute(notes, meetings, InsightsRange.ALL_TIME, anchor, utc)
        assertEquals(4, snap.daily.size)
        assertEquals(2, snap.monthly.size)

        // May 2026: 2 + 1 = 3 words, 1 meeting
        assertEquals(utcTimeMs(2026, 5, 1, 0, 0), snap.monthly[0].dateMs)
        assertEquals(3, snap.monthly[0].words)
        assertEquals(1, snap.monthly[0].meetings)

        // June 2026: 3 words, 1 meeting
        assertEquals(utcTimeMs(2026, 6, 1, 0, 0), snap.monthly[1].dateMs)
        assertEquals(3, snap.monthly[1].words)
        assertEquals(1, snap.monthly[1].meetings)
    }

    @Test
    fun `insights calculates wpm using timed notes and session duration fallback`() {
        val anchor = utcTimeMs(2026, 6, 15, 12, 0)
        val completedSession = RecordingSession(
            id = "sess-timed",
            kind = "quickDictation",
            title = "Note",
            createdAt = utcTimeMs(2026, 6, 15),
            startedAt = 1_000L,
            endedAt = 61_000L, // 60 seconds
            phase = "completed",
        )
        val notes = listOf(
            // 10 words in 30s (direct durationMs)
            utcNote("1 2 3 4 5 6 7 8 9 10", utcTimeMs(2026, 6, 15), durationMs = 30_000L),
            // 20 words in 60s (fallback to completed session)
            utcNote(
                text = (1..20).joinToString(" "),
                createdAt = utcTimeMs(2026, 6, 15),
                sessionID = "sess-timed",
                durationMs = 0L,
            ),
            // Untimed note excluded from WPM
            utcNote("ignored untimed words", utcTimeMs(2026, 6, 15), durationMs = 0L),
        )

        val snap = InsightsSnapshot.compute(notes, listOf(completedSession), InsightsRange.THIRTY_DAYS, anchor, utc)
        assertEquals(2, snap.timedNotes)
        assertEquals(33, snap.words)
        assertNotNull(snap.averageWpm)
        // 30 timed words in 90 seconds = 20.0 WPM
        assertEquals(20.0, snap.averageWpm!!, 0.001)

        val untimedOnly = InsightsSnapshot.compute(
            listOf(utcNote("hello world", utcTimeMs(2026, 6, 15), durationMs = 0L)),
            emptyList(),
            InsightsRange.THIRTY_DAYS,
            anchor,
            utc,
        )
        assertEquals(0, untimedOnly.timedNotes)
        assertNull(untimedOnly.averageWpm)
    }

    @Test
    fun `insights ignores blank future duplicate and meeting-linked dictations`() {
        val anchor = utcTimeMs(2026, 6, 15, 12, 0)
        val meeting = utcMeeting(utcTimeMs(2026, 6, 15), id = "m1", phase = "completed")
        val notes = listOf(
            utcNote("dup first", utcTimeMs(2026, 6, 15), id = "same-id"),
            utcNote("dup second wins", utcTimeMs(2026, 6, 15), id = "same-id"),
            utcNote("   ", utcTimeMs(2026, 6, 15)),
            utcNote("future words", utcTimeMs(2026, 6, 16)),
            utcNote("meeting transcript", utcTimeMs(2026, 6, 15), sessionID = "m1"),
        )

        val snap = InsightsSnapshot.compute(notes, listOf(meeting), InsightsRange.SEVEN_DAYS, anchor, utc)
        assertEquals(1, snap.notes)
        assertEquals(3, snap.words)
        assertEquals(1, snap.meetings)
    }

    @Test
    fun `insights handles spring-forward DST boundary without dropping streak`() {
        val la = TimeZone.getTimeZone("America/Los_Angeles")
        val anchor = Calendar.getInstance(la).apply {
            clear()
            set(2026, Calendar.MARCH, 9, 10, 0, 0)
        }.timeInMillis
        val march8 = Calendar.getInstance(la).apply {
            clear()
            set(2026, Calendar.MARCH, 8, 22, 0, 0) // 23-hour DST spring-forward day
        }.timeInMillis
        val march7 = Calendar.getInstance(la).apply {
            clear()
            set(2026, Calendar.MARCH, 7, 23, 0, 0)
        }.timeInMillis

        val snap = InsightsSnapshot.compute(
            listOf(utcNote("a", anchor), utcNote("b", march8), utcNote("c", march7)),
            emptyList(),
            InsightsRange.SEVEN_DAYS,
            anchor,
            la,
        )
        assertEquals(3, snap.currentStreak)
        assertEquals(3, snap.longestStreak)
    }
}
