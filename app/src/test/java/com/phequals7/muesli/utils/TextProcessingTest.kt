package com.phequals7.muesli.utils

import com.phequals7.muesli.data.entity.CustomWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextProcessingTest {

    @Test
    fun testFillerWordFilter() {
        val rawInput = "Uh hello, um, this is, you know, a simple test."
        val expectedOutput = "Hello, this is, a simple test."
        val processed = FillerWordFilter.apply(rawInput)
        assertEquals(expectedOutput, processed)
    }

    @Test
    fun testFillerWordFilterCapitalization() {
        val rawInput = "um test"
        val expectedOutput = "Test"
        val processed = FillerWordFilter.apply(rawInput)
        assertEquals(expectedOutput, processed)
    }

    @Test
    fun testJaroWinklerSimilarityExact() {
        val s1 = "muesli"
        val s2 = "muesli"
        val sim = CustomWordMatcher.jaroWinklerSimilarity(s1, s2)
        assertEquals(1.0, sim, 0.001)
    }

    @Test
    fun testCustomWordMatcherReplacements() {
        val customWords = listOf(
            CustomWord(word = "muesli", replacement = "MuesliApp", matchingThreshold = 0.85),
            CustomWord(word = "chatgpt", replacement = "ChatGPT", matchingThreshold = 0.8)
        )

        // Exact match replacement
        val input1 = "I love muesli app."
        val expected1 = "I love MuesliApp app."
        assertEquals(expected1, CustomWordMatcher.apply(input1, customWords))

        // Fuzzy match replacement: "musli" is highly similar to "muesli"
        val input2 = "I love musli app."
        val expected2 = "I love MuesliApp app."
        assertEquals(expected2, CustomWordMatcher.apply(input2, customWords))
    }

    @Test
    fun testEncodeAndDecodeAliases() {
        val aliases = listOf("mewsli", "musely", "New Yrok")
        val encoded = CustomWordMatcher.encodeAliases(aliases)
        assertEquals(aliases, CustomWordMatcher.decodeAliases(encoded))
        assertTrue(CustomWordMatcher.decodeAliases("").isEmpty())
        assertTrue(CustomWordMatcher.decodeAliases("not-json").isEmpty())
        assertTrue(CustomWordMatcher.decodeAliases("[]").isEmpty())
    }

    @Test
    fun testAliasesMatchExactOnlyNoFuzzy() {
        val customWords = listOf(
            CustomWord(
                word = "Muesli",
                kind = CustomWordMatcher.KIND_VOCABULARY,
                aliasesJson = CustomWordMatcher.encodeAliases(listOf("mewsli", "moose lee")),
            ),
        )

        // Exact alias matches (single and multi-word, case-insensitive)
        assertEquals("Try Muesli today.", CustomWordMatcher.apply("Try mewsli today.", customWords))
        assertEquals("Try Muesli today.", CustomWordMatcher.apply("Try Moose Lee today.", customWords))

        // Fuzzy near-miss against alias does NOT match (aliases are exact only)
        assertEquals("Try mewsla today.", CustomWordMatcher.apply("Try mewsla today.", customWords))

        // Primary vocabulary word still fuzzy matches
        assertEquals("Try Muesli today.", CustomWordMatcher.apply("Try musli today.", customWords))
    }

    @Test
    fun testShortcutsLiteralMultiLineAndPriorityOverVocabulary() {
        val customWords = listOf(
            CustomWord(
                word = "sig",
                replacement = "SignatureWord",
                kind = CustomWordMatcher.KIND_VOCABULARY,
            ),
            CustomWord(
                word = "sig",
                replacement = "Best regards,\nPranav",
                kind = CustomWordMatcher.KIND_SHORTCUT,
            ),
            CustomWord(
                word = "home address",
                replacement = "123 Main St\nSan Francisco, CA",
                kind = CustomWordMatcher.KIND_SHORTCUT,
            ),
        )

        // Shortcut wins over same-trigger vocabulary word and preserves literal newlines
        assertEquals(
            "Thanks. Best regards,\nPranav",
            CustomWordMatcher.apply("Thanks. sig", customWords),
        )

        // Shortcut does NOT fuzzy match
        assertEquals("sgi", CustomWordMatcher.apply("sgi", customWords))

        // Multi-word shortcut preserves literal multi-line formatting and trailing punctuation
        assertEquals(
            "Ship to 123 Main St\nSan Francisco, CA.",
            CustomWordMatcher.apply("Ship to home address.", customWords),
        )

        // Empty shortcut expansion removes trigger phrase
        val removeShortcut = listOf(
            CustomWord(word = "cancel that", replacement = "", kind = CustomWordMatcher.KIND_SHORTCUT),
        )
        assertEquals("Okay !", CustomWordMatcher.apply("Okay cancel that!", removeShortcut))
    }

    @Test
    fun testVocabularyLiteralCasePreference() {
        val customWords = listOf(
            CustomWord(word = "docs", replacement = "Docs", kind = CustomWordMatcher.KIND_VOCABULARY),
            CustomWord(word = "docs", replacement = "docs", kind = CustomWordMatcher.KIND_VOCABULARY),
        )

        // Prefers the variant whose literal spelling already matches the text
        assertEquals("open docs now", CustomWordMatcher.apply("open docs now", customWords))
        assertEquals("open Docs now", CustomWordMatcher.apply("open Docs now", customWords))
    }

    @Test
    fun testPossessivePreservation() {
        val customWords = listOf(
            CustomWord(word = "Muesli", kind = CustomWordMatcher.KIND_VOCABULARY),
            CustomWord(
                word = "nyc",
                replacement = "New York City",
                kind = CustomWordMatcher.KIND_VOCABULARY,
            ),
            CustomWord(
                word = "brb",
                replacement = "be right back",
                kind = CustomWordMatcher.KIND_SHORTCUT,
            ),
        )

        // Exact base + straight apostrophe inside trailing punctuation
        assertEquals("Muesli's, please.", CustomWordMatcher.apply("muesli's, please.", customWords))

        // Fuzzy base (transposition) + straight apostrophe
        assertEquals("I like Muesli's UI!", CustomWordMatcher.apply("I like meusli's UI!", customWords))

        // Curly apostrophe preserved
        assertEquals("Muesli\u2019s design.", CustomWordMatcher.apply("meusli\u2019s design.", customWords))

        // Quoted possessive keeps suffix inside trailing punctuation
        assertEquals("\"Muesli's.\"", CustomWordMatcher.apply("\"meusli's.\"", customWords))

        // Multi-word vocabulary expansion with possessive
        assertEquals("New York City's skyline", CustomWordMatcher.apply("nyc's skyline", customWords))

        // Shortcuts do not take possessive stripping
        assertEquals("brb's", CustomWordMatcher.apply("brb's", customWords))

        // Possessive suppresses following neighbor-overlap deduplication
        assertEquals("New York City's City", CustomWordMatcher.apply("nyc's City", customWords))
    }

    @Test
    fun testEditDistanceAndLengthCoverageSafetyGuard() {
        val customWords = listOf(
            CustomWord(word = "muesli", replacement = "Muesli", matchingThreshold = 0.85),
            CustomWord(word = "k8s", replacement = "Kubernetes", matchingThreshold = 0.85),
        )

        // "mues" vs "muesli": JW is ~0.933 (>= 0.85), but maximumCoverage is 8/10 = 0.80 (< 0.85) -> rejected
        assertEquals("I ate mues.", CustomWordMatcher.apply("I ate mues.", customWords))

        // "muesl" vs "muesli": maximumCoverage 10/11 = 0.909, editScore 10/11 = 0.909 -> accepted
        assertEquals("I ate Muesli.", CustomWordMatcher.apply("I ate muesl.", customWords))

        // "k8s123" vs "k8s": weak length ratio rejected
        assertEquals("using k8s123", CustomWordMatcher.apply("using k8s123", customWords))

        // "meusli" vs "muesli": adjacent swap is 1 OSA edit -> editScore 11/12 = 0.917 -> accepted
        assertEquals("I love Muesli.", CustomWordMatcher.apply("I love meusli.", customWords))

        // Completely different tail rejected by edit-distance guard
        val cat = listOf(CustomWord(word = "cat", replacement = "Cat", matchingThreshold = 0.85))
        assertEquals("a car", CustomWordMatcher.apply("a car", cat))
    }

    @Test
    fun testNeighborOverlapDeduplication() {
        val customWords = listOf(
            CustomWord(word = "nyc", replacement = "New York City", kind = CustomWordMatcher.KIND_VOCABULARY),
        )

        // Prefix overlap
        assertEquals("Going to New York City.", CustomWordMatcher.apply("Going to New nyc.", customWords))

        // Suffix overlap
        assertEquals("Leaving New York City today.", CustomWordMatcher.apply("Leaving nyc City today.", customWords))

        // Both prefix and suffix overlap (1 + 1 <= extra=2)
        assertEquals("New York City", CustomWordMatcher.apply("New nyc City", customWords))

        // Shortcut expansions stay literal (no neighbor deduplication)
        val shortcutWords = listOf(
            CustomWord(word = "nyc", replacement = "New York City", kind = CustomWordMatcher.KIND_SHORTCUT),
        )
        assertEquals("New New York City", CustomWordMatcher.apply("New nyc", shortcutWords))
    }

    @Test
    fun testWhitespaceNewlineAndTabPreservation() {
        val customWords = listOf(
            CustomWord(word = "muesli", replacement = "Muesli", kind = CustomWordMatcher.KIND_VOCABULARY),
            CustomWord(word = "new york", replacement = "New York", kind = CustomWordMatcher.KIND_VOCABULARY),
        )

        val input = "first\tmuesli\n\nsecond  muesli\r\nnew\nyork"
        // Phrase "new york" must NOT match across a newline, and \t, \n\n, \r\n, double spaces stay intact
        val expected = "first\tMuesli\n\nsecond  Muesli\r\nnew\nyork"
        assertEquals(expected, CustomWordMatcher.apply(input, customWords))
    }
}
