package com.parlalab.app.ui.practice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.parlalab.app.R
import com.parlalab.app.ui.common.*
import com.parlalab.app.ui.meaning
import com.parlalab.core.model.*
import com.parlalab.core.practice.Phase
import com.parlalab.core.practice.PracticeController
import com.parlalab.core.practice.PracticeView
import com.parlalab.core.practice.QuickDialogueController
import com.parlalab.core.speech.Problem

/** Texto con el fragmento que suena resaltado. Con [upTo], lo que aún no se oyó no se muestra. */
fun spokenText(text: String, spoken: IntRange?, highlight: Color, upTo: Int = text.length): AnnotatedString = buildAnnotatedString {
    val visible = text.take(upTo.coerceIn(0, text.length))
    append(visible)
    if (spoken != null && spoken.first < visible.length) {
        addStyle(SpanStyle(background = highlight.copy(alpha = .22f), fontWeight = FontWeight.SemiBold), spoken.first.coerceAtLeast(0), (spoken.last + 1).coerceAtMost(visible.length))
    }
}

/** Barra inferior: qué ocurre ahora y qué puede hacer el usuario. */
@Composable
fun ControlBar(view: PracticeView, controller: PracticeController<*>, speed: Speed, onSpeed: (Speed) -> Unit, repeatLabel: String, canHearReference: Boolean) =
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Con un resultado recién salido, el veredicto y la nota están en la hoja de arriba.
            val settled = view.phase in listOf(Phase.ACCEPTED, Phase.REJECTED, Phase.WRITING, Phase.CONFIRMING)
            val busy = view.phase in listOf(Phase.PROCESSING, Phase.PREPARING, Phase.CONFIRMING)
            val quick = controller as? QuickDialogueController
            if (!settled || view.paused || view.problem != null) StatusLine(view)
            when {
                view.paused -> Button(onClick = controller::resume, Modifier.fillMaxWidth()) { Text("Continuar") }
                view.problem != null -> ProblemActions(view, controller)
                view.phase == Phase.RECORDING -> Button(onClick = controller::finishSpeaking, Modifier.fillMaxWidth()) { Text("Terminé de hablar") }
                quick != null && view.phase == Phase.WRITING -> WriteAnswer(view, quick)
                quick != null && view.phase == Phase.CONFIRMING -> ConfirmAnswer(view, quick)
                view.phase == Phase.REJECTED -> {
                    Button(onClick = controller::retry, Modifier.fillMaxWidth()) {
                        AppIcon(if (quick?.config?.spokenByUser == false) R.drawable.ic_keyboard else R.drawable.ic_mic, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)); Text("Intentar de nuevo")
                    }
                    // Se ve, pero no se puede usar hasta alcanzar la nota mínima
                    if (quick != null) OutlinedButton(onClick = {}, Modifier.fillMaxWidth(), enabled = false) { Text("Siguiente") }
                }
                view.phase == Phase.ACCEPTED -> Button(onClick = controller::next, Modifier.fillMaxWidth()) { Text(if (view.index + 1 < view.total) "Siguiente" else "Ver resumen") }
            }
            if (!view.paused) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                TextButton(onClick = controller::repeatPrompt, enabled = !busy) { AppIcon(R.drawable.ic_repeat, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text(repeatLabel) }
                if (canHearReference) TextButton(onClick = controller::listenReference, enabled = view.phase != Phase.PROCESSING && view.phase != Phase.PLAYING) {
                    AppIcon(R.drawable.ic_volume, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Modelo")
                }
                SpeedMenu(speed, onSpeed)
            }
        }
    }

/** El borrador se conserva al corregirlo o reintentar, hasta la palabra siguiente. */
@Composable
private fun WriteAnswer(view: PracticeView, controller: QuickDialogueController) {
    var text by rememberSaveable(view.index) { mutableStateOf("") }
    OutlinedTextField(
        text, { text = it }, Modifier.fillMaxWidth(), label = { Text("Escribe la oración en inglés") }, maxLines = 4,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, autoCorrectEnabled = false, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { controller.finishWriting(text) })
    )
    Button(onClick = { controller.finishWriting(text) }, Modifier.fillMaxWidth(), enabled = text.isNotBlank()) { Text("Listo") }
}

