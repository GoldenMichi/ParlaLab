package com.parlalab.app.ui.chat

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.parlalab.app.chat.AiState
import com.parlalab.app.chat.AiVariant
import com.parlalab.app.ui.common.*

private val AiVariant.label: String get() = if (this == AiVariant.FULL) "IA completa" else "IA ligera"
private val AiVariant.size: String get() = if (this == AiVariant.FULL) "1.3 GB" else "0.6 GB"

private const val KEEPS_BOTH = "Tendrás las dos instaladas y podrás cambiar aquí cuando quieras. Instala el archivo nuevo, que termina en «v2»: los descargados antes pueden reemplazar a la otra IA."

/**
 * Cambia entre la IA completa y la ligera. [chosen] puede no estar instalada todavía:
 * entonces se ofrece su descarga y se sigue usando la que haya.
 */
@Composable
fun AiPicker(state: AiState, chosen: AiVariant?, onChoose: (AiVariant) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    val active = state.active ?: return@Column
    val selected = chosen ?: active
    fun detail(variant: AiVariant, text: String) = if (variant in state.installed) "Instalada. $text" else "Sin instalar (${variant.size}). $text"
    SectionTitle("Inteligencia artificial")
    RadioChoices(
        listOf(
            Choice(AiVariant.FULL, AiVariant.FULL.label, detail(AiVariant.FULL, "Conversa mejor, pero necesita 6 GB de memoria")),
            Choice(AiVariant.LIGHT, AiVariant.LIGHT.label, detail(AiVariant.LIGHT, "Responde antes y ocupa menos, con más errores"))
        ), selected, onChoose
    )
    if (selected !in state.installed) Panel {
        Text("Falta instalar la ${selected.label}. Mientras tanto se usa la ${active.label}.")
        DownloadAi(selected, main = true)
        Hint(KEEPS_BOTH)
    } else if (selected == AiVariant.FULL && !state.suggestsFull) {
        Hint("Tu teléfono tiene menos de 6 GB de memoria: la completa puede ir lenta o cerrarse.")
    }
    if (selected in state.installed) AiVariant.entries.firstOrNull { it !in state.installed }?.let { missing ->
        DownloadAi(missing, main = false)
        Hint(KEEPS_BOTH)
    }
    state.speed?.let { Hint("Última respuesta: empezó en %.1f s y escribió unas %.0f palabras por segundo (%d hilos, %s).".format(it.firstMs / 1000f, it.pieces * .75f, it.threads, it.variant)) }
    if (state.installed.size > 1) Hint("Para liberar espacio, desinstala la que no uses desde los ajustes de Android.")
}

@Composable
fun DownloadAi(variant: AiVariant, main: Boolean) {
    val context = LocalContext.current
    val label = "Descargar ${variant.label} (${variant.size})"
    if (main) Button({ openLink(context, variant.url) }, Modifier.fillMaxWidth()) { Text(label) }
    else OutlinedButton({ openLink(context, variant.url) }, Modifier.fillMaxWidth()) { Text(label) }
}

private fun openLink(context: Context, url: String) {
    try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (e: ActivityNotFoundException) { /* Sin navegador no hay cómo descargar */ }
}
