package com.parlalab.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.parlalab.app.AppContainer
import com.parlalab.app.R
import com.parlalab.app.ui.common.*
import com.parlalab.app.ui.practice.DrillViewModel
import com.parlalab.app.ui.practice.WordDialog
import com.parlalab.core.model.PracticeMode
import com.parlalab.core.progress.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

enum class Period(val label: String, val days: Long?) { WEEK("7 días", 7), MONTH("30 días", 30), ALL("Todo", null) }

data class StatsFilter(val mode: PracticeMode? = null, val period: Period = Period.ALL, val day: LocalDate? = null)

data class StatsState(
    val loaded: Boolean = false, val filter: StatsFilter = StatsFilter(), val stats: Stats? = null,
    val sessions: List<SessionRecord> = emptyList(), val attempts: Map<Long, List<AttemptRecord>> = emptyMap()
)

private fun SessionRecord.day(): LocalDate = Instant.ofEpochMilli(startedAt).atZone(ZoneId.systemDefault()).toLocalDate()

class StatsViewModel(private val container: AppContainer) : ViewModel() {
    private val filter = MutableStateFlow(StatsFilter())

    val state: StateFlow<StatsState> = with(container.progress) {
        combine(sessions, attempts, words, filter) { all, tries, words, f ->
            val today = LocalDate.now()
            val chosen = all.filter { s ->
                (f.mode == null || s.mode == f.mode) &&
                    if (f.day != null) s.day() == f.day else f.period.days == null || s.day() > today.minusDays(f.period.days)
            }
            StatsState(true, f, StatsCalculator.compute(chosen, tries, words), chosen, tries.groupBy { it.sessionId })
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), StatsState())

    fun setFilter(change: (StatsFilter) -> StatsFilter) = filter.update(change)
    fun delete(id: Long) { viewModelScope.launch { container.progress.deleteSession(id) } }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun StatsScreen(model: StatsViewModel, drill: DrillViewModel, onBack: () -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    val drillState by drill.state.collectAsStateWithLifecycle()
    var wordOpen by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf<Long?>(null) }
    val filter = state.filter

    Screen("Progreso", onBack) { padding ->
        FormList(padding) {
            item {
                ChipChoices(
                    listOf(Choice<PracticeMode?>(null, "Todo"), Choice<PracticeMode?>(PracticeMode.ROLEPLAY, "Roleplay"), Choice<PracticeMode?>(PracticeMode.QUESTION_ANSWER, "Preguntas"), Choice<PracticeMode?>(PracticeMode.QUICK_DIALOGUE, "Diálogo rápido")), filter.mode
                ) { v -> model.setFilter { it.copy(mode = v) } }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Period.entries.forEach { p ->
                        FilterChip(selected = filter.day == null && filter.period == p, onClick = { model.setFilter { it.copy(period = p, day = null) } }, label = { Text(p.label) })
                    }
                    FilterChip(selected = filter.day != null, onClick = { picking = true }, label = { Text(filter.day?.format(shortDate) ?: "Elegir día") })
                }
            }
            val stats = state.stats
            if (stats == null) return@FormList
            if (state.sessions.isEmpty()) {
                item { Panel { Text("Sin prácticas en este periodo", style = MaterialTheme.typography.titleMedium); Hint("Al terminar una práctica verás aquí tus resultados.") } }
                return@FormList
            }
            item { Tiles(stats) }
            if (stats.evolution.size > 1) item { Evolution(stats.evolution) }
            if (stats.difficultWords.isNotEmpty()) item {
                Panel {
                    Text("Palabras difíciles", style = MaterialTheme.typography.titleMedium)
                    Hint("Toca una para practicarla.")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        stats.difficultWords.forEach { w ->
                            AssistChip(onClick = { drill.open(w.word, null, null); wordOpen = true }, label = { Text("${w.word} · ${w.averageScore}") })
                        }
                    }
                    if (stats.difficultSounds.isNotEmpty()) {
                        Text("Sonidos problemáticos", style = MaterialTheme.typography.titleMedium)
                        Text(stats.difficultSounds.joinToString("   ") { "${it.first} (${it.second})" })
                    }
                }
            }
            item { SectionTitle("Historial") }
            state.sessions.groupBy { it.day() }.forEach { (day, sessions) ->
                item(key = day.toString()) { Hint(day.format(longDate)) }
                items(sessions, key = { it.id }) { session ->
                    SessionRow(session, state.attempts[session.id].orEmpty(), expanded == session.id, { expanded = if (expanded == session.id) null else session.id }) { model.delete(session.id) }
                }
            }
        }
    }
    if (wordOpen) WordDialog(drill, drillState) { drill.close(); wordOpen = false }
    if (picking) {
        val picker = rememberDatePickerState()
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    picking = false
                    picker.selectedDateMillis?.let { ms -> model.setFilter { it.copy(day = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()) } }
                }) { Text("Ver ese día") }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text("Cancelar") } }
        ) { DatePicker(state = picker) }
    }
}

