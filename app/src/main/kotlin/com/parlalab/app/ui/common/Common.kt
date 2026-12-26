package com.parlalab.app.ui.common

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.speech.tts.TextToSpeech
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.parlalab.app.R
import com.parlalab.app.ui.meaning
import com.parlalab.core.parser.ParseIssue

@Composable
fun AppIcon(@DrawableRes id: Int, description: String?, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) =
    Icon(painterResource(id), description, modifier, tint)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Screen(
    title: String,
    onBack: (() -> Unit)?,
    actions: @Composable RowScope.() -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit
) = Scaffold(
    topBar = {
        TopAppBar(
            title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { if (onBack != null) IconButton(onClick = onBack) { AppIcon(R.drawable.ic_back, "Volver") } },
            actions = actions
        )
    },
    bottomBar = bottomBar,
    content = content
)

/** Lista con márgenes cómodos y ancho máximo, para que en tabletas no se estire. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FormList(padding: PaddingValues, content: LazyListScope.() -> Unit) =
    Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            Modifier.widthIn(max = 720.dp).fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content
        )
    }

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.padding(top = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleMedium)

@Composable
fun Hint(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
fun Panel(modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.surfaceContainer, content: @Composable ColumnScope.() -> Unit) =
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = color) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }

data class Choice<T>(val value: T, val label: String, val detail: String? = null)

@Composable
fun <T> RadioChoices(options: List<Choice<T>>, selected: T, onSelect: (T) -> Unit) = Column(Modifier.selectableGroup()) {
    options.forEach { option ->
        Row(
            Modifier.fillMaxWidth()
                .selectable(selected = option.value == selected, role = Role.RadioButton, onClick = { onSelect(option.value) })
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            RadioButton(selected = option.value == selected, onClick = null)
            Column(Modifier.weight(1f)) {
                Text(option.label)
                if (option.detail != null) Hint(option.detail)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> ChipChoices(options: List<Choice<T>>, selected: T, onSelect: (T) -> Unit) =
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { option ->
            FilterChip(selected = option.value == selected, onClick = { onSelect(option.value) }, label = { Text(option.label) })
        }
    }

@Composable
fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit, detail: String? = null) = Row(
    Modifier.fillMaxWidth().toggleable(value = checked, role = Role.Switch, onValueChange = onChange).padding(vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
) {
    Column(Modifier.weight(1f)) {
        Text(label)
        if (detail != null) Hint(detail)
    }
    Switch(checked = checked, onCheckedChange = null)
}

@Composable
fun Issues(issues: List<ParseIssue>) {
    if (issues.isEmpty()) return
    val blocking = issues.any { it.blocking }
    Panel(color = if (blocking) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer) {
        val color = if (blocking) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer
        Text(if (blocking) "Corrige esto para continuar" else "Revisa esto antes de empezar", color = color, style = MaterialTheme.typography.titleSmall)
        issues.forEach { Text(it.message, color = color, style = MaterialTheme.typography.bodyMedium) }
    }
}

@Composable
fun scoreColor(score: Int): Color = when {
    score >= 80 -> meaning.good
    score >= 60 -> meaning.fair
    else -> meaning.bad
}

/** Sin voz en inglés no hay audio que escuchar: se lleva al usuario a instalarla. */
@Composable
fun MissingVoices() {
    val context = LocalContext.current
    Panel(color = MaterialTheme.colorScheme.secondaryContainer) {
        Text("Falta una voz en inglés", color = MaterialTheme.colorScheme.onSecondaryContainer, style = MaterialTheme.typography.titleMedium)
        Text("Es gratis. Instala el inglés que elegiste (Estados Unidos o Reino Unido) y vuelve aquí.", color = MaterialTheme.colorScheme.onSecondaryContainer)
        Button(onClick = { openVoiceInstaller(context) }) { Text("Instalar voces") }
    }
}

fun openVoiceInstaller(context: Context) {
    for (action in listOf(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA, "com.android.settings.TTS_SETTINGS", Settings.ACTION_SETTINGS)) {
        try {
            context.startActivity(Intent(action))
            return
        } catch (e: ActivityNotFoundException) {
            continue
        }
    }
}
