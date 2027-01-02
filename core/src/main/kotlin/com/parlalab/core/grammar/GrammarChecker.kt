package com.parlalab.core.grammar

import com.parlalab.core.chat.sentencesOf
import com.parlalab.core.semantic.WordMeanings
import com.parlalab.core.text.TextNormalizer
import com.parlalab.core.text.WordAligner

/** [original] vacío si falta algo; [corrected] vacío si sobra. */
data class GrammarError(val original: String, val corrected: String, val explanation: String)

/** Trozo de texto; [changed] si es parte de un error o de su corrección. */
data class TextPart(val text: String, val changed: Boolean)

data class GrammarReview(val text: String, val corrected: String, val said: List<TextPart>, val better: List<TextPart>, val errors: List<GrammarError>)

/**
 * Busca errores gramaticales. [rewrite] devuelve la oración corregida (en la app, un modelo entrenado solo para eso)
 * y aquí se decide qué cambios son errores de verdad y se explican.
 */
class GrammarChecker(private val rewrite: suspend (String) -> String, private val words: suspend () -> WordMeanings) {

    /** null si no hay nada que corregir. */
    suspend fun check(text: String): GrammarReview? {
        val meanings = words()
        val reviews = sentencesOf(text).map { sentence -> if (isEnglish(sentence, meanings)) compare(sentence, rewrite(fixCommon(sentence)), meanings) else same(sentence) }
        if (reviews.all { it.errors.isEmpty() }) return null
        fun join(parts: (GrammarReview) -> List<TextPart>) = reviews.flatMapIndexed { i, r -> if (i == 0) parts(r) else listOf(TextPart(" ", false)) + parts(r) }
        return GrammarReview(text, reviews.joinToString(" ") { it.corrected }, join { it.said }, join { it.better }, reviews.flatMap { it.errors })
    }

    /** Errores muy comunes al traducir del español que el modelo no ve. */
    private fun fixCommon(sentence: String) = common.fold(sentence) { text, (wrong, right) -> wrong.replace(text, right) }

    private fun same(sentence: String) = GrammarReview(sentence, sentence, listOf(TextPart(sentence, false)), listOf(TextPart(sentence, false)), emptyList())

    /** El corrector solo sabe inglés, y corta las oraciones muy largas. */
    private fun isEnglish(sentence: String, meanings: WordMeanings): Boolean {
        // Los nombres propios no dicen en qué idioma está la oración
        val common = TextNormalizer.splitWords(sentence).filterIndexed { i, w -> i == 0 || !w.first { it.isLetterOrDigit() }.isUpperCase() || w.startsWith("I") }
        val tokens = TextNormalizer.tokens(common.joinToString(" ")).map { it.value }.filter { t -> t.none { it.isDigit() } }
        return tokens.size in 1..50 && tokens.count { it in GrammarNotes.functionWords || meanings.kinds(it).isNotEmpty() } * 2 > tokens.size
    }

    internal fun compare(sentence: String, rewritten: String, meanings: WordMeanings): GrammarReview {
        val said = TextNormalizer.splitWords(sentence)
        var better = TextNormalizer.splitWords(rewritten)
        // Un cambio de tema no es una corrección: «ceviche» por «cookies». Se deja lo que dijo el usuario.
        for (e in edits(said, better, meanings).asReversed()) if (isUnrelated(e.a(said), e.b(better), meanings)) {
            better = better.subList(0, e.b.first) + withEndOf(said.subList(e.a.first, e.a.last + 1), better[e.b.last]) + better.drop(e.b.last + 1)
        }
        val edits = edits(said, better, meanings)
        if (edits.isEmpty()) return same(sentence)
        val notes = GrammarNotes(meanings, question = better.last().endsWith("?"))
        return GrammarReview(
            sentence, better.joinToString(" "), parts(said, edits.map { it.a }), parts(better, edits.map { it.b }),
            edits.map { e ->
                val before = TextNormalizer.tokens(better.take(e.b.first).joinToString(" ")).map { it.value }
                val after = TextNormalizer.tokens(better.drop(e.b.last + 1).joinToString(" ")).map { it.value }
                GrammarError(bare(said, e.a), bare(better, e.b), notes.explain(e.a(said), e.b(better), before, after))
            }.distinct()
        )
    }

    /** Palabras de cada lado que cambian. Un rango vacío empieza donde iría el texto. */
    private class Edit(val a: IntRange, val b: IntRange) {
        fun a(words: List<String>) = tokens(words, a)
        fun b(words: List<String>) = tokens(words, b)
        private fun tokens(words: List<String>, range: IntRange) = TextNormalizer.tokens(words.slice(range).joinToString(" ")).map { it.value }
    }

