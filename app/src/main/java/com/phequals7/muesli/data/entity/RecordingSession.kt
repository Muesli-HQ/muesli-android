package com.phequals7.muesli.data.entity

import androidx.room.Entity
import androidx.room.PrimaryKey
import java.util.UUID

@Entity(tableName = "recording_sessions")
data class RecordingSession(
    @PrimaryKey
    val id: String = UUID.randomUUID().toString(),
    val requestID: String? = null,
    val kind: String, // "quickDictation", "keyboardDictation", "meeting"
    val title: String,
    val createdAt: Long = System.currentTimeMillis(),
    val startedAt: Long? = null,
    val endedAt: Long? = null,
    val phase: String = "recording", // "recording", "transcribing", "completed", "failed", "cancelled"
    val audioFileName: String? = null,
    val transcriptID: String? = null,
    val engineIdentifier: String? = null,
    val errorMessage: String? = null,
    /** MeetingTemplatePreset id (general, oneOnOne, standup, ...). */
    val templateId: String = "general",
    /** Free-form notes written by the user during/after the meeting. */
    val manualNotes: String = "",
    /** AI-generated structured notes (or failure notes when generation fails). */
    val summaryText: String = "",
    /** "notStarted", "generating", "completed", "failed", "unavailable". */
    val summaryState: String = "notStarted",
    /** True when the underlying audio file is retained on disk. */
    val keepsAudioRecording: Boolean = false,
    /** True when the recording used long-form / checkpointed capture. */
    val isLongForm: Boolean = false,
    /** True when the session started from the notepad flow. */
    val startedAsNotepad: Boolean = false,
    /** In-progress scratchpad notes captured during recording. */
    val scratchpadText: String = "",
    /** Optional directory holding long-form audio/transcript checkpoints. */
    val checkpointDir: String? = null,
    /** Capture source ("app", "keyboard", "bubble", ...). */
    val source: String = "app",
    val updatedAt: Long = 0L
)
