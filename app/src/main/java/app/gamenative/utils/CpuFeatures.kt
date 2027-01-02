package app.gamenative.utils

import java.io.File

object CpuFeatures {
    /** False when a core lacks the ARMv8.1 LSE atomics, as on a Cortex-A57 or A53. True when the kernel gives no feature list. */
    val hasLseAtomics: Boolean by lazy {
        runCatching { hasLseAtomics(File("/proc/cpuinfo").readText()) }.getOrDefault(true)
    }

    fun hasLseAtomics(cpuInfo: String): Boolean {
        val cores = cpuInfo.lineSequence()
            .filter { it.startsWith("Features") }
            .map { it.substringAfter(':').trim().split(Regex("\\s+")) }
            .toList()
        return cores.isEmpty() || cores.all { "atomics" in it }
    }
}
