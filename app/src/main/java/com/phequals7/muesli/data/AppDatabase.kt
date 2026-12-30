package com.phequals7.muesli.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.phequals7.muesli.data.dao.CustomWordDao
import com.phequals7.muesli.data.dao.DictationResultDao
import com.phequals7.muesli.data.dao.RecordingSessionDao
import com.phequals7.muesli.data.dao.TranscriptDao
import com.phequals7.muesli.data.entity.CustomWord
import com.phequals7.muesli.data.entity.DictationResult
import com.phequals7.muesli.data.entity.RecordingSession
import com.phequals7.muesli.data.entity.Transcript

@Database(
    entities = [
        CustomWord::class,
        DictationResult::class,
        RecordingSession::class,
        Transcript::class
    ],
    version = 5,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun customWordDao(): CustomWordDao
    abstract fun dictationResultDao(): DictationResultDao
    abstract fun recordingSessionDao(): RecordingSessionDao
    abstract fun transcriptDao(): TranscriptDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        /** Adds DictationResult.durationMs (keeps existing rows). */
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE dictation_results ADD COLUMN durationMs INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** Adds RecordingSession.templateId + manualNotes for meeting notes. */
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE recording_sessions ADD COLUMN templateId TEXT NOT NULL DEFAULT 'general'")
                db.execSQL("ALTER TABLE recording_sessions ADD COLUMN manualNotes TEXT NOT NULL DEFAULT ''")
            }
        }

        /** Adds RecordingSession.summaryText + summaryState for AI summaries. */
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE recording_sessions ADD COLUMN summaryText TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE recording_sessions ADD COLUMN summaryState TEXT NOT NULL DEFAULT 'notStarted'")
            }
        }

        /**
         * Phase 2 Wave 2A schema parity (no cross-device sync columns):
         * - Transcript: speaker transcript, diarization state, summary fields, updatedAt
         * - RecordingSession: audio retention flag, long-form/notepad/checkpoint metadata, source, updatedAt
         * - DictationResult: source
         * - CustomWord: kind + aliasesJson (prepares Phase 3 Vocabulary)
         * Plus backfills for summaries, keepsAudioRecording, and updatedAt.
         */
        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Transcript columns
                db.execSQL("ALTER TABLE transcripts ADD COLUMN speakerTranscript TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE transcripts ADD COLUMN diarizationState TEXT NOT NULL DEFAULT 'notStarted'")
                db.execSQL("ALTER TABLE transcripts ADD COLUMN summaryText TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE transcripts ADD COLUMN summaryState TEXT NOT NULL DEFAULT 'notStarted'")
                db.execSQL("ALTER TABLE transcripts ADD COLUMN summaryErrorMessage TEXT")
                db.execSQL("ALTER TABLE transcripts ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0")

                // RecordingSession columns
                db.execSQL("ALTER TABLE recording_sessions ADD COLUMN keepsAudioRecording INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE recording_sessions ADD COLUMN isLongForm INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE recording_sessions ADD COLUMN startedAsNotepad INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE recording_sessions ADD COLUMN scratchpadText TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE recording_sessions ADD COLUMN checkpointDir TEXT")
                db.execSQL("ALTER TABLE recording_sessions ADD COLUMN source TEXT NOT NULL DEFAULT 'app'")
                db.execSQL("ALTER TABLE recording_sessions ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0")

                // DictationResult columns
                db.execSQL("ALTER TABLE dictation_results ADD COLUMN source TEXT NOT NULL DEFAULT 'app'")

                // CustomWord columns (Phase 3 Vocabulary prep)
                db.execSQL("ALTER TABLE custom_words ADD COLUMN kind TEXT NOT NULL DEFAULT 'vocabulary'")
                db.execSQL("ALTER TABLE custom_words ADD COLUMN aliasesJson TEXT NOT NULL DEFAULT '[]'")

                // Backfill existing summaries from recording_sessions onto matching transcripts rows
                db.execSQL(
                    """UPDATE transcripts SET
                         summaryText = COALESCE((SELECT s.summaryText FROM recording_sessions s WHERE s.id = transcripts.sessionID LIMIT 1), ''),
                         summaryState = COALESCE((SELECT s.summaryState FROM recording_sessions s WHERE s.id = transcripts.sessionID LIMIT 1), 'notStarted')"""
                )

                // Backfill keepsAudioRecording
                db.execSQL("UPDATE recording_sessions SET keepsAudioRecording = 1 WHERE audioFileName IS NOT NULL")

                // Backfill updatedAt
                db.execSQL("UPDATE recording_sessions SET updatedAt = COALESCE(endedAt, createdAt) WHERE updatedAt = 0")
                db.execSQL("UPDATE transcripts SET updatedAt = createdAt WHERE updatedAt = 0")
            }
        }

        /** Exposed for migration tests. */
        internal val MIGRATIONS = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "muesli_database"
                )
                .addMigrations(*MIGRATIONS)
                .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
