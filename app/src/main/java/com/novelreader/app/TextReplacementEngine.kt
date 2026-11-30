package com.novelreader.app

import org.json.JSONArray
import org.json.JSONException
import java.util.ArrayList
import java.util.Collections
import java.util.HashMap
import java.util.HashSet

/** Literal and pattern replacements over the original text. */
object TextReplacementEngine {
    private var cachedJson: String? = null
    private var cachedSuffixes: String? = null
    private var cachedRules: CompiledRules? = null

    @JvmStatic
    @Throws(JSONException::class)
    fun transform(text: String?, rulesJson: String?, suffixTable: String): String =
        transformText(text, loadRules(rulesJson, suffixTable))

    internal fun coveredRules(rulesJson: String, suffixTable: String): List<Overlap> {
        val compiled = loadRules(rulesJson, suffixTable)
        return compiled.rules.mapNotNull { specific ->
            val examples = when {
                !specific.pattern -> listOf(specific.source)
                specific.segments.all { it.type == SegmentType.LITERAL || it.type == SegmentType.SEPARATOR } ->
                    listOf("", " ", "\u200c", " \u200c ", "\t").map { specific.source.replace("s", it) }
                else -> return@mapNotNull null
            }
            val indexed = compiled.byFirstCharacter[foldCharacter(examples.first().first())].orEmpty()
            val general = sequenceOf(indexed, compiled.flexibleRules).flatten().firstOrNull { rule ->
                rule !== specific && rule.pattern && rule.exceptions.isEmpty() &&
                    (rule.segments.any { it.type in broadSegments } ||
                        (!specific.pattern && rule.segments.any { it.type == SegmentType.SEPARATOR })) &&
                    examples.all { text ->
                        val expected = fullReplacement(specific, text, compiled.suffixes)
                        expected != null && fullReplacement(rule, text, compiled.suffixes) == expected
                    }
            }
            general?.let { Overlap(specific.index, it.source) }
        }.sortedBy { it.index }
    }

    internal data class Overlap(val index: Int, val broaderSource: String)

    private val broadSegments = setOf(SegmentType.WILDCARD, SegmentType.NEGATION, SegmentType.PAST_SUFFIX)

    private fun fullReplacement(rule: Rule, text: String, suffixes: List<PastSuffixTable.Entry>): String? {
        if (!hasWordBoundary(text, 0)) return null
        val match = matchSegments(text, 0, rule, 0, Captures(), suffixes) ?: return null
        return if (match.end == text.length) expand(rule.replacement, match.captures) else null
    }

    @Synchronized
    @Throws(JSONException::class)
    private fun loadRules(json: String?, suffixTable: String): CompiledRules {
        val sourceJson = json ?: "[]"
        if (sourceJson == cachedJson && suffixTable == cachedSuffixes && cachedRules != null) return cachedRules!!

        val suffixes = PastSuffixTable.parse(suffixTable)
        val input = JSONArray(sourceJson)
        val rules = ArrayList<Rule>(input.length())
        for (i in 0 until input.length()) {
            val pair = input.optJSONArray(i)
            if (pair == null || pair.length() < 2 || pair.length() > 3 ||
                pair.opt(0) !is String || pair.opt(1) !is String
            ) {
                throw JSONException("Each rule must contain source, destination, and optional exceptions.")
            }
            val source = pair.optString(0)
            val replacement = pair.optString(1)
            if (source.trim().isEmpty()) throw JSONException("Rule source cannot be empty.")

            val exceptions = ArrayList<String>()
            val exceptionList = pair.optJSONArray(2)
            if (pair.length() == 3 && exceptionList == null) {
                throw JSONException("Rule exceptions must be an array of strings.")
            }
            if (exceptionList != null) {
                for (j in 0 until exceptionList.length()) {
                    val item = exceptionList.opt(j)
                    if (item !is String || item.trim().isEmpty()) {
                        throw JSONException("Rule exceptions must be non-empty strings.")
                    }
                    exceptions.add(item.trim())
                }
            }
            rules.add(compileRule(i, source, replacement, exceptions))
        }
        rules.sortWith { left, right -> right.priority.compareTo(left.priority) }
        val compiled = CompiledRules(rules, suffixes)
        cachedRules = compiled
        cachedJson = sourceJson
        cachedSuffixes = suffixTable
        return compiled
    }

