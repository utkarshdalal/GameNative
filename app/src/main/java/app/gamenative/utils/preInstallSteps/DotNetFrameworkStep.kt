package app.gamenative.utils

import app.gamenative.data.GameSource
import app.gamenative.enums.Marker
import com.winlator.container.Container
import com.winlator.core.WineRegistryEditor
import java.io.File
import timber.log.Timber

/**
 * Installs .NET Framework 4.x from the installer the game ships, for a title whose own launcher
 * does not run on Wine Mono.
 *
 * The program is the one the game's Steam install script names for its `CommonRedist\.NET\4.x`
 * step, run with that step's arguments, the way Steam would run it on Windows. Only a container a
 * game fix opted in ([ENABLED_EXTRA]) gets the step: most games that ship the redistributable run
 * on Wine Mono.
 *
 * Before the session: a copy of what the installer may change is kept, Wine Mono's installer records
 * come out of the registry, and the Windows version is set to the one the installer accepts. After
 * it: with `NDP\v4\Full` `Release` present and Microsoft's `mscoree.dll` in place, `mscoree` is set
 * native and the Windows version restored; otherwise the copy is put back, so the container is on
 * Wine Mono exactly as before. The framework's marker is written after either outcome, so a failed
 * install is not retried until Verify Files or a new prefix clears it.
 */
object DotNetFrameworkStep : PreInstallStep {
    private const val TAG = "DotNetFrameworkStep"

    const val ENABLED_EXTRA = "installDotNetFramework"

    private const val NDP_FULL_KEY = "Software\\Microsoft\\NET Framework Setup\\NDP\\v4\\Full"
    private const val NDP_FULL_KEY_32 = "Software\\Wow6432Node\\Microsoft\\NET Framework Setup\\NDP\\v4\\Full"
    private const val WINE_KEY = "Software\\Wine"
    private const val DLL_OVERRIDES_KEY = "Software\\Wine\\DllOverrides"
    private const val INSTALLER_WINDOWS_VERSION = "win7"
    private const val ROLLBACK_DIR = ".dotnet_framework_rollback"
    private const val ABSENT_LIST = "absent"
    private const val REQUIRED_FREE_BYTES = 5L * 1024 * 1024 * 1024
    private const val MONO_MSCOREE_MARK = "WINE_MONO_OVERRIDES"
    private val MSCOREE = listOf("drive_c/windows/system32/mscoree.dll", "drive_c/windows/syswow64/mscoree.dll")
    /** Everything the installer's MSIs, its setup and its MSI cache write outside the user's temp folder. */
    private val ROLLBACK_PATHS = listOf("system.reg", "user.reg", "userdef.reg") + MSCOREE +
        listOf("system32", "syswow64").flatMap { dir ->
            listOf(
                "aspnet_counters.dll",
                "msvcp110_clr0400.dll",
                "msvcp120_clr0400.dll",
                "msvcr100_clr0400.dll",
                "msvcr110_clr0400.dll",
                "msvcr120_clr0400.dll",
                "en-US/dfshim.dll.mui",
            ).map { "drive_c/windows/$dir/$it" }
        } +
        listOf(
            "drive_c/windows/Microsoft.NET",
            "drive_c/windows/assembly",
            "drive_c/windows/Installer",
            "drive_c/windows/Migration",
            "drive_c/windows/dd_SetupUtility.txt",
            "drive_c/Program Files (x86)/Microsoft.NET",
            "drive_c/ProgramData/Microsoft/NetFramework",
        )
    private val DOTNET_4_RUN_KEY = Regex("(?i)\\\\CommonRedist\\\\\\.NET\\\\4\\.")

    override val marker: Marker = Marker.DOTNET_FRAMEWORK_RUN

    override val viaShell: Boolean = false

    override fun appliesTo(container: Container, gameSource: GameSource, gameDirPath: String): Boolean =
        gameSource == GameSource.STEAM &&
            container.getExtra(ENABLED_EXTRA).toBoolean() &&
            !MarkerUtils.hasMarker(gameDirPath, marker)

    override fun buildCommand(
        container: Container,
        appId: String,
        gameSource: GameSource,
        gameDir: File,
        gameDirPath: String,
    ): String? {
        val wine = wineDir(container)
        if (isInstalled(wine)) {
            MarkerUtils.addMarker(gameDirPath, marker)
            return null
        }
        val step = installerStep(gameDir)
        if (step == null) {
            if (MarkerUtils.addMarker(gameDirPath, marker)) {
                Timber.tag(TAG).i("nothing to run: no .NET Framework 4 step with its program on disk in %s", gameDirPath)
            }
            return null
        }
        val free = wine.usableSpace
        if (free < REQUIRED_FREE_BYTES) {
            Timber.tag(TAG).w(
                "skipped: %d MB free, the .NET Framework installer needs about %d MB",
                free / (1024 * 1024),
                REQUIRED_FREE_BYTES / (1024 * 1024),
            )
            return null
        }
        val args = step.command.orEmpty()
        return if (args.isEmpty()) "\"${step.path}\"" else "\"${step.path}\" $args"
    }

