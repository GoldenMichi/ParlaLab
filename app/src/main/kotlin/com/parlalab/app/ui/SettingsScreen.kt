package com.parlalab.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.parlalab.app.AppContainer
import com.parlalab.app.chat.AiState
import com.parlalab.app.chat.AiStatus
import com.parlalab.app.chat.AiVariant
import com.parlalab.app.data.AppSettings
import com.parlalab.app.data.RecognizerEngine
import com.parlalab.app.speech.NativeWhisper
import com.parlalab.app.ui.chat.AiPicker
import com.parlalab.app.ui.common.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class SettingsViewModel(private val container: AppContainer) : ViewModel() {
    val settings: StateFlow<AppSettings> = container.settings.settings
    fun update(change: (AppSettings) -> AppSettings) = container.settings.update(change)

    /** Carga el motor ya, para que el próximo intento no espere. */
    fun choose(engine: RecognizerEngine) {
        update { it.copy(recognizer = engine) }
        container.appScope.launch { runCatching { container.models.warmUp(engine) } }
    }

    private val _ai = MutableStateFlow(container.ai.state())
    val ai: StateFlow<AiState> = _ai.asStateFlow()

    /** Al volver a la pantalla, por si se acaba de instalar otra IA. */
    fun refreshAi() { _ai.value = container.ai.state() }
    fun chooseAi(variant: AiVariant) { update { it.copy(aiVariant = variant) }; refreshAi() }
}

@Composable
fun SettingsScreen(model: SettingsViewModel, onBack: () -> Unit) {
    val s by model.settings.collectAsStateWithLifecycle()
    val ai by model.ai.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { model.refreshAi() }
    val context = LocalContext.current
    var licences by remember { mutableStateOf<String?>(null) }

    Screen("Ajustes", onBack) { padding ->
        FormList(padding) {
            item {
                SectionTitle("Para aceptar una respuesta")
                Threshold("Pronunciación mínima", s.thresholds.pronunciation) { v -> model.update { it.copy(thresholds = it.thresholds.copy(pronunciation = v)) } }
                Threshold("Coincidencia del texto (Roleplay)", s.thresholds.textMatch) { v -> model.update { it.copy(thresholds = it.thresholds.copy(textMatch = v)) } }
                Threshold("Similitud de significado (preguntas)", s.thresholds.semantic) { v -> model.update { it.copy(thresholds = it.thresholds.copy(semantic = v)) } }
                SwitchRow(
                    "Exigir pronunciación en las preguntas", s.thresholds.pronunciationRequiredInQa,
                    { v -> model.update { it.copy(thresholds = it.thresholds.copy(pronunciationRequiredInQa = v)) } },
                    detail = "Si lo apagas, basta con que el significado sea correcto."
                )
            }
            item {
                SectionTitle("Reconocimiento de voz")
                if (NativeWhisper.isSupported()) RadioChoices(
                    listOf(
                        Choice(RecognizerEngine.WHISPER, "Whisper Small", "Entiende mejor. Tarda más y gasta más batería"),
                        Choice(RecognizerEngine.VOSK, "Vosk", "Más rápido. Recomendado en teléfonos sencillos")
                    ), s.recognizer
                ) { v -> model.choose(v) } else Hint("Este teléfono usa Vosk. Whisper necesita un procesador de 64 bits.")
            }
            if (ai.status == AiStatus.READY) item { AiPicker(ai, s.aiVariant, model::chooseAi) }
            item {
                SectionTitle("Silencio para terminar de grabar")
                RadioChoices(listOf(Choice(1_200, "Corto (1.2 s)"), Choice(1_800, "Normal (1.8 s)"), Choice(3_000, "Largo (3 s)", "Si necesitas pausas para pensar")), s.silenceMs) { v -> model.update { it.copy(silenceMs = v) } }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionTitle("Voces")
                    Hint("La app usa las voces en inglés instaladas en el teléfono. Con más voces, los personajes se distinguen mejor.")
                    OutlinedButton(onClick = { openVoiceInstaller(context) }) { Text("Instalar más voces") }
                }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionTitle("Privacidad y software libre")
                    Hint("Todo se procesa en este teléfono. La app no tiene permiso de internet: tus grabaciones no salen de aquí.")
                    TextButton(onClick = { licences = context.assets.open("licenses.txt").bufferedReader().use { it.readText() } }) { Text("Ver licencias") }
                }
            }
        }
    }
    licences?.let { text ->
        AlertDialog(
            onDismissRequest = { licences = null }, title = { Text("Licencias") },
            text = { Text(text, Modifier.verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodySmall) },
            confirmButton = { TextButton(onClick = { licences = null }) { Text("Cerrar") } }
        )
    }
}

@Composable
private fun Threshold(label: String, value: Int, onChange: (Int) -> Unit) = Column {
    Row { Text(label, Modifier.weight(1f)); Text("$value") }
    Slider(value = value.toFloat(), onValueChange = { onChange((it / 5).roundToInt() * 5) }, valueRange = 30f..100f, steps = 13)
}
