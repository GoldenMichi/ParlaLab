package com.parlalab.core.parser

import com.parlalab.core.model.Dialogue
import com.parlalab.core.model.DialogueLine

data class ParseIssue(val message: String, val blocking: Boolean)

data class DialogueParse(val dialogue: Dialogue, val issues: List<ParseIssue>) {
    val isReliable: Boolean get() = issues.isEmpty()
}

/** Dialogue Parser: identifica personajes e intervenciones a partir de texto libre. */
object DialogueParser {

    private val titleLabels = setOf("title", "topic", "titulo", "título", "tema", "dialogue", "dialog", "conversation")
    private val ignoredLabels = setOf("scene", "setting", "note", "notes", "escena", "nota", "http", "https")

    private const val NAME = "([\\p{L}][\\p{L}\\p{N} .&'’_-]{0,39}?)"
    private val colonLine = Regex("^(?:[-•*]\\s+)?(?:\\d+[.)]\\s*)?[*_]*$NAME\\s*(?:[(\\[][^)\\]]*[)\\]])?\\s*[*_]*\\s*[::]\\s*[*_]*\\s*(.*)$")
    private val dashLine = Regex("^[*_]*$NAME[*_]*\\s+[–—-]\\s+(.*)$")
    private val stageDirection = Regex("\\s*(\\([^)]*\\)|\\[[^\\]]*])")

    fun parse(text: String): DialogueParse {
        val rawLines = splitInline(text.replace("\r", "")).lines().map { it.trim() }.filter { it.isNotEmpty() }
        val pattern = if (rawLines.count { speaker(colonLine, it) != null } >= 2) colonLine else {
            if (rawLines.count { speaker(dashLine, it) != null } >= 2) dashLine else colonLine
        }

        var title = ""
        val names = linkedMapOf<String, String>()
        val lines = mutableListOf<DialogueLine>()
        val orphan = mutableListOf<String>()

        for (raw in rawLines) {
            val match = speaker(pattern, raw)
            if (match == null) {
                val plain = cleanSpeech(raw.trimStart('#', ' '))
                when {
                    plain.isEmpty() -> Unit
                    lines.isEmpty() && title.isEmpty() -> title = plain
                    lines.isEmpty() -> orphan += plain
                    else -> lines[lines.lastIndex] = lines.last().let { it.copy(text = "${it.text} $plain".trim()) }
                }
                continue
            }
            val (name, speech) = match
            val key = name.lowercase()
            if (key in titleLabels && lines.isEmpty()) { title = cleanSpeech(speech); continue }
            if (key in ignoredLabels) continue
            val canonical = names.getOrPut(key) { name }
            lines += DialogueLine(canonical, cleanSpeech(speech))
        }

        val spoken = lines.filter { line -> line.text.any { it.isLetterOrDigit() } }
        val dialogue = Dialogue(title.ifEmpty { "Diálogo" }, spoken)
        return DialogueParse(dialogue, validate(dialogue, orphan))
    }

    /** "Ann: Hi! Bob: Hello, Ann. Ann: ..." en un solo párrafo: cada nombre repetido abre una línea. */
    private fun splitInline(text: String): String {
        if (text.lines().count { speaker(colonLine, it.trim()) != null } >= 2) return text
        val label = Regex("(?:^|(?<=[.!?…\"”)]))\\s*(\\p{Lu}[\\p{L}.'’]*(?: \\p{Lu}[\\p{L}.'’]*)?):\\s", RegexOption.MULTILINE)
        val names = label.findAll(text).map { it.groupValues[1] }.toList()
        return if (names.distinct().size < 2) text else label.replace(text) { "\n${it.groupValues[1]}: " }
    }

    fun validate(dialogue: Dialogue, orphan: List<String> = emptyList()): List<ParseIssue> = buildList {
        when (dialogue.characters.size) {
            0 -> add(ParseIssue("No se encontraron personajes. Escribe cada línea como «Nombre: texto».", true))
            1 -> add(ParseIssue("Solo se encontró un personaje. El diálogo necesita dos o más.", true))
        }
        if (dialogue.lines.any { it.text.isBlank() }) add(ParseIssue("Hay intervenciones sin texto.", true))
        if (dialogue.characters.size > 2) {
            dialogue.lines.groupingBy { it.character }.eachCount().filterValues { it == 1 }.keys.forEach {
                add(ParseIssue("«$it» aparece una sola vez. Comprueba que sea un personaje.", false))
            }
        }
        if (orphan.isNotEmpty()) add(ParseIssue("Hay texto antes de la primera intervención que no se usó.", false))
    }

    /** Texto canónico: se puede guardar y volver a analizar sin perder nada. */
    fun format(dialogue: Dialogue): String = buildString {
        append("Title: ").append(dialogue.title).append("\n\n")
        dialogue.lines.forEach { append(it.character).append(": ").append(it.text).append("\n") }
    }.trim()

    private fun speaker(pattern: Regex, line: String): Pair<String, String>? {
        val m = pattern.matchEntire(line) ?: return null
        val name = m.groupValues[1].trim(' ', '*', '_').replace(Regex("\\s+"), " ")
        val speech = m.groupValues[2]
        if (name.isEmpty() || name.split(' ').size > 4) return null
        // "At 7:30 we..." no es un personaje llamado "At 7"
        if (name.last().isDigit() && speech.firstOrNull()?.isDigit() == true) return null
        return name to speech
    }

    private fun cleanSpeech(text: String): String =
        text.replace(stageDirection, "").replace("**", "").replace("__", "").trim(' ', '*', '_', '"', '“', '”').replace(Regex("\\s+"), " ")
}
