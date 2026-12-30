package com.phequals7.muesli.data.entity

import androidx.room.Entity
import androidx.room.PrimaryKey
import java.util.UUID

@Entity(tableName = "transcripts")
data class Transcript(
    @PrimaryKey
    val id: String = UUID.randomUUID().toString(),
    val sessionID: String,
    val text: String,
    val createdAt: Long = System.currentTimeMillis(),
    val engineIdentifier: String,
    val speakerTranscript: String = "",
    val diarizationState: String = "notStarted",
    val summaryText: String = "",
    val summaryState: String = "notStarted",
    val summaryErrorMessage: String? = null,
    val updatedAt: Long = 0L
)
