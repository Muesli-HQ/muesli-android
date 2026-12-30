package com.phequals7.muesli.utils

import com.phequals7.muesli.data.entity.CustomWord
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Post-processing step that replaces transcribed words with entries from
 * the user's personal dictionary. Only vocabulary entries participate in fuzzy matching.
 *
 * Ported from muesli-ios/Shared/CustomWordMatcher.swift.
 *
 * Matching stages (first match wins):
 * 1. Exact case-insensitive match (shortcut triggers win ties, then vocabulary words,
 *    with literal spelling preference among vocabulary case variants, then exact-only aliases)
 * 2. Possessive base match for vocabulary entries (`'s` / `’s`)
 * 3. Fuzzy agreement across whole tokens at the entry's configured threshold
 *    (Jaro-Winkler + optimal-string-alignment edit-distance & length coverage guards)
 */
object CustomWordMatcher {

    const val KIND_VOCABULARY = "vocabulary"
    const val KIND_SHORTCUT = "shortcut"

    private val jsonCodec = Json { ignoreUnknownKeys = true }
    private val stringListSerializer = ListSerializer(String.serializer())
    private val boundaryPunctuation = ".,!?;:\"'()[]{}".toSet()

    fun encodeAliases(aliases: List<String>): String =
        jsonCodec.encodeToString(stringListSerializer, aliases)

    fun decodeAliases(json: String): List<String> {
        if (json.isBlank()) return emptyList()
        return runCatching {
            jsonCodec.decodeFromString(stringListSerializer, json)
        }.getOrDefault(emptyList())
    }

    private class Entry(
        val replacement: String,
        val matchingThreshold: Double?,
        val tokens: List<String>,
        val normalizedPhrase: String,
        val kind: String,
        val isShortcutTrigger: Boolean,
        val extraWords: Int,
        val hasPossessive: Boolean,
        val hasBoundaryPunctuation: Boolean,
    ) {
        companion object {
            fun create(
                word: String,
                replacement: String,
                kind: String,
                matchingThreshold: Double?,
                isShortcutTrigger: Boolean,
            ): Entry? {
                val phrase = word.trim { it.isWhitespace() }
                if (phrase.isEmpty()) return null
                val first = phrase.first()
                val last = phrase.last()
                val normalizedPhrase = phrase.lowercase(Locale.ROOT)
                val tokens = normalizedPhrase.split(' ')
                val hasPossessive = possessiveSuffix(normalizedPhrase) != null
                val outputWords = replacement.split(' ')
                // Reuse only plain vocabulary phrases. Formatted expansions are literal.
                val extraWords = if (
                    kind == KIND_VOCABULARY &&
                    outputWords.size > tokens.size &&
                    outputWords.all { it.isNotEmpty() && it.none(Char::isWhitespace) }
                ) {
                    outputWords.size - tokens.size
                } else {
                    0
                }
                val hasBoundaryPunctuation =
                    isBoundaryPunctuation(first) || isBoundaryPunctuation(last)
                return Entry(
                    replacement = replacement,
                    matchingThreshold = matchingThreshold,
                    tokens = tokens,
                    normalizedPhrase = normalizedPhrase,
                    kind = kind,
                    isShortcutTrigger = isShortcutTrigger,
                    extraWords = extraWords,
                    hasPossessive = hasPossessive,
                    hasBoundaryPunctuation = hasBoundaryPunctuation,
                )
            }
        }
    }

    private enum class Neighbor { SPOKEN, CORRECTED, PROTECTED }

