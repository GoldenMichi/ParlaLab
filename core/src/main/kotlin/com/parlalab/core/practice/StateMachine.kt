package com.parlalab.core.practice

enum class RoleplayState {
    LOAD_DIALOGUE, IDENTIFY_CHARACTERS, SELECT_CHARACTER, PLAY_OTHER_CHARACTER, WAIT_FOR_USER, RECORD_AUDIO,
    TRANSCRIBE, EVALUATE_PRONUNCIATION, VALIDATE_TEXT, ACCEPT_OR_RETRY, NEXT_LINE, FINISH
}

enum class QaState {
    LOAD_TEXT, PARSE_QUESTIONS, VALIDATE_CONTENT, CONFIGURE_DISPLAY, PLAY_QUESTION, WAIT_FOR_USER, RECORD_AUDIO,
    TRANSCRIBE, EVALUATE_SEMANTICALLY, EVALUATE_PRONUNCIATION, ACCEPT_OR_RETRY, NEXT_QUESTION, FINISH
}

enum class QuickState {
    LOAD_WORDS, WRITE_SENTENCE, PRESENT_SENTENCE, WAIT_FOR_USER, RECORD_AUDIO, TRANSCRIBE, CONFIRM_ANSWER, EVALUATE, ACCEPT_OR_RETRY, NEXT_WORD, FINISH
}

class IllegalTransition(from: Any, to: Any) : IllegalStateException("Transición no permitida: $from → $to")

/**
 * Máquina de estados estricta: una transición que no esté en la tabla, o que la
 * condición [guard] rechace, lanza una excepción en lugar de avanzar.
 */
class StateMachine<S : Any>(
    initial: S,
    private val edges: Map<S, Set<S>>,
    private val guard: (from: S, to: S) -> Boolean = { _, _ -> true }
) {
    var state: S = initial
        private set
    private val trail = mutableListOf(initial)
    val history: List<S> get() = trail

    fun can(to: S): Boolean = to in edges[state].orEmpty() && guard(state, to)

    fun go(to: S) {
        if (!can(to)) throw IllegalTransition(state, to)
        state = to
        trail += to
        if (trail.size > 500) trail.removeAt(0)
    }
}

/*
 * Los retornos a WAIT_FOR_USER / PLAY_* cubren pausa, repetición y fallos: siempre
 * vuelven al inicio del mismo turno. A NEXT_* solo se llega desde ACCEPT_OR_RETRY
 * (o, en Roleplay, al terminar de hablar otro personaje).
 */
internal val roleplayEdges: Map<RoleplayState, Set<RoleplayState>> = run {
    mapOf(
        RoleplayState.LOAD_DIALOGUE to setOf(RoleplayState.IDENTIFY_CHARACTERS),
        RoleplayState.IDENTIFY_CHARACTERS to setOf(RoleplayState.SELECT_CHARACTER),
        RoleplayState.SELECT_CHARACTER to setOf(RoleplayState.PLAY_OTHER_CHARACTER, RoleplayState.WAIT_FOR_USER),
        RoleplayState.PLAY_OTHER_CHARACTER to setOf(RoleplayState.PLAY_OTHER_CHARACTER, RoleplayState.NEXT_LINE),
        RoleplayState.WAIT_FOR_USER to setOf(RoleplayState.WAIT_FOR_USER, RoleplayState.RECORD_AUDIO),
        RoleplayState.RECORD_AUDIO to setOf(RoleplayState.WAIT_FOR_USER, RoleplayState.TRANSCRIBE),
        RoleplayState.TRANSCRIBE to setOf(RoleplayState.WAIT_FOR_USER, RoleplayState.TRANSCRIBE, RoleplayState.EVALUATE_PRONUNCIATION),
        RoleplayState.EVALUATE_PRONUNCIATION to setOf(RoleplayState.WAIT_FOR_USER, RoleplayState.TRANSCRIBE, RoleplayState.VALIDATE_TEXT),
        RoleplayState.VALIDATE_TEXT to setOf(RoleplayState.WAIT_FOR_USER, RoleplayState.ACCEPT_OR_RETRY),
        RoleplayState.ACCEPT_OR_RETRY to setOf(RoleplayState.WAIT_FOR_USER, RoleplayState.NEXT_LINE),
        RoleplayState.NEXT_LINE to setOf(RoleplayState.PLAY_OTHER_CHARACTER, RoleplayState.WAIT_FOR_USER, RoleplayState.FINISH),
        RoleplayState.FINISH to emptySet()
    )
}

internal val qaEdges: Map<QaState, Set<QaState>> = run {
    val restart = setOf(QaState.PLAY_QUESTION, QaState.WAIT_FOR_USER)
    mapOf(
        QaState.LOAD_TEXT to setOf(QaState.PARSE_QUESTIONS),
        QaState.PARSE_QUESTIONS to setOf(QaState.VALIDATE_CONTENT),
        QaState.VALIDATE_CONTENT to setOf(QaState.CONFIGURE_DISPLAY),
        QaState.CONFIGURE_DISPLAY to setOf(QaState.PLAY_QUESTION),
        QaState.PLAY_QUESTION to restart,
        QaState.WAIT_FOR_USER to restart + QaState.RECORD_AUDIO,
        QaState.RECORD_AUDIO to restart + QaState.TRANSCRIBE,
        QaState.TRANSCRIBE to restart + QaState.TRANSCRIBE + QaState.EVALUATE_SEMANTICALLY,
        QaState.EVALUATE_SEMANTICALLY to restart + QaState.TRANSCRIBE + QaState.EVALUATE_PRONUNCIATION,
        QaState.EVALUATE_PRONUNCIATION to restart + QaState.TRANSCRIBE + QaState.ACCEPT_OR_RETRY,
        QaState.ACCEPT_OR_RETRY to restart + QaState.NEXT_QUESTION,
        QaState.NEXT_QUESTION to setOf(QaState.PLAY_QUESTION, QaState.FINISH),
        QaState.FINISH to emptySet()
    )
}

internal val quickEdges: Map<QuickState, Set<QuickState>> = run {
    val restart = setOf(QuickState.WRITE_SENTENCE, QuickState.PRESENT_SENTENCE, QuickState.WAIT_FOR_USER)
    // Una grabación pendiente se puede volver a leer desde cualquiera de estos estados
    val again = restart + QuickState.TRANSCRIBE
    mapOf(
        QuickState.LOAD_WORDS to setOf(QuickState.WRITE_SENTENCE),
        QuickState.WRITE_SENTENCE to restart,
        QuickState.PRESENT_SENTENCE to restart,
        QuickState.WAIT_FOR_USER to restart + QuickState.RECORD_AUDIO + QuickState.CONFIRM_ANSWER,
        QuickState.RECORD_AUDIO to restart + QuickState.TRANSCRIBE,
        QuickState.TRANSCRIBE to again + QuickState.EVALUATE,
        // Solo si la respuesta se escribió
        QuickState.CONFIRM_ANSWER to restart + QuickState.EVALUATE,
        QuickState.EVALUATE to again + QuickState.ACCEPT_OR_RETRY,
        QuickState.ACCEPT_OR_RETRY to restart + QuickState.NEXT_WORD,
        QuickState.NEXT_WORD to setOf(QuickState.WRITE_SENTENCE, QuickState.PRESENT_SENTENCE, QuickState.WAIT_FOR_USER, QuickState.FINISH),
        QuickState.FINISH to emptySet()
    )
}
