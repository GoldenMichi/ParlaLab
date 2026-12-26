package com.parlalab.core.semantic

/** Vocabulario con sentidos y relaciones de WordNet, más las formas irregulares del inglés. */
class WordMeanings(lines: Sequence<String>) {

    private class Word(val senses: IntArray, val related: Set<String>, val opposite: Set<String>, val kinds: String)

    private val words = HashMap<String, Word>(32_000)
    private val parents = HashMap<Int, IntArray>(50_000)

    init {
        var links = false
        for (line in lines) {
            if (line == "#") { links = true; continue }
            val f = line.split(' ')
            if (links) parents[f[0].toInt()] = ids(f[1])
            else words[f[0]] = Word(ids(f[1]), set(f[2]), set(f[3]), f[4])
        }
    }

    private fun ids(text: String) = text.split(',').map { it.toInt() }.toIntArray()
    private fun set(text: String) = if (text == "-") emptySet() else text.split(',').toSet()

    operator fun contains(word: String): Boolean = word in words

    /** Clases de palabra posibles: n, v, a (adjetivo), r (adverbio), p (nombre propio). */
    fun kinds(word: String): Set<Char> = bases(word).flatMap { words[it]?.kinds.orEmpty().toList() }.toSet()

    /** Formas base posibles: "studies" puede ser "study"; "left", "left" o "leave". */
    fun bases(word: String): Set<String> = cache.getOrPut(word) {
        buildSet {
            irregular[word]?.let { add(it) }
            if (word in words || irregular[word] == null) add(word)
            fun tryAll(vararg options: String) = options.filter { it.length > 1 && it in words }.forEach { add(it) }
            if (word.length > 3 && word.endsWith("s") && !word.endsWith("ss")) {
                tryAll(word.dropLast(1))
                if (word.endsWith("es")) tryAll(word.dropLast(2))
                if (word.endsWith("ies")) tryAll(word.dropLast(3) + "y")
                if (word.endsWith("ves")) tryAll(word.dropLast(3) + "f", word.dropLast(3) + "fe")
            }
            for (suffix in listOf("ed", "ing", "er", "est")) if (word.length > suffix.length + 2 && word.endsWith(suffix)) {
                val stem = word.dropLast(suffix.length)
                if ((suffix == "er" || suffix == "est") && 'a' !in words[stem]?.kinds.orEmpty() + words[stem + "e"]?.kinds.orEmpty() + words[stem.dropLast(1)]?.kinds.orEmpty() + words[stem.dropLast(1) + "y"]?.kinds.orEmpty()) continue
                tryAll(stem, stem + "e")
                if (stem.length > 2 && stem.last() == stem[stem.length - 2]) tryAll(stem.dropLast(1))
                if (stem.endsWith("i")) tryAll(stem.dropLast(1) + "y")
            }
        }
    }

    private val cache = HashMap<String, Set<String>>()

    /** 1 = misma palabra, 0 = sin relación conocida. */
    fun closeness(a: String, b: String): Double {
        if (a == b) return 1.0
        val x = bases(a)
        val y = bases(b)
        if (x.any { it in y }) return 1.0
        var best = 0.0
        for (p in x) for (q in y) {
            val u = words[p] ?: continue
            val v = words[q] ?: continue
            if (q in u.opposite || p in v.opposite) return 0.0
            if (u.senses.any { it in v.senses }) best = maxOf(best, 0.95)
            else if (q in u.related || p in v.related) best = maxOf(best, 0.9)
            else if (best < 0.7 && (isKindOf(u.senses.first(), v.senses.first()) || isKindOf(v.senses.first(), u.senses.first()))) best = 0.7
        }
        return best
    }

    /** "coffee" es un tipo de "drink". Solo dos pasos: más arriba todo se parece. */
    private fun isKindOf(sense: Int, target: Int): Boolean =
        parents[sense].orEmpty().any { up -> up == target || parents[up].orEmpty().any { it == target } }

    private fun IntArray?.orEmpty() = this ?: IntArray(0)

    fun opposite(a: String, b: String): Boolean {
        val x = bases(a)
        val y = bases(b)
        if (x.any { it in y }) return false
        return x.any { p -> y.any { q -> q in Equivalences.opposites[p].orEmpty() || q in words[p]?.opposite.orEmpty() || p in words[q]?.opposite.orEmpty() } }
    }

    fun isPast(word: String): Boolean = word in pastForms || (word.endsWith("ed") && word !in words && bases(word).size > 1)

    /** Forma base de un verbo irregular en pasado o participio; null si no lo es. */
    fun irregularBase(word: String): String? = irregular[word]

    companion object {
        private const val VERBS = "be was been;be were been;begin began begun;break broke broken;bring brought;build built;buy bought;catch caught;choose chose chosen;come came;cost cost;cut cut;do did done;" +
            "draw drew drawn;drink drank drunk;drive drove driven;eat ate eaten;fall fell fallen;feel felt;fight fought;find found;fly flew flown;forget forgot forgotten;get got gotten;give gave given;" +
            "go went gone;grow grew grown;have had;hear heard;hide hid hidden;hold held;keep kept;know knew known;lead led;learn learnt;leave left;lend lent;let let;lose lost;make made;mean meant;meet met;" +
            "pay paid;put put;read read;ride rode ridden;ring rang rung;rise rose risen;run ran;say said;see saw seen;sell sold;send sent;set set;show showed shown;sing sang sung;sit sat;sleep slept;" +
            "speak spoke spoken;spend spent;stand stood;steal stole stolen;swim swam swum;take took taken;teach taught;tell told;think thought;throw threw thrown;understand understood;wake woke woken;" +
            "wear wore worn;win won;write wrote written;dream dreamt;become became;blow blew blown;bite bit bitten;burn burnt;hit hit;hurt hurt;shake shook shaken;shine shone;shut shut"
        private const val OTHERS = "is=be;are=be;am=be;has=have;does=do;goes=go;men=man;women=woman;children=child;people=person;feet=foot;teeth=tooth;mice=mouse;lives=live;better=good;best=good;worse=bad;worst=bad;" +
            "further=far;more=much;most=much;less=little;least=little;knives=knife;wives=wife;leaves=leave;loaves=loaf;potatoes=potato;tomatoes=tomato;me=i;my=i;mine=i;myself=i"
        private val pastForms = VERBS.split(';').flatMap { it.split(' ').let { f -> if (f.size > 1 && f[1] != f[0]) listOf(f[1]) else emptyList() } }.toSet()
        private val irregular: Map<String, String> = VERBS.split(';').flatMap { line -> line.split(' ').let { f -> f.drop(1).filter { it != f[0] }.map { it to f[0] } } }.toMap() +
            OTHERS.split(';').associate { it.substringBefore('=') to it.substringAfter('=') }
    }
}
