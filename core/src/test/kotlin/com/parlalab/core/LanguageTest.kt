package com.parlalab.core

import com.parlalab.core.model.*
import com.parlalab.core.phonetics.*
import com.parlalab.core.semantic.*
import com.parlalab.core.speech.Wav
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.zip.GZIPInputStream
import kotlin.math.PI
import kotlin.math.sin

/** Usa los mismos datos de idioma que lleva la app. */
class LanguageTest {
    private companion object {
        val folder = listOf(File("../app/src/main/assets/language"), File("app/src/main/assets/language")).first { it.exists() }
        val meanings by lazy { WordMeanings(GZIPInputStream(File(folder, "meaning.dat").inputStream()).bufferedReader().lineSequence()) }
        val dictionary by lazy { PronunciationDictionary(GZIPInputStream(File(folder, "pronunciation.dat").inputStream()).readBytes()) }
    }

    private val evaluator = LocalSemanticEvaluator({ meanings }, { it in dictionary })

    private fun evaluate(question: String, reference: String, answer: String) = runBlocking { evaluator.evaluate(question, listOf(reference), answer) }
    private fun accepted(r: SemanticResult) = r.failedChecks.isEmpty() && r.score >= Thresholds().semantic

    @Test fun `respuestas equivalentes y respuestas que cambian el dato`() {
        val wrong = javaClass.getResource("/pairs.txt")!!.readText().lines().filter { it.isNotBlank() && !it.startsWith("#") }.filter { line ->
            val (sign, question, reference, answer) = line.split("|").map { it.trim() }
            accepted(evaluate(question, reference, answer)) != (sign == "+")
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test fun `explica que dato cambio`() {
        val bus = evaluate("How do you go to work?", "I usually go to work by bus.", "I go to work by car")
        assertEquals(listOf(SemanticCheck.KEY_INFORMATION), bus.failedChecks); assertTrue(bus.explanation, "car" in bus.explanation && "bus" in bus.explanation)
        assertEquals(listOf(SemanticCheck.QUANTITIES_DATES_TIMES), evaluate("What time?", "At seven.", "at eight").failedChecks)
        assertEquals(listOf(SemanticCheck.NEGATION), evaluate("Do you like it?", "I like tea.", "I don't like tea").failedChecks)
        assertEquals(listOf(SemanticCheck.NAMES_ENTITIES), evaluate("Where do you live?", "I live in Lima.", "I live in london").failedChecks)
    }

    @Test fun `un nombre que el reconocedor no conoce no bloquea`() {
        val r = evaluate("Where do you live?", "I live in Huancavelica.", "I live in one car")
        assertTrue(r.recommendations.toString(), accepted(r) && r.recommendations.any { "Huancavelica".lowercase() in it })
    }

    @Test fun `gramatica`() {
        val check = GrammarChecker(meanings)
        fun fix(text: String) = check.check(text).joinToString { it.correction }
        assertEquals("she usually works", fix("she usually work in a bank"))
        assertEquals("I am 25 years old", fix("I have 25 years").replace("twenty five", "25"))
        assertEquals("an apple", fix("I eat a apple"))
        assertEquals("didn't go", fix("I didn't went there"))
        assertEquals("enjoy playing", fix("I enjoy to play"))
        assertEquals("they work", fix("they works here"))
        for (ok in listOf("I usually wake up at seven o'clock in the morning", "does she work here", "I want to help him cook dinner", "he studies engineering", "I have two years of experience", "she let him go home", "I like swimming and I like to read", "we make them work hard"))
            assertEquals(ok, "", fix(ok))
    }

    @Test fun `diccionario`() {
        assertEquals(listOf("L AY1 V", "L IH1 V"), dictionary.lookup("live").variants)
        assertTrue("zyuganov" in dictionary && "a" in dictionary && "zzzz" !in dictionary)
        assertEquals("B AO1 S IH0 Z", dictionary.lookup("boss's").variants.first())
        assertTrue(dictionary.lookup("Huancayo").guessed)
        assertTrue(dictionary.lookup("Huancayo").variants.any { it.startsWith("W AA1 N K AA1 Y OW1") })
    }

    @Test fun `numeros como se dicen`() {
        fun say(text: String) = SpokenForm.of(text).flatMap { it.spoken }.joinToString(" ")
        assertEquals("i wake up at seven thirty a m", say("I wake up at 7:30 a.m."))
        assertEquals("twenty dollars and fifty percent", say("$20 and 50%"))
        assertEquals("in nineteen ninety we had two thousand five hundred", say("In 1990, we had 2,500."))
        assertEquals("the twenty first of may", say("The 21st of May!"))
        assertEquals("mister smith is twenty five", say("Mr. Smith is twenty-five."))
        assertEquals("three point five", say("3.5"))
    }

    /** Motor de mentira con el formato del real, para probar solo la interpretación. */
    private class Fixed(val text: String?) : PhoneticEngine { override fun assess(pcm: ShortArray, lexicon: String, words: String) = text }

    private fun assess(text: String, output: String?) = PhoneticEvaluator.assess(Fixed(output), dictionary, ShortArray(16_000) { (3000 * sin(2 * PI * 150 * it / 16000)).toInt().toShort() }, SpokenForm.of(text), Accent.US)

    @Test fun `interpreta los sonidos`() {
        val r = assess("think big", "F 100\nW <sil> 0 10\nW w0_0 10 30\nP TH 10 8 TH=-95 S=-2 T=-60\nP IH 18 8 IH=-1 IY=-40\nP NG 26 7 NG=-1 N=-9\nP K 33 7 K=-1 T=-30\nW w1_0 40 30\nP B 40 10 B=-1 P=-20\nP IH 50 10 IH=-1 IY=-50\nP G 60 10 G=-4 K=0\n")
        val (think, big) = r.words
        assertEquals(WordError.MISPRONUNCIATION, think.error); assertEquals("s", think.phonemes[0].heard); assertEquals(PhonemeProblem.SUBSTITUTED, think.phonemes[0].problem)
        assertEquals(WordError.NONE, big.error); assertEquals(100L, think.startMs); assertEquals(100, r.completeness)
    }

    @Test fun `una frase que no encaja con el audio vale cero`() {
        val r = assess("Good evening", null)
        assertEquals(0, r.overall); assertTrue(r.words.all { it.error == WordError.OMISSION })
    }

    @Test fun `segunda escucha de una palabra dudosa`() = runBlocking {
        fun check(scores: Map<String, Int>) = HearingCheck(object : com.parlalab.core.speech.PronunciationEvaluator {
            override suspend fun evaluate(recording: com.parlalab.core.speech.Recording, referenceText: String, accent: Accent) =
                PronunciationResult(90, 90, 90, 100, null, referenceText.split(' ').map { WordResult(it, scores[it] ?: 90, WordError.NONE) })
        }) { dictionary }
        val audio = com.parlalab.core.speech.Recording("", 0, false)
        val reference = listOf("I eat bread.")
        assertEquals("i eat bread", check(mapOf("red" to 80, "bread" to 95)).correct(audio, "i eat red", reference, Accent.US))
        assertNull("el audio respalda lo transcrito", check(mapOf("red" to 95, "bread" to 80)).correct(audio, "i eat red", reference, Accent.US))
        assertNull("no se parecen", check(emptyMap()).correct(audio, "i eat rice", reference, Accent.US))
    }

    @Test fun `wav ida y vuelta`() {
        val pcm = shortArrayOf(1, -2, 300, -32768, 32767)
        val bytes = Wav.header(pcm.size * 2, 16_000) + pcm.flatMap { listOf((it.toInt() and 0xFF).toByte(), (it.toInt() shr 8).toByte()) }
        assertArrayEquals(pcm, Wav.samples(bytes))
        assertThrows(IllegalArgumentException::class.java) { Wav.samples(ByteArray(60)) }
    }
}
