package com.parlalab.app.ui.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.parlalab.app.R
import com.parlalab.app.ui.common.*
import com.parlalab.app.ui.meaning
import com.parlalab.app.ui.practice.MicLevel
import com.parlalab.app.ui.practice.PermissionButton
import com.parlalab.app.ui.practice.problemText
import com.parlalab.core.chat.*
import com.parlalab.core.grammar.GrammarReview
import com.parlalab.core.grammar.TextPart
import com.parlalab.core.speech.Problem

@Composable
fun ChatScreen(model: ChatViewModel, onBack: () -> Unit) {
    val topic by model.topic.collectAsStateWithLifecycle()
    val controller by model.controller.collectAsStateWithLifecycle()
    val settings by model.settings.collectAsStateWithLifecycle()
    val tense by model.tense.collectAsStateWithLifecycle()
    val chat = controller ?: return Screen(topic, onBack) { }
    val view by chat.view.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { chat.silence() }

    Screen(
        topic, onBack,
        actions = {
            if (settings.chatVoice) IconButton(onClick = { model.setVoice(false) }) { AppIcon(R.drawable.ic_keyboard, "Responder por texto") }
            else IconButton(onClick = { model.setVoice(true) }) { AppIcon(R.drawable.ic_mic, "Responder por voz") }
        },
        bottomBar = { Composer(view, chat, voice = settings.chatVoice) }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            // El de la última pregunta, o el de la que se está escribiendo
            val asked = view.messages.count { it.fromAi }
            tense?.at(if (view.answering != null) asked else maxOf(asked - 1, 0), model.id)?.let { TenseStrip(it) }
            Messages(view, chat, model, hideAi = settings.chatAiVoice)
        }
    }

    MeaningDialog(model.help, view.playing != null, onStop = chat::stopPlaying, onPlay = chat::playText)
    CardDialog(model.help)
}

/** El tiempo de la pregunta actual, siempre a la vista. */
@Composable
private fun TenseStrip(tense: Tense) = Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.secondaryContainer) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text("${tense.label} · ${tense.form}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSecondaryContainer)
    }
}

/** Con [hideAi], los mensajes de la IA son de audio y su texto solo aparece si se pide. */
@Composable
private fun Messages(view: ChatView, chat: ChatController, model: ChatViewModel, hideAi: Boolean) {
    val list = rememberLazyListState()
    val translations by model.help.translations.collectAsStateWithLifecycle()
    val revealed by model.revealed.collectAsStateWithLifecycle()
    val count = view.messages.size + if (view.answering != null || view.aiFailed) 1 else 0
    // Sigue el final mientras la IA escribe.
    LaunchedEffect(count, view.answering?.length?.div(30)) { if (count > 0) list.animateScrollToItem(count - 1, Int.MAX_VALUE / 2) }

    // La traducción del último mensaje queda por debajo del borde si no se baja.
    val lastTranslation = view.messages.lastOrNull()?.let { translations[it.id] }
    LaunchedEffect(lastTranslation) { if (lastTranslation != null && count > 0) list.animateScrollToItem(count - 1, Int.MAX_VALUE / 2) }

    LazyColumn(
        Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(view.messages, key = { it.id }) { message ->
            val playing = view.playing?.takeIf { it.messageId == message.id }
            Bubble(message.fromAi) {
                if (hideAi && message.fromAi && message.id !in revealed) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Mensaje de audio", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = { model.reveal(message.id) }) { Text("Mostrar texto") }
                } else SelectableText(message.text, playing?.spoken, meaning.question, MaterialTheme.typography.bodyLarge) { action, selection ->
                    when (action) {
                        TextAction.PLAY -> chat.playText(selection)
                        TextAction.MEANING -> model.help.explain(selection, message.text)
                        TextAction.ANKI -> model.help.makeCard(selection, message.text)
                    }
                }
                TextButtons("mensaje", translations[message.id], onTranslate = { model.help.translate(message.id, message.text) }, playing = playing != null) { chat.play(message.id) }
            }
        }
        if (view.answering != null) item {
            Bubble(fromAi = true) {
                val text = view.answering.orEmpty()
                val loading by model.loading.collectAsStateWithLifecycle(null)
                if (text.isNotEmpty() && !hideAi) Text(text, style = MaterialTheme.typography.bodyLarge)
                else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Hint(loading?.let { "Abriendo la IA… ${(it * 100).toInt()} %" } ?: if (hideAi && text.isNotEmpty()) "Hablando…" else "Escribiendo…")
                }
            }
        }
        if (view.aiFailed) item {
            Panel(color = MaterialTheme.colorScheme.errorContainer) {
                Text("La IA no pudo responder. Puede faltar memoria: cierra otras apps y reintenta.", color = MaterialTheme.colorScheme.onErrorContainer)
                Button(onClick = chat::retryAnswer) { Text("Reintentar") }
            }
        }
    }
}

/** Traducción de un texto y, debajo, los botones de traducir y reproducir. [what] es lo que se traduce: «mensaje», «oración». */
@Composable
internal fun ColumnScope.TextButtons(what: String, translation: Translation?, onTranslate: () -> Unit, playing: Boolean, canPlay: Boolean = true, onPlay: () -> Unit) {
    if (translation != null) Translated(translation)
    Row(Modifier.align(Alignment.End)) {
        IconButton(onClick = onTranslate, Modifier.size(40.dp)) {
            AppIcon(R.drawable.ic_translate, if (translation?.failed == false) "Ocultar traducción" else "Traducir $what", tint = if (translation != null) MaterialTheme.colorScheme.primary else LocalContentColor.current)
        }
        IconButton(onClick = onPlay, Modifier.size(40.dp), enabled = canPlay) {
            if (playing) AppIcon(R.drawable.ic_pause, "Detener") else AppIcon(R.drawable.ic_volume, "Reproducir $what")
        }
    }
}

