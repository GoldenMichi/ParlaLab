package com.parlalab.core.practice

import com.parlalab.core.model.*
import com.parlalab.core.progress.ProgressManager
import com.parlalab.core.speech.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Lo que la pantalla necesita saber; el detalle interno está en la máquina de estados. */
enum class Phase {
    READY, PLAYING, WAITING, RECORDING, PROCESSING, ACCEPTED, REJECTED, FINISHED,
    /** Solo en el diálogo rápido: la IA escribe la oración, el usuario escribe, y confirma lo que escribió. */
    PREPARING, WRITING, CONFIRMING
}

enum class SpokenPart { PROMPT, ANSWER }

data class ItemSummary(
    val prompt: String, val reference: String, val recognized: String, val attempts: Int,
    val contentScore: Int, val pronunciation: Int?, val difficultWords: List<String>
)

data class PracticeView(
    val phase: Phase = Phase.READY,
    val state: String = "",
    val index: Int = 0,
    val total: Int = 0,
    val attempts: Int = 0,
    val paused: Boolean = false,
    val problem: Problem? = null,
    val problemDetail: String? = null,
    /** Fragmento del texto que suena ahora mismo. */
    val spoken: IntRange? = null,
    val spokenPart: SpokenPart = SpokenPart.PROMPT,
    /** Hasta qué carácter se ha oído ya, para revelar el texto palabra por palabra. */
    val promptHeard: Int = 0,
    val answerHeard: Int = 0,
    val micLevel: Float = 0f,
    /** true desde que el micrófono captura de verdad: antes no conviene decir «habla». */
    val micOpen: Boolean = false,
    /** Respuesta escrita, pendiente de confirmar. */
    val heard: String = "",
    /** Suena un texto suelto, aparte del turno. */
    val reading: Boolean = false,
    val feedback: Feedback? = null,
    val summary: List<ItemSummary> = emptyList()
)

data class PracticeSettings(
    val accent: Accent = Accent.US,
    val speed: Speed = Speed.NORMAL,
    val thresholds: Thresholds = Thresholds(),
    /** Pasar solo al siguiente turno tras aceptar; si es false, espera a «Siguiente». */
    val autoAdvance: Boolean = true,
    val advanceDelayMs: Long = 1_600
)

/**
 * Practice Controller: base común de los dos módulos. Cada turno se ejecuta en una
 * corrutina que se puede cancelar en cualquier punto; al retomar, se vuelve al
 * principio del mismo turno. El índice solo avanza en [advance].
 */
