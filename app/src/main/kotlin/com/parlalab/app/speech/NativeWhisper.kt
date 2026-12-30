package com.parlalab.app.speech

import android.content.res.AssetManager
import android.os.Process
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/** Whisper Small en el teléfono, mediante whisper.cpp. */
class NativeWhisper(assets: AssetManager, path: String) {
    private val handle: Long
    private val oneAtATime = Mutex()
    private val threads = fastCores()

    init {
        System.loadLibrary(if (isModernCpu()) "whisper_fast" else "whisper_base")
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

        private fun isModernCpu(): Boolean {
            val info = runCatching { File("/proc/cpuinfo").readText() }.getOrDefault("")
            val features = Regex("(?m)^(?:Features|flags)\\s*:(.*)$").find(info)?.groupValues?.get(1)?.split(' ')?.toSet().orEmpty()
            return features.containsAll(listOf("asimddp", "asimdhp", "fphp")) || features.containsAll(listOf("avx2", "fma", "f16c", "bmi2"))
        }

        /** Los núcleos lentos retrasan a los rápidos: se usan solo los rápidos, entre 2 y 4. */
        private fun fastCores(): Int {
            val speeds = (0 until Runtime.getRuntime().availableProcessors()).mapNotNull { i ->
                runCatching { File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq").readText().trim().toInt() }.getOrNull()
            }
            val slowest = speeds.minOrNull() ?: return Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
            val fast = speeds.count { it > slowest }
            return (if (fast == 0) speeds.size else fast).coerceIn(2, 4)
        }
    }
}
