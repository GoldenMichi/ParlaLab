package com.parlalab.app.ui.practice

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.parlalab.app.R
import com.parlalab.app.ui.common.*
import com.parlalab.app.ui.meaning
import com.parlalab.core.model.DiffKind
import com.parlalab.core.model.Feedback
import com.parlalab.core.model.RejectReason
import com.parlalab.core.model.WordResult
import com.parlalab.core.practice.Phase
import com.parlalab.core.practice.PracticeController
import com.parlalab.core.practice.PracticeView
import kotlinx.coroutines.launch

/** [revealText] es false cuando la respuesta de referencia sigue oculta hasta el final. */
class ResultOptions(
    val showRecognized: Boolean, val revealText: Boolean = true,
    /** Nota mínima para seguir, si conviene recordarla. */
    val minimum: String? = null,
    val alternativeAdded: Boolean = false, val onAlternative: (() -> Unit)? = null
)

/**
 * Hoja del resultado. Cerrada muestra lo que entendió la app y la nota general;
 * al jalarla hacia arriba, el detalle. Mientras está abierta, la práctica espera.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ResultSheet(
    view: PracticeView, controller: PracticeController<*>, options: ResultOptions, onWord: (WordResult) -> Unit, available: Dp, main: @Composable () -> Unit
) {
    val scaffold = rememberBottomSheetScaffoldState()
    val sheet = scaffold.bottomSheetState
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val feedback = view.feedback
    var summaryHeight by remember { mutableStateOf(0.dp) }
    var pausedBySheet by remember { mutableStateOf(false) }
    val open = feedback != null && sheet.targetValue == SheetValue.Expanded

    LaunchedEffect(feedback) { if (sheet.currentValue == SheetValue.Expanded) sheet.partialExpand() }
    LaunchedEffect(open) {
        when {
            open && (view.phase == Phase.ACCEPTED || view.phase == Phase.REJECTED) -> controller.hold()
            open && !view.paused -> { controller.pause(); pausedBySheet = true }
            !open && pausedBySheet -> { pausedBySheet = false; controller.resume() }
        }
    }
    // «Continuar» con la hoja abierta: se cierra para dejar ver el diálogo.
    LaunchedEffect(view.paused) {
        if (!view.paused && open && pausedBySheet) { pausedBySheet = false; sheet.partialExpand() }
    }
    BackHandler(enabled = open) { scope.launch { sheet.partialExpand() } }

    BottomSheetScaffold(
        scaffoldState = scaffold,
        sheetPeekHeight = if (feedback == null) 0.dp else summaryHeight,
        sheetShape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        sheetContainerColor = MaterialTheme.colorScheme.surfaceContainer,
        sheetShadowElevation = 12.dp,
        sheetDragHandle = null,
        sheetSwipeEnabled = feedback != null,
        containerColor = Color.Transparent,
        sheetContent = {
            if (feedback != null) Column(Modifier.heightIn(max = available * 0.94f)) {
                ResultSummary(
                    feedback, options, open, onToggle = { scope.launch { if (open) sheet.partialExpand() else sheet.expand() } },
                    modifier = Modifier.onSizeChanged { summaryHeight = with(density) { it.height.toDp() } }
                )
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                    ResultDetails(feedback, controller, options, MaterialTheme.colorScheme.surface, onWord)
                }
            }
        }
    ) { padding -> Box(Modifier.fillMaxSize().padding(padding)) { main() } }
}

/** En pantallas anchas hay sitio para todo: el resultado va en su propia columna. */
@Composable
fun ResultPane(feedback: Feedback, controller: PracticeController<*>, options: ResultOptions, onWord: (WordResult) -> Unit, modifier: Modifier) =
    Column(modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Panel { SummaryContent(feedback, options, maxLines = Int.MAX_VALUE) }
        ResultDetails(feedback, controller, options, MaterialTheme.colorScheme.surfaceContainer, onWord)
    }

