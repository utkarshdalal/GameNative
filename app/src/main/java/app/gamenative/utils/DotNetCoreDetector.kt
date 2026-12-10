package app.gamenative.utils

import java.io.File

/** Detects .NET Core / .NET 5+ (CoreCLR) games, which need runtime settings that suit Wine and FEX. */
object DotNetCoreDetector {
    /**
     * Wine's ICU lacks symbols .NET loads at startup; NLS keeps culture lookups working, unlike invariant mode.
     * Write-xor-execute double mapping makes run-time code patching spin forever under FEX.
     */
    val DEFAULT_ENV = mapOf(
        "DOTNET_SYSTEM_GLOBALIZATION_USENLS" to "true",
        "DOTNET_EnableWriteXorExecute" to "0",
    )

    private val runtimeFiles = setOf("hostfxr.dll", "coreclr.dll")

    private fun isMarker(file: File): Boolean {
        val name = file.name.lowercase()
        return name.endsWith(".runtimeconfig.json") || name in runtimeFiles
    }

    /** True when [installDir] or one of its direct subfolders holds a *.runtimeconfig.json, hostfxr.dll or coreclr.dll. */
    fun isDotNetCore(installDir: File): Boolean {
        val top = installDir.listFiles() ?: return false
        if (top.any { it.isFile && isMarker(it) }) return true
        return top.asSequence()
            .filter { it.isDirectory }
            .any { dir -> dir.listFiles()?.any { it.isFile && isMarker(it) } == true }
    }
}
