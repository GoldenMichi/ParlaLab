package com.parlalab.app.speech

import android.os.Build
import java.io.File

/** Qué admite este procesador, para usar la versión más rápida de cada motor. */
object Cpu {
    private val features: Set<String> by lazy {
        val info = runCatching { File("/proc/cpuinfo").readText() }.getOrDefault("")
        Regex("(?m)^(?:Features|flags)\\s*:(.*)$").find(info)?.groupValues?.get(1)?.split(' ')?.toSet().orEmpty()
    }

    private fun has(vararg names: String) = features.containsAll(names.toList())

    val isModern: Boolean get() = has("asimddp", "asimdhp", "fphp") || has("avx2", "fma", "f16c", "bmi2")

    /** Bibliotecas de cálculo de llama.cpp, de la más rápida a la más compatible. Cada una comprueba si este procesador la admite. */
    val chatLibraries: List<String> =
        (if (Build.SUPPORTED_ABIS.first().startsWith("x86")) listOf("haswell", "sse42") else listOf("android_armv8.6_1", "android_armv8.2_2", "android_armv8.0_1"))
            .map { "libggml-cpu-$it.so" }

    /** Los núcleos lentos retrasan a los rápidos: se usan solo los rápidos, entre 2 y 4. */
    fun fastCores(): Int {
        val speeds = (0 until Runtime.getRuntime().availableProcessors()).mapNotNull { i ->
            runCatching { File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq").readText().trim().toInt() }.getOrNull()
        }
        val slowest = speeds.minOrNull() ?: return Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        val fast = speeds.count { it > slowest }
        return (if (fast == 0) speeds.size else fast).coerceIn(2, 4)
    }
}
