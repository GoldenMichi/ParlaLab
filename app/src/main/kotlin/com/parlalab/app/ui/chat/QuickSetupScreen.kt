package com.parlalab.app.ui.chat

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.parlalab.app.AppContainer
import com.parlalab.app.chat.AiStatus
import com.parlalab.app.data.MaterialEntity
import com.parlalab.app.ui.common.*
import com.parlalab.app.ui.setup.MaterialRow
import com.parlalab.app.ui.setup.audioOptions
import com.parlalab.core.chat.ChatModel
import com.parlalab.core.chat.SentenceWriter
import com.parlalab.core.chat.WordList
import com.parlalab.core.model.PracticeMode
import com.parlalab.core.practice.QuickConfig
import com.parlalab.core.speech.PracticeException
import com.parlalab.core.speech.Voice
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

/** [title] es null mientras la lista no se ha guardado; [unknown], lo que no está en el diccionario de inglés. */
data class WordsState(val text: String = "", val title: String? = null, val materialId: Long? = null, val unknown: List<String> = emptyList()) {
    val words: List<String> = WordList.parse(text)
}

class QuickSetupViewModel(container: AppContainer) : AiSetupViewModel(container) {
    private val _state = MutableStateFlow(WordsState())
    val state: StateFlow<WordsState> = _state.asStateFlow()
    val saved: StateFlow<List<MaterialEntity>> =
        container.progress.materials(PracticeMode.QUICK_DIALOGUE).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** false si el teléfono no tiene voz en inglés para el acento elegido. */
    private val _hasVoice = MutableStateFlow(true)
    val hasVoice: StateFlow<Boolean> = _hasVoice.asStateFlow()

    init {
        viewModelScope.launch { settings.map { it.accent }.distinctUntilChanged().collectLatest { _hasVoice.value = voice() != null } }
        viewModelScope.launch {
            _state.map { it.words }.distinctUntilChanged().collectLatest { words ->
                delay(400) // Mientras escribe, la última palabra está a medias
                val dictionary = try { container.models.dictionary() } catch (e: PracticeException) { return@collectLatest }
                val unknown = words.filter { phrase -> phrase.lowercase().split(' ', '-').any { it.isNotEmpty() && it !in dictionary } }
                _state.update { if (it.words == words) it.copy(unknown = unknown) else it }
            }
        }
    }

    override suspend fun warmUp(chat: ChatModel) = chat.prepare(SentenceWriter.START)

    private suspend fun voice(): Voice? = try { container.tts.installed(settings.value.accent).firstOrNull() } catch (e: PracticeException) { null }

    fun edit(text: String) = _state.update { it.copy(text = text, title = null) }
    fun useReady(title: String) { _state.value = WordsState(WordList.ready.getValue(title).joinToString("\n"), title) }
    fun open(list: MaterialEntity) { _state.value = WordsState(list.text, list.title, list.id) }
    fun delete(list: MaterialEntity) {
        viewModelScope.launch { container.progress.deleteMaterial(list.id) }
        _state.update { if (it.materialId == list.id) it.copy(materialId = null, title = null) else it }
    }

    /** Guarda la lista si es nueva o cambió, y deja la práctica preparada. */
    fun start(onReady: () -> Unit) {
        val state = _state.value
        val words = state.words.take(WordList.MAX)
        if (words.isEmpty()) return
        val title = state.title ?: (words.take(3).joinToString(", ") + if (words.size > 3) "…" else "")
        viewModelScope.launch {
            if (state.title == null) {
                val id = container.progress.saveMaterial(state.materialId, PracticeMode.QUICK_DIALOGUE, title, words.joinToString("\n"))
                _state.update { if (it.text == state.text) it.copy(title = title, materialId = id) else it }
            }
            val s = settings.value
            container.quickToStart = QuickConfig(title, words, voice() ?: Voice("", "", s.accent), spokenByAi = s.quickAiVoice, spokenByUser = s.quickVoice)
            onReady()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun QuickSetupScreen(model: QuickSetupViewModel, onBack: () -> Unit, onStart: () -> Unit) {
    val ai by model.ai.collectAsStateWithLifecycle()
    val settings by model.settings.collectAsStateWithLifecycle()
    val state by model.state.collectAsStateWithLifecycle()
    val saved by model.saved.collectAsStateWithLifecycle()
    val hasVoice by model.hasVoice.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { model.refresh() }
    // Pase lo que pase con el permiso se abre la práctica: allí se explica qué falta.
    val askMicrophone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { model.start(onStart) }
    val count = state.words.size.coerceAtMost(WordList.MAX)

    Screen(
        "Diálogo rápido con IA", onBack,
        bottomBar = {
            if (ai.status == AiStatus.READY) Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Button(
                    onClick = { if (settings.quickVoice) askMicrophone.launch(android.Manifest.permission.RECORD_AUDIO) else model.start(onStart) }, enabled = count > 0,
                    modifier = Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(16.dp)
                ) { Text(when (count) { 0 -> "Elige una lista de palabras"; 1 -> "Empezar con 1 palabra"; else -> "Empezar con $count palabras" }) }
            }
        }
    ) { padding ->
        FormList(padding) {
            if (ai.status != AiStatus.READY) {
                item { InstallAi(ai) }
                return@FormList
            }
            if (!hasVoice) item { MissingVoices() }
            item {
                TextOrAudio("Diálogo de la IA", settings.quickAiVoice, "Lees la oración", "Escuchas la oración, sin ver el texto") { v -> model.updateSettings { it.copy(quickAiVoice = v) } }
            }
            item {
                TextOrAudio("Diálogo del usuario", settings.quickVoice, "Escribes la oración", "Dices la oración; también se califica tu pronunciación") { v -> model.updateSettings { it.copy(quickVoice = v) } }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionTitle("Palabras")
                    Hint("Elige una lista o escribe la tuya. La IA hará una oración con cada palabra.")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        WordList.ready.keys.forEach { title -> FilterChip(selected = state.title == title, onClick = { model.useReady(title) }, label = { Text(title) }) }
                    }
                    OutlinedTextField(state.text, model::edit, Modifier.fillMaxWidth(), label = { Text("Una palabra o expresión por línea") }, minLines = 4, maxLines = 10)
                    if (state.words.size > WordList.MAX) Hint("Se usarán las primeras ${WordList.MAX} palabras.")
                    if (state.unknown.isNotEmpty()) Hint("No están en el diccionario de inglés: ${state.unknown.take(6).joinToString(", ")}. Revisa si están bien escritas.")
                }
            }
            if (saved.isNotEmpty()) item { SectionTitle("Tus listas") }
            items(saved, key = { it.id }) { list -> MaterialRow(list, onOpen = { model.open(list) }, onDelete = { model.delete(list) }) }
            item { AiPicker(ai, settings.aiVariant, model::chooseAi) }
            audioOptions(settings, model::updateSettings)
        }
    }
}