    @Throws(JSONException::class)
    private fun compileRule(ruleIndex: Int, key: String, destination: String, exceptions: List<String>): Rule {
        val source = key.replace("m", "nمیs")
        val replacement = destination.replace("m", "nمیs")
        val segments = ArrayList<Segment>()
        val literal = StringBuilder()
        val sourceWildcards = HashSet<Int>()
        var nextImplicitWildcard = 0
        var sCount = 0
        var nCount = 0
        var pCount = 0
        var minimumWidth = 0
        var index = 0

        while (index < source.length) {
            val character = source[index]
            when (character) {
                'x' -> {
                    flushLiteral(segments, literal)
                    val token = parseWildcardToken(source, index, nextImplicitWildcard)
                    if (!sourceWildcards.add(token.index)) {
                        throw JSONException("Each x capture must have a unique index in the source.")
                    }
                    segments.add(Segment(SegmentType.WILDCARD, null, token.index))
                    minimumWidth++
                    nextImplicitWildcard = token.nextImplicitIndex
                    index = token.endIndex
                }
                's', 'n', 'p' -> {
                    flushLiteral(segments, literal)
                    val variable = when (character) {
                        's' -> { sCount++; SegmentType.SEPARATOR }
                        'n' -> { nCount++; SegmentType.NEGATION }
                        else -> { pCount++; SegmentType.PAST_SUFFIX }
                    }
                    segments.add(Segment(variable, null))
                    index++
                }
                else -> {
                    literal.append(character)
                    minimumWidth++
                    index++
                }
            }
        }
        flushLiteral(segments, literal)

        if (minimumWidth == 0) throw JSONException("A rule must contain a literal or x.")
        if (sCount > 1 || nCount > 1 || pCount > 1) {
            throw JSONException("Each variable n, s, or p can appear only once; m already includes n and s.")
        }
        val replacementWildcards = wildcardIndices(replacement)
        if (!sourceWildcards.containsAll(replacementWildcards) ||
            (containsVariable(replacement, 's') && sCount == 0) ||
            (containsVariable(replacement, 'n') && nCount == 0) ||
            (containsVariable(replacement, 'p') && pCount == 0)
        ) {
            throw JSONException("Destination variables must also appear in the source.")
        }
        return Rule(ruleIndex, key, replacement, segments, ArrayList(exceptions))
    }

    private fun containsVariable(value: String?, variable: Char): Boolean =
        value?.contains(variable) == true

    private fun wildcardIndices(value: String): Set<Int> {
        val indices = HashSet<Int>()
        var nextImplicitIndex = 0
        var index = 0
        while (index < value.length) {
            if (value[index] == 'x') {
                val token = parseWildcardToken(value, index, nextImplicitIndex)
                indices.add(token.index)
                nextImplicitIndex = token.nextImplicitIndex
                index = token.endIndex
            } else {
                index++
            }
        }
        return indices
    }

    private fun parseWildcardToken(value: String, start: Int, nextImplicitIndex: Int): WildcardToken {
        var end = start + 1
        while (end < value.length && value[end] in '0'..'9') end++
        if (end == start + 1) return WildcardToken(nextImplicitIndex, end, nextImplicitIndex + 1)
        val captureIndex = value.substring(start + 1, end).toIntOrNull()
            ?: throw JSONException("x capture index is too large.")
        return WildcardToken(captureIndex, end, nextImplicitIndex)
    }

