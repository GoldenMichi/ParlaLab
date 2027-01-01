package com.parlalab.core.practice

import com.parlalab.core.chat.SentenceWriter
import com.parlalab.core.evaluation.AcceptancePolicy
import com.parlalab.core.model.*
import com.parlalab.core.progress.ProgressManager
import com.parlalab.core.speech.*
import com.parlalab.core.text.WordAligner
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class QuickConfig(
    val title: String,
    val words: List<String>,
    val voice: Voice,
    /** La IA dice la oración y su texto queda oculto; si no, solo la muestra. */
    val spokenByAi: Boolean,
    /** El usuario responde hablando; si no, escribiendo. */
    val spokenByUser: Boolean
)

/**
 * Diálogo rápido: la IA escribe una oración con cada palabra, el usuario la repite, confirma
 * lo que se entendió y se califica igual que en Roleplay.
 */
class QuickDialogueController(
    val config: QuickConfig,
    private val writer: SentenceWriter,
    scope: CoroutineScope,
    kit: SpeechKit,
    progress: ProgressManager,
    settings: PracticeSettings,
    clock: () -> Long = System::currentTimeMillis
) : PracticeController<QuickState>(scope, kit, progress, settings.copy(autoAdvance = false), clock) {

    override val machine = StateMachine(QuickState.LOAD_WORDS, quickEdges) { from, to ->
        !(from == QuickState.ACCEPT_OR_RETRY && to == QuickState.NEXT_WORD) || accepted
    }
    override val mode = PracticeMode.QUICK_DIALOGUE
    override val title = config.title
    override val total = config.words.size

    private val _sentences = MutableStateFlow<List<String>>(emptyList())
    /** Oraciones escritas hasta ahora, en el orden de las palabras. Puede haber una por delante de la actual. */
    val sentences: StateFlow<List<String>> = _sentences.asStateFlow()

    private val sentence: String get() = _sentences.value[index]
    private var writing: Deferred<Boolean>? = null
    private var transcript: Transcript? = null
    /** Lo que envía la pantalla: el texto escrito o la confirmación. */
    private var reply = CompletableDeferred<String>()
    private var askedToListen = false

    override fun prepare() = require(config.words.isNotEmpty()) { "La lista está vacía." }

    override suspend fun loop() { while (userTurn(replayPrompt = true)) Unit }

    override suspend fun userTurn(replayPrompt: Boolean): Boolean {
        val fresh = index > _sentences.value.lastIndex
        if (fresh) {
            _view.update { it.copy(feedback = null) }
            enter(QuickState.WRITE_SENTENCE, Phase.PREPARING)
            if (!write().await()) throw PracticeException(Problem.AI_FAILED)
        }
        val listen = askedToListen || (config.spokenByAi && (fresh || replayPrompt))
        askedToListen = false
        if (listen) {
            enter(QuickState.PRESENT_SENTENCE, Phase.PLAYING)
            speak(sentence, config.voice, SpokenPart.PROMPT)
        }
        transcript = null
        if (config.spokenByUser) {
            enter(QuickState.WAIT_FOR_USER, Phase.WAITING)
            enter(QuickState.RECORD_AUDIO, Phase.RECORDING)
            return finishTurn(record())
        }
        _view.update { it.copy(feedback = null) }
        enter(QuickState.WAIT_FOR_USER, Phase.WRITING)
        val text = answer()
        _view.update { it.copy(heard = text) }
        enter(QuickState.CONFIRM_ANSWER, Phase.CONFIRMING)
        answer()
        return finishTurn { evaluateText(text) }
    }

    /** Muestra lo que se entendió y espera la confirmación. También al volver con una grabación pendiente. */
    override suspend fun finishTurn(recording: Recording): Boolean {
        if (transcript == null) {
            enter(QuickState.TRANSCRIBE, Phase.PROCESSING)
            transcript = transcribe(recording)
        }
        _view.update { it.copy(heard = transcript!!.best) }
        enter(QuickState.CONFIRM_ANSWER, Phase.CONFIRMING)
        answer()
        return super.finishTurn(recording)
    }

    /** Mismo cálculo que en Roleplay. */
    override suspend fun evaluate(recording: Recording): Feedback {
        enter(QuickState.EVALUATE, Phase.PROCESSING)
        val pronunciation = kit.pronunciation.evaluate(recording, sentence, settings.accent)
        val (text, recognized) = WordAligner.compare(sentence, checkNotNull(transcript), pronunciation)
        return feedback(text, recognized, pronunciation, recording.path)
    }

    private fun evaluateText(said: String): Feedback {
        enter(QuickState.EVALUATE, Phase.PROCESSING)
        return feedback(WordAligner.compare(sentence, said), said, null, null)
    }

    private fun feedback(text: TextComparison, recognized: String, pronunciation: PronunciationResult?, path: String?): Feedback {
        enter(QuickState.ACCEPT_OR_RETRY, Phase.PROCESSING)
        return Feedback(nextAttempt, sentence, recognized, AcceptancePolicy.roleplay(text, pronunciation, settings.thresholds), pronunciation, text, audioPath = path)
    }

    /** Con la respuesta aceptada, la siguiente oración se va escribiendo mientras el usuario mira el resultado. */
    override suspend fun afterFeedback() { if (accepted && index + 1 < total) write() }

    /** Escribe la oración que falta. Sigue aunque la práctica se pause; da false si la IA no pudo. */
    private fun write(): Deferred<Boolean> {
        writing?.takeIf { it.isActive }?.let { return it }
        return scope.async {
            val done = _sentences.value
            try {
                val next = writer.write(config.words[done.size], config.words.zip(done))
                _sentences.value = done + next
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
        }.also { writing = it }
    }

    private suspend fun answer(): String = CompletableDeferred<String>().also { reply = it }.await()

    // ---- Órdenes de la pantalla ----

    /** Terminó de escribir: pasa a confirmarlo. */
    fun finishWriting(text: String) { if (_view.value.phase == Phase.WRITING && text.isNotBlank()) reply.complete(text.trim()) }

    fun confirm() { if (_view.value.phase == Phase.CONFIRMING) reply.complete("") }

    /** Descarta lo que se iba a enviar: se graba otra vez o se sigue escribiendo. */
    fun correct() { if (_view.value.phase == Phase.CONFIRMING) recordAgain() }

    /** Si el usuario pide escuchar la oración, suena aunque haya elegido que la IA dialogue por texto. */
    override fun repeatPrompt() {
        askedToListen = !_view.value.paused && _view.value.phase in listOf(Phase.PLAYING, Phase.WAITING, Phase.RECORDING, Phase.WRITING)
        super.repeatPrompt()
    }

    override suspend fun replayPrompt() {
        askedToListen = false
        speak(sentence, config.voice, SpokenPart.PROMPT)
    }

    override fun enterNext() = machine.go(QuickState.NEXT_WORD)
    override fun enterFinish() = enter(QuickState.FINISH, Phase.FINISHED)
    override fun prompt(index: Int) = config.words[index]
    override fun reference(index: Int) = _sentences.value[index]
    override fun referenceVoice(index: Int) = config.voice
}
