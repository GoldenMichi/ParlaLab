package com.parlalab.app.ui.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.parlalab.app.AppContainer
import com.parlalab.app.chat.AiState
import com.parlalab.app.chat.AiStatus
import com.parlalab.app.chat.AiVariant
import com.parlalab.app.chat.AnkiDeck
import com.parlalab.app.chat.AnkiDroid
import com.parlalab.app.chat.TextMeaning
import com.parlalab.app.data.AppSettings
import com.parlalab.app.data.ChatEntity
import com.parlalab.app.data.ChatMessageEntity
import com.parlalab.core.chat.ChatController
import com.parlalab.core.chat.ChatMessage
import com.parlalab.core.chat.ChatVoice
import com.parlalab.core.chat.sentenceAround
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

class ChatSetupViewModel(private val container: AppContainer) : ViewModel() {
    val settings: StateFlow<AppSettings> = container.settings.settings
    val chats: StateFlow<List<ChatEntity>> = container.chats.chats().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _ai = MutableStateFlow(container.ai.state())
    val ai: StateFlow<AiState> = _ai.asStateFlow()

    init { container.ai.enter() }

    /** Abre la IA mientras se elige el tema: al empezar, ya está lista. */
    private fun warmUp() {
        if (_ai.value.status == AiStatus.READY) viewModelScope.launch {
            try { container.ai.chat() } catch (e: CancellationException) { throw e } catch (e: Exception) { /* Se avisará al conversar */ }
        }
    }

    override fun onCleared() { container.appScope.launch { container.ai.leave() } }

    /** Al volver a la pantalla, por si se acaba de instalar la IA. */
    fun refresh() { _ai.value = container.ai.state(); warmUp() }

    fun chooseAi(variant: AiVariant) { updateSettings { it.copy(aiVariant = variant) }; refresh() }

    fun updateSettings(change: (AppSettings) -> AppSettings) = container.settings.update(change)
    fun delete(chat: ChatEntity) { viewModelScope.launch { container.chats.deleteChat(chat.id) } }

    fun create(topic: String, onReady: (Long) -> Unit) {
        val clean = topic.trim().replace(Regex("\\s+"), " ")
        if (clean.isEmpty()) return
        viewModelScope.launch { onReady(container.chats.insertChat(ChatEntity(topic = clean, updatedAt = System.currentTimeMillis()))) }
    }
}

/** Ventana del significado. [meaning] es null mientras se busca. */
data class MeaningState(val text: String, val sentence: String, val meaning: TextMeaning? = null, val failed: Boolean = false)

/** Tarjeta que se va a agregar a AnkiDroid. */
data class CardState(
    val front: String, val back: String, val step: Step = Step.LOADING, val decks: List<AnkiDeck> = emptyList(), val deck: AnkiDeck? = null, val error: String? = null
) {
    enum class Step { LOADING, NOT_INSTALLED, NEEDS_PERMISSION, READY, SAVING, SAVED }
}

class ChatViewModel(private val container: AppContainer, private val id: Long) : ViewModel() {
    val settings: StateFlow<AppSettings> = container.settings.settings

    private val _topic = MutableStateFlow("")
    val topic: StateFlow<String> = _topic.asStateFlow()
    private val _controller = MutableStateFlow<ChatController?>(null)
    val controller: StateFlow<ChatController?> = _controller.asStateFlow()

    /** De 0 a 1 mientras se abre la IA; null cuando ya está lista. */
    val loading: Flow<Float?> = flow { while (true) { emit(container.ai.loading); delay(200) } }.distinctUntilChanged()

    private val _meaning = MutableStateFlow<MeaningState?>(null)
    val meaning: StateFlow<MeaningState?> = _meaning.asStateFlow()
    private val _card = MutableStateFlow<CardState?>(null)
    val card: StateFlow<CardState?> = _card.asStateFlow()
    private var lookup: Job? = null

