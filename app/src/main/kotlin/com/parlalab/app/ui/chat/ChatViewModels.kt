package com.parlalab.app.ui.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.parlalab.app.AppContainer
import com.parlalab.app.data.AppSettings
import com.parlalab.app.data.ChatEntity
import com.parlalab.app.data.ChatMessageEntity
import com.parlalab.core.chat.ChatController
import com.parlalab.core.chat.ChatMessage
import com.parlalab.core.chat.ChatVoice
import com.parlalab.core.chat.TenseChoice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

class ChatSetupViewModel(container: AppContainer) : AiSetupViewModel(container) {
    val chats: StateFlow<List<ChatEntity>> = container.chats.chats().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun delete(chat: ChatEntity) { viewModelScope.launch { container.chats.deleteChat(chat.id) } }

    fun create(topic: String, onReady: (Long) -> Unit) {
        val clean = topic.trim().replace(Regex("\\s+"), " ")
        if (clean.isEmpty()) return
        viewModelScope.launch { onReady(container.chats.insertChat(ChatEntity(topic = clean, updatedAt = System.currentTimeMillis(), tense = settings.value.chatTense.id))) }
    }
}

class ChatViewModel(private val container: AppContainer, val id: Long) : ViewModel() {
    val settings: StateFlow<AppSettings> = container.settings.settings

    private val _topic = MutableStateFlow("")
    val topic: StateFlow<String> = _topic.asStateFlow()
    private val _tense = MutableStateFlow<TenseChoice?>(null)
    val tense: StateFlow<TenseChoice?> = _tense.asStateFlow()
    private val _controller = MutableStateFlow<ChatController?>(null)
    val controller: StateFlow<ChatController?> = _controller.asStateFlow()

    /** De 0 a 1 mientras se abre la IA; null cuando ya está lista. */
    val loading: Flow<Float?> = flow { while (true) { emit(container.ai.loading); delay(200) } }.distinctUntilChanged()

    /** Significado, tarjetas de Anki y traducciones por mensaje. */
    val help = TextHelp(container, viewModelScope)
    /** Mensajes de audio de la IA cuyo texto pidió ver el usuario. */
    private val _revealed = MutableStateFlow<Set<Long>>(emptySet())
    val revealed: StateFlow<Set<Long>> = _revealed.asStateFlow()

    init {
        container.ai.enter()
        viewModelScope.launch {
            val chat = container.chats.chat(id) ?: return@launch
            _topic.value = chat.topic
            val tense = TenseChoice.of(chat.tense)
            _tense.value = tense
            val history = container.chats.messages(id).map { ChatMessage(it.id, it.fromAi, it.text) }
            val speech = container.speech
            _controller.value = ChatController(
                viewModelScope, chat.topic, { asked -> tense?.at(asked, chat.id) }, history, model = { container.ai.chat() }, recorder = speech.recorder, stt = speech.stt, tts = speech.tts,
                voice = ChatVoice({ container.tts.installed(settings.value.accent).firstOrNull() }, { settings.value.speed }),
                readAnswers = { settings.value.chatAiVoice },
                check = { container.grammar.check(it) },
                save = { fromAi, text ->
                    val now = System.currentTimeMillis()
                    container.chats.touch(id, now)
                    container.chats.insertMessage(ChatMessageEntity(chatId = id, fromAi = fromAi, text = text, createdAt = now))
                }
            ).also { it.start() }
            try { container.grammar.prepare() } catch (e: CancellationException) { throw e } catch (e: Exception) { /* Sin corrector se conversa igual */ }
        }
    }

    fun setVoice(voice: Boolean) {
        _controller.value?.discard()
        container.settings.update { it.copy(chatVoice = voice) }
    }

    fun reveal(id: Long) = _revealed.update { it + id }

    override fun onCleared() {
        _controller.value?.silence()
        container.appScope.launch { container.ai.leave(); container.grammar.close() }
    }
}
