package com.phequals7.muesli.cleanup

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

/**
 * Unit tests mirroring iOS `TranscriptCleanupPromptTests.swift`, plus
 * coverage for RAM gating, SHA-256 verification, and `CleanupModelStore` states.
 */
class TranscriptCleanupPromptTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // ────────────── TranscriptCleanupPromptTests.swift parity ──────────────

    @Test
    fun modelInputMatchesTrainingLayout() {
        val input = TranscriptCleanupPrompt.modelInput("hi noam")
        assertTrue(input.startsWith("<|im_start|>user\nClean up speech-to-text transcription."))
        assertTrue(
            input.endsWith(
                "Preserve the speaker's original phrasing.\n\nhi noam<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n",
            ),
        )
    }

    @Test
    fun everyModelInputStartsWithTheSharedPrefix() {
        assertTrue(TranscriptCleanupPrompt.modelInput("hi").startsWith(TranscriptCleanupPrompt.SHARED_PREFIX))
        assertTrue(
            TranscriptCleanupPrompt.modelInput("hi", appContext = "App: Mail")
                .startsWith(TranscriptCleanupPrompt.SHARED_PREFIX),
        )
    }

    @Test
    fun modelInputIncludesAppContext() {
        val input = TranscriptCleanupPrompt.modelInput("hi noam", appContext = "App: Mail")
        assertTrue(input.contains("<APP-CONTEXT>\nApp: Mail\n</APP-CONTEXT>\n\nhi noam<|im_end|>"))
    }

    @Test
    fun modelInputTruncatesAppContextAt1200CharsAndOmitsEmptyContext() {
        val longContext = "a".repeat(1_500)
        val input = TranscriptCleanupPrompt.modelInput("hello", appContext = longContext)
        assertTrue(input.contains("<APP-CONTEXT>\n${"a".repeat(1_200)}\n</APP-CONTEXT>\n\nhello<|im_end|>"))
        assertFalse(TranscriptCleanupPrompt.modelInput("hello", appContext = "").contains("<APP-CONTEXT>\n"))
        assertFalse(TranscriptCleanupPrompt.modelInput("hello", appContext = null).contains("<APP-CONTEXT>\n"))
    }

    @Test
    fun acceptsCleanedText() {
        val verdict = TranscriptCleanupPrompt.check(
            "So I think we should meet on Wednesday at 3.<|im_end|>",
            input = "um so i think we should meet on tuesday no wait wednesday at like three",
        )
        assertEquals(
            TranscriptCleanupPrompt.Verdict(
                text = "So I think we should meet on Wednesday at 3.",
                didFallback = false,
            ),
            verdict,
        )
    }

    @Test
    fun keepsInputWhenGenerationWasCutOff() {
        val verdict = TranscriptCleanupPrompt.check("Send it", input = "send it to priya", generationCompleted = false)
        assertEquals(TranscriptCleanupPrompt.Verdict(text = "send it to priya", didFallback = true), verdict)
    }

    @Test
    fun keepsInputForEmptyOrPlaceholderReplies() {
        assertTrue(TranscriptCleanupPrompt.check("  ", input = "hello there").didFallback)
        assertTrue(TranscriptCleanupPrompt.check("...", input = "hello there").didFallback)
        assertTrue(TranscriptCleanupPrompt.check("…", input = "hello there").didFallback)
        assertTrue(TranscriptCleanupPrompt.check(". . .", input = "hello there").didFallback)
        assertTrue(TranscriptCleanupPrompt.check("?!", input = "hello there").didFallback)
    }

    @Test
    fun keepsInputForAssistantStyleReplies() {
        val verdict = TranscriptCleanupPrompt.check(
            "The user is asking how to cancel a gym membership.",
            input = "how do i cancel my gym membership",
        )
        assertTrue(verdict.didFallback)
        assertTrue(
            TranscriptCleanupPrompt.check(
                "**Analysis:** remove filler words.",
                input = "um send it",
            ).didFallback,
        )
        assertTrue(
            TranscriptCleanupPrompt.check(
                "Action Plan: schedule meeting",
                input = "schedule meeting",
            ).didFallback,
        )
    }

    @Test
    fun keepsInputWhenReplyIsMuchLonger() {
        val answer = "Call the front desk and ask for a cancellation form. ".repeat(6)
        assertTrue(TranscriptCleanupPrompt.check(answer, input = "cancel my gym membership").didFallback)
    }

    @Test
    fun stripsThinkBlocksAndFences() {
        assertEquals(
            "Send it to Priya.",
            TranscriptCleanupPrompt.check(
                "<think>\nhmm\n</think>\n```\nSend it to Priya.\n```",
                input = "send it to priya",
            ).text,
        )
        assertEquals(
            "Send it to Priya.",
            TranscriptCleanupPrompt.check(
                "Send it to Priya.<think>unclosed reasoning",
                input = "send it to priya",
            ).text,
        )
    }

    @Test
    fun stripsLeakedModelMarker() {
        assertEquals(
            "Send it to Priya.",
            TranscriptCleanupPrompt.check("model\nSend it to Priya.", input = "send it to priya").text,
        )
        assertEquals(
            "model\nNumber two.",
            TranscriptCleanupPrompt.check("model\nNumber two.", input = "model number two").text,
        )
    }

    @Test
    fun stripsLeakedAppContextMarkersAndEchoedPromptParagraph() {
        val firstParagraph = TranscriptCleanupPrompt.SYSTEM_PROMPT.split("\n\n").first()
        assertEquals(
            "Send it to Priya.",
            TranscriptCleanupPrompt.stripLeadingMarkers(
                "</APP-CONTEXT>\n$firstParagraph\nSend it to Priya.",
                input = "send it to priya",
            ),
        )
    }

    @Test
    fun keepsAHeadingTheUserDictated() {
        assertEquals(
            "Output: Send the revised agenda.",
            TranscriptCleanupPrompt.check(
                "Output: Send the revised agenda.",
                input = "output: send the revised agenda",
            ).text,
        )
        assertEquals(
            "Send it to Priya.",
            TranscriptCleanupPrompt.check("Output: Send it to Priya.", input = "send it to priya").text,
        )
    }

    @Test
    fun keepsInputWhenTheModelAnswersInsteadOfCleaning() {
        val input = "what time is the next train to boston"
        assertTrue(TranscriptCleanupPrompt.check("I don't have access to train schedules.", input = input).didFallback)
        assertFalse(TranscriptCleanupPrompt.check("What time is the next train to Boston?", input = input).didFallback)
    }

    @Test
    fun normalizesWhitespaceAndPunctuation() {
        assertEquals(
            "Hello, world!\n\nSecond paragraph.",
            TranscriptCleanupPrompt.normalize("Hello ,   world !\r\n\r\n\r\nSecond paragraph.  "),
        )
        assertEquals(
            "See v1.2 at foo.com.",
            TranscriptCleanupPrompt.normalize("See v1.2 at foo.com ."),
        )
    }

    @Test
    fun stripsEndOfTextAndBoldOnlyLines() {
        assertEquals(
            "Quarterly Review",
            TranscriptCleanupPrompt.stripWrappers("**Quarterly Review** [end of text]", input = "quarterly review"),
        )
    }

    // ────────────── CleanupDeviceCompatibility & Store tests ──────────────

    @Test
    fun ramGateMatchesThreshold() {
        assertEquals(5_500_000_000L, CleanupDeviceCompatibility.MIN_REQUIRED_RAM_BYTES)
        assertFalse(CleanupDeviceCompatibility.isRamSupported(4_000_000_000L))
        assertTrue(CleanupDeviceCompatibility.isRamSupported(5_500_000_000L))
        assertTrue(CleanupDeviceCompatibility.isRamSupported(6_000_000_000L))
    }

    @Test
    fun pinnedReleasePointsToRealGgufMetadata() {
        val release = CleanupModelRelease.qwen08V12Gguf
        assertEquals("Muesli-HQ/qwen35-0.8b-muesli-cleanup-v12-gguf", release.repo)
        assertEquals("0e6b7446a64b170881bfe1af4b3ba892d18ecf3a", release.revision)
        assertEquals(1, release.files.size)
        val file = release.files.single()
        assertEquals(529_296_832L, file.size)
        assertEquals(
            "https://huggingface.co/Muesli-HQ/qwen35-0.8b-muesli-cleanup-v12-gguf/resolve/0e6b7446a64b170881bfe1af4b3ba892d18ecf3a/qwen35-0.8b-muesli-v12-Q4_K_M.gguf",
            release.remoteUrl(file),
        )
    }

    @Test
    fun storeReportsUnsupportedOnLowRamAndWhenRuntimeUnavailable() {
        val root = tmp.newFolder("cleanup-unsupported")
        val lowRamStore = CleanupModelStore(
            rootDir = root,
            totalRamBytes = 4_000_000_000L,
            runtimeAvailable = true,
        )
        val lowRamState = lowRamStore.state.value as CleanupModelStore.State.Unsupported
        assertTrue(lowRamState.isRamLimited)

        val noRuntimeStore = CleanupModelStore(
            rootDir = root,
            totalRamBytes = 6_000_000_000L,
            runtimeAvailable = false,
        )
        val noRuntimeState = noRuntimeStore.state.value as CleanupModelStore.State.Unsupported
        assertFalse(noRuntimeState.isRamLimited)
    }

    @Test
    fun sha256AndInstallCheckWorkEndToEnd() {
        val root = tmp.newFolder("cleanup-files")
        val content = "test-model-bytes".toByteArray(Charsets.UTF_8)
        val expectedHash = sha256Hex(content)
        val release = CleanupModelRelease(
            name = "Test Cleanup",
            repo = "Muesli-HQ/test-cleanup",
            revision = "rev123",
            format = "GGUF",
            files = listOf(CleanupModelRelease.ModelFile("model.gguf", content.size.toLong(), expectedHash)),
        )
        val dir = CleanupModelFiles.directory(release, root)
        dir.mkdirs()
        val file = File(dir, "model.gguf")
        file.writeBytes(content)

        assertFalse(CleanupModelFiles.isInstalled(release, root))
        assertEquals(expectedHash, CleanupModelFiles.sha256(file))

        File(dir, CleanupModelFiles.MARKER_NAME).writeText("rev123", Charsets.UTF_8)
        assertTrue(CleanupModelFiles.isInstalled(release, root))

        CleanupModelFiles.removeAll(release, root)
        assertFalse(CleanupModelFiles.isInstalled(release, root))
    }

    @Test
    fun storeDownloadsAndVerifiesMatchingDigest() {
        val payload = "hello-gguf-payload"
        val bytes = payload.toByteArray(Charsets.UTF_8)
        val hash = sha256Hex(bytes)

        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody(payload))
        server.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val release = CleanupModelRelease(
                name = "Test",
                repo = "Muesli-HQ/test",
                revision = "rev-ok",
                format = "GGUF",
                files = listOf(CleanupModelRelease.ModelFile("model.gguf", bytes.size.toLong(), hash)),
            )
            val root = tmp.newFolder("store-ok")
            val store = CleanupModelStore(
                rootDir = root,
                totalRamBytes = 6_000_000_000L,
                release = release,
                runtimeAvailable = true,
                scope = scope,
                urlResolver = { "$baseUrl/${it.path}" },
            )
            assertTrue(store.state.value is CleanupModelStore.State.NotDownloaded)
            store.download()
            val deadline = System.currentTimeMillis() + 5_000L
            while (store.state.value is CleanupModelStore.State.Downloading ||
                store.state.value is CleanupModelStore.State.Verifying
            ) {
                if (System.currentTimeMillis() > deadline) break
                Thread.sleep(20)
            }
            assertEquals(CleanupModelStore.State.Ready, store.state.value)
            assertTrue(CleanupModelFiles.isInstalled(release, root))
        } finally {
            scope.cancel()
            server.shutdown()
        }
    }

    @Test
    fun storeFailsOnChecksumMismatch() {
        val payload = "corrupted-payload"
        val bytes = payload.toByteArray(Charsets.UTF_8)
        val badHash = "0".repeat(64)

        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody(payload))
        server.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val release = CleanupModelRelease(
                name = "Test",
                repo = "Muesli-HQ/test-bad",
                revision = "rev-bad",
                format = "GGUF",
                files = listOf(CleanupModelRelease.ModelFile("model.gguf", bytes.size.toLong(), badHash)),
            )
            val root = tmp.newFolder("store-bad")
            val store = CleanupModelStore(
                rootDir = root,
                totalRamBytes = 6_000_000_000L,
                release = release,
                runtimeAvailable = true,
                scope = scope,
                urlResolver = { "$baseUrl/${it.path}" },
            )
            store.download()
            val deadline = System.currentTimeMillis() + 5_000L
            while (store.state.value is CleanupModelStore.State.Downloading ||
                store.state.value is CleanupModelStore.State.Verifying
            ) {
                if (System.currentTimeMillis() > deadline) break
                Thread.sleep(20)
            }
            val failed = store.state.value as CleanupModelStore.State.Failed
            assertTrue(failed.message.contains("checksum", ignoreCase = true))
            assertFalse(CleanupModelFiles.isInstalled(release, root))
        } finally {
            scope.cancel()
            server.shutdown()
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
}
