package com.parlalab.core.speech

import java.nio.ByteBuffer
import java.nio.ByteOrder

object Wav {
    /** Cabecera de 44 bytes para PCM de 16 bits mono. */
    fun header(dataBytes: Int, sampleRate: Int): ByteArray = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()); putInt(36 + dataBytes); put("WAVEfmt ".toByteArray())
        putInt(16); putShort(1); putShort(1); putInt(sampleRate); putInt(sampleRate * 2); putShort(2); putShort(16)
        put("data".toByteArray()); putInt(dataBytes)
    }.array()

    /** Muestras de un WAV PCM de 16 bits mono, como los que graba la app. */
    fun samples(bytes: ByteArray): ShortArray {
        require(bytes.size >= 44 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF") { "No es un archivo WAV." }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var at = 12
        while (at + 8 <= bytes.size) {
            val size = buffer.getInt(at + 4)
            if (String(bytes, at, 4, Charsets.US_ASCII) == "data") {
                val count = minOf(size, bytes.size - at - 8) / 2
                return ShortArray(count) { buffer.getShort(at + 8 + 2 * it) }
            }
            at += 8 + size + (size and 1)
        }
        return ShortArray(0)
    }
}
