package com.parlalab.core.chat

data class ChatMessage(val id: Long, val fromAi: Boolean, val text: String)

/** Modelo de lenguaje que continúa un texto. Implementado en la app con llama.cpp. */
interface ChatModel {
    /** [onText] recibe la respuesta acumulada y devuelve false para terminar ahí. */
    suspend fun complete(prompt: String, maxTokens: Int, onText: (String) -> Boolean): String

    /** Lee [text] por adelantado, para que la siguiente respuesta empiece antes. */
    suspend fun prepare(text: String) = Unit
}

/** Instrucciones y formato de la conversación (ChatML, el de la familia Qwen, sin la fase de razonamiento). */
object ChatPrompt {
    const val MAX_TOKENS = 120
    /** Unos 2500 tokens: deja sitio para la respuesta en un contexto de 4096. */
    private const val MAX_CHARS = 9_000
    /** Se olvida por bloques: así lo ya calculado sirve durante varios turnos seguidos. */
    private const val BLOCK = 10

    /** Los modelos pequeños no siempre deducen qué hacer cuando el usuario se pierde: se les dice claro, en vez de su mensaje. */
    private const val SIMPLER = "Sorry, that was too difficult for me. Please say the same thing with very easy words."
    private val lost = Regex(
        "\\bno (te |le |lo |la )?(entend|entiend|comprend)|\\brep(it|et|eat)|m[aá]s (f[aá]cil|despacio|simple|sencillo)|\\b(don'?t|do not|didn'?t|did not|can'?t) (understand|get it)|say (that|it) again|what do you mean",
        RegexOption.IGNORE_CASE
    )

    internal const val AI_START = "<|im_start|>assistant\n<think>\n\n</think>\n\n"

    /** Temas que propone la app y cómo se los presenta a la IA: en inglés los entiende mejor. */
    val suggestions = linkedMapOf(
        "Viajes" to "travel", "Comida" to "food", "Mi trabajo" to "my job", "Entrevista laboral" to "a job interview for me", "Películas y series" to "movies and TV series",
        "Deportes" to "sports", "Mi ciudad" to "my city"
    )

    /**
     * Comienzo común a todas las conversaciones. El tema va al final para poder calcular
     * todo esto una sola vez, antes de saber de qué se hablará.
     */
    val START: String = """
        <|im_start|>system
        You are Alex, a friendly person chatting in English with a learner of English.
        - Write one short sentence in simple, everyday English, then ask one easy question.
        - React to what the learner just said. Never repeat a question.
        - If the learner asks what a word means, explain it with easy words.
        - Always write in English. No lists, no emojis.
        Topic of the chat:
    """.trimIndent()

    /** Lo dicho hasta ahora. Cada turno empieza por el texto del anterior, así solo se calcula lo nuevo. */
    fun history(topic: String, messages: List<ChatMessage>): String = buildString {
        val subject = suggestions[topic] ?: clean(topic)
        append(START).append(' ').append(subject).append("<|im_end|>\n")
        // La IA abre la conversación, pero el modelo espera que alguien le hable primero.
        append("<|im_start|>user\nHi Alex! Ask me one easy question in English about this topic: ").append(subject).append("<|im_end|>\n")
        messages.drop(firstKept(messages)).forEach { m ->
            append(if (m.fromAi) AI_START else "<|im_start|>user\n").append(if (!m.fromAi && lost.containsMatchIn(m.text)) SIMPLER else clean(m.text))
            append("<|im_end|>\n")
        }
    }

    fun build(topic: String, messages: List<ChatMessage>): String = history(topic, messages) + AI_START

    private fun firstKept(messages: List<ChatMessage>): Int {
        var from = 0
        while (messages.size - from > BLOCK && messages.drop(from).sumOf { it.text.length + 40 } > MAX_CHARS) from += BLOCK
        return from
    }

    /** Un mensaje no puede contener las marcas que separan los turnos. */
    internal fun clean(text: String) = text.replace("<|", "< |").trim()

    /** Un turno breve: termina en la primera pregunta, al cambiar de párrafo o tras cuatro oraciones. */
    fun isComplete(soFar: String): Boolean {
        val text = soFar.trimStart()
        return text.isNotEmpty() && ('\n' in text || text.trimEnd().endsWith("?") || text.trimEnd().endsWith("?\"") || sentenceEnd.findAll(text).count() >= 4)
    }

    private val sentenceEnd = Regex("[.!?][\"”)]*\\s")

    /** Hasta dónde hay oraciones terminadas en una respuesta que aún se está escribiendo. */
    fun finishedLength(soFar: String): Int = sentenceEnd.findAll(soFar).lastOrNull()?.range?.last?.plus(1) ?: 0

    /** Quita adornos y, si se cortó por largo, la frase a medias. */
    fun tidy(answer: String): String {
        val text = answer.trim().substringBefore('\n').replace("**", "").replace(Regex("\\s+"), " ").trim()
        if (text.isEmpty() || text.last() in ".?!\"”') ") return text
        val end = text.indexOfLast { it in ".?!" }
        return if (end > 0) text.substring(0, end + 1) else text
    }
}

/** Oraciones de un texto, para traducirlas una por una. */
fun sentencesOf(text: String): List<String> = text.split(Regex("(?<=[.!?])(?<!\\b(Mr|Ms|Dr|Mrs)\\.)\\s+|\\n+")).map { it.trim() }.filter { it.isNotEmpty() }

/** Frase de [text] donde está [selection]; la propia selección si no se encuentra. */
fun sentenceAround(text: String, selection: String): String {
    val at = text.indexOf(selection)
    if (at < 0 || selection.isBlank()) return selection.trim()
    val end = at + selection.length
    fun isEnd(i: Int) = text[i] == '\n' || (text[i] in ".?!" && (i + 1 >= text.length || text[i + 1].isWhitespace()))
    val from = (at - 1 downTo 0).firstOrNull { isEnd(it) }?.plus(1) ?: 0
    val to = ((end - 1).coerceAtLeast(at) until text.length).firstOrNull { isEnd(it) }?.plus(1) ?: text.length
    return text.substring(from, to).trim()
}
