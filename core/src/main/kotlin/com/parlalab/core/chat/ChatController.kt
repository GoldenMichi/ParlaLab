package com.parlalab.core.chat

import com.parlalab.core.grammar.GrammarReview
import com.parlalab.core.model.Speed
import com.parlalab.core.speech.PracticeException
import com.parlalab.core.speech.Problem
import com.parlalab.core.speech.SpeechToTextEngine
import com.parlalab.core.speech.TextToSpeechEngine
import com.parlalab.core.speech.Voice
import com.parlalab.core.speech.VoiceRecorder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Qué pasa en la zona donde el usuario responde. */
enum class ChatInput { READY, LISTENING, UNDERSTANDING, CHECKING, REVIEWING }

/** Texto que suena: el de un mensaje ([messageId]) o uno suelto, como una selección. */
data class Playing(val messageId: Long?, val spoken: IntRange? = null)

data class ChatView(
    val messages: List<ChatMessage> = emptyList(),
    /** Respuesta que la IA está escribiendo; null si no está respondiendo. */
    val answering: String? = null,
    val input: ChatInput = ChatInput.READY,
    val micLevel: Float = 0f,
    /** Errores de la respuesta que aún no se envía. */
    val review: GrammarReview? = null,
    val playing: Playing? = null,
    val problem: Problem? = null,
    val problemDetail: String? = null,
    val aiFailed: Boolean = false
) {
    val canWrite: Boolean get() = answering == null && !aiFailed
}

/** Voz con la que se lee; null si el teléfono no tiene voces en inglés. */
class ChatVoice(val voice: suspend () -> Voice?, val speed: () -> Speed)

/**
 * Conversación con la IA. Cada respuesta se revisa antes de enviarla: si tiene errores
 * gramaticales se muestran y el usuario decide si la repite o la envía; si no, se envía sola.
 * [save] guarda cada mensaje y devuelve su identificador.
 */
