package com.parlalab.app.speech

import android.content.res.AssetManager
import android.os.Process
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Whisper Small en el teléfono, mediante whisper.cpp. */
class NativeWhisper(assets: AssetManager, path: String) {
    private val handle: Long
    private val oneAtATime = Mutex()
    private val threads = Cpu.fastCores()

    init {
        System.loadLibrary(if (Cpu.isModern) "whisper_fast" else "whisper_base")
        handle = open(assets, path)
        check(handle != 0L) { "No se pudo abrir el modelo de Whisper." }
    }

    /** null si falló. Al cancelar la corrutina se interrumpe el cálculo, que si no seguiría gastando batería. */
    suspend fun transcribe(pcm: ShortArray): String? = oneAtATime.withLock {
        val work = CoroutineScope(Dispatchers.Default).async { run(handle, pcm, threads) }
        try {
            work.await()
        } finally {
            if (!work.isCompleted) {
                cancel(handle)
                // Hay que esperar: el motor no admite otra frase hasta que esta suelte la memoria.
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { work.join() }
            }
        }
    }

    private external fun open(assets: AssetManager, path: String): Long
    private external fun run(handle: Long, pcm: ShortArray, threads: Int): String?
    private external fun cancel(handle: Long)

    companion object {
        /** El motor necesita un procesador de 64 bits. */
        fun isSupported(): Boolean = Process.is64Bit()
    }
}
