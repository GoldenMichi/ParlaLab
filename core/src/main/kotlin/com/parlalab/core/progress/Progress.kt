package com.parlalab.core.progress

import com.parlalab.core.model.Feedback
import com.parlalab.core.model.PhonemeProblem
import com.parlalab.core.model.PracticeMode
import kotlin.math.roundToInt

/** Progress Manager: destino de los resultados. La app lo implementa con Room. */
interface ProgressManager {
    suspend fun startSession(mode: PracticeMode, title: String, accent: String, totalItems: Int): Long
    suspend fun saveAttempt(sessionId: Long, itemIndex: Int, prompt: String, feedback: Feedback)
    suspend fun finishSession(sessionId: Long, activeMs: Long, completed: Boolean)
}

data class SessionRecord(
    val id: Long, val mode: PracticeMode, val title: String, val startedAt: Long,
    val activeMs: Long, val completed: Boolean, val totalItems: Int
)

data class AttemptRecord(
    val sessionId: Long, val itemIndex: Int, val prompt: String, val reference: String, val recognized: String,
    val accepted: Boolean, val attempt: Int, val contentScore: Int,
    /** null si la respuesta se escribió. */
    val pronunciation: Int?, val fluency: Int?,
    val createdAt: Long
)

data class WordRecord(val sessionId: Long, val word: String, val score: Int, val sounds: List<String>)

data class DifficultWord(val word: String, val times: Int, val averageScore: Int)

data class FluencyPoint(val sessionId: Long, val at: Long, val fluency: Int, val pronunciation: Int)

data class Stats(
    val conversations: Int, val questionsAnswered: Int, val acceptedPercent: Int, val averagePronunciation: Int,
    val averageAttempts: Double, val totalMs: Long, val difficultWords: List<DifficultWord>,
    val difficultSounds: List<Pair<String, Int>>, val evolution: List<FluencyPoint>
)

object StatsCalculator {

    fun compute(sessions: List<SessionRecord>, attempts: List<AttemptRecord>, words: List<WordRecord>): Stats {
        val ids = sessions.associateBy { it.id }
        val tries = attempts.filter { it.sessionId in ids }
        val byItem = tries.groupBy { it.sessionId to it.itemIndex }
        val practiced = tries.map { it.sessionId }.toSet()
        return Stats(
            conversations = sessions.count { it.mode == PracticeMode.ROLEPLAY && it.id in practiced },
            questionsAnswered = byItem.count { (key, list) -> ids[key.first]?.mode == PracticeMode.QUESTION_ANSWER && list.any { it.accepted } },
            acceptedPercent = percent(tries.count { it.accepted }, tries.size),
            averagePronunciation = tries.mapNotNull { it.pronunciation }.averageOrZero(),
            averageAttempts = if (byItem.isEmpty()) 0.0 else (10.0 * tries.size / byItem.size).roundToInt() / 10.0,
            totalMs = sessions.sumOf { it.activeMs },
            difficultWords = words.filter { it.sessionId in ids }.groupBy { it.word.lowercase() }
                .map { (word, list) -> DifficultWord(word, list.size, list.map { it.score }.averageOrZero()) }
                .sortedWith(compareByDescending<DifficultWord> { it.times }.thenBy { it.averageScore }.thenBy { it.word }).take(20),
            difficultSounds = words.filter { it.sessionId in ids }.flatMap { it.sounds }.groupingBy { it }.eachCount()
                .toList().sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first }).take(8),
            evolution = sessions.sortedBy { it.startedAt }.mapNotNull { s ->
                val own = tries.filter { it.sessionId == s.id && it.pronunciation != null }
                if (own.isEmpty()) null else FluencyPoint(s.id, s.startedAt, own.mapNotNull { it.fluency }.averageOrZero(), own.mapNotNull { it.pronunciation }.averageOrZero())
            }
        )
    }

    /** "θ→s" si se sustituyó, "θ" si faltó o sonó débil. */
    fun soundsOf(feedback: com.parlalab.core.model.WordResult): List<String> =
        feedback.phonemes.filter { it.problem != PhonemeProblem.NONE }
            .map { if (it.heard != null) "${it.phoneme} → ${it.heard}" else it.phoneme }

    private fun percent(part: Int, total: Int) = if (total == 0) 0 else (100.0 * part / total).roundToInt()
    private fun List<Int>.averageOrZero() = if (isEmpty()) 0 else average().roundToInt()
}
