package com.parlalab.core.phonetics

import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.sqrt

/** Volumen y tono de la voz cada 10 ms, medidos sobre la grabación. */
class VoiceTrack(pcm: ShortArray, private val sampleRate: Int = 16_000) {
    private val hop = sampleRate / 100
    val frames: Int = pcm.size / hop
    val db = DoubleArray(frames)
    /** Tono en semitonos respecto a 100 Hz; NaN si no hay voz sonora. */
    val pitch = DoubleArray(frames) { Double.NaN }

    init {
        // A 8 kHz basta para el tono y cuesta la cuarta parte.
        val half = FloatArray(pcm.size / 2) { (pcm[2 * it] + pcm[2 * it + 1]) / 2f }
        for (f in 0 until frames) {
            var sum = 0.0
            for (i in f * hop until (f + 1) * hop) sum += pcm[i].toDouble() * pcm[i]
            db[f] = 20 * log10(max(sqrt(sum / hop), 1.0))
        }
        val loud = (db.maxOrNull() ?: 0.0) - 28
        for (f in 0 until frames) if (db[f] > loud) pitch[f] = hertz(half, f * hop / 2)?.let { 12 * log2(it / 100) } ?: Double.NaN
        removeJumps()
    }

    private fun hertz(x: FloatArray, center: Int): Double? {
        val rate = sampleRate / 2
        val window = 320
        val from = center - window / 2
        val minLag = rate / 400
        val maxLag = rate / 70
        if (from < 0 || from + window + maxLag >= x.size) return null
        val values = DoubleArray(maxLag + 2)
        var best = 0.0
        for (lag in minLag..maxLag + 1) {
            var xy = 0.0; var xx = 1.0; var yy = 1.0
            for (i in from until from + window) { val a = x[i]; val b = x[i + lag]; xy += a * b; xx += a * a; yy += b * b }
            values[lag] = xy / sqrt(xx * yy)
            if (lag <= maxLag && values[lag] > best) best = values[lag]
        }
        if (best < 0.55) return null
        // El primer máximo casi tan alto como el mejor evita caer en la octava inferior.
        for (lag in minLag + 1..maxLag) {
            if (values[lag] >= best * 0.92 && values[lag] >= values[lag - 1] && values[lag] >= values[lag + 1]) return rate.toDouble() / lag
        }
        return null
    }

    private fun removeJumps() {
        val voiced = pitch.filter { !it.isNaN() }.sorted()
        if (voiced.isEmpty()) return
        val middle = voiced[voiced.size / 2]
        for (f in pitch.indices) if (!pitch[f].isNaN() && kotlin.math.abs(pitch[f] - middle) > 10) pitch[f] = Double.NaN
    }

    fun peakDb(from: Int, to: Int): Double = (from until to).filter { it in 0 until frames }.maxOfOrNull { db[it] } ?: 0.0
    fun meanPitch(from: Int, to: Int): Double? = (from until to).filter { it in 0 until frames && !pitch[it].isNaN() }.map { pitch[it] }.ifEmpty { null }?.average()

    /** Variación del tono en semitonos: una voz plana ronda 1, una natural pasa de 2. */
    fun pitchSpread(from: Int, to: Int): Double? {
        val v = (from until to).filter { it in 0 until frames && !pitch[it].isNaN() }.map { pitch[it] }
        if (v.size < 20) return null
        val mean = v.average()
        return sqrt(v.sumOf { (it - mean) * (it - mean) } / v.size)
    }
}