    private fun flushLiteral(segments: MutableList<Segment>, literal: StringBuilder) {
        if (literal.isEmpty()) return
        segments.add(Segment(SegmentType.LITERAL, literal.toString()))
        literal.setLength(0)
    }

    private fun transformText(text: String?, compiled: CompiledRules): String {
        val source = text ?: ""
        if (source.isEmpty() || compiled.rules.isEmpty()) return source

        val output = StringBuilder(source.length)
        var copiedUntil = 0
        var index = 0
        while (index < source.length) {
            if (!hasWordBoundary(source, index)) {
                index++
                continue
            }
            val indexed = compiled.byFirstCharacter[foldCharacter(source[index])]
            var indexedIndex = 0
            var flexibleIndex = 0
            var selectedRule: Rule? = null
            var selectedMatch: Match? = null

            while ((indexed != null && indexedIndex < indexed.size) ||
                flexibleIndex < compiled.flexibleRules.size
            ) {
                val rule = when {
                    indexed == null || indexedIndex >= indexed.size ->
                        compiled.flexibleRules[flexibleIndex++]
                    flexibleIndex >= compiled.flexibleRules.size -> indexed[indexedIndex++]
                    indexed[indexedIndex].priority >= compiled.flexibleRules[flexibleIndex].priority ->
                        indexed[indexedIndex++]
                    else -> compiled.flexibleRules[flexibleIndex++]
                }

                val candidate = matchSegments(source, index, rule, 0, Captures(), compiled.suffixes)
                if (candidate != null && hasWordBoundary(source, candidate.end) &&
                    !isExactException(source, index, candidate.end, rule.exceptions) &&
                    !hasAdjacentException(source, index, candidate.end, rule.exceptions)
                ) {
                    selectedRule = rule
                    selectedMatch = candidate
                    break
                }
            }

            val rule = selectedRule
            val match = selectedMatch
            if (rule == null || match == null) {
                index++
                continue
            }
            output.append(source, copiedUntil, index)
            output.append(expand(rule.replacement, match.captures))
            copiedUntil = match.end
            index = match.end
        }
        output.append(source, copiedUntil, source.length)
        return output.toString()
    }

    private fun matchSegments(
        text: String,
        textIndex: Int,
        rule: Rule,
        segmentIndex: Int,
        captures: Captures,
        suffixes: List<PastSuffixTable.Entry>,
    ): Match? {
        if (segmentIndex >= rule.segments.size) {
            return if (hasWordBoundary(text, textIndex)) Match(textIndex, captures) else null
        }
        val segment = rule.segments[segmentIndex]
        when (segment.type) {
            SegmentType.LITERAL -> {
                val end = matchLiteralEnd(text, textIndex, segment.literal!!)
                return if (end < 0) null else
                    matchSegments(text, end, rule, segmentIndex + 1, captures, suffixes)
            }
            SegmentType.NEGATION -> {
                if (textIndex < text.length) {
                    val optionalPrefix = text[textIndex]
                    if (optionalPrefix == '\u0646' || optionalPrefix == '\u0628') {
                        val withPrefix = captures.copy().also { it.negation = optionalPrefix.toString() }
                        val match = matchSegments(text, textIndex + 1, rule, segmentIndex + 1, withPrefix, suffixes)
                        if (match != null) return match
                    }
                }
                return matchSegments(text, textIndex, rule, segmentIndex + 1, captures, suffixes)
            }
            SegmentType.SEPARATOR -> {
                var end = textIndex
                while (end < text.length) {
                    val codePoint = text.codePointAt(end)
                    if (!isPatternSeparator(codePoint)) break
                    end += Character.charCount(codePoint)
                }
                val withSeparator = captures.copy().also {
                    it.separator = text.substring(textIndex, end)
                }
                return matchSegments(text, end, rule, segmentIndex + 1, withSeparator, suffixes)
            }
            SegmentType.PAST_SUFFIX -> {
                for (suffix in suffixes) {
                    val middle = matchLiteralEnd(text, textIndex, suffix.beforeSeparator)
                    if (middle < 0) continue
                    var end = middle
                    val afterSeparator = suffix.afterSeparator
                    if (afterSeparator != null) {
                        while (end < text.length && isPatternSeparator(text[end].code)) end++
                        end = matchLiteralEnd(text, end, afterSeparator)
                        if (end < 0) continue
                    }
                    val withSuffix = captures.copy().also {
                        it.pastSuffix = suffix.output.replace("s", text.substring(middle,
                            if (afterSeparator == null) middle else end - afterSeparator.length))
                    }
                    val match = matchSegments(text, end, rule, segmentIndex + 1, withSuffix, suffixes)
                    if (match != null) return match
                }
                return null
            }
            SegmentType.WILDCARD -> {
                var end = textIndex
                var hasArabicLetter = false
                val possibleEnds = ArrayList<Int>()
                while (end < text.length) {
                    val codePoint = text.codePointAt(end)
                    if (!isWildcardCharacter(codePoint)) break
                    if (isArabicLetter(codePoint)) hasArabicLetter = true
                    end += Character.charCount(codePoint)
                    if (hasArabicLetter) possibleEnds.add(end)
                }
                for (i in possibleEnds.indices.reversed()) {
                    val candidateEnd = possibleEnds[i]
                    val withWildcard = captures.copy().also {
                        it.wildcards[segment.wildcardIndex] = text.substring(textIndex, candidateEnd)
                    }
                    val match = matchSegments(text, candidateEnd, rule, segmentIndex + 1, withWildcard, suffixes)
                    if (match != null) return match
                }
                return null
            }
        }
    }

