package com.phequals7.muesli.model

import com.phequals7.muesli.engine.TinyAsrEvent
import com.phequals7.muesli.engine.TinyAsrTextFormatting
import com.phequals7.muesli.engine.TinyAsrWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TinyAsrPackCatalogTest {

    @Test
    fun `catalog contains all 38 unique packs`() {
        assertEquals(38, TinyAsrPackCatalog.allPacks.size)
        val ids = TinyAsrPackCatalog.allPacks.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun `default pack is en-ru-uk with expected files and size`() {
        val pack = TinyAsrPackCatalog.defaultPack
        assertEquals("en-ru-uk", pack.id)
        assertEquals("en-ru-uk.tzf", pack.modelFileName)
        assertEquals("en-ru-uk.tzf.gz", pack.compressedModelFileName)
        assertEquals(40, pack.totalDownloadSizeMB)
        assertEquals("~40 MB", pack.estimatedSizeLabel)
        assertEquals(
            setOf("en-ru-uk.tzf", "silero_vad.onnx", "tinylid.bin", "tinypar.tpar"),
            pack.installedFiles,
        )
        assertEquals(
            setOf("en-ru-uk.tzf.gz", "silero_vad.onnx.gz", "tinylid.bin.gz", "tinypar.tpar.gz"),
            pack.compressedFiles,
        )
    }

    @Test
    fun `allLanguageNames is sorted distinct and non-empty`() {
        val names = TinyAsrPackCatalog.allLanguageNames
        assertEquals(names.distinct().sorted(), names)
        assertTrue(names.contains("English"))
        assertTrue(names.contains("Chinese (Simplified)"))
        assertTrue(names.contains("Chinese (Traditional)"))
        assertTrue(names.contains("Kurdish (Kurmanji)"))
        assertTrue(names.contains("Kurdish (Sorani)"))
        assertTrue(names.contains("Uzbek (Cyrillic)"))
        assertEquals(81, names.size)
    }

    @Test
    fun `all packs have valid metadata and remote URLs`() {
        for (pack in TinyAsrPackCatalog.allPacks) {
            assertTrue("blank id", pack.id.isNotBlank())
            assertTrue("blank title for ${pack.id}", pack.title.isNotBlank())
            assertTrue("empty languageCodes for ${pack.id}", pack.languageCodes.isNotEmpty())
            assertTrue("empty languageNames for ${pack.id}", pack.languageNames.isNotEmpty())
            assertTrue("non-positive size for ${pack.id}", pack.modelSizeMB > 0.0)
            val url = TinyAsrPackCatalog.remoteUrl(pack.compressedModelFileName)
            assertTrue(url.startsWith("https://huggingface.co/TelegramMessenger/TinyASR/resolve/"))
            assertTrue(url.endsWith("/models/${pack.id}.tzf.gz"))
        }
    }

    @Test
    fun `matches searches id title language names and codes case insensitively`() {
        val pack = TinyAsrPackCatalog.pack("uz")!!
        assertTrue(pack.matches(""))
        assertTrue(pack.matches("   "))
        assertTrue(pack.matches("UZ"))
        assertTrue(pack.matches("uzbek"))
        assertTrue(pack.matches("cyrillic"))
        assertTrue(pack.matches("uz-latn"))
        assertFalse(pack.matches("japanese"))
    }

    @Test
    fun `recommendedPack routes special locales and falls back to default`() {
        assertEquals("nl-sv-no-da-is-af", TinyAsrPackCatalog.recommendedPack(listOf("nb-NO")).id)
        assertEquals("nl-sv-no-da-is-af", TinyAsrPackCatalog.recommendedPack(listOf("nn_NO")).id)
        assertEquals("yue", TinyAsrPackCatalog.recommendedPack(listOf("yue-Hant-HK")).id)
        assertEquals("bn", TinyAsrPackCatalog.recommendedPack(listOf("bn-BD")).id)
        assertEquals("fa", TinyAsrPackCatalog.recommendedPack(listOf("fa-IR")).id)
        assertEquals("zh", TinyAsrPackCatalog.recommendedPack(listOf("zh-Hant-TW")).id)
        assertEquals("en-ru-uk", TinyAsrPackCatalog.recommendedPack(listOf("xx-ZZ")).id)
    }

    @Test
    fun `spokenLanguageKey groups script variants and keeps Kurdish dialects distinct`() {
        assertEquals(
            TinyAsrPackCatalog.spokenLanguageKey("zh-Hans"),
            TinyAsrPackCatalog.spokenLanguageKey("zh-Hant"),
        )
        assertEquals(
            TinyAsrPackCatalog.spokenLanguageKey("sr"),
            TinyAsrPackCatalog.spokenLanguageKey("sr_latn"),
        )
        assertEquals(
            setOf("ku-kurmanji", "ku-sorani"),
            TinyAsrPackCatalog.distinctSpokenLanguageKeys(listOf("ku-Kurmanji", "ku-Sorani")),
        )
        assertEquals(
            setOf("ar"),
            TinyAsrPackCatalog.distinctSpokenLanguageKeys(TinyAsrPackCatalog.pack("ar")!!.languageCodes),
        )
    }

    @Test
    fun `preferredLanguage and orderedCandidates honor script and dialect preferences`() {
        assertEquals(
            "zh-Hant",
            TinyAsrPackCatalog.preferredLanguage(listOf("zh-Hans", "zh-Hant"), listOf("zh-Hant-TW")),
        )
        assertEquals(
            "sr_latn",
            TinyAsrPackCatalog.preferredLanguage(listOf("sr", "sr_latn"), listOf("sr-Latn-RS")),
        )
        assertEquals(
            "no-Nynorsk",
            TinyAsrPackCatalog.preferredLanguage(listOf("no-Bokmål", "no-Nynorsk"), listOf("nn-NO")),
        )
        assertEquals(
            "ku-Sorani",
            TinyAsrPackCatalog.preferredLanguage(listOf("ku-Kurmanji", "ku-Sorani"), listOf("ckb-IQ")),
        )
        assertEquals(
            listOf("nl", "sv", "no-Nynorsk", "no-Bokmål", "da"),
            TinyAsrPackCatalog.orderedCandidates(
                listOf("nl", "sv", "no-Bokmål", "no-Nynorsk", "da"),
                listOf("nn-NO"),
            ),
        )
    }

    @Test
    fun `validLanguageOverride accepts pack codes and rejects invalid or blank`() {
        val pack = TinyAsrPackCatalog.pack("ku")!!
        assertEquals("ku-Sorani", TinyAsrPackCatalog.validLanguageOverride("ku-Sorani", pack))
        assertNull(TinyAsrPackCatalog.validLanguageOverride("ku", pack))
        assertNull(TinyAsrPackCatalog.validLanguageOverride("en", pack))
        assertNull(TinyAsrPackCatalog.validLanguageOverride("", pack))
        assertNull(TinyAsrPackCatalog.validLanguageOverride(null, pack))
    }

    @Test
    fun `text formatting honors join and paragraph breaks`() {
        val words = listOf(
            TinyAsrWord("Hello,", 0.0, 0.3),
            TinyAsrWord("world.", 0.3, 0.6),
            TinyAsrWord("\n\n", 0.6, 0.6, join = true),
            TinyAsrWord("你", 0.7, 0.8),
            TinyAsrWord("好", 0.8, 0.9, join = true),
        )
        assertEquals("Hello, world.\n\n你好", TinyAsrTextFormatting.format(words))
    }

    @Test
    fun `parseEvents decodes commit partial replace and eou`() {
        val json = """
            [
              {"type":"commit","words":[{"text":"Hello","start":0.1,"end":0.4}]},
              {"type":"partial","open":[{"text":"world","start":0.5,"end":0.8}],"tail":[]},
              {"type":"eou","at":1.2,"p":0.91},
              {"type":"replace","words":[{"text":"Hello","start":0.1,"end":0.4},{"text":"world.","start":0.5,"end":0.8}]}
            ]
        """.trimIndent()
        val events = TinyAsrTextFormatting.parseEvents(json)
        assertEquals(4, events.size)
        assertTrue(events[0] is TinyAsrEvent.Commit)
        assertTrue(events[1] is TinyAsrEvent.Partial)
        assertTrue(events[2] is TinyAsrEvent.Eou)
        assertTrue(events[3] is TinyAsrEvent.Replace)
        assertNotNull((events[2] as TinyAsrEvent.Eou).probability)
        assertEquals(0.91, (events[2] as TinyAsrEvent.Eou).probability, 1e-6)
    }
}
