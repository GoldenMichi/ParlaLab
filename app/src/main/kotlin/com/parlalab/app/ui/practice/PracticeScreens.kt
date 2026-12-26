package com.parlalab.app.ui.practice

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.activity.compose.BackHandler
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.parlalab.app.R
import com.parlalab.app.ui.common.*
import com.parlalab.app.ui.meaning
import com.parlalab.core.model.*
import com.parlalab.core.practice.*

@Composable
fun RoleplayPracticeScreen(model: RoleplayViewModel, drill: DrillViewModel, onExit: () -> Unit) {
    val controller = model.controller ?: return Expired(onExit)
    val view by controller.view.collectAsStateWithLifecycle()
    val config = controller.config

    PracticeScaffold(config.dialogue.title, model, controller, view, drill, onExit, repeatLabel = "Repetir", canHearReference = config.dialogue.lines[view.index].character == config.character,
        main = { DialogueList(config, view) },
        feedback = { onWord -> view.feedback?.let { FeedbackPanel(it, controller, showRecognized = config.showTranscript, revealText = true, onWord = onWord) } }
    )
}

@Composable
private fun DialogueList(config: RoleplayConfig, view: PracticeView) {
    val list = rememberLazyListState()
    val characters = config.dialogue.characters
    LaunchedEffect(view.index) { list.animateScrollToItem((view.index - 1).coerceAtLeast(0)) }
    LazyColumn(state = list, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        itemsIndexed(config.dialogue.lines) { i, line ->
            val current = i == view.index
            val mine = line.character == config.character
            val color = meaning.characters[characters.indexOf(line.character) % meaning.characters.size]
            // Lo ya aceptado se muestra; lo pendiente depende de la ayuda visual elegida.
            val hidden = when (config.textAid) {
                RoleplayTextAid.FULL -> false
                RoleplayTextAid.HIDE_MINE -> mine && (i > view.index || (current && view.phase != Phase.ACCEPTED))
                RoleplayTextAid.HIDE_ALL -> i > view.index || (current && view.phase != Phase.ACCEPTED)
            }
            Surface(
                modifier = Modifier.fillMaxWidth().padding(start = if (mine) 32.dp else 0.dp, end = if (mine) 0.dp else 32.dp),
                shape = RoundedCornerShape(16.dp),
                color = if (current) color.copy(alpha = .16f) else MaterialTheme.colorScheme.surfaceContainer
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (mine) "${line.character} (tú)" else line.character, Modifier.weight(1f), color = color, style = MaterialTheme.typography.labelLarge)
                        if (mine && i < view.index) AppIcon(R.drawable.ic_check, "Aceptada", Modifier.size(18.dp), tint = meaning.good)
                    }
                    when {
                        hidden -> Text(if (mine && current) "Di tu frase de memoria" else "· · ·", fontStyle = FontStyle.Italic, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        current -> Text(spokenText(line.text, view.spoken, color), style = MaterialTheme.typography.titleMedium)
                        else -> Text(line.text)
                    }
                }
            }
        }
    }
}

@Composable
fun QaPracticeScreen(model: QaViewModel, drill: DrillViewModel, onExit: () -> Unit) {
    val controller = model.controller ?: return Expired(onExit)
    val view by controller.view.collectAsStateWithLifecycle()
    val config = controller.config
    val reveal = config.answerDisplay != AnswerDisplay.HIDDEN_UNTIL_END

    PracticeScaffold(config.set.topic, model, controller, view, drill, onExit, repeatLabel = "Repetir pregunta", canHearReference = reveal && view.feedback != null,
        main = { QuestionCards(config, view, reveal) },
        feedback = { onWord -> view.feedback?.let { result ->
            var added by remember(result) { mutableStateOf(false) }
            val canAdd = view.phase == Phase.REJECTED && !added && RejectReason.PRONUNCIATION_LOW !in result.decision.reasons
            FeedbackPanel(result, controller, showRecognized = true, revealText = reveal, onWord = onWord,
                onAlternative = if (canAdd) { { model.acceptAlternative(); added = true } } else null)
            if (added) Hint("Agregada. Toca «Intentar de nuevo» y dila otra vez.", Modifier.padding(top = 8.dp))
        } }
    )
}

@Composable
private fun QuestionCards(config: QaConfig, view: PracticeView, reveal: Boolean) {
    val item = config.set.items[view.index]
    val asking = view.spoken.takeIf { view.spokenPart == SpokenPart.PROMPT }
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Panel(color = meaning.question.copy(alpha = .12f)) {
            Text("Pregunta ${view.index + 1} de ${view.total}", color = meaning.question, style = MaterialTheme.typography.labelLarge)
            when (config.questionDisplay) {
                QuestionDisplay.FULL_TEXT -> Text(spokenText(item.question, asking, meaning.question), style = MaterialTheme.typography.headlineSmall)
                QuestionDisplay.WORD_BY_WORD -> Text(
                    spokenText(item.question, asking, meaning.question, upTo = view.promptHeard).ifBlankSpace(), style = MaterialTheme.typography.headlineSmall
                )
                QuestionDisplay.HIDDEN -> Hint("Escucha con atención. El texto está oculto.")
            }
        }
        if (view.feedback != null && reveal) Panel(color = meaning.answer.copy(alpha = .12f)) {
            Text("Respuesta de referencia", color = meaning.answer, style = MaterialTheme.typography.labelLarge)
            val saying = view.spoken.takeIf { view.spokenPart == SpokenPart.ANSWER }
            val upTo = if (config.answerDisplay == AnswerDisplay.WORD_BY_WORD) view.answerHeard else item.reference.length
            Text(spokenText(item.reference, saying, meaning.answer, upTo).ifBlankSpace(), style = MaterialTheme.typography.titleMedium)
        }
    }
}

