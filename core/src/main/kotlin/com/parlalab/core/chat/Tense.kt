package com.parlalab.core.chat

/**
 * Los 12 tiempos gramaticales. Las IA pequeñas no los respetan si solo se les pide, así que la app
 * escribe el comienzo de cada pregunta ([openers]) y la IA la termina: el auxiliar ya fija el tiempo.
 */
enum class Tense(val label: String, val spanish: String, val form: String, val example: String, val openers: List<String>) {
    PRESENT_SIMPLE(
        "Present Simple", "Presente simple", "do / does + verbo", "What do you usually eat for breakfast?",
        listOf("What do you usually", "How often do you", "Where do you usually", "Do you usually", "Why do you", "When do you usually")
    ),
    PRESENT_CONTINUOUS(
        "Present Continuous", "Presente continuo", "am / is / are + verbo-ing", "What are you reading these days?",
        listOf("What are you currently", "Are you still", "Where are you currently", "Are you currently")
    ),
    PRESENT_PERFECT(
        "Present Perfect", "Presente perfecto", "have / has + participio", "Have you ever visited Cusco?",
        listOf("Have you ever", "What have you already", "How many times have you", "Have you already", "What else have you")
    ),
    PRESENT_PERFECT_CONTINUOUS(
        "Present Perfect Continuous", "Presente perfecto continuo", "have / has been + verbo-ing", "How long have you been learning English?",
        listOf("How long have you been", "What have you been", "Have you been", "Where have you been")
    ),
    PAST_SIMPLE(
        "Past Simple", "Pasado simple", "did + verbo", "What did you do last weekend?",
        listOf("What did you", "Where did you", "Did you", "When did you", "Why did you", "How did you")
    ),
    PAST_CONTINUOUS(
        "Past Continuous", "Pasado continuo", "was / were + verbo-ing", "What were you doing at eight last night?",
        listOf("What were you", "Were you", "Where were you", "Why were you")
    ),
    PAST_PERFECT(
        "Past Perfect", "Pasado perfecto", "had + participio", "Had you eaten before you arrived?",
        listOf("What had you already", "Had you ever", "How many times had you", "Had you already")
    ),
    PAST_PERFECT_CONTINUOUS(
        "Past Perfect Continuous", "Pasado perfecto continuo", "had been + verbo-ing", "How long had you been waiting before the bus came?",
        listOf("How long had you been", "What had you been", "Had you been", "Why had you been")
    ),
    FUTURE_SIMPLE(
        "Future Simple", "Futuro simple", "will + verbo", "What will you cook tomorrow?",
        listOf("What will you", "Where will you", "Will you", "When will you", "How will you")
    ),
    FUTURE_CONTINUOUS(
        "Future Continuous", "Futuro continuo", "will be + verbo-ing", "What will you be doing at noon tomorrow?",
        listOf("What will you be", "Where will you be", "Will you be", "How long will you be")
    ),
    FUTURE_PERFECT(
        "Future Perfect", "Futuro perfecto", "will have + participio", "What will you have finished by Friday?",
        listOf("By next year, what will you have already", "By next week, will you have already", "By the end of the month, how many times will you have", "By tomorrow night, what will you have already")
    ),
    FUTURE_PERFECT_CONTINUOUS(
        "Future Perfect Continuous", "Futuro perfecto continuo", "will have been + verbo-ing", "How long will you have been studying by next year?",
        listOf("By next year, how long will you have been", "By the end of this month, how long will you have been", "By tomorrow night, how long will you have been", "By next summer, how long will you have been")
    );

    /** Lo que la IA agregó a [opener] mantiene el tiempo gramatical. */
    fun accepts(opener: String, rest: String): Boolean {
        val words = rest.lowercase().split(Regex("[^a-z']+")).filter { it.isNotEmpty() }
        if (words.isEmpty() || !rest.startsWith(" ")) return false
        fun ing(word: String?) = word != null && word.length > 4 && word.endsWith("ing") && word !in notVerbs
        fun participle(word: String?) = word != null && (word in participles || (word.length > 3 && word.endsWith("ed")))
        return when {
            name.endsWith("CONTINUOUS") -> words.take(3).any(::ing) && words[0] != "going".takeIf { words.getOrNull(1) == "to" }
            // «Will you be going» o «have you been waiting» ya serían tiempos continuos
            words[0] == "be" || words[0] == "been" -> !ing(words.getOrNull(1))
            // «will you have dinner» no es futuro perfecto: después de «have» tiene que venir un participio
            name.endsWith("PERFECT") -> words.take(2).any(::participle)
            this == FUTURE_SIMPLE && words[0] == "have" -> words.drop(1).take(2).none(::participle)
            else -> true
        }
    }

    private companion object { val notVerbs = setOf("anything", "something", "nothing", "everything", "morning", "evening", "during")
        val participles = (
            "been had done gone come become seen heard met made read written said told spoken talked thought known understood learnt taught taken given got gotten brought bought sold paid spent " +
                "saved found lost left kept put set cut let hurt hit felt slept woken eaten drunk fed cooked begun won run driven ridden flown swum sung drawn built grown worn broken fallen chosen " +
                "forgotten sent shown held stood sat led caught fought thrown hidden stolen beaten bitten dreamt burnt"
            ).split(' ').toSet()
    }
}