    private fun matchLiteralEnd(text: String, start: Int, literal: String): Int {
        if (start + literal.length > text.length) return -1
        for (i in literal.indices) {
            if (foldCharacter(text[start + i]) != foldCharacter(literal[i])) return -1
        }
        return start + literal.length
    }

    private fun expand(replacement: String, captures: Captures): String {
        val result = StringBuilder(replacement.length + 8)
        var nextImplicitWildcard = 0
        var index = 0
        while (index < replacement.length) {
            val character = replacement[index]
            when (character) {
                'x' -> {
                    val token = parseWildcardToken(replacement, index, nextImplicitWildcard)
                    result.append(captures.wildcards[token.index].orEmpty())
                    nextImplicitWildcard = token.nextImplicitIndex
                    index = token.endIndex
                }
                's' -> { result.append(captures.separator); index++ }
                'n' -> { result.append(captures.negation); index++ }
                'p' -> { result.append(captures.pastSuffix); index++ }
                else -> { result.append(character); index++ }
            }
        }
        return result.toString()
    }

    private fun isExactException(text: String, start: Int, end: Int, exceptions: List<String>): Boolean =
        exceptions.any { matchLiteralEnd(text, start, it) == end }

    private fun hasAdjacentException(text: String, start: Int, end: Int, exceptions: List<String>): Boolean {
        for (exception in exceptions) {
            var after = end
            while (after < text.length) {
                val codePoint = text.codePointAt(after)
                if (!isSeparator(codePoint)) break
                after += Character.charCount(codePoint)
            }
            val afterEnd = matchLiteralEnd(text, after, exception)
            if (afterEnd >= 0 && hasWordBoundary(text, after) && hasWordBoundary(text, afterEnd)) return true

            var before = start
            while (before > 0) {
                val codePoint = text.codePointBefore(before)
                if (!isSeparator(codePoint)) break
                before -= Character.charCount(codePoint)
            }
            val beforeStart = before - exception.length
            if (beforeStart >= 0 && matchLiteralEnd(text, beforeStart, exception) == before &&
                hasWordBoundary(text, beforeStart) && hasWordBoundary(text, before)
            ) return true
        }
        return false
    }

