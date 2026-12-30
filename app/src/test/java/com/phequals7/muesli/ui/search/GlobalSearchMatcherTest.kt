package com.phequals7.muesli.ui.search

import com.phequals7.muesli.data.entity.DictationResult
import com.phequals7.muesli.data.entity.RecordingSession
import com.phequals7.muesli.data.entity.Transcript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlobalSearchMatcherTest {

    @Test
    fun emptyAndWhitespaceQueriesReturnEmpty() {
        val dictations = listOf(
            DictationResult(
                id = "d1",
                text = "Hello world",
                createdAt = 1000L,
                engineIdentifier = "parakeet",
            )
        )
        assertTrue(GlobalSearchMatcher.search("", dictations, emptyList(), emptyList()).isEmpty())
        assertTrue(GlobalSearchMatcher.search("   \n\t  ", dictations, emptyList(), emptyList()).isEmpty())
    }

    @Test
    fun matchesCaseAndDiacriticInsensitively() {
        val dictations = listOf(
            DictationResult(
                id = "d1",
                text = "Met at the café to review my résumé.",
                createdAt = 2000L,
                engineIdentifier = "parakeet",
            ),
            DictationResult(
                id = "d2",
                text = "Decomposed cafe\u0301 notes about architecture.",
                createdAt = 3000L,
                engineIdentifier = "parakeet",
            ),
        )

        val cafeMatches = GlobalSearchMatcher.search("CAFE", dictations, emptyList(), emptyList())
        assertEquals(2, cafeMatches.size)
        assertEquals("d2", cafeMatches[0].resultId)
        assertEquals("d1", cafeMatches[1].resultId)
        // Preserves original casing and diacritics in excerpt
        assertTrue(cafeMatches[1].excerpt.contains("café"))

        val resumeMatches = GlobalSearchMatcher.search("resume", dictations, emptyList(), emptyList())
        assertEquals(1, resumeMatches.size)
        assertEquals("d1", resumeMatches[0].resultId)
        assertTrue(resumeMatches[0].excerpt.contains("résumé"))
    }

    @Test
    fun excerptWindowsAroundMatchWithEllipsesWhenTrimmed() {
        val prefix = "a".repeat(60)
        val suffix = "b".repeat(200)
        val body = "${prefix}TARGET${suffix}"
        val dictations = listOf(
            DictationResult(
                id = "d1",
                text = body,
                createdAt = 1000L,
                engineIdentifier = "parakeet",
            )
        )

        val matches = GlobalSearchMatcher.search("target", dictations, emptyList(), emptyList())
        assertEquals(1, matches.size)
        val excerpt = matches[0].excerpt
        assertTrue("Expected leading ellipsis: $excerpt", excerpt.startsWith("…"))
        assertTrue("Expected trailing ellipsis: $excerpt", excerpt.endsWith("…"))

        val inner = excerpt.removePrefix("…").removeSuffix("…")
        // 36 chars before match start + 144 chars from match start = 180 chars
        assertEquals(180, inner.length)
        assertTrue(inner.startsWith("a".repeat(36) + "TARGET"))

        // Short text should not have any ellipsis
        val shortMatch = GlobalSearchMatcher.search(
            "brief",
            listOf(DictationResult(id = "d2", text = "A brief note.", createdAt = 2000L, engineIdentifier = "p")),
            emptyList(),
            emptyList(),
        ).single()
        assertFalse(shortMatch.excerpt.contains("…"))
        assertEquals("A brief note.", shortMatch.excerpt)
    }

    @Test
    fun matchesMeetingAcrossNotesSummaryTranscriptAndSpeakers() {
        val sNotes = RecordingSession(
            id = "m1",
            kind = "meeting",
            title = "Weekly Sync",
            createdAt = 1000L,
            phase = "completed",
            manualNotes = "Action item: check quarterly budget.",
        )
        val sSummary = RecordingSession(
            id = "m2",
            kind = "meeting",
            title = "Product Review",
            createdAt = 2000L,
            phase = "completed",
        )
        val sTranscript = RecordingSession(
            id = "m3",
            kind = "meeting",
            title = "Design Critique",
            createdAt = 3000L,
            phase = "completed",
        )
        val sSpeaker = RecordingSession(
            id = "m4",
            kind = "meeting",
            title = "Architecture",
            createdAt = 4000L,
            phase = "completed",
        )

        val transcripts = listOf(
            Transcript(
                sessionID = "m2",
                text = "General discussion",
                engineIdentifier = "p",
                summaryText = "Summary mentions budget approval.",
            ),
            Transcript(
                sessionID = "m3",
                text = "Full transcript includes budget details.",
                engineIdentifier = "p",
            ),
            Transcript(
                sessionID = "m4",
                text = "Intro only",
                engineIdentifier = "p",
                speakerTranscript = "Speaker 2: Let's finalize the budget next week.",
            ),
        )

        val matches = GlobalSearchMatcher.search(
            query = "budget",
            dictations = emptyList(),
            sessions = listOf(sNotes, sSummary, sTranscript, sSpeaker),
            transcripts = transcripts,
        )

        assertEquals(listOf("m4", "m3", "m2", "m1"), matches.map { it.sessionId })
        assertTrue(matches.all { it.kind == "Meeting" })
        assertTrue(matches.all { it.resultId == null })
    }

    @Test
    fun sortsNewestFirstAndClassifiesKindsCorrectly() {
        val keyboardSession = RecordingSession(
            id = "sk",
            kind = "keyboardDictation",
            title = "",
            createdAt = 1000L,
            phase = "completed",
        )
        val voiceSession = RecordingSession(
            id = "sv",
            kind = "quickDictation",
            title = "Grocery Reminder",
            createdAt = 3000L,
            phase = "completed",
        )
        val meetingSession = RecordingSession(
            id = "sm",
            kind = "meeting",
            title = "Alpha Planning",
            createdAt = 2000L,
            phase = "completed",
        )
        val cancelledSession = RecordingSession(
            id = "sc",
            kind = "meeting",
            title = "Alpha Cancelled",
            createdAt = 5000L,
            phase = "cancelled",
        )

        val dictations = listOf(
            DictationResult(
                id = "dk",
                sessionID = "sk",
                text = "alpha from keyboard",
                createdAt = 1000L,
                engineIdentifier = "p",
                source = "keyboard",
            ),
            DictationResult(
                id = "dv",
                sessionID = "sv",
                text = "alpha voice note",
                createdAt = 3000L,
                engineIdentifier = "p",
                source = "app",
            ),
            DictationResult(
                id = "dc",
                sessionID = "sc",
                text = "alpha cancelled result",
                createdAt = 5000L,
                engineIdentifier = "p",
                source = "app",
            ),
        )

        val matches = GlobalSearchMatcher.search(
            query = "alpha",
            dictations = dictations,
            sessions = listOf(keyboardSession, voiceSession, meetingSession, cancelledSession),
            transcripts = emptyList(),
        )

        assertEquals(3, matches.size)
        // Newest-first: voice (3000) -> meeting (2000) -> keyboard dictation (1000)
        assertEquals("Voice Note", matches[0].kind)
        assertEquals("Grocery Reminder", matches[0].title)
        assertEquals("dv", matches[0].resultId)

        assertEquals("Meeting", matches[1].kind)
        assertEquals("Alpha Planning", matches[1].title)
        assertEquals("sm", matches[1].sessionId)

        assertEquals("Dictation", matches[2].kind)
        assertEquals("Dictation", matches[2].title)
        assertEquals("dk", matches[2].resultId)
    }

    @Test
    fun notepadSessionOverridesOriginalDictationAndDeletedResultsAreSkipped() {
        val notepadSession = RecordingSession(
            id = "sn",
            kind = "quickDictation",
            title = "Notepad",
            createdAt = 1000L,
            phase = "completed",
            startedAsNotepad = true,
            scratchpadText = "Updated content",
        )
        val deletedSession = RecordingSession(
            id = "sd",
            kind = "quickDictation",
            title = "Old Note",
            createdAt = 2000L,
            phase = "completed",
            manualNotes = "hidden keyword",
        )

        val dictations = listOf(
            DictationResult(
                id = "dn",
                sessionID = "sn",
                text = "Original obsolete text",
                createdAt = 1000L,
                engineIdentifier = "p",
            )
        )

        // Original text superseded by scratchpadText
        assertTrue(
            GlobalSearchMatcher.search("obsolete", dictations, listOf(notepadSession), emptyList()).isEmpty()
        )
        assertEquals(
            1,
            GlobalSearchMatcher.search("updated", dictations, listOf(notepadSession), emptyList()).size,
        )

        // Deleted result session IDs are not resurrected as standalone session matches
        assertTrue(
            GlobalSearchMatcher.search(
                query = "hidden",
                dictations = emptyList(),
                sessions = listOf(deletedSession),
                transcripts = emptyList(),
                deletedResultSessionIds = setOf("sd"),
            ).isEmpty()
        )
    }
}
