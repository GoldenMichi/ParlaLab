package com.parlalab.core

import com.parlalab.core.grammar.GrammarChecker
import com.parlalab.core.semantic.WordMeanings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.zip.GZIPInputStream

class GrammarTest {
    private val folder = listOf("app", "../app").map { File(it, "src/main/assets/language") }.first { it.exists() }
    private val meanings by lazy { GZIPInputStream(File(folder, "meaning.dat").inputStream()).bufferedReader().useLines { WordMeanings(it) } }
    private fun check(said: String, better: String) = runBlocking { GrammarChecker({ better }) { meanings }.check(said) }

    private fun notes(said: String, better: String) = check(said, better)!!.errors.map { it.explanation }

    @Test fun `explica los errores frecuentes`() {
        mapOf(
            "He go to school." to "He goes to school." to "Con he, she, it o un nombre en singular el verbo lleva -s: «goes».",
            "My parents lives in Ilo." to "My parents live in Ilo." to "El verbo solo lleva -s con he, she, it o un nombre en singular: «live».",
            "She don't like coffee." to "She doesn't like coffee." to "El verbo tiene que concordar con el sujeto: «does», no «do».",
            "I have 20 years old." to "I am 20 years old." to "La edad se dice con el verbo be: «am», no «have».",
            "I am agree with you." to "I agree with you." to "Sobra «am»: «agree» ya es el verbo.",
            "I didn't went home." to "I didn't go home." to "Después de «did not» el verbo va en su forma base: «go».",
            "I goed to Cusco." to "I went to Cusco." to "«go» es irregular: se dice «went», no «goed».",
            "He is more tall than me." to "He is taller than me." to "Con los adjetivos cortos se usa «taller», no «more tall».",
            "I have a car red." to "I have a red car." to "Cambia el orden de las palabras: «red car».",
            "What means this word?" to "What does this word mean?" to "En las preguntas se usa do, does o did: «does this word mean».",
            "Where you live?" to "Where do you live?" to "En esta pregunta hace falta el auxiliar «do».",
            "My brother is doctor." to "My brother is a doctor." to "Falta el artículo «a».",
            "Is very hot." to "It is very hot." to "Falta el sujeto «it»: en inglés casi nunca se omite.",
            "It depends of the weather." to "It depends on the weather." to "Aquí va la preposición «on», no «of».",
            "I have eat ceviche." to "I have eaten ceviche." to "Después de «have» va el participio: «eaten».",
            "I had been wait." to "I had been waiting." to "Después de «been» el verbo va con -ing: «waiting».",
            "I have three brother." to "I have three brothers." to "Aquí va en plural: «brothers».",
            "Yesterday I go home." to "Yesterday I went home." to "Aquí el verbo va en pasado: «went».",
            "I will to travel." to "I will travel." to "Después de «will» no va «to».",
            "I have a freind." to "I have a friend." to "Se escribe «friend»."
        ).forEach { (phrase, note) -> assertEquals(phrase.first, listOf(note), notes(phrase.first, phrase.second)) }
    }

    @Test fun `lo que no es un error no se muestra`() {
        assertNull(check("i like it", "I like it.")); assertNull(check("I'm from Peru", "I am from Peru.")); assertNull(check("I have two dogs", "I have 2 dogs."))
        assertNull("cambiar de tema no es corregir", check("My favorite food is ceviche.", "My favorite food is cookies."))
        assertNull("solo se revisa el inglés", check("No entiendo la pregunta", "No, I understand the question."))
        assertNull(check("...", "Hello"))
        val mixed = check("She like the ceviche.", "She likes the cookies.")!!
        assertEquals("She likes the ceviche.", mixed.corrected); assertEquals(1, mixed.errors.size)
    }

    @Test fun `errores tipicos que el modelo no ve`() {
        fun fixed(said: String) = runBlocking { GrammarChecker({ it }) { meanings }.check(said)?.corrected }
        assertEquals("What does this word mean?", fixed("What means this word?")); assertEquals("What does spicy mean", fixed("what means spicy"))
        assertEquals("Can you help me?", fixed("Do you can help me?")); assertEquals("When I was a child I played football.", fixed("When I was child I played football."))
        listOf("I know what it means.", "Do you know if you can go?", "When I was a child I played.").forEach { assertNull(it, fixed(it)) }
    }

    @Test fun `marca lo que cambia en cada version`() {
        val answers = mapOf("She like tea." to "She likes tea.", "Where you live?" to "Where do you live?", "I am fine." to "I am fine.")
        val r = runBlocking { GrammarChecker({ answers.getValue(it) }) { meanings }.check("She like tea. I am fine. Where you live?")!! }
        assertEquals("She likes tea. I am fine. Where do you live?", r.corrected); assertEquals(2, r.errors.size)
        assertEquals(r.corrected, r.better.joinToString("") { it.text }); assertEquals("She like tea. I am fine. Where you live?", r.said.joinToString("") { it.text })
        assertEquals(listOf("like"), r.said.filter { it.changed }.map { it.text }); assertEquals(listOf("likes", "do"), r.better.filter { it.changed }.map { it.text })
    }

    /** Todas las frases con que se mide el corrector tienen alguna explicación, y las correctas ninguna. */
    @Test fun `todas las frases de medicion`() {
        for (f in listOf("frases", "frases-nuevas")) File(folder.path.substringBefore("app/src") + "tools/gramatica/$f.tsv").forEachLine { line ->
            val r = line.split('\t')
            if (r[0] == "=") assertNull(r[1], runBlocking { GrammarChecker({ it }) { meanings }.check(r[1]) })
            else r.drop(1).forEach { assertTrue(r[0], check(r[0], it)!!.errors.all { e -> e.explanation.endsWith(".") && "«»" !in e.explanation }) }
        }
    }
}
