package com.phequals7.muesli.voicenotes

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

class NotepadDocumentComposerTest {

    @Test
    fun `appending to empty document returns trimmed segment`() {
        assertEquals("Hello world", NotepadDocumentComposer.appending("  Hello world \n", ""))
        assertEquals("Hello world", NotepadDocumentComposer.appending("Hello world", "   \n  "))
    }

    @Test
    fun `appending blank segment leaves document unchanged`() {
        val existing = "Existing note."
        assertEquals(existing, NotepadDocumentComposer.appending("", existing))
        assertEquals(existing, NotepadDocumentComposer.appending("   \n\t ", existing))
    }

    @Test
    fun `appending inserts single space only when document lacks trailing whitespace`() {
        assertEquals(
            "First sentence. Second sentence.",
            NotepadDocumentComposer.appending("Second sentence.", "First sentence."),
        )
        assertEquals(
            "First sentence. Second sentence.",
            NotepadDocumentComposer.appending("Second sentence.", "First sentence. "),
        )
        assertEquals(
            "First line\nSecond line",
            NotepadDocumentComposer.appending("Second line", "First line\n"),
        )
    }

    @Test
    fun `appending guards against duplicate suffix`() {
        assertEquals(
            "Buy milk and eggs",
            NotepadDocumentComposer.appending("and eggs", "Buy milk and eggs"),
        )
        assertEquals(
            "Buy milk and eggs  ",
            NotepadDocumentComposer.appending("  and eggs ", "Buy milk and eggs  "),
        )
    }

    @Test
    fun `appending replaces document when segment extends trimmed document as prefix`() {
        assertEquals(
            "Meeting notes for Monday morning",
            NotepadDocumentComposer.appending("Meeting notes for Monday morning", "Meeting notes"),
        )
        assertEquals(
            "Meeting notes for Monday morning",
            NotepadDocumentComposer.appending("  Meeting notes for Monday morning ", "  Meeting notes  "),
        )
    }

    @Test
    fun `title truncates lines longer than 28 chars with ellipsis`() {
        val longLine = "123456789012345678901234567890"
        val title = NotepadDocumentComposer.title(longLine, fallbackDateMs = 0L, locale = Locale.US)
        assertEquals("1234567890123456789012345678\u2026", title)

        val exact = "1234567890123456789012345678"
        assertEquals(exact, NotepadDocumentComposer.title(exact, fallbackDateMs = 0L, locale = Locale.US))

        val trailingSpaceAtLimit = "123456789012345678901234567 extra"
        assertEquals("123456789012345678901234567\u2026", NotepadDocumentComposer.title(trailingSpaceAtLimit, 0L, Locale.US))
    }

    @Test
    fun `title uses first non-empty line in multi-line document`() {
        val doc = "\n   \nFirst real line\nSecond line\nThird line"
        assertEquals("First real line", NotepadDocumentComposer.title(doc, fallbackDateMs = 0L, locale = Locale.US))
    }

    @Test
    fun `title falls back to short formatted date when document is blank`() {
        val cal = Calendar.getInstance(TimeZone.getDefault(), Locale.US).apply {
            set(2026, Calendar.DECEMBER, 31, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        assertEquals("31 Dec", NotepadDocumentComposer.title("   \n  ", cal.timeInMillis, Locale.US))
        assertEquals("31 Dec", NotepadDocumentComposer.title("", cal.timeInMillis, Locale.US))
    }
}
