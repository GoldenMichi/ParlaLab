package com.parlalab.core.practice

import com.parlalab.core.model.Accent
import com.parlalab.core.model.PronunciationResult
import com.parlalab.core.speech.Recording
import com.parlalab.core.speech.SpeechKit

/** Repetición de una palabra difícil: misma grabación y evaluación reales que en la práctica. */
class WordDrill(private val kit: SpeechKit) {
    data class Attempt(val recording: Recording, val result: PronunciationResult)

    suspend fun attempt(word: String, accent: Accent, onLevel: (Float) -> Unit): Attempt {
        val recording = kit.recorder.record(onLevel)
        return Attempt(recording, kit.pronunciation.evaluate(recording, word, accent))
    }
}
