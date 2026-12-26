package com.parlalab.app.speech

import com.parlalab.core.speech.PracticeException
import com.parlalab.core.speech.Problem
import com.parlalab.core.speech.Recording
import com.parlalab.core.speech.SpeechToTextEngine
import com.parlalab.core.speech.Transcript
import com.parlalab.core.speech.Wav
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.vosk.Recognizer
import java.io.File

/** Speech-to-Text Engine sin conexión. No recibe la frase esperada. */
class VoskRecognizer(private val models: OfflineModels) : SpeechToTextEngine {

    override suspend fun transcribe(recording: Recording): Transcript {
        val model = models.recognizer()
        return withContext(Dispatchers.Default) {
            val pcm = Wav.samples(File(recording.path).readBytes())
            val recognizer = Recognizer(model, RATE)
            try {
                recognizer.setMaxAlternatives(5)
                val segments = mutableListOf<List<String>>()
                val chunk = ShortArray(CHUNK)
                var at = 0
                while (at < pcm.size) {
                    ensureActive()
                    val count = minOf(CHUNK, pcm.size - at)
                    pcm.copyInto(chunk, 0, at, at + count)
                    if (recognizer.acceptWaveForm(chunk, count)) segments += alternatives(recognizer.result)
                    at += count
                }
                segments += alternatives(recognizer.finalResult)
                Transcript.join(segments)
            } catch (e: org.json.JSONException) {
                throw PracticeException(Problem.RECOGNITION_FAILED, "El reconocedor devolvió un resultado inesperado.", e)
            } finally {
                recognizer.close()
            }
        }
    }

    private fun alternatives(json: String): List<String> {
        val result = JSONObject(json)
        val list = result.optJSONArray("alternatives") ?: return listOf(clean(result.optString("text")))
        return List(list.length()) { clean(list.getJSONObject(it).optString("text")) }
    }

    private fun clean(text: String) = text.replace("[unk]", " ").replace(Regex("\\bi\\b"), "I").replace(Regex("\\s+"), " ").trim()

    private companion object { const val RATE = 16_000f; const val CHUNK = 3_200 }
}
