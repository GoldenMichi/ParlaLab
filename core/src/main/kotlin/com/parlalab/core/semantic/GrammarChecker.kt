package com.parlalab.core.semantic

import com.parlalab.core.model.GrammarIssue
import com.parlalab.core.text.TextNormalizer

/**
 * Errores frecuentes de quien habla español. Solo reglas seguras: es preferible
 * callar a corregir algo que estaba bien.
 */
class GrammarChecker(private val words: WordMeanings) {

    fun check(text: String): List<GrammarIssue> {
        val t = TextNormalizer.splitWords(text).map { w -> w.lowercase().replace('’', '\'').trim { !it.isLetterOrDigit() } }
        val line = t.joinToString(" ")
        val found = mutableListOf<GrammarIssue>()
        for (rule in rules) rule.pattern.find(line)?.let { m -> found += GrammarIssue(m.value, rule.fix(m.groupValues), rule.why) }
        found += verbs(t)
        return found.distinctBy { it.original }.take(3)
    }

    private fun verbs(t: List<String>): List<GrammarIssue> = buildList {
        for (i in 0 until t.size - 1) {
            val subject = t[i]
            var v = i + 1
            while (t.getOrNull(v) in adverbs) v++
            val verb = t.getOrNull(v) ?: continue
            val before = t.getOrNull(i - 1)
            val phrase = t.subList(i, v + 1).joinToString(" ")
            val lead = t.subList(i, v).joinToString(" ")
            // Tras "does", "let", "help"... el verbo va en forma base.
            if (subject in setOf("he", "she", "it") && before !in inverted && isPlainVerb(verb)) {
                add(GrammarIssue(phrase, "$lead ${third(verb)}", "Con he, she o it el verbo en presente lleva -s."))
            }
            if (subject in setOf("i", "we", "they") && before !in inverted && isThirdPerson(verb)) {
                add(GrammarIssue(phrase, "$lead ${third(verb, undo = true)}", "La -s final del verbo solo va con he, she o it."))
            }
            if (subject in setOf("do", "does", "did", "don't", "doesn't", "didn't", "can", "can't", "must", "should", "will", "won't", "could", "would") && i + 1 < t.size) {
                val base = words.irregularBase(verb)?.takeIf { words.isPast(verb) && it != "be" }
                if (base != null && v == i + 1 && subject.startsWith("d")) add(GrammarIssue(phrase, "$lead $base", "Después de «$subject» el verbo va en forma base."))
            }
        }
    }

    private fun isPlainVerb(w: String) = w in commonVerbs
    private fun isThirdPerson(w: String) = w.endsWith("s") && commonVerbs.any { third(it) == w }

    private fun third(verb: String, undo: Boolean = false): String {
        if (undo) return commonVerbs.first { third(it) == verb }
        return when {
            verb == "have" -> "has"
            verb.endsWith("y") && verb[verb.length - 2] !in "aeiou" -> verb.dropLast(1) + "ies"
            verb.endsWith("s") || verb.endsWith("sh") || verb.endsWith("ch") || verb.endsWith("x") || verb.endsWith("o") -> verb + "es"
            else -> verb + "s"
        }
    }

