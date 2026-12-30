package com.parlalab.app.ui.chat

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.parlalab.app.R
import com.parlalab.app.chat.AiStatus
import com.parlalab.app.chat.LocalAi
import com.parlalab.app.ui.common.*
import com.parlalab.app.ui.setup.audioOptions

private val SUGGESTIONS = listOf("Viajes", "Comida", "Mi trabajo", "Entrevista laboral", "Películas y series", "Deportes", "Mi ciudad")

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatSetupScreen(model: ChatSetupViewModel, onBack: () -> Unit, onOpen: (Long) -> Unit) {
    val status by model.status.collectAsStateWithLifecycle()
    val settings by model.settings.collectAsStateWithLifecycle()
    val chats by model.chats.collectAsStateWithLifecycle()
    var topic by rememberSaveable { mutableStateOf("") }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { model.refresh() }

    Screen(
        "Conversación con IA", onBack,
        bottomBar = {
            if (status == AiStatus.READY) Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Button(
                    onClick = { model.create(topic, onOpen) }, enabled = topic.isNotBlank(),
                    modifier = Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(16.dp)
                ) { Text(if (topic.isBlank()) "Elige un tema" else "Empezar conversación") }
            }
        }
    ) { padding ->
        FormList(padding) {
            if (status != AiStatus.READY) {
                item { InstallAi(status, model.suggestsFull) }
                return@FormList
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionTitle("¿De qué quieres hablar?")
                    OutlinedTextField(
                        topic, { topic = it.take(120) }, Modifier.fillMaxWidth(), label = { Text("Tema") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences)
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SUGGESTIONS.forEach { option -> FilterChip(selected = topic == option, onClick = { topic = option }, label = { Text(option) }) }
                    }
                }
            }
            item {
                SectionTitle("¿Cómo quieres responder?")
                RadioChoices(
                    listOf(
                        Choice(true, "Por voz", "Hablas, revisas lo que se entendió y lo envías"),
                        Choice(false, "Por texto", "Escribes tus mensajes")
                    ), settings.chatVoice
                ) { v -> model.updateSettings { it.copy(chatVoice = v) } }
                if (settings.chatVoice) SwitchRow("Leer en voz alta las respuestas", settings.chatReadsAnswers, { v -> model.updateSettings { it.copy(chatReadsAnswers = v) } })
            }
            if (chats.isNotEmpty()) item { SectionTitle("Continuar una conversación") }
            items(chats, key = { it.id }) { chat ->
                Surface(onClick = { onOpen(chat.id) }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                    Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(chat.topic, Modifier.weight(1f))
                        IconButton(onClick = { model.delete(chat) }) { AppIcon(R.drawable.ic_delete, "Borrar ${chat.topic}") }
                    }
                }
            }
            audioOptions(settings, model::updateSettings)
        }
    }
}

@Composable
private fun InstallAi(status: AiStatus, suggestsFull: Boolean) = Panel {
    val context = LocalContext.current
    if (status == AiStatus.UNSUPPORTED) {
        Text("Este teléfono no es compatible", style = MaterialTheme.typography.titleMedium)
        Text("La IA necesita un procesador de 64 bits. Roleplay y Question & Answer funcionan igual.")
        return@Panel
    }
    Text("Falta instalar la IA", style = MaterialTheme.typography.titleMedium)
    Text("Es gratis y se instala una sola vez, como una app aparte. Después funciona sin internet y tus conversaciones no salen del teléfono.")
    val full: @Composable (Boolean) -> Unit = { main -> Download("IA completa (1.3 GB)", main) { openLink(context, LocalAi.FULL_URL) } }
    val light: @Composable (Boolean) -> Unit = { main -> Download("IA ligera (0.6 GB)", main) { openLink(context, LocalAi.LIGHT_URL) } }
    if (suggestsFull) {
        full(true); light(false)
        Hint("Tu teléfono tiene memoria para la completa, que conversa mejor. La ligera responde antes.")
    } else {
        light(true); full(false)
        Hint("Para la memoria de tu teléfono conviene la ligera. La completa conversa mejor, pero necesita 6 GB.")
    }
    Hint("Se abrirá el navegador. Usa wifi, instala el archivo descargado y vuelve aquí.")
}

@Composable
private fun Download(label: String, main: Boolean, onClick: () -> Unit) =
    if (main) Button(onClick, Modifier.fillMaxWidth()) { Text(label) } else OutlinedButton(onClick, Modifier.fillMaxWidth()) { Text(label) }

private fun openLink(context: Context, url: String) {
    try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (e: ActivityNotFoundException) { /* Sin navegador no hay cómo descargar */ }
}
