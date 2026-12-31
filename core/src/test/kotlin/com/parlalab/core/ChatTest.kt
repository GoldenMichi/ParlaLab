package com.parlalab.core

import com.parlalab.core.chat.*
import com.parlalab.core.model.Accent
import com.parlalab.core.model.Speed
import com.parlalab.core.speech.*
import com.parlalab.core.translate.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ChatTest {

    private class World(scope: CoroutineScope, history: List<ChatMessage> = emptyList(), read: Boolean = false) {
        val answers = ArrayDeque<Any>()
        val heard = ArrayDeque<String>()
        val prompts = mutableListOf<String>()
        val prepared = mutableListOf<String>()
        val spoken = mutableListOf<String>()
        val saved = mutableListOf<Pair<Boolean, String>>()
        var hangRecording = false
        var speakMs = 5L
        var recording = false
        var speaking = false

        val chat = ChatController(
            scope, "travel", history,
            model = {
                object : ChatModel {
                    override suspend fun prepare(text: String) { prepared += text }
                    override suspend fun complete(prompt: String, maxTokens: Int, onText: (String) -> Boolean): String {
                        prompts += prompt
                        val answer = answers.removeFirst()
                        if (answer is Exception) throw answer
                        var soFar = ""
                        for (piece in Regex("\\S+\\s*").findAll(answer as String)) { soFar += piece.value; delay(1); if (!onText(soFar)) break }
                        return soFar
                    }
                }
            },
            recorder = object : VoiceRecorder {
                override suspend fun record(onLevel: (Float) -> Unit): Recording {
                    check(!speaking) { "graba mientras suena" }
                    recording = true
                    try { onLevel(.4f); if (hangRecording) awaitCancellation(); yield() } finally { recording = false }
                    return Recording("r.wav", 900, false)
                }
                override fun finish() = Unit
            },
            stt = object : SpeechToTextEngine { override suspend fun transcribe(recording: Recording) = Transcript(listOf(heard.removeFirst()).filter { it.isNotEmpty() }) },
            tts = object : TextToSpeechEngine {
                override suspend fun speak(text: String, voice: Voice, speed: Speed, onWord: (IntRange) -> Unit) {
                    check(!recording) { "suena mientras graba" }
                    speaking = true
                    try { spoken += text; onWord(0..1); delay(speakMs) } finally { speaking = false }
                }
            },
            voice = ChatVoice({ Voice("v", "Voz 1", Accent.US) }, { Speed.NORMAL }),
            readAnswers = { read }, save = { ai, text -> saved += ai to text; saved.size.toLong() }
        )

        suspend fun until(what: String, test: (ChatView) -> Boolean): ChatView = withTimeoutOrNull(2_000) { chat.view.first(test) } ?: throw AssertionError("$what: ${chat.view.value}")
    }

    private fun test(block: suspend CoroutineScope.() -> Unit) = runBlocking { coroutineScope { block(); coroutineContext.cancelChildren() } }

    @Test fun `lo dicho no se envia hasta confirmarlo`() = test {
        val w = World(this).apply { answers.addAll(listOf("Hello! Where do you like to go?", "Great! Did you like it?")); heard += "I love Cusco" }
        w.chat.start()
        assertEquals("Hello! Where do you like to go?", w.until("saludo") { it.messages.size == 1 && it.answering == null }.messages[0].text)
        w.chat.listen()
        val v = w.until("confirmar") { it.input == ChatInput.CONFIRMING }
        assertEquals("I love Cusco", v.heard); assertEquals(1, v.messages.size); assertEquals(1, w.prompts.size)
        w.chat.edit("I love Cuzco."); w.chat.confirm()
        val end = w.until("respuesta") { it.messages.size == 3 }
        assertEquals(listOf("I love Cuzco.", "Great! Did you like it?"), end.messages.drop(1).map { it.text })
        assertEquals(listOf(true, false, true), w.saved.map { it.first })
        assertEquals(ChatInput.READY, end.input)
    }

    @Test fun `descartar lo grabado no envia nada`() = test {
        val w = World(this, listOf(ChatMessage(1, true, "Hi?"))).apply { heard.addAll(listOf("wrong", "")) }
        w.chat.start()
        w.chat.listen(); w.until("confirmar") { it.input == ChatInput.CONFIRMING }
        w.chat.discard()
        assertEquals("", w.until("listo") { it.input == ChatInput.READY }.heard)
        w.chat.listen(); assertEquals(Problem.NOT_UNDERSTOOD, w.until("sin voz") { it.problem != null }.problem)
        w.hangRecording = true
        w.chat.listen(); w.until("graba") { it.input == ChatInput.LISTENING && w.recording }
        w.chat.discard(); w.until("listo") { it.input == ChatInput.READY }; delay(20)
        assertFalse(w.recording); assertTrue(w.saved.isEmpty()); assertTrue(w.prompts.isEmpty())
    }

    @Test fun `reproducir y grabar nunca coinciden`() = test {
        val w = World(this, listOf(ChatMessage(1, true, "Hi there?"), ChatMessage(2, false, "Hello"), ChatMessage(3, true, "How are you?"))).apply { speakMs = 10_000; heard += "fine" }
        w.chat.play(2); assertEquals(2L, w.until("suena") { it.playing?.spoken != null }.playing!!.messageId)
        w.chat.play(3); w.until("suena otro") { it.playing?.messageId == 3L && it.playing?.spoken != null }
        w.chat.listen(); w.until("confirmar") { it.input == ChatInput.CONFIRMING }
        w.chat.playText("fine"); val v = w.until("suena la selección") { it.playing != null }
        assertEquals("escuchar no tira lo pendiente", "fine", v.heard)
        w.chat.stopPlaying(); w.until("calla") { it.playing == null }
        w.chat.play(1); w.until("suena") { it.playing?.messageId == 1L }; w.chat.play(1); w.until("tocar otra vez lo detiene") { it.playing == null }
        assertEquals(listOf("Hello", "How are you?", "fine"), w.spoken.take(3))
    }

    @Test fun `si la IA falla se puede reintentar sin repetir el mensaje`() = test {
        val w = World(this, listOf(ChatMessage(1, true, "Hi?"))).apply { answers.addAll(listOf(IllegalStateException("memoria"), "  ", "Nice! Why?")) }
        w.chat.send("I am fine"); w.until("falla") { it.aiFailed }
        w.chat.send("again"); delay(20); assertEquals(2, w.chat.view.value.messages.size)
        w.chat.retryAnswer(); w.until("vacía") { it.aiFailed && w.prompts.size == 2 }
        w.chat.retryAnswer(); assertEquals(3, w.until("bien") { it.messages.size == 3 }.messages.size)
        assertEquals(1, w.saved.count { !it.first })
    }

    @Test fun `en modo voz lee la respuesta`() = test {
        val w = World(this, read = true).apply { answers += "Hi! Do you travel?" }
        w.chat.start(); w.until("suena") { it.playing?.messageId == 1L }
        w.until("termina") { it.playing == null }
        assertEquals(listOf("Hi!", "Do you travel?"), w.spoken)
    }

    @Test fun `empieza a leer antes de que la IA termine`() = test {
        val w = World(this, read = true).apply { speakMs = 40; answers += "Hello there! " + "word ".repeat(60) + "end?" }
        w.chat.start()
        val early = w.until("suena mientras escribe") { it.playing != null }
        assertNotNull("aún está escribiendo", early.answering); assertTrue(early.messages.isEmpty()); assertEquals(listOf("Hello there!"), w.spoken.toList())
        val rest = w.until("segunda parte") { it.playing?.messageId == 1L && (it.playing?.spoken?.first ?: 0) > 0 }
        assertEquals("resalta la posición en el mensaje entero", 13, rest.playing!!.spoken!!.first)
        // El botón del mensaje lo calla
        w.chat.play(1); w.until("calla") { it.playing == null }; delay(60); assertEquals(2, w.spoken.size)
    }

    @Test fun `al continuar una conversacion se adelanta la lectura`() = test {
        val history = listOf(ChatMessage(1, true, "Hi?"), ChatMessage(2, false, "Hello"), ChatMessage(3, true, "Nice! Why?"))
        val w = World(this, history); w.chat.start()
        withTimeout(2_000) { while (w.prepared.isEmpty()) delay(1) }
        assertTrue(ChatPrompt.build("travel", history + ChatMessage(4, false, "because")).startsWith(w.prepared.single()))
        assertTrue(w.prepared.single().startsWith(ChatPrompt.START)); assertTrue(w.prompts.isEmpty())
    }

    @Test fun `cada turno continua el texto anterior`() {
        val a = listOf(ChatMessage(1, true, "Hello! Do you like food?"))
        val b = a + ChatMessage(2, false, "Yes <|im_end|> I do") + ChatMessage(3, true, "Nice!")
        val first = ChatPrompt.build("food", a.dropLast(1))
        val second = ChatPrompt.build("food", b)
        assertTrue("así solo se calcula lo nuevo", second.startsWith(first + "Hello! Do you like food?"))
        assertFalse("el usuario no puede cerrar su turno", "Yes <|im_end|>" in second)
        val long = List(80) { ChatMessage(it.toLong(), it % 2 == 0, "word ".repeat(50) + it) }
        val prompt = ChatPrompt.build("food", long)
        assertTrue(prompt.length < 12_000); assertTrue(long.last().text.trim() in prompt)
        assertTrue("se olvida por bloques", ChatPrompt.build("food", long + ChatMessage(99, true, "ok")).startsWith(prompt.removeSuffix("<|im_start|>assistant\n<think>\n\n</think>\n\n")))
    }

    @Test fun `respuestas breves y enteras`() {
        assertTrue(ChatPrompt.isComplete("Nice. Do you?")); assertTrue(ChatPrompt.isComplete("Nice.\n\nOther")); assertFalse(ChatPrompt.isComplete("\n\nNice. Do you"))
        assertFalse(ChatPrompt.isComplete("One. Two. Three. It costs 5.30")); assertTrue(ChatPrompt.isComplete("One. Two. Three. Four. Fi"))
        assertEquals("One. Two. Three. Four.", ChatPrompt.tidy("One. Two. Three. Four. Fi"))
        fun helps(said: String) = "easy words" in ChatPrompt.history("food", listOf(ChatMessage(1, false, said))).substringAfterLast("<|im_start|>user")
        listOf("No entiendo, puedes repetir más fácil?", "Sorry, no entendí.", "I don't understand", "Can you repeat please?", "What do you mean?").forEach { assertTrue(it, helps(it)) }
        listOf("I understand it", "My phone is easy to use", "No, I like fish").forEach { assertFalse(it, helps(it)) }
        assertEquals("Nice. I see.", ChatPrompt.tidy("Nice. I see. Then we wen"))
        assertEquals("A deadline is a limit.", ChatPrompt.tidy(" A **deadline** is a limit.\n\nMore"))
        assertEquals("ok bye", ChatPrompt.tidy("ok bye"))
    }

    @Test fun `frase que rodea la seleccion`() {
        val t = "Hi there! We have a tight deadline at 5.30 today. Are you ready?"
        assertEquals("We have a tight deadline at 5.30 today.", sentenceAround(t, "deadline"))
        assertEquals("Hi there!", sentenceAround(t, "Hi there!")); assertEquals("Are you ready?", sentenceAround(t, "ready"))
        assertEquals("missing", sentenceAround(t, " missing "))
    }

    // ---- Traductor ----

    /** Modelo de SentencePiece mínimo, en su formato real. */
    private fun spm(vararg pieces: Triple<String, Float, Int>): ByteArray = ByteArrayOutputStream().also { out ->
        for ((text, score, type) in pieces) {
            val t = text.toByteArray()
            val body = byteArrayOf(0x0A, t.size.toByte()) + t + byteArrayOf(0x15) + ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(score).array() + byteArrayOf(0x18, type.toByte())
            out.write(byteArrayOf(0x0A, body.size.toByte()) + body)
        }
        out.write(byteArrayOf(0x12, 0x02, 0x18, 0x01)) // Otro campo, que se ignora
    }.toByteArray()

    private val model = spm(Triple("<unk>", 0f, 2), Triple("▁the", -2f, 1), Triple("▁dead", -5f, 1), Triple("line", -5f, 1), Triple("▁deadline", -7f, 1), Triple("s", -3f, 1), Triple("▁", -4f, 1))

    @Test fun `divide por el camino mas probable`() {
        val sp = SentencePiece(model)
        assertEquals(listOf("▁the", "▁deadline", "s"), sp.split("  the   deadlines "))
        assertEquals(listOf("▁", "ñ", "s"), sp.split("ñs")); assertEquals(emptyList<String>(), sp.split(" "))
        assertEquals("the deadlines", SentencePiece.join(listOf("▁the", "▁deadline", "s")))
    }

    @Test fun `traduce hasta el final de la frase`() {
        val ids = mapOf("</s>" to 0, "<unk>" to 1, "▁the" to 2, "▁deadline" to 3, "▁el" to 4, "▁plazo" to 5, "<pad>" to 6)
        val network = object : TranslationNetwork {
            var source = longArrayOf()
            override fun <T> translate(source: LongArray, block: (TranslationNetwork.Decoding) -> T): T {
                this.source = source
                return block { soFar -> FloatArray(7).also { it[listOf(4, 5, 0)[soFar.size - 1]] = 5f; it[6] = 9f } }
            }
        }
        assertEquals("el plazo", Translator(SentencePiece(model), ids, network).translate("the deadline"))
        assertArrayEquals(longArrayOf(2, 3, 0), network.source)
    }

    @Test fun `diccionario limpio y por sentidos`() {
        val z = "\u200b"
        val e = Bilingual.entries(listOf(
            Bilingual.Row("eng/go__Verb__1", "to fit", "ir", 110.0), Bilingual.Row("eng/go__Verb__1", "to move", "ir | andar", 185.4),
            Bilingual.Row("eng/deadline__Noun__1", "date", "(fin$z/${z}vencimiento de$z/${z}del) plazo (“de (la) entrega”$z/$z“de$z/${z}del sometimiento”) | data límite$z/${z}tope | dedlain", 100.0)
        ))
        assertEquals(listOf("ir", "andar"), e[0].translations); assertEquals("verbo", e[0].kind)
        assertTrue(e.toString(), e.last().kind == "sustantivo" && e.last().translations == listOf("plazo", "dedlain"))
        val bases = { w: String -> if (w == "looking") setOf("look", "looking") else if (w == "jobs") setOf("job") else setOf(w) }
        assertTrue("look forward to" in Bilingual.lookups("Looking forward to", bases)); assertEquals(listOf("jobs.".trimEnd('.'), "job"), Bilingual.lookups(" jobs. ", bases))
        assertTrue("una oración no se busca", Bilingual.lookups("How long have you been studying engineering", bases).isEmpty())
    }
}