    override fun beforeRun(container: Container) {
        val wine = wineDir(container)
        val rollback = File(wine, ROLLBACK_DIR)
        // An earlier run that never reached afterRun left its copy: that copy is the state to return to.
        if (!rollback.isDirectory) saveRollback(wine, rollback)
        if (!WineMono.unregister(container, wine)) Timber.tag(TAG).w("Wine Mono records not found in %s", wine)
        editRegistry(File(wine, "user.reg")) { it.setStringValue(WINE_KEY, "Version", INSTALLER_WINDOWS_VERSION) }
        Timber.tag(TAG).i("prepared %s: Wine Mono records removed, Windows version %s", container.id, INSTALLER_WINDOWS_VERSION)
    }

    override fun afterRun(container: Container) {
        val wine = wineDir(container)
        val rollback = File(wine, ROLLBACK_DIR)
        if (!rollback.isDirectory) return
        val release = release(wine)
        val nativeMscoree = MSCOREE.filter { isNative(File(wine, it)) }
        if (release != null && nativeMscoree.size == MSCOREE.size) {
            val previousVersion = WineRegistryEditor(File(rollback, "user.reg")).use { it.getStringValue(WINE_KEY, "Version") }
            editRegistry(File(wine, "user.reg")) { editor ->
                editor.setStringValue(DLL_OVERRIDES_KEY, "mscoree", "native")
                if (previousVersion == null) editor.removeValue(WINE_KEY, "Version") else editor.setStringValue(WINE_KEY, "Version", previousVersion)
            }
            Timber.tag(TAG).i("installed .NET Framework in %s: Release %d, mscoree native", container.id, release)
        } else {
            restoreRollback(wine, rollback)
            Timber.tag(TAG).w(
                "install failed in %s (Release %s, native mscoree %s), back on Wine Mono",
                container.id,
                release,
                nativeMscoree,
            )
        }
        rollback.deleteRecursively()
    }

    /** True once the prefix has .NET Framework 4 registered and `mscoree` loads Microsoft's copy. */
    fun isInstalled(wineDir: File): Boolean {
        if (release(wineDir) == null) return false
        val userReg = File(wineDir, "user.reg")
        if (!userReg.isFile) return false
        return WineRegistryEditor(userReg).use { it.getStringValue(DLL_OVERRIDES_KEY, "mscoree") } == "native"
    }

    internal fun installerStep(gameDir: File): SteamInstallScriptRegistry.RunProcessStep? =
        SteamInstallScriptRegistry.runProcessSteps(gameDir, null).firstOrNull { step ->
            step.hasRunKey?.let { DOTNET_4_RUN_KEY.containsMatchIn(it) } == true &&
                step.file?.isFile == true &&
                step.requires64BitWindows != false &&
                step.requirementOs.none { (key, value) -> key.equals("OSType", ignoreCase = true) && value.contains("XP", ignoreCase = true) }
        }

    private fun wineDir(container: Container) = File(container.rootDir, ".wine")

    private fun release(wineDir: File): Int? {
        val systemReg = File(wineDir, "system.reg")
        if (!systemReg.isFile) return null
        return WineRegistryEditor(systemReg).use { editor ->
            editor.getDwordValue(NDP_FULL_KEY, "Release") ?: editor.getDwordValue(NDP_FULL_KEY_32, "Release")
        }
    }

    private fun isNative(dll: File): Boolean =
        dll.isFile && !String(dll.readBytes(), Charsets.ISO_8859_1).contains(MONO_MSCOREE_MARK)

    private fun editRegistry(file: File, edit: (WineRegistryEditor) -> Unit) {
        WineRegistryEditor(file).use { editor ->
            editor.setCreateKeyIfNotExist(true)
            edit(editor)
        }
    }

    private fun saveRollback(wine: File, rollback: File) {
        val staging = File(wine, "$ROLLBACK_DIR.tmp")
        staging.deleteRecursively()
        staging.mkdirs()
        val absent = mutableListOf<String>()
        for (path in ROLLBACK_PATHS) {
            val source = File(wine, path)
            when {
                !source.exists() -> absent += path
                source.isFile -> source.copyTo(File(staging, path))
            }
        }
        File(staging, ABSENT_LIST).writeText(absent.joinToString("\n"))
        staging.renameTo(rollback)
    }

    private fun restoreRollback(wine: File, rollback: File) {
        File(rollback, ABSENT_LIST).readLines().filter { it.isNotBlank() }.forEach { File(wine, it).deleteRecursively() }
        for (path in ROLLBACK_PATHS) {
            val saved = File(rollback, path)
            if (saved.isFile) saved.copyTo(File(wine, path), overwrite = true)
        }
    }
}
