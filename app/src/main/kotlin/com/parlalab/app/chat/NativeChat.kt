package com.parlalab.app.chat

import android.content.res.AssetFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.annotation.Keep
import com.parlalab.app.speech.Cpu
import com.parlalab.core.chat.ChatModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** [pieces] por segundo: una palabra ocupa 1,3 piezas de media. [variant] es la versión del cálculo que admitió el procesador. */
data class AiSpeed(val firstMs: Long, val pieces: Float, val threads: Int, val variant: String)

/** Modelo de lenguaje en el teléfono, mediante llama.cpp. Lee el archivo sin copiarlo; [open] tarda unos segundos. */
class NativeChat : ChatModel {
    @Volatile private var handle = 0L
    private var listener: ((String) -> Boolean)? = null
    private val oneAtATime = Mutex()
    internal var threads = Cpu.fastCores()

    val loading: Float get() = progress()

    fun open(model: AssetFileDescriptor) {
        handle = open(model.parcelFileDescriptor.fd, model.startOffset, model.length, Cpu.chatLibraries.joinToString(","), CONTEXT)
        check(handle != 0L) { "No se pudo abrir el modelo de conversación." }
    }

    /** Medidas de la última respuesta; null si todavía no hubo ninguna. */
    @Volatile var speed: AiSpeed? = null
        private set

    override suspend fun prepare(text: String) = prepare(text, keep = false)

    /** Lee las instrucciones y las guarda como punto de partida de cualquier conversación. */
    suspend fun prepareStart(text: String) = prepare(text, keep = true)

    private suspend fun prepare(text: String, keep: Boolean) = running { prepare(handle, text.toByteArray(), threads, keep) }.let { check(it) { "El modelo no pudo leer el texto." } }

    /** Ejecuta un cálculo cada vez. Al cancelar, lo detiene y espera a que pare. */
    private suspend fun <T> running(block: () -> T): T = oneAtATime.withLock {
        check(handle != 0L) { "El modelo está cerrado." }
        val work = CoroutineScope(Dispatchers.Default).async { block() }
        try {
            work.await()
        } finally {
            if (!work.isCompleted) {
                cancel(handle)
                withContext(NonCancellable) { work.join() }
            }
        }
    }

    override suspend fun complete(prompt: String, maxTokens: Int, onText: (String) -> Boolean): String = running {
        val start = SystemClock.elapsedRealtime()
        var first = 0L
        var steps = 0
        listener = { text -> if (steps++ == 0) first = SystemClock.elapsedRealtime(); onText(text) }
        try {
            generate(handle, prompt.toByteArray(), maxTokens, threads)?.decodeToString() ?: error("El modelo no pudo responder.")
        } finally {
            listener = null
            val writing = SystemClock.elapsedRealtime() - first
            if (steps > 0) Log.i("ParlaChat", "$threads hilos: empezó a los ${first - start} ms; $steps tokens en $writing ms")
            if (steps > 3) speed = AiSpeed(first - start, (steps - 1) * 1000f / writing.coerceAtLeast(1), threads, backend().removePrefix("libggml-cpu-").removeSuffix(".so"))
        }
    }

    /** Libera la memoria, que son varios cientos de megas. */
    suspend fun close() = oneAtATime.withLock {
        val old = handle
        handle = 0
        if (old != 0L) withContext(Dispatchers.Default) { close(old) }
    }

    @Keep // Lo llama el código nativo
    private fun onText(utf8: ByteArray): Boolean = listener?.invoke(utf8.decodeToString()) ?: false

    private external fun open(fd: Int, offset: Long, length: Long, backends: String, contextSize: Int): Long
    private external fun progress(): Float
    private external fun generate(handle: Long, prompt: ByteArray, maxTokens: Int, threads: Int): ByteArray?
    private external fun prepare(handle: Long, prompt: ByteArray, threads: Int, keep: Boolean): Boolean
    private external fun backend(): String
    private external fun cancel(handle: Long)
    private external fun close(handle: Long)

    companion object {
        private const val CONTEXT = 4096
        init { System.loadLibrary("parlachat") }
    }
}
