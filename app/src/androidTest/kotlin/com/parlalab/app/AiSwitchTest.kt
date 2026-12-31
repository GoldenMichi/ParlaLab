package com.parlalab.app

import android.graphics.Bitmap
import android.util.Log
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.parlalab.app.chat.AiVariant
import com.parlalab.app.data.RecognizerEngine
import com.parlalab.app.data.SettingsRepository
import com.parlalab.app.ui.ParlaTheme
import com.parlalab.core.chat.ChatPrompt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Con las dos IA instaladas: se elige en pantalla y responde la elegida. Se ejecuta aparte (ver tools/device-test.sh). */
class AiSwitchTest {
    @get:Rule val screen = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private fun log(text: String) = Log.i("ParlaTest", text)

    @Test fun newOnesLiveTogether() {
        val container = AppContainer(app)
        for (variant in AiVariant.entries) {
            container.settings.update { it.copy(aiVariant = variant) }
            val state = container.ai.state()
            assertEquals(AiVariant.entries.toSet(), state.installed)
            assertEquals(variant, state.active)
        }
        container.settings.update { it.copy(aiVariant = null) }
    }

    @Test fun switchesBetweenBoth() {
        val container = AppContainer(app)
        container.settings.update { it.copy(aiVariant = null) }
        assertEquals(AiVariant.entries.toSet(), container.ai.state().installed)
        screen.setContent { ParlaTheme { AppNavigation(container) } }
        screen.onNodeWithText("Conversación con IA").performClick()
        val form = screen.onNode(hasScrollToNodeAction())

        fun answerWith(label: String, variant: AiVariant) {
            form.performScrollToNode(hasText(label))
            screen.onNodeWithText(label).performClick()
            screen.waitForIdle()
            assertEquals(variant, container.ai.state().active)
            assertEquals("se recuerda al cerrar la app", variant, SettingsRepository(app, RecognizerEngine.VOSK).settings.value.aiVariant)
            runBlocking {
                val start = System.currentTimeMillis()
                val chat = container.ai.chat()
                val opened = System.currentTimeMillis()
                val answer = chat.complete(ChatPrompt.build("food", emptyList()), 16) { !ChatPrompt.isComplete(it) }
                val memory = File("/proc/self/status").readLines().first { it.startsWith("RssAnon") }.replace(Regex("\\s+"), " ")
                log("$label: abierta en ${opened - start} ms, «${answer.trim()}» en ${System.currentTimeMillis() - opened} ms, $memory")
                assertTrue(answer.isNotBlank())
            }
        }
        answerWith("IA ligera", AiVariant.LIGHT)
        // Sin salir ni cerrar nada: la que estaba abierta se reemplaza
        answerWith("IA completa", AiVariant.FULL)
        Thread.sleep(700)
        val folder = File(app.getExternalFilesDir(null), "shots").apply { mkdirs() }
        instrumentation.uiAutomation.takeScreenshot()?.let { image ->
            File(folder, "31-dos-ia.jpg").outputStream().use { Bitmap.createScaledBitmap(image, 450, 450 * image.height / image.width, true).compress(Bitmap.CompressFormat.JPEG, 72, it) }
        }
        assertTrue(runBlocking { container.ai.meaning("deadline", "We have a tight deadline.") }.summary.isNotEmpty())
        container.settings.update { it.copy(aiVariant = null) }
        runBlocking { container.ai.enter(); container.ai.leave() }
    }
}
