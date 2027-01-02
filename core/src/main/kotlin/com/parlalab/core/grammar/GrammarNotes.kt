package com.parlalab.core.grammar

import com.parlalab.core.semantic.WordMeanings

/** Explica en español una corrección. Si no reconoce el tipo de error, solo dice cuál es la forma correcta. */
internal class GrammarNotes(private val meanings: WordMeanings, private val question: Boolean) {

    /** [a] es lo dicho y [b] lo correcto, palabra por palabra; [before] y [after], lo que las rodea en la oración corregida. */
    fun explain(a: List<String>, b: List<String>, before: List<String>, after: List<String>): String {
        // De «don't» a «doesn't» solo cambia el verbo
        if (a.isNotEmpty() && b.isNotEmpty() && a.sorted() != b.sorted()) {
            if (a.first() == b.first()) return explain(a.drop(1), b.drop(1), before + b.first(), after)
            if (a.last() == b.last()) return explain(a.dropLast(1), b.dropLast(1), before, listOf(b.last()) + after)
        }
        val x = show(a)
        val y = show(b)
        return when {
            a.isEmpty() -> missing(b, y, before, after)
            b.isEmpty() -> extra(a, x, before, after)
            a.size > 1 && a.sorted() == b.sorted() -> "Cambia el orden de las palabras: «$y»."
            a[0] in setOf("more", "most") && b.any { it.endsWith("er") || it.endsWith("est") } -> "Con los adjetivos cortos se usa «${b.last()}», no «$x»."
            a.size == 1 && b.size == 1 -> changed(a[0], b[0], before, ageAhead = "years" in after.take(4))
            x.replace(" ", "") == y.replace(" ", "") -> "Se escribe «$y»."
            question && b.any { it in does } && a.none { it in does } -> "En las preguntas se usa do, does o did: «$y»."
            a == listOf("to") + a.drop(1) && b.size == 1 && b[0].endsWith("ing") -> "Después de «${before.lastOrNull().orEmpty()}» el verbo va con -ing, sin «to»: «$y»."
            b.size == 2 && b[0] in setOf("have", "has") && a.size == 1 && after.any { it == "since" || it == "for" } -> "Para algo que empezó antes y sigue ahora se usa el presente perfecto: «$y»."
            else -> instead(x, y)
        }
    }

    private fun instead(x: String, y: String) = "Se dice «$y», no «$x»."

    /** «I» siempre va en mayúscula. */
    private fun show(words: List<String>) = words.joinToString(" ") { if (it == "i") "I" else it }

    private fun extra(a: List<String>, x: String, before: List<String>, after: List<String>): String {
        val previous = before.lastOrNull()
        return when {
            a.all { it in articles } -> "Aquí no va el artículo «$x»."
            x == "to" && previous in modals || x == "to" && question && before.any { it in modals } -> "Después de «${before.last { it in modals }}» no va «to»."
            x == "will" && before.takeLast(3).any { it == "if" || it == "when" } -> "En la parte de «if» o «when» no va «will»."
            a.size == 1 && a[0] in be && after.firstOrNull().let { it != null && 'v' in meanings.kinds(it) } -> "Sobra «$x»: «${after.first()}» ya es el verbo."
            else -> "Sobra «$x»."
        }
    }

    private fun missing(b: List<String>, y: String, before: List<String>, after: List<String>): String {
        val next = after.firstOrNull()
        return when {
            b.all { it in articles } -> "Falta el artículo «$y»."
            y == "to" && next != null && 'v' in meanings.kinds(next) && before.lastOrNull().let { it != null && (it in people || 'v' in meanings.kinds(it)) } -> "Falta «to» antes del verbo «$next»."
            b.size == 1 && y in prepositions -> if (before.isEmpty()) "Falta la preposición «$y»." else "Falta la preposición «$y» después de «${before.last()}»."
            b[0] in does && ("not" in b || next == "not" || question) -> if (question) "En esta pregunta hace falta el auxiliar «${b[0]}»." else "La negación se forma con don't, doesn't o didn't y el verbo en su forma base."
            b[0] in subjects -> "Falta el sujeto «${show(b.take(1))}»: en inglés casi nunca se omite."
            b.size == 1 && (y in be || y in have || y in modals || y == "been") -> "Falta «$y» antes de «${next ?: ""}».".replace(" antes de «»", "")
            else -> "Falta «$y»."
        }
    }