@Composable
private fun Translated(translation: Translation) = Column(Modifier.padding(top = 8.dp, end = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    when {
        translation.failed -> Hint("No se pudo traducir. Toca otra vez para reintentar.")
        translation.text == null -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        else -> Text(translation.text, style = MaterialTheme.typography.bodyMedium, fontStyle = FontStyle.Italic)
    }
}

@Composable
private fun Bubble(fromAi: Boolean, content: @Composable ColumnScope.() -> Unit) = Box(Modifier.fillMaxWidth()) {
    Surface(
        Modifier.align(if (fromAi) Alignment.CenterStart else Alignment.CenterEnd).padding(start = if (fromAi) 0.dp else 40.dp, end = if (fromAi) 40.dp else 0.dp),
        shape = RoundedCornerShape(20.dp, 20.dp, if (fromAi) 20.dp else 4.dp, if (fromAi) 4.dp else 20.dp),
        color = if (fromAi) MaterialTheme.colorScheme.surfaceContainer else MaterialTheme.colorScheme.primaryContainer
    ) { Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp).width(IntrinsicSize.Max), content = content) }
}

/** Zona inferior: hablar o escribir. Si la respuesta tiene errores gramaticales, aquí se muestran antes de enviarla. */
@Composable
private fun Composer(view: ChatView, chat: ChatController, voice: Boolean) = Surface(color = MaterialTheme.colorScheme.surfaceContainer, shadowElevation = 8.dp) {
    var draft by rememberSaveable { mutableStateOf("") }
    Column(
        Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        view.problem?.let { problem ->
            Text(problemText(problem, view.problemDetail), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = meaning.bad)
            if (problem == Problem.MIC_PERMISSION) PermissionButton { chat.dismissProblem(); chat.listen() }
        }
        when (view.input) {
            ChatInput.LISTENING -> {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    MicLevel(view.micLevel)
                    Text("Habla ahora", style = MaterialTheme.typography.titleMedium)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = chat::discard, Modifier.weight(1f)) { Text("Cancelar") }
                    Button(onClick = chat::finishSpeaking, Modifier.weight(1f)) { Text("Terminé") }
                }
            }
            ChatInput.UNDERSTANDING -> Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Text("Entendiendo tu voz…")
            }
            ChatInput.CHECKING -> Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Text("Revisando tu respuesta…")
            }
            ChatInput.REVIEWING -> view.review?.let { review ->
                Review(review, playing = view.playing != null, onPlay = { if (view.playing != null) chat.stopPlaying() else chat.playText(review.corrected) })
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { if (voice) chat.listen() else { draft = review.text; chat.discard() } }, Modifier.weight(1f)) {
                        AppIcon(if (voice) R.drawable.ic_mic else R.drawable.ic_keyboard, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(if (voice) "Repetir" else "Corregir")
                    }
                    Button(onClick = chat::sendAnyway, Modifier.weight(1f)) {
                        AppIcon(R.drawable.ic_send, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Enviar")
                    }
                }
            }
            ChatInput.READY -> if (voice) Button(onClick = chat::listen, Modifier.fillMaxWidth(), enabled = view.canWrite) {
                AppIcon(R.drawable.ic_mic, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)); Text("Hablar")
            } else TypedMessage(draft, { draft = it }, view, chat)
        }
    }
}

/** Lo que se dijo, cómo sería correcto y por qué. */
@Composable
private fun Review(review: GrammarReview, playing: Boolean, onPlay: () -> Unit) = Column(
    Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState()).semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(6.dp)
) {
    Text(if (review.errors.size == 1) "Hay 1 error gramatical" else "Hay ${review.errors.size} errores gramaticales", style = MaterialTheme.typography.titleMedium)
    Hint("Tu respuesta")
    Text(marked(review.said, SpanStyle(color = meaning.bad, textDecoration = TextDecoration.LineThrough)))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Hint("Corregida")
            Text(marked(review.better, SpanStyle(color = meaning.good, fontWeight = FontWeight.Bold)))
        }
        IconButton(onClick = onPlay) { if (playing) AppIcon(R.drawable.ic_pause, "Detener") else AppIcon(R.drawable.ic_volume, "Reproducir corrección") }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    review.errors.forEach { Text("• ${it.explanation}", style = MaterialTheme.typography.bodyMedium) }
}

private fun marked(parts: List<TextPart>, style: SpanStyle) = buildAnnotatedString { parts.forEach { if (it.changed) withStyle(style) { append(it.text) } else append(it.text) } }

@Composable
private fun TypedMessage(text: String, onChange: (String) -> Unit, view: ChatView, chat: ChatController) {
    val ready = text.isNotBlank() && view.canWrite
    fun send() { if (ready) { chat.send(text); onChange("") } }
    OutlinedTextField(
        text, onChange, Modifier.fillMaxWidth(), placeholder = { Text("Escribe en inglés") }, maxLines = 5, shape = RoundedCornerShape(24.dp),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { send() }),
        trailingIcon = { IconButton(onClick = ::send, enabled = ready) { AppIcon(R.drawable.ic_send, "Enviar") } }
    )
}
