package com.parlalab.app.ui.setup

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.parlalab.app.AppContainer
import com.parlalab.app.data.AppSettings
import com.parlalab.app.data.MaterialEntity
import com.parlalab.core.model.*
import com.parlalab.core.parser.*
import com.parlalab.core.practice.QaConfig
import com.parlalab.core.practice.RoleplayConfig
import com.parlalab.core.speech.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** [draft] es el contenido ya estructurado que el usuario revisa; null mientras escribe el texto. */
data class SetupState<T>(
    val text: String = "",
    val draft: T? = null,
    val issues: List<ParseIssue> = emptyList(),
    val busy: Boolean = false,
    val message: String? = null,
    val savedId: Long? = null
) {
    val canStart: Boolean get() = draft != null && issues.none { it.blocking }
}

/** Ingreso, análisis y revisión: igual en los dos módulos, cambia el tipo de contenido. */
abstract class SetupViewModel<T : Any>(protected val container: AppContainer, private val mode: PracticeMode) : ViewModel() {

    protected val _state = MutableStateFlow(SetupState<T>())
    val state: StateFlow<SetupState<T>> = _state.asStateFlow()
    val settings: StateFlow<AppSettings> = container.settings.settings
    val materials: StateFlow<List<MaterialEntity>> =
        container.progress.materials(mode).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private var preview: Job? = null
    /** Voces instaladas para el acento elegido; null mientras se consultan. */
    private val _installed = MutableStateFlow<List<Voice>?>(null)
    val installed: StateFlow<List<Voice>?> = _installed.asStateFlow()

    init {
        viewModelScope.launch {
            container.settings.settings.map { it.accent }.distinctUntilChanged().collectLatest { accent -> loadVoices(accent) }
        }
    }

    /** También al volver de los ajustes del teléfono, por si se instalaron voces. */
    fun refreshVoices() {
        if (_installed.value?.isEmpty() != true) return
        container.tts.reload()
        viewModelScope.launch { loadVoices(settings.value.accent) }
    }

    private suspend fun loadVoices(accent: Accent) {
        _installed.value = null
        _installed.value = try { container.tts.installed(accent) } catch (e: PracticeException) { emptyList() }
    }

    protected abstract fun parse(text: String): Pair<T, List<ParseIssue>>
    protected abstract fun validate(draft: T): List<ParseIssue>
    protected abstract fun format(draft: T): String
    protected abstract fun titleOf(draft: T): String
    protected open fun onDraft(draft: T) = Unit

    fun setText(text: String) = _state.update { it.copy(text = text, message = null) }
    fun updateSettings(change: (AppSettings) -> AppSettings) = container.settings.update(change)

    fun analyze() {
        val (draft, issues) = parse(_state.value.text)
        show(draft, issues)
    }

    private fun show(draft: T, issues: List<ParseIssue>) {
        onDraft(draft)
        _state.update { it.copy(draft = draft, issues = issues, busy = false) }
    }

    fun edit(change: (T) -> T) = _state.update { s ->
        val draft = s.draft?.let(change) ?: return@update s
        onDraft(draft)
        s.copy(draft = draft, issues = validate(draft))
    }

    fun backToText() = _state.update { s -> s.copy(text = s.draft?.let(::format) ?: s.text, draft = null, issues = emptyList(), message = null) }

    fun import(context: Context, uri: Uri) {
        _state.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)!!.use { input ->
                        val bytes = input.readBytes()
                        require(bytes.size <= DocumentText.MAX_BYTES) { "El archivo es demasiado grande (máximo 2 MB)." }
                        DocumentText.extract(bytes)
                    }
                }
            }
            _state.update { s ->
                result.fold(
                    onSuccess = { s.copy(text = it, busy = false, savedId = null, message = if (it.isBlank()) "El archivo no tiene texto." else null) },
                    onFailure = { s.copy(busy = false, message = (it as? IllegalArgumentException)?.message ?: "No se pudo leer el archivo.") }
                )
            }
        }
    }

    fun open(material: MaterialEntity) {
        val (draft, issues) = parse(material.text)
        onDraft(draft)
        _state.value = SetupState(text = material.text, draft = draft, issues = issues, savedId = material.id)
    }

    fun delete(material: MaterialEntity) {
        viewModelScope.launch { container.progress.deleteMaterial(material.id) }
        _state.update { if (it.savedId == material.id) it.copy(savedId = null) else it }
    }

    /** Se guarda al empezar, para poder repetir la práctica otro día. */
    protected fun save(draft: T) {
        container.appScope.launch {
            val id = container.progress.saveMaterial(_state.value.savedId, mode, titleOf(draft), format(draft))
            _state.update { it.copy(savedId = id) }
            onSaved(id)
        }
    }

    protected open fun onSaved(id: Long) = Unit

    fun previewVoice(voice: Voice) {
        preview?.cancel()
        preview = viewModelScope.launch {
            try {
                container.speech.tts.speak("Hello! This is how I sound.", voice, settings.value.speed)
            } catch (e: PracticeException) {
                _state.update { it.copy(message = e.detail ?: "No se pudo reproducir la voz.") }
            }
        }
    }

    fun stopPreview() { preview?.cancel() }
}

