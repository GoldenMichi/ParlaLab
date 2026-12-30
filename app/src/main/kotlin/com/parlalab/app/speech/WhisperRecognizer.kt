package com.parlalab.app.speech

import android.app.ActivityManager
import android.content.Context
import com.parlalab.app.data.RecognizerEngine
import com.parlalab.core.speech.PracticeException
import com.parlalab.core.speech.Problem
import com.parlalab.core.speech.Recording
import com.parlalab.core.speech.SpeechToTextEngine
import com.parlalab.core.speech.Transcript
import com.parlalab.core.speech.Wav
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Speech-to-Text Engine con Whisper Small. Tampoco recibe la frase esperada. */
class WhisperRecognizer(private val models: OfflineModels) : SpeechToTextEngine {
    override suspend fun transcribe(recording: Recording): Transcript {
        val whisper = models.whisper()
        val pcm = withContext(Dispatchers.IO) { Wav.samples(File(recording.path).readBytes()) }
        val text = whisper.transcribe(pcm) ?: throw PracticeException(Problem.RECOGNITION_FAILED, "Whisper no pudo procesar la grabación.")
        val clean = text.replace(annotations, " ").replace(Regex("\\s+"), " ").trim()
        return Transcript(listOf(clean).filter { it.isNotEmpty() })
    }

    /** "[BLANK_AUDIO]", "(coughs)": descripciones, no palabras dichas. */
    private val annotations = Regex("\\[[^]]*]|\\([^)]*\\)|\\*[^*]*\\*")
}

/** Usa el motor elegido en Ajustes. Si Whisper no se puede abrir en este teléfono, sigue con Vosk. */
class SelectableRecognizer(
    private val whisper: SpeechToTextEngine, private val vosk: SpeechToTextEngine,
    private val models: OfflineModels, private val chosen: () -> RecognizerEngine
) : SpeechToTextEngine {
    @Volatile private var whisperFailed = false

    override suspend fun transcribe(recording: Recording): Transcript {
        if (chosen() == RecognizerEngine.WHISPER && !whisperFailed) {
            val ready = try { models.whisper(); true } catch (e: PracticeException) { false }
            if (ready) return whisper.transcribe(recording)
            whisperFailed = true
        }
        return vosk.transcribe(recording)
    }

    companion object {
        /** Whisper ocupa unos 500 MB mientras funciona: por debajo de 4 GB de memoria (nominales) se empieza con Vosk. */
        fun recommended(context: Context): RecognizerEngine {
            val memory = ActivityManager.MemoryInfo()
            (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(memory)
            return if (NativeWhisper.isSupported() && memory.totalMem > 3_300_000_000L) RecognizerEngine.WHISPER else RecognizerEngine.VOSK
        }
    }
}
