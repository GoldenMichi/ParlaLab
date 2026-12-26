package com.parlalab.core.semantic

import com.parlalab.core.model.SemanticCheck
import com.parlalab.core.model.SemanticResult
import com.parlalab.core.speech.SemanticAnswerEvaluator
import com.parlalab.core.text.TextNormalizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Semantic Answer Evaluator sin conexión. No busca palabras iguales: reduce cada
 * frase a sus datos (acciones, cosas, cantidades, horas, nombres, negación), los
 * empareja por significado y comprueba qué dato falta o cambia. Lo que ya estaba
 * en la pregunta se puede omitir: a "What time...?" vale "At seven".
 */
class LocalSemanticEvaluator(
    private val meanings: suspend () -> WordMeanings,
    /** Palabras que el reconocedor puede conocer; un nombre desconocido no se puede exigir. */
    private val isKnown: suspend (String) -> Boolean = { true }
) : SemanticAnswerEvaluator {

    override suspend fun evaluate(question: String, references: List<String>, answer: String): SemanticResult = withContext(Dispatchers.Default) {
        val words = meanings()
        val names = references.flatMap { properNames(it) }.toSet().filterNot { isKnown(it) }.toSet()
        val best = references.map { Comparison(words, question, it, answer, names).result() }
            .maxWith(compareBy({ it.failedChecks.isEmpty() }, { it.score }))
        best.copy(grammar = GrammarChecker(words).check(answer))
    }

    internal companion object {
        fun properNames(text: String): List<String> {
            val sentenceStart = Regex("(?:^|[.!?]\\s+)[\"'“]*(\\p{L}+)").findAll(text).map { it.groups[1]!!.range.first }.toSet()
            return Regex("\\p{Lu}\\p{L}+").findAll(text).filter { it.range.first !in sentenceStart }.map { it.value.lowercase() }.toList()
        }
    }
}

private enum class Role { ACTION_LIGHT, CONTENT, MODIFIER, NAME }

/** Una idea de la frase: una palabra o una expresión ("wake up"). */
private class Idea(val text: String, val words: List<String>, val group: Int?, val role: Role, val weight: Double, val position: Int, val aside: Boolean)

private class Amount(val value: String, val minutes: Int?, val period: Char?, val noun: String?, val position: Int, val text: String)

private class Sentence(val ideas: List<Idea>, val amounts: List<Amount>, val negative: Boolean, val opening: String?, val subjects: Set<String>)

