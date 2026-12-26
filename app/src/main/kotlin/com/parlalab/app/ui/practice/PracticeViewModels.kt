package com.parlalab.app.ui.practice

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.parlalab.app.AppContainer
import com.parlalab.core.model.Accent
import com.parlalab.core.model.PracticeMode
import com.parlalab.core.model.Speed
import com.parlalab.core.model.WordResult
import com.parlalab.core.parser.QaParser
import com.parlalab.core.practice.*
import com.parlalab.core.speech.PracticeException
import com.parlalab.core.speech.Problem
import com.parlalab.core.speech.Voice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Mantiene viva la práctica al girar la pantalla y guarda la sesión al salir. */
abstract class PracticeViewModel<C : PracticeController<*>>(private val container: AppContainer) : ViewModel() {
    /** null si Android cerró la app y ya no hay práctica preparada. */
    abstract val controller: C?

    private val _speed = MutableStateFlow(container.settings.settings.value.speed)
    val speed: StateFlow<Speed> = _speed.asStateFlow()

    fun changeSpeed(speed: Speed) {
        _speed.value = speed
        controller?.changeSpeed(speed)
        container.settings.update { it.copy(speed = speed) }
    }

    override fun onCleared() {
        val current = controller ?: return
        container.appScope.launch { current.close() }
    }
}

class RoleplayViewModel(container: AppContainer) : PracticeViewModel<RoleplayController>(container) {
    override val controller = container.roleplayToStart?.let {
        RoleplayController(it, viewModelScope, container.speech, container.progress, container.practiceSettings(container.settings.settings.value.roleplayAutoAdvance))
    }
    init { container.roleplayToStart = null; controller?.start() }
}

class QaViewModel(private val container: AppContainer) : PracticeViewModel<QaController>(container) {
    override val controller = container.qaToStart?.let {
        QaController(it, viewModelScope, container.speech, container.progress, container.practiceSettings(container.settings.settings.value.qaAutoAdvance))
    }
    private var set = controller?.config?.set
    init { container.qaToStart = null; controller?.start() }

    /** Agrega lo que dijo el usuario como respuesta válida, también en el material guardado. */
    fun acceptAlternative() {
        val current = set ?: return
        val index = controller?.view?.value?.index ?: return
        val said = controller.acceptAsAlternative() ?: return
        val updated = current.copy(items = current.items.mapIndexed { i, item -> if (i == index) item.copy(answers = item.answers + said) else item })
        set = updated
        container.qaEdited.value = updated
        val id = container.qaMaterialId ?: return
        container.appScope.launch { container.progress.saveMaterial(id, PracticeMode.QUESTION_ANSWER, updated.topic, QaParser.format(updated)) }
    }
}

data class DrillState(
    val word: String = "",
    val recording: Boolean = false,
    val evaluating: Boolean = false,
    val level: Float = 0f,
    val result: WordResult? = null,
    val overall: Int? = null,
    val audioPath: String? = null,
    val problem: Problem? = null,
    val detail: String? = null
) { val busy: Boolean get() = recording || evaluating }

/** Práctica de una sola palabra, desde el resultado o desde las estadísticas. */
class DrillViewModel(private val container: AppContainer) : ViewModel() {
    private val drill = WordDrill(container.speech)
    private val _state = MutableStateFlow(DrillState())
    val state: StateFlow<DrillState> = _state.asStateFlow()
    private val accent: Accent get() = container.settings.settings.value.accent
    private var job: Job? = null

    /** [initial] es el resultado de la práctica que trajo al usuario hasta aquí, si lo hay. */
    fun open(word: String, initial: WordResult?, audioPath: String?) {
        job?.cancel()
        _state.value = DrillState(word = word, result = initial, overall = initial?.score, audioPath = audioPath)
    }

    fun listen(speed: Speed) = run {
        val voice = container.tts.installed(accent).firstOrNull() ?: Voice("", "", accent)
        container.speech.tts.speak(_state.value.word, voice, speed)
    }

    fun listenMine() {
        val s = _state.value
        val path = s.audioPath ?: return
        val word = s.result
        run {
            if (word == null || word.durationMs == 0L) container.speech.clips.play(path)
            else container.speech.clips.play(path, (word.startMs - 80).coerceAtLeast(0), word.durationMs + 160)
        }
    }

    fun record() = run {
        _state.update { it.copy(recording = true) }
        val attempt = drill.attempt(_state.value.word, accent) { level ->
            _state.update { it.copy(level = level) }
        }
        _state.update {
            it.copy(result = attempt.result.words.firstOrNull { w -> w.word.equals(it.word, true) } ?: attempt.result.words.first(), overall = attempt.result.accuracy, audioPath = attempt.recording.path)
        }
    }

    fun finishSpeaking() {
        container.speech.recorder.finish()
        _state.update { if (it.recording) it.copy(recording = false, evaluating = true) else it }
    }

    fun close() { job?.cancel() }

    private fun run(block: suspend () -> Unit) {
        val previous = job
        previous?.cancel()
        job = viewModelScope.launch {
            previous?.join()
            _state.update { it.copy(problem = null, detail = null) }
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: PracticeException) {
                _state.update { it.copy(problem = e.problem, detail = e.detail) }
            } finally {
                _state.update { it.copy(recording = false, evaluating = false, level = 0f) }
            }
        }
    }
}