    private fun changed(x: String, y: String, before: List<String>, ageAhead: Boolean): String {
        val previous = before.lastOrNull { it !in adverbs && !(question && it in subjects) }
        val sameVerb = agreement.any { x in it && y in it }
        val related = meanings.bases(x).any { it in meanings.bases(y) }
        return when {
            x == "a" && y == "an" -> "Antes de un sonido de vocal va «an»."
            x == "an" && y == "a" -> "Antes de un sonido de consonante va «a»."
            x in prepositions && y in prepositions -> "Aquí va la preposición «$y», no «$x»."
            setOf(x, y) == setOf("less", "fewer") -> "Con cosas que se pueden contar va «fewer», no «less»."
            x in setOf("a", "an") && y == "some" -> "Con lo que no se cuenta va «some», no «$x»."
            x in negatives && negatives[x] == y -> "En inglés no se niega dos veces: después de una negación va «$y», no «$x»."
            x in quantity && y in quantity -> "Many y few van con cosas que se pueden contar; much y little, con las que no."
            sameVerb -> "El verbo tiene que concordar con el sujeto: «$y», no «$x»."
            x in setOf("this", "that", "these", "those") && y in setOf("this", "that", "these", "those") -> "This y that son singulares; these y those, plurales."
            x == "good" && y == "well" -> "Para decir cómo se hace algo va «well», no «good»."
            x.endsWith("ed") && x !in meanings && meanings.irregularBase(y) != null -> "«${meanings.irregularBase(y)}» es irregular: se dice «$y», no «$x»."
            x == y + "s" && x !in meanings && y in meanings && meanings.bases(y).any { it != y } -> "«$y» ya es plural: no lleva -s."
            !related && x !in functionWords && meanings.kinds(x).isEmpty() && looksLike(x, y) -> "Se escribe «$y»."
            !related && x in have && y in be && ageAhead -> "La edad se dice con el verbo be: «$y», no «$x»."
            !related -> instead(x, y)
            previous in baseAfter && y in meanings.bases(x) -> "Después de «${before.last { it in baseAfter || it == "not" }.let { if (it == "not") "$previous not" else it }}» el verbo va en su forma base: «$y»."
            x.endsWith("ed") && y.endsWith("ing") && 'a' in meanings.kinds(x) && previous in be -> "Con -ing se dice lo que causa la sensación; con -ed, cómo te sientes."
            y.endsWith("ing") -> if (previous in be || previous == "been") "Después de «$previous» el verbo va con -ing: «$y»." else "Aquí el verbo va con -ing: «$y»."
            x.endsWith("ing") && y.endsWith("ed") && previous !in have -> "Con -ed se dice cómo te sientes; con -ing, lo que causa esa sensación."
            previous in have -> "Después de «$previous» va el participio: «$y»."
            y == x + "s" || y == x + "es" || (x.endsWith("y") && y == x.dropLast(1) + "ies") || x == y + "s" || x == y + "es" || (y.endsWith("y") && x == y.dropLast(1) + "ies") -> number(x, y, before.lastOrNull())
            meanings.isPast(y) && !meanings.isPast(x) -> "Aquí el verbo va en pasado: «$y»."
            meanings.isPast(x) && y in meanings.bases(x) -> "Aquí el verbo no va en pasado: «$y»."
            else -> "La forma correcta es «$y»."
        }
    }

    /** Con o sin «s»: plural de un nombre, o verbo con he, she, it. */
    private fun number(x: String, y: String, previous: String?): String {
        val kinds = meanings.kinds(y)
        val afterNoun = previous != null && previous !in functionWords && 'n' in meanings.kinds(previous)
        val verb = 'v' in kinds && ('n' !in kinds || previous in subjects || previous in adverbs || afterNoun)
        return when {
            verb -> if (y.length > x.length) "Con he, she, it o un nombre en singular el verbo lleva -s: «$y»." else "El verbo solo lleva -s con he, she, it o un nombre en singular: «$y»."
            y.length > x.length -> "Aquí va en plural: «$y»."
            else -> "Aquí va en singular: «$y»."
        }
    }

    companion object {
        private val articles = setOf("a", "an", "the")
        private val prepositions = setOf("in", "on", "at", "to", "of", "for", "with", "from", "by", "about", "into", "as", "like", "since", "during", "than")
        private val does = setOf("do", "does", "did")
        private val subjects = setOf("i", "you", "he", "she", "it", "we", "they")
        private val people = subjects + setOf("me", "him", "her", "us", "them")
        private val negatives = mapOf("nothing" to "anything", "nobody" to "anybody", "none" to "any", "no" to "any", "never" to "ever", "nowhere" to "anywhere")
        private val be = setOf("am", "is", "are", "was", "were", "be")
        private val have = setOf("have", "has", "had")
        private val modals = setOf("will", "would", "can", "could", "should", "must", "may", "might")
        private val baseAfter = modals + does + "to"
        private val adverbs = setOf("not", "never", "always", "usually", "often", "sometimes", "already", "ever", "just", "also", "really", "still", "only")
        private val quantity = setOf("much", "many", "few", "little", "less", "fewer")
        private val agreement = listOf(setOf("am", "is", "are"), setOf("was", "were"), setOf("have", "has"), setOf("do", "does"))

        /** Salen tantas veces que encontrarlas en otro sitio no significa que se hayan movido. */
        val linkWords: Set<String> = articles + prepositions + setOf("and", "that")

        /** Palabras que no nombran nada: casi todas faltan en el vocabulario. */
        val functionWords: Set<String> = articles + prepositions + does + subjects + be + have + modals + adverbs + quantity + (
            "been being and or but so because if when where what who whom whose which why how that this these those there here me him her us them my your his its our their mine yours hers ours theirs " +
                "no yes ok not some any every each all both either neither other another such same more most very too enough than then while although though unless until before after without between under over " +
                "up down out off through across against among around behind near nothing something anything everything nobody somebody anybody everybody someone anyone everyone myself yourself himself herself " +
                "itself ourselves themselves shall let maybe hello hi well"
            ).split(' ')

        /** Se escriben parecido: una falta de ortografía, no otra palabra. */
        fun looksLike(a: String, b: String): Boolean {
            var row = IntArray(b.length + 1) { it }
            for (i in 1..a.length) {
                val next = IntArray(b.length + 1)
                next[0] = i
                for (j in 1..b.length) next[j] = minOf(row[j] + 1, next[j - 1] + 1, row[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
                row = next
            }
            return row[b.length] * 2 <= maxOf(a.length, b.length)
        }
    }
}