private class Comparison(
    private val words: WordMeanings, question: String, private val reference: String, private val answer: String, private val unknownNames: Set<String>
) {
    private val names = LocalSemanticEvaluator.properNames(reference).toSet()
    /** El segundo nombre de "Lima, Peru" solo precisa el primero. */
    private val regions = Regex("\\p{Lu}\\p{L}+, (\\p{Lu}\\p{L}+)[.!?]?$").find(reference)?.groupValues?.get(1)?.lowercase()?.let { setOf(it) }.orEmpty()
    private val asked = read(question)
    private val ref = read(reference)
    private val said = read(answer)
    private val problems = mutableListOf<String>()
    private val tips = mutableListOf<String>()

    fun result(): SemanticResult {
        if (TextNormalizer.normalize(reference) == TextNormalizer.normalize(answer)) {
            return SemanticResult(100, SemanticCheck.entries.associateWith { true }, "Dijiste lo mismo que la respuesta de referencia.")
        }
        val used = mutableSetOf<Idea>()
        val pairs = ref.ideas.flatMap { r -> said.ideas.map { s -> Triple(r, s, closeness(r, s)) } }.filter { it.third >= 0.65 }.sortedByDescending { it.third }
        val matched = LinkedHashMap<Idea, Double>()
        for ((r, s, c) in pairs) if (r !in matched && s !in used) { matched[r] = c; used += s }

        val negationOk = polarity()
        val amounts = amounts()
        val missing = ref.ideas.filter { it !in matched }
        val extra = said.ideas.filter { it !in used && it.role != Role.MODIFIER && !given(it) }
        val unheard = missing.filter { it.role == Role.NAME && it.text in unknownNames }
        val required = missing.filter { !given(it) && it.role != Role.MODIFIER && it !in unheard }

        var informationOk = true
        var namesOk = true
        for (m in ref.ideas.filter { it !in matched }) {
            val contrary = said.ideas.firstOrNull { s -> m.words.any { a -> s.words.any { b -> words.opposite(a, b) } } }
            if (contrary != null) { informationOk = false; problems += "«${contrary.text}» es lo contrario de «${m.text}»." }
        }
        if (informationOk) for (m in missing.filter { it.role == Role.CONTENT || it.role == Role.NAME }) {
            // El reconocedor escribe otra cosa cuando no conoce un nombre; solo es un error claro si oyó otro nombre propio.
            if (m in unheard && extra.none { x -> x.words.any { it !in words || 'p' in words.kinds(it) } }) { tips += "No pude comprobar el nombre «${m.text}»: el reconocedor no lo conoce."; continue }
            val rival = extra.firstOrNull { x -> !x.aside && x.role != Role.ACTION_LIGHT && (m.role == Role.NAME || sameKind(m, x)) } ?: continue
            if (given(m) && required.isEmpty() && used.any { it.role != Role.MODIFIER }) continue
            if (m.role == Role.NAME) namesOk = false else informationOk = false
            problems += "Dijiste «${rival.text}» y la referencia dice «${m.text}»."
        }

        val answersQuestion = person()
        val total = ref.ideas.sumOf { it.weight } + ref.amounts.size * AMOUNT
        var got = matched.entries.sumOf { (idea, c) -> idea.weight * if (c >= 0.9) 1.0 else c } + amounts.found * AMOUNT
        got += missing.filter { given(it) || it in unheard }.sumOf { it.weight }
        got += missing.filter { it !in required && it !in unheard && !given(it) }.sumOf { it.weight * 0.6 }
        var score = if (total == 0.0) (if (said.opening == ref.opening) 95.0 else 60.0) else 100 * got / total
        score -= min(15.0, 5.0 * extra.count { it.role == Role.CONTENT && !it.aside })
        // Repetir la pregunta no es responderla.
        val contributes = ref.ideas.all { it.role == Role.MODIFIER || given(it) } && ref.amounts.isEmpty() || unheard.isNotEmpty() || matched.keys.any { !given(it) } || amounts.found > 0
        if (!contributes && total > 0) score = min(score, 40.0)
        val checks = mapOf(
            SemanticCheck.KEY_INFORMATION to informationOk, SemanticCheck.NEGATION to negationOk,
            SemanticCheck.QUANTITIES_DATES_TIMES to amounts.ok, SemanticCheck.NAMES_ENTITIES to namesOk, SemanticCheck.ANSWERS_QUESTION to answersQuestion
        )
        if (checks.values.any { !it }) score = min(score, 55.0)
        val final = score.roundToInt().coerceIn(0, 100)
        val lost = required.map { "«${it.text}»" } + amounts.lost
        val explanation = when {
            problems.isNotEmpty() -> problems.distinct().take(2).joinToString(" ")
            lost.isNotEmpty() && final < 90 -> "Falta decir ${lost.take(3).joinToString(", ")}."
            else -> "Tu respuesta transmite la misma información."
        }
        if (lost.isNotEmpty() && problems.isNotEmpty()) tips += "No olvides ${lost.take(3).joinToString(", ")}."
        if (final >= 75 && said.ideas.size + said.amounts.size < (ref.ideas.size + ref.amounts.size) / 2) tips += "Intenta responder con la frase completa."
        val refPast = TextNormalizer.tokens(reference).any { words.isPast(it.value) }
        val saidPast = TextNormalizer.tokens(answer).any { words.isPast(it.value) }
        if (saidPast && !refPast) tips += "La referencia está en presente y usaste el pasado."
        if (refPast && !saidPast && TextNormalizer.tokens(answer).size > 3) tips += "La referencia está en pasado: revisa el verbo."
        return SemanticResult(final, checks, explanation, recommendations = tips.distinct().take(3))
    }

    // ---- Lectura de una frase ----

    private fun read(text: String): Sentence {
        val tokens = TextNormalizer.tokens(text).map { ordinals[it.value] ?: it.value }.toMutableList()
        var opening: String? = null
        while (tokens.isNotEmpty() && tokens[0] in openings) {
            if (tokens[0] in yes) opening = "yes" else if (tokens[0] == "no" && tokens.getOrNull(1) !in setOf("one", "body")) opening = "no" else if (tokens[0] == "no") break
            tokens.removeAt(0)
        }
        val taken = BooleanArray(tokens.size)
        // "I hate fish" es "I like fish" en negativo: así se compara con "I don't like fish".
        var flips = 0
        for (i in tokens.indices) if (words.bases(tokens[i]).any { it in dislikes }) { tokens[i] = "like"; flips++ }
        val amounts = readAmounts(tokens, taken)
        val ideas = mutableListOf<Idea>()
        val asideFrom = tokens.indices.firstOrNull { it > 1 && tokens[it] in asides } ?: Int.MAX_VALUE

        // Primero las expresiones más largas.
        for ((phrase, group) in phrases) {
            for (i in 0..tokens.size - phrase.size) {
                if ((i until i + phrase.size).any { taken[it] } || !phrase.indices.all { fits(phrase[it], tokens[i + it]) }) continue
                if (phrase.size == 1 && tokens[i] in stop) continue
                for (k in i until i + phrase.size) taken[k] = true
                val content = phrase.filter { it !in stop && it !in lightVerbs }.ifEmpty { phrase }
                val light = phrase.size == 1 && phrase[0] in lightVerbs || group in weakGroups
                ideas += Idea(tokens.subList(i, i + phrase.size).joinToString(" "), content, group, if (light) Role.ACTION_LIGHT else Role.CONTENT, if (light) 0.4 else 1.0, i, i > asideFrom)
            }
        }
        val negatives = tokens.indices.filter { !taken[it] && tokens[it] in negations }
        negatives.forEach { taken[it] = true }
        for (i in tokens.indices) {
            val w = tokens[i]
            if (taken[i] || (w in stop && w !in names)) continue
            val role = when {
                w in names && w in regions -> Role.MODIFIER
                w in names -> Role.NAME
                w in modifiers || (i > 0 && w in units && amounts.any { it.position < i && it.position >= i - 3 }) -> Role.MODIFIER
                // "Lima, Peru": con la ciudad basta.
                words.bases(w).any { it in lightVerbs } -> Role.ACTION_LIGHT
                else -> Role.CONTENT
            }
            ideas += Idea(w, listOf(w), null, role, when (role) { Role.NAME -> 1.3; Role.MODIFIER -> 0.15; Role.ACTION_LIGHT -> 0.35; Role.CONTENT -> 1.0 }, i, i > asideFrom)
        }
        return Sentence(ideas.sortedBy { it.position }, amounts, (negatives.size + flips) % 2 == 1, opening, tokens.mapNotNull { people[it] }.toSet())
    }

    private fun fits(pattern: String, token: String) = pattern == token || (pattern !in stop && pattern in words.bases(token))

    private fun readAmounts(t: MutableList<String>, taken: BooleanArray): List<Amount> {
        val out = mutableListOf<Amount>()
        fun number(i: Int) = t.getOrNull(i)?.takeIf { w -> w.isNotEmpty() && w.all { it.isDigit() } }?.toIntOrNull()
        fun take(range: IntRange) = range.forEach { taken[it] = true }
        var i = 0
        while (i < t.size) {
            var minutes: Int? = null
            var end = i
            when {
                t[i] == "noon" || t[i] == "midday" -> { out += Amount("12", 720, 'p', null, i, t[i]); taken[i] = true; i++; continue }
                t[i] == "midnight" -> { out += Amount("12", 720, 'a', null, i, t[i]); taken[i] = true; i++; continue }
                (t[i] == "half" || t[i] == "quarter") && t.getOrNull(i + 1) in setOf("past", "after", "to") && number(i + 2) != null -> {
                    val part = if (t[i] == "half") 30 else 15
                    minutes = number(i + 2)!! * 60 + if (t[i + 1] == "to") -part else part
                    end = i + 2
                }
                number(i) != null && t.getOrNull(i + 1) in setOf("past", "to") && number(i + 2) != null && number(i)!! < 60 && number(i + 2)!! in 1..12 -> {
                    minutes = number(i + 2)!! * 60 + if (t[i + 1] == "to") -number(i)!! else number(i)!!
                    end = i + 2
                }
                number(i) != null && number(i)!! in 0..23 && number(i + 1) != null && number(i + 1)!! in 0..59 -> { minutes = number(i)!! * 60 + number(i + 1)!!; end = i + 1 }
                number(i) != null -> end = i
                else -> { i++; continue }
            }
            val value = number(i)
            val from = i
            var period: Char? = null
            var next = end + 1
            var clock = minutes != null
            if (t.getOrNull(next) == "oclock") { clock = true; next++ }
            if (t.getOrNull(next) in setOf("am", "pm")) { period = t[next][0]; clock = true; next++ }
            val shift = if (t.getOrNull(next) == "in" && t.getOrNull(next + 1) == "the") 2 else if (t.getOrNull(next) == "at") 1 else 0
            dayParts[t.getOrNull(next + shift)]?.takeIf { shift > 0 }?.let { period = period ?: it; clock = true; next += shift + 1 }
            if (!clock && value != null && value in 1..12 && t.getOrNull(from - 1) in setOf("at", "around", "about", "until", "till") && (next >= t.size || t[next] in stop || t[next] in asides || t[next] in negations)) clock = true
            if (clock && minutes == null && value != null) minutes = value * 60
            take(from until next)
            val noun = if (clock) null else t.drop(next).firstOrNull { it !in stop && it !in modifiers }
            out += Amount(value?.toString() ?: "", minutes, period, noun, from, t.subList(from, next).joinToString(" "))
            i = next
        }
        return out
    }

    // ---- Comparaciones ----

    private fun closeness(a: Idea, b: Idea): Double {
        if (a.group != null && a.group == b.group) return 1.0
        if (a.role == Role.NAME) return if (b.words.any { similar(a.text, it) } || similar(a.text, answer.lowercase().filter { it.isLetter() }, inside = true)) 1.0 else 0.0
        if (a.role == Role.ACTION_LIGHT && b.role == Role.ACTION_LIGHT || a.role == Role.CONTENT && b.role == Role.ACTION_LIGHT || a.role == Role.ACTION_LIGHT) {
            val x = a.words.flatMap { words.bases(it) }
            val y = b.words.flatMap { words.bases(it) }
            if (Equivalences.loose.any { g -> x.any { it in g } && y.any { it in g } }) return 0.9
        }
        // Una expresión se parece a una palabra suelta de su grupo por WordNet ("father" y "dad" ya son grupo).
        if (a.words.size > 1 || b.words.size > 1) {
            val key = min(a.words.size, b.words.size)
            val same = a.words.count { x -> b.words.any { y -> words.closeness(x, y) >= 0.9 } }
            return if (same >= key && a.group == null || b.group == null && same >= key) 0.85 else if (a.words.last() in b.words && same >= key) 0.8 else 0.0
        }
        return words.closeness(a.words[0], b.words[0])
    }

    private fun given(idea: Idea) =
        if (idea.role == Role.NAME) asked.ideas.any { idea.text in it.words } else asked.ideas.any { closeness(idea, it) >= 0.85 }

    private fun sameKind(a: Idea, b: Idea): Boolean {
        val x = a.words.flatMap { words.kinds(it) }.toSet()
        val y = b.words.flatMap { words.kinds(it) }.toSet()
        return x.isEmpty() || y.isEmpty() || x.any { it in y }
    }

    private fun similar(a: String, b: String, inside: Boolean = false): Boolean {
        if (inside) {
            if (a.length < 4) return false
            return (0..max(0, b.length - a.length)).any { i -> distance(a, b.substring(i, min(b.length, i + a.length))) <= a.length / 4 }
        }
        return distance(a, b) <= max(a.length, b.length) / 4
    }

    private fun distance(a: String, b: String): Int {
        var row = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val next = IntArray(b.length + 1)
            next[0] = i
            for (j in 1..b.length) next[j] = minOf(row[j] + 1, next[j - 1] + 1, row[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            row = next
        }
        return row[b.length]
    }

    private fun polarity(): Boolean {
        if (ref.opening != null && said.opening != null && ref.opening != said.opening) {
            problems += "La referencia responde «${ref.opening}» y tú, «${said.opening}»."
            return false
        }
        // "Yes." o "No." a secas ya fijan el sentido.
        val refNo = ref.negative || (ref.opening == "no" && ref.ideas.isEmpty())
        val saidNo = said.negative || (said.opening == "no" && said.ideas.all { given(it) } && !said.negative && ref.negative)
        if (refNo != saidNo) {
            problems += if (saidNo) "Tu respuesta es negativa y la referencia, afirmativa." else "La referencia es negativa y tu respuesta, afirmativa."
            return false
        }
        return true
    }

    private class AmountMatch(val ok: Boolean, val found: Int, val lost: List<String>)

    private fun amounts(): AmountMatch {
        val free = said.amounts.toMutableList()
        var ok = true
        var found = 0
        val lost = mutableListOf<String>()
        for (a in ref.amounts) {
            val match = free.firstOrNull { same(a, it) && (a.noun == null || it.noun == null || words.closeness(a.noun, it.noun) >= 0.6) } ?: free.firstOrNull { same(a, it) }
            if (match != null) {
                free -= match
                found++
                if (a.noun != null && match.noun != null && words.closeness(a.noun, match.noun) < 0.6 && ref.ideas.any { r -> r.words.any { words.closeness(it, match.noun) >= 0.9 } } && said.ideas.any { r -> r.words.any { words.closeness(it, a.noun) >= 0.9 } }) {
                    ok = false
                    problems += "Cambiaste las cantidades de lugar."
                }
                continue
            }
            // "a brother" vale por "one brother".
            if (a.value == "1" && a.minutes == null && free.isEmpty()) { found++; continue }
            lost += "«${a.text}»"
            val other = free.firstOrNull { (it.minutes != null) == (a.minutes != null) } ?: free.firstOrNull()
            if (other != null) { ok = false; free -= other; problems += "Dijiste «${other.text}» y la referencia dice «${a.text}»." }
        }
        return AmountMatch(ok, found, lost)
    }

    private fun same(a: Amount, b: Amount): Boolean {
        if (a.period != null && b.period != null && a.period != b.period) return false
        val x = a.minutes ?: a.value.toIntOrNull()?.takeIf { b.minutes != null }?.times(60)
        val y = b.minutes ?: b.value.toIntOrNull()?.takeIf { a.minutes != null }?.times(60)
        return if (x != null && y != null) abs(x - y) % 720 == 0 else a.value == b.value
    }

    /** "He works..." no responde por "I work...". */
    private fun person(): Boolean {
        val expected = ref.subjects
        val used = said.subjects
        if (expected.isEmpty() || used.isEmpty() || expected.any { it in used }) return true
        // "I" y "we" se admiten entre sí: "We have a reservation" / "I have a reservation".
        if ("i" in expected && "we" in used || "we" in expected && "i" in used) return true
        problems += "Hablaste de otra persona: revisa el sujeto."
        return false
    }

    private companion object {
        const val AMOUNT = 1.3
        val yes = setOf("yes", "yeah", "yep", "sure", "ok")
        val openings = yes + setOf("no", "well", "so", "oh", "actually", "um", "uh", "hmm")
        val negations = setOf("not", "never", "no", "nobody", "nothing", "none", "neither", "nor", "without", "nowhere")
        val asides = setOf("because", "since", "but", "although", "though", "when", "while", "if", "which", "so", "then", "after", "before", "unless")
        val modifiers = setOf("usually", "normally", "generally", "typically", "often", "frequently", "always", "sometimes", "rarely", "seldom", "really", "very", "quite", "too", "also", "just", "only", "even", "still",
            "already", "about", "around", "approximately", "maybe", "probably", "perhaps", "please", "actually", "basically", "definitely", "especially", "mostly", "mainly", "together", "again", "here", "there", "all", "more", "most", "pretty", "same", "other", "own", "good", "nice", "right", "well")
        val lightVerbs = setOf("have", "eat", "drink", "get", "take", "consume", "order", "go", "travel", "use", "ride", "drive", "come", "commute", "catch", "do", "make", "play", "practice", "practise", "keep", "own", "be", "feel", "look", "seem", "want", "need", "think", "say", "tell", "give", "put", "let")
        val stop = ("a an the i you he she it we they me him her us them my your his its our their mine yours hers ours theirs myself yourself himself herself itself ourselves themselves this that these those " +
            "is are am was were be been being do does did done has had will would shall should can could may might must to of in on at by for with from into as and or than such any each every both " +
            "what which who whom whose where when why how there got oclock am pm if because since but although though while so then until till during between per s").split(' ').toSet()
        val people = mapOf("i" to "i", "we" to "we", "he" to "he", "she" to "she", "they" to "they")
        val dislikes = setOf("hate", "dislike", "detest")
        val units = setOf("year", "years", "old", "percent", "people", "dollars", "euros", "pounds", "soles")
        val dayParts = mapOf("morning" to 'a', "afternoon" to 'p', "evening" to 'p', "night" to 'p')
        val ordinals = ("first second third fourth fifth sixth seventh eighth ninth tenth eleventh twelfth thirteenth fourteenth fifteenth sixteenth seventeenth eighteenth nineteenth twentieth").split(' ')
            .withIndex().associate { it.value to "${it.index + 1}" } + (1..31).flatMap { n -> listOf("st", "nd", "rd", "th").map { "$n$it" to "$n" } }

        val phrases: List<Pair<List<String>, Int>> = Equivalences.groups.flatMapIndexed { g, group -> group.map { it to g } }.sortedByDescending { it.first.size }
        /** Grupos sobre tener, querer o poder: acompañan al dato, no lo son. */
        val weakGroups: Set<Int> = Equivalences.groups.withIndex().filter { (_, g) -> g.any { it in listOf(listOf("have", "got"), listOf("want"), listOf("must"), listOf("can"), listOf("think"), listOf("a", "few"), listOf("many"), listOf("a", "little"), listOf("certainly"), listOf("thanks"), listOf("because")) } }.map { it.index }.toSet()
    }
}