abstract class PracticeController<S : Enum<S>>(
    protected val scope: CoroutineScope,
    protected val kit: SpeechKit,
    protected val progress: ProgressManager,
    settings: PracticeSettings,
    private val clock: () -> Long
) {
    protected abstract val machine: StateMachine<S>
    protected abstract val mode: PracticeMode
    protected abstract val title: String
    protected abstract val total: Int

    var settings: PracticeSettings = settings
        private set

    protected val _view = MutableStateFlow(PracticeView())
    val view: StateFlow<PracticeView> = _view.asStateFlow()

    private var job: Job? = null
    /** Lectura que suena sin tocar el turno, en pausa o mientras el usuario escribe. */
    private var aloud: Job? = null
    private var sessionId: Long? = null
    private var closed = false
    private var activeMs = 0L
    private var activeSince: Long? = null
    private var pending: Recording? = null
    /** Turno al que pertenece el resultado en pantalla; puede ser anterior al actual. */
    private var feedbackIndex = 0
    protected var accepted = false
        private set

    protected val index: Int get() = _view.value.index

    /** Si el resultado sigue en pantalla mientras hablan los demás, hasta la próxima grabación. */
    protected open val keepsFeedback: Boolean get() = false

    // ---- Pasos propios de cada módulo ----

    /** Estados iniciales, con sus validaciones. */
    protected abstract fun prepare()
    /** Ejecuta turnos desde el elemento actual hasta que haga falta el usuario o se termine. */
    protected abstract suspend fun loop()
    /** Vuelve a pedir la intervención del usuario en el elemento actual. Devuelve true si ya se avanzó. */
    protected abstract suspend fun userTurn(replayPrompt: Boolean): Boolean
    protected abstract suspend fun evaluate(recording: Recording): Feedback
    protected abstract fun enterNext()
    protected abstract fun enterFinish()
    protected abstract fun prompt(index: Int): String
    protected abstract fun reference(index: Int): String
    protected abstract fun referenceVoice(index: Int): Voice
    protected abstract suspend fun replayPrompt()

    // ---- Órdenes de la pantalla ----

    fun start() {
        if (_view.value.phase != Phase.READY) return
        _view.update { it.copy(total = total) }
        activeSince = clock()
        run {
            prepare()
            sessionId = progress.startSession(mode, title, settings.accent.locale, total)
            loop()
        }
    }

    fun pause() {
        aloud?.cancel()
        val v = _view.value
        if (v.paused || v.phase == Phase.FINISHED || v.phase == Phase.READY) return
        job?.cancel()
        stopClock()
        _view.update { it.copy(paused = true, spoken = null, micLevel = 0f) }
    }

    fun resume() {
        if (!_view.value.paused) return
        activeSince = clock()
        _view.update { it.copy(paused = false) }
        val v = _view.value
        when {
            v.problem != null || v.phase == Phase.REJECTED -> Unit
            v.phase == Phase.ACCEPTED -> if (settings.autoAdvance) next()
            pending != null -> run { continueWith(finishTurn(pending!!)) }
            else -> run { loop() }
        }
    }

    /** Nuevo intento. Si falló la evaluación, se reevalúa la grabación que ya existe. */
    fun retry() {
        val v = _view.value
        if (v.paused || (v.phase != Phase.REJECTED && v.problem == null)) return
        val saved = pending
        _view.update { it.copy(problem = null, problemDetail = null) }
        // Falló un audio de apoyo después de aceptar: la respuesta ya cuenta.
        if (v.phase == Phase.ACCEPTED) { if (settings.autoAdvance) next(); return }
        run {
            when {
                saved != null -> continueWith(finishTurn(saved))
                v.phase == Phase.REJECTED || v.phase == Phase.WAITING -> continueWith(userTurn(replayPrompt = v.phase == Phase.REJECTED))
                else -> loop()
            }
        }
    }

    /** Descarta la grabación guardada y vuelve a grabar. */
    fun recordAgain() {
        pending = null
        val v = _view.value
        if (v.paused || v.phase == Phase.ACCEPTED || v.phase == Phase.FINISHED) return
        _view.update { it.copy(problem = null, problemDetail = null) }
        run { continueWith(userTurn(replayPrompt = false)) }
    }

    fun next() {
        if (_view.value.paused || _view.value.phase != Phase.ACCEPTED) return
        run { if (advance()) loop() }
    }

    /** Detiene el avance automático mientras el usuario mira el detalle de una palabra. */
    fun hold() { if (_view.value.phase == Phase.ACCEPTED) job?.cancel() }

    fun finishSpeaking() = kit.recorder.finish()

    open fun repeatPrompt() {
        val v = _view.value
        if (v.paused || v.phase in listOf(Phase.FINISHED, Phase.READY, Phase.PROCESSING, Phase.PREPARING)) return
        _view.update { it.copy(problem = null, problemDetail = null) }
        when (v.phase) {
            Phase.ACCEPTED, Phase.REJECTED -> run { replayPrompt() }
            Phase.PLAYING -> run { loop() }
            else -> { pending = null; run { continueWith(userTurn(replayPrompt = true)) } }
        }
    }

    fun listenReference() = aside { speak(reference(index), referenceVoice(index), SpokenPart.ANSWER) }

    /** Lee un texto cualquiera, como una selección. */
    fun listenText(text: String) {
        val v = _view.value
        val say: suspend () -> Unit = { kit.tts.speak(text, referenceVoice(index), settings.speed) }
        if (v.paused || v.phase == Phase.WRITING || v.phase == Phase.CONFIRMING) readAloud(say) else aside(say)
    }

    fun listenWord(word: String) = aside { kit.tts.speak(word, referenceVoice(index), Speed.SLOW) }

    fun listenMine(word: WordResult? = null) {
        val path = _view.value.feedback?.audioPath ?: return
        aside { playMine(path, word) }
    }

    /** Primero la referencia y después la voz del usuario. */
    fun compare(word: WordResult? = null) {
        val feedback = _view.value.feedback ?: return
        val voice = referenceVoice(feedbackIndex)
        aside {
            when {
                word != null -> kit.tts.speak(word.word, voice, settings.speed)
                feedbackIndex == index -> speak(feedback.reference, voice, SpokenPart.ANSWER)
                else -> kit.tts.speak(feedback.reference, voice, settings.speed)
            }
            delay(250)
            feedback.audioPath?.let { playMine(it, word) }
        }
    }

    fun changeSpeed(speed: Speed) { settings = settings.copy(speed = speed) }

    /** Guarda el cierre de la sesión aunque se salga a la mitad. Se llama una sola vez. */
    suspend fun close() {
        aloud?.cancel()
        job?.cancel()
        job?.join()
        saveEnd()
    }

    private suspend fun saveEnd() {
        if (closed) return
        closed = true
        stopClock()
        val id = sessionId ?: return
        withContext(NonCancellable) { progress.finishSession(id, activeMs, _view.value.phase == Phase.FINISHED) }
    }

    // ---- Herramientas para los módulos ----

    protected fun enter(state: S, phase: Phase) {
        machine.go(state)
        _view.update { it.copy(state = state.name, phase = phase, spoken = null) }
    }

    protected suspend fun speak(text: String, voice: Voice, part: SpokenPart) {
        _view.update { if (part == SpokenPart.PROMPT) it.copy(spokenPart = part, promptHeard = 0) else it.copy(spokenPart = part, answerHeard = 0) }
        try {
            kit.tts.speak(text, voice, settings.speed) { range ->
                _view.update {
                    if (part == SpokenPart.PROMPT) it.copy(spoken = range, promptHeard = range.last + 1)
                    else it.copy(spoken = range, answerHeard = range.last + 1)
                }
            }
        } finally {
            _view.update { it.copy(spoken = null) }
        }
        _view.update { if (part == SpokenPart.PROMPT) it.copy(promptHeard = text.length) else it.copy(answerHeard = text.length) }
    }

    protected suspend fun record(): Recording {
        _view.update { it.copy(feedback = null, micLevel = 0f, micOpen = false) }
        try {
            return kit.recorder.record { level -> _view.update { it.copy(micLevel = level, micOpen = true) } }.also { pending = it }
        } finally {
            _view.update { it.copy(micLevel = 0f, micOpen = false) }
        }
    }

    /** Transcripción independiente de la respuesta esperada. */
    protected suspend fun transcribe(recording: Recording): Transcript {
        val heard = kit.stt.transcribe(recording).alternatives.map { it.trim() }.filter { text -> text.any { it.isLetterOrDigit() } }
        if (heard.isEmpty()) throw PracticeException(if (recording.noisy) Problem.NOISE else Problem.NOT_UNDERSTOOD)
        return Transcript(heard)
    }

    protected val nextAttempt: Int get() = _view.value.attempts + 1

    /** Lo que sigue a una grabación. También al retomar o reintentar con la que ya existe. */
    protected open suspend fun finishTurn(recording: Recording): Boolean = finishTurn { evaluate(recording) }

    /** Evalúa y publica el resultado. Devuelve true si el turno se aceptó y ya se avanzó con elementos por delante. */
    protected suspend fun finishTurn(evaluate: suspend () -> Feedback): Boolean {
        accepted = false
        _view.update { it.copy(phase = Phase.PROCESSING) }
        val feedback = evaluate()
        pending = null
        feedbackIndex = index
        accepted = feedback.decision.accepted
        val summary = _view.value.summary.toMutableList()
        if (accepted) summary += ItemSummary(
            prompt(index), feedback.reference, feedback.recognized, feedback.attempt,
            feedback.contentScore, feedback.pronunciation?.overall,
            feedback.pronunciation?.difficultWords.orEmpty().map { it.word }.distinct()
        )
        _view.update {
            it.copy(
                phase = if (accepted) Phase.ACCEPTED else Phase.REJECTED,
                attempts = feedback.attempt, feedback = feedback, summary = summary, answerHeard = 0
            )
        }
        sessionId?.let { withContext(NonCancellable) { progress.saveAttempt(it, index, prompt(index), feedback) } }
        afterFeedback()
        if (!accepted || !settings.autoAdvance) return false
        delay(settings.advanceDelayMs)
        return advance()
    }

    protected open suspend fun afterFeedback() = Unit

    /** Único lugar donde cambia el índice. Devuelve false si era el último elemento. */
    protected suspend fun advance(): Boolean {
        enterNext()
        accepted = false
        if (index + 1 < total) {
            _view.update { it.copy(index = it.index + 1, attempts = 0, promptHeard = 0, answerHeard = 0, spoken = null, feedback = it.feedback.takeIf { keepsFeedback }) }
            return true
        }
        enterFinish()
        _view.update { it.copy(phase = Phase.FINISHED, spoken = null) }
        saveEnd()
        return false
    }

    // ---- Interno ----

    protected suspend fun continueWith(advanced: Boolean) { if (advanced) loop() }

    private suspend fun playMine(path: String, word: WordResult?) {
        if (word == null || word.durationMs == 0L) kit.clips.play(path)
        else kit.clips.play(path, (word.startMs - 80).coerceAtLeast(0), word.durationMs + 160)
    }

    /** Audio de apoyo. Si interrumpe una grabación o a otro personaje, después reinicia ese mismo turno. */
    private fun aside(block: suspend () -> Unit) {
        val v = _view.value
        when {
            v.paused -> Unit
            v.phase == Phase.ACCEPTED || v.phase == Phase.REJECTED -> run(block)
            (v.phase == Phase.WAITING || v.phase == Phase.RECORDING) && v.problem == null -> {
                pending = null
                run { block(); continueWith(userTurn(replayPrompt = false)) }
            }
            v.problem != null -> run(block)
            v.phase == Phase.PLAYING -> run { block(); loop() }
        }
    }

    protected fun readAloud(block: suspend () -> Unit) {
        val previous = listOfNotNull(aloud, job.takeIf { _view.value.paused })
        aloud?.cancel()
        aloud = scope.launch {
            previous.joinAll()
            _view.update { it.copy(reading = true) }
            try {
                block()
            } catch (e: PracticeException) {
                _view.update { it.copy(problem = e.problem, problemDetail = e.detail) }
            } finally {
                _view.update { it.copy(reading = false) }
            }
        }
    }

    protected fun run(block: suspend () -> Unit) {
        val previous = listOfNotNull(job, aloud)
        previous.forEach { it.cancel() }
        job = scope.launch {
            previous.joinAll()
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: PracticeException) {
                fail(e.problem, e.detail)
            } catch (e: IllegalTransition) {
                throw e
            } catch (e: Exception) {
                fail(Problem.RECOGNITION_FAILED, e.message)
            }
        }
    }

    private fun fail(problem: Problem, detail: String?) {
        if (!problem.keepsRecording) pending = null
        _view.update {
            val settled = it.phase == Phase.ACCEPTED || it.phase == Phase.REJECTED || it.phase == Phase.PLAYING
            it.copy(phase = if (settled) it.phase else Phase.WAITING, heard = "", problem = problem, problemDetail = detail, spoken = null, micLevel = 0f)
        }
    }

    private fun stopClock() {
        activeSince?.let { activeMs += clock() - it }
        activeSince = null
    }
}
