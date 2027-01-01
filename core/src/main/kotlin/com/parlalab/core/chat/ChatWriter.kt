package com.parlalab.core.chat

/** Escribe el siguiente mensaje de la IA, con la pregunta en el tiempo gramatical elegido si lo hay. */
internal object ChatWriter {
    private const val ATTEMPTS = 3
    private val firstSentence = Regex("^.*?[.!?][\"”)]*(?=\\s|$)")

    /** «…, or are you…»: una segunda pregunta pegada, que suele ir en otro tiempo. */
    private val secondQuestion = Regex(",? or (am|are|is|was|were|do|does|did|have|has|had|will|would|can|could|should)\\b.*")

    /** [onText] recibe lo que ya se puede mostrar. */
    suspend fun write(model: ChatModel, topic: String, tense: Tense?, messages: List<ChatMessage>, onText: (String) -> Unit): String {
        val prompt = ChatPrompt.build(topic, messages)
        if (tense == null) return ChatPrompt.tidy(model.complete(prompt, ChatPrompt.MAX_TOKENS) { soFar -> onText(soFar.trimStart()); !ChatPrompt.isComplete(soFar) })

        // Primero una oración que responde al usuario; después la app empieza la pregunta y la IA la termina.
        val reaction = reaction(model.complete(prompt, 60) { soFar -> soFar.trimStart().let { ChatPrompt.finishedLength(it) == 0 && '\n' !in it } })
        if (reaction.isNotEmpty()) onText(reaction)
        val asked = messages.filter { it.fromAi }.map { it.text }
        var question = tense.example
        // Al practicar todos los tiempos cada uno vuelve tras 12 preguntas: sumar la vuelta evita que empiece siempre igual.
        val turn = asked.size + asked.size / Tense.entries.size
        for (attempt in 0 until ATTEMPTS) {
            val opener = tense.openers[(turn + attempt) % tense.openers.size]
            val rest = model.complete(prompt + reaction + opener, 40) { '?' !in it && '\n' !in it }.substringBefore('\n')
            if ('?' !in rest || !tense.accepts(opener, rest)) continue
            question = (opener + rest.substringBefore('?').replace(secondQuestion, "")).replace("**", "").replace("\"", "").replace(Regex("\\s+"), " ").trim() + "?"
            if (asked.none { it.endsWith(question) }) break
        }
        return reaction + question
    }

    /** La primera oración, con un espacio detrás. Vacía si es una pregunta: esa la hace la app. */
    private fun reaction(raw: String): String {
        val text = raw.trim().substringBefore('\n').replace("**", "").replace(Regex("\\s+"), " ")
        val first = firstSentence.find(text)?.value ?: return ""
        if (first.trimEnd('"', '”', ')').endsWith("?")) return ""
        return (if (first.count { it == '"' } % 2 == 1) first.replace("\"", "") else first) + " "
    }
}
