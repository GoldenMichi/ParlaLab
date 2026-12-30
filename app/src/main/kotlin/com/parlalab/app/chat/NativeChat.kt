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

/** Modelo de lenguaje en el teléfono, mediante llama.cpp. Lee el archivo sin copiarlo; [open] tarda unos segundos. */
class NativeChat : ChatModel {
    @Volatile private var handle = 0L
    private var listener: ((String) -> Boolean)? = null
    private val oneAtATime = Mutex()
    internal var threads = Cpu.fastCores()

    val loading: Float get() = progress()

    fun open(model: AssetFileDescriptor) {
        handle = open(model.parcelFileDescriptor.fd, model.startOffset, model.length, "libggml-cpu-${Cpu.chatVariant()}.so", CONTEXT)
        check(handle != 0L) { "No se pudo abrir el modelo de conversación." }
    }

    override suspend fun complete(prompt: String, maxTokens: Int, onText: (String) -> Boolean): String = oneAtATime.withLock {
        check(handle != 0L) { "El modelo está cerrado." }
        val start = SystemClock.elapsedRealtime()
        var first = 0L
        var steps = 0
        listener = { text -> if (steps++ == 0) first = SystemClock.elapsedRealtime(); onText(text) }
        val work = CoroutineScope(Dispatchers.Default).async { generate(handle, prompt.toByteArray(), maxTokens, threads) }
        try {
            work.await()?.decodeToString() ?: error("El modelo no pudo responder.")
        } finally {
            if (!work.isCompleted) {
                cancel(handle)
                withContext(NonCancellable) { work.join() }
            }
            listener = null
            val writing = SystemClock.elapsedRealtime() - first
            Log.i("ParlaChat", "$threads hilos: empezó a los ${first - start} ms; $steps tokens en $writing ms")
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

    private external fun open(fd: Int, offset: Long, length: Long, backend: String, contextSize: Int): Long
    private external fun progress(): Float
    private external fun generate(handle: Long, prompt: ByteArray, maxTokens: Int, threads: Int): ByteArray?
    private external fun cancel(handle: Long)
    private external fun close(handle: Long)

    companion object {
        private const val CONTEXT = 4096
        init { System.loadLibrary("parlachat") }
    }
}
