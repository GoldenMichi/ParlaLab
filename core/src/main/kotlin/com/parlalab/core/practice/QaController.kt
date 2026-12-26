package com.parlalab.core.practice

import com.parlalab.core.evaluation.AcceptancePolicy
import com.parlalab.core.model.*
import com.parlalab.core.parser.QaParser
import com.parlalab.core.progress.ProgressManager
import com.parlalab.core.speech.*
import kotlinx.coroutines.CoroutineScope

data class QaConfig(
    val set: QaSet,
    val questionVoice: Voice,
    val answerVoice: Voice,
    val questionDisplay: QuestionDisplay = QuestionDisplay.FULL_TEXT,
    val answerDisplay: AnswerDisplay = AnswerDisplay.FULL_AFTER
)

class QaController(
    val config: QaConfig,
    scope: CoroutineScope,
    kit: SpeechKit,
    progress: ProgressManager,
    settings: PracticeSettings,
    clock: () -> Long = System::currentTimeMillis
) : PracticeController<QaState>(scope, kit, progress, settings, clock) {

    override val machine = StateMachine(QaState.LOAD_TEXT, qaEdges) { from, to ->
        !(from == QaState.ACCEPT_OR_RETRY && to == QaState.NEXT_QUESTION) || accepted
    }
    val history: List<QaState> get() = machine.history

    override val mode = PracticeMode.QUESTION_ANSWER
    override val title = config.set.topic
    override val total = config.set.items.size

    private val added = mutableMapOf<Int, List<String>>()

    /**
     * El usuario sabe que su respuesta es correcta y el comparador no la reconoció:
     * queda como respuesta válida de esta pregunta. No avanza; hay que decirla de nuevo.
     */
    fun acceptAsAlternative(): String? {
        val said = view.value.feedback?.takeIf { view.value.phase == Phase.REJECTED && RejectReason.PRONUNCIATION_LOW !in it.decision.reasons }?.recognized ?: return null
        added[index] = added[index].orEmpty() + said
        return said
    }

    private val item: QaItem get() = config.set.items[index]

    override fun prepare() {
        machine.go(QaState.PARSE_QUESTIONS)
        machine.go(QaState.VALIDATE_CONTENT)
        require(QaParser.validate(config.set).none { it.blocking }) { "Hay preguntas sin respuesta." }
        machine.go(QaState.CONFIGURE_DISPLAY)
    }

    override suspend fun loop() {
        while (userTurn(replayPrompt = true)) Unit
    }

    override suspend fun userTurn(replayPrompt: Boolean): Boolean {
        if (replayPrompt) {
            enter(QaState.PLAY_QUESTION, Phase.PLAYING)
            speak(item.question, config.questionVoice, SpokenPart.PROMPT)
        }
        enter(QaState.WAIT_FOR_USER, Phase.WAITING)
        enter(QaState.RECORD_AUDIO, Phase.RECORDING)
        return finishTurn(record())
    }

    override suspend fun evaluate(recording: Recording): Feedback {
        enter(QaState.TRANSCRIBE, Phase.PROCESSING)
        val transcript = transcribe(recording)
        enter(QaState.EVALUATE_SEMANTICALLY, Phase.PROCESSING)
        val answers = item.answers.filter { it.isNotBlank() } + added[index].orEmpty()
        // Entre las lecturas más probables del audio, vale la que mejor responde.
        val options = transcript.alternatives.distinct().take(3).map { it to kit.semantic.evaluate(item.question, answers, it) }.toMutableList()
        if (options.none { (_, r) -> r.failedChecks.isEmpty() && r.score >= settings.thresholds.semantic }) {
            kit.hearing?.correct(recording, transcript.best, answers, settings.accent)?.let { options += it to kit.semantic.evaluate(item.question, answers, it) }
        }
        val (recognized, semantic) = options.maxWith(compareBy({ (_, r) -> r.failedChecks.isEmpty() }, { (_, r) -> r.score }))
        enter(QaState.EVALUATE_PRONUNCIATION, Phase.PROCESSING)
        // Se evalúa cómo dijo SUS palabras, no las de la respuesta de referencia.
        val pronunciation = kit.pronunciation.evaluate(recording, recognized, settings.accent)
        enter(QaState.ACCEPT_OR_RETRY, Phase.PROCESSING)
        return Feedback(
            attempt = nextAttempt, reference = item.reference, recognized = recognized,
            decision = AcceptancePolicy.questionAnswer(semantic, pronunciation, settings.thresholds),
            pronunciation = pronunciation, semantic = semantic, audioPath = recording.path
        )
    }

    /** Modalidad «palabra por palabra» de la respuesta: se revela al ritmo del audio. */
    override suspend fun afterFeedback() {
        if (config.answerDisplay == AnswerDisplay.WORD_BY_WORD) speak(item.reference, config.answerVoice, SpokenPart.ANSWER)
    }

    override suspend fun replayPrompt() = speak(item.question, config.questionVoice, SpokenPart.PROMPT)

    override fun enterNext() = machine.go(QaState.NEXT_QUESTION)
    override fun enterFinish() = enter(QaState.FINISH, Phase.FINISHED)
    override fun prompt(index: Int) = config.set.items[index].question
    override fun reference(index: Int) = config.set.items[index].reference
    override fun referenceVoice(index: Int) = config.answerVoice
}
