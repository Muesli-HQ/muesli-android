package com.phequals7.muesli.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechModelsTest {

    @Test
    fun `catalog has unique ids`() {
        val ids = SpeechModels.all.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun `catalog contains v3 transducer and 110m ctc`() {
        val v3 = SpeechModels.PARAKEET_V3
        assertEquals(SpeechModelKind.NEMO_TRANSDUCER, v3.kind)
        assertTrue(v3.files.any { it.name == "encoder.int8.onnx" })
        assertTrue(v3.files.all { it.url.startsWith("https://") })

        val m110 = SpeechModels.PARAKEET_110M
        assertEquals(SpeechModelKind.NEMO_CTC, m110.kind)
        assertTrue(m110.packagedAsTarBz2)
        assertEquals(listOf("tokens.txt", "model.int8.onnx"), m110.requiredOutputs)
    }

    @Test
    fun `expectedFiles are downloads for plain models and outputs for archives`() {
        assertEquals(
            SpeechModels.PARAKEET_V3.files.map { it.name },
            SpeechModels.PARAKEET_V3.expectedFiles,
        )
        assertEquals(
            SpeechModels.PARAKEET_110M.requiredOutputs,
            SpeechModels.PARAKEET_110M.expectedFiles,
        )
    }

    @Test
    fun `byId falls back to v3 for unknown or empty ids`() {
        assertEquals(SpeechModels.PARAKEET_V3, SpeechModels.byId(null))
        assertEquals(SpeechModels.PARAKEET_V3, SpeechModels.byId(""))
        assertEquals(SpeechModels.PARAKEET_V3, SpeechModels.byId("no-such-model"))
        assertEquals(SpeechModels.PARAKEET_110M, SpeechModels.byId(SpeechModels.PARAKEET_110M.id))
    }

    @Test
    fun `default id resolves to a catalog entry`() {
        assertTrue(SpeechModels.all.any { it.id == SpeechModels.DEFAULT_ID })
    }

    @Test
    fun `all three families are populated`() {
        assertEquals(
            listOf(SpeechModelFamily.PARAKEET, SpeechModelFamily.WHISPER, SpeechModelFamily.STREAMING),
            SpeechModels.families,
        )
        SpeechModels.families.forEach { family ->
            assertTrue("Family $family should not be empty", SpeechModels.byFamily(family).isNotEmpty())
        }
    }

    @Test
    fun `whisper models use official tar bz2 archives and non-streaming kind`() {
        val whispers = listOf(
            SpeechModels.WHISPER_TINY_EN,
            SpeechModels.WHISPER_SMALL_EN,
            SpeechModels.WHISPER_TURBO,
        )
        whispers.forEach { model ->
            assertEquals(SpeechModelKind.WHISPER, model.kind)
            assertEquals(SpeechModelFamily.WHISPER, model.family)
            assertFalse(model.supportsRealtimeStreaming)
            assertTrue(model.packagedAsTarBz2)
            assertTrue(model.files.single().url.startsWith("https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/"))
            assertTrue(model.requiredOutputs.contains(model.encoderFile))
            assertTrue(model.requiredOutputs.contains(model.decoderFile))
            assertTrue(model.requiredOutputs.contains(model.tokensFile))
        }
        assertEquals("en", SpeechModels.WHISPER_TINY_EN.whisperLanguage)
        assertEquals("en", SpeechModels.WHISPER_SMALL_EN.whisperLanguage)
        assertEquals("", SpeechModels.WHISPER_TURBO.whisperLanguage)
    }

    @Test
    fun `streaming models report supportsRealtimeStreaming and include transducer files`() {
        val streaming = SpeechModels.byFamily(SpeechModelFamily.STREAMING)
        assertTrue(streaming.isNotEmpty())
        streaming.forEach { model ->
            assertEquals(SpeechModelKind.ONLINE_TRANSDUCER, model.kind)
            assertTrue(model.supportsRealtimeStreaming)
            assertTrue(model.packagedAsTarBz2)
            assertTrue(model.files.single().url.startsWith("https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/"))
            assertTrue(model.requiredOutputs.contains(model.encoderFile))
            assertTrue(model.requiredOutputs.contains(model.decoderFile))
            assertTrue(model.requiredOutputs.contains(model.joinerFile))
            assertTrue(model.requiredOutputs.contains(model.tokensFile))
        }
        assertFalse(SpeechModels.PARAKEET_V3.supportsRealtimeStreaming)
        assertFalse(SpeechModels.PARAKEET_110M.supportsRealtimeStreaming)
    }

    @Test
    fun `resolveSelected keeps explicit storedId even when not downloaded`() {
        assertEquals(
            SpeechModels.WHISPER_SMALL_EN,
            SpeechModels.resolveSelected(SpeechModels.WHISPER_SMALL_EN.id, emptySet()),
        )
        assertEquals(
            SpeechModels.PARAKEET_V3,
            SpeechModels.resolveSelected(SpeechModels.PARAKEET_V3.id, setOf(SpeechModels.PARAKEET_110M.id)),
        )
    }

    @Test
    fun `resolveSelected prefers v3 when storedId is blank and v3 is downloaded`() {
        val downloaded = setOf(SpeechModels.PARAKEET_110M.id, SpeechModels.PARAKEET_V3.id)
        assertEquals(SpeechModels.PARAKEET_V3, SpeechModels.resolveSelected(null, downloaded))
        assertEquals(SpeechModels.PARAKEET_V3, SpeechModels.resolveSelected("", downloaded))
        assertEquals(SpeechModels.PARAKEET_V3, SpeechModels.resolveSelected("   ", downloaded))
    }

    @Test
    fun `resolveSelected prefers 110m when storedId is blank and only 110m is downloaded`() {
        val downloaded = setOf(SpeechModels.PARAKEET_110M.id, SpeechModels.WHISPER_TINY_EN.id)
        assertEquals(SpeechModels.PARAKEET_110M, SpeechModels.resolveSelected(null, downloaded))
        assertEquals(SpeechModels.PARAKEET_110M, SpeechModels.resolveSelected("", downloaded))
    }

    @Test
    fun `resolveSelected falls back to downloaded catalog model when neither parakeet is present`() {
        val downloaded = setOf(SpeechModels.WHISPER_TINY_EN.id)
        assertEquals(SpeechModels.WHISPER_TINY_EN, SpeechModels.resolveSelected(null, downloaded))
        assertEquals(SpeechModels.WHISPER_TINY_EN, SpeechModels.resolveSelected("", downloaded))
    }

    @Test
    fun `resolveSelected defaults to 110m on fresh install with nothing downloaded`() {
        assertEquals(SpeechModels.PARAKEET_110M, SpeechModels.resolveSelected(null, emptySet()))
        assertEquals(SpeechModels.PARAKEET_110M, SpeechModels.resolveSelected("", emptySet()))
    }
}
