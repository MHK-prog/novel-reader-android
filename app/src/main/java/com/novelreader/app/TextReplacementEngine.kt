package com.novelreader.app

import org.json.JSONArray
import org.json.JSONException
import java.util.regex.Matcher
import java.util.regex.Pattern

object TextReplacementEngine {
    private const val WORD = """[\p{L}\p{M}\p{N}_\u200c]"""
    private const val SEP = """[ \t\u200c]*"""
    private const val ARABIC = """[[\u0600-\u06ff\u0750-\u077f\u0870-\u08ff\ufb50-\ufdff\ufe70-\ufeff]&&[\p{L}\p{M}]]"""
    private const val WILDCARD = "(?=[\u200c]*$ARABIC)[$ARABIC\u200c]+"
    private val variable = Regex("[xsmp][0-9]*")
    private var cache: Compiled? = null

    @JvmStatic
    @Throws(JSONException::class)
    fun transform(text: String?, json: String?, suffixes: String, prefixes: String = PastSuffixTable.prefixDefaults): String =
        replace(text.orEmpty(), compile(json ?: "[]", suffixes, prefixes))

    internal data class Overlap(val index: Int, val broaderSource: String)
    private data class Rule(val index: Int, val source: String, val first: Char?, val pattern: Pattern,
                            val output: (Matcher) -> String, val exceptions: List<Pattern>) {
        fun exact(text: String): String? = pattern.matcher(text).let { if (it.matches()) output(it) else null }
    }
    private class Compiled(val json: String, val suffixes: String, val prefixes: String, val rules: List<Rule>) {
        val byFirst = rules.filter { it.first != null }.groupBy { it.first }
        val flexible = rules.filter { it.first == null }
        val exceptions = rules.flatMap { it.exceptions }.distinctBy { it.pattern() }
    }
    private data class Slot(val name: Char, val index: String)
    private data class Piece(val literal: String = "", val slot: Slot? = null, val context: Boolean = false)
    private data class Span(val start: Int, val end: Int)

    internal fun coveredRules(json: String, suffixes: String, prefixes: String): List<Overlap> {
        val rules = compile(json, suffixes, prefixes).rules
        return rules.mapNotNull { specific ->
            if (specific.exceptions.isNotEmpty() || '(' in specific.source ||
                variable.findAll(specific.source).any { it.value.first() != 's' }) return@mapNotNull null
            val examples = listOf("", " ", "\u200c", " \u200c ", "\t")
                .map { value -> variable.replace(specific.source) { value } }.distinct()
            rules.firstOrNull { general ->
                general !== specific && general.exceptions.isEmpty() && '(' !in general.source &&
                    variable.containsMatchIn(general.source) && examples.all { example ->
                        val expected = specific.exact(example)
                        expected != null && general.exact(example) == expected
                    }
            }?.let { Overlap(specific.index, it.source) }
        }.sortedBy { it.index }
    }

    @Synchronized
    private fun compile(json: String, suffixes: String, prefixes: String): Compiled {
        cache?.let { if (it.json == json && it.suffixes == suffixes && it.prefixes == prefixes) return it }
        val compiler = Compiler(PastSuffixTable.parse(suffixes), PastSuffixTable.parsePrefixes(prefixes))
        val pairs = JSONArray(json)
        val rules = (0 until pairs.length()).map { index ->
            val pair = pairs.getJSONArray(index)
            val exceptions = pair.optJSONArray(2)?.let { array ->
                (0 until array.length()).map { compiler.rule(array.getString(it), "").pattern }
            }.orEmpty()
            compiler.rule(pair.getString(0), pair.getString(1)).copy(index = index, exceptions = exceptions)
        }.sortedWith(order)
        return Compiled(json, suffixes, prefixes, rules).also { cache = it }
    }

    private class Compiler(private val suffixes: List<PastSuffixTable.Entry>, prefixes: List<String>) {
        private val prefixPattern = prefixes.joinToString("|", "(?:", ")") { flexible(it) }

