package com.parlalab.app.speech

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.parlalab.core.model.Accent
import com.parlalab.core.model.Speed
import com.parlalab.core.speech.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import java.util.Locale
import java.util.UUID

/** Text-to-Speech Engine con las voces instaladas en el teléfono, sin conexión. */
class DeviceTts(private val context: Context, private val focus: AudioFocus) : TextToSpeechEngine {

    private var engine: TextToSpeech? = null

    private suspend fun engine(): TextToSpeech {
        engine?.let { return it }
        val ready = CompletableDeferred<Int>()
        val created = TextToSpeech(context.applicationContext) { status -> ready.complete(status) }
        if (ready.await() != TextToSpeech.SUCCESS) {
            created.shutdown()
            throw PracticeException(Problem.PLAYBACK_FAILED, "El teléfono no tiene un motor de voz disponible.")
        }
        engine = created
        return created
    }

    /** Voces en inglés que funcionan sin red. Vacío si no hay ninguna instalada. */
    suspend fun installed(accent: Accent): List<Voice> {
        val tts = engine()
        // Algunos motores (Samsung) usan códigos de tres letras: eng-USA.
        val countries = if (accent == Accent.US) setOf("US", "USA") else setOf("GB", "GBR")
        val found = tts.voices.orEmpty()
            .filter { it.locale.language in setOf("en", "eng") && it.locale.country.uppercase() in countries }
            .filter { !it.isNetworkConnectionRequired && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty() }
            .sortedBy { it.name }
        // Google publica además una voz "…-language" que repite otra de la lista.
        val distinct = found.filter { !it.name.endsWith("-language") }.ifEmpty { found }
        if (distinct.isEmpty() && tts.isLanguageAvailable(Locale.forLanguageTag(accent.locale)) >= TextToSpeech.LANG_COUNTRY_AVAILABLE) {
            return listOf(Voice("", "Voz del teléfono", accent))
        }
        return distinct.mapIndexed { i, v -> Voice(v.name, "Voz ${i + 1}", accent) }
    }

    /** Tras instalar voces en los ajustes del teléfono, hay que volver a abrir el motor. */
    fun reload() { engine?.shutdown(); engine = null }

    override suspend fun speak(text: String, voice: Voice, speed: Speed, onWord: (IntRange) -> Unit) {
        val tts = engine()
        val locale = Locale.forLanguageTag(voice.accent.locale)
        if (tts.setLanguage(locale) < TextToSpeech.LANG_AVAILABLE) {
            throw PracticeException(Problem.PLAYBACK_FAILED, "Falta la voz en inglés. Instálala desde Ajustes de la app.")
        }
        val name = voice.id.substringBefore('#')
        tts.voices.orEmpty().firstOrNull { it.name == name }?.let { tts.setVoice(it) }
        tts.setPitch(voice.pitch)
        tts.setSpeechRate(speed.factor)
        tts.setAudioAttributes(AudioFocus.speechAttributes)

        focus.hold(recording = false) { grant ->
            val id = UUID.randomUUID().toString()
            val done = CompletableDeferred<Boolean>()
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) { if (utteranceId == id) done.complete(true) }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) { if (utteranceId == id) done.complete(false) }
                override fun onError(utteranceId: String?, errorCode: Int) { if (utteranceId == id) done.complete(false) }
                override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                    if (utteranceId == id && end > start) onWord(start until end)
                }
            })
            try {
                if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), id) != TextToSpeech.SUCCESS) done.complete(false)
                while (!done.isCompleted) { grant.check(); delay(40) }
                if (!done.await()) throw PracticeException(Problem.PLAYBACK_FAILED, "El motor de voz del teléfono falló.")
            } finally {
                if (!done.isCompleted) tts.stop()
            }
        }
    }
}
