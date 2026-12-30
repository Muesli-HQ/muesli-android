package com.phequals7.muesli.meetings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs

class CheckpointingAudioWriterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun readUInt32LE(file: File, offset: Long): Long {
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(offset)
            val b = ByteArray(4)
            raf.readFully(b)
            return (b[0].toLong() and 0xFF) or
                ((b[1].toLong() and 0xFF) shl 8) or
                ((b[2].toLong() and 0xFF) shl 16) or
                ((b[3].toLong() and 0xFF) shl 24)
        }
    }

    private fun ramp(start: Int, count: Int): FloatArray =
        FloatArray(count) { i -> (((start + i) % 1000) - 500) / 1000f }

    @Test
    fun `periodic header patching leaves playable wav before finish`() {
        val cont = File(tempFolder.root, "meetings/s1.wav")
        val cpDir = File(tempFolder.root, "checkpoints/s1")
        val writer = CheckpointingAudioWriter(
            continuousAudioFile = cont,
            checkpointDirectory = cpDir,
            sampleRate = 16_000,
            headerPatchIntervalFrames = 400L,
            checkpointDurationFrames = 10_000L,
        )

        // Write 500 frames: crosses the 400-frame patch threshold without calling finish().
        writer.append(ramp(0, 500))

        val chunk0 = CheckpointingAudioWriter.checkpointFile(cpDir, 0)
        assertTrue(CheckpointingAudioWriter.isPlayableWav(cont))
        assertTrue(CheckpointingAudioWriter.isPlayableWav(chunk0))
        assertEquals(1000L, readUInt32LE(cont, 40L))
        assertEquals(1036L, readUInt32LE(cont, 4L))
        assertEquals(1000L, readUInt32LE(chunk0, 40L))

        val result = writer.finish()
        assertNull(result.failure)
        assertEquals(500L, result.totalFrames)
        assertEquals(1, result.completedCheckpoints.size)
        assertNotNull(result.finalCheckpoint)

        // Second finish() is idempotent.
        val second = writer.finish()
        assertNull(second.finalCheckpoint)
        assertEquals(500L, second.totalFrames)
    }

    @Test
    fun `auto rotation splits checkpoints cleanly even across oversized append`() {
        val cont = File(tempFolder.root, "meetings/s2.wav")
        val cpDir = File(tempFolder.root, "checkpoints/s2")
        val writer = CheckpointingAudioWriter(
            continuousAudioFile = cont,
            checkpointDirectory = cpDir,
            sampleRate = 1000,
            headerPatchIntervalFrames = 5000L,
            checkpointDurationFrames = 100L,
        )

        // 250 frames should produce chunk-0000 (100), chunk-0001 (100), chunk-0002 (50).
        writer.append(ramp(0, 250))
        val result = writer.finish()

        assertEquals(250L, result.totalFrames)
        assertEquals(3, result.completedCheckpoints.size)
        assertEquals(listOf(100L, 100L, 50L), result.completedCheckpoints.map { it.frameCount })
        assertEquals(0.0, result.completedCheckpoints[0].startTimeSec, 1e-6)
        assertEquals(0.1, result.completedCheckpoints[1].startTimeSec, 1e-6)
        assertEquals(0.2, result.completedCheckpoints[2].startTimeSec, 1e-6)

        val files = CheckpointingAudioWriter.listCheckpointFiles(cpDir)
        assertEquals(listOf("chunk-0000.wav", "chunk-0001.wav", "chunk-0002.wav"), files.map { it.name })
        for (f in files) assertTrue(CheckpointingAudioWriter.isPlayableWav(f))
        assertEquals(500L, readUInt32LE(cont, 40L))
    }

    @Test
    fun `manual rotateCheckpoint ignores empty chunk and removes trailing empty on finish`() {
        val cpDir = File(tempFolder.root, "checkpoints/s3")
        val writer = CheckpointingAudioWriter(
            continuousAudioFile = null,
            checkpointDirectory = cpDir,
            sampleRate = 1000,
            headerPatchIntervalFrames = 0L,
            checkpointDurationFrames = 0L,
        )

        assertNull(writer.rotateCheckpoint())

        writer.append(ramp(0, 120))
        val rotated = writer.rotateCheckpoint()
        assertNotNull(rotated)
        assertEquals(0, rotated!!.index)
        assertEquals(120L, rotated.frameCount)

        // Finish immediately with empty chunk-0001 -> should be deleted.
        val result = writer.finish()
        assertNull(result.finalCheckpoint)
        assertFalse(CheckpointingAudioWriter.checkpointFile(cpDir, 1).exists())
        assertTrue(CheckpointingAudioWriter.checkpointFile(cpDir, 0).exists())
    }

    @Test
    fun `concatWavsTo stitches valid checkpoints and handles unpatched chunk`() {
        val cpDir = File(tempFolder.root, "checkpoints/s4")
        val writer = CheckpointingAudioWriter(
            continuousAudioFile = null,
            checkpointDirectory = cpDir,
            sampleRate = 16_000,
            headerPatchIntervalFrames = 10_000L,
            checkpointDurationFrames = 200L,
        )

        val expected = ramp(0, 500)
        writer.append(expected)
        // Deliberately DO NOT call finish() before checking chunk-0002 (simulating kill with unpatched header).
        writer.flush()
        val chunk2 = CheckpointingAudioWriter.checkpointFile(cpDir, 2)
        // Overwrite chunk-0002 header with dataBytes = 0 to simulate kill before first header patch.
        RandomAccessFile(chunk2, "rw").use { raf ->
            CheckpointingAudioWriter.writeWavHeader(raf, 0L, 16_000)
        }
        assertFalse(CheckpointingAudioWriter.isPlayableWav(chunk2))
        assertTrue(CheckpointingAudioWriter.hasRecoverableAudio(chunk2))

        val sources = CheckpointingAudioWriter.listCheckpointFiles(cpDir)
        assertEquals(3, sources.size)

        val dest = File(tempFolder.root, "meetings/stitched.wav")
        val bytesWritten = CheckpointingAudioWriter.concatWavsTo(sources, dest, 16_000)
        assertEquals(500L * 2L, bytesWritten)
        assertTrue(CheckpointingAudioWriter.isPlayableWav(dest))

        val actual = CheckpointingAudioWriter.readWavToFloatArray(dest)
        assertEquals(expected.size, actual.size)
        for (i in expected.indices) {
            assertTrue("sample $i mismatch: ${expected[i]} vs ${actual[i]}", abs(expected[i] - actual[i]) < 0.001f)
        }
    }

    @Test
    fun `concatWavsTo returns zero for empty or corrupt sources`() {
        val emptyWav = File(tempFolder.root, "empty.wav")
        RandomAccessFile(emptyWav, "rw").use { raf ->
            CheckpointingAudioWriter.writeWavHeader(raf, 0L, 16_000)
        }
        val corrupt = File(tempFolder.root, "corrupt.wav").apply {
            writeBytes(ByteArray(200) { 0x42 })
        }
        val dest = File(tempFolder.root, "out.wav")
        assertEquals(0L, CheckpointingAudioWriter.concatWavsTo(listOf(emptyWav, corrupt), dest))
        assertFalse(dest.exists())
    }

    @Test
    fun `repairWavHeaderIfNeeded updates stale header only when needed`() {
        val file = File(tempFolder.root, "unpatched.wav")
        RandomAccessFile(file, "rw").use { raf ->
            CheckpointingAudioWriter.writeWavHeader(raf, 0L, 16_000)
            raf.seek(CheckpointingAudioWriter.WAV_HEADER_SIZE.toLong())
            raf.write(ByteArray(320))
        }

        assertTrue(CheckpointingAudioWriter.repairWavHeaderIfNeeded(file))
        assertEquals(320L, readUInt32LE(file, 40L))
        assertEquals(356L, readUInt32LE(file, 4L))
        assertFalse(CheckpointingAudioWriter.repairWavHeaderIfNeeded(file))
    }

    @Test
    fun `cancel removes continuous file and entire checkpoint directory`() {
        val cont = File(tempFolder.root, "meetings/cancel.wav")
        val cpDir = File(tempFolder.root, "checkpoints/cancel")
        val writer = CheckpointingAudioWriter(
            continuousAudioFile = cont,
            checkpointDirectory = cpDir,
            sampleRate = 1000,
            headerPatchIntervalFrames = 0L,
            checkpointDurationFrames = 50L,
        )
        writer.append(ramp(0, 120))
        writer.cancel()

        assertFalse(cont.exists())
        assertFalse(cpDir.exists())
    }

    @Test
    fun `discardFailedStart removes audio files while preserving checkpoint directory`() {
        val cont = File(tempFolder.root, "meetings/fail.wav")
        val cpDir = File(tempFolder.root, "checkpoints/fail")
        val writer = CheckpointingAudioWriter(
            continuousAudioFile = cont,
            checkpointDirectory = cpDir,
            sampleRate = 1000,
            headerPatchIntervalFrames = 0L,
            checkpointDurationFrames = 0L,
        )
        writer.append(ramp(0, 50))
        writer.discardFailedStart()

        assertFalse(cont.exists())
        assertFalse(CheckpointingAudioWriter.checkpointFile(cpDir, 0).exists())
        assertTrue(cpDir.exists())
    }

    @Test
    fun `streamWavChunks emits bounded chunks with accurate timestamps`() {
        val cont = File(tempFolder.root, "meetings/stream.wav")
        val cpDir = File(tempFolder.root, "checkpoints/stream")
        val writer = CheckpointingAudioWriter(
            continuousAudioFile = cont,
            checkpointDirectory = cpDir,
            sampleRate = 100,
        )
        val input = ramp(0, 250)
        writer.append(input)
        writer.finish()

        val seen = mutableListOf<Triple<Int, Float, Float>>()
        CheckpointingAudioWriter.streamWavChunks(cont, chunkFrames = 100, sampleRate = 100) { pcm, start, end ->
            seen.add(Triple(pcm.size, start, end))
        }
        assertEquals(
            listOf(
                Triple(100, 0.0f, 1.0f),
                Triple(100, 1.0f, 2.0f),
                Triple(50, 2.0f, 2.5f),
            ),
            seen,
        )
    }
}