        fun rule(source: String, destination: String): Rule {
            val pieces = parse(source, sourceSide = true)
            require(pieces.any { !it.context }) {
                "مبدأ الگو نمی‌تواند فقط شرط داشته باشد."
            }
            var group = 0
            val captures = HashMap<Slot, (Matcher) -> String>()
            fun suffixPattern(entry: PastSuffixTable.Entry, capture: Boolean): String {
                val condition = if (entry.before.isEmpty()) "" else "(?<=${literal(entry.before)})"
                return condition + flexible(entry.source, capture)
            }
            fun segment(piece: Piece, capture: Boolean): String {
                val slot = piece.slot ?: return literal(piece.literal)
                if (slot.name == 'p') {
                    if (!capture) return suffixes.joinToString("|", "(?:", ")") { suffixPattern(it, false) }
                    val alternatives = suffixes.map { entry ->
                        val suffixGroup = ++group
                        val separatorGroup = if ('s' in entry.source) ++group else 0
                        val condition = if (entry.before.isEmpty()) "" else "(?<=${literal(entry.before)})"
                        Triple("$condition(${flexible(entry.source, separatorGroup > 0)})", suffixGroup,
                            { match: Matcher ->
                                if (separatorGroup == 0) entry.output
                                else entry.output.replace("s", match.group(separatorGroup).orEmpty())
                            })
                    }
                    captures[slot] = { match -> alternatives.first { match.group(it.second) != null }.third(match) }
                    return alternatives.joinToString("|", "(?:", ")") { it.first }
                }
                val regex = when (slot.name) {
                    'x' -> WILDCARD
                    's' -> SEP
                    else -> prefixPattern
                }
                if (!capture) return regex
                val number = ++group
                captures[slot] = { it.group(number).orEmpty() }
                return "($regex)"
            }
            val body = pieces.joinToString("") { piece ->
                if (!piece.context) segment(piece, true)
                else {
                    val context = parse(piece.literal, sourceSide = true).joinToString("") { segment(it, false) }
                    "(?=$SEP$context(?!$WORD))"
                }
            }
            val output = parse(destination, sourceSide = false).map { piece ->
                val slot = piece.slot
                if (slot == null) ({ _: Matcher -> piece.literal })
                else requireNotNull(captures[slot]) { "متغیرهای مقصد باید در مبدأ هم باشند." }
            }
            val first = pieces.firstOrNull()?.takeUnless { it.context }?.literal?.firstOrNull()?.let(::fold)
            return Rule(-1, source, first, Pattern.compile("(?<!$WORD)$body(?!$WORD)"),
                { match -> buildString { output.forEach { append(it(match)) } } }, emptyList())
        }
    }

    private fun parse(value: String, sourceSide: Boolean): List<Piece> {
        val pieces = ArrayList<Piece>()
        val used = HashSet<Slot>()
        val text = StringBuilder()
        fun flush() {
            if (text.isNotEmpty()) pieces.add(Piece(text.toString()))
            text.setLength(0)
        }
        var cursor = 0
        while (cursor < value.length) {
            val ch = value[cursor++]
            if (ch == '(' && sourceSide) {
                val end = value.indexOf(')', cursor)
                require(end > cursor && '(' !in value.substring(cursor, end)) { "شرط داخل پرانتز درست نیست." }
                while (text.isNotEmpty() && text.last().isWhitespace()) text.setLength(text.length - 1)
                flush()
                pieces.add(Piece(value.substring(cursor, end).trim(), context = true))
                cursor = end + 1
            } else if (ch in "xsmp") {
                flush()
                val start = cursor
                while (cursor < value.length && value[cursor] in '0'..'9') cursor++
                val number = if (start == cursor)
                    generateSequence(0) { it + 1 }.first { Slot(ch, it.toString()) !in used }.toString()
                else value.substring(start, cursor).trimStart('0').ifEmpty { "0" }
                val slot = Slot(ch, number)
                val distinct = used.add(slot)
                require(!sourceSide || distinct) { "برای هر نمونه از متغیر در مبدأ یک شمارهٔ جداگانه بنویس." }
                pieces.add(Piece(slot = slot))
            } else text.append(ch)
        }
        flush()
        return pieces
    }