    private companion object {
        val adverbs = setOf("usually", "always", "often", "sometimes", "never", "normally", "really", "also", "rarely", "generally")
        val inverted = setOf("does", "do", "did", "can", "could", "will", "would", "should", "must", "may", "might", "let", "help", "make", "makes", "made", "doesn't", "don't", "didn't", "if", "that", "recommend", "suggest", "to", "see", "watch", "hear", "and", "than", "with", "of", "for", "about", "like", "want", "have")
        val commonVerbs = ("work live study go have want need like love play eat drink sleep watch read write speak talk listen walk run drive cook clean buy sell pay teach learn know think believe feel " +
            "help make take give get come leave start finish wake arrive travel visit wear use try cry say tell ask answer open close enjoy prefer hate wash brush do call stay sit stand swim dance sing").split(' ').toSet()

        private class Rule(val pattern: Regex, val why: String, val fix: (List<String>) -> String)

        private fun rule(pattern: String, fix: String, why: String) = Rule(Regex("\\b(?:$pattern)\\b"), why) { g -> Regex("\\$(\\d)").replace(fix) { g[it.groupValues[1].toInt()] } }
        private fun rule(pattern: String, why: String, fix: (List<String>) -> String) = Rule(Regex("\\b(?:$pattern)\\b"), why, fix)

        private fun gerund(verb: String) = when {
            verb.endsWith("ie") -> verb.dropLast(2) + "ying"
            verb.endsWith("e") && !verb.endsWith("ee") && verb != "be" -> verb.dropLast(1) + "ing"
            verb in setOf("swim", "run", "sit", "get", "stop", "shop", "put", "cut", "plan") -> verb + verb.last() + "ing"
            else -> verb + "ing"
        }

        val rules = listOf(
            rule("i am agree", "I agree", "«Agree» ya es un verbo: no lleva «am»."),
            rule("i'm agree", "I agree", "«Agree» ya es un verbo: no lleva «am»."),
            rule("i have (\\w+(?: \\w+)?) years(?: old|$)", "I am $1 years old", "La edad se dice con «be», no con «have»."),
            rule("(he|she) has (\\w+(?: \\w+)?) years(?: old|$)", "$1 is $2 years old", "La edad se dice con «be», no con «have»."),
            rule("(people|they|we|you) is", "$1 are", "«People», «they», «we» y «you» llevan «are»."),
            rule("(people|they|we|you) was", "$1 were", "«People», «they», «we» y «you» llevan «were»."),
            rule("(he|she|it) are", "$1 is", "Con he, she o it se usa «is»."),
            rule("i is", "I am", "Con «I» se usa «am»."),
            rule("i are", "I am", "Con «I» se usa «am»."),
            rule("(can|must|should|will|could) to (\\w+)", "$1 $2", "Después de can, must, should o will no va «to»."),
            rule("more (better|easier|bigger|cheaper|faster|older|younger|smaller|worse|happier)", "$1", "El comparativo ya lleva -er: no necesita «more»."),
            rule("(informations|advices|furnitures|homeworks|equipments|knowledges)", "Es un nombre incontable: no tiene plural.") { it[1].dropLast(1) },
            rule("enjoy to (\\w+)", "Después de «enjoy» el verbo va en -ing.") { "enjoy " + gerund(it[1]) },
            rule("(depend|depends) of", "$1 on", "Se dice «depend on»."),
            rule("interested on", "interested in", "Se dice «interested in»."),
            rule("married with", "married to", "Se dice «married to»."),
            rule("arrive to", "arrive at", "Se dice «arrive at» (un lugar) o «arrive in» (una ciudad)."),
            rule("(listen|listening|listens) (music|the radio|songs|podcasts)", "$1 to $2", "Se dice «listen to»."),
            rule("explain me", "explain to me", "Se dice «explain to me»."),
            rule("(go|goes|going|went) to home", "$1 home", "«Home» no lleva «to» con go."),
            rule("in (monday|tuesday|wednesday|thursday|friday|saturday|sunday)", "on $1", "Con los días de la semana se usa «on»."),
            rule("(at|on) the (morning|afternoon|evening)", "in the $2", "Se dice «in the morning / afternoon / evening»."),
            rule("in the night", "at night", "Se dice «at night»."),
            rule("much (people|friends|books|things|cars|students|times)", "many $1", "Con nombres contables se usa «many»."),
            rule("(childrens|peoples|mens|womens)", "Ya es plural: no lleva -s.") { it[1].dropLast(1) },
            rule("(i|we|they) going", "Falta el verbo «be».") { if (it[1] == "i") "I am going" else "${it[1]} are going" },
            rule("(he|she) going", "$1 is going", "Falta el verbo «be»."),
            rule("a (apple|orange|egg|engineer|hour|umbrella|office|actor|artist|architect|old|interesting|important|easy|uncle|aunt|airport|apartment)", "an $1", "Antes de sonido vocálico se usa «an»."),
            rule("an (university|car|house|book|teacher|student|doctor|job|dog|cat|city|european)", "a $1", "Antes de sonido consonántico se usa «a»."),
            rule("since (\\w+) (years|months|weeks|days|hours)", "for $1 $2", "Para la duración se usa «for»; «since» indica el inicio."),
            rule("in my free times", "in my free time", "«Time» es incontable aquí."),
            rule("i like (play|read|watch|listen|eat|dance|swim|cook|travel|study|run|sing|walk|sleep)", "I like to $1", "Después de «like», usa «to» o la forma en -ing.")
        )
    }
}
