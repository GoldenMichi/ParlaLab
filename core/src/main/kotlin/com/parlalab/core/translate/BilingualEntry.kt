package com.parlalab.core.translate

/** Un sentido de una palabra. [sense] lo distingue de los demás, en inglés. */
data class BilingualEntry(val kind: String, val sense: String?, val translations: List<String>)

/** Limpia y ordena las filas de WikDict. */
object Bilingual {
    data class Row(val entry: String, val sense: String?, val translations: String, val score: Double)

    private val kinds = mapOf(
        "Noun" to "sustantivo", "ProperNoun" to "nombre propio", "Verb" to "verbo", "Adjective" to "adjetivo", "Adverb" to "adverbio", "Preposition" to "preposición",
        "Pronoun" to "pronombre", "Conjunction" to "conjunción", "Interjection" to "interjección", "Phrase" to "frase", "Proverb" to "refrán", "Article" to "artículo", "Numeral" to "número"
    )

    fun entries(rows: List<Row>, limit: Int = 5): List<BilingualEntry> = rows.sortedByDescending { it.score }
        .mapNotNull { row ->
            val options = row.translations.replace("\u200b", "").split(" | ").map(::withoutNotes).filter { it.isNotEmpty() }.distinct()
            // Algunas traducciones agrupan variantes con barras: mejor las sencillas, si hay.
            val simple = options.filter { '/' !in it }.ifEmpty { options }.take(4)
            if (simple.isEmpty()) null
            else BilingualEntry(kinds[row.entry.substringAfter("__", "").substringBefore("__")].orEmpty(), row.sense?.replace("\u200b", "")?.trim()?.ifEmpty { null }, simple)
        }
        .distinctBy { it.kind to it.translations }.take(limit)

    /** Quita las aclaraciones entre paréntesis, que pueden ir unas dentro de otras. */
    private fun withoutNotes(text: String): String {
        var clean = text
        while (true) clean = clean.replace(Regex("\\([^()]*\\)"), " ").also { if (it == clean) return clean.replace(Regex("“[^”]*”"), " ").replace(Regex("\\s+"), " ").trim() }
    }

    /** Formas en que puede aparecer en el diccionario: "Looking forward to" está como "look forward to". */
    fun lookups(selection: String, bases: (String) -> Set<String>): List<String> {
        val text = selection.trim().trim { !it.isLetterOrDigit() }.replace('’', '\'').replace(Regex("\\s+"), " ")
        if (text.isEmpty() || text.count { it == ' ' } > 4) return emptyList()
        val words = text.lowercase().split(' ')
        val first = bases(words[0]).filter { it != words[0] }
        val last = if (words.size > 1) bases(words.last()).filter { it != words.last() } else emptyList()
        return (listOf(text, text.lowercase()) + first.map { (listOf(it) + words.drop(1)).joinToString(" ") } + last.map { (words.dropLast(1) + it).joinToString(" ") }).distinct()
    }
}
