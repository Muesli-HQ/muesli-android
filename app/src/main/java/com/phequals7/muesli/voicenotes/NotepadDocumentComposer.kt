package com.phequals7.muesli.voicenotes

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Pure text-composition helpers for the Notepad voice+typing editor.
 * Ported 1:1 from muesli-ios `LongVoiceNoteView.swift` (`NotepadDocumentComposer`).
 */
object NotepadDocumentComposer {
    const val MAX_TITLE_LENGTH = 28

    /**
     * Appends a dictated [segment] to an existing [document] without duplicating
     * trailing text or losing typed whitespace.
     */
    fun appending(segment: String, document: String): String {
        val trimmedSegment = segment.trim()
        if (trimmedSegment.isEmpty()) return document

        val trimmedDocument = document.trim()
        if (trimmedDocument.isEmpty()) return trimmedSegment
        if (trimmedDocument.endsWith(trimmedSegment)) return document
        if (trimmedSegment.startsWith(trimmedDocument)) return trimmedSegment

        val separator = if (document.lastOrNull()?.isWhitespace() == true) "" else " "
        return document + separator + trimmedSegment
    }

    /**
     * Derives the navigation-bar title from the first non-empty line of [document],
     * capped at [MAX_TITLE_LENGTH] characters plus `…`, or falls back to a short date
     * (e.g. `31 Dec`).
     */
    fun title(
        document: String,
        fallbackDateMs: Long,
        locale: Locale = Locale.getDefault(),
    ): String {
        val firstLine = document
            .lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            .orEmpty()

        if (firstLine.isNotEmpty()) {
            return if (firstLine.length > MAX_TITLE_LENGTH) {
                firstLine.take(MAX_TITLE_LENGTH).trimEnd() + "\u2026"
            } else {
                firstLine
            }
        }
        return SimpleDateFormat("d MMM", locale).format(Date(fallbackDateMs))
    }
}
