package com.parlalab.app.ui.practice

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.parlalab.app.AppContainer
import com.parlalab.app.ui.common.*
import com.parlalab.app.ui.meaning
import com.parlalab.core.chat.SentenceWriter
import com.parlalab.core.practice.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

class QuickViewModel(private val container: AppContainer) : PracticeViewModel<QuickDialogueController>(container) {
    override val controller = container.quickToStart?.let {
        val writer = SentenceWriter({ container.ai.chat() }) { word -> container.models.meanings().bases(word) }
        QuickDialogueController(it, writer, viewModelScope, container.speech, container.progress, container.practiceSettings(autoAdvance = false))
    }
    /** De 0 a 1 mientras se abre la IA; null cuando ya está lista. */
    val loading: Flow<Float?> = flow { while (true) { emit(container.ai.loading); delay(200) } }.distinctUntilChanged()

    init {
        container.quickToStart = null
        container.ai.enter()
        controller?.start()
    }

    override fun onCleared() {
        super.onCleared()
        container.appScope.launch { container.ai.leave() }
    }
}

@Composable
fun QuickPracticeScreen(model: QuickViewModel, drill: DrillViewModel, onExit: () -> Unit) {
    val controller = model.controller ?: return Expired(onExit)
    val view by controller.view.collectAsStateWithLifecycle()
    val limits = controller.settings.thresholds
    val byVoice = controller.config.spokenByUser

    PracticeScaffold(
        controller.config.title, model, controller, view, drill, onExit, repeatLabel = "Escuchar", canHearReference = false,
        options = ResultOptions(
            showRecognized = true, minimum = "Para continuar: coincidencia de ${limits.textMatch} o más" + if (byVoice) " y pronunciación de ${limits.pronunciation} o más." else "."
        ),
        main = { SentenceCard(model, controller, view) }
    )
}

@Composable
private fun SentenceCard(model: QuickViewModel, controller: QuickDialogueController, view: PracticeView) {
    val sentences by controller.sentences.collectAsStateWithLifecycle()
    val config = controller.config
    val sentence = sentences.getOrNull(view.index)
    var revealed by rememberSaveable(view.index) { mutableStateOf(false) }
    // Por audio, el texto aparece con el resultado: antes sería leer, no escuchar.
    val visible = !config.spokenByAi || revealed || view.feedback != null
    val color = meaning.characters[1]
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Panel(color = color.copy(alpha = .12f)) {
            Text("Palabra ${view.index + 1} de ${view.total}", color = color, style = MaterialTheme.typography.labelLarge)
            Text(config.words[view.index], color = color, style = MaterialTheme.typography.headlineMedium)
        }
        Panel {
            Text("Oración de la IA", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            when {
                sentence == null -> {
                    val loading by model.loading.collectAsStateWithLifecycle(null)
                    if (view.problem == null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Hint(loading?.let { "Abriendo la IA… ${(it * 100).toInt()} %" } ?: "Escribiendo…")
                    } else Hint("Sin oración todavía.")
                }
                visible -> Text(spokenText(sentence, view.spoken, color), style = MaterialTheme.typography.headlineSmall)
                else -> {
                    Hint(if (config.spokenByUser) "Escucha la oración y repítela." else "Escucha la oración y escríbela.")
                    TextButton(onClick = { revealed = true }) { Text("Mostrar texto") }
                }
            }
        }
    }
}
