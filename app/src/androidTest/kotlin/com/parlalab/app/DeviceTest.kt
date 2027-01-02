package com.parlalab.app

import android.graphics.Bitmap
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.parlalab.app.chat.AiStatus
import com.parlalab.app.chat.AiVariant
import com.parlalab.app.chat.AnkiDroid
import com.parlalab.app.chat.TextMeaning
import com.parlalab.app.data.AppDatabase
import com.parlalab.app.data.ChatEntity
import com.parlalab.app.data.ChatMessageEntity
import com.parlalab.app.data.RecognizerEngine
import com.parlalab.app.speech.Cpu
import com.parlalab.app.speech.NativeWhisper
import com.parlalab.app.speech.SelectableRecognizer
import com.parlalab.app.speech.VoskRecognizer
import com.parlalab.app.speech.WhisperRecognizer
import com.parlalab.app.ui.ParlaTheme
import com.parlalab.core.chat.ChatMessage
import com.parlalab.core.chat.ChatPrompt
import com.parlalab.core.chat.Tense
import com.parlalab.core.chat.TenseChoice
import com.parlalab.core.text.TextNormalizer
import com.parlalab.core.model.Accent
import com.parlalab.core.model.Speed
import com.parlalab.core.speech.*
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Prueba los motores reales y las pantallas en un Android de verdad, con frases ya grabadas en lugar del micrófono. */
@RunWith(AndroidJUnit4::class)
class DeviceTest {
    @get:Rule val screen = createAndroidComposeRule<ComponentActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private val queue = ArrayDeque<String>()

    private val prepared = object : VoiceRecorder {
        override suspend fun record(onLevel: (Float) -> Unit): Recording {
            onLevel(.6f)
            val name = queue.removeFirstOrNull() ?: awaitCancellation()
            return clip(name)
        }
        override fun finish() = Unit
    }
    private lateinit var container: AppContainer

    @Before fun prepare() {
        instrumentation.uiAutomation.grantRuntimePermission(app.packageName, android.Manifest.permission.RECORD_AUDIO)
        container = AppContainer(app, prepared)
        container.settings.update { it.copy(recognizer = RecognizerEngine.WHISPER) }
    }

    private fun clip(name: String): Recording {
        val file = File(app.cacheDir, "$name.wav")
        instrumentation.context.assets.open("$name.wav").use { input -> file.outputStream().use { input.copyTo(it) } }
        return Recording(file.path, file.length() / 32, false)
    }

    private fun log(text: String) = Log.i("ParlaTest", text)

    private fun memory(moment: String) {
        val status = File("/proc/self/status").readLines().filter { it.startsWith("VmRSS") || it.startsWith("RssAnon") || it.startsWith("VmSwap") }.joinToString { it.replace(Regex("\\s+"), " ") }
        log("memoria $moment: $status; libre ${File("/proc/meminfo").readLines().first { it.startsWith("MemAvailable") }.replace(Regex("\\s+"), " ")}")
    }

    private fun shot(name: String) {
        screen.waitForIdle()
        Thread.sleep(700)
        val folder = File(app.getExternalFilesDir(null), "shots").apply { mkdirs() }
        instrumentation.uiAutomation.takeScreenshot()?.let { image -> File(folder, "$name.jpg").outputStream().use { Bitmap.createScaledBitmap(image, 450, 450 * image.height / image.width, true).compress(Bitmap.CompressFormat.JPEG, 72, it) } }
    }

