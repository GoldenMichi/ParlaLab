package com.parlalab.core.chat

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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Qué pasa en la zona donde el usuario responde. */
enum class ChatInput { READY, LISTENING, UNDERSTANDING, CONFIRMING }

/** Texto que suena: el de un mensaje ([messageId]) o uno suelto, como una selección. */
data class Playing(val messageId: Long?, val spoken: IntRange? = null)

data class ChatView(
    val messages: List<ChatMessage> = emptyList(),
    /** Respuesta que la IA está escribiendo; null si no está respondiendo. */
    val answering: String? = null,
    val input: ChatInput = ChatInput.READY,
    val micLevel: Float = 0f,
    /** Lo que se entendió, pendiente de confirmar. */
    val heard: String = "",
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
 * Conversación con la IA. Nada de lo dicho por voz se envía sin que el usuario lo confirme.
 * [save] guarda cada mensaje y devuelve su identificador.
 */
class ChatController(
    private val scope: CoroutineScope, private val topic: String, history: List<ChatMessage>, private val model: suspend () -> ChatModel,
    private val recorder: VoiceRecorder, private val stt: SpeechToTextEngine, private val tts: TextToSpeechEngine, private val voice: ChatVoice,
    /** Leer en voz alta cada respuesta al terminar. */
    private val readAnswers: () -> Boolean, private val save: suspend (fromAi: Boolean, text: String) -> Long
) {
    private val _view = MutableStateFlow(ChatView(messages = history))
    val view: StateFlow<ChatView> = _view.asStateFlow()

    private var answerJob: Job? = null
    /** El micrófono y el altavoz nunca funcionan a la vez. */
    private var audioJob: Job? = null

    /** La IA abre la conversación, o contesta si quedó un mensaje sin respuesta. */
    fun start() { if (_view.value.messages.lastOrNull()?.fromAi != true) answer() }

    fun send(text: String) {
        val message = text.trim()
        if (message.isEmpty() || !_view.value.canWrite || answerJob?.isActive == true) return
        stopAudio()
        _view.update { it.copy(input = ChatInput.READY, heard = "", problem = null, answering = "") }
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
        val answer = try {
            val raw = model().complete(ChatPrompt.build(topic, _view.value.messages), ChatPrompt.MAX_TOKENS) { soFar ->
                _view.update { it.copy(answering = soFar.trimStart()) }
                !ChatPrompt.isComplete(soFar)
            }
            ChatPrompt.tidy(raw)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ""
        }
        if (answer.isEmpty()) {
            _view.update { it.copy(answering = null, aiFailed = true) }
            return
        }
        val id = save(true, answer)
        _view.update { it.copy(messages = it.messages + ChatMessage(id, true, answer), answering = null) }
        if (readAnswers() && _view.value.input == ChatInput.READY) play(id)
    }

    // ---- Voz ----

    fun listen() {
        if (!_view.value.canWrite) return
        audio {
            _view.update { it.copy(input = ChatInput.LISTENING, micLevel = 0f, heard = "", problem = null) }
            val recording = recorder.record { level -> _view.update { it.copy(micLevel = level) } }
            _view.update { it.copy(input = ChatInput.UNDERSTANDING, micLevel = 0f) }
            val heard = stt.transcribe(recording).best.trim()
            if (heard.isEmpty()) throw PracticeException(Problem.NOT_UNDERSTOOD)
            _view.update { it.copy(input = ChatInput.CONFIRMING, heard = heard) }
        }
    }

    fun finishSpeaking() = recorder.finish()

    /** Corrección a mano de lo que se entendió. */
    fun edit(text: String) = _view.update { if (it.input == ChatInput.CONFIRMING) it.copy(heard = text) else it }

    fun confirm() { if (_view.value.input == ChatInput.CONFIRMING) send(_view.value.heard) }

    /** Descarta lo grabado, o deja de grabar. */
    fun discard() {
        stopAudio()
        _view.update { it.copy(input = ChatInput.READY, heard = "", micLevel = 0f, problem = null) }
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
        // Escuchar un mensaje no debe tirar lo que está pendiente de confirmar.
        if (_view.value.input == ChatInput.LISTENING || _view.value.input == ChatInput.UNDERSTANDING) return
        audio {
            _view.update { it.copy(playing = Playing(id), problem = null) }
            val chosen = voice.voice() ?: throw PracticeException(Problem.PLAYBACK_FAILED, "Falta la voz en inglés. Instálala desde Ajustes de la app.")
            tts.speak(text, chosen, voice.speed()) { range -> _view.update { v -> v.copy(playing = v.playing?.copy(spoken = range)) } }
        }
    }

    private fun audio(block: suspend () -> Unit) {
        val previous = audioJob
        audioJob = scope.launch {
            previous?.cancelAndJoin()
            try {
                block()
            } catch (e: PracticeException) {
                _view.update { it.copy(input = if (it.input == ChatInput.CONFIRMING) it.input else ChatInput.READY, problem = e.problem, problemDetail = e.detail) }
            } finally {
                _view.update { it.copy(playing = null, micLevel = 0f) }
            }
        }
    }

    private fun stopAudio() { audioJob?.cancel() }

    /** Al salir de la pantalla: calla y deja de grabar. La respuesta en curso continúa. */
    fun silence() {
        stopAudio()
        _view.update { if (it.input == ChatInput.CONFIRMING) it else it.copy(input = ChatInput.READY, micLevel = 0f) }
    }
}
