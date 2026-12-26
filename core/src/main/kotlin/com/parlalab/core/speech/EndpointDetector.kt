package com.parlalab.core.speech

import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Decide cuándo empieza y termina de hablar el usuario, midiendo el volumen
 * respecto al ruido de fondo. No depende de Android, así que se puede probar.
 */
class EndpointDetector(
    private val sampleRate: Int = 16_000,
    private val silenceToStopMs: Int = 1_800,
    private val noSpeechTimeoutMs: Int = 10_000,
    private val maxDurationMs: Int = 60_000
) {
    enum class Status { WAITING, SPEAKING, FINISHED, NO_SPEECH }

    var status = Status.WAITING
        private set
    var elapsedMs = 0.0
        private set

    private var floorDb = Double.NaN
    private var smooth = Double.NaN
    private val recent = ArrayDeque<Pair<Double, Double>>()
    private var voicedMs = 0.0
    private var silentMs = 0.0
    private var speechPeakDb = -90.0

    /** Ruido de fondo alto o voz que apenas sobresale de él. */
    val noisy: Boolean get() = !floorDb.isNaN() && (floorDb > -38 || (status != Status.WAITING && speechPeakDb - floorDb < 12))

    /** Volumen del último bloque, de 0 a 1, para el indicador del micrófono. */
    var level = 0f
        private set

    fun accept(samples: ShortArray, count: Int = samples.size): Status {
        if (count == 0 || status == Status.FINISHED || status == Status.NO_SPEECH) return status
        val frameMs = count * 1000.0 / sampleRate
        elapsedMs += frameMs
        var sum = 0.0
        for (i in 0 until count) sum += samples[i].toDouble() * samples[i]
        val db = 20 * log10(max(sqrt(sum / count), 1.0) / 32768.0)
        level = ((db + 60) / 50).coerceIn(0.0, 1.0).toFloat()

        updateFloor(db)
        // Un ruido constante puede parecer voz el primer segundo; al conocer el fondo, se descarta.
        if (status == Status.SPEAKING && elapsedMs > LEARN_MS && speechPeakDb - floorDb < 6) {
            status = Status.WAITING
            voicedMs = 0.0
            speechPeakDb = -90.0
        }
        val voiced = db > max(floorDb + 10, -48.0)

        if (voiced) {
            voicedMs += frameMs
            silentMs = 0.0
            speechPeakDb = max(speechPeakDb, db)
            if (voicedMs >= 120) status = Status.SPEAKING
        } else {
            silentMs += frameMs
            if (status == Status.WAITING && silentMs > 200) voicedMs = 0.0
        }

        if (status == Status.SPEAKING && (silentMs >= silenceToStopMs || elapsedMs >= maxDurationMs)) status = Status.FINISHED
        if (status == Status.WAITING && elapsedMs >= noSpeechTimeoutMs) status = Status.NO_SPEECH
        return status
    }

    /**
     * El ruido de fondo es el mínimo de los últimos segundos: la voz tiene huecos entre
     * sílabas y el ruido constante no. Al principio se supone un cuarto silencioso.
     */
    private fun updateFloor(db: Double) {
        smooth = if (smooth.isNaN()) db else smooth * 0.6 + db * 0.4
        recent.addLast(elapsedMs to smooth)
        while (recent.first().first < elapsedMs - WINDOW_MS) recent.removeFirst()
        val lowest = recent.minOf { it.second }
        floorDb = if (elapsedMs < LEARN_MS) min(lowest, -45.0) else lowest
    }

    private companion object {
        const val LEARN_MS = 1_000.0
        const val WINDOW_MS = 4_000.0
    }

    /** El usuario pulsó «Terminé». */
    fun finish(): Status {
        if (status == Status.SPEAKING) status = Status.FINISHED else if (status == Status.WAITING) status = Status.NO_SPEECH
        return status
    }
}
