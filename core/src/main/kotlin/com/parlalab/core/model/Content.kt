package com.parlalab.core.model

/** Una intervención del diálogo. [character] ya viene normalizado por el parser. */
data class DialogueLine(val character: String, val text: String)

data class Dialogue(val title: String, val lines: List<DialogueLine>) {
    val characters: List<String> get() = lines.map { it.character }.distinct()
}

/**
 * Una pregunta y sus respuestas de referencia. La primera es la principal;
 * las demás son alternativas igualmente válidas que escribió el usuario.
 */
data class QaItem(val question: String, val answers: List<String>) {
    val reference: String get() = answers.firstOrNull().orEmpty()
    val isComplete: Boolean get() = question.isNotBlank() && answers.any { it.isNotBlank() }
}

data class QaSet(val topic: String, val items: List<QaItem>)

enum class PracticeMode { ROLEPLAY, QUESTION_ANSWER }

enum class Accent(val locale: String, val label: String) {
    US("en-US", "Estadounidense"),
    GB("en-GB", "Británico");

    companion object {
        fun fromLocale(locale: String?): Accent = entries.firstOrNull { it.locale == locale } ?: US
    }
}

enum class Speed(val factor: Float, val label: String) {
    SLOW(0.75f, "Lenta 0.75x"),
    NORMAL(1.0f, "Normal 1.0x"),
    FAST(1.25f, "Rápida 1.25x")
}

/** Cómo se muestra la pregunta (3.3, modalidades A, B y C). */
enum class QuestionDisplay { FULL_TEXT, WORD_BY_WORD, HIDDEN }

/** Cómo se muestra la respuesta de referencia; es independiente de [QuestionDisplay]. */
enum class AnswerDisplay { FULL_AFTER, WORD_BY_WORD, HIDDEN_UNTIL_END }

/** Ayuda visual del Roleplay: de leer todo a practicar de oído. */
enum class RoleplayTextAid { FULL, HIDE_MINE, HIDE_ALL }

/** Umbrales de aceptación, de 0 a 100. */
data class Thresholds(
    val pronunciation: Int = 70,
    val textMatch: Int = 80,
    val semantic: Int = 75,
    /** Si es true, en Question & Answer también se exige la pronunciación mínima. */
    val pronunciationRequiredInQa: Boolean = true
)
