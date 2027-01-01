package com.parlalab.core.speech

import com.parlalab.core.model.Accent
import com.parlalab.core.model.PronunciationResult
import com.parlalab.core.model.SemanticResult
import com.parlalab.core.phonetics.HearingCheck
import com.parlalab.core.model.Speed

/** Situaciones que detienen la práctica sin darla por válida (sección 8). */
enum class Problem {
    NO_SPEECH, MIC_PERMISSION, NOISE, NOT_UNDERSTOOD, RECOGNITION_FAILED, AUDIO_INTERRUPTED, PLAYBACK_FAILED, AI_FAILED;

    /** La grabación sigue siendo buena: basta con volver a evaluarla. */
    val keepsRecording: Boolean get() = this == RECOGNITION_FAILED
}

class PracticeException(val problem: Problem, val detail: String? = null, cause: Throwable? = null) :
    Exception(detail ?: problem.name, cause)

/** Voz instalada en el teléfono. [pitch] distingue personajes cuando hay menos voces que personajes. */
data class Voice(val id: String, val label: String, val accent: Accent, val pitch: Float = 1f)

/** Audio real capturado del micrófono: WAV PCM de 16 kHz, 16 bits, mono. */
data class Recording(val path: String, val durationMs: Long, val noisy: Boolean)

interface TextToSpeechEngine {
    /** Suspende hasta terminar. [onWord] recibe el rango de caracteres que suena en cada momento. */
    suspend fun speak(text: String, voice: Voice, speed: Speed, onWord: (IntRange) -> Unit = {})
}

interface VoiceRecorder {
    /** Graba hasta que el usuario calla, llama a [finish] o se agota el tiempo. */
    suspend fun record(onLevel: (Float) -> Unit): Recording
    fun finish()
}

/** Lo que se entendió y las otras lecturas posibles del mismo audio, de más a menos probable. */
data class Transcript(val alternatives: List<String>) {
    val best: String get() = alternatives.firstOrNull().orEmpty()

    companion object {
        /** Une los tramos separados por pausas: la mejor lectura de todos y, después, cambiando un tramo cada vez. */
        fun join(segments: List<List<String>>, limit: Int = 12): Transcript {
            val spoken = segments.map { s -> s.filter { it.isNotBlank() }.distinct() }.filter { it.isNotEmpty() }
            if (spoken.isEmpty()) return Transcript(emptyList())
            val best = spoken.map { it.first() }
            val others = (1 until (spoken.maxOf { it.size })).flatMap { n ->
                spoken.indices.mapNotNull { i -> spoken[i].getOrNull(n)?.let { alternative -> best.toMutableList().also { it[i] = alternative } } }
            }
            return Transcript((listOf(best) + others).map { it.joinToString(" ") }.distinct().take(limit))
        }
    }
}

interface SpeechToTextEngine {
    /** Transcribe sin conocer la respuesta esperada, para no inclinar el resultado. Vacío si no entendió nada. */
    suspend fun transcribe(recording: Recording): Transcript
}

interface PronunciationEvaluator {
    suspend fun evaluate(recording: Recording, referenceText: String, accent: Accent): PronunciationResult
}

interface SemanticAnswerEvaluator {
    suspend fun evaluate(question: String, references: List<String>, answer: String): SemanticResult
}

/** Reparte las voces instaladas entre los personajes; si faltan, repite voz con otro tono. */
object VoiceCasting {
    private val pitches = listOf(1f, 0.82f, 1.2f, 0.7f, 1.1f)

    fun forCast(installed: List<Voice>, characters: Int): List<Voice> =
        if (installed.isEmpty()) emptyList() else List(maxOf(characters, installed.size)) { i ->
            val voice = installed[i % installed.size]
            val round = i / installed.size
            if (round == 0) voice else voice.copy(id = "${voice.id}#$round", label = "${voice.label}, tono ${round + 1}", pitch = pitches[round % pitches.size])
        }

    fun assign(characters: List<String>, installed: List<Voice>): Map<String, Voice> =
        characters.zip(forCast(installed, characters.size)).toMap()
}

interface AudioClipPlayer {
    /** Reproduce una grabación, completa o solo un fragmento. Suspende hasta terminar. */
    suspend fun play(path: String, startMs: Long = 0, durationMs: Long? = null)
}

/** Todo lo que un controlador necesita del dispositivo y de los servicios. */
class SpeechKit(
    val tts: TextToSpeechEngine,
    val recorder: VoiceRecorder,
    val stt: SpeechToTextEngine,
    val pronunciation: PronunciationEvaluator,
    val semantic: SemanticAnswerEvaluator,
    val clips: AudioClipPlayer,
    /** Segunda escucha de palabras dudosas en las respuestas libres. */
    val hearing: HearingCheck? = null
)
