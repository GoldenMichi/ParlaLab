package com.parlalab.core.phonetics

import com.parlalab.core.model.Accent
import com.parlalab.core.speech.PronunciationEvaluator
import com.parlalab.core.speech.Recording
import com.parlalab.core.text.TextNormalizer

/**
 * El reconocedor confunde palabras que suenan parecido ("bread" y "red"). Cuando
 * una palabra de la respuesta de referencia se parece a otra que se transcribió,
 * se vuelve al audio: gana la que mejor encaja con los sonidos grabados.
 */
class HearingCheck(private val pronunciation: PronunciationEvaluator, private val dictionary: suspend () -> PronunciationDictionary) {

    /** Transcripción corregida, o null si el audio no respalda ningún cambio. */
    suspend fun correct(recording: Recording, heard: String, references: List<String>, accent: Accent): String? {
        // Whisper escribe con puntuación: "red," debe compararse como "red".
        val words = TextNormalizer.splitWords(heard).map { w -> w.trim { !it.isLetterOrDigit() } }
        val entries = dictionary()
        val expected = references.flatMap { TextNormalizer.splitWords(it) }.map { w -> w.lowercase().trim { !it.isLetterOrDigit() } }.toSet()
        val missing = expected.filter { m -> words.none { it.equals(m, true) } && m.length > 2 && m in entries }
        val doubtful = words.indices.filter { words[it].lowercase() !in expected && words[it] in entries }
        val swaps = mutableMapOf<Int, String>()
        for ((index, word) in missing.flatMap { m -> doubtful.map { it to m } }
            .map { (i, m) -> Triple(i, m, likeness(entries.lookup(words[i]), entries.lookup(m))) }
            .filter { it.third >= 0.5 }.sortedByDescending { it.third }) {
            if (index !in swaps && word !in swaps.values && swaps.size < 3) swaps[index] = word
        }
        if (swaps.isEmpty()) return null

        val candidate = words.mapIndexed { i, w -> swaps[i] ?: w }
        val before = pronunciation.evaluate(recording, words.joinToString(" "), accent).words
        val after = pronunciation.evaluate(recording, candidate.joinToString(" "), accent).words
        if (before.size != words.size || after.size != words.size) return null
        val kept = swaps.filter { (i, _) -> after[i].score >= MINIMUM && after[i].score >= before[i].score }
        return if (kept.isEmpty()) null else words.mapIndexed { i, w -> kept[i] ?: w }.joinToString(" ")
    }

    /** Parte de los sonidos que comparten, de 0 a 1. */
    private fun likeness(a: PronunciationDictionary.Entry, b: PronunciationDictionary.Entry): Double =
        a.variants.maxOf { x -> b.variants.maxOf { y -> likeness(phones(x), phones(y)) } }

    private fun phones(pron: String) = pron.split(' ').map { it.trimEnd('0', '1', '2') }

    private fun likeness(a: List<String>, b: List<String>): Double {
        var row = IntArray(b.size + 1) { it }
        for (i in 1..a.size) {
            val next = IntArray(b.size + 1)
            next[0] = i
            for (j in 1..b.size) next[j] = minOf(row[j] + 1, next[j - 1] + 1, row[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            row = next
        }
        return 1.0 - row[b.size].toDouble() / maxOf(a.size, b.size)
    }

    private companion object { const val MINIMUM = 70 }
}
