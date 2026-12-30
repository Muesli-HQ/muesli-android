package com.phequals7.muesli.model

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.security.MessageDigest

/**
 * Download/resume/checksum/guard behavior of ModelManager against a fake HTTP server.
 * Uses the test-only root-dir constructor so no Android Context is needed.
 */
class ModelDownloadTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun modelWith(url: String, size: Long, sha256: String? = null) = SpeechModel(
        id = "test-model",
        displayName = "Test",
        shortName = "Test",
        capabilityLabel = "",
        detail = "",
        kind = SpeechModelKind.NEMO_CTC,
        files = listOf(ModelManager.ModelFile("model.bin", url, size, sha256)),
    )

    private fun sha256Hex(text: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray())
            .joinToString("") { "%02x".format(it) }

    @Test
    fun `downloads a file and marks the model downloaded`() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody("hello-model"))
        server.start()

        val model = modelWith(server.url("/model.bin").toString(), 11)
        val manager = ModelManager(model, tmp.newFolder("model"))
        val updates = mutableListOf<ModelManager.DownloadProgress>()
        manager.download { updates.add(it) }

        assertTrue(manager.isDownloaded())
        assertEquals("hello-model", manager.modelFile("model.bin").readText())
        assertEquals(1, server.requestCount)
        assertTrue(updates.isNotEmpty())
        assertEquals(1f, updates.last().fraction, 0.001f)
        server.shutdown()
    }

    @Test
    fun `resumes a partial file with a Range request`() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(206).setBody("model"))
        server.start()

        val model = modelWith(server.url("/model.bin").toString(), 11)
        val manager = ModelManager(model, tmp.newFolder("model"))
        // Seed a .part file with the first 6 bytes of "hello-model"
        manager.modelDir.mkdirs()
        manager.modelFile("model.bin.part").writeText("hello-")

        manager.download { }

        val recorded = server.takeRequest()
        assertEquals("bytes=6-", recorded.getHeader("Range"))
        assertEquals("hello-model", manager.modelFile("model.bin").readText())
        server.shutdown()
    }

    @Test
    fun `restarts the file when the server ignores Range`() = runTest {
        val server = MockWebServer()
        // Server answers 200 (full body) despite the Range header
        server.enqueue(MockResponse().setResponseCode(200).setBody("hello-model"))
        server.start()

        val model = modelWith(server.url("/model.bin").toString(), 11)
        val manager = ModelManager(model, tmp.newFolder("model"))
        manager.modelDir.mkdirs()
        manager.modelFile("model.bin.part").writeText("hello-")

        manager.download { }

        assertEquals("hello-model", manager.modelFile("model.bin").readText())
        server.shutdown()
    }

    @Test
    fun `skips files that are already complete`() = runTest {
        val server = MockWebServer()
        server.start()

        val model = modelWith(server.url("/model.bin").toString(), 11)
        val manager = ModelManager(model, tmp.newFolder("model"))
        manager.modelDir.mkdirs()
        manager.modelFile("model.bin").writeText("hello-model")

        manager.download { }

        assertEquals(0, server.requestCount)
        assertTrue(manager.isDownloaded())
        server.shutdown()
    }

    @Test
    fun `sha256 verification succeeds for matching digest`() = runTest {
        val body = "verified-model-payload"
        val digest = sha256Hex(body)
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody(body))
        server.start()

        val model = modelWith(server.url("/model.bin").toString(), body.length.toLong(), digest.uppercase())
        val manager = ModelManager(model, tmp.newFolder("model-sha-ok"))
        manager.download { }

        assertTrue(manager.isDownloaded())
        assertEquals(body, manager.modelFile("model.bin").readText())
        server.shutdown()
    }

    @Test
    fun `sha256 mismatch fails download and removes partial file`() = runTest {
        val body = "corrupt-model-payload"
        val wrongDigest = sha256Hex("expected-different-payload")
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody(body))
        server.start()

        val model = modelWith(server.url("/model.bin").toString(), body.length.toLong(), wrongDigest)
        val manager = ModelManager(model, tmp.newFolder("model-sha-bad"))

        try {
            manager.download { }
            fail("Expected IOException for SHA-256 mismatch")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("Checksum mismatch"))
        }

        assertFalse(manager.isDownloaded())
        assertFalse(manager.modelFile("model.bin").exists())
        assertFalse(manager.modelFile("model.bin.part").exists())
        server.shutdown()
    }

    @Test
    fun `deleteModel respects active capture guard`() {
        val model = modelWith("https://example.com/model.bin", 11)
        val manager = ModelManager(model, tmp.newFolder("model-delete-guard"))
        manager.modelDir.mkdirs()
        manager.modelFile("model.bin").writeText("hello-model")

        assertFalse(manager.canDelete(captureActive = true))
        assertFalse(manager.deleteModel(captureActive = true))
        assertTrue(manager.isDownloaded())

        assertTrue(manager.canDelete(captureActive = false))
        assertTrue(manager.deleteModel(captureActive = false))
        assertFalse(manager.isDownloaded())
    }

    @Test
    fun `formatRate formats bytes per second cleanly`() {
        assertEquals("0 B/s", ModelManager.formatRate(0))
        assertEquals("0 B/s", ModelManager.formatRate(-50))
        assertEquals("512 B/s", ModelManager.formatRate(512))
        assertEquals("250 KB/s", ModelManager.formatRate(250_000))
        assertEquals("2.5 MB/s", ModelManager.formatRate(2_500_000))
        assertEquals("1.25 GB/s", ModelManager.formatRate(1_250_000_000))
    }

    @Test
    fun `formatEta formats durations cleanly`() {
        assertNull(ModelManager.formatEta(null))
        assertNull(ModelManager.formatEta(-1))
        assertEquals("< 1s", ModelManager.formatEta(0))
        assertEquals("12s", ModelManager.formatEta(12))
        assertEquals("1m 30s", ModelManager.formatEta(90))
        assertEquals("12m", ModelManager.formatEta(720))
        assertEquals("1h 5m", ModelManager.formatEta(3900))
        assertEquals("2h", ModelManager.formatEta(7200))
    }
}
