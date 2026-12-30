package com.phequals7.muesli.meetings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile

class RecoveryManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun writeWav(file: File, sampleCount: Int, patchHeader: Boolean = true): File {
        file.parentFile?.mkdirs()
        RandomAccessFile(file, "rw").use { raf ->
            val dataBytes = sampleCount * 2L
            CheckpointingAudioWriter.writeWavHeader(raf, if (patchHeader) dataBytes else 0L, 16_000)
            raf.seek(CheckpointingAudioWriter.WAV_HEADER_SIZE.toLong())
            val bytes = ByteArray(dataBytes.toInt()) { i -> ((i * 7) and 0x7F).toByte() }
            raf.write(bytes)
        }
        return file
    }

    @Test
    fun `skips active session and non-recording phases`() {
        val wav = writeWav(File(tempFolder.root, "meetings/active.wav"), 100)

        assertEquals(
            RecoveryAction.SKIP_ACTIVE,
            RecoveryClassifier.plan(
                sessionId = "active",
                activeSessionId = "active",
                phase = "recording",
                continuousCandidates = listOf(wav),
                checkpointDirs = emptyList(),
            ).action,
        )

        for (phase in listOf("completed", "failed", "cancelled", "transcriptionQueued", "transcribing")) {
            assertEquals(
                RecoveryAction.SKIP_ACTIVE,
                RecoveryClassifier.plan(
                    sessionId = "other",
                    activeSessionId = null,
                    phase = phase,
                    continuousCandidates = listOf(wav),
                    checkpointDirs = emptyList(),
                ).action,
            )
        }
    }

    @Test
    fun `prefers continuous wav including unpatched temp wav`() {
        val emptyFinal = writeWav(File(tempFolder.root, "meetings/s1.wav"), 0)
        val unpatchedTemp = writeWav(
            File(tempFolder.root, "meetings/.tmp-s1.wav"),
            sampleCount = 320,
            patchHeader = false,
        )
        val cpDir = File(tempFolder.root, "checkpoints/s1")
        writeWav(CheckpointingAudioWriter.checkpointFile(cpDir, 0), 100)

        val plan = RecoveryClassifier.plan(
            sessionId = "s1",
            activeSessionId = null,
            phase = "recording",
            continuousCandidates = listOf(emptyFinal, unpatchedTemp),
            checkpointDirs = listOf(cpDir),
        )

        assertEquals(RecoveryAction.USE_CONTINUOUS_WAV, plan.action)
        assertEquals(unpatchedTemp.absolutePath, plan.continuousFile?.absolutePath)
    }

    @Test
    fun `falls back to stitching non-empty sorted checkpoints when continuous wav is missing`() {
        val missing = File(tempFolder.root, "meetings/s2.wav")
        val cpDir = File(tempFolder.root, "checkpoints/s2")
        val chunk1 = writeWav(CheckpointingAudioWriter.checkpointFile(cpDir, 1), 200)
        val chunk0 = writeWav(CheckpointingAudioWriter.checkpointFile(cpDir, 0), 150)
        writeWav(CheckpointingAudioWriter.checkpointFile(cpDir, 2), 0) // empty, must skip

        val plan = RecoveryClassifier.plan(
            sessionId = "s2",
            activeSessionId = null,
            phase = "recording",
            continuousCandidates = listOf(missing),
            checkpointDirs = listOf(cpDir),
        )

        assertEquals(RecoveryAction.STITCH_CHECKPOINTS, plan.action)
        assertEquals(listOf(chunk0.name, chunk1.name), plan.checkpointFiles.map { it.name })

        val stitched = File(tempFolder.root, "meetings/s2-recovered.wav")
        val bytes = CheckpointingAudioWriter.concatWavsTo(plan.checkpointFiles, stitched)
        assertEquals((150L + 200L) * 2L, bytes)
        assertTrue(CheckpointingAudioWriter.isPlayableWav(stitched))
    }

    @Test
    fun `marks failed when neither continuous wav nor checkpoints are recoverable`() {
        val emptyWav = writeWav(File(tempFolder.root, "meetings/s3.wav"), 0)
        val corruptWav = File(tempFolder.root, "meetings/.tmp-s3.wav").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(128) { 0x11 })
        }
        val cpDir = File(tempFolder.root, "checkpoints/s3").apply { mkdirs() }
        writeWav(CheckpointingAudioWriter.checkpointFile(cpDir, 0), 0)

        val plan = RecoveryClassifier.plan(
            sessionId = "s3",
            activeSessionId = "different-session",
            phase = "recording",
            continuousCandidates = listOf(emptyWav, corruptWav),
            checkpointDirs = listOf(cpDir),
        )

        assertEquals(RecoveryAction.MARK_FAILED, plan.action)
        assertNotNull(RecoveryClassifier.INTERRUPTED_NO_AUDIO_MESSAGE)
    }
}
