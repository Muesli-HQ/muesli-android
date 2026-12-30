package com.phequals7.muesli.voicenotes

import com.phequals7.muesli.data.entity.RecordingSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class VoiceNoteAudioManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `buildWavHeader encodes valid 16kHz mono PCM16 RIFF header`() {
        val dataBytes = 32_000L // 1 second of 16 kHz mono 16-bit PCM
        val header = VoiceNoteAudioManager.buildWavHeader(dataBytes, sampleRate = 16_000, channels = 1, bitsPerSample = 16)

        assertEquals(44, header.size)
        assertEquals("RIFF", String(header, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(header, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(header, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(header, 36, 4, Charsets.US_ASCII))

        val bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36 + dataBytes.toInt(), bb.getInt(4)) // RIFF chunk size
        assertEquals(16, bb.getInt(16)) // fmt subchunk size
        assertEquals(1.toShort(), bb.getShort(20)) // PCM format
        assertEquals(1.toShort(), bb.getShort(22)) // mono
        assertEquals(16_000, bb.getInt(24)) // sample rate
        assertEquals(32_000, bb.getInt(28)) // byte rate = 16000 * 1 * 2
        assertEquals(2.toShort(), bb.getShort(32)) // block align
        assertEquals(16.toShort(), bb.getShort(34)) // bits per sample
        assertEquals(dataBytes.toInt(), bb.getInt(40)) // data size
    }

    @Test
    fun `streamWavChunks splits mono WAV into bounded chunks and preserves samples`() {
        val wavFile = tempFolder.newFile("mono.wav")
        val inputSamples = FloatArray(25) { i -> ((i - 12) / 12f).coerceIn(-1f, 1f) }
        val pcmBytes = ByteArray(inputSamples.size * 2)
        VoiceNoteAudioManager.floatsToPcm16Bytes(inputSamples, inputSamples.size, pcmBytes)

        wavFile.outputStream().use { out ->
            out.write(VoiceNoteAudioManager.buildWavHeader(pcmBytes.size.toLong(), sampleRate = 16_000))
            out.write(pcmBytes)
        }

        val info = VoiceNoteAudioManager.parseWavDataInfo(wavFile)
        assertNotNull(info)
        assertEquals(16_000, info!!.sampleRate)
        assertEquals(1, info.numChannels)
        assertEquals(44L, info.dataOffset)
        assertEquals(pcmBytes.size.toLong(), info.dataSize)

        val chunks = mutableListOf<FloatArray>()
        val totalFrames = VoiceNoteAudioManager.streamWavChunks(wavFile, chunkSamples = 10) { samples, rate ->
            assertEquals(16_000, rate)
            chunks.add(samples)
        }

        assertEquals(25L, totalFrames)
        assertEquals(3, chunks.size)
        assertEquals(10, chunks[0].size)
        assertEquals(10, chunks[1].size)
        assertEquals(5, chunks[2].size)

        val flattened = chunks.flatMap { it.toList() }
        for (i in inputSamples.indices) {
            assertEquals(inputSamples[i], flattened[i], 0.001f)
        }
    }

    @Test
    fun `streamWavChunks skips extra RIFF chunk and handles unpatched zero data size`() {
        val wavFile = tempFolder.newFile("unpatched_with_junk.wav")
        val samples = FloatArray(8) { 0.5f }
        val pcmBytes = ByteArray(samples.size * 2)
        VoiceNoteAudioManager.floatsToPcm16Bytes(samples, samples.size, pcmBytes)

        // Write header with an extra JUNK chunk (odd size 3 -> padded to 4) and 0-size data header
        val header = ByteBuffer.allocate(12 + 24 + 12 + 8).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(0)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1) // PCM
        header.putShort(1) // mono
        header.putInt(16_000)
        header.putInt(32_000)
        header.putShort(2)
        header.putShort(16)
        header.put("JUNK".toByteArray(Charsets.US_ASCII))
        header.putInt(3)
        header.put(byteArrayOf(1, 2, 3, 0)) // padded to even boundary
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(0) // unpatched crash header

        wavFile.outputStream().use { out ->
            out.write(header.array())
            out.write(pcmBytes)
        }

        val info = VoiceNoteAudioManager.parseWavDataInfo(wavFile)
        assertNotNull(info)
        assertEquals(pcmBytes.size.toLong(), info!!.dataSize)

        val collected = mutableListOf<Float>()
        val frames = VoiceNoteAudioManager.streamWavChunks(wavFile, chunkSamples = 4) { chunk, _ ->
            collected.addAll(chunk.toList())
        }
        assertEquals(8L, frames)
        assertEquals(8, collected.size)
        assertEquals(0.5f, collected[0], 0.001f)
    }

    @Test
    fun `streamWavChunks averages stereo channels to mono`() {
        val wavFile = tempFolder.newFile("stereo.wav")
        val frames = 4
        val pcm = ByteBuffer.allocate(frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        repeat(frames) {
            pcm.putShort(16384) // +0.5 left
            pcm.putShort(-16384) // -0.5 right -> average 0.0
        }
        val pcmBytes = pcm.array()
        wavFile.outputStream().use { out ->
            out.write(VoiceNoteAudioManager.buildWavHeader(pcmBytes.size.toLong(), sampleRate = 16_000, channels = 2))
            out.write(pcmBytes)
        }

        val output = mutableListOf<Float>()
        val streamed = VoiceNoteAudioManager.streamWavChunks(wavFile, chunkSamples = 10) { chunk, _ ->
            output.addAll(chunk.toList())
        }
        assertEquals(frames.toLong(), streamed)
        output.forEach { assertEquals(0f, it, 0.001f) }
    }

    @Test
    fun `parseWavDataInfo returns null for invalid or too-short file`() {
        val tiny = File(tempFolder.root, "tiny.wav").apply { writeBytes(ByteArray(12)) }
        assertNull(VoiceNoteAudioManager.parseWavDataInfo(tiny))

        val garbage = File(tempFolder.root, "garbage.wav").apply { writeBytes(ByteArray(100) { 0x55 }) }
        assertNull(VoiceNoteAudioManager.parseWavDataInfo(garbage))
    }

    @Test
    fun `clearedAudioSession clears audio metadata while preserving transcript fields`() {
        val session = RecordingSession(
            id = "sess-1",
            kind = "quickDictation",
            title = "Voice Note · 1 Jan, 10:00 AM",
            phase = "completed",
            audioFileName = "sess-1.wav",
            transcriptID = "tr-1",
            engineIdentifier = "parakeet-tdt-0.6b-v3-int8",
            keepsAudioRecording = true,
            updatedAt = 100L,
        )

        val updated = VoiceNoteAudioManager.clearedAudioSession(session, nowMs = 999L)

        assertNull(updated.audioFileName)
        assertFalse(updated.keepsAudioRecording)
        assertEquals(999L, updated.updatedAt)
        assertEquals("sess-1", updated.id)
        assertEquals("tr-1", updated.transcriptID)
        assertEquals("completed", updated.phase)
        assertEquals(session.title, updated.title)
    }

    @Test
    fun `recoverableSession marks session failed and keeps audio flag set`() {
        val session = RecordingSession(
            id = "sess-2",
            kind = "quickDictation",
            title = "Voice Note",
            phase = "recording",
            keepsAudioRecording = false,
            updatedAt = 100L,
        )

        val recovered = VoiceNoteAudioManager.recoverableSession(
            existing = session,
            audioFileName = "sess-2.wav",
            errorMessage = "Transcription stopped. Tap Retry to transcribe later.",
            endedAtMs = 500L,
            nowMs = 600L,
        )

        assertEquals("failed", recovered.phase)
        assertEquals("sess-2.wav", recovered.audioFileName)
        assertTrue(recovered.keepsAudioRecording)
        assertEquals(500L, recovered.endedAt)
        assertEquals(600L, recovered.updatedAt)
        assertEquals("Transcription stopped. Tap Retry to transcribe later.", recovered.errorMessage)
    }

    @Test
    fun `computeRmsLevel maps silence to 0 and loud speech near 1`() {
        assertEquals(0f, VoiceNoteAudioManager.computeRmsLevel(FloatArray(160), 160), 0.0001f)
        val loud = FloatArray(160) { 0.5f }
        assertTrue(VoiceNoteAudioManager.computeRmsLevel(loud, loud.size) > 0.9f)
    }
}