/** Reserva la línea mientras aún no se ha revelado ninguna palabra. */
private fun androidx.compose.ui.text.AnnotatedString.ifBlankSpace() = if (text.isEmpty()) androidx.compose.ui.text.AnnotatedString(" ") else this

@Composable
private fun PracticeScaffold(
    title: String, model: PracticeViewModel<*>, controller: PracticeController<*>, view: PracticeView, drill: DrillViewModel, onExit: () -> Unit,
    repeatLabel: String, canHearReference: Boolean, main: @Composable () -> Unit, feedback: @Composable (onWord: (WordResult) -> Unit) -> Unit
) {
    val speed by model.speed.collectAsStateWithLifecycle()
    val drillState by drill.state.collectAsStateWithLifecycle()
    var wordOpen by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    val finished = view.phase == Phase.FINISHED
    val screen = LocalView.current

    DisposableEffect(finished) {
        screen.keepScreenOn = !finished
        onDispose { screen.keepScreenOn = false }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { drill.close(); controller.pause() }
    fun tryExit() { if (finished) onExit() else { controller.pause(); leaving = true } }
    BackHandler(onBack = ::tryExit)

    val openWord: (WordResult) -> Unit = { word ->
        // Con un resultado en pantalla basta con no avanzar; si el diálogo sigue, se pausa.
        if (view.phase == Phase.ACCEPTED || view.phase == Phase.REJECTED) controller.hold() else controller.pause()
        drill.open(word.word, word, view.feedback?.audioPath)
        wordOpen = true
    }

    Screen(
        title = title, onBack = ::tryExit,
        actions = { if (!finished && !view.paused) IconButton(onClick = controller::pause) { AppIcon(R.drawable.ic_pause, "Pausar") } },
        bottomBar = { if (!finished) ControlBar(view, controller, speed, model::changeSpeed, repeatLabel, canHearReference) }
    ) { padding ->
        if (finished) return@Screen SummaryList(view, padding, onExit)
        Column(Modifier.fillMaxSize().padding(padding)) {
            LinearProgressIndicator(progress = { if (view.total == 0) 0f else view.index.toFloat() / view.total }, modifier = Modifier.fillMaxWidth(), trackColor = MaterialTheme.colorScheme.surfaceVariant)
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val hasFeedback = view.feedback != null
                if (maxWidth >= 720.dp) Row {
                    Box(Modifier.weight(1f)) { main() }
                    if (hasFeedback) Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp)) { feedback(openWord) }
                } else if (title.isNotEmpty() && model is RoleplayViewModel) Column {
                    // El diálogo sigue visible mientras se lee el resultado.
                    Box(Modifier.weight(1f)) { main() }
                    if (hasFeedback) Column(Modifier.weight(1.2f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) { feedback(openWord) }
                } else Column(Modifier.verticalScroll(rememberScrollState())) {
                    main()
                    if (hasFeedback) Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) { feedback(openWord) }
                }
            }
        }
    }

    if (wordOpen) WordDialog(drill, drillState) { drill.close(); wordOpen = false; if (view.phase != Phase.ACCEPTED && view.phase != Phase.REJECTED) controller.resume() }
    if (leaving) AlertDialog(
        onDismissRequest = { leaving = false; controller.resume() },
        title = { Text("¿Salir de la práctica?") },
        text = { Text("Se guardan los intentos que ya hiciste.") },
        confirmButton = { TextButton(onClick = { leaving = false; onExit() }) { Text("Salir") } },
        dismissButton = { TextButton(onClick = { leaving = false; controller.resume() }) { Text("Seguir practicando") } }
    )
}

@Composable
private fun SummaryList(view: PracticeView, padding: PaddingValues, onExit: () -> Unit) = FormList(padding) {
    val done = view.summary
    item {
        Panel(color = MaterialTheme.colorScheme.primaryContainer) {
            Text("¡Práctica completada!", style = MaterialTheme.typography.headlineSmall)
            if (done.isNotEmpty()) {
                val tries = done.sumOf { it.attempts }
                Text("${done.size} intervenciones aceptadas en $tries intentos.")
                Text("Pronunciación media: ${done.map { it.pronunciation }.average().toInt()}")
            }
        }
    }
    val hard = done.flatMap { it.difficultWords }.distinctBy { it.lowercase() }
    if (hard.isNotEmpty()) item { Panel { Text("Palabras para repasar", style = MaterialTheme.typography.titleMedium); Text(hard.joinToString(", ")) } }
    itemsIndexed(done) { _, entry ->
        Panel {
            if (entry.prompt != entry.reference) Text(entry.prompt, color = meaning.question, style = MaterialTheme.typography.titleSmall)
            Hint("Referencia"); Text(entry.reference, color = meaning.answer)
            Hint("Tú"); Text(entry.recognized)
            Hint("Contenido ${entry.contentScore} · Pronunciación ${entry.pronunciation} · ${if (entry.attempts == 1) "1 intento" else "${entry.attempts} intentos"}")
        }
    }
    item { Button(onClick = onExit, Modifier.fillMaxWidth()) { Text("Terminar") } }
}

@Composable
private fun Expired(onExit: () -> Unit) = LaunchedEffect(Unit) { onExit() }