    private fun waitFor(text: String, seconds: Long = 240) = try {
        screen.waitUntil(seconds * 1000) { screen.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    } catch (e: ComposeTimeoutException) {
        shot("fallo"); throw AssertionError("No apareció «$text»", e)
    }

    @Test fun engines() = runBlocking {
        val start = System.currentTimeMillis()
        container.models.warmUp(RecognizerEngine.VOSK)
        log("carga de motores: ${System.currentTimeMillis() - start} ms")
        val expected = mapOf(
            "human" to "go forward ten meters", "reservation" to "Good evening! We have a reservation for two.", "menu" to "Thank you. Could we see the menu, please?",
            "wake" to "I get up at seven in the morning.", "car" to "I usually go to work by car.", "bus" to "I take the bus.", "breakfast" to "I eat eggs with bread and drink coffee."
        )
        for ((name, text) in expected) {
            val t0 = System.currentTimeMillis()
            val heard = VoskRecognizer(container.models).transcribe(clip(name))
            val t1 = System.currentTimeMillis()
            val good = container.speech.pronunciation.evaluate(clip(name), text, Accent.US)
            val t2 = System.currentTimeMillis()
            val wrong = container.speech.pronunciation.evaluate(clip(name), "She bought yellow flowers yesterday", Accent.US)
            log("$name: oyó=${heard.alternatives.take(3)} pron=${good.overall} otraFrase=${wrong.overall} ms=${t1 - t0}/${t2 - t1}")
            assertTrue("$name ${good.overall}", good.overall >= 70)
            assertTrue("$name ${wrong.overall}", wrong.overall < 60)
        }
        val hearing = container.speech.hearing!!
        assertEquals("I eat eggs with bread and drink coffee", hearing.correct(clip("breakfast"), "I eat eggs with red and drink coffee", listOf("I usually have eggs, bread and a cup of coffee."), Accent.US))
        assertNull("no inventa lo que no se dijo", hearing.correct(clip("car"), "i usually go to work by car", listOf("I usually go to work by bus."), Accent.US))
        val sink = container.speech.pronunciation.evaluate(clip("sink"), "I think it is true.", Accent.US).words.first { it.word == "think" }
        log("think dicho como sink: ${sink.score} ${sink.phonemes.map { "${it.phoneme}:${it.score}${it.heard?.let { h -> "→$h" } ?: ""}" }}")
        assertEquals("s", sink.phonemes.first().heard)
    }

    @Test fun whisper() = runBlocking {
        assertTrue(NativeWhisper.isSupported())
        log("motor recomendado aquí: ${SelectableRecognizer.recommended(app)}")
        val start = System.currentTimeMillis()
        container.models.whisper()
        log("whisper cargado en ${System.currentTimeMillis() - start} ms")
        val engine = WhisperRecognizer(container.models)
        val expected = mapOf("human" to "meters", "reservation" to "reservation for two", "menu" to "could we see the menu", "wake" to "I get up at", "car" to "I usually go to work by car", "bus" to "I take the bus", "breakfast" to "eggs with bread and drink coffee")
        for ((name, words) in expected) {
            val t = System.currentTimeMillis()
            val heard = engine.transcribe(clip(name)).best
            log("whisper $name: «$heard» ${System.currentTimeMillis() - t} ms")
            assertTrue("$name: $heard", heard.contains(words, ignoreCase = true))
        }
        for (name in listOf("silence", "noise")) {
            val heard = engine.transcribe(clip(name)).best
            log("whisper $name: «$heard»")
            assertEquals("no debe inventar palabras", "", heard)
        }
        // Al salir a mitad del cálculo, el motor queda libre para la frase siguiente.
        val job = launch { engine.transcribe(clip("menu")) }
        delay(150); job.cancelAndJoin()
        assertTrue(engine.transcribe(clip("bus")).best.contains("bus"))
    }

    @Test fun realMicrophone() = runBlocking {
        // El micrófono del emulador está en silencio: debe decirlo, no aceptar nada.
        val problem = try { AppContainer(app).speech.recorder.record { }; null } catch (e: PracticeException) { e.problem }
        log("micrófono en silencio: $problem")
        assertTrue("$problem", problem == Problem.NO_SPEECH || problem == Problem.NOISE)
    }

    @Test fun voices() = runBlocking {
        for (accent in Accent.entries) {
            val voices = container.tts.installed(accent)
            log("voces ${accent.locale}: ${voices.map { it.id }}")
            voices.firstOrNull()?.let { voice ->
                var words = 0
                val start = System.currentTimeMillis()
                container.tts.speak("Good evening, welcome.", voice, Speed.NORMAL) { words++ }
                log("habló ${System.currentTimeMillis() - start} ms, avisos por palabra: $words")
            }
        }
    }

    @Test fun roleplay() {
        queue += listOf("car", "reservation", "menu")
        screen.setContent { ParlaTheme { AppNavigation(container) } }
        waitFor("¿Qué practicamos hoy?")
        shot("01-inicio")
        screen.onNodeWithText("Roleplay").performClick()
        screen.onNodeWithText("Usar ejemplo").performClick()
        shot("02-texto")
        screen.onNodeWithText("Analizar texto").performClick()
        waitFor("¿A quién interpretas?")
        screen.onNodeWithText("Customer").performClick()
        shot("03-personaje")
        screen.onNodeWithText("Empezar práctica").assertIsEnabled().performClick()
        waitFor("Todavía no")
        screen.onNodeWithText("Fluidez").assertIsNotDisplayed()
        shot("04-rechazada")
        screen.onNodeWithText("Ver detalles").performTouchInput { swipeUp(startY = centerY, endY = centerY - 1200f, durationMillis = 400) }
        waitFor("Ocultar detalles")
        screen.onNodeWithText("Fluidez").assertIsDisplayed()
        shot("04-detalles")
        screen.onNodeWithText("Ocultar detalles").performTouchInput { swipeDown(startY = centerY, endY = centerY + 1200f, durationMillis = 400) }
        waitFor("Ver detalles")
        screen.onNodeWithText("Fluidez").assertIsNotDisplayed()
        screen.onNodeWithText("Intentar de nuevo").performClick()
        waitFor("¡Práctica completada!")
        shot("05-resumen")
        screen.onNodeWithText("Terminar").performScrollTo().performClick()
    }

    @Test fun questions() {
        queue += listOf("wake", "breakfast", "car", "bus")
        screen.setContent { ParlaTheme { AppNavigation(container) } }
        screen.onNodeWithText("Question & Answer").performClick()
        screen.onNodeWithText("Usar ejemplo").performClick()
        screen.onNodeWithText("Analizar texto").performClick()
        waitFor("Al escuchar la pregunta")
        shot("06-opciones")
        screen.onNodeWithText("Empezar práctica").assertIsEnabled().performClick()
        repeat(2) { waitFor("Siguiente"); shot("07-aceptada-$it"); screen.onNodeWithText("Siguiente").performClick() }
        waitFor("Todavía no")
        shot("08-otro-dato")
        screen.onNodeWithText("Ver detalles").performClick()
        waitFor("Ocultar detalles")
        shot("08-detalles")
        screen.onNodeWithText("Intentar de nuevo").performClick()
        waitFor("Ver resumen")
        screen.onNodeWithText("Ver resumen").performClick()
        waitFor("¡Práctica completada!")
        shot("09-resumen")
        screen.onNodeWithContentDescription("Volver").performClick()
        screen.onNodeWithContentDescription("Volver").performClick()
        screen.onNodeWithContentDescription("Volver").performClick()
        screen.onNodeWithContentDescription("Progreso").performClick()
        waitFor("Historial")
        shot("10-progreso")
        screen.onNodeWithContentDescription("Volver").performClick()
        screen.onNodeWithContentDescription("Ajustes").performClick()
        waitFor("Para aceptar una respuesta")
        shot("11-ajustes")
    }

    @Test fun oldProgressSurvivesTheUpdate() = runBlocking {
        oldDatabase(1); oldDatabase(2)
    }

    private suspend fun oldDatabase(version: Int) {
        val name = "version$version.db"
        app.deleteDatabase(name)
        // Base de datos tal como la creaban las versiones 1.2 y 1.7
        app.openOrCreateDatabase(name, 0, null).use { db ->
            db.execSQL("CREATE TABLE IF NOT EXISTS `material` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `mode` TEXT NOT NULL, `title` TEXT NOT NULL, `text` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS `session` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `mode` TEXT NOT NULL, `title` TEXT NOT NULL, `accent` TEXT NOT NULL, `totalItems` INTEGER NOT NULL, `startedAt` INTEGER NOT NULL, `activeMs` INTEGER NOT NULL, `completed` INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS `attempt` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `sessionId` INTEGER NOT NULL, `itemIndex` INTEGER NOT NULL, `prompt` TEXT NOT NULL, `reference` TEXT NOT NULL, `recognized` TEXT NOT NULL, `accepted` INTEGER NOT NULL, `attempt` INTEGER NOT NULL, `contentScore` INTEGER NOT NULL, `pronunciation` INTEGER NOT NULL, `accuracy` INTEGER NOT NULL, `fluency` INTEGER NOT NULL, `completeness` INTEGER NOT NULL, `prosody` INTEGER, `createdAt` INTEGER NOT NULL, FOREIGN KEY(`sessionId`) REFERENCES `session`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_attempt_sessionId` ON `attempt` (`sessionId`)")
            db.execSQL("CREATE TABLE IF NOT EXISTS `word` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `sessionId` INTEGER NOT NULL, `word` TEXT NOT NULL, `score` INTEGER NOT NULL, `sounds` TEXT NOT NULL, FOREIGN KEY(`sessionId`) REFERENCES `session`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_word_sessionId` ON `word` (`sessionId`)")
            db.execSQL("INSERT INTO session VALUES (1, 'ROLEPLAY', 'At the restaurant', 'en-US', 2, 1, 2, 1)")
            if (version == 2) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `chat` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `topic` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `chat_message` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `chatId` INTEGER NOT NULL, `fromAi` INTEGER NOT NULL, `text` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, FOREIGN KEY(`chatId`) REFERENCES `chat`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_message_chatId` ON `chat_message` (`chatId`)")
                db.execSQL("INSERT INTO chat VALUES (5, 'Mi trabajo', 3)")
            }
            db.version = version
        }
        val database = AppDatabase.open(app, name)
        assertEquals("At the restaurant", database.dao().sessions().first().single().title)
        if (version == 2) assertEquals(ChatEntity(5, "Mi trabajo", 3, tense = null), database.chats().chat(5))
        val chat = database.chats().insertChat(ChatEntity(topic = "Viajes", updatedAt = 1))
        database.chats().insertMessage(ChatMessageEntity(chatId = chat, fromAi = true, text = "Hi!", createdAt = 1))
        database.chats().deleteChat(chat)
        assertTrue("al borrar la conversación se van sus mensajes", database.chats().messages(chat).isEmpty())
        database.close()
    }

    @Test fun meanings() = runBlocking {
        assertEquals(AiStatus.READY, container.ai.state().status)
        memory("antes del traductor")
        suspend fun ask(selection: String, sentence: String): TextMeaning {
            val t = System.currentTimeMillis()
            return container.ai.meaning(selection, sentence).also { log("significado «$selection»: ${it.entries.map { e -> e.kind + "=" + e.translations }} traducción=${it.translation} oración=${it.phraseMeaning} ${System.currentTimeMillis() - t} ms") }
        }
        val deadline = ask("deadline", "We have a tight deadline, so the team is working late.")
        assertTrue("plazo" in deadline.summary && "plazo" in deadline.phraseMeaning!!)
        val pour = ask("pour", "They pour the concrete early in the morning.")
        assertTrue(pour.entries.isNotEmpty() && "hormigón" in pour.phraseMeaning!! || "concreto" in pour.phraseMeaning!!)
        assertTrue(ask("looking forward to", "I'm looking forward to hearing about your trip.").entries.isNotEmpty())
        assertTrue(ask("went", "I went to Cusco with my family.").entries.isNotEmpty())
        val whole = "How long have you been studying engineering?"
        val question = ask(whole, whole)
        assertTrue(question.translation!!, "ingeniería" in question.translation!! && question.phraseMeaning == null)
        memory("con el traductor")
        container.ai.enter(); container.ai.leave()
        memory("sin el traductor")
    }

    @Test fun localAi() = runBlocking {
        val start = System.currentTimeMillis()
        val chat = container.ai.chat()
        log("IA abierta en ${System.currentTimeMillis() - start} ms, ${Cpu.fastCores()} hilos")
        val history = listOf(ChatMessage(1, true, "Hi! Where do you like to travel?"), ChatMessage(2, false, "I went to Cusco."))
        // Al salir a mitad de una respuesta, la siguiente funciona.
        val job = launch { chat.complete(ChatPrompt.build("travel", history), 60) { true } }
        delay(400); job.cancelAndJoin()
        val answer = chat.complete(ChatPrompt.build("travel", history), 30) { !ChatPrompt.isComplete(it) }
        log("respuesta: «$answer»")
        assertTrue(answer.isNotEmpty())
        container.ai.enter(); container.ai.leave()
    }

    @Test fun conversation() {
        val anki = container.anki
        val ankiReady = anki.isInstalled() && runCatching {
            instrumentation.uiAutomation.grantRuntimePermission(app.packageName, AnkiDroid.PERMISSION)
            runBlocking { log("mazos de Anki: ${anki.decks()}") }
        }.onFailure { log("AnkiDroid no está listo: $it") }.isSuccess
        container.settings.update { it.copy(chatVoice = true, chatAiVoice = false, chatTense = TenseChoice(Tense.PRESENT_SIMPLE), ankiDeck = null, aiVariant = null) }
        queue += listOf("reservation")

        screen.setContent { ParlaTheme { AppNavigation(container) } }
        shot("20-inicio")
        screen.onNodeWithText("Conversación con IA").performClick()
        waitFor("Diálogo del usuario")
        shot("20-opciones")
        // Solo está la ligera: al elegir la completa se ofrece descargarla y la conversación sigue con la ligera.
        val form = screen.onNode(hasScrollToNodeAction())
        form.performScrollToNode(hasText("IA completa"))
        screen.onNodeWithText("IA completa").performClick()
        form.performScrollToNode(hasText("Descargar IA completa (1.3 GB)"))
        shot("20-elegir-ia")
        assertEquals(AiVariant.LIGHT, container.ai.state().active)
        form.performScrollToNode(hasText("Comida"))
        screen.onNodeWithText("Comida").performClick()
        form.performScrollToNode(hasText("Ejemplo", substring = true))
        screen.onNodeWithText("Present Simple").performClick()
        waitFor("Present Continuous")
        shot("21-tiempos")
        screen.onNodeWithText("Past Simple").performScrollTo().performClick()
        waitFor("did + verbo")
        shot("21-tema")
        screen.onNodeWithText("Empezar conversación").performClick()
        val start = System.currentTimeMillis()
        fun waitMessages(n: Int) = try {
            screen.waitUntil(240_000) { screen.onAllNodes(hasContentDescription("Reproducir mensaje") or hasContentDescription("Detener")).fetchSemanticsNodes().size >= n }
        } catch (e: ComposeTimeoutException) { shot("fallo"); throw AssertionError("No llegó el mensaje $n", e) }
        waitMessages(1)
        memory("con la IA")
        log("la IA saludó en ${System.currentTimeMillis() - start} ms")
        shot("22-saludo")
        val hello = runBlocking { container.chats.messages(container.chats.chats().first().first().id).single().text }
        assertTrue("pregunta en pasado: $hello", Tense.PAST_SIMPLE.openers.any { it in hello })
        // Traducir todo el mensaje, al lado de reproducir
        screen.onNodeWithContentDescription("Traducir mensaje").performClick()
        waitFor("¿")
        shot("22-traducido")
        screen.onNodeWithContentDescription("Ocultar traducción").performClick()
        // Por voz se envía solo, sin confirmar
        screen.onNodeWithText("Hablar").performClick()
        waitFor("Good evening")
        assertEquals(0, screen.onAllNodesWithText("Enviar").fetchSemanticsNodes().size)
        memory("con la IA y Whisper")
        val sent = System.currentTimeMillis()
        waitMessages(3)
        log("la IA respondió en ${System.currentTimeMillis() - sent} ms")
        shot("24-respuesta")

        // Mantener pulsada una palabra abre las tres opciones
        val mine = hasText("Good evening", substring = true)
        screen.onAllNodes(mine).onFirst().performTouchInput { longClick(center) }
        waitFor("Significado")
        shot("25-seleccion")
        screen.onNodeWithText("Reproducir").assertIsDisplayed()
        screen.onNodeWithText("Significado").performClick()
        waitFor("En esta oración")
        memory("con la IA y el traductor")
        shot("26-significado")
        screen.onNodeWithText("Agregar a Anki").performClick()
        waitFor("Nueva tarjeta de Anki")
        if (ankiReady) {
            waitFor("Mazo: ParlaLab")
            shot("27-tarjeta")
            screen.onNodeWithText("Agregar").performClick()
            waitFor("Tarjeta agregada")
            shot("28-agregada")
            app.contentResolver.query(android.net.Uri.parse("content://com.ichi2.anki.flashcards/notes"), null, "tag:ParlaLab deck:ParlaLab", null, null)!!.use { c ->
                assertTrue("la tarjeta está en el mazo", c.moveToFirst())
                log("nota en Anki: ${c.getString(c.getColumnIndexOrThrow("flds")).replace("\u001f", " | ")}")
            }
            screen.onNodeWithText("Listo").performClick()
        } else {
            shot("27-tarjeta")
            screen.onNodeWithText("Cancelar").performClick()
        }

        // Por texto
        screen.onNodeWithContentDescription("Responder por texto").performClick()
        // Con errores gramaticales se muestran antes de enviar, y se puede corregir, repetir por voz o enviar igual
        screen.onNode(hasSetTextAction()).performTextInput("I like ceviche. What means spicy?")
        screen.onNodeWithContentDescription("Enviar").performClick()
        waitFor("Hay 1 error gramatical")
        screen.onNodeWithText("I like ceviche. What does spicy mean?").assertIsDisplayed()
        shot("29-errores")
        screen.onNodeWithContentDescription("Reproducir corrección").performClick()
        screen.onNodeWithText("Corregir").performClick()
        screen.onNode(hasSetTextAction()).assertTextContains("I like ceviche. What means spicy?")
        screen.onNode(hasSetTextAction()).performTextReplacement("She go to Lima yesterday and she have a car red")
        screen.onNodeWithContentDescription("Enviar").performClick()
        waitFor("errores gramaticales")
        container.settings.update { it.copy(chatVoice = true) }
        waitFor("Repetir")
        shot("29-errores-voz")
        screen.onNodeWithText("Repetir").performClick()
        waitFor("Habla ahora")
        screen.onNodeWithText("Cancelar").performClick()
        container.settings.update { it.copy(chatVoice = false) }
        waitFor("Escribe en inglés")
        screen.onNode(hasSetTextAction()).performTextReplacement("I like ceviche. What means spicy?")
        screen.onNodeWithContentDescription("Enviar").performClick()
        waitFor("Hay 1 error gramatical")
        screen.onNodeWithText("Enviar").performClick()
        waitMessages(5)
        shot("29-texto")
        // Al volver, la conversación sigue guardada
        screen.onNodeWithContentDescription("Volver").performClick()
        screen.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Continuar una conversación"))
        shot("30-guardada")
        runBlocking {
            val chat = container.chats.chats().first().first()
            container.chats.messages(chat.id).forEach { log("chat ${if (it.fromAi) "IA" else "YO"}: ${it.text}") }
        }
        // Con la IA por audio, el texto queda oculto hasta pedirlo
        container.settings.update { it.copy(chatAiVoice = true) }
        screen.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Comida") and hasText("Past Simple"))
        screen.onAllNodes(hasText("Comida") and hasText("Past Simple")).onFirst().performClick()
        waitFor("Mostrar texto")
        assertEquals(0, screen.onAllNodesWithText(hello).fetchSemanticsNodes().size)
        shot("32-audio")
        screen.onAllNodesWithText("Mostrar texto").onLast().performClick()
        shot("32-audio-texto")
    }

    /** El corrector de la app con todas las frases de tools/gramatica: lo que detecta, lo que corrige bien y las falsas alarmas. */
    @Test fun grammar() = runBlocking {
        fun words(t: String) = TextNormalizer.normalize(t)
        container.grammar.prepare()
        var found = 0; var right = 0; var bad = 0; var alarms = 0; var good = 0
        val start = System.currentTimeMillis()
        for (name in listOf("frases", "frases-nuevas")) instrumentation.context.assets.open("$name.tsv").bufferedReader().readLines().forEach { line ->
            val r = line.split('\t')
            if (r[0] == "=") {
                good++
                container.grammar.check(r[1])?.let { alarms++; log("gramática FALSA: ${r[1]} -> ${it.corrected}") }
            } else {
                bad++
                val review = container.grammar.check(r[0])
                if (review != null) found++
                if (r.drop(1).any { words(it) == words(review?.corrected ?: r[0]) }) right++ else log("gramática: ${r[0]} -> ${review?.corrected}")
            }
        }
        log("gramática: detecta $found/$bad, corrige bien $right/$bad, falsas alarmas $alarms/$good, ${(System.currentTimeMillis() - start) / (bad + good)} ms por frase")
        assertTrue(found >= 90 && right >= 85 && alarms <= 2)
        container.grammar.close()
    }

    @Test fun allTenses() {
        container.settings.update { it.copy(chatVoice = false, chatAiVoice = false, chatTense = TenseChoice(Tense.PRESENT_SIMPLE), aiVariant = null) }
        screen.setContent { ParlaTheme { AppNavigation(container) } }
        screen.onNodeWithText("Conversación con IA").performClick()
        waitFor("Diálogo del usuario")
        val form = screen.onNode(hasScrollToNodeAction())
        form.performScrollToNode(hasText("Viajes"))
        screen.onNodeWithText("Viajes").performClick()
        form.performScrollToNode(hasText("Ejemplo", substring = true))
        screen.onNodeWithText("Present Simple").performClick()
        waitFor("Los 12 tiempos")
        shot("60-todos")
        screen.onNodeWithText("Todos").performScrollTo().performClick()
        waitFor("un tiempo distinto")
        shot("61-elegido")
        assertEquals(TenseChoice.ALL, container.settings.settings.value.chatTense)
        screen.onNodeWithText("Empezar conversación").performClick()
        // Cada pregunta empieza como corresponde a su tiempo, y arriba se lee cuál es
        repeat(4) { n ->
            screen.waitUntil(240_000) { screen.onAllNodesWithContentDescription("Traducir mensaje").fetchSemanticsNodes().size >= 2 * n + 1 }
            val chat = runBlocking { container.chats.chats().first().first() }
            val tense = TenseChoice.ALL.at(n, chat.id)!!
            val question = runBlocking { container.chats.messages(chat.id).last { it.fromAi }.text }
            log("todos ${tense.label}: $question")
            assertTrue("$tense: $question", question.endsWith(tense.example) || tense.openers.any { it in question })
            waitFor("${tense.label} · ${tense.form}")
            if (n < 3) {
                screen.onNode(hasSetTextAction()).performTextInput(listOf("Yes, I like it a lot.", "I went with my family.", "Maybe next year.")[n])
                screen.onNodeWithContentDescription("Enviar").performClick()
            }
        }
        shot("62-conversacion")

        // Ninguna: conversación libre, sin la franja del tiempo
        screen.onNodeWithContentDescription("Volver").performClick()
        waitFor("Diálogo del usuario")
        form.performScrollToNode(hasText("un tiempo distinto", substring = true))
        screen.onNodeWithText("Todos").performClick()
        waitFor("Conversación libre")
        screen.onNodeWithText("Ninguna").performScrollTo().performClick()
        waitFor("La conversación será libre")
        shot("63-ninguna")
        form.performScrollToNode(hasText("Comida"))
        screen.onNodeWithText("Comida").performClick()
        screen.onNodeWithText("Empezar conversación").performClick()
        repeat(2) { n ->
            screen.waitUntil(240_000) { screen.onAllNodesWithContentDescription("Traducir mensaje").fetchSemanticsNodes().size >= 2 * n + 1 }
            if (n == 0) {
                screen.onNode(hasSetTextAction()).performTextInput("I ate ceviche yesterday.")
                screen.onNodeWithContentDescription("Enviar").performClick()
            }
        }
        val free = runBlocking { container.chats.chats().first().first() }
        assertEquals("NONE", free.tense)
        runBlocking { container.chats.messages(free.id) }.forEach { log("libre ${if (it.fromAi) "IA" else "YO"}: ${it.text}") }
        Tense.entries.forEach { assertEquals(0, screen.onAllNodesWithText("${it.label} · ${it.form}").fetchSemanticsNodes().size) }
        shot("64-libre")
    }

    @Test fun quickDialogue() {
        container.settings.update { it.copy(quickVoice = true, quickAiVoice = true, aiVariant = null) }
        queue += "car"
        screen.setContent { ParlaTheme { AppNavigation(container) } }
        screen.onNodeWithText("Diálogo rápido con IA").performClick()
        waitFor("Elige una lista de palabras")
        shot("40-opciones")
        val form = screen.onNode(hasScrollToNodeAction())
        form.performScrollToNode(hasText("Construcción"))
        screen.onNodeWithText("Construcción").performClick()
        waitFor("Empezar con 10 palabras")
        shot("41-lista")
        screen.onNode(hasSetTextAction()).performTextReplacement("bridge - puente\nusually")
        waitFor("Empezar con 2 palabras")
        val start = System.currentTimeMillis()
        screen.onNodeWithText("Empezar con 2 palabras").performClick()
        // Por voz: se envía y califica solo, y no deja seguir sin la nota mínima
        waitFor("Todavía no")
        log("oración, lectura y voz en ${System.currentTimeMillis() - start} ms")
        screen.onAllNodesWithText("go to work by car", substring = true).onFirst().assertIsDisplayed()
        screen.onNodeWithText("Siguiente").assertIsNotEnabled()
        shot("43-rechazada")
        screen.onNodeWithText("Ver detalles").performClick()
        waitFor("Ocultar detalles")
        shot("43-detalles")
        // Mientras se mira un significado la práctica espera; al cerrarlo, sigue sola
        screen.onNodeWithText("Ocultar detalles").performClick()
        val spoken = screen.onAllNodesWithText("bridge", substring = true, ignoreCase = true).fetchSemanticsNodes().flatMap { it.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() } }.map { it.text }.first { it.count { c -> c == ' ' } >= 3 }
        screen.onNodeWithText("Intentar de nuevo").performClick()
        waitFor("Mostrar texto")
        screen.onNodeWithText("Mostrar texto").performClick()
        screen.onNodeWithText(spoken).performTouchInput { longClick(Offset(width * .1f, 20f)) }
        waitFor("Significado")
        waitFor("En pausa")
        shot("43-seleccion")
        queue += "bus"
        screen.onNodeWithText("Significado").performClick()
        waitFor("En esta oración")
        shot("43-significado")
        screen.onNodeWithText("Cerrar").performClick()
        waitFor("Todavía no")
        screen.onNodeWithContentDescription("Volver").performClick()
        waitFor("¿Salir de la práctica?")
        screen.onNodeWithText("Salir").performClick()

        // Por texto, con la lista que quedó guardada
        waitFor("Empezar con 2 palabras")
        form.performScrollToIndex(0)
        screen.onAllNodesWithText("Texto").onFirst().performClick()
        form.performScrollToNode(hasText("Diálogo del usuario"))
        screen.onAllNodesWithText("Texto").onLast().performClick()
        assertFalse(container.settings.settings.value.let { it.quickVoice || it.quickAiVoice })
        form.performScrollToNode(hasText("Tus listas"))
        shot("44-guardada")
        screen.onNodeWithText("Empezar con 2 palabras").performClick()
        fun sentence(word: String): String {
            waitFor("Escribe la oración en inglés")
            val all = screen.onAllNodesWithText(word, substring = true, ignoreCase = true).fetchSemanticsNodes().flatMap { it.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() } }.map { it.text }
            return all.first { it.count { c -> c == ' ' } >= 3 }.also { log("oración con «$word»: $it") }
        }
        fun reply(text: String) {
            screen.onNode(hasSetTextAction()).performTextReplacement(text)
            screen.onNodeWithText("Listo").performClick()
            waitFor("Vas a enviar:")
        }
        val first = sentence("bridge")
        shot("45-escribir")
        // La oración se traduce, suena y se selecciona sin perder lo escrito
        screen.onNode(hasSetTextAction()).performTextReplacement("My draft")
        screen.onNodeWithContentDescription("Traducir oración").performClick()
        screen.waitUntil(60_000) { screen.onAllNodesWithContentDescription("Ocultar traducción").fetchSemanticsNodes().isNotEmpty() && screen.onAllNodesWithText("puente", substring = true, ignoreCase = true).fetchSemanticsNodes().isNotEmpty() }
        shot("45-traducida")
        screen.onNodeWithContentDescription("Reproducir oración").performClick()
        screen.onNodeWithText(first).performTouchInput { longClick(Offset(width * .1f, 20f)) }
        waitFor("Significado")
        shot("45-seleccion")
        screen.onNodeWithText("Anki").assertIsDisplayed()
        screen.onNodeWithText("Reproducir").performClick()
        screen.onNodeWithText(first).performTouchInput { longClick(Offset(width * .1f, 20f)) }
        waitFor("Significado")
        screen.onNodeWithText("Significado").performClick()
        waitFor("En esta oración")
        shot("45-significado")
        screen.onNodeWithText("Agregar a Anki").performClick()
        waitFor("Nueva tarjeta de Anki")
        screen.onNodeWithText("Cancelar").performClick()
        screen.onNodeWithText("My draft").assertIsDisplayed()
        reply("I like pizza")
        screen.onNodeWithText("Corregir").performClick()
        waitFor("Escribe la oración en inglés")
        screen.onNodeWithText("I like pizza").assertIsDisplayed()
        reply(first.lowercase().trimEnd('.'))
        shot("46-confirmar")
        screen.onNodeWithText("Enviar").performClick()
        waitFor("¡Aceptada!")
        shot("47-aceptada")
        screen.onNodeWithText("Siguiente").assertIsEnabled().performClick()
        waitFor("Palabra 2 de 2")
        val second = sentence("usually")
        reply("This is another thing"); screen.onNodeWithText("Enviar").performClick()
        waitFor("Todavía no")
        screen.onNodeWithText("Siguiente").assertIsNotEnabled()
        shot("48-rechazada")
        screen.onNodeWithText("Intentar de nuevo").performClick()
        waitFor("Escribe la oración en inglés")
        reply(second); screen.onNodeWithText("Enviar").performClick()
        waitFor("Ver resumen")
        screen.onNodeWithText("Ver resumen").performClick()
        waitFor("¡Práctica completada!")
        shot("49-resumen")
        screen.onNodeWithContentDescription("Volver").performClick()
        screen.onNodeWithContentDescription("Volver").performClick()
        screen.onNodeWithContentDescription("Progreso").performClick()
        waitFor("Intentos aceptados")
        screen.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Diálogo rápido con IA"))
        shot("50-progreso")
    }
}
