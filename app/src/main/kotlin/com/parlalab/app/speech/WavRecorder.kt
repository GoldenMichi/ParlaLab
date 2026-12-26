package com.parlalab.app.speech

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.parlalab.core.speech.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

/** Captura audio real del micrófono hasta que el usuario calla. */
class WavRecorder(
    private val context: Context,
    private val focus: AudioFocus,
    private val silenceMs: () -> Int
) : VoiceRecorder {

    private val folder = File(context.cacheDir, "recordings")
    @Volatile private var finishRequested = false

    override fun finish() { finishRequested = true }

    @SuppressLint("MissingPermission") // Se comprueba al inicio
    override suspend fun record(onLevel: (Float) -> Unit): Recording {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw PracticeException(Problem.MIC_PERMISSION)
        }
        finishRequested = false
        delay(150) // Deja que termine el eco del altavoz
        return focus.hold(recording = true) { grant ->
            withContext(Dispatchers.IO) {
                val minimum = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                if (minimum <= 0) throw PracticeException(Problem.RECOGNITION_FAILED, "El micrófono no admite el formato necesario.")
                val recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, RATE))
                try {
                    if (recorder.state != AudioRecord.STATE_INITIALIZED) throw PracticeException(Problem.AUDIO_INTERRUPTED, "Otra aplicación está usando el micrófono.")
                    recorder.startRecording()
                    if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw PracticeException(Problem.AUDIO_INTERRUPTED, "Otra aplicación está usando el micrófono.")

                    val detector = EndpointDetector(RATE, silenceToStopMs = silenceMs())
                    val samples = ShortArray(FRAME)
                    val pcm = ByteArrayOutputStream()
                    var frames = 0
                    while (true) {
                        ensureActive()
                        grant.check()
                        val count = recorder.read(samples, 0, samples.size)
                        if (count < 0) throw PracticeException(Problem.AUDIO_INTERRUPTED)
                        for (i in 0 until count) {
                            pcm.write(samples[i].toInt() and 0xFF)
                            pcm.write(samples[i].toInt() shr 8 and 0xFF)
                        }
                        var status = detector.accept(samples, count)
                        if (finishRequested) status = detector.finish()
                        if (frames++ % 3 == 0) onLevel(detector.level)
                        if (status == EndpointDetector.Status.NO_SPEECH) throw PracticeException(if (detector.noisy) Problem.NOISE else Problem.NO_SPEECH)
                        if (status == EndpointDetector.Status.FINISHED) break
                    }
                    save(pcm.toByteArray(), detector.noisy)
                } finally {
                    runCatching { recorder.stop() }
                    recorder.release()
                }
            }
        }
    }

    private fun save(pcm: ByteArray, noisy: Boolean): Recording {
        folder.mkdirs()
        folder.listFiles()?.sortedByDescending { it.lastModified() }?.drop(KEEP)?.forEach { it.delete() }
        val file = File(folder, "${System.currentTimeMillis()}.wav")
        file.outputStream().use { it.write(Wav.header(pcm.size, RATE)); it.write(pcm) }
        return Recording(file.path, pcm.size * 1000L / (RATE * 2), noisy)
    }

    private companion object {
        const val RATE = 16_000
        const val FRAME = 320 // 20 ms
        const val KEEP = 30
    }
}
