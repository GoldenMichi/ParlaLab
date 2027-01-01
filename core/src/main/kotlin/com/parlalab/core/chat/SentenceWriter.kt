package com.parlalab.core.chat

/** Lista de palabras que escribe el usuario. */
object WordList {
    const val MAX = 40
    private const val MAX_WORDS_IN_PHRASE = 5
    private val bullet = Regex("^\\s*(\\d+[.)]|[-•*])\\s+")
    /** «deadline - plazo» o «deadline: plazo»: solo interesa la parte en inglés. */
    private val translation = Regex("\\s+[-–—=]\\s+|\\s*[:=\\t(]\\s*")

    /** Una palabra o expresión por línea, o separadas por comas. Si todo va seguido, por espacios. */
    fun parse(text: String): List<String> {
        val parts = text.split('\n', ',', ';').map { clean(it) }.filter { part -> part.any { it.isLetter() } }
        val words = parts.flatMap { if (it.count { c -> c == ' ' } >= MAX_WORDS_IN_PHRASE) it.split(' ') else listOf(it) }
        return words.filter { it.length <= 40 }.distinctBy { it.lowercase() }
    }

    private fun clean(part: String): String {
        val word = part.replace(bullet, "").split(translation).first().replace('’', '\'').replace(Regex("\\s+"), " ").trim { !it.isLetterOrDigit() }
        return if (word.startsWith("to ", ignoreCase = true)) word.drop(3) else word
    }

    val ready: Map<String, List<String>> = linkedMapOf(
        "Vida diaria" to listOf("wake up", "breakfast", "usually", "kitchen", "clean", "neighbor", "late", "borrow", "tired", "weekend"),
        "Viajes" to listOf("luggage", "ticket", "delay", "book", "passport", "abroad", "guide", "cheap", "arrive", "map"),
        "Trabajo y estudios" to listOf("deadline", "meeting", "improve", "report", "boss", "schedule", "exam", "salary", "team", "learn"),
        "Construcción" to listOf("concrete", "pour", "bridge", "beam", "foundation", "steel", "blueprint", "crane", "safety", "site"),
        "Verbos con preposición" to listOf("give up", "look for", "get along with", "run out of", "turn off", "find out", "pick up", "look forward to", "put on", "grow up"),
        "Conectores" to listOf("although", "however", "unless", "because", "instead", "while", "therefore", "besides", "until", "otherwise")
    )
}

/** Pide a la IA una oración con cada palabra y comprueba que de verdad la use. [bases] da las formas base de una palabra. */
class SentenceWriter(private val model: suspend () -> ChatModel, private val bases: suspend (String) -> Set<String>) {

    /** Adelanta la lectura de las instrucciones. */
    suspend fun prepare() = model().prepare(START)

    /** [written] son las palabras anteriores con su oración. Falla si la IA no consigue una oración válida. */
    suspend fun write(word: String, written: List<Pair<String, String>>): String {
        val asked = START + written.joinToString("") { (w, sentence) -> turn(w) + sentence + "<|im_end|>\n" }
        for (attempt in 0 until ATTEMPTS) {
            // Último recurso: que la oración empiece por la palabra.
            val start = if (attempt == ATTEMPTS - 1) word.replaceFirstChar { it.uppercase() } else ""
            val raw = start + model().complete(asked + turn(word) + start, 40) { soFar -> soFar.trimStart().let { ChatPrompt.finishedLength(it) == 0 && '\n' !in it } }
            val sentence = tidy(raw)
            if (isGood(sentence, word) && written.none { it.second == sentence }) return sentence
        }
        error("La IA no pudo escribir una oración con «$word».")
    }

    private fun turn(word: String) = "<|im_start|>user\nWord: ${ChatPrompt.clean(word)}<|im_end|>\n${ChatPrompt.AI_START}"

    private fun tidy(raw: String): String {
        val text = raw.trim().substringBefore('\n').replace(Regex("[*\"“”]"), "").replace('’', '\'').replace(Regex("\\s+"), " ").trim()
        return firstSentence.find(text)?.value ?: text
    }

    /** Una oración entera, ni muy corta ni muy larga, sin cifras ni signos que estorben al repetirla. */
    internal suspend fun isGood(sentence: String, word: String): Boolean {
        val words = tokens(sentence)
        return words.size in 4..14 && words.zipWithNext().none { (a, b) -> a == b } && sentence.last() in ".!?" && sentence.all { it.isLetter() || it in " ',.!?-" } && uses(words, word)
    }

    /** La palabra puede estar conjugada o en plural; una expresión, separada: «gets along well with». */
    private suspend fun uses(sentence: List<String>, word: String): Boolean {
        val wanted = tokens(word).filterNot { it in placeholders }.ifEmpty { tokens(word) }
        val forms = wanted.map { bases(it) + it }
        val found = sentence.map { bases(it) + it }
        fun follow(from: Int, next: Int): Boolean = next == forms.size ||
            (from..minOf(from + if (next == 0) found.size else 2, found.lastIndex)).any { i -> found[i].any { it in forms[next] } && follow(i + 1, next + 1) }
        return follow(0, 0)
    }

    private fun tokens(text: String) = text.lowercase().split(Regex("[^\\p{L}\\d']+")).filter { it.isNotEmpty() }

    companion object {
        private const val ATTEMPTS = 5
        private val firstSentence = Regex("^.*?[.!?](?=\\s|$)")
        private val placeholders = setOf("someone", "somebody", "something", "sb", "sth")

        internal val START: String = listOf(
            "kitchen" to "My sister cooks dinner in the kitchen every night.", "give up" to "He gave up coffee last month.", "expensive" to "That phone is too expensive for me."
        ).joinToString("", prefix = """
            <|im_start|>system
            You write practice sentences for learners of English. For each word, write one short, natural sentence of 5 to 10 words that uses that word. Use everyday situations and different people. Write only the sentence.<|im_end|>

        """.trimIndent()) { (word, sentence) -> "<|im_start|>user\nWord: $word<|im_end|>\n${ChatPrompt.AI_START}$sentence<|im_end|>\n" }
    }
}
