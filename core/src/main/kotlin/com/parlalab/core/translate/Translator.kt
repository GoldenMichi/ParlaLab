package com.parlalab.core.translate

/** Red neuronal que reescribe un texto: la traducción (Marian) o la corrección gramatical (T5). Implementada en la app con ONNX Runtime. */
interface TranslationNetwork {
    /** Lee la frase de origen y prepara [Decoding]. */
    fun <T> translate(source: LongArray, block: (Decoding) -> T): T

    fun interface Decoding {
        /** Puntuación de cada palabra del vocabulario como siguiente a [soFar]. */
        fun next(soFar: LongArray): FloatArray
    }
}

/** Reescribe un texto eligiendo en cada paso la pieza más probable. */
class Translator(private val pieces: SentencePiece, private val ids: Map<String, Int>, private val network: TranslationNetwork) {
    private val words = arrayOfNulls<String>(ids.values.max() + 1).also { table -> ids.forEach { (piece, id) -> table[id] = piece } }
    private val end = ids.getValue("</s>")
    private val unknown = ids.getValue("<unk>")
    private val pad = ids.getValue("<pad>")

    fun translate(text: String): String {
        val source = pieces.split(text).take(MAX_SOURCE).map { (ids[it] ?: unknown).toLong() }
        if (source.isEmpty()) return ""
        return network.translate((source + end.toLong()).toLongArray()) { decoding ->
            val out = arrayListOf(pad.toLong()) // El modelo empieza a escribir desde <pad>
            val limit = source.size * 2 + 10
            while (out.size <= limit) {
                val scores = decoding.next(out.toLongArray())
                var best = end
                for (i in scores.indices) if (i != pad && i != unknown && scores[i] > scores[best]) best = i
                if (best == end) break
                out += best.toLong()
            }
            SentencePiece.join(out.drop(1).mapNotNull { words.getOrNull(it.toInt()) })
        }
    }

    private companion object { const val MAX_SOURCE = 120 }
}
