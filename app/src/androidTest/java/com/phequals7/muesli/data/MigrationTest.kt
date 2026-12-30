package com.phequals7.muesli.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Hand-builds historical database shapes (v1 and v4), runs migrations to the
 * current version via the real [AppDatabase] open path, and asserts existing
 * data survives with new columns defaulted and backfilled.
 */
@RunWith(AndroidJUnit4::class)
class MigrationTest {

    private val dbName = "migration-test.db"
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(dbName)
    }

    @After
    fun tearDown() {
        context.deleteDatabase(dbName)
    }

    private fun createV1Database() {
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(dbName), null).use { db ->
            db.execSQL(
                """CREATE TABLE dictation_results (
                     id TEXT NOT NULL PRIMARY KEY,
                     requestID TEXT NOT NULL,
                     sessionID TEXT,
                     text TEXT NOT NULL,
                     createdAt INTEGER NOT NULL,
                     engineIdentifier TEXT NOT NULL
                   )"""
            )
            db.execSQL(
                """CREATE TABLE recording_sessions (
                     id TEXT NOT NULL PRIMARY KEY,
                     requestID TEXT,
                     kind TEXT NOT NULL,
                     title TEXT NOT NULL,
                     createdAt INTEGER NOT NULL,
                     startedAt INTEGER,
                     endedAt INTEGER,
                     phase TEXT NOT NULL,
                     audioFileName TEXT,
                     transcriptID TEXT,
                     engineIdentifier TEXT,
                     errorMessage TEXT
                   )"""
            )
            db.execSQL(
                """CREATE TABLE transcripts (
                     id TEXT NOT NULL PRIMARY KEY,
                     sessionID TEXT NOT NULL,
                     text TEXT NOT NULL,
                     createdAt INTEGER NOT NULL,
                     engineIdentifier TEXT NOT NULL
                   )"""
            )
            db.execSQL(
                """CREATE TABLE custom_words (
                     id TEXT NOT NULL PRIMARY KEY,
                     word TEXT NOT NULL,
                     replacement TEXT,
                     matchingThreshold REAL NOT NULL,
                     createdAt INTEGER NOT NULL,
                     isEnabled INTEGER NOT NULL
                   )"""
            )
            db.execSQL("INSERT INTO dictation_results VALUES ('d1','r1',NULL,'hello from v1',1700000000000,'parakeet')")
            db.execSQL("INSERT INTO recording_sessions VALUES ('s1',NULL,'meeting','v1 meeting',1700000000000,NULL,NULL,'completed',NULL,NULL,'parakeet',NULL)")
            db.execSQL("INSERT INTO transcripts VALUES ('t1','s1','hello transcript',1700000001000,'parakeet')")
            db.execSQL("INSERT INTO custom_words VALUES ('w1','Muesli','Muesli',0.85,1700000002000,1)")
            // Without this Room sees user_version=0, treats the DB as fresh,
            // and fails schema validation instead of running migrations.
            db.version = 1
        }
    }

    private fun createV4Database() {
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(dbName), null).use { db ->
            db.execSQL(
                """CREATE TABLE dictation_results (
                     id TEXT NOT NULL PRIMARY KEY,
                     requestID TEXT NOT NULL,
                     sessionID TEXT,
                     text TEXT NOT NULL,
                     createdAt INTEGER NOT NULL,
                     engineIdentifier TEXT NOT NULL,
                     durationMs INTEGER NOT NULL
                   )"""
            )
            db.execSQL(
                """CREATE TABLE recording_sessions (
                     id TEXT NOT NULL PRIMARY KEY,
                     requestID TEXT,
                     kind TEXT NOT NULL,
                     title TEXT NOT NULL,
                     createdAt INTEGER NOT NULL,
                     startedAt INTEGER,
                     endedAt INTEGER,
                     phase TEXT NOT NULL,
                     audioFileName TEXT,
                     transcriptID TEXT,
                     engineIdentifier TEXT,
                     errorMessage TEXT,
                     templateId TEXT NOT NULL,
                     manualNotes TEXT NOT NULL,
                     summaryText TEXT NOT NULL,
                     summaryState TEXT NOT NULL
                   )"""
            )
            db.execSQL(
                """CREATE TABLE transcripts (
                     id TEXT NOT NULL PRIMARY KEY,
                     sessionID TEXT NOT NULL,
                     text TEXT NOT NULL,
                     createdAt INTEGER NOT NULL,
                     engineIdentifier TEXT NOT NULL
                   )"""
            )
            db.execSQL(
                """CREATE TABLE custom_words (
                     id TEXT NOT NULL PRIMARY KEY,
                     word TEXT NOT NULL,
                     replacement TEXT,
                     matchingThreshold REAL NOT NULL,
                     createdAt INTEGER NOT NULL,
                     isEnabled INTEGER NOT NULL
                   )"""
            )
            db.execSQL("INSERT INTO dictation_results VALUES ('d1','r1','s1','latest dictation',1700000050000,'parakeet-v3',3500)")
            db.execSQL("INSERT INTO dictation_results VALUES ('d0','r0',NULL,'older dictation',1700000010000,'parakeet-v3',1200)")
            db.execSQL("INSERT INTO recording_sessions VALUES ('s1','r1','meeting','with audio and summary',1700000000000,1700000001000,1700000060000,'completed','meeting.wav','t1','parakeet-v3',NULL,'standup','notes','AI recap','completed')")
            db.execSQL("INSERT INTO recording_sessions VALUES ('s2',NULL,'quickDictation','text only',1700000010000,NULL,NULL,'completed',NULL,NULL,'parakeet-v3',NULL,'general','','','notStarted')")
            db.execSQL("INSERT INTO transcripts VALUES ('t1','s1','meeting body',1700000005000,'parakeet-v3')")
            db.execSQL("INSERT INTO transcripts VALUES ('t2','missing-session','orphan body',1700000006000,'parakeet-v3')")
            db.execSQL("INSERT INTO custom_words VALUES ('w1','Kubernetes','Kubernetes',0.85,1700000002000,1)")
            db.version = 4
        }
    }

    @Test
    fun migrate1ToLatest_preservesDataAndAddsColumns() {
        createV1Database()

        val db = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(*AppDatabase.MIGRATIONS)
            .build()

        // Opening the DB forces the migration chain v1 -> v5.
        runBlocking {
            val results = db.dictationResultDao().getAllResults()
            assertEquals(1, results.size)
            assertEquals("hello from v1", results[0].text)
            assertEquals(0L, results[0].durationMs) // MIGRATION_1_2 default
            assertEquals("app", results[0].source) // MIGRATION_4_5 default

            val session = db.recordingSessionDao().getSessionById("s1")
            assertNotNull(session)
            assertEquals("v1 meeting", session!!.title)
            assertEquals("general", session.templateId) // MIGRATION_2_3 default
            assertEquals("", session.manualNotes)
            assertEquals("", session.summaryText) // MIGRATION_3_4 default
            assertEquals("notStarted", session.summaryState)
            assertFalse(session.keepsAudioRecording) // MIGRATION_4_5 (audioFileName is NULL)
            assertFalse(session.isLongForm)
            assertFalse(session.startedAsNotepad)
            assertEquals("", session.scratchpadText)
            assertNull(session.checkpointDir)
            assertEquals("app", session.source)
            assertEquals(1700000000000L, session.updatedAt) // backfilled from createdAt

            val transcript = db.transcriptDao().getTranscriptForSession("s1")
            assertNotNull(transcript)
            assertEquals("hello transcript", transcript!!.text)
            assertEquals("", transcript.speakerTranscript)
            assertEquals("notStarted", transcript.diarizationState)
            assertEquals("", transcript.summaryText)
            assertEquals("notStarted", transcript.summaryState)
            assertNull(transcript.summaryErrorMessage)
            assertEquals(1700000001000L, transcript.updatedAt) // backfilled from createdAt

            val words = db.customWordDao().getAllCustomWords()
            assertEquals(1, words.size)
            assertEquals("vocabulary", words[0].kind)
            assertEquals("[]", words[0].aliasesJson)
        }

        db.close()
    }

    @Test
    fun migrate4To5_backfillsSummariesAudioFlagAndDefaults() {
        createV4Database()

        val db = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(*AppDatabase.MIGRATIONS)
            .build()

        runBlocking {
            // Transcript summary + updatedAt backfill
            val t1 = db.transcriptDao().getTranscriptForSession("s1")
            assertNotNull(t1)
            assertEquals("AI recap", t1!!.summaryText)
            assertEquals("completed", t1.summaryState)
            assertEquals("", t1.speakerTranscript)
            assertEquals("notStarted", t1.diarizationState)
            assertNull(t1.summaryErrorMessage)
            assertEquals(1700000005000L, t1.updatedAt)

            // Orphan transcript gets COALESCE defaults
            val t2 = db.transcriptDao().getTranscriptForSession("missing-session")
            assertNotNull(t2)
            assertEquals("", t2!!.summaryText)
            assertEquals("notStarted", t2.summaryState)
            assertEquals(1700000006000L, t2.updatedAt)

            // Session keepsAudioRecording + updatedAt backfill
            val s1 = db.recordingSessionDao().getSessionById("s1")
            assertNotNull(s1)
            assertTrue(s1!!.keepsAudioRecording) // audioFileName = 'meeting.wav'
            assertEquals(1700000060000L, s1.updatedAt) // COALESCE(endedAt, createdAt)
            assertEquals("app", s1.source)
            assertFalse(s1.isLongForm)
            assertFalse(s1.startedAsNotepad)
            assertEquals("", s1.scratchpadText)
            assertNull(s1.checkpointDir)

            val s2 = db.recordingSessionDao().getSessionById("s2")
            assertNotNull(s2)
            assertFalse(s2!!.keepsAudioRecording) // audioFileName IS NULL
            assertEquals(1700000010000L, s2.updatedAt) // falls back to createdAt

            // DictationResult default source + new queries
            val latest = db.dictationResultDao().getLatestResult()
            assertNotNull(latest)
            assertEquals("d1", latest!!.id)
            assertEquals("app", latest.source)
            assertEquals("d1", db.dictationResultDao().getResultBySessionId("s1")?.id)

            // CustomWord defaults
            val words = db.customWordDao().getAllCustomWords()
            assertEquals(1, words.size)
            assertEquals("vocabulary", words[0].kind)
            assertEquals("[]", words[0].aliasesJson)

            // Exercise new DAO queries/mutations
            assertEquals(2, db.transcriptDao().getAllTranscripts().size)
            assertEquals(2, db.recordingSessionDao().getSessionsByPhase("completed").size)
            assertEquals(1, db.recordingSessionDao().getSessionsByKind("meeting").size)
            db.transcriptDao().updateTranscript(t1.copy(diarizationState = "completed", speakerTranscript = "S1: hi"))
            assertEquals("completed", db.transcriptDao().getTranscriptForSession("s1")?.diarizationState)
            db.transcriptDao().deleteTranscriptBySessionId("missing-session")
            assertNull(db.transcriptDao().getTranscriptForSession("missing-session"))
            db.customWordDao().deleteCustomWord(words[0])
            assertTrue(db.customWordDao().getAllCustomWords().isEmpty())
        }

        db.close()
    }
}
