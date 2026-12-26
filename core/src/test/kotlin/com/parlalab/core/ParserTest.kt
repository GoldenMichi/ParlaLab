package com.parlalab.core

import com.parlalab.core.model.DiffKind
import com.parlalab.core.parser.*
import com.parlalab.core.text.TextNormalizer
import com.parlalab.core.text.WordAligner
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ParserTest {
    private val restaurant = """
        Waiter: Good evening! Welcome to our restaurant. How many people are in your party?

        Customer: Good evening! We have a reservation for two.

        Waiter: Certainly. Please follow me. Here is your table.

        Customer: Thank you. Could we see the menu, please?

        Waiter: Of course. Here you are.
    """.trimIndent()

    @Test fun `dialogo de la especificacion`() {
        val p = DialogueParser.parse(restaurant)
        assertEquals(listOf("Waiter", "Customer"), p.dialogue.characters)
        assertEquals(5, p.dialogue.lines.size)
        assertEquals("Good evening! We have a reservation for two.", p.dialogue.lines[1].text)
        assertTrue(p.isReliable)
    }

    @Test fun `dialogo con markdown, acotaciones, mayusculas y lineas partidas`() {
        val p = DialogueParser.parse("# At the hotel\n**ANNA:** (smiling) Hello there!\nI have a booking.\n**Anna (tired)**: Room 12.\n- Bob: At 7:30 it opens. [points]\nDr. Smith: Hi.\nBob: Bye.\nDr. Smith: Bye.")
        assertEquals("At the hotel", p.dialogue.title)
        assertEquals(listOf("ANNA", "Bob", "Dr. Smith"), p.dialogue.characters)
        assertEquals("Hello there! I have a booking.", p.dialogue.lines[0].text)
        assertEquals("At 7:30 it opens.", p.dialogue.lines[2].text)
    }

    @Test fun `la hora al inicio no se toma como personaje`() {
        val p = DialogueParser.parse("A: When?\nB: Well,\nAt 7:30 we leave.\nA: Ok.")
        assertEquals(listOf("A", "B"), p.dialogue.characters)
        assertEquals("Well, At 7:30 we leave.", p.dialogue.lines[1].text)
    }

    @Test fun `dialogo con guiones`() {
        val p = DialogueParser.parse("Tom - Hi, Ann.\nAnn - Hi, Tom - how are you?")
        assertEquals(listOf("Tom", "Ann"), p.dialogue.characters)
        assertEquals("Hi, Tom - how are you?", p.dialogue.lines[1].text)
    }

    @Test fun `dialogo en un solo parrafo`() {
        val p = DialogueParser.parse("Ann: Hi! How are you? Bob: Fine, thanks. Mr. Lee: Good morning. Ann: Bye.")
        assertEquals(listOf("Ann", "Bob", "Mr. Lee"), p.dialogue.characters)
        assertEquals("Hi! How are you?", p.dialogue.lines[0].text)
        assertEquals(4, p.dialogue.lines.size)
    }

    @Test fun `un solo personaje o nada es un problema que bloquea`() {
        assertTrue(DialogueParser.parse("Tom: hi\nTom: bye").issues.any { it.blocking })
        assertTrue(DialogueParser.parse("just a paragraph").issues.any { it.blocking })
        assertTrue(DialogueParser.parse("").issues.any { it.blocking })
    }

    @Test fun `formato de dialogo ida y vuelta`() {
        val d = DialogueParser.parse(restaurant).dialogue
        assertEquals(d, DialogueParser.parse(DialogueParser.format(d)).dialogue)
    }

    private val routine = """
        **Topic: Daily Routine**

        Question 1: What time do you usually wake up?

        Answer: I usually wake up at seven o'clock in the morning.

        Question 2: What do you usually have for breakfast?

        Answer: I usually have eggs, bread and a cup of coffee.

        Question 3: How do you go to work?

        Answer: I usually go to work by bus.
    """.trimIndent()

    @Test fun `preguntas de la especificacion`() {
        val p = QaParser.parse(routine)
        assertEquals("Daily Routine", p.set.topic)
        assertEquals(3, p.set.items.size)
        assertEquals("What do you usually have for breakfast?", p.set.items[1].question)
        assertEquals("I usually go to work by bus.", p.set.items[2].reference)
        assertTrue(p.isReliable)
    }

    @Test fun `otros formatos de preguntas`() {
        val short = QaParser.parse("Q1: Where are you from?\nA1: I'm from Peru.\nQ2. How old are you?\nA2. I'm 25.")
        assertEquals(listOf("I'm from Peru.", "I'm 25."), short.set.items.map { it.reference })
        val plain = QaParser.parse("My hobbies\n1. What do you like?\nI like music.\n2. Do you play?\nYes, the guitar.")
        assertEquals("My hobbies", plain.set.topic)
        assertEquals(listOf("I like music.", "Yes, the guitar."), plain.set.items.map { it.reference })
        val oneLine = QaParser.parse("What's your name? My name is Ana.\nWhere do you live? I live in Lima.")
        assertEquals(listOf("My name is Ana.", "I live in Lima."), oneLine.set.items.map { it.reference })
        val own = QaParser.parse("Question:\nWhat is it?\nAnswer:\nIt is a cat.")
        assertEquals("It is a cat.", own.set.items.single().reference)
    }

    @Test fun `respuestas agrupadas se emparejan por numero o por orden`() {
        val numbered = QaParser.parse("Questions:\n1. Who are you?\n2. Where is it?\nAnswers:\n2. It is here.\n1. I am Leo.")
        assertEquals(listOf("I am Leo.", "It is here."), numbered.set.items.map { it.reference })
        assertTrue(numbered.isReliable)
        val ordered = QaParser.parse("Question: Who?\nQuestion: Where?\nAnswer: Leo.\nAnswer: Here.")
        assertEquals(listOf("Leo.", "Here."), ordered.set.items.map { it.reference })
        assertFalse("hay que pedir revisión", ordered.isReliable)
    }

    @Test fun `una pregunta sin respuesta bloquea`() {
        val p = QaParser.parse("Question 1: Who?\nQuestion 2: Where?\nAnswer 2: Here.")
        assertTrue(p.issues.any { it.blocking && "1" in it.message })
    }

    @Test fun `varias respuestas quedan como alternativas y el formato es estable`() {
        val p = QaParser.parse("Topic: Work\nQuestion 1: What do you do?\nAnswer: I am a student.\nAnswer: I study.")
        assertEquals(listOf("I am a student.", "I study."), p.set.items.single().answers)
        assertEquals(p.set, QaParser.parse(QaParser.format(p.set)).set)
        val r = QaParser.parse(routine).set
        assertEquals(r, QaParser.parse(QaParser.format(r)).set)
    }

    @Test fun `normalizacion`() {
        fun eq(a: String, b: String) = assertEquals(TextNormalizer.normalize(a), TextNormalizer.normalize(b))
        eq("I'm twenty-five.", "I am 25")
        eq("It's seven o'clock", "it is 7 oclock")
        eq("at 7:30 a.m.", "at seven thirty AM")
        eq("7am", "7:00 a.m.")
        eq("I don’t know", "I do not know")
        eq("two hundred and six", "206")
        eq("two thousand five hundred", "2,500")
        eq("one thousand and one", "1001")
        eq("$20", "twenty dollars")
        eq("50%", "fifty percent")
        assertEquals("nineteen → 19", "19 90", TextNormalizer.normalize("nineteen ninety"))
        assertEquals("anna's book", "annas book", TextNormalizer.normalize("Anna's book"))
        assertEquals("", TextNormalizer.normalize("... !"))
    }

    @Test fun `comparacion de texto`() {
        assertEquals(100, WordAligner.compare("We have a reservation for two.", "we have a reservation for 2").score)
        assertEquals(100, WordAligner.compare("Their car is here", "uh there car is hear").score)
        val c = WordAligner.compare("Could we see the menu, please?", "could we see a menu")
        assertEquals(67, c.score)
        assertEquals(listOf(DiffKind.SUBSTITUTED, DiffKind.OMITTED), c.words.filter { it.kind != DiffKind.MATCH }.map { it.kind })
        assertEquals(0, WordAligner.compare("Hello", "").score)
        assertEquals("una contracción se ve como una palabra", 2, WordAligner.compare("I'm fine", "I am fine").words.size)
        assertTrue(WordAligner.compare("I go to work by bus", "I go to work by car").score < 100)
    }

    @Test fun `documentos importados`() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use {
            it.putNextEntry(ZipEntry("[Content_Types].xml")); it.write(1); it.closeEntry()
            it.putNextEntry(ZipEntry("word/document.xml"))
            it.write("<w:p><w:r><w:t>Tom: Hi &amp; bye</w:t></w:r></w:p><w:p><w:t>Ann: Ok</w:t></w:p>".toByteArray())
        }
        assertEquals("Tom: Hi & bye\nAnn: Ok", DocumentText.extract(out.toByteArray()))
        assertEquals("áb", DocumentText.extract("\uFEFFáb".toByteArray()))
        assertEquals("ñ", DocumentText.extract("ñ".toByteArray(Charsets.ISO_8859_1)))
        assertThrows(IllegalArgumentException::class.java) { DocumentText.extract("%PDF-1.7 x".toByteArray()) }
    }
}
