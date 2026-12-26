package com.parlalab.core.text

import com.parlalab.core.model.DiffKind
import com.parlalab.core.model.DiffWord
import com.parlalab.core.model.PronunciationResult
import com.parlalab.core.model.TextComparison
import com.parlalab.core.model.WordError
import com.parlalab.core.model.WordResult
import com.parlalab.core.speech.Transcript
import kotlin.math.roundToInt

/** Alinea lo esperado con lo dicho (distancia de edición) y señala qué palabras cambian. */
object WordAligner {

    private val fillers = setOf("uh", "um", "uhm", "erm", "er", "hmm", "mm", "ah")

    /** Grupos que suenan igual: el reconocedor puede escribir cualquiera de ellas. */
    private val homophones: Map<String, String> = listOf(
        "there their", "to too 2", "for 4", "hear here", "by buy bye", "right write", "know no", "see sea",
        "our hour", "8 ate", "1 won", "meet meat", "week weak", "wear where", "new knew", "son sun",
        "its it's", "whole hole", "piece peace", "mail male", "wait weight", "would wood", "flour flower"
    ).flatMap { group -> group.split(' ').let { words -> words.map { it to words.first() } } }.toMap()

    fun same(a: String, b: String): Boolean = a == b || (homophones[a] ?: a) == (homophones[b] ?: b)

    /** Pares (índice en a, índice en b); null en un lado significa omisión o inserción. */
    fun align(a: List<String>, b: List<String>): List<Pair<Int?, Int?>> {
        val cost = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in 0..a.size) cost[i][0] = i * 2
        for (j in 0..b.size) cost[0][j] = j * 2
        for (i in 1..a.size) for (j in 1..b.size) {
            val sub = cost[i - 1][j - 1] + if (same(a[i - 1], b[j - 1])) 0 else 3
            cost[i][j] = minOf(sub, cost[i - 1][j] + 2, cost[i][j - 1] + 2)
        }
        val out = ArrayDeque<Pair<Int?, Int?>>()
        var i = a.size
        var j = b.size
        while (i > 0 || j > 0) {
            val diagonal = i > 0 && j > 0 &&
                cost[i][j] == cost[i - 1][j - 1] + if (same(a[i - 1], b[j - 1])) 0 else 3
            when {
                diagonal -> { i--; j--; out.addFirst(i to j) }
                i > 0 && cost[i][j] == cost[i - 1][j] + 2 -> { i--; out.addFirst(i to null) }
                else -> { j--; out.addFirst(null to j) }
            }
        }
        return out
    }

    fun compare(expected: String, said: String): TextComparison {
        val expectedWords = TextNormalizer.splitWords(expected)
        val saidWords = TextNormalizer.splitWords(said)
        val a = TextNormalizer.tokens(expected)
        val expectedFillers = a.map { it.value }.toSet()
        val b = TextNormalizer.tokens(said).filter { it.value !in fillers || it.value in expectedFillers }

        fun words(source: List<String>, t: NormToken) = source.subList(t.first, t.last + 1).joinToString(" ")

        var matched = 0
        var inserted = 0
        val diff = align(a.map { it.value }, b.map { it.value }).map { (i, j) ->
            when {
                i != null && j != null && same(a[i].value, b[j].value) -> {
                    matched++
                    DiffWord(DiffKind.MATCH, words(expectedWords, a[i]), words(saidWords, b[j]))
                }
                i != null && j != null -> DiffWord(DiffKind.SUBSTITUTED, words(expectedWords, a[i]), words(saidWords, b[j]))
                i != null -> DiffWord(DiffKind.OMITTED, words(expectedWords, a[i]), null)
                else -> { inserted++; DiffWord(DiffKind.INSERTED, null, words(saidWords, b[j!!])) }
            }
        }
        val total = a.size + inserted
        val score = if (total == 0) 0 else (100.0 * matched / total).roundToInt()
        return TextComparison(score, mergeContractions(diff))
    }

    /**
     * Mejor lectura del audio frente a la frase. Si el reconocedor falla en una palabra
     * pero sus sonidos encajan claramente, se da por dicha: es la misma grabación
     * medida por otro motor, y evita bloquear a quien habla con acento.
     */
    fun compare(expected: String, transcript: Transcript, pronunciation: PronunciationResult): Pair<TextComparison, String> {
        val (best, text) = transcript.alternatives.map { compare(expected, it) to it }.maxByOrNull { it.first.score } ?: (compare(expected, "") to "")
        val spoken = pronunciation.words.filter { it.error != WordError.INSERTION }.toMutableList()
        fun heardAt(i: Int) = best.words.getOrNull(i).let { it == null || it.kind == DiffKind.MATCH }
        val words = best.words.mapIndexed { i, diff ->
            val key = diff.expected?.let(TextNormalizer::normalize) ?: return@mapIndexed diff
            val at = spoken.indexOfFirst { TextNormalizer.normalize(it.word) == key }
            val sound = if (at < 0) null else spoken.removeAt(at)
            if (diff.kind != DiffKind.MATCH && sound != null && soundsRight(sound, between = heardAt(i - 1) && heardAt(i + 1))) DiffWord(DiffKind.MATCH, diff.expected, diff.expected) else diff
        }
        if (words == best.words) return best to text
        val matched = words.count { it.kind == DiffKind.MATCH }
        return TextComparison((100.0 * matched / words.size).roundToInt(), words) to text
    }

    /** Las palabras muy cortas ("a", "of") encajan casi con todo: solo valen entre palabras que sí se oyeron. */
    private fun soundsRight(word: WordResult, between: Boolean): Boolean =
        if (word.approximate) word.score >= 45 else word.score >= 75 && (word.phonemes.size >= 3 || between)

    /** "I'm" se normaliza como dos unidades; en pantalla debe verse como una sola palabra. */
    private fun mergeContractions(diff: List<DiffWord>): List<DiffWord> {
        val out = mutableListOf<DiffWord>()
        for (d in diff) {
            val last = out.lastOrNull()
            val repeatsExpected = last != null && d.expected != null && last.expected == d.expected && '\'' in d.expected
            if (repeatsExpected) {
                if (d.kind != DiffKind.MATCH) out[out.lastIndex] = last!!.copy(kind = if (last.kind == DiffKind.MATCH) DiffKind.SUBSTITUTED else last.kind)
            } else out += d
        }
        return out
    }
}
