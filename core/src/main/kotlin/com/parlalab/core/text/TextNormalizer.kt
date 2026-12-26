package com.parlalab.core.text

/** Unidad comparable. [first]..[last] son las palabras originales que la produjeron. */
data class NormToken(val value: String, val first: Int, val last: Int)

/**
 * Lleva a una misma forma textos que suenan igual: contracciones, números escritos
 * con letra, horas y símbolos. "I'm 25" y "I am twenty-five" producen lo mismo.
 */
object TextNormalizer {

    private val irregular = mapOf(
        "can't" to "can not", "cannot" to "can not", "won't" to "will not", "shan't" to "shall not",
        "let's" to "let us", "ain't" to "is not", "o'clock" to "oclock", "okay" to "ok", "y'all" to "you all",
        "gonna" to "going to", "wanna" to "want to", "gotta" to "got to",
        "mr" to "mister", "mrs" to "missus", "a.m" to "am", "p.m" to "pm",
        "1st" to "first", "2nd" to "second", "3rd" to "third", "tv" to "television",
        "colour" to "color", "favourite" to "favorite", "neighbour" to "neighbor", "centre" to "center",
        "theatre" to "theater", "grey" to "gray", "travelling" to "traveling", "programme" to "program",
        "organise" to "organize", "realise" to "realize"
    )

    /** En estas palabras, 's siempre es "is" (no posesivo). */
    private val isHosts = setOf(
        "it", "he", "she", "that", "there", "here", "what", "who", "where", "when", "how", "everything", "something"
    )

    private val units = listOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
        "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen"
    ).withIndex().associate { it.value to it.index }

    private val tens = listOf("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
        .withIndex().associate { it.value to (it.index + 2) * 10 }

    fun splitWords(text: String): List<String> =
        text.replace('’', '\'').replace('‘', '\'').trim().split(Regex("\\s+")).filter { w -> w.any { it.isLetterOrDigit() } }

    fun tokens(text: String): List<NormToken> = joinNumbers(
        splitWords(text).flatMapIndexed { index, word -> expand(word).map { NormToken(it, index, index) } }
    )

    fun normalize(text: String): String = tokens(text).joinToString(" ") { it.value }

    private fun expand(raw: String): List<String> {
        var word = raw.lowercase().trim { !it.isLetterOrDigit() && it != '$' && it != '£' && it != '€' && it != '%' }
        if (word.isEmpty()) return emptyList()
        irregular[word]?.let { return it.split(' ') }

        val currency = when (word.first()) { '$' -> "dollars"; '£' -> "pounds"; '€' -> "euros"; else -> null }
        if (currency != null) return expand(word.drop(1)) + currency
        if (word.endsWith('%')) return expand(word.dropLast(1)) + "percent"

        // 1,500 -> 1500 ; 7:30 -> 7 30 ; 7:00 -> 7 ; 7am -> 7 am
        word = word.replace(Regex("(?<=\\d),(?=\\d{3})"), "")
        Regex("^(\\d{1,2}):(\\d{2})(am|pm|a\\.m|p\\.m)?$").matchEntire(word)?.let { m ->
            val (hour, minute, half) = m.destructured
            return buildList {
                add(hour.toInt().toString())
                if (minute != "00") add(minute.toInt().toString())
                if (half.isNotEmpty()) add(half.replace(".", ""))
            }
        }
        Regex("^(\\d+)(am|pm|a\\.m|p\\.m)$").matchEntire(word)?.let { m ->
            return listOf(m.groupValues[1].toInt().toString(), m.groupValues[2].replace(".", ""))
        }

        if ('-' in word || '/' in word || '–' in word || '—' in word) return word.split('-', '/', '–', '—').flatMap { expand(it) }

        if (word.endsWith("n't")) return listOf(word.dropLast(3), "not")
        for ((suffix, full) in listOf("'re" to "are", "'ve" to "have", "'ll" to "will", "'m" to "am")) {
            if (word.endsWith(suffix)) return listOf(word.dropLast(suffix.length), full)
        }
        if (word.endsWith("'d")) return listOf(word.dropLast(2), "would")
        if (word.endsWith("'s") && word.dropLast(2) in isHosts) return listOf(word.dropLast(2), "is")

        val clean = word.filter { it.isLetterOrDigit() || (it == '.' && word.all { c -> c.isDigit() || c == '.' }) }
        return if (clean.isEmpty()) emptyList() else listOf(clean)
    }

    /** "twenty five" -> 25, "two hundred and six" -> 206. "seven thirty" se queda como 7 30 (hora). */
    private fun joinNumbers(input: List<NormToken>): List<NormToken> {
        val out = mutableListOf<NormToken>()
        var i = 0
        while (i < input.size) {
            val start = i
            var value = small(input, i)
            if (value == null) { out += input[i]; i++; continue }
            i += value.second
            var total = value.first
            while (i < input.size) {
                val scale = when (input[i].value) { "hundred" -> 100; "thousand" -> 1000; "million" -> 1_000_000; else -> 0 }
                if (scale == 0) break
                total *= scale
                i++
                val skipAnd = if (i + 1 < input.size && input[i].value == "and" && small(input, i + 1) != null) 1 else 0
                value = small(input, i + skipAnd) ?: break
                // "two thousand five hundred": el 5 pertenece a la escala siguiente
                val next = i + skipAnd + value.second
                if (scale > 100 && next < input.size && input[next].value == "hundred") {
                    total += value.first * 100
                    i = next + 1
                    val rest = small(input, i) ?: break
                    total += rest.first
                    i += rest.second
                    break
                }
                total += value.first
                i = next
                if (scale == 100) break
            }
            out += NormToken(total.toString(), input[start].first, input[i - 1].last)
        }
        return out
    }

    private fun small(t: List<NormToken>, i: Int): Pair<Int, Int>? {
        val word = t.getOrNull(i)?.value ?: return null
        units[word]?.let { return it to 1 }
        tens[word]?.let { ten ->
            val unit = t.getOrNull(i + 1)?.value?.let { units[it] }
            return if (unit != null && unit in 1..9) ten + unit to 2 else ten to 1
        }
        return null
    }
}
