package com.phequals7.muesli.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class DiagnosticsLogTest {

    @Before
    fun setUp() {
        DiagnosticsLog.clear()
    }

    @Test
    fun ringBufferCapsAt200EntriesAndKeepsNewest() {
        assertEquals(200, DiagnosticsLog.entryLimit)

        for (i in 0 until 250) {
            DiagnosticsLog.record(
                component = "ime",
                event = "start",
                id = "id$i",
                durationMs = i.toLong(),
                modelId = "parakeet-v3",
                timestampMs = 1_700_000_000_000L + i,
            )
        }

        assertEquals(200, DiagnosticsLog.size())
        val lines = DiagnosticsLog.exportText().trimEnd('\n').split('\n')
        assertEquals(200, lines.size)
        assertTrue("Expected oldest retained entry id50", lines.first().contains("id=id50"))
        assertTrue("Expected newest retained entry id249", lines.last().contains("id=id249"))
        assertFalse("Oldest entry id0 should have been evicted", lines.any { it.contains("id=id0 ") })
        assertFalse("Evicted entry id49 should be gone", lines.any { it.contains("id=id49 ") })
    }

    @Test
    fun newestLinesDropsOldestEntriesToFitMaxBytes() {
        val text = buildString {
            for (i in 0 until 50) {
                append("2026-12-30T20:00:00.000Z\time\tfinished\tid=req$i duration_ms=${i * 10} model=parakeet-v3\n")
            }
        }
        val maxBytes = 600
        val trimmed = DiagnosticsLog.newestLines(text, maxBytes)
        val trimmedBytes = trimmed.toByteArray(Charsets.UTF_8).size

        assertTrue("Trimmed output ($trimmedBytes bytes) must fit inside $maxBytes bytes", trimmedBytes <= maxBytes)
        assertTrue("Should note omitted older entries", trimmed.startsWith("(") && trimmed.contains("older entries omitted)\n"))
        assertTrue("Newest entry must be preserved", trimmed.contains("id=req49"))
        assertFalse("Oldest entry must be dropped", trimmed.contains("id=req0 "))
    }

    @Test
    fun newestLinesHandlesEdgeBudgets() {
        val sample = "line1\nline2\nline3\n"
        assertEquals(sample, DiagnosticsLog.newestLines(sample, 1024))
        assertEquals("", DiagnosticsLog.newestLines(sample, 0))
        assertEquals("", DiagnosticsLog.newestLines(sample, -10))
        assertEquals("", DiagnosticsLog.newestLines(sample, 5))
    }

    @Test
    fun exportTextAppliesMaxBytesLimit() {
        for (i in 0 until 100) {
            DiagnosticsLog.record(
                component = "engine",
                event = "model_switch",
                id = "s$i",
                durationMs = 1234L + i,
                modelId = "parakeet-tdt-0.6b-v3-int8",
                timestampMs = 1_700_000_000_000L + i * 100L,
            )
        }

        val limited = DiagnosticsLog.exportText(maxBytes = 512)
        assertTrue(limited.toByteArray(Charsets.UTF_8).size <= 512)
        assertTrue(limited.contains("older entries omitted"))
        assertTrue(limited.contains("id=s99"))
    }

    @Test
    fun formattingMatchesUtcTabSeparatedSchemaAndSanitizesControlChars() {
        val line = DiagnosticsLog.formatEntry(
            timestampMs = 0L,
            component = "ime\n",
            event = "model\tswitch",
            id = "abcd\n1234",
            durationMs = 420L,
            modelId = "parakeet-v3\t\r",
        )
        assertEquals(
            "1970-01-01T00:00:00.000Z\time\tmodel switch\tid=abcd 1234 duration_ms=420 model=parakeet-v3",
            line,
        )

        val minimal = DiagnosticsLog.formatEntry(
            timestampMs = 0L,
            component = "ime",
            event = "cancel",
        )
        assertEquals("1970-01-01T00:00:00.000Z\time\tcancel", minimal)

        val longId = "a".repeat(100)
        val truncated = DiagnosticsLog.formatEntry(
            timestampMs = 0L,
            component = "ime",
            event = "start",
            id = longId,
        )
        assertTrue(truncated.contains("id=${"a".repeat(64)}..."))
    }

    @Test
    fun computeAudioAuditReportsCountsOnly() {
        val audit = DiagnosticsLog.computeAudioAudit(
            meetingsFiles = listOf("m1.wav", "m2.wav", ".tmp-orphan.wav"),
            voiceNotesFiles = listOf("v1.wav", "v-orphan.wav"),
            meetingsOwned = setOf("m1.wav", "m2.wav", "missing.wav"),
            voiceNotesOwned = setOf("v1.wav"),
        )
        assertEquals(5, audit.onDisk)
        assertEquals(3, audit.owned)
        assertEquals(2, audit.orphaned)
        assertEquals("audio: 5 files, 3 owned, 2 orphaned", audit.format())
    }

    @Test
    fun concurrentRecordingIsThreadSafeAndRespectsCap() {
        val buffer = DiagnosticsRingBuffer(entryLimit = 200)
        val threads = 8
        val perThread = 100
        val pool = Executors.newFixedThreadPool(threads)
        val startGate = CountDownLatch(1)
        val doneGate = CountDownLatch(threads)

        for (t in 0 until threads) {
            pool.execute {
                try {
                    startGate.await()
                    for (i in 0 until perThread) {
                        buffer.record(
                            component = "ime",
                            event = "start",
                            id = "t${t}_$i",
                            durationMs = i.toLong(),
                            modelId = "parakeet-v3",
                        )
                    }
                } finally {
                    doneGate.countDown()
                }
            }
        }

        startGate.countDown()
        assertTrue("Workers timed out", doneGate.await(10, TimeUnit.SECONDS))
        pool.shutdown()

        assertEquals(200, buffer.size())
        val exported = buffer.exportText()
        val lines = exported.trimEnd('\n').split('\n')
        assertEquals(200, lines.size)
        assertTrue(lines.all { it.contains("\time\tstart\t") })
    }
}
