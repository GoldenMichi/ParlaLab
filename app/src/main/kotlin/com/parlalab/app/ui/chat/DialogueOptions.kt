package com.parlalab.app.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.parlalab.app.AppContainer
import com.parlalab.app.chat.AiState
import com.parlalab.app.chat.AiStatus
import com.parlalab.app.chat.AiVariant
import com.parlalab.app.data.AppSettings
import com.parlalab.app.ui.common.*
import com.parlalab.core.chat.ChatModel
import com.parlalab.core.chat.TenseChoice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Base de las pantallas que preparan un diálogo con la IA: la abre mientras se eligen las opciones, para que al empezar esté lista. */
abstract class AiSetupViewModel(protected val container: AppContainer) : ViewModel() {
    val settings: StateFlow<AppSettings> = container.settings.settings
    private val _ai = MutableStateFlow(container.ai.state())
    val ai: StateFlow<AiState> = _ai.asStateFlow()

    init { container.ai.enter() }

    override fun onCleared() { container.appScope.launch { container.ai.leave() } }

    /** Al volver a la pantalla, por si se acaba de instalar la IA. */
    fun refresh() {
        _ai.value = container.ai.state()
        if (_ai.value.status == AiStatus.READY) viewModelScope.launch {
            try { warmUp(container.ai.chat()) } catch (e: CancellationException) { throw e } catch (e: Exception) { /* Se avisará al conversar */ }
        }
    }

    /** Lo que se puede adelantar con la IA ya abierta. */
    protected open suspend fun warmUp(chat: ChatModel) = Unit

    fun chooseAi(variant: AiVariant) { updateSettings { it.copy(aiVariant = variant) }; refresh() }
    fun updateSettings(change: (AppSettings) -> AppSettings) = container.settings.update(change)
}

/** Texto o Audio, para la IA o para el usuario. */
@Composable
fun TextOrAudio(title: String, audio: Boolean, textDetail: String, audioDetail: String, onChange: (Boolean) -> Unit) = Column {
    SectionTitle(title)
    RadioChoices(listOf(Choice(false, "Texto", textDetail), Choice(true, "Audio", audioDetail)), audio, onChange)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TensePicker(choice: TenseChoice, onChange: (TenseChoice) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    var open by remember { mutableStateOf(false) }
    SectionTitle("Tiempo gramatical")
    ExposedDropdownMenuBox(expanded = open, onExpandedChange = { open = it }) {
        OutlinedTextField(
            choice.label, {}, Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable), readOnly = true, label = { Text("Tiempo de las preguntas") },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = open) }
        )
        ExposedDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            TenseChoice.options.forEach { option ->
                DropdownMenuItem(
                    text = { Column { Text(option.label, fontWeight = if (option == choice) FontWeight.Bold else null); Hint(option.tense?.let { "${it.spanish} · ${it.form}" } ?: if (option == TenseChoice.ALL) "Los 12 tiempos, uno en cada pregunta" else "Conversación libre, sin un tiempo fijo") } },
                    onClick = { open = false; onChange(option) }
                )
            }
        }
    }
    Hint(choice.tense?.let { "${it.spanish}: ${it.form}\nEjemplo: ${it.example}" } ?: if (choice == TenseChoice.ALL) "Cada pregunta irá en un tiempo distinto, hasta recorrer los 12. Arriba del chat verás cuál toca."
        else "La conversación será libre: la IA usará el tiempo que pida cada pregunta.")
}
