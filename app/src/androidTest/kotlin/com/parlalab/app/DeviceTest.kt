package com.parlalab.app

import android.graphics.Bitmap
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.parlalab.app.data.RecognizerEngine
import com.parlalab.app.speech.NativeWhisper
import com.parlalab.app.speech.SelectableRecognizer
import com.parlalab.app.speech.VoskRecognizer
import com.parlalab.app.speech.WhisperRecognizer
import com.parlalab.app.ui.ParlaTheme
import com.parlalab.core.model.Accent
import com.parlalab.core.model.Speed
import com.parlalab.core.speech.*
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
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
}
