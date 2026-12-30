package com.parlalab.app.ui.chat

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.AnnotatedString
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

@Composable
fun SelectableText(text: AnnotatedString, style: TextStyle, onAction: (TextAction, String) -> Unit) {
    val menu = remember { SelectionMenu() }
    val gap = with(LocalDensity.current) { 12.dp.roundToPx() }
    CompositionLocalProvider(LocalTextToolbar provides menu, LocalClipboardManager provides menu) {
        SelectionContainer { Text(text, style = style) }
    }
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
        val x = (area.center.x - popupContentSize.width / 2).toInt().coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0))
        val above = area.top.toInt() - popupContentSize.height - gap
        val y = if (above > gap * 4) above else (area.bottom.toInt() + gap * 4).coerceAtMost((windowSize.height - popupContentSize.height).coerceAtLeast(0))
        return IntOffset(x, y)
    }
}