    /**
     * Compare the actual results of neighboring matches, so shortcuts and words that
     * will be rewritten can never be swallowed by a vocabulary expansion.
     */
    private class Expansion(
        val range: IntRange, // inclusive start..endInclusive
        val extra: Int,
        val allowsFollowing: Boolean,
    ) {
        fun reuseNeighbors(
            output: MutableList<String>,
            reusable: List<Neighbor>,
            omitted: MutableSet<Int>,
        ) {
            val parts = range.mapNotNull { tokenParts(output[it]) }
            val rangeCount = range.last - range.first + 1
            if (parts.size != rangeCount || !preservesPhraseBoundaryPunctuation(parts)) return

            // Match the prefix and suffix independently: "New nyc" supplies
            // only one of the two extra words in "New York City".
            fun matchingLengths(before: Boolean, limit: Int): List<Int> {
                if (limit <= 0) return listOf(0)
                val lengths = mutableListOf(0)
                for (count in 1..limit) {
                    val neighborStart = if (before) range.first - count else range.last + 1
                    val neighborEnd = if (before) range.first else range.last + 1 + count
                    val copiedStart = if (before) range.first else range.last - count + 1
                    var allMatch = true
                    for (offset in 0 until count) {
                        val neighbor = neighborStart + offset
                        val target = copiedStart + offset
                        if (omitted.contains(neighbor) || reusable[neighbor] == Neighbor.PROTECTED) {
                            allMatch = false
                            break
                        }
                        if (!before && reusable[neighbor] != Neighbor.SPOKEN) {
                            allMatch = false
                            break
                        }
                        val part = tokenParts(output[neighbor])
                        if (part == null) {
                            allMatch = false
                            break
                        }
                        val prefixOk = part.prefix.isEmpty() || (before && neighbor == neighborStart)
                        val suffixOk = part.suffix.isEmpty() || (!before && neighbor == neighborEnd - 1)
                        if (!prefixOk || !suffixOk || !part.core.equals(output[target], ignoreCase = true)) {
                            allMatch = false
                            break
                        }
                    }
                    if (allMatch) lengths.add(count)
                }
                return lengths
            }

            val leftLimit = if (parts[0].prefix.isEmpty()) min(extra, range.first) else 0
            val rightLimit = if (allowsFollowing && parts[parts.lastIndex].suffix.isEmpty()) {
                min(extra, output.size - (range.last + 1))
            } else {
                0
            }
            val left = matchingLengths(before = true, limit = leftLimit)
            val right = matchingLengths(before = false, limit = rightLimit)
            var bestLeft = 0
            var bestRight = 0
            var rightIndex = 0
            for (leftCount in left.asReversed()) {
                while (rightIndex + 1 < right.size && leftCount + right[rightIndex + 1] <= extra) {
                    rightIndex++
                }
                val rightCount = right[rightIndex]
                if (leftCount + rightCount > bestLeft + bestRight) {
                    bestLeft = leftCount
                    bestRight = rightCount
                }
            }

            if (bestLeft > 0) {
                val start = range.first - bestLeft
                val prefix = tokenParts(output[start])?.prefix.orEmpty()
                output[range.first] = prefix + output[range.first]
                for (i in start until range.first) omitted.add(i)
            }
            if (bestRight > 0) {
                val endExclusive = range.last + 1 + bestRight
                val suffix = tokenParts(output[endExclusive - 1])?.suffix.orEmpty()
                output[range.last] = output[range.last] + suffix
                for (i in (range.last + 1) until endExclusive) omitted.add(i)
            }
        }
    }

    private data class TokenParts(
        val prefix: String,
        val core: String,
        val suffix: String,
    )

    private data class MatchResult(
        val text: String,
        val consumed: Int,
        val entry: Entry,
        val possessive: Boolean = false,
    )

    /** Layout outside the matched tokens may already be part of the preferred value. */
    private fun alreadyPresent(replacement: String, text: String, start: Int, end: Int): Boolean {
        val matched = text.substring(start, end)
        if (matched == replacement) return true
        if (replacement.isEmpty()) return false
        if (!replacement.first().isWhitespace() && !replacement.last().isWhitespace()) return false
        val leading = replacement.takeWhile(Char::isWhitespace)
        val afterLeading = replacement.substring(leading.length)
        if (!afterLeading.startsWith(matched)) return false
        val trailing = afterLeading.substring(matched.length)
        return trailing.all(Char::isWhitespace) &&
            text.substring(0, start).endsWith(leading) &&
            text.substring(end).startsWith(trailing)
    }

