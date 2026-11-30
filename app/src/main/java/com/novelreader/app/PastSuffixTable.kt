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

    data class Entry(val beforeSeparator: String, val afterSeparator: String?, val output: String)

    fun parse(table: String): List<Entry> {
        val seen = HashSet<String>()
        return table.lineSequence().mapIndexedNotNull { index, line ->
            if (line.isBlank()) return@mapIndexedNotNull null
            val fields = line.split("=>")
            fun invalid(): Nothing = throw IllegalArgumentException("فرمت ردیف ${index + 1} درست نیست.")
            if (fields.size != 2) invalid()
            val source = fields[0].trim().removeEmptySymbol()
            val output = fields[1].trim().removeEmptySymbol()
            if (source.count { it == 's' } > 1 || ('s' in output && 's' !in source) ||
                source.length > 80 || output.length > 80 ||
                !source.all(::isSuffixCharacter) || !output.all(::isSuffixCharacter)
            ) invalid()
            val normalized = source.replace('آ', 'ا')
            require(seen.add(normalized)) { "پسوند ورودی در ردیف ${index + 1} تکراری است." }
            Entry(source.substringBefore('s'), source.substringAfter('s', "").takeIf { 's' in source }, output)
        }.toList().also { require(it.size <= 100) { "حداکثر ۱۰۰ ردیف پسوند مجاز است." } }
            .sortedByDescending { it.beforeSeparator.length + (it.afterSeparator?.length ?: 0) }
    }

    private fun String.removeEmptySymbol() = if (this == "∅") "" else this

    private fun isSuffixCharacter(character: Char): Boolean =
        character == 's' || character == ' ' || character == '\u200c' ||
            (character in '\u0600'..'\u06ff' && (character.isLetter() ||
                Character.getType(character) == Character.NON_SPACING_MARK.toInt()))
}