    private fun edits(said: List<String>, better: List<String>, meanings: WordMeanings): List<Edit> {
        val a = TextNormalizer.tokens(said.joinToString(" "))
        val b = TextNormalizer.tokens(better.joinToString(" "))
        val pairs = WordAligner.align(a.map { it.value }, b.map { it.value })
        val changed = BooleanArray(pairs.size) { k -> pairs[k].let { (i, j) -> i == null || j == null || a[i].value != b[j].value } }
        // «I'm» son dos unidades: si cambia una, se muestra la palabra entera.
        fun sameWord(k: Int, n: Int): Boolean {
            val (i, j) = pairs[k]
            val (x, y) = pairs[n]
            return (i != null && x != null && a[i].last >= a[x].first) || (j != null && y != null && b[j].last >= b[y].first)
        }
        for (k in 1 until pairs.size) if (changed[k - 1] && sameWord(k - 1, k)) changed[k] = true
        for (k in pairs.size - 1 downTo 1) if (changed[k] && sameWord(k - 1, k)) changed[k - 1] = true

        val edits = ArrayList<Edit>()
        var nextA = 0
        var nextB = 0
        var k = 0
        while (k < pairs.size) {
            if (!changed[k]) {
                pairs[k].let { (i, j) -> nextA = a[i!!].last + 1; nextB = b[j!!].last + 1 }
                k++
                continue
            }
            val fromA = nextA
            val fromB = nextB
            while (k < pairs.size && changed[k]) {
                pairs[k].let { (i, j) -> i?.let { nextA = a[it].last + 1 }; j?.let { nextB = b[it].last + 1 } }
                k++
            }
            edits += Edit(fromA until nextA, fromB until nextB)
        }
        return joinMoved(edits, said, better, meanings)
    }

    /** «car red» por «red car»: una palabra que sobra aquí y falta un poco más allá solo cambió de sitio, aunque también cambie de forma. */
    private fun joinMoved(edits: List<Edit>, said: List<String>, better: List<String>, meanings: WordMeanings): List<Edit> {
        val out = ArrayList<Edit>()
        fun share(x: List<String>, y: List<String>) = x.any { w -> w !in GrammarNotes.linkWords && y.any { v -> meanings.bases(w).any { it in meanings.bases(v) } } }
        for (e in edits) {
            val last = out.lastOrNull()
            val moved = last != null && e.a.first - last.a.last <= 4 &&
                (((last.a.isEmpty() || e.b.isEmpty()) && share(last.b(better), e.a(said))) || ((last.b.isEmpty() || e.a.isEmpty()) && share(last.a(said), e.b(better))))
            if (moved) out[out.lastIndex] = Edit(last!!.a.first..e.a.last, last.b.first..e.b.last) else out += e
        }
        return out
    }

    private fun isUnrelated(a: List<String>, b: List<String>, meanings: WordMeanings): Boolean {
        val x = a.singleOrNull() ?: return false
        val y = b.singleOrNull() ?: return false
        if (x in GrammarNotes.functionWords || y in GrammarNotes.functionWords || 'v' in meanings.kinds(x)) return false
        if (x.endsWith("ed") && meanings.irregularBase(y) != null) return false // «goed» por «went»
        return meanings.bases(x).none { it in meanings.bases(y) } && !GrammarNotes.looksLike(x, y)
    }

    private fun withEndOf(words: List<String>, model: String): List<String> =
        words.dropLast(1) + (words.last().trimEnd { !it.isLetterOrDigit() } + model.takeLastWhile { !it.isLetterOrDigit() })

    private fun bare(words: List<String>, range: IntRange) = words.slice(range).joinToString(" ").trim { !it.isLetterOrDigit() }

    private fun parts(words: List<String>, changes: List<IntRange>): List<TextPart> {
        val out = ArrayList<TextPart>()
        var at = 0
        fun add(until: Int, changed: Boolean) {
            if (until <= at) return
            if (out.isNotEmpty()) out += TextPart(" ", false)
            out += TextPart(words.subList(at, until).joinToString(" "), changed)
            at = until
        }
        for (c in changes) { add(c.first, false); add(c.last + 1, true) }
        add(words.size, false)
        return out
    }

    private companion object {
        val common = listOf(
            Regex("\\bwhat means (.+?)(?=\\?|\\.|$)", RegexOption.IGNORE_CASE) to "What does $1 mean",
            Regex("\\bdo you can\\b", RegexOption.IGNORE_CASE) to "Can you",
            Regex("\\b(when (?:i|he|she) was) (child|kid|teenager|student|baby)\\b", RegexOption.IGNORE_CASE) to "$1 a $2"
        )
    }
}
