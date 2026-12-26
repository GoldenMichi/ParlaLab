package com.parlalab.core.phonetics

import com.parlalab.core.text.TextNormalizer

/** Una palabra tal como se ve y las palabras que se pronuncian: "7:30" se dice "seven thirty". */
data class SpokenWord(val display: String, val spoken: List<String>)

object SpokenForm {
    private val units = "zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen".split(' ')
    private val tens = "zero ten twenty thirty forty fifty sixty seventy eighty ninety".split(' ')
    private val abbreviations = mapOf("mr" to "mister", "mrs" to "missus", "ms" to "miss", "dr" to "doctor", "st" to "street", "vs" to "versus", "etc" to "etcetera", "&" to "and", "+" to "plus")

    fun of(text: String): List<SpokenWord> {
        val words = TextNormalizer.splitWords(text)
        return words.mapIndexedNotNull { i, raw ->
            val display = raw.trim { !it.isLetterOrDigit() && it !in "$£€%" }
            val afterNumber = i > 0 && words[i - 1].any { it.isDigit() }
            say(display.lowercase(), afterNumber).filter { it.isNotEmpty() }.ifEmpty { null }?.let { SpokenWord(raw.trim { c -> !c.isLetterOrDigit() }, it) }
        }
    }

    private fun say(word: String, afterNumber: Boolean): List<String> {
        val plain = word.trimEnd('.')
        abbreviations[plain]?.let { return listOf(it) }
        if (afterNumber && plain.replace(".", "") in setOf("am", "pm")) return listOf(plain.first().toString(), "m")
        when (word.firstOrNull()) { '$' -> return say(word.drop(1), false) + "dollars"; '£' -> return say(word.drop(1), false) + "pounds"; '€' -> return say(word.drop(1), false) + "euros" }
        if (word.endsWith('%')) return say(word.dropLast(1), false) + "percent"
        if ('-' in word || '/' in word) return word.split('-', '/').flatMap { say(it, false) }
        Regex("(\\d{1,2}):(\\d{2})(.*)").matchEntire(word)?.let { m ->
            val minutes = m.groupValues[2].toInt()
            return number(m.groupValues[1].toInt()) + (if (minutes == 0) emptyList() else if (minutes < 10) listOf("oh") + number(minutes) else number(minutes)) + say(m.groupValues[3], true)
        }
        Regex("(\\d+)(am|pm|a\\.m|p\\.m)").matchEntire(plain)?.let { return say(it.groupValues[1], false) + say(it.groupValues[2], true) }
        Regex("(\\d+)(st|nd|rd|th)").matchEntire(plain)?.let { return ordinal(it.groupValues[1].toInt()) }
        val digits = word.replace(",", "")
        if (digits.isNotEmpty() && digits.all { it.isDigit() }) {
            if (digits.length > 7) return digits.flatMap { number(it.digitToInt()) }
            val n = digits.toInt()
            return if (',' !in word && n in 1100..2099 && n % 1000 >= 10) number(n / 100) + (if (n % 100 == 0) listOf("hundred") else if (n % 100 < 10) listOf("oh") + number(n % 100) else number(n % 100)) else number(n)
        }
        if (digits.count { it == '.' } == 1 && digits.all { it.isDigit() || it == '.' }) {
            return number(digits.substringBefore('.').ifEmpty { "0" }.toInt()) + "point" + digits.substringAfter('.').flatMap { number(it.digitToInt()) }
        }
        return listOf(word.filter { it.isLetter() || it == '\'' }.trim('\''))
    }

    fun number(n: Int): List<String> = when {
        n < 20 -> listOf(units[n])
        n < 100 -> listOf(tens[n / 10]) + if (n % 10 == 0) emptyList() else listOf(units[n % 10])
        n < 1000 -> number(n / 100) + "hundred" + if (n % 100 == 0) emptyList() else number(n % 100)
        n < 1_000_000 -> number(n / 1000) + "thousand" + if (n % 1000 == 0) emptyList() else number(n % 1000)
        else -> number(n / 1_000_000) + "million" + if (n % 1_000_000 == 0) emptyList() else number(n % 1_000_000)
    }

    private fun ordinal(n: Int): List<String> {
        val words = number(n)
        val last = when (val w = words.last()) {
            "one" -> "first"; "two" -> "second"; "three" -> "third"; "five" -> "fifth"; "eight" -> "eighth"; "nine" -> "ninth"; "twelve" -> "twelfth"
            else -> if (w.endsWith("y")) w.dropLast(1) + "ieth" else w + "th"
        }
        return words.dropLast(1) + last
    }
}
