package com.parlalab.app.data

import com.parlalab.core.model.Feedback
import com.parlalab.core.model.PracticeMode
import com.parlalab.core.progress.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Progress Manager sobre Room. */
class ProgressRepository(private val dao: PracticeDao) : ProgressManager {

    override suspend fun startSession(mode: PracticeMode, title: String, accent: String, totalItems: Int): Long =
        dao.insertSession(SessionEntity(mode = mode.name, title = title, accent = accent, totalItems = totalItems, startedAt = System.currentTimeMillis(), activeMs = 0, completed = false))

    override suspend fun saveAttempt(sessionId: Long, itemIndex: Int, prompt: String, feedback: Feedback) {
        val p = feedback.pronunciation
        dao.insertAttempt(
            AttemptEntity(
                sessionId = sessionId, itemIndex = itemIndex, prompt = prompt, reference = feedback.reference,
                recognized = feedback.recognized, accepted = feedback.decision.accepted, attempt = feedback.attempt,
                contentScore = feedback.contentScore,
                pronunciation = p?.overall ?: WRITTEN, accuracy = p?.accuracy ?: WRITTEN, fluency = p?.fluency ?: WRITTEN, completeness = p?.completeness ?: WRITTEN,
                prosody = p?.prosody, createdAt = System.currentTimeMillis()
            )
        )
        dao.insertWords(p?.difficultWords.orEmpty().map { WordEntity(sessionId = sessionId, word = it.word, score = it.score, sounds = StatsCalculator.soundsOf(it).joinToString("|")) })
    }

    override suspend fun finishSession(sessionId: Long, activeMs: Long, completed: Boolean) =
        dao.finishSession(sessionId, activeMs, completed)

    val sessions: Flow<List<SessionRecord>> = dao.sessions().map { list ->
        list.map { SessionRecord(it.id, PracticeMode.valueOf(it.mode), it.title, it.startedAt, it.activeMs, it.completed, it.totalItems) }
    }
    val attempts: Flow<List<AttemptRecord>> = dao.attempts().map { list ->
        list.map { AttemptRecord(it.sessionId, it.itemIndex, it.prompt, it.reference, it.recognized, it.accepted, it.attempt, it.contentScore, it.pronunciation.takeIf { n -> n != WRITTEN }, it.fluency.takeIf { n -> n != WRITTEN }, it.createdAt) }
    }
    val words: Flow<List<WordRecord>> = dao.words().map { list ->
        list.map { w -> WordRecord(w.sessionId, w.word, w.score, w.sounds.split('|').filter { it.isNotEmpty() }) }
    }

    suspend fun deleteSession(id: Long) = dao.deleteSession(id)

    fun materials(mode: PracticeMode): Flow<List<MaterialEntity>> = dao.materials(mode.name)
    suspend fun deleteMaterial(id: Long) = dao.deleteMaterial(id)
    suspend fun saveMaterial(id: Long?, mode: PracticeMode, title: String, text: String): Long =
        dao.saveMaterial(MaterialEntity(id ?: 0, mode.name, title, text, System.currentTimeMillis()))

    private companion object { const val WRITTEN = -1 }
}