class RoleplaySetupViewModel(container: AppContainer) : SetupViewModel<Dialogue>(container, PracticeMode.ROLEPLAY) {
    private val _character = MutableStateFlow<String?>(null)
    val character: StateFlow<String?> = _character.asStateFlow()
    private val chosen = MutableStateFlow<Map<String, Voice>>(emptyMap())

    /** Voces automáticas, distintas por personaje, con los cambios que haga el usuario. */
    val voices: StateFlow<Map<String, Voice>> = combine(state, installed, chosen) { s, available, mine ->
        VoiceCasting.assign(s.draft?.characters.orEmpty(), available.orEmpty()).mapValues { (name, automatic) ->
            mine[name]?.takeIf { it.accent == automatic.accent } ?: automatic
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    override fun parse(text: String) = DialogueParser.parse(text).let { it.dialogue to it.issues }
    override fun validate(draft: Dialogue) = DialogueParser.validate(draft)
    override fun format(draft: Dialogue) = DialogueParser.format(draft)
    override fun titleOf(draft: Dialogue) = draft.title
    override fun onDraft(draft: Dialogue) { if (_character.value !in draft.characters) _character.value = null }

    fun choose(name: String) { _character.value = name }
    fun setVoice(name: String, voice: Voice) = chosen.update { it + (name to voice) }

    fun start(): Boolean {
        val draft = _state.value.draft ?: return false
        val me = _character.value ?: return false
        if (!_state.value.canStart || voices.value.isEmpty()) return false
        stopPreview()
        save(draft)
        val s = settings.value
        container.roleplayToStart = RoleplayConfig(draft, me, voices.value, s.roleplayAid, s.playReferenceFirst, s.showTranscript)
        return true
    }
}

class QaSetupViewModel(container: AppContainer) : SetupViewModel<QaSet>(container, PracticeMode.QUESTION_ANSWER) {
    private val chosen = MutableStateFlow<Voice?>(null)

    init {
        viewModelScope.launch { container.qaEdited.filterNotNull().collect { set -> _state.update { if (it.draft == null) it else it.copy(draft = set) } } }
    }

    override fun onSaved(id: Long) { container.qaMaterialId = id }

    val voice: StateFlow<Voice?> = combine(installed, chosen) { available, mine ->
        available.orEmpty().let { list -> mine?.takeIf { it in list } ?: list.firstOrNull() }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    override fun parse(text: String) = QaParser.parse(text).let { it.set to it.issues }
    override fun validate(draft: QaSet) = QaParser.validate(draft)
    override fun format(draft: QaSet) = QaParser.format(draft)
    override fun titleOf(draft: QaSet) = draft.topic

    fun setVoice(voice: Voice) { chosen.value = voice }

    fun start(): Boolean {
        val draft = _state.value.draft ?: return false
        val question = voice.value ?: return false
        if (!_state.value.canStart) return false
        stopPreview()
        container.qaEdited.value = null
        val clean = draft.copy(items = draft.items.map { q -> q.copy(answers = q.answers.map { it.trim() }.filter { it.isNotEmpty() }) })
        save(clean)
        val s = settings.value
        val answer = VoiceCasting.forCast(installed.value.orEmpty(), 2).first { it != question }
        container.qaToStart = QaConfig(clean, question, answer, s.questionDisplay, s.answerDisplay)
        return true
    }
}