@Composable
private fun ConfirmAnswer(view: PracticeView, controller: QuickDialogueController) {
    val voice = controller.config.spokenByUser
    Column(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
        Hint(if (voice) "Entendí:" else "Vas a enviar:")
        Text(view.heard, style = MaterialTheme.typography.titleMedium)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = controller::correct, Modifier.weight(1f)) {
            AppIcon(if (voice) R.drawable.ic_mic else R.drawable.ic_keyboard, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(if (voice) "Repetir" else "Corregir")
        }
        Button(onClick = controller::confirm, Modifier.weight(1f)) {
            AppIcon(R.drawable.ic_send, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Enviar")
        }
    }
}

@Composable
private fun SpeedMenu(speed: Speed, onSpeed: (Speed) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) { Text(speed.label, Modifier.semantics { contentDescription = "Velocidad ${speed.label}" }) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Speed.entries.forEach { DropdownMenuItem(text = { Text(it.label) }, onClick = { open = false; onSpeed(it) }) }
        }
    }
}

@Composable
private fun StatusLine(view: PracticeView) {
    val text = when {
        view.paused -> "En pausa"
        view.problem != null -> problemText(view.problem!!, view.problemDetail)
        else -> when (view.phase) {
            Phase.READY, Phase.WAITING -> "Prepárate para hablar"
            Phase.PLAYING -> "Escucha"
            Phase.RECORDING -> if (view.micOpen) "Habla ahora" else "Prepárate para hablar"
            Phase.PROCESSING -> "Evaluando tu voz…"
            Phase.PREPARING -> "La IA escribe la oración…"
            Phase.WRITING -> "Escribe la oración"
            Phase.CONFIRMING -> "Confirma tu respuesta"
            Phase.ACCEPTED -> "¡Aceptada!"
            Phase.REJECTED -> "Todavía no"
            Phase.FINISHED -> "Práctica terminada"
        }
    }
    val color = when {
        view.problem != null || (view.phase == Phase.REJECTED && !view.paused) -> meaning.bad
        view.phase == Phase.ACCEPTED && !view.paused -> meaning.good
        else -> MaterialTheme.colorScheme.onSurface
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (view.micOpen && !view.paused && view.problem == null) MicLevel(view.micLevel)
        if ((view.phase == Phase.PROCESSING || view.phase == Phase.PREPARING) && !view.paused && view.problem == null) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        Text(text, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = color, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
fun MicLevel(level: Float) = Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
    Box(Modifier.size((28 + 20 * level.coerceIn(0f, 1f)).dp).background(meaning.bad.copy(alpha = .25f), CircleShape))
    AppIcon(R.drawable.ic_mic, "Micrófono activo", Modifier.size(24.dp), tint = meaning.bad)
}

fun problemText(problem: Problem, detail: String?): String = when (problem) {
    Problem.NO_SPEECH -> "No te oí. Acerca el teléfono y vuelve a intentarlo."
    Problem.MIC_PERMISSION -> "La app necesita permiso para usar el micrófono."
    Problem.NOISE -> "Hay mucho ruido. Busca un lugar más tranquilo o usa auriculares."
    Problem.NOT_UNDERSTOOD -> "No se entendió lo que dijiste. Habla un poco más claro."
    Problem.RECOGNITION_FAILED -> "Falló el reconocimiento de voz. ${detail.orEmpty()}".trim()
    Problem.AUDIO_INTERRUPTED -> detail ?: "Una llamada u otra app interrumpió el audio."
    Problem.AI_FAILED -> "La IA no pudo escribir una oración con esta palabra. Revisa que esté en inglés o reintenta."
    Problem.PLAYBACK_FAILED -> detail ?: "No se pudo reproducir el audio."
}

@Composable
private fun ProblemActions(view: PracticeView, controller: PracticeController<*>) {
    if (view.problem == Problem.MIC_PERMISSION) { PermissionButton(controller::retry); return }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = controller::retry, Modifier.weight(1f)) { Text(if (view.problem?.keepsRecording == true) "Reintentar" else "Intentar de nuevo") }
        if (view.problem?.keepsRecording == true && view.phase == Phase.WAITING) OutlinedButton(onClick = controller::recordAgain, Modifier.weight(1f)) { Text("Grabar otra vez") }
    }
}

@Composable
fun PermissionButton(onGranted: () -> Unit) {
    val context = LocalContext.current
    var denied by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) onGranted() else denied = true }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Button(onClick = { ask.launch(Manifest.permission.RECORD_AUDIO) }, Modifier.fillMaxWidth()) { Text("Permitir micrófono") }
        // Tras dos negativas, Android ya no muestra el diálogo: hay que ir a sus ajustes.
        if (denied) TextButton(onClick = { openAppSettings(context) }) { Text("Abrir los permisos del teléfono") }
    }
}

