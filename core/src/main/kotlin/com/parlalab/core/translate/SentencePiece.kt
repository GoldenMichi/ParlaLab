package com.parlalab.core.translate

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.Normalizer

/** Divide el texto en piezas de un modelo SentencePiece unigrama (.spm), por el camino más probable. */
class SentencePiece(model: ByteArray) {
    private val scores = HashMap<String, Float>(64_000)
    /** Número de cada pieza, en el orden del modelo. */
    val ids: Map<String, Int>
    private val longest: Int
    private val unknown: Float

    init {
        val order = ArrayList<String>()
        read(model) { field, piece -> if (field == 1) order += readPiece(piece) }
        ids = order.withIndex().associate { it.value to it.index }
        require(scores.isNotEmpty()) { "El modelo de SentencePiece está vacío." }
        longest = scores.keys.maxOf { it.length }
        unknown = scores.values.min() - 10f
    }

    private fun readPiece(piece: ByteBuffer): String {
        var text = ""
        var score = 0f
        var type = 1
        read(piece, { field, value -> if (field == 3) type = value.toInt() }, { field, bits -> if (field == 2) score = Float.fromBits(bits) }) { field, bytes ->
            if (field == 1) text = ByteArray(bytes.remaining()).also { bytes.get(it) }.decodeToString()
        }
        if (type == 1 && text.isNotEmpty()) scores[text] = score // 1 = pieza normal
        return text
    }

    fun split(text: String): List<String> {
        val clean = Normalizer.normalize(text, Normalizer.Form.NFKC).trim().replace(Regex("\\s+"), " ")
        if (clean.isEmpty()) return emptyList()
        val s = SPACE + clean.replace(' ', SPACE)
        val best = FloatArray(s.length + 1) { Float.NEGATIVE_INFINITY }
        val from = IntArray(s.length + 1)
        best[0] = 0f
        for (i in s.indices) {
            if (best[i] == Float.NEGATIVE_INFINITY) continue
            for (end in i + 1..minOf(s.length, i + longest)) {
                val score = scores[s.substring(i, end)] ?: if (end == i + 1) unknown else continue
                if (best[i] + score > best[end]) { best[end] = best[i] + score; from[end] = i }
            }
        }
        val pieces = ArrayList<String>()
        var end = s.length
        while (end > 0) { pieces += s.substring(from[end], end); end = from[end] }
        return pieces.asReversed()
    }

    companion object {
        /** Marca de inicio de palabra. */
        const val SPACE = '▁'

        fun join(pieces: List<String>): String = pieces.joinToString("").replace(SPACE, ' ').trim()

        /** Lector mínimo del formato protobuf en que se guarda el modelo. */
        private fun read(bytes: ByteArray, onBytes: (Int, ByteBuffer) -> Unit) = read(ByteBuffer.wrap(bytes), { _, _ -> }, { _, _ -> }, onBytes)

        private fun read(source: ByteBuffer, onNumber: (Int, Long) -> Unit, onFixed: (Int, Int) -> Unit, onBytes: (Int, ByteBuffer) -> Unit) {
            val b = source.slice().order(ByteOrder.LITTLE_ENDIAN)
            fun varint(): Long {
                var value = 0L
                var shift = 0
                while (true) {
                    val byte = b.get().toInt()
                    value = value or ((byte and 0x7F).toLong() shl shift)
                    if (byte >= 0) return value
                    shift += 7
                }
            }
            while (b.hasRemaining()) {
                val tag = varint().toInt()
                when (tag and 7) {
                    0 -> onNumber(tag ushr 3, varint())
                    1 -> b.position(b.position() + 8)
                    2 -> {
                        val length = varint().toInt()
                        val part = b.slice().apply { limit(length) }
                        b.position(b.position() + length)
                        onBytes(tag ushr 3, part)
                    }
                    5 -> onFixed(tag ushr 3, b.getInt())
                    else -> error("Formato desconocido en el modelo de SentencePiece.")
                }
            }
        }
    }
}