    fun apply(text: String, customWords: List<CustomWord>): String {
        if (text.isEmpty() || customWords.isEmpty()) return text

        val enabledWords = customWords.filter { it.isEnabled }
        val primaryEntries = enabledWords.mapNotNull { cw ->
            val resolvedReplacement = if (cw.kind == KIND_SHORTCUT) cw.replacement ?: "" else cw.targetWord
            Entry.create(
                word = cw.word,
                replacement = resolvedReplacement,
                kind = cw.kind,
                matchingThreshold = if (cw.kind == KIND_VOCABULARY) cw.matchingThreshold else null,
                isShortcutTrigger = cw.kind == KIND_SHORTCUT,
            )
        }
        val aliasEntries = enabledWords.flatMap { cw ->
            val resolvedReplacement = if (cw.kind == KIND_SHORTCUT) cw.replacement ?: "" else cw.targetWord
            decodeAliases(cw.aliasesJson).mapNotNull { alias ->
                Entry.create(
                    word = alias,
                    replacement = resolvedReplacement,
                    kind = cw.kind,
                    matchingThreshold = null,
                    isShortcutTrigger = false,
                )
            }
        }

        // Priority: exact shortcut triggers first, then primary vocabulary words, then exact-only aliases.
        val entries = primaryEntries.filter { it.isShortcutTrigger } +
            primaryEntries.filter { !it.isShortcutTrigger } +
            aliasEntries
        if (entries.isEmpty()) return text

        val entriesByTokenCount = entries.groupBy { it.tokens.size }
        val tokenCounts = entriesByTokenCount.keys.sortedDescending()
        val checkOverlap = entries.any { it.extraWords > 0 }

        // Preserve layout outside each run, and never expand a phrase across a paragraph or tab.
        val output = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            if (isNonSpaceWhitespace(text[i])) {
                val sepStart = i
                while (i < text.length && isNonSpaceWhitespace(text[i])) i++
                output.append(text, sepStart, i)
            } else {
                val runStart = i
                while (i < text.length && !isNonSpaceWhitespace(text[i])) i++
                output.append(
                    applyInRun(
                        run = text.substring(runStart, i),
                        tokenCounts = tokenCounts,
                        entriesByTokenCount = entriesByTokenCount,
                        checkOverlap = checkOverlap,
                    ),
                )
            }
        }
        return output.toString()
    }

    private fun isNonSpaceWhitespace(ch: Char): Boolean = ch.isWhitespace() && ch != ' '

    private fun applyInRun(
        run: String,
        tokenCounts: List<Int>,
        entriesByTokenCount: Map<Int, List<Entry>>,
        checkOverlap: Boolean,
    ): String {
        val words = run.split(' ')
        val tokenStarts = IntArray(words.size)
        val tokenEnds = IntArray(words.size)
        var offset = 0
        for (idx in words.indices) {
            tokenStarts[idx] = offset
            offset += words[idx].length
            tokenEnds[idx] = offset
            offset += 1 // space separator
        }

        val output = mutableListOf<String>()
        val reusable = if (checkOverlap) mutableListOf<Neighbor>() else null
        val expansions = if (checkOverlap) mutableListOf<Expansion>() else null
        var index = 0

        while (index < words.size) {
            val match = findBestMatch(
                run = run,
                words = words,
                tokenStarts = tokenStarts,
                tokenEnds = tokenEnds,
                startingAt = index,
                tokenCounts = tokenCounts,
                entriesByTokenCount = entriesByTokenCount,
            )

            if (match == null) {
                output.add(words[index])
                reusable?.add(Neighbor.SPOKEN)
                index += 1
                continue
            }

            if (checkOverlap && reusable != null && expansions != null) {
                val source = run.substring(tokenStarts[index], tokenEnds[index + match.consumed - 1])
                val spoken = match.entry.kind == KIND_VOCABULARY &&
                    source.equals(match.text, ignoreCase = true)
                val start = output.size
                val rendered = match.text.split(' ')
                output.addAll(rendered)
                val neighbor = when {
                    spoken -> Neighbor.SPOKEN
                    match.entry.kind == KIND_VOCABULARY && rendered.size <= match.consumed -> Neighbor.CORRECTED
                    else -> Neighbor.PROTECTED
                }
                repeat(rendered.size) { reusable.add(neighbor) }
                if (match.entry.extraWords > 0) {
                    expansions.add(
                        Expansion(
                            range = start until output.size,
                            extra = match.entry.extraWords,
                            allowsFollowing = !match.possessive,
                        ),
                    )
                }
            } else {
                output.add(match.text)
            }
            index += match.consumed
        }

        if (expansions.isNullOrEmpty() || reusable == null) {
            return output.joinToString(" ")
        }
        val omitted = mutableSetOf<Int>()
        for (expansion in expansions) {
            expansion.reuseNeighbors(output, reusable, omitted)
        }
        return output.indices
            .filterNot { omitted.contains(it) }
            .joinToString(" ") { output[it] }
    }

    private fun findBestMatch(
        run: String,
        words: List<String>,
        tokenStarts: IntArray,
        tokenEnds: IntArray,
        startingAt: Int,
        tokenCounts: List<Int>,
        entriesByTokenCount: Map<Int, List<Entry>>,
    ): MatchResult? {
        var possessiveMatch: MatchResult? = null
        var longestFuzzyMatch: MatchResult? = null

        for (count in tokenCounts) {
            if (count <= 0 || startingAt + count > words.size) continue
            val entries = entriesByTokenCount[count] ?: continue

            val phrase = run.substring(tokenStarts[startingAt], tokenEnds[startingAt + count - 1])
            exactMatch(phrase, entries, count)?.let { return it }

            val parts = ArrayList<TokenParts>(count)
            var allHaveCore = true
            for (i in 0 until count) {
                val p = tokenParts(words[startingAt + i])
                if (p == null) {
                    allHaveCore = false
                    break
                }
                parts.add(p)
            }
            if (!allHaveCore) continue

            val ending = possessiveSuffix(parts[count - 1].core)
            if (possessiveMatch == null && ending != null) {
                val trailing = parts[count - 1].suffix
                val baseEnd = phrase.length - ending.length - trailing.length
                if (baseEnd >= 0) {
                    val base = phrase.substring(0, baseEnd)
                    val baseMatch = exactMatch(base, entries, count, vocabularyOnly = true)
                    if (baseMatch != null) {
                        possessiveMatch = withPossessive(baseMatch, ending, trailing)
                    }
                }
            }

            if (longestFuzzyMatch != null || possessiveMatch != null || !preservesPhraseBoundaryPunctuation(parts)) {
                continue
            }

            val candidateTokens = parts.map { it.core.lowercase(Locale.ROOT) }
            val baseTokens = if (ending != null) {
                candidateTokens.toMutableList().also {
                    it[count - 1] = it[count - 1].dropLast(ending.length)
                }
            } else {
                candidateTokens
            }

            var bestEntry: Entry? = null
            var bestScore = 0.0
            for (entry in entries) {
                val tokens = if (entry.hasPossessive) candidateTokens else baseTokens
                val score = calculateSimilarity(tokens, entry) ?: continue
                if (score > bestScore) {
                    bestScore = score
                    bestEntry = entry
                }
            }

            if (bestEntry != null) {
                val base = MatchResult(
                    text = parts[0].prefix + bestEntry.replacement,
                    consumed = count,
                    entry = bestEntry,
                )
                longestFuzzyMatch = withPossessive(
                    base = base,
                    ending = if (bestEntry.hasPossessive) null else ending,
                    trailing = parts[count - 1].suffix,
                )
            }
        }

        return possessiveMatch ?: longestFuzzyMatch
    }

    private fun exactMatch(
        phrase: String,
        entries: List<Entry>,
        count: Int,
        vocabularyOnly: Boolean = false,
    ): MatchResult? {
        val corePhrase = phrase.trim { isBoundaryPunctuation(it) }.lowercase(Locale.ROOT)
        var exactMatch: MatchResult? = null
        for (entry in entries) {
            if (vocabularyOnly && entry.kind != KIND_VOCABULARY) continue
            if (!entry.hasBoundaryPunctuation && entry.normalizedPhrase != corePhrase) continue
            val rangeStart = phrase.indexOf(entry.normalizedPhrase, ignoreCase = true)
            if (rangeStart < 0) continue
            val rangeEnd = rangeStart + entry.normalizedPhrase.length
            if (!allBoundaryPunctuation(phrase, 0, rangeStart) ||
                !allBoundaryPunctuation(phrase, rangeEnd, phrase.length)
            ) continue

            // Shortcuts come first. Among case variants of a vocabulary term,
            // prefer its existing literal spelling (e.g. distinct URL paths).
            if (entry.matchingThreshold != null && alreadyPresent(entry.replacement, phrase, rangeStart, rangeEnd)) {
                return MatchResult(text = phrase, consumed = count, entry = entry)
            }
            if (exactMatch == null) {
                exactMatch = MatchResult(
                    text = phrase.replaceRange(rangeStart, rangeEnd, entry.replacement),
                    consumed = count,
                    entry = entry,
                )
                if (entry.isShortcutTrigger) return exactMatch
            }
        }
        return exactMatch
    }

    private fun allBoundaryPunctuation(text: String, start: Int, end: Int): Boolean {
        for (i in start until end) {
            if (!isBoundaryPunctuation(text[i])) return false
        }
        return true
    }

    private fun possessiveSuffix(word: String): String? {
        if (word.length <= 2) return null
        val suffix = word.substring(word.length - 2)
        val lowered = suffix.lowercase(Locale.ROOT)
        return if (lowered == "'s" || lowered == "\u2019s") suffix else null
    }

    private fun withPossessive(base: MatchResult, ending: String?, trailing: String): MatchResult {
        val text = applyingPossessive(ending, base.text)
        return MatchResult(
            text = text + trailing,
            consumed = base.consumed,
            entry = base.entry,
            possessive = ending != null,
        )
    }

    private fun applyingPossessive(ending: String?, replacement: String): String {
        if (ending == null) return replacement
        // Put the suffix on the final word, inside saved punctuation or whitespace.
        val end = replacement.indexOfLast { !it.isWhitespace() && !isBoundaryPunctuation(it) }
        if (end < 0) return replacement
        val insertion = end + 1
        if (possessiveSuffix(replacement.substring(0, insertion)) != null) return replacement
        return replacement.substring(0, insertion) + ending + replacement.substring(insertion)
    }

    private fun preservesPhraseBoundaryPunctuation(parts: List<TokenParts>): Boolean {
        if (parts.size <= 1) return true
        for (i in parts.indices) {
            if (i > 0 && parts[i].prefix.isNotEmpty()) return false
            if (i < parts.lastIndex && parts[i].suffix.isNotEmpty()) return false
        }
        return true
    }

    private fun calculateSimilarity(candidateTokens: List<String>, entry: Entry): Double? {
        val threshold = entry.matchingThreshold ?: return null
        if (candidateTokens.size != entry.tokens.size) return null

        var total = 0.0
        for (i in entry.tokens.indices) {
            val candidate = candidateTokens[i]
            val target = entry.tokens[i]
            val candidateLength = candidate.length
            val targetLength = target.length
            if (candidateLength == 0 || targetLength == 0) return null

            // Even if every character in the shorter token matched, this is the
            // largest fraction of the combined characters those pairs could cover.
            val maximumCoverage =
                2.0 * min(candidateLength, targetLength) / (candidateLength + targetLength)
            if (maximumCoverage < threshold) return null

            val score = jaroWinklerSimilarity(candidate, target)
            if (score < threshold) return null

            val edits = spellingEdits(candidate, target)
            val editScore = 1.0 - edits.toDouble() / (candidateLength + targetLength)
            if (editScore < threshold) return null

            total += min(score, editScore)
        }
        return total / entry.tokens.size
    }

    /** Optimal string alignment distance counts a swapped adjacent pair as one edit. */
    private fun spellingEdits(candidate: String, target: String): Int {
        val n = candidate.length
        val m = target.length
        var beforePrevious = IntArray(m + 1) { it }
        var previous = IntArray(m + 1) { it }
        var row = IntArray(m + 1)

        for (i in 0 until n) {
            row[0] = i + 1
            for (j in 0 until m) {
                val substitution = if (candidate[i] == target[j]) 0 else 1
                var best = min(
                    min(row[j] + 1, previous[j + 1] + 1),
                    previous[j] + substitution,
                )
                if (i > 0 && j > 0 &&
                    candidate[i] == target[j - 1] &&
                    candidate[i - 1] == target[j]
                ) {
                    best = min(best, beforePrevious[j - 1] + 1)
                }
                row[j + 1] = best
            }
            val tmp = beforePrevious
            beforePrevious = previous
            previous = row
            row = tmp
        }
        return previous[m]
    }

    private fun tokenParts(token: String): TokenParts? {
        var start = 0
        var end = token.length

        while (start < end && isBoundaryPunctuation(token[start])) {
            start++
        }
        while (start < end && isBoundaryPunctuation(token[end - 1])) {
            end--
        }

        val core = token.substring(start, end)
        if (core.isEmpty()) return null

        return TokenParts(
            prefix = token.substring(0, start),
            core = core,
            suffix = token.substring(end),
        )
    }

    private fun isBoundaryPunctuation(character: Char): Boolean =
        boundaryPunctuation.contains(character)

    fun jaroWinklerSimilarity(s1: String, s2: String): Double {
        val jaro = jaroSimilarity(s1, s2)
        if (jaro <= 0.0) return 0.0

        val chars1 = s1.toCharArray()
        val chars2 = s2.toCharArray()
        val prefixLength = min(4, min(chars1.size, chars2.size))
        var commonPrefix = 0
        for (index in 0 until prefixLength) {
            if (chars1[index] == chars2[index]) {
                commonPrefix++
            } else {
                break
            }
        }

        return jaro + commonPrefix * 0.1 * (1.0 - jaro)
    }

    private fun jaroSimilarity(s1: String, s2: String): Double {
        val chars1 = s1.toCharArray()
        val chars2 = s2.toCharArray()

        if (chars1.isEmpty() && chars2.isEmpty()) return 1.0
        if (chars1.isEmpty() || chars2.isEmpty()) return 0.0
        if (chars1.contentEquals(chars2)) return 1.0

        val matchWindow = max(chars1.size, chars2.size) / 2 - 1
        if (matchWindow < 0) return 0.0

        val s1Matches = BooleanArray(chars1.size)
        val s2Matches = BooleanArray(chars2.size)
        var matches = 0.0
        var transpositions = 0.0

        for (i in chars1.indices) {
            val start = max(0, i - matchWindow)
            val end = min(chars2.size - 1, i + matchWindow)
            if (start > end) continue

            for (j in start..end) {
                if (s2Matches[j] || chars1[i] != chars2[j]) continue
                s1Matches[i] = true
                s2Matches[j] = true
                matches++
                break
            }
        }

        if (matches == 0.0) return 0.0

        var k = 0
        for (i in chars1.indices) {
            if (!s1Matches[i]) continue
            while (!s2Matches[k]) {
                k++
            }
            if (chars1[i] != chars2[k]) {
                transpositions++
            }
            k++
        }

        val m = matches
        val t = transpositions / 2.0
        return (m / chars1.size + m / chars2.size + (m - t) / m) / 3.0
    }
}