private fun openAppSettings(context: Context) =
    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))

internal fun reasonText(reason: RejectReason): String = when (reason) {
    RejectReason.TEXT_DIFFERENT -> "Tu respuesta no coincide con la frase."
    RejectReason.MEANING_DIFFERENT -> "Tu respuesta cambia el significado."
    RejectReason.MEANING_TOO_FAR -> "A tu respuesta le falta información."
    RejectReason.PRONUNCIATION_LOW -> "La idea llega, pero la pronunciación no alcanza el mínimo."
}

private fun checkText(check: SemanticCheck): String = when (check) {
    SemanticCheck.KEY_INFORMATION -> "información principal"
    SemanticCheck.NEGATION -> "afirmación o negación"
    SemanticCheck.QUANTITIES_DATES_TIMES -> "cantidades, fechas u horas"
    SemanticCheck.NAMES_ENTITIES -> "nombres"
    SemanticCheck.ANSWERS_QUESTION -> "relación con la pregunta"
}

@Composable
internal fun diffText(comparison: TextComparison, showMissing: Boolean = true): AnnotatedString {
    val bad = meaning.bad
    return buildAnnotatedString {
        comparison.words.filter { showMissing || it.kind != DiffKind.OMITTED }.forEachIndexed { i, word ->
            if (i > 0) append(" ")
            when (word.kind) {
                DiffKind.MATCH -> append(word.said ?: word.expected.orEmpty())
                DiffKind.OMITTED -> withStyle(SpanStyle(color = bad)) { append("[falta: ${word.expected}]") }
                DiffKind.INSERTED -> withStyle(SpanStyle(color = bad, textDecoration = TextDecoration.LineThrough)) { append(word.said.orEmpty()) }
                DiffKind.SUBSTITUTED -> withStyle(SpanStyle(color = bad, fontWeight = FontWeight.SemiBold)) { append(word.said.orEmpty()) }
            }
        }
    }
}

@Composable
internal fun SemanticPanel(result: SemanticResult, revealText: Boolean, color: Color) = Panel(color = color) {
    ScoreHeader("Significado", result.score)
    if (result.failedChecks.isNotEmpty()) Text("No coincide: ${result.failedChecks.joinToString(", ") { checkText(it) }}.", color = meaning.bad)
    if (revealText) {
        if (result.explanation.isNotBlank()) Text(result.explanation)
        if (result.grammar.isNotEmpty()) {
            Text("Gramática", style = MaterialTheme.typography.titleSmall)
            result.grammar.forEach { issue ->
                Text(buildAnnotatedString {
                    withStyle(SpanStyle(color = meaning.bad)) { append(issue.original) }
                    append(" → ")
                    withStyle(SpanStyle(color = meaning.good, fontWeight = FontWeight.SemiBold)) { append(issue.correction) }
                })
                Hint(issue.explanation)
            }
        }
        if (result.recommendations.isNotEmpty()) {
            Text("Para mejorar", style = MaterialTheme.typography.titleSmall)
            result.recommendations.forEach { Text(it) }
        }
    }
}

@Composable
private fun ScoreHeader(title: String, score: Int) = Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
    Text("$score", color = scoreColor(score), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PronunciationPanel(p: PronunciationResult, controller: PracticeController<*>, canCompare: Boolean, color: Color, onWord: (WordResult) -> Unit) = Panel(color = color) {
    ScoreHeader("Pronunciación", p.overall)
    ScoreBar("Precisión", p.accuracy)
    ScoreBar("Fluidez", p.fluency)
    ScoreBar("Integridad", p.completeness)
    p.prosody?.let { ScoreBar("Entonación y acentuación", it) }
    prosodyAdvice(p)?.let { Text(it) }
    Hint("Toca una palabra para ver sus sonidos y repetirla.")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        p.words.filter { it.error != WordError.INSERTION }.forEach { WordChip(it) { onWord(it) } }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { controller.listenMine() }) { Text("Oír mi voz") }
        if (canCompare) OutlinedButton(onClick = { controller.compare() }) { Text("Comparar con el modelo") }
    }
}

private fun prosodyAdvice(p: PronunciationResult): String? {
    val breaks = p.words.filter { ProsodyIssue.UNEXPECTED_BREAK in it.prosody }.map { "«${it.word}»" }
    val stress = p.words.filter { ProsodyIssue.WRONG_STRESS in it.prosody }
    return buildList {
        stress.take(2).forEach { w -> add("En «${w.word}» el acento va en ${stressed(w)}.") }
        if (breaks.isNotEmpty()) add("Pausa larga antes de ${breaks.take(3).joinToString(", ")}.")
        if (p.monotone) add("Suena plano: sube y baja más el tono en las palabras importantes.")
    }.joinToString(" ").ifEmpty { null }
}

