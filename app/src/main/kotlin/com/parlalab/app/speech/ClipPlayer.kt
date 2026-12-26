package com.parlalab.app.speech

import android.media.MediaPlayer
import com.parlalab.core.speech.AudioClipPlayer
import com.parlalab.core.speech.PracticeException
import com.parlalab.core.speech.Problem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Reproduce archivos WAV y avisa de la posición para sincronizar el texto. */
class ClipPlayer(private val focus: AudioFocus) : AudioClipPlayer {

    override suspend fun play(path: String, startMs: Long, durationMs: Long?) = play(path, startMs, durationMs) {}

    suspend fun play(path: String, startMs: Long, durationMs: Long?, onPosition: (Long) -> Unit) {
        if (!File(path).exists()) throw PracticeException(Problem.PLAYBACK_FAILED, "La grabación ya no está disponible.")
        focus.hold(recording = false) { grant ->
            val player = MediaPlayer()
            try {
                var done = false
                var failed = false
                player.setAudioAttributes(AudioFocus.speechAttributes)
                player.setOnCompletionListener { done = true }
                player.setOnErrorListener { _, _, _ -> failed = true; true }
                try {
                    withContext(Dispatchers.IO) { player.setDataSource(path); player.prepare() }
                } catch (e: IOException) {
                    throw PracticeException(Problem.PLAYBACK_FAILED, "No se pudo reproducir el audio.", e)
                }
                if (startMs > 0) player.seekTo(startMs.toInt())
                player.start()
                val end = durationMs?.let { startMs + it } ?: Long.MAX_VALUE
                while (!done) {
                    if (failed) throw PracticeException(Problem.PLAYBACK_FAILED, "No se pudo reproducir el audio.")
                    grant.check()
                    val position = player.currentPosition.toLong()
                    onPosition(position)
                    if (position >= end) break
                    delay(25)
                }
            } finally {
                player.release()
            }
        }
    }
}
