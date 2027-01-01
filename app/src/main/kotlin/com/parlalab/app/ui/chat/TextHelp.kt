package com.parlalab.app.ui.chat

import com.parlalab.app.AppContainer
import com.parlalab.app.chat.AnkiDeck
import com.parlalab.app.chat.AnkiDroid
import com.parlalab.app.chat.TextMeaning
import com.parlalab.core.chat.sentenceAround
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

/** Ventana del significado. [meaning] es null mientras se busca. */
data class MeaningState(val text: String, val sentence: String, val meaning: TextMeaning? = null, val failed: Boolean = false)

/** Traducción de un mensaje entero. [text] es null mientras se calcula. */
data class Translation(val text: String? = null, val failed: Boolean = false)

/** Tarjeta que se va a agregar a AnkiDroid. */
data class CardState(
    val front: String, val back: String, val step: Step = Step.LOADING, val decks: List<AnkiDeck> = emptyList(), val deck: AnkiDeck? = null, val error: String? = null
) {
    enum class Step { LOADING, NOT_INSTALLED, NEEDS_PERMISSION, READY, SAVING, SAVED }
}

/** Lo que se puede hacer con un texto en los modos con IA: ver su significado, pasarlo a Anki y traducirlo entero. */
class TextHelp(private val container: AppContainer, private val scope: CoroutineScope) {
    private val _meaning = MutableStateFlow<MeaningState?>(null)
    val meaning: StateFlow<MeaningState?> = _meaning.asStateFlow()
    private val _card = MutableStateFlow<CardState?>(null)
    val card: StateFlow<CardState?> = _card.asStateFlow()
    private var lookup: Job? = null

    /** Traducciones a la vista, por el identificador que les dé la pantalla. */
    private val _translations = MutableStateFlow<Map<Long, Translation>>(emptyMap())
    val translations: StateFlow<Map<Long, Translation>> = _translations.asStateFlow()
    private val translated = HashMap<Long, String>()

    /** Muestra la traducción de todo el texto, o la oculta. */
    fun translate(id: Long, text: String) {
        if (_translations.value[id]?.failed == false) { _translations.update { it - id }; return }
        _translations.update { it + (id to Translation(translated[id])) }
        if (id !in translated) scope.launch {
            val result = try {
                Translation(container.ai.translateAll(text).also { translated[id] = it })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Translation(failed = true)
            }
            _translations.update { if (id in it) it + (id to result) else it }
        }
    }

    fun explain(selection: String, message: String) {
        val state = MeaningState(selection.trim(), sentenceAround(message, selection))
        _meaning.value = state
        lookup?.cancel()
        lookup = scope.launch {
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
        _card.value = CardState(text, "")
        closeMeaning()
        scope.launch {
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
            else -> scope.launch {
                try {
                    val decks = anki.decks()
                    val last = container.settings.settings.value.ankiDeck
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
        scope.launch {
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

    private companion object { const val NEW_DECK = -1L }
}
