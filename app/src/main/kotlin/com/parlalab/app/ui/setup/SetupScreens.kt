package com.parlalab.app.ui.setup

import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.parlalab.app.R
import com.parlalab.app.data.AppSettings
import com.parlalab.app.data.MaterialEntity
import com.parlalab.app.ui.common.*
import com.parlalab.app.ui.meaning
import com.parlalab.core.model.*
import com.parlalab.core.speech.Voice
import com.parlalab.core.speech.VoiceCasting

private const val ROLEPLAY_EXAMPLE = """Title: At the restaurant

Waiter: Good evening! Welcome to our restaurant. How many people are in your party?
Customer: Good evening! We have a reservation for two.
Waiter: Certainly. Please follow me. Here is your table.
Customer: Thank you. Could we see the menu, please?
Waiter: Of course. Here you are."""

private const val QA_EXAMPLE = """Topic: Daily Routine

Question 1: What time do you usually wake up?
Answer: I usually wake up at seven o'clock in the morning.

Question 2: What do you usually have for breakfast?
Answer: I usually have eggs, bread and a cup of coffee.

Question 3: How do you go to work?
Answer: I usually go to work by bus."""

@Composable
fun RoleplaySetupScreen(model: RoleplaySetupViewModel, onBack: () -> Unit, onStart: () -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    val settings by model.settings.collectAsStateWithLifecycle()
    val character by model.character.collectAsStateWithLifecycle()
    val voices by model.voices.collectAsStateWithLifecycle()
    val installed by model.installed.collectAsStateWithLifecycle()
    val draft = state.draft
    var editing by rememberSaveable { mutableStateOf(false) }

    SetupScaffold(
        title = "Roleplay", model = model, state = state, onBack = onBack, onStart = { if (model.start()) onStart() },
        ready = character != null, notReady = "Elige tu personaje"
    ) {
        if (draft == null) {
            textEntry(
                model, state, ROLEPLAY_EXAMPLE, label = "Diálogo en inglés",
                hint = "Una línea por intervención, con el nombre delante. Por ejemplo, «Waiter: Good evening!»."
            )
            return@SetupScaffold
        }
        item { SectionTitle("¿A quién interpretas?") }
        items(draft.characters, key = { it }) { name ->
            val color = meaning.characters[draft.characters.indexOf(name) % meaning.characters.size]
            CharacterRow(
                name = name, color = color, lines = draft.lines.count { it.character == name }, selected = name == character,
                voice = voices[name], options = VoiceCasting.forCast(installed.orEmpty(), draft.characters.size),
                onSelect = { model.choose(name) }, onVoice = { model.setVoice(name, it); model.previewVoice(it) }
            )
        }
        item {
            SectionTitle("Ayuda visual")
            RadioChoices(
                listOf(
                    Choice(RoleplayTextAid.FULL, "Todo el diálogo", "Para empezar"),
                    Choice(RoleplayTextAid.HIDE_MINE, "Ocultar mis frases", "Dilas de memoria"),
                    Choice(RoleplayTextAid.HIDE_ALL, "Sin subtítulos", "Solo de oído")
                ), settings.roleplayAid
            ) { v -> model.updateSettings { it.copy(roleplayAid = v) } }
            SwitchRow("Oír mi frase antes de grabar", settings.playReferenceFirst, { v -> model.updateSettings { it.copy(playReferenceFirst = v) } })
            SwitchRow("Mostrar lo que entendió la app", settings.showTranscript, { v -> model.updateSettings { it.copy(showTranscript = v) } })
            SwitchRow("Seguir solo tras acertar", settings.roleplayAutoAdvance, { v -> model.updateSettings { it.copy(roleplayAutoAdvance = v) } })
        }
        audioOptions(settings, model::updateSettings)
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle("Diálogo", Modifier.weight(1f))
                TextButton(onClick = { editing = !editing }) { Text(if (editing) "Listo" else "Corregir") }
            }
        }
        if (!editing) items(draft.lines) { line ->
            Column {
                Text(line.character, color = meaning.characters[draft.characters.indexOf(line.character).coerceAtLeast(0) % meaning.characters.size], style = MaterialTheme.typography.labelLarge)
                Text(line.text)
            }
        } else {
            item {
                OutlinedTextField(draft.title, { v -> model.edit { it.copy(title = v) } }, Modifier.fillMaxWidth(), label = { Text("Título") }, singleLine = true)
            }
            itemsIndexed(draft.lines) { i, line ->
                fun change(new: DialogueLine?) = model.edit { d ->
                    d.copy(lines = d.lines.mapIndexedNotNull { j, old -> if (j == i) new else old })
                }
                EditCard("Intervención ${i + 1}", onDelete = { change(null) }) {
                    OutlinedTextField(line.character, { change(line.copy(character = it)) }, Modifier.fillMaxWidth(), label = { Text("Personaje") }, singleLine = true)
                    OutlinedTextField(line.text, { change(line.copy(text = it)) }, Modifier.fillMaxWidth(), label = { Text("Texto") })
                }
            }
            item {
                OutlinedButton(onClick = { model.edit { d -> d.copy(lines = d.lines + DialogueLine(d.characters.firstOrNull() ?: "A", "")) } }) { Text("Añadir intervención") }
            }
        }
    }
}