    private fun hasWordBoundary(text: String, index: Int): Boolean {
        val before = index > 0 && isWordCodePoint(text.codePointBefore(index))
        val after = index < text.length && isWordCodePoint(text.codePointAt(index))
        return before != after
    }

    private fun isWordCodePoint(codePoint: Int): Boolean {
        if (codePoint == '_'.code || codePoint == 0x200c) return true
        return when (Character.getType(codePoint)) {
            Character.UPPERCASE_LETTER.toInt(), Character.LOWERCASE_LETTER.toInt(),
            Character.TITLECASE_LETTER.toInt(), Character.MODIFIER_LETTER.toInt(),
            Character.OTHER_LETTER.toInt(), Character.DECIMAL_DIGIT_NUMBER.toInt(),
            Character.LETTER_NUMBER.toInt(), Character.OTHER_NUMBER.toInt() -> true
            else -> false
        }
    }

    private fun isSeparator(codePoint: Int): Boolean = codePoint == 0x200c || Character.isWhitespace(codePoint)

    private fun isPatternSeparator(codePoint: Int): Boolean =
        codePoint == ' '.code || codePoint == '\t'.code || codePoint == 0x200c

    private fun isWildcardCharacter(codePoint: Int): Boolean =
        codePoint == 0x200c || isArabicLetter(codePoint) || isArabicMark(codePoint)

    private fun isArabicLetter(codePoint: Int): Boolean =
        Character.isLetter(codePoint) && Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.ARABIC

    private fun isArabicMark(codePoint: Int): Boolean {
        val type = Character.getType(codePoint)
        return (type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt()) &&
            Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.ARABIC
    }

    private fun foldCharacter(character: Char): Char = if (character == '\u0622') '\u0627' else character

    private class CompiledRules(rules: List<Rule>, val suffixes: List<PastSuffixTable.Entry>) {
        val rules: List<Rule> = Collections.unmodifiableList(ArrayList(rules))
        val byFirstCharacter = HashMap<Char, MutableList<Rule>>()
        val flexibleRules = ArrayList<Rule>()

        init {
            for (rule in rules) {
                val first = rule.segments.first()
                if (first.type == SegmentType.LITERAL && !first.literal.isNullOrEmpty()) {
                    byFirstCharacter.getOrPut(foldCharacter(first.literal[0])) { ArrayList() }.add(rule)
                    continue
                }
                val next = rule.segments.getOrNull(1)
                if (first.type == SegmentType.NEGATION && next?.type == SegmentType.LITERAL) {
                    for (character in setOf('ن', 'ب', foldCharacter(next.literal!!.first()))) {
                        byFirstCharacter.getOrPut(character) { ArrayList() }.add(rule)
                    }
                    continue
                }
                flexibleRules.add(rule)
            }
            byFirstCharacter.values.forEach { it.sortByDescending(Rule::priority) }
            flexibleRules.sortByDescending(Rule::priority)
        }
    }

    private enum class SegmentType { LITERAL, WILDCARD, NEGATION, SEPARATOR, PAST_SUFFIX }
    private class Segment(val type: SegmentType, val literal: String?, val wildcardIndex: Int = 0)
    private class WildcardToken(val index: Int, val endIndex: Int, val nextImplicitIndex: Int)
    private class Rule(
        val index: Int,
        val source: String,
        val replacement: String,
        val segments: List<Segment>,
        val exceptions: List<String>,
    ) {
        val priority: Int = source.length
        val pattern: Boolean = segments.any { it.type != SegmentType.LITERAL }
    }

    private class Captures {
        val wildcards = HashMap<Int, String>()
        var separator: String = ""
        var negation: String = ""
        var pastSuffix: String = ""

        fun copy() = Captures().also {
            it.wildcards.putAll(wildcards)
            it.separator = separator
            it.negation = negation
            it.pastSuffix = pastSuffix
        }
    }

    private class Match(val end: Int, val captures: Captures)
}
