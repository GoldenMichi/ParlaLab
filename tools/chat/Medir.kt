package com.parlalab.core.chat

import com.parlalab.core.semantic.WordMeanings
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.zip.GZIPInputStream

/** Modelo real a través de «chat_test --servir». Mide lo que hace la app: los 12 tiempos y una oración por palabra. */
private class ServedModel(command: List<String>) : ChatModel {
    private val process = ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start()
    private val input = process.inputStream.buffered()
    var calls = 0

    override suspend fun complete(prompt: String, maxTokens: Int, onText: (String) -> Boolean): String {
        calls++
        val bytes = prompt.toByteArray()
        process.outputStream.run { write("$maxTokens ${bytes.size}\n".toByteArray()); write(bytes); flush() }
        val size = generateSequence { input.read().toChar().takeIf { it != '\n' } }.joinToString("").toInt()
        val text = input.readNBytes(size).decodeToString()
        for (end in 1..text.length) if (!onText(text.substring(0, end))) return text.substring(0, end)
        return text
    }
}

fun main(args: Array<String>) = runBlocking {
    val model = ServedModel(args.toList())
    val replies = listOf("Yes, I like it a lot.", "It was with my family.", "What means delicious?", "I don't know, maybe.", "I am very busy with my work.")
    for ((i, choice) in TenseChoice.options.withIndex()) {
        val topic = listOf("travel", "Mi trabajo", "Comida", "construction of bridges")[i % 4]
        println("--- ${choice.label} ($topic)")
        val messages = mutableListOf<ChatMessage>()
        for ((n, reply) in (if (choice == TenseChoice.ALL) List(5) { replies }.flatten().take(24) else replies).withIndex()) {
            val tense = choice.at(n, 1)
            val before = model.calls
            val answer = ChatWriter.write(model, topic, tense, messages) { }
            println("IA: ${if (choice == TenseChoice.ALL) "(${tense?.label}) " else ""}$answer  [${model.calls - before - 1}]${if (tense != null && answer.endsWith(tense.example)) " EJEMPLO" else ""}")
            messages += ChatMessage(messages.size.toLong(), true, answer)
            messages += ChatMessage(messages.size.toLong(), false, reply)
        }
    }
    val meanings = GZIPInputStream(File("app/src/main/assets/language/meaning.dat").inputStream()).bufferedReader().useLines { WordMeanings(it) }
    val writer = SentenceWriter({ model }) { meanings.bases(it) }
    val own = listOf("went", "children", "Moquegua", "perro", "by the way", "whose", "nevertheless", "thought", "used to", "as soon as", "hydraulic", "slump", "cheaper", "the", "yesterday")
    for ((title, words) in WordList.ready + ("Propias" to own)) {
        println("--- $title")
        val written = mutableListOf<Pair<String, String>>()
        for (word in words) {
            val before = model.calls
            val sentence = runCatching { writer.write(word, written) }.getOrElse { "FALLO ${it.message}" }
            println("$word: $sentence  [${model.calls - before}]")
            if (!sentence.startsWith("FALLO")) written += word to sentence
        }
    }
    Runtime.getRuntime().halt(0)
}
