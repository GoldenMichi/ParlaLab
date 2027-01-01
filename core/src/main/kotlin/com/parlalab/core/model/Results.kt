package com.parlalab.core.model

enum class WordError { NONE, MISPRONUNCIATION, OMISSION, INSERTION }

enum class PhonemeProblem { NONE, WEAK, SUBSTITUTED, OMITTED }

data class PhonemeResult(
    val phoneme: String,
    val score: Int,
    /** Sonido al que más se parece la grabación, si no es el esperado. */
    val heard: String? = null,
    val problem: PhonemeProblem = PhonemeProblem.NONE
)

data class SyllableResult(val syllable: String, val score: Int, val stressed: Boolean = false)

enum class ProsodyIssue { UNEXPECTED_BREAK, WRONG_STRESS }

data class WordResult(
    val word: String,
    val score: Int,
    val error: WordError,
    val phonemes: List<PhonemeResult> = emptyList(),
    val syllables: List<SyllableResult> = emptyList(),
    val prosody: Set<ProsodyIssue> = emptySet(),
    /** Sílaba (desde 0) que sonó más fuerte cuando no es la que lleva el acento. */
    val heardStress: Int? = null,
    /** Posición dentro de la grabación del usuario, para reproducir solo esta palabra. */
    val startMs: Long = 0,
    val durationMs: Long = 0,
    /** La palabra no está en el diccionario (un nombre propio): su pronunciación esperada es aproximada. */
    val approximate: Boolean = false
) {
    val needsWork: Boolean get() = error == WordError.MISPRONUNCIATION || error == WordError.OMISSION
}

data class PronunciationResult(
    val overall: Int,
    val accuracy: Int,
    val fluency: Int,
    val completeness: Int,
    /** Entonación, ritmo y acentuación. null si la frase es demasiado corta para medirla. */
    val prosody: Int?,
    val words: List<WordResult>,
    /** true si la voz apenas sube y baja de tono. */
    val monotone: Boolean = false
) {
    val difficultWords: List<WordResult> get() = words.filter { it.needsWork }
}

enum class SemanticCheck { KEY_INFORMATION, NEGATION, QUANTITIES_DATES_TIMES, NAMES_ENTITIES, ANSWERS_QUESTION }

data class GrammarIssue(val original: String, val correction: String, val explanation: String)

data class SemanticResult(
    val score: Int,
    /** true = correcto o no aplica; false = cambia el significado. */
    val checks: Map<SemanticCheck, Boolean>,
    val explanation: String,
    val grammar: List<GrammarIssue> = emptyList(),
    val recommendations: List<String> = emptyList()
) {
    val failedChecks: List<SemanticCheck> get() = checks.filterValues { !it }.keys.toList()
}

enum class DiffKind { MATCH, SUBSTITUTED, OMITTED, INSERTED }

data class DiffWord(val kind: DiffKind, val expected: String?, val said: String?)

data class TextComparison(val score: Int, val words: List<DiffWord>)

enum class RejectReason { TEXT_DIFFERENT, MEANING_DIFFERENT, MEANING_TOO_FAR, PRONUNCIATION_LOW }

data class Decision(val accepted: Boolean, val reasons: List<RejectReason>)

data class Feedback(
    val attempt: Int,
    val reference: String,
    val recognized: String,
    val decision: Decision,
    /** null si la respuesta se escribió. */
    val pronunciation: PronunciationResult?,
    val text: TextComparison? = null,
    val semantic: SemanticResult? = null,
    val audioPath: String? = null
) {
    /** Coincidencia del texto (Roleplay) o del significado (preguntas). */
    val contentScore: Int get() = semantic?.score ?: text?.score ?: 0

    /** Nota general: contenido y pronunciación, donde lo más flojo pesa el doble. */
    val overall: Int get() = pronunciation?.overall.let { sound -> if (sound == null) contentScore else (2 * minOf(contentScore, sound) + maxOf(contentScore, sound)) / 3 }
}