class ChatController(
    private val scope: CoroutineScope, private val topic: String, /** Tiempo de cada pregunta de la IA, según cuántas lleva hechas. */ private val tense: (Int) -> Tense?, history: List<ChatMessage>, private val model: suspend () -> ChatModel,
    private val recorder: VoiceRecorder, private val stt: SpeechToTextEngine, private val tts: TextToSpeechEngine, private val voice: ChatVoice,
    /** Leer en voz alta cada respuesta mientras se escribe. */
    private val readAnswers: () -> Boolean,
    /** Errores gramaticales de una respuesta; null si no tiene. */
    private val check: suspend (String) -> GrammarReview?, private val save: suspend (fromAi: Boolean, text: String) -> Long
) {
    private val _view = MutableStateFlow(ChatView(messages = history))
    val view: StateFlow<ChatView> = _view.asStateFlow()

    private var answerJob: Job? = null
    /** El micrófono y el altavoz nunca funcionan a la vez. */
    private var audioJob: Job? = null
    private var checkJob: Job? = null

    /** La IA abre la conversación, o contesta si quedó un mensaje sin respuesta. */
    fun start() {
        if (_view.value.messages.lastOrNull()?.fromAi != true) answer()
        else scope.launch {
            try {
                model().prepare(ChatPrompt.history(topic, _view.value.messages))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Solo era un adelanto: si la IA no abre, se avisará al responder.
            }
        }
    }

    /** Revisa la respuesta y, si no tiene errores, la envía. */
    fun send(text: String) {
        val message = text.trim()
        if (message.isEmpty() || !_view.value.canWrite || answerJob?.isActive == true || checkJob?.isActive == true) return
        stopAudio()
        _view.update { it.copy(input = ChatInput.CHECKING, problem = null, review = null) }
        checkJob = scope.launch {
            val review = try {
                check(message)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null // Sin corrector se puede conversar igual
            }
            if (review == null) deliver(message) else _view.update { it.copy(input = ChatInput.REVIEWING, review = review) }
        }
    }

    /** Envía la respuesta tal como está, con sus errores. */
    fun sendAnyway() { if (_view.value.input == ChatInput.REVIEWING) _view.value.review?.let { stopAudio(); deliver(it.text) } }

    private fun deliver(message: String) {
        _view.update { it.copy(input = ChatInput.READY, review = null, problem = null, answering = "") }
        answerJob = scope.launch {
            val id = save(false, message)
            _view.update { it.copy(messages = it.messages + ChatMessage(id, false, message)) }
            respond()
        }
    }

    fun retryAnswer() { if (_view.value.aiFailed) answer() }

    private fun answer() {
        if (answerJob?.isActive == true) return
        _view.update { it.copy(answering = "", aiFailed = false) }
        answerJob = scope.launch { respond() }
    }

    private suspend fun respond() {
        val reader = if (readAnswers()) AnswerReader() else null
        val answer = try {
            ChatWriter.write(model(), topic, tense(_view.value.messages.count { it.fromAi }), _view.value.messages) { text ->
                _view.update { it.copy(answering = text) }
                reader?.read(text, ChatPrompt.finishedLength(text))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ""
        }
        if (answer.isEmpty()) {
            reader?.close()
            _view.update { it.copy(answering = null, aiFailed = true) }
            return
        }
        val id = save(true, answer)
        _view.update { it.copy(messages = it.messages + ChatMessage(id, true, answer), answering = null) }
        reader?.finish(id, answer)
    }

    /** Lee una respuesta mientras se escribe, oración por oración: no hace falta esperar a que termine. */
    private inner class AnswerReader {
        private val parts = Channel<Pair<Int, String>>(Channel.UNLIMITED)
        private var sent = 0
        private var id: Long? = null
        private var started: Job? = null

        fun read(text: String, until: Int) {
            if (until <= sent || until > text.length) return
            parts.trySend(sent to text.substring(sent, until))
            sent = until
            if (started == null) {
                audio {
                    for ((from, part) in parts) say(part.trimEnd()) { range -> Playing(id, range?.let { from + it.first..from + it.last }) }
                }
                started = audioJob
            }
        }

        fun finish(message: Long, answer: String) {
            id = message
            // El mensaje ya existe: su botón pasa a detener la lectura.
            if (started != null && audioJob === started) _view.update { it.copy(playing = it.playing?.copy(messageId = message)) }
            read(answer, answer.length)
            close()
        }

        fun close() { parts.close() }
    }

    // ---- Voz ----

    /** Graba una respuesta; con una en revisión, la repite. */
    fun listen() {
        if (!_view.value.canWrite || _view.value.input == ChatInput.CHECKING) return
        audio {
            _view.update { it.copy(input = ChatInput.LISTENING, micLevel = 0f, review = null, problem = null) }
            val recording = recorder.record { level -> _view.update { it.copy(micLevel = level) } }
            _view.update { it.copy(input = ChatInput.UNDERSTANDING, micLevel = 0f) }
            val heard = stt.transcribe(recording).best.trim()
            if (heard.isEmpty()) throw PracticeException(Problem.NOT_UNDERSTOOD)
            send(heard)
        }
    }

    fun finishSpeaking() = recorder.finish()

    /** Deja de grabar, o descarta la respuesta en revisión, sin enviar nada. */
    fun discard() {
        stopAudio()
        checkJob?.cancel()
        _view.update { it.copy(input = ChatInput.READY, micLevel = 0f, review = null, problem = null) }
    }

    fun dismissProblem() = _view.update { it.copy(problem = null, problemDetail = null) }

    /** Lee un mensaje; si ya está sonando, lo detiene. */
    fun play(id: Long) {
        if (_view.value.playing?.messageId == id) return stopPlaying()
        _view.value.messages.firstOrNull { it.id == id }?.let { speak(it.text, id) }
    }

    fun playText(text: String) = speak(text, null)

    fun stopPlaying() { if (_view.value.playing != null) stopAudio() }

    private fun speak(text: String, id: Long?) {
        // Escuchar un mensaje no debe tirar lo que se está diciendo.
        if (_view.value.input == ChatInput.LISTENING || _view.value.input == ChatInput.UNDERSTANDING) return
        audio { say(text) { range -> Playing(id, range) } }
    }

    private suspend fun say(text: String, playing: (IntRange?) -> Playing) {
        _view.update { it.copy(playing = playing(null), problem = null) }
        val chosen = voice.voice() ?: throw PracticeException(Problem.PLAYBACK_FAILED, "Falta la voz en inglés. Instálala desde Ajustes de la app.")
        tts.speak(text, chosen, voice.speed()) { range -> _view.update { v -> if (v.playing == null) v else v.copy(playing = playing(range)) } }
    }

    private fun audio(block: suspend () -> Unit) {
        val previous = audioJob
        audioJob = scope.launch {
            previous?.cancelAndJoin()
            try {
                block()
            } catch (e: PracticeException) {
                _view.update { it.copy(input = it.input.withoutVoice(), problem = e.problem, problemDetail = e.detail) }
            } finally {
                _view.update { it.copy(playing = null, micLevel = 0f) }
            }
        }
    }

    private fun stopAudio() { audioJob?.cancel() }

    /** Al salir de la pantalla: calla y deja de grabar. La respuesta en curso continúa. */
    fun silence() {
        stopAudio()
        _view.update { it.copy(input = it.input.withoutVoice(), micLevel = 0f) }
    }

    /** Si el micrófono se detiene, una respuesta en revisión sigue ahí. */
    private fun ChatInput.withoutVoice() = if (this == ChatInput.CHECKING || this == ChatInput.REVIEWING) this else ChatInput.READY
}
