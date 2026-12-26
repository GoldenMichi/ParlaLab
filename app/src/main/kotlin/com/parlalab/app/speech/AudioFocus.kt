package com.parlalab.app.speech

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import com.parlalab.core.speech.PracticeException
import com.parlalab.core.speech.Problem

/** Detecta que una llamada u otra app tomó el audio, para interrumpir el turno sin darlo por bueno. */
class AudioFocus(context: Context) {
    private val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    class Grant { @Volatile var lost = false; internal set }

    fun Grant.check() { if (lost) throw PracticeException(Problem.AUDIO_INTERRUPTED) }

    suspend fun <T> hold(recording: Boolean, block: suspend AudioFocus.(Grant) -> T): T {
        val grant = Grant()
        val gain = if (recording) AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE else AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
        val request = AudioFocusRequest.Builder(gain)
            .setAudioAttributes(speechAttributes)
            .setOnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) grant.lost = true
            }
            .build()
        if (manager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) throw PracticeException(Problem.AUDIO_INTERRUPTED)
        try {
            return block(grant)
        } finally {
            manager.abandonAudioFocusRequest(request)
        }
    }

    companion object {
        val speechAttributes: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    }
}