@Composable
fun QaSetupScreen(model: QaSetupViewModel, onBack: () -> Unit, onStart: () -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    val settings by model.settings.collectAsStateWithLifecycle()
    val voice by model.voice.collectAsStateWithLifecycle()
    val installed by model.installed.collectAsStateWithLifecycle()
    val draft = state.draft

    SetupScaffold(title = "Question & Answer", model = model, state = state, onBack = onBack, onStart = { if (model.start()) onStart() }) {
        if (draft == null) {
            textEntry(model, state, QA_EXAMPLE, label = "Preguntas y respuestas en inglés", hint = "Escribe cada pregunta seguida de su respuesta. También puedes usar «Question 1:» y «Answer:».")
            return@SetupScaffold
        }
        item {
            SectionTitle("Al escuchar la pregunta")
            RadioChoices(
                listOf(
                    Choice(QuestionDisplay.FULL_TEXT, "Texto completo"),
                    Choice(QuestionDisplay.WORD_BY_WORD, "Palabra por palabra", "Aparece al ritmo del audio"),
                    Choice(QuestionDisplay.HIDDEN, "Sin texto", "Solo de oído")
                ), settings.questionDisplay
            ) { v -> model.updateSettings { it.copy(questionDisplay = v) } }
        }
        item {
            SectionTitle("Respuesta de referencia")
            RadioChoices(
                listOf(
                    Choice(AnswerDisplay.FULL_AFTER, "Completa, después de responder"),
                    Choice(AnswerDisplay.WORD_BY_WORD, "Palabra por palabra", "Se lee en voz alta después de responder"),
                    Choice(AnswerDisplay.HIDDEN_UNTIL_END, "Oculta hasta el final")
                ), settings.answerDisplay
            ) { v -> model.updateSettings { it.copy(answerDisplay = v) } }
            SwitchRow("Seguir solo tras acertar", settings.qaAutoAdvance, { v -> model.updateSettings { it.copy(qaAutoAdvance = v) } })
        }
        audioOptions(settings, model::updateSettings) {
            voice?.let { current -> VoicePicker("Voz de las preguntas", current, installed.orEmpty()) { model.setVoice(it); model.previewVoice(it) } }
        }
        item {
            SectionTitle("Revisa las ${draft.items.size} preguntas")
            OutlinedTextField(draft.topic, { v -> model.edit { it.copy(topic = v) } }, Modifier.fillMaxWidth(), label = { Text("Tema") }, singleLine = true)
        }
        itemsIndexed(draft.items) { i, item ->
            fun change(new: QaItem?) = model.edit { d -> d.copy(items = d.items.mapIndexedNotNull { j, old -> if (j == i) new else old }) }
            EditCard("Pregunta ${i + 1}", onDelete = { change(null) }) {
                OutlinedTextField(item.question, { change(item.copy(question = it)) }, Modifier.fillMaxWidth(), label = { Text("Pregunta") })
                OutlinedTextField(
                    item.answers.joinToString("\n"), { change(item.copy(answers = it.split('\n'))) }, Modifier.fillMaxWidth(),
                    label = { Text("Respuesta") }, supportingText = { Text("Si hay varias válidas, escribe una por línea.") }
                )
            }
        }
        item { OutlinedButton(onClick = { model.edit { it.copy(items = it.items + QaItem("", listOf(""))) } }) { Text("Añadir pregunta") } }
    }
}

// ---------- Piezas compartidas ----------