    init {
        container.ai.enter()
        viewModelScope.launch {
            val chat = container.chats.chat(id) ?: return@launch
            _topic.value = chat.topic
            val history = container.chats.messages(id).map { ChatMessage(it.id, it.fromAi, it.text) }
            val speech = container.speech
            _controller.value = ChatController(
                viewModelScope, chat.topic, history, model = { container.ai.chat() }, recorder = speech.recorder, stt = speech.stt, tts = speech.tts,
                voice = ChatVoice({ container.tts.installed(settings.value.accent).firstOrNull() }, { settings.value.speed }),
                readAnswers = { settings.value.chatVoice && settings.value.chatReadsAnswers },
                save = { fromAi, text ->
                    val now = System.currentTimeMillis()
                    container.chats.touch(id, now)
                    container.chats.insertMessage(ChatMessageEntity(chatId = id, fromAi = fromAi, text = text, createdAt = now))
                }
            ).also { it.start() }
        }
    }

    fun setVoice(voice: Boolean) {
        _controller.value?.discard()
        container.settings.update { it.copy(chatVoice = voice) }
    }

    fun explain(selection: String, message: String) {
        val state = MeaningState(selection.trim(), sentenceAround(message, selection))
        _meaning.value = state
        lookup?.cancel()
        lookup = viewModelScope.launch {
            _meaning.value = try {
                state.copy(meaning = container.ai.meaning(state.text, state.sentence))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.copy(failed = true)
            }
        }
    }

    fun closeMeaning() { lookup?.cancel(); _meaning.value = null }

    // ---- AnkiDroid ----

    /** Prepara la tarjeta: delante, el texto; detrás, su significado y la oración donde apareció. */
    fun makeCard(selection: String, message: String) {
        val text = selection.trim()
        val sentence = sentenceAround(message, selection)
        val known = _meaning.value?.takeIf { it.text == text }?.meaning
        closeMeaning()
        _card.value = CardState(text, "")
        viewModelScope.launch {
            val found = known ?: try { container.ai.meaning(text, sentence) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            val back = listOfNotNull(found?.summary?.ifEmpty { null }, sentence.takeIf { it != text }).joinToString("\n\n")
            _card.update { it?.copy(back = back) }
            checkAnki()
        }
    }

    fun editCard(front: String, back: String) = _card.update { it?.copy(front = front, back = back) }
    fun chooseDeck(deck: AnkiDeck) = _card.update { it?.copy(deck = deck) }
    fun closeCard() { _card.value = null }

    /** También tras dar permiso o instalar AnkiDroid. */
    fun checkAnki() {
        if (_card.value == null) return
        val anki = container.anki
        when {
            !anki.isInstalled() -> _card.update { it?.copy(step = CardState.Step.NOT_INSTALLED) }
            !anki.hasPermission() -> _card.update { it?.copy(step = CardState.Step.NEEDS_PERMISSION) }
            else -> viewModelScope.launch {
                try {
                    val decks = anki.decks()
                    val last = settings.value.ankiDeck
                    val own = AnkiDeck(NEW_DECK, AnkiDroid.DEFAULT_DECK)
                    val options = if (decks.any { it.name == own.name }) decks else decks + own
                    _card.update { it?.copy(step = CardState.Step.READY, decks = options, deck = options.firstOrNull { d -> d.name == last } ?: options.first { d -> d.name == own.name }, error = null) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _card.update { it?.copy(step = CardState.Step.READY, error = "No se pudo leer AnkiDroid. Ábrelo una vez y vuelve a intentarlo.") }
                }
            }
        }
    }

    fun saveCard() {
        val card = _card.value ?: return
        val deck = card.deck ?: return
        _card.value = card.copy(step = CardState.Step.SAVING, error = null)
        viewModelScope.launch {
            try {
                container.anki.add(if (deck.id == NEW_DECK) container.anki.createDeck(deck.name) else deck, card.front, card.back)
                container.settings.update { it.copy(ankiDeck = deck.name) }
                _card.update { it?.copy(step = CardState.Step.SAVED) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _card.update { it?.copy(step = CardState.Step.READY, error = "AnkiDroid no aceptó la tarjeta. Puedes agregarla desde su editor.") }
            }
        }
    }

    /** Alternativa sin permiso: AnkiDroid muestra su propio editor. */
    fun openAnkiEditor() { _card.value?.let { if (container.anki.openEditor(it.front, it.back)) closeCard() } }
    fun installAnki() { container.anki.openStore() }

    override fun onCleared() {
        _controller.value?.silence()
        container.appScope.launch { container.ai.leave() }
    }

    private companion object { const val NEW_DECK = -1L }
}
