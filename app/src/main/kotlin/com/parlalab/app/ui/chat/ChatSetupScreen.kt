package com.parlalab.app.ui.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.parlalab.app.R
import com.parlalab.app.chat.AiState
import com.parlalab.app.chat.AiStatus
import com.parlalab.app.chat.AiVariant
import com.parlalab.app.ui.common.*
import com.parlalab.app.ui.setup.audioOptions
import com.parlalab.core.chat.ChatPrompt
import com.parlalab.core.chat.TenseChoice

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatSetupScreen(model: ChatSetupViewModel, onBack: () -> Unit, onOpen: (Long) -> Unit) {
    val ai by model.ai.collectAsStateWithLifecycle()
    val settings by model.settings.collectAsStateWithLifecycle()
    val chats by model.chats.collectAsStateWithLifecycle()
    var topic by rememberSaveable { mutableStateOf("") }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { model.refresh() }

    Screen(
        "Conversación con IA", onBack,
        bottomBar = {
            if (ai.status == AiStatus.READY) Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Button(
                    onClick = { model.create(topic, onOpen) }, enabled = topic.isNotBlank(),
                    modifier = Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(16.dp)
                ) { Text(if (topic.isBlank()) "Escribe un tema" else "Empezar conversación") }
            }
        }
    ) { padding ->
        FormList(padding) {
            if (ai.status != AiStatus.READY) {
                item { InstallAi(ai) }
                return@FormList
            }
            item {
                TextOrAudio("Diálogo de la IA", settings.chatAiVoice, "Lees sus mensajes, como en una app de mensajería", "Escuchas sus mensajes; puedes ver el texto si lo necesitas") { v ->
                    model.updateSettings { it.copy(chatAiVoice = v) }
                }
            }
            item {
                TextOrAudio("Diálogo del usuario", settings.chatVoice, "Escribes; si hay errores gramaticales, puedes corregirlos antes de enviar", "Hablas; si hay errores gramaticales, puedes repetir antes de enviar") { v -> model.updateSettings { it.copy(chatVoice = v) } }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionTitle("Tema")
                    OutlinedTextField(
                        topic, { topic = it.take(120) }, Modifier.fillMaxWidth(), label = { Text("¿De qué quieres hablar?") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences)
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ChatPrompt.suggestions.keys.forEach { option -> FilterChip(selected = topic == option, onClick = { topic = option }, label = { Text(option) }) }
                    }
                }
            }
            item { TensePicker(settings.chatTense) { v -> model.updateSettings { it.copy(chatTense = v) } } }
            item { AiPicker(ai, settings.aiVariant, model::chooseAi) }
            audioOptions(settings, model::updateSettings)
            if (chats.isNotEmpty()) item { SectionTitle("Continuar una conversación") }
            items(chats, key = { it.id }) { chat ->
                Surface(onClick = { onOpen(chat.id) }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                    Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(chat.topic)
                            TenseChoice.of(chat.tense)?.takeIf { it != TenseChoice.NONE }?.let { Hint(if (it == TenseChoice.ALL) "Todos los tiempos" else it.label) }
                        }
                        IconButton(onClick = { model.delete(chat) }) { AppIcon(R.drawable.ic_delete, "Borrar ${chat.topic}") }
                    }
                }
            }
        }
    }
}

@Composable
internal fun InstallAi(state: AiState) = Panel {
    if (state.status == AiStatus.UNSUPPORTED) {
        Text("Este teléfono no es compatible", style = MaterialTheme.typography.titleMedium)
        Text("La IA necesita un procesador de 64 bits. Roleplay y Question & Answer funcionan igual.")
        return@Panel
    }
    Text("Falta instalar la IA", style = MaterialTheme.typography.titleMedium)
    Text("Es gratis y se instala una sola vez, como una app aparte. Después funciona sin internet y tus conversaciones no salen del teléfono.")
    if (state.suggestsFull) {
        DownloadAi(AiVariant.FULL, main = true); DownloadAi(AiVariant.LIGHT, main = false)
        Hint("Tu teléfono tiene memoria para la completa, que conversa mejor. La ligera responde antes. Puedes instalar las dos y cambiar cuando quieras.")
    } else {
        DownloadAi(AiVariant.LIGHT, main = true); DownloadAi(AiVariant.FULL, main = false)
        Hint("Para la memoria de tu teléfono conviene la ligera. La completa conversa mejor, pero necesita 6 GB. Puedes instalar las dos y cambiar cuando quieras.")
    }
    Hint("Se abrirá el navegador. Usa wifi, instala el archivo descargado y vuelve aquí.")
}