private val spanish = Locale.forLanguageTag("es")
private val shortDate = DateTimeFormatter.ofPattern("d MMM", spanish)
private val longDate = DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(spanish)

private fun duration(ms: Long): String {
    val minutes = ms / 60_000
    return when {
        minutes >= 60 -> "${minutes / 60} h ${minutes % 60} min"
        minutes > 0 -> "$minutes min"
        else -> "${ms / 1000} s"
    }
}

@Composable
private fun Tiles(s: Stats) {
    val tiles = listOf(
        "Conversaciones" to "${s.conversations}", "Preguntas respondidas" to "${s.questionsAnswered}",
        "Intentos aceptados" to "${s.acceptedPercent} %", "Pronunciación media" to "${s.averagePronunciation}",
        "Intentos por turno" to String.format(Locale.US, "%.1f", s.averageAttempts), "Tiempo de práctica" to duration(s.totalMs)
    )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        tiles.chunked(2).forEach { row ->
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { (label, value) ->
                    Panel(Modifier.weight(1f).fillMaxHeight()) { Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold); Hint(label) }
                }
            }
        }
    }
}

@Composable
private fun Evolution(points: List<FluencyPoint>) = Panel {
    val fluency = meaning.question
    val pronunciation = meaning.characters[1]
    val grid = MaterialTheme.colorScheme.outlineVariant
    Text("Evolución por sesión", style = MaterialTheme.typography.titleMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("● Fluidez ${points.last().fluency}", color = fluency, style = MaterialTheme.typography.labelLarge)
        Text("■ Pronunciación ${points.last().pronunciation}", color = pronunciation, style = MaterialTheme.typography.labelLarge)
    }
    val summary = "Fluidez de ${points.first().fluency} a ${points.last().fluency}. Pronunciación de ${points.first().pronunciation} a ${points.last().pronunciation}."
    Row(Modifier.height(140.dp)) {
        Column(Modifier.fillMaxHeight().padding(end = 8.dp), verticalArrangement = Arrangement.SpaceBetween, horizontalAlignment = Alignment.End) {
            listOf("100", "50", "0").forEach { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Canvas(Modifier.weight(1f).fillMaxHeight().padding(vertical = 8.dp).semantics { contentDescription = summary }) {
            fun at(i: Int, v: Int) = Offset(size.width * i / (points.size - 1), size.height * (1 - v / 100f))
            listOf(0, 50, 100).forEach { drawLine(grid, at(0, it), at(points.size - 1, it), 1.dp.toPx()) }
            fun series(color: Color, square: Boolean, value: (FluencyPoint) -> Int) {
                val path = Path()
                points.forEachIndexed { i, p -> at(i, value(p)).let { if (i == 0) path.moveTo(it.x, it.y) else path.lineTo(it.x, it.y) } }
                drawPath(path, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
                if (points.size <= 20) points.forEachIndexed { i, p ->
                    val c = at(i, value(p))
                    val r = 3.5.dp.toPx()
                    if (square) drawRect(color, Offset(c.x - r, c.y - r), androidx.compose.ui.geometry.Size(r * 2, r * 2)) else drawCircle(color, r, c)
                }
            }
            series(fluency, false) { it.fluency }
            series(pronunciation, true) { it.pronunciation }
        }
    }
}

@Composable
private fun SessionRow(session: SessionRecord, attempts: List<AttemptRecord>, open: Boolean, onToggle: () -> Unit, onDelete: () -> Unit) =
    Panel(Modifier.clickable(onClick = onToggle)) {
        val (name, color) = when (session.mode) {
            PracticeMode.ROLEPLAY -> "Roleplay" to meaning.characters[0]
            PracticeMode.QUESTION_ANSWER -> "Question & Answer" to meaning.question
            PracticeMode.QUICK_DIALOGUE -> "Diálogo rápido con IA" to meaning.characters[1]
        }
        Text(session.title, style = MaterialTheme.typography.titleSmall)
        val accepted = attempts.count { it.accepted }
        Text(name, color = color, style = MaterialTheme.typography.labelLarge)
        Hint("$accepted aceptadas en ${attempts.size} intentos · ${duration(session.activeMs)}${if (session.completed) "" else " · sin terminar"}")
        if (open) {
            attempts.forEach {
                HorizontalDivider()
                Text(it.prompt, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Text(it.recognized, color = if (it.accepted) meaning.good else meaning.bad)
                Hint("Intento ${it.attempt} · Contenido ${it.contentScore} · " + if (it.pronunciation == null) "Por escrito" else "Pronunciación ${it.pronunciation} · Fluidez ${it.fluency}")
            }
            TextButton(onClick = onDelete) { AppIcon(R.drawable.ic_delete, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Eliminar sesión") }
        }
    }
