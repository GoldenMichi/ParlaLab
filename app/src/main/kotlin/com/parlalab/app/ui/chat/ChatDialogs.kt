package com.parlalab.app.ui.chat

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.parlalab.app.R
import com.parlalab.app.chat.AnkiDroid
import com.parlalab.app.ui.common.*
import com.parlalab.core.chat.ChatController
import com.parlalab.core.chat.ChatView

@Composable
fun MeaningDialog(model: ChatViewModel, chat: ChatController, view: ChatView) {
    val state = model.meaning.collectAsStateWithLifecycle().value ?: return
    AlertDialog(
        onDismissRequest = model::closeMeaning,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(state.text, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, maxLines = 4, overflow = TextOverflow.Ellipsis)
                IconButton(onClick = { if (view.playing != null) chat.stopPlaying() else chat.playText(state.text) }) {
                    if (view.playing != null) AppIcon(R.drawable.ic_pause, "Detener") else AppIcon(R.drawable.ic_volume, "Reproducir selección")
                }
            }
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val found = state.meaning
                when {
                    state.failed -> Text("No se pudo buscar el significado.")
                    found == null -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    else -> {
                        found.entries.forEach { entry ->
                            Column {
                                Text(entry.translations.joinToString(", "), color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                                Hint(listOfNotNull(entry.kind.ifEmpty { null }, entry.sense).joinToString(" · "))
                            }
                        }
                        found.translation?.let { Text(it, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold) }
                        found.phraseMeaning?.let { translated ->
                            HorizontalDivider()
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("En esta oración", style = MaterialTheme.typography.labelLarge)
                                Text(found.phrase.orEmpty())
                                Text(translated, color = MaterialTheme.colorScheme.onSurface)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { model.makeCard(state.text, state.sentence) }) { Text("Agregar a Anki") } },
        dismissButton = { TextButton(onClick = model::closeMeaning) { Text("Cerrar") } }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CardDialog(model: ChatViewModel) {
    val card = model.card.collectAsStateWithLifecycle().value ?: return
    var denied by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> denied = !granted; model.checkAnki() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { if (card.step == CardState.Step.NOT_INSTALLED) model.checkAnki() }

    if (card.step == CardState.Step.SAVED) return AlertDialog(
        onDismissRequest = model::closeCard, title = { Text("Tarjeta agregada") }, text = { Text("«${card.front}» está en el mazo ${card.deck?.name} de AnkiDroid.") },
        confirmButton = { TextButton(onClick = model::closeCard) { Text("Listo") } }
    )
    AlertDialog(
        onDismissRequest = model::closeCard,
        title = { Text("Nueva tarjeta de Anki") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(card.front, { model.editCard(it, card.back) }, Modifier.fillMaxWidth(), label = { Text("Anverso") }, maxLines = 4)
                OutlinedTextField(card.back, { model.editCard(card.front, it) }, Modifier.fillMaxWidth(), label = { Text("Reverso") }, maxLines = 8)
                when (card.step) {
                    CardState.Step.LOADING, CardState.Step.SAVING -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    CardState.Step.NOT_INSTALLED -> Text("AnkiDroid no está instalado. Es gratis: instálalo, ábrelo una vez y vuelve aquí.")
                    CardState.Step.NEEDS_PERMISSION -> Text(
                        if (denied) "Sin permiso también puedes agregarla: se abrirá el editor de AnkiDroid con la tarjeta escrita."
                        else "Para guardarla desde aquí, ParlaLab necesita permiso para usar tus mazos."
                    )
                    else -> DeckPicker(card, model)
                }
                card.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            when {
                card.step == CardState.Step.NOT_INSTALLED -> TextButton(onClick = model::installAnki) { Text("Instalar AnkiDroid") }
                card.step == CardState.Step.NEEDS_PERMISSION && !denied -> TextButton(onClick = { ask.launch(AnkiDroid.PERMISSION) }) { Text("Dar permiso") }
                card.step == CardState.Step.NEEDS_PERMISSION || card.error != null -> TextButton(onClick = model::openAnkiEditor) { Text("Abrir editor") }
                else -> TextButton(onClick = model::saveCard, enabled = card.step == CardState.Step.READY && card.deck != null && card.front.isNotBlank()) { Text("Agregar") }
            }
        },
        dismissButton = { TextButton(onClick = model::closeCard) { Text("Cancelar") } }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DeckPicker(card: CardState, model: ChatViewModel) {
    if (card.decks.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, Modifier.fillMaxWidth()) { Text("Mazo: ${card.deck?.name.orEmpty()}", maxLines = 1, overflow = TextOverflow.Ellipsis) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            card.decks.forEach { deck -> DropdownMenuItem(text = { Text(deck.name) }, onClick = { open = false; model.chooseDeck(deck) }) }
        }
    }
}
