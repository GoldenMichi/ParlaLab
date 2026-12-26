package com.parlalab.core.parser

import com.parlalab.core.model.QaItem
import com.parlalab.core.model.QaSet

data class QaParse(val set: QaSet, val issues: List<ParseIssue>) {
    val isReliable: Boolean get() = issues.isEmpty()
}

/** Question Answer Parser: relaciona cada pregunta con su respuesta y conserva el orden. */
object QaParser {

    private val topicLine = Regex("^(?:topic|title|theme|subject|tema|t[ií]tulo)\\s*[:.–-]\\s*(.+)$", RegexOption.IGNORE_CASE)
    private val questionLine = Regex("^(?:(?:question|pregunta)\\s*(?:n[º°o.]*\\s*)?(\\d+)?\\s*(?:[:.)–-]\\s*|$)|[qp]\\s*(\\d+)?\\s*[:.)]\\s*)(.*)$", RegexOption.IGNORE_CASE)
    private val answerLine = Regex("^(?:(?:answer|respuesta|ans)\\s*(?:n[º°o.]*\\s*)?(\\d+)?\\s*(?:[:.)–-]\\s*|$)|[ar]\\s*(\\d+)?\\s*[:.)]\\s*)(.*)$", RegexOption.IGNORE_CASE)
    private val sectionLine = Regex("^(questions?|answers?|preguntas?|respuestas?)\\s*:?$", RegexOption.IGNORE_CASE)
    private val numbered = Regex("^(\\d{1,3})\\s*[.):–-]\\s*(.+)$")

    private enum class Kind { QUESTION, ANSWER }
    private class Entry(val kind: Kind, val number: Int?, var text: String)

    fun parse(text: String): QaParse {
        val lines = text.replace("\r", "").lines().map(::clean).filter { it.isNotEmpty() }
        val labelled = lines.any { questionLine.matches(it) && !sectionLine.matches(it) } || lines.any { answerLine.matches(it) && !sectionLine.matches(it) }
        var topic = ""
        var section: Kind? = null
        val entries = mutableListOf<Entry>()

        for (raw in lines) {
            val heading = raw.startsWith("#")
            val line = raw.trimStart('#', ' ')
            if (line.isEmpty()) continue
            val topicMatch = topicLine.matchEntire(line)
            if (topicMatch != null && topic.isEmpty()) { topic = topicMatch.groupValues[1].trim(); continue }

            if (sectionLine.matches(line)) {
                val isQuestion = line.startsWith("q", true) || line.startsWith("p", true)
                section = if (isQuestion) Kind.QUESTION else Kind.ANSWER
                // "Question:" en singular y sin texto: el contenido viene en la línea siguiente
                if (labelled && !line.trimEnd(':').endsWith("s", true)) entries += Entry(section, null, "")
                continue
            }
            val q = questionLine.matchEntire(line)
            val a = answerLine.matchEntire(line)
            val n = numbered.matchEntire(line)
            when {
                q != null -> entries += Entry(Kind.QUESTION, number(q), q.groupValues[3].trim())
                a != null -> entries += Entry(Kind.ANSWER, number(a), a.groupValues[3].trim())
                n != null && (section == Kind.ANSWER) ->
                    entries += Entry(Kind.ANSWER, n.groupValues[1].toInt(), n.groupValues[2].trim())
                n != null && ('?' in n.groupValues[2] || section == Kind.QUESTION) ->
                    addQuestion(entries, n.groupValues[1].toInt(), n.groupValues[2].trim())
                heading || (entries.isEmpty() && topic.isEmpty() && '?' !in line) -> if (topic.isEmpty()) topic = line.trimEnd(':')
                labelled && entries.isNotEmpty() -> entries.last().let { it.text = "${it.text} $line".trim() }
                '?' in line && section != Kind.ANSWER -> addQuestion(entries, null, line)
                entries.isEmpty() -> Unit
                entries.last().kind == Kind.QUESTION -> entries += Entry(Kind.ANSWER, null, line)
                section == Kind.ANSWER -> entries += Entry(Kind.ANSWER, null, line)
                else -> entries.last().let { it.text = "${it.text} $line".trim() }
            }
        }
        val (items, pairingIssues) = pair(entries.filter { it.text.isNotEmpty() })
        val set = QaSet(topic.ifEmpty { "Preguntas y respuestas" }, items)
        return QaParse(set, pairingIssues + validate(set))
    }

    /** "What's your name? My name is Ana." en una sola línea contiene pregunta y respuesta. */
    private fun addQuestion(entries: MutableList<Entry>, number: Int?, line: String) {
        val cut = line.lastIndexOf('?')
        val question = if (cut < 0) line else line.substring(0, cut + 1)
        val rest = if (cut < 0) "" else line.substring(cut + 1).trim(' ', '-', '–', '—', ':', '"', '”', ')')
        entries += Entry(Kind.QUESTION, number, question.trim())
        if (rest.any { it.isLetterOrDigit() }) entries += Entry(Kind.ANSWER, number, rest)
    }

    private fun pair(entries: List<Entry>): Pair<List<QaItem>, List<ParseIssue>> {
        class Slot(val question: Entry) { val answers = mutableListOf<String>() }
        val issues = mutableListOf<ParseIssue>()
        val slots = mutableListOf<Slot>()
        val firstAnswer = entries.indexOfFirst { it.kind == Kind.ANSWER }
        val grouped = firstAnswer >= 2 && entries.drop(firstAnswer).none { it.kind == Kind.QUESTION }
        var orphans = 0
        var byOrder = false

        for (entry in entries) {
            if (entry.kind == Kind.QUESTION) { slots += Slot(entry); continue }
            val target = when {
                entry.number != null && slots.any { it.question.number == entry.number } ->
                    slots.last { it.question.number == entry.number }
                grouped -> { byOrder = true; slots.firstOrNull { it.answers.isEmpty() } }
                else -> slots.lastOrNull()
            }
            if (target == null) orphans++ else target.answers += entry.text
        }
        if (orphans > 0) issues += ParseIssue("$orphans respuesta(s) no tienen pregunta y se dejaron fuera.", false)
        if (byOrder) issues += ParseIssue("Las respuestas venían aparte y sin número: se emparejaron por orden. Revísalas.", false)
        return slots.map { QaItem(it.question.text, it.answers) } to issues
    }

    fun validate(set: QaSet): List<ParseIssue> = buildList {
        if (set.items.isEmpty()) add(ParseIssue("No se encontraron preguntas en el texto.", true))
        set.items.forEachIndexed { i, item ->
            if (item.question.isBlank()) add(ParseIssue("La pregunta ${i + 1} está vacía.", true))
            if (item.answers.none { it.isNotBlank() }) add(ParseIssue("La pregunta ${i + 1} no tiene respuesta.", true))
        }
    }

    fun format(set: QaSet): String = buildString {
        append("Topic: ").append(set.topic).append("\n")
        set.items.forEachIndexed { i, item ->
            append("\nQuestion ${i + 1}: ").append(item.question).append("\n")
            item.answers.forEach { append("Answer: ").append(it).append("\n") }
        }
    }.trim()

    private fun number(m: MatchResult): Int? = (m.groupValues[1].ifEmpty { m.groupValues[2] }).toIntOrNull()

    private fun clean(line: String) = line.replace("**", "").replace("__", "").trim().removePrefix("- ").removePrefix("• ").trim()
}
