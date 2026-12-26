package com.parlalab.app.speech

import com.parlalab.core.phonetics.PhoneticEngine

/** Motor acústico nativo: PocketSphinx más la comparación de sonidos de phonetic.c. */
class NativePhonetics(modelFolder: String) : PhoneticEngine {
    private val handle: Long = open(modelFolder)

    init { check(handle != 0L) { "No se pudo abrir el modelo acústico." } }

    /** El motor guarda estado: una frase a la vez. */
    @Synchronized
    override fun assess(pcm: ShortArray, lexicon: String, words: String): String? = run(handle, pcm, lexicon, words)

    private external fun open(folder: String): Long
    private external fun run(handle: Long, pcm: ShortArray, lexicon: String, words: String): String?
    @Suppress("unused") private external fun close(handle: Long)

    private companion object { init { System.loadLibrary("parlaphone") } }
}
