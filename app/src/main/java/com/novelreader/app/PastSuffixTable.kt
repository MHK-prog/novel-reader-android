package com.novelreader.app

internal object PastSuffixTable {
    val defaults = """
        م => م
        هsام => م
        ی => ی
        هsای => ی
        ∅ => ∅
        هsاست => ∅
        یم => یم
        هsایم => یم
        ید => ین
        هsاید => ین
        ند => ن
        هsاند => ن
    """.trimIndent()

    const val prefixDefaults = "میs\nنمیs\nب\nن\n∅"

    data class Entry(val before: String, val source: String, val output: String)

    fun parse(table: String): List<Entry> {
        val seen = HashSet<Pair<String, String>>()
        return table.lineSequence().mapIndexedNotNull { index, line ->
            if (line.isBlank()) return@mapIndexedNotNull null
            val fields = line.split("=>")
            fun invalid(): Nothing = throw IllegalArgumentException("فرمت ردیف ${index + 1} درست نیست.")
            if (fields.size != 2) invalid()
            var source = fields[0].trim().withoutEmptySymbol()
            val output = fields[1].trim().withoutEmptySymbol()
            val before = if (source.startsWith('(')) source.substringAfter('(').substringBefore(')', "") else ""
            if (source.startsWith('(')) {
                if (before.isEmpty()) invalid()
                source = source.substringAfter(')').trimStart().withoutEmptySymbol()
            }
            if (!before.all(::isLiteral) || source.count { it == 's' } > 1 ||
                ('s' in output && 's' !in source) || !valid(source) || !valid(output)
            ) invalid()
            val key = before.replace('آ', 'ا') to source.replace('آ', 'ا')
            require(seen.add(key)) { "پسوند ورودی در ردیف ${index + 1} تکراری است." }
            Entry(before, source, output)
        }.take(101).toList().also { require(it.size in 1..100) { "جدول باید ۱ تا ۱۰۰ ردیف داشته باشد." } }
            .sortedWith(compareByDescending<Entry> { it.source.count { ch -> ch != 's' } }
                .thenByDescending { it.before.length })
    }

    fun parsePrefixes(table: String): List<String> = table.lineSequence()
        .filter { it.isNotBlank() }.map { it.trim().withoutEmptySymbol() }
        .take(101).toList().also { values ->
            require(values.size in 1..100 && values.all { valid(it) && it.count { ch -> ch == 's' } <= 1 } &&
                values.map { it.replace('آ', 'ا') }.distinct().size == values.size
            ) { "هر مقدار m را در یک ردیف بنویس؛ ∅ یعنی خالی." }
        }.sortedByDescending { it.count { ch -> ch != 's' } }

    private fun String.withoutEmptySymbol() = if (this == "∅") "" else this
    private fun valid(value: String) = value.length <= 80 && value.all { it == 's' || isLiteral(it) }
    private fun isLiteral(ch: Char): Boolean =
        ch == ' ' || ch == '\u200c' ||
            (ch in '\u0600'..'\u06ff' && (ch.isLetter() ||
                Character.getType(ch) == Character.NON_SPACING_MARK.toInt()))
}
