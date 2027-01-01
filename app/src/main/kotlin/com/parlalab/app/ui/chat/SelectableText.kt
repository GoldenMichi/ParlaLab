package com.parlalab.app.ui.chat

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider

enum class TextAction(val label: String) { PLAY("Reproducir"), MEANING("Significado"), ANKI("Anki") }

/**
 * Sustituye el menú del sistema al seleccionar texto. Compose no da a conocer la selección,
 * pero sí la «copia»: al elegir una opción se pide la copia y se recibe aquí, sin tocar el portapapeles.
 */
private class SelectionMenu : TextToolbar, ClipboardManager {
    var area by mutableStateOf<Rect?>(null)
        private set
    private var copy: (() -> Unit)? = null
    private var copied: String? = null

    override val status: TextToolbarStatus get() = if (area != null) TextToolbarStatus.Shown else TextToolbarStatus.Hidden

    override fun showMenu(rect: Rect, onCopyRequested: (() -> Unit)?, onPasteRequested: (() -> Unit)?, onCutRequested: (() -> Unit)?, onSelectAllRequested: (() -> Unit)?) {
        copy = onCopyRequested
        area = if (onCopyRequested != null) rect else null
    }

    override fun hide() { area = null }
    override fun setText(annotatedString: AnnotatedString) { copied = annotatedString.text }
    override fun getText(): AnnotatedString? = null

    /** Texto seleccionado. La selección se deshace al leerla. */
    fun take(): String {
        copied = null
        copy?.invoke()
        area = null
        return copied.orEmpty().trim()
    }
}

/** [onMenu] avisa cuándo está abierto el menú de la selección. */
@Composable
fun SelectableText(text: String, spoken: IntRange?, highlight: Color, style: TextStyle, onMenu: (Boolean) -> Unit = {}, onAction: (TextAction, String) -> Unit) {
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val menu = remember { SelectionMenu() }
    val gap = with(LocalDensity.current) { 12.dp.roundToPx() }
    CompositionLocalProvider(LocalTextToolbar provides menu, LocalClipboardManager provides menu) {
        SelectionContainer {
            // La palabra que suena se pinta por detrás: si cambiara el texto, se perdería la selección.
            Text(text, Modifier.padding(end = 8.dp).drawBehind {
                val shown = layout ?: return@drawBehind
                val from = spoken?.first?.coerceIn(0, text.length) ?: return@drawBehind
                val to = (spoken.last + 1).coerceIn(from, text.length)
                drawPath(shown.getPathForRange(from, to), highlight.copy(alpha = .25f))
            }, style = style, onTextLayout = { layout = it })
        }
    }
    // También al desaparecer el texto con el menú abierto
    val open = menu.area != null
    DisposableEffect(open) { onMenu(open); onDispose { if (open) onMenu(false) } }
    menu.area?.let { area ->
        Popup(popupPositionProvider = remember(area) { NearSelection(area, gap) }) {
            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.inverseSurface, shadowElevation = 8.dp) {
                Row {
                    TextAction.entries.forEach { action ->
                        TextButton(onClick = { menu.take().let { if (it.isNotEmpty()) onAction(action, it) } }) {
                            Text(action.label, color = MaterialTheme.colorScheme.inverseOnSurface)
                        }
                    }
                }
            }
        }
    }
}

/** Encima de la selección o, si no cabe, debajo de ella y de sus tiradores. */
private class NearSelection(private val area: Rect, private val gap: Int) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val x = (area.center.x - popupContentSize.width / 2).toInt().coerceIn(gap, (windowSize.width - popupContentSize.width - gap).coerceAtLeast(gap))
        val above = area.top.toInt() - popupContentSize.height - gap
        val y = if (above > gap * 4) above else (area.bottom.toInt() + gap * 4).coerceAtMost((windowSize.height - popupContentSize.height).coerceAtLeast(0))
        return IntOffset(x, y)
    }
}