@Composable
private fun <T : Any> SetupScaffold(
    title: String, model: SetupViewModel<T>, state: SetupState<T>, onBack: () -> Unit, onStart: () -> Unit,
    ready: Boolean = true, notReady: String = "", content: LazyListScope.() -> Unit
) {
    val materials by model.materials.collectAsStateWithLifecycle()
    val installed by model.installed.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_START) { model.refreshVoices() }
    // Pase lo que pase con el permiso se abre la práctica: allí se explica qué falta.
    val askMicrophone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { onStart() }
    val reviewing = state.draft != null
    BackHandler(enabled = reviewing) { model.backToText() }
    DisposableEffect(Unit) { onDispose { model.stopPreview() } }

    Screen(
        title = title,
        onBack = { if (reviewing) model.backToText() else onBack() },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp)) {
                    if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(bottom = 8.dp))
                    if (!reviewing) {
                        Button(onClick = model::analyze, Modifier.fillMaxWidth(), enabled = state.text.isNotBlank() && !state.busy) { Text("Analizar texto") }
                    } else {
                        Button(
                            onClick = { askMicrophone.launch(Manifest.permission.RECORD_AUDIO) }, Modifier.fillMaxWidth(),
                            enabled = state.canStart && ready && !state.busy && !installed.isNullOrEmpty()
                        ) { Text(if (state.canStart && !ready) notReady else "Empezar práctica") }
                    }
                }
            }
        }
    ) { padding ->
        FormList(padding) {
            state.message?.let { item { Panel(color = MaterialTheme.colorScheme.errorContainer) { Text(it, color = MaterialTheme.colorScheme.onErrorContainer) } } }
            if (installed?.isEmpty() == true) item { MissingVoices() }
            if (reviewing && state.issues.isNotEmpty()) item { Issues(state.issues) }
            content()
            if (!reviewing && materials.isNotEmpty()) {
                item { SectionTitle("Guardados") }
                items(materials, key = { it.id }) { MaterialRow(it, onOpen = { model.open(it) }, onDelete = { model.delete(it) }) }
            }
        }
    }
}

private fun <T : Any> LazyListScope.textEntry(model: SetupViewModel<T>, state: SetupState<T>, example: String, label: String, hint: String) {
    item {
        val context = LocalContext.current
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) model.import(context, uri) }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Hint(hint)
            OutlinedTextField(state.text, model::setText, Modifier.fillMaxWidth(), label = { Text(label) }, minLines = 8, maxLines = 16)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    picker.launch(arrayOf("text/*", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
                }, enabled = !state.busy) { Text("Importar archivo") }
                TextButton(onClick = { model.setText(example) }) { Text("Usar ejemplo") }
            }
        }
    }
}

internal fun LazyListScope.audioOptions(
    settings: AppSettings, update: ((AppSettings) -> AppSettings) -> Unit, extra: @Composable () -> Unit = {}
) = item {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SectionTitle("Audio")
        Hint("Acento")
        ChipChoices(Accent.entries.map { Choice(it, it.label) }, settings.accent) { v -> update { it.copy(accent = v) } }
        Hint("Velocidad")
        ChipChoices(Speed.entries.map { Choice(it, it.label) }, settings.speed) { v -> update { it.copy(speed = v) } }
        extra()
    }
}

@Composable
private fun CharacterRow(
    name: String, color: androidx.compose.ui.graphics.Color, lines: Int, selected: Boolean, voice: Voice?, options: List<Voice>,
    onSelect: () -> Unit, onVoice: (Voice) -> Unit
) = Surface(
    onClick = onSelect, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
    color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer
) {
    Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = null)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(name, color = color, style = MaterialTheme.typography.titleMedium)
            Hint(if (lines == 1) "1 intervención" else "$lines intervenciones")
        }
        if (voice != null) VoicePicker("Voz de $name", voice, options, compact = true, onPick = onVoice)
    }
}

@Composable
private fun VoicePicker(label: String, voice: Voice, options: List<Voice>, compact: Boolean = false, onPick: (Voice) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) {
            AppIcon(R.drawable.ic_volume, label, Modifier.size(20.dp))
            Spacer(Modifier.width(6.dp))
            Text(if (compact) voice.label else "$label: ${voice.label}")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(option.label) }, onClick = { open = false; onPick(option) })
            }
        }
    }
}

@Composable
private fun EditCard(title: String, onDelete: () -> Unit, content: @Composable ColumnScope.() -> Unit) = Panel {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        IconButton(onClick = onDelete) { AppIcon(R.drawable.ic_delete, "Eliminar $title") }
    }
    content()
}

@Composable
internal fun MaterialRow(material: MaterialEntity, onOpen: () -> Unit, onDelete: () -> Unit) {
    var confirming by remember { mutableStateOf(false) }
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(material.title, Modifier.weight(1f).padding(vertical = 16.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            IconButton(onClick = { confirming = true }) { AppIcon(R.drawable.ic_delete, "Eliminar ${material.title}") }
        }
    }
    if (confirming) AlertDialog(
        onDismissRequest = { confirming = false },
        title = { Text("¿Eliminar «${material.title}»?") },
        text = { Text("Tus resultados se conservan en el historial.") },
        confirmButton = { TextButton(onClick = { confirming = false; onDelete() }) { Text("Eliminar") } },
        dismissButton = { TextButton(onClick = { confirming = false }) { Text("Cancelar") } }
    )
}
