package com.parlalab.core

import com.parlalab.core.chat.*
import com.parlalab.core.grammar.GrammarError
import com.parlalab.core.grammar.GrammarReview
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

    private class World(scope: CoroutineScope, history: List<ChatMessage> = emptyList(), read: Boolean = false, tense: (Int) -> Tense? = { null }) {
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
        /** Respuesta → corrección; lo demás está bien escrito. */
        var errors = mapOf<String, String>()
        var checkFails = false

        val chat = ChatController(
            scope, "travel", tense, history,
            model = {
                object : ChatModel {
                    override suspend fun prepare(text: String) { prepared += text }
                    override suspend fun complete(prompt: String, maxTokens: Int, onText: (String) -> Boolean): String {
                        prompts += prompt
                        val answer = answers.removeFirst()
                        if (answer is Exception) throw answer
                        var soFar = ""
                        for (piece in Regex("\\s*\\S+\\s*").findAll(answer as String)) { soFar += piece.value; delay(1); if (!onText(soFar)) break }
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
            readAnswers = { read },
            check = { said -> if (checkFails) error("sin corrector"); errors[said]?.let { GrammarReview(said, it, emptyList(), emptyList(), listOf(GrammarError("go", "went", "pasado"))) } }, save = { ai, text -> saved += ai to text; saved.size.toLong() }
        )

        suspend fun until(what: String, test: (ChatView) -> Boolean): ChatView = withTimeoutOrNull(2_000) { chat.view.first(test) } ?: throw AssertionError("$what: ${chat.view.value}")
    }

    private fun test(block: suspend CoroutineScope.() -> Unit) = runBlocking { coroutineScope { block(); coroutineContext.cancelChildren() } }

    @Test fun `lo dicho se envia al terminar de hablar`() = test {
        val w = World(this).apply { answers.addAll(listOf("Hello! Where do you like to go?", "Great! Did you like it?")); heard += "I love Cusco" }
        w.chat.start()
        assertEquals("Hello! Where do you like to go?", w.until("saludo") { it.messages.size == 1 && it.answering == null }.messages[0].text)
        w.chat.listen()
        val end = w.until("respuesta") { it.messages.size == 3 }
        assertEquals(listOf("I love Cusco", "Great! Did you like it?"), end.messages.drop(1).map { it.text })
        assertEquals(listOf(true, false, true), w.saved.map { it.first })
        assertEquals(ChatInput.READY, end.input)
    }

    @Test fun `con errores se puede repetir o enviar`() = test {
        val w = World(this, listOf(ChatMessage(1, true, "Hi?"))).apply {
            errors = mapOf("I go yesterday" to "I went yesterday", "He go" to "He goes"); heard.addAll(listOf("I go yesterday", "I went yesterday")); answers.addAll(listOf("Nice! Why?", "Ok?", "Yes?"))
        }
        // Por voz: muestra los errores, se repite y, ya sin errores, se envía sola
        w.chat.listen(); val v = w.until("errores") { it.input == ChatInput.REVIEWING }
        assertEquals("I went yesterday", v.review!!.corrected); assertEquals(1, v.messages.size); assertTrue(w.saved.isEmpty())
        w.chat.playText(v.review!!.corrected); w.until("se puede oír la corrección") { it.playing != null }
        w.chat.silence(); assertEquals("salir un momento no pierde la revisión", ChatInput.REVIEWING, w.chat.view.value.input)
        w.chat.listen(); assertEquals(listOf("I went yesterday", "Nice! Why?"), w.until("respuesta") { it.messages.size == 3 }.messages.drop(1).map { it.text })
        // Por texto: se envía con sus errores
        w.chat.send("He go"); w.until("errores") { it.input == ChatInput.REVIEWING }; w.chat.sendAnyway()
        val end = w.until("enviado") { it.messages.size == 5 }; assertEquals("He go", end.messages[3].text); assertNull(end.review); assertEquals(ChatInput.READY, end.input)
        w.chat.send("He go"); w.until("errores") { it.input == ChatInput.REVIEWING }; w.chat.discard(); assertNull(w.chat.view.value.review); delay(20); assertEquals(5, w.chat.view.value.messages.size)
        // Si el corrector falla, la conversación sigue
        w.checkFails = true; w.chat.send("He go"); w.until("sin corrector") { it.messages.size == 7 }
    }

    @Test fun `cancelar o no entender no envia nada`() = test {
        val w = World(this, listOf(ChatMessage(1, true, "Hi?"))).apply { heard += "" }
        w.chat.start()
        w.chat.listen(); assertEquals(Problem.NOT_UNDERSTOOD, w.until("sin voz") { it.problem != null }.problem)
        w.hangRecording = true
        w.chat.listen(); w.until("graba") { it.input == ChatInput.LISTENING && w.recording }
        w.chat.discard(); w.until("listo") { it.input == ChatInput.READY }; delay(20)
        assertFalse(w.recording); assertTrue(w.saved.isEmpty()); assertTrue(w.prompts.isEmpty())
    }

    @Test fun `reproducir y grabar nunca coinciden`() = test {
        val w = World(this, listOf(ChatMessage(1, true, "Hi there?"), ChatMessage(2, false, "Hello"), ChatMessage(3, true, "How are you?"))).apply { speakMs = 10_000; hangRecording = true }
        w.chat.play(2); assertEquals(2L, w.until("suena") { it.playing?.spoken != null }.playing!!.messageId)
        w.chat.play(3); w.until("suena otro") { it.playing?.messageId == 3L && it.playing?.spoken != null }
        w.chat.listen(); w.until("graba") { it.input == ChatInput.LISTENING && w.recording }
        w.chat.playText("no"); delay(20); assertTrue("escuchar no tira lo que se dice", w.recording); w.chat.discard()
        w.chat.playText("fine"); w.until("suena la selección") { it.playing != null }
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
        assertEquals(0, sp.ids["<unk>"]); assertEquals(4, sp.ids["▁deadline"])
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

    @Test fun `la pregunta va en el tiempo elegido`() = test {
        val w = World(this, tense = { Tense.PAST_PERFECT }, read = true).apply {
            answers.addAll(listOf("Hello there! What is your name?", " done before your trip?", "Did you like it?", " been eating all day?", " visited Peru, or are you just talking?"))
        }
        w.chat.start()
        val v = w.until("saludo") { it.messages.size == 1 && it.playing == null }
        assertEquals("Hello there! What had you already done before your trip?", v.messages[0].text)
        assertEquals(listOf("Hello there!", "What had you already done before your trip?"), w.spoken)
        // Si la IA solo pregunta, sobra: la pregunta la empieza la app. Y si se sale del tiempo, se prueba con otra
        w.chat.send("I had packed."); assertEquals("How many times had you visited Peru?", w.until("respuesta") { it.messages.size == 3 }.messages[2].text)
    }

    @Test fun `si la IA nunca termina bien la pregunta se usa el ejemplo`() = test {
        val w = World(this, tense = { Tense.FUTURE_CONTINUOUS }).apply { answers.addAll(listOf("Nice.", " a teacher?", " going to eat?", " ")) }
        w.chat.start(); assertEquals("Nice. " + Tense.FUTURE_CONTINUOUS.example, w.until("saludo") { it.messages.size == 1 }.messages[0].text)
    }

    @Test fun `todos los tiempos salen antes de repetirse`() {
        assertEquals(14, TenseChoice.options.size); assertNull("libre", TenseChoice.NONE.at(3, 5)); TenseChoice.options.forEach { assertEquals(it, TenseChoice.of(it.id)) }
        assertNull(TenseChoice.of(null)); assertEquals(Tense.PAST_SIMPLE, TenseChoice(Tense.PAST_SIMPLE).at(7, 3))
        for (seed in 1L..200L) {
            val asked = (0 until 48).map { TenseChoice.ALL.at(it, seed) }
            asked.chunked(12).forEach { assertEquals(12, it.toSet().size) }
            assertTrue("sin dos seguidas iguales", asked.zipWithNext().none { (a, b) -> a == b })
        }
        assertTrue("el orden cambia entre conversaciones", (1L..5L).map { s -> (0 until 12).map { TenseChoice.ALL.at(it, s) } }.toSet().size == 5)
    }

    @Test fun `con todos cada respuesta cambia de tiempo`() = test {
        val w = World(this, tense = { TenseChoice.ALL.at(it, 9) }).apply { answers.addAll(List(6) { "no" }) }
        w.chat.start(); w.until("saludo") { it.messages.size == 1 }
        answersOf(w); w.chat.send("ok"); val v = w.until("respuesta") { it.messages.size == 3 }
        assertEquals(listOf(0, 1).map { TenseChoice.ALL.at(it, 9)!!.example }, v.messages.filter { it.fromAi }.map { it.text })
    }

    private fun answersOf(w: World) { w.answers.clear(); w.answers.addAll(List(6) { "no" }) }

    @Test fun `los doce tiempos`() {
        assertEquals(12, Tense.entries.size)
        for (t in Tense.entries) { assertTrue(t.name, t.openers.size >= 4); assertTrue(t.example.endsWith("?")) }
        assertTrue(Tense.PRESENT_PERFECT.accepts("Have you ever", " been to Lima?")); assertFalse(Tense.PRESENT_PERFECT.accepts("Have you ever", " been waiting here?"))
        assertFalse(Tense.FUTURE_PERFECT.accepts("By next week, will you have", " dinner at home?")); assertTrue(Tense.FUTURE_PERFECT.accepts("By next week, will you have", " already eaten it?"))
        assertFalse(Tense.FUTURE_SIMPLE.accepts("What will you", " be eating?")); assertFalse(Tense.FUTURE_SIMPLE.accepts("What will you", " have already eaten today?")); assertTrue(Tense.FUTURE_SIMPLE.accepts("What will you", " have for lunch?"))
        assertFalse(Tense.PAST_CONTINUOUS.accepts("Were you", " happy this morning?")); assertTrue(Tense.PAST_CONTINUOUS.accepts("Were you", " still working?"))
        assertFalse("«What did you» + «r friend»", Tense.PAST_SIMPLE.accepts("What did you", "r friend do?"))
    }

    @Test fun `oraciones para traducir`() {
        assertEquals(listOf("Hi! ".trim(), "Mr. Smith went home.", "Why?"), sentencesOf("Hi! Mr. Smith went home.\nWhy?"))
        assertEquals(listOf("no period"), sentencesOf(" no period ")); assertTrue(sentencesOf("  ").isEmpty())
    }

    @Test fun `lista de palabras`() {
        assertEquals(listOf("deadline", "pour", "look forward to", "self-made", "don't"), WordList.parse("1. deadline - plazo\n• to pour: verter\nlook forward to\n self-made (adj), Deadline;don’t\n\n--"))
        assertEquals("todo seguido se separa por espacios", 6, WordList.parse("house car dog cat bird fish").size)
        WordList.ready.forEach { (title, words) -> assertEquals(title, words, WordList.parse(words.joinToString("\n"))) }
    }

    @Test fun `la oracion tiene que usar la palabra`() = runBlocking {
        val forms = mapOf("ran" to "run", "gets" to "get", "went" to "go", "dogs" to "dog", "pours" to "pour")
        val replies = ArrayDeque<String>(); val prompts = mutableListOf<String>()
        val writer = SentenceWriter({ object : ChatModel {
            override suspend fun complete(prompt: String, maxTokens: Int, onText: (String) -> Boolean): String { prompts += prompt; return replies.removeFirst() }
        } }) { setOfNotNull(it, forms[it]) }
        assertTrue(writer.isGood("The store ran out of milk.", "run out of")); assertTrue(writer.isGood("He gets along very well with her.", "get along with"))
        assertFalse(writer.isGood("I like the outside of my house.", "run out of")); assertFalse(writer.isGood("I finish at 5 every day.", "finish")); assertFalse(writer.isGood("I run.", "run"))
        assertTrue(writer.isGood("Can I ask your sister out?", "ask someone out"))
        replies.addAll(listOf("I have a cat now.", "\"She pours milk into the cup.\" Nice."))
        assertEquals("She pours milk into the cup.", writer.write("pour", emptyList())); assertEquals(prompts[0], prompts[1])
        replies.addAll(List(4) { "I have a big dog." } + " is a small city in Peru.")
        assertEquals("Moquegua is a small city in Peru.", writer.write("Moquegua", listOf("pour" to "She pours milk into the cup.")))
        assertTrue(prompts.last().endsWith("</think>\n\nMoquegua")); assertTrue("cada palabra continúa el texto anterior", prompts.last().startsWith(prompts[0] + "She pours milk into the cup."))
        replies.addAll(List(5) { "No." }); assertTrue(runCatching { writer.write("dog", emptyList()) }.isFailure)
    }
}