    private fun flexible(value: String, capture: Boolean = false): String =
        value.split('s').joinToString(if (capture) "($SEP)" else SEP, transform = ::literal)

    private fun literal(value: String): String = value.split('ا', 'آ').joinToString("[اآ]") {
        if (it.isEmpty()) "" else Pattern.quote(it)
    }

    private fun fold(ch: Char) = if (ch == 'آ') 'ا' else ch
    private val order = compareByDescending<Rule> { it.source.length }.thenBy { it.index }

    private fun placeholders(text: String, exceptions: List<Pattern>): List<Span> {
        val spans = exceptions.flatMap { pattern ->
            val matches = pattern.matcher(text)
            buildList {
                while (matches.find()) if (matches.start() < matches.end()) add(Span(matches.start(), matches.end()))
            }
        }.sortedBy { it.start }
        val merged = ArrayList<Span>()
        for (span in spans) {
            val previous = merged.lastOrNull()
            if (previous != null && span.start <= previous.end) {
                merged[merged.lastIndex] = Span(previous.start, maxOf(previous.end, span.end))
            } else merged.add(span)
        }
        return merged
    }

    private fun replace(text: String, compiled: Compiled): String {
        if (text.isEmpty() || compiled.rules.isEmpty()) return text
        val protected = placeholders(text, compiled.exceptions)
        val options = HashMap<Char, List<Rule>>()
        val matchers = HashMap<Rule, Matcher>()
        val restored = ArrayList<Pair<Span, Span>>()
        val transformed = buildString(text.length) {
            var offset = 0
            var copied = 0
            var placeholderIndex = 0
            while (offset < text.length) {
                val placeholder = protected.getOrNull(placeholderIndex)
                if (placeholder != null && offset == placeholder.start) {
                    append(text, copied, placeholder.start)
                    val start = length
                    append('_').append(placeholderIndex).append('_')
                    restored.add(Span(start, length) to placeholder)
                    copied = placeholder.end
                    offset = placeholder.end
                    placeholderIndex++
                    continue
                }
                if (offset > 0 && isWord(text.codePointBefore(offset))) {
                    offset++
                    continue
                }
                val candidates = options.getOrPut(fold(text[offset])) {
                    (compiled.byFirst[fold(text[offset])].orEmpty() + compiled.flexible).sortedWith(order)
                }
                val limit = placeholder?.start ?: text.length
                val matched = candidates.firstNotNullOfOrNull { rule ->
                    val match = matchers.getOrPut(rule) { rule.pattern.matcher(text).useTransparentBounds(true) }
                    match.region(offset, limit)
                    if (match.lookingAt() && match.end() > offset) rule to match else null
                }
                if (matched == null) offset++
                else {
                    val (rule, match) = matched
                    append(text, copied, offset)
                    append(rule.output(match))
                    offset = match.end()
                    copied = offset
                }
            }
            append(text, copied, text.length)
        }
        if (restored.isEmpty()) return transformed
        return buildString(transformed.length) {
            var copied = 0
            for ((token, original) in restored) {
                append(transformed, copied, token.start)
                append(text, original.start, original.end)
                copied = token.end
            }
            append(transformed, copied, transformed.length)
        }
    }

    private fun isWord(codePoint: Int): Boolean = when (Character.getType(codePoint)) {
        Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(),
        Character.ENCLOSING_MARK.toInt(), Character.LETTER_NUMBER.toInt(), Character.OTHER_NUMBER.toInt() -> true
        else -> codePoint == '_'.code || codePoint == 0x200c || Character.isLetterOrDigit(codePoint)
    }
}