private fun stressed(word: WordResult) = "/${word.syllables.firstOrNull { it.stressed }?.syllable?.removePrefix("ˈ").orEmpty()}/"

@Composable
fun ScoreBar(label: String, score: Int) = Column(Modifier.semantics(mergeDescendants = true) {}) {
    Row { Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium); Text("$score", style = MaterialTheme.typography.bodyMedium) }
    LinearProgressIndicator(progress = { score / 100f }, modifier = Modifier.fillMaxWidth().padding(top = 2.dp), color = scoreColor(score), trackColor = MaterialTheme.colorScheme.surfaceVariant)
}

@Composable
private fun WordChip(word: WordResult, onClick: () -> Unit) {
    val color = if (word.needsWork) meaning.bad else scoreColor(word.score)
    Surface(onClick = onClick, shape = RoundedCornerShape(10.dp), color = color.copy(alpha = .12f)) {
        Row(Modifier.heightIn(min = 40.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(word.word, color = color, fontWeight = if (word.needsWork) FontWeight.Bold else FontWeight.Normal)
            Text(if (word.error == WordError.OMISSION) "omitida" else "${word.score}", color = color, style = MaterialTheme.typography.labelSmall)
        }
    }
}

/** Detalle de una palabra: sonidos, sílabas, comparación y repetición con evaluación real. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WordDialog(model: DrillViewModel, state: DrillState, onClose: () -> Unit) = AlertDialog(
    onDismissRequest = onClose,
    title = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(state.word, Modifier.weight(1f))
            state.overall?.let { Text("$it", color = scoreColor(it), fontWeight = FontWeight.Bold) }
        }
    },
    text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val result = state.result
            if (result != null) {
                if (result.syllables.size > 1) Text("Sílabas: " + result.syllables.joinToString(" · ") { "${it.syllable} ${it.score}" })
                if (result.phonemes.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        result.phonemes.forEach { Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("/${it.phoneme}/", color = scoreColor(it.score), style = MaterialTheme.typography.titleMedium)
                            Text("${it.score}", style = MaterialTheme.typography.labelSmall)
                        } }
                    }
                    result.phonemes.filter { it.problem != PhonemeProblem.NONE }.forEach { Text(phonemeText(it)) }
                } else if (result.error == WordError.OMISSION) Text("No se oyó esta palabra en tu grabación.")
                result.heardStress?.let { heard -> Text("El acento va en ${stressed(result)} y sonó más fuerte /${result.syllables.getOrNull(heard)?.syllable.orEmpty()}/.") }
                if (result.approximate) Hint("Esta palabra no está en el diccionario: su pronunciación esperada es aproximada.")
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { model.listen(Speed.NORMAL) }, enabled = !state.busy) { Text("Modelo") }
                OutlinedButton(onClick = { model.listen(Speed.SLOW) }, enabled = !state.busy) { Text("Lento") }
                if (state.audioPath != null && result?.error != WordError.OMISSION) OutlinedButton(onClick = model::listenMine, enabled = !state.busy) { Text("Mi voz") }
            }
            when {
                state.recording -> Row(verticalAlignment = Alignment.CenterVertically) { MicLevel(state.level); Text("Di «${state.word}»") }
                state.evaluating -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp); Text("Evaluando…") }
                state.problem == Problem.MIC_PERMISSION -> PermissionButton(model::record)
                state.problem != null -> Text(problemText(state.problem, state.detail), color = meaning.bad)
            }
        }
    },
    confirmButton = {
        if (state.recording) Button(onClick = model::finishSpeaking) { Text("Terminé") }
        else Button(onClick = model::record, enabled = !state.busy) { Text("Repetir palabra") }
    },
    dismissButton = { TextButton(onClick = onClose) { Text("Cerrar") } }
)

private fun phonemeText(p: PhonemeResult): String = when (p.problem) {
    PhonemeProblem.SUBSTITUTED -> "El sonido /${p.phoneme}/ sonó como /${p.heard}/."
    PhonemeProblem.OMITTED -> "El sonido /${p.phoneme}/ casi no se oyó."
    else -> "El sonido /${p.phoneme}/ sonó débil."
}
