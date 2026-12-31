package com.parlalab.core.chat

/**
 * Los 12 tiempos gramaticales. Las IA pequeñas no los respetan si solo se les pide, así que la app
 * escribe el comienzo de cada pregunta ([openers]) y la IA la termina: el auxiliar ya fija el tiempo.
 */
enum class Tense(val label: String, val spanish: String, val form: String, val example: String, val openers: List<String>) {
    PRESENT_SIMPLE(
        "Present Simple", "Presente simple", "do / does + verbo", "What do you usually eat for breakfast?",
        listOf("What do you usually", "How often do you", "Where do you", "Do you", "Who do you usually", "Why do you")
    ),
    PRESENT_CONTINUOUS(
        "Present Continuous", "Presente continuo", "am / is / are + verbo-ing", "What are you reading these days?",
        listOf("What are you currently", "Are you still", "Who are you currently", "Why are you currently", "Are you currently")
    ),
    PRESENT_PERFECT(
        "Present Perfect", "Presente perfecto", "have / has + participio", "Have you ever visited Cusco?",
        listOf("Have you ever", "What have you already", "How many times have you", "Have you already", "Who have you recently")
    ),
    PRESENT_PERFECT_CONTINUOUS(
        "Present Perfect Continuous", "Presente perfecto continuo", "have / has been + verbo-ing", "How long have you been learning English?",
        listOf("How long have you been", "What have you been", "Have you been", "Why have you been", "Who have you been")
    ),
    PAST_SIMPLE(
        "Past Simple", "Pasado simple", "did + verbo", "What did you do last weekend?",
        listOf("What did you", "Where did you", "Did you", "When did you", "Who did you", "Why did you")
    ),
    PAST_CONTINUOUS(
        "Past Continuous", "Pasado continuo", "was / were + verbo-ing", "What were you doing at eight last night?",
        listOf("What were you", "Were you", "Who were you", "Where were you", "Why were you")
    ),
    PAST_PERFECT(
        "Past Perfect", "Pasado perfecto", "had + participio", "Had you eaten before you arrived?",
        listOf("What had you already", "Had you ever", "Where had you", "How many times had you", "Had you already")
    ),
    PAST_PERFECT_CONTINUOUS(
        "Past Perfect Continuous", "Pasado perfecto continuo", "had been + verbo-ing", "How long had you been waiting before the bus came?",
        listOf("How long had you been", "What had you been", "Had you been", "Why had you been", "Who had you been")
    ),
    FUTURE_SIMPLE(
        "Future Simple", "Futuro simple", "will + verbo", "What will you cook tomorrow?",
        listOf("What will you", "Where will you", "Will you", "When will you", "Who will you", "How will you")
    ),
    FUTURE_CONTINUOUS(
        "Future Continuous", "Futuro continuo", "will be + verbo-ing", "What will you be doing at noon tomorrow?",
        listOf("What will you be", "Where will you be", "Will you be", "Who will you be", "How long will you be")
    ),
    FUTURE_PERFECT(
        "Future Perfect", "Futuro perfecto", "will have + participio", "What will you have finished by Friday?",
        listOf("By next year, what will you have", "By next week, will you have", "By the end of the month, how many times will you have", "By tomorrow, what will you have", "By the end of the year, where will you have")
    ),
    FUTURE_PERFECT_CONTINUOUS(
        "Future Perfect Continuous", "Futuro perfecto continuo", "will have been + verbo-ing", "How long will you have been studying by next year?",
        listOf("By next year, how long will you have been", "By the end of this month, how long will you have been", "By tomorrow night, how long will you have been", "By next summer, how long will you have been")
    );

    private val continuous: Boolean get() = name.endsWith("CONTINUOUS")

    /** Comprueba cómo terminó la IA la pregunta que empezaba por [opener]. */
    fun accepts(question: String, opener: String): Boolean {
        val rest = question.removePrefix(opener).trim().lowercase()
        val words = rest.split(Regex("[^a-z']+")).filter { it.isNotEmpty() }
        if (words.isEmpty() || !question.endsWith("?")) return false
        val ing = words.take(3).any { it.length > 4 && it.endsWith("ing") && it !in notVerbs }
        return when {
            continuous -> ing && !rest.startsWith("going to ")
            // «will you be going» o «have you been waiting» ya son tiempos continuos
            else -> !(words[0] in setOf("be", "been") && words.getOrNull(1)?.endsWith("ing") == true) && !(this == FUTURE_SIMPLE && words[0] == "have" && words.getOrNull(1)?.endsWith("ed") == true)
        }
    }

    private companion object { val notVerbs = setOf("anything", "something", "nothing", "everything", "morning", "evening", "during") }
}
