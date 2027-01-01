package com.parlalab.app.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.parlalab.app.R
import com.parlalab.app.ui.common.*

@Composable
fun HomeScreen(onRoleplay: () -> Unit, onQa: () -> Unit, onChat: () -> Unit, onQuick: () -> Unit, onStats: () -> Unit, onSettings: () -> Unit) = Screen(
    title = "ParlaLab", onBack = null,
    actions = {
        IconButton(onClick = onStats) { AppIcon(R.drawable.ic_stats, "Progreso") }
        IconButton(onClick = onSettings) { AppIcon(R.drawable.ic_settings, "Ajustes") }
    }
) { padding ->
    FormList(padding) {
        item { Text("¿Qué practicamos hoy?", style = MaterialTheme.typography.headlineMedium) }
        item { ModeCard("Roleplay", "Interpreta un personaje y conversa con los demás.", R.drawable.ic_people, meaning.characters[0], onRoleplay) }
        item { ModeCard("Question & Answer", "Escucha preguntas y respóndelas con tus palabras.", R.drawable.ic_question, meaning.question, onQa) }
        item { ModeCard("Conversación con IA", "Chatea en inglés del tema que quieras, por voz o por texto.", R.drawable.ic_chat, meaning.answer, onChat) }
        item { ModeCard("Diálogo rápido con IA", "La IA escribe una oración con cada palabra de tu lista y tú la repites.", R.drawable.ic_bolt, meaning.characters[1], onQuick) }
    }
}

@Composable
private fun ModeCard(title: String, detail: String, @DrawableRes icon: Int, color: Color, onClick: () -> Unit) = Surface(
    onClick = onClick, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer
) {
    Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        AppIcon(icon, null, Modifier.size(40.dp), tint = color)
        Column {
            Text(title, style = MaterialTheme.typography.titleLarge, color = color)
            Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