@Composable
private fun ResultSummary(feedback: Feedback, options: ResultOptions, open: Boolean, onToggle: () -> Unit, modifier: Modifier) {
    val turn by animateFloatAsState(if (open) 180f else 0f, label = "flecha")
    Column(
        modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = if (open) "Ocultar detalles" else "Ver detalles", onClick = onToggle)
            .padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(Modifier.padding(vertical = 10.dp).size(width = 36.dp, height = 4.dp).background(MaterialTheme.colorScheme.outlineVariant, CircleShape))
        SummaryContent(feedback, options, maxLines = 3)
        Row(Modifier.padding(top = 8.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            AppIcon(R.drawable.ic_expand, null, Modifier.size(20.dp).rotate(turn), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(4.dp))
            Text(if (open) "Ocultar detalles" else "Ver detalles", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SummaryContent(feedback: Feedback, options: ResultOptions, maxLines: Int) {
    val accepted = feedback.decision.accepted
    val color = if (accepted) meaning.good else meaning.bad
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        ScoreRing(feedback.overall, color)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                if (accepted) "¡Aceptada!" else "Todavía no", Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = color, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold
            )
            if (options.showRecognized) {
                Text("Entendí:", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    feedback.text?.let { diffText(it, showMissing = false) } ?: AnnotatedString(feedback.recognized),
                    style = MaterialTheme.typography.titleMedium, maxLines = maxLines, overflow = TextOverflow.Ellipsis
                )
            } else feedback.decision.reasons.firstOrNull()?.let { Text(reasonText(it)) }
        }
    }
}

@Composable
private fun ScoreRing(score: Int, color: Color) {
    val filled by animateFloatAsState(score / 100f, label = "nota")
    val track = MaterialTheme.colorScheme.surfaceVariant
    Box(Modifier.size(76.dp).clearAndSetSemantics { contentDescription = "Puntuación general: $score de 100" }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize().padding(4.dp)) {
            val stroke = Stroke(7.dp.toPx(), cap = StrokeCap.Round)
            drawArc(track, 0f, 360f, false, style = stroke)
            if (filled > 0f) drawArc(color, -90f, 360f * filled, false, style = stroke)
        }
        Text("$score", color = color, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
    }
}

/** Contenido y pronunciación, en bloques separados. */
@Composable
private fun ResultDetails(feedback: Feedback, controller: PracticeController<*>, options: ResultOptions, panel: Color, onWord: (WordResult) -> Unit) =
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val reasons = feedback.decision.reasons
        Panel(color = panel) {
            Text(if (feedback.attempt == 1) "Primer intento" else "Intento ${feedback.attempt}", style = MaterialTheme.typography.titleMedium)
            val sound = feedback.pronunciation
            if (reasons.isEmpty()) Text(if (sound != null) "Contenido y pronunciación alcanzan el mínimo." else "Tu respuesta alcanza el mínimo.")
            reasons.filter { it != RejectReason.PRONUNCIATION_LOW || reasons.size == 1 }.forEach { Text(reasonText(it)) }
            if (RejectReason.PRONUNCIATION_LOW in reasons && reasons.size > 1) Text("La pronunciación tampoco alcanza el mínimo.")
            ScoreBar(if (feedback.semantic != null) "Significado" else "Coincidencia con la frase", feedback.contentScore)
            if (sound != null) {
                ScoreBar("Pronunciación", sound.overall)
                Hint("La nota general combina ambas; la más baja pesa el doble.")
            }
            options.minimum?.let { Hint(it) }
            val compared = feedback.text?.takeIf { text -> text.words.any { it.kind != DiffKind.MATCH } }
            if (options.showRecognized && (compared != null || feedback.recognized.length > 90)) {
                Hint(if (compared != null) "Comparación con la frase" else "Texto completo")
                Text(compared?.let { diffText(it) } ?: AnnotatedString(feedback.recognized))
            }
        }
        feedback.semantic?.let { SemanticPanel(it, options.revealText, panel) }
        options.onAlternative?.let { add ->
            Panel(color = panel) {
                Text("¿Tu respuesta también es correcta?")
                Hint("La app compara significados con reglas y a veces no reconoce una forma válida. Agrégala y vuelve a decirla.")
                OutlinedButton(onClick = add) { Text("Aceptar «${feedback.recognized}»") }
            }
        }
        if (options.alternativeAdded) Panel(color = panel) { Text("Respuesta agregada. Toca «Intentar de nuevo» y dila otra vez.") }
        feedback.pronunciation?.let { PronunciationPanel(it, controller, canCompare = options.revealText, color = panel, onWord = onWord) }
    }
