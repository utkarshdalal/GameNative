package app.gamenative.utils

import app.gamenative.data.GameSource
import app.gamenative.enums.Marker
import app.gamenative.service.SteamService
import com.winlator.container.Container
import java.io.File
import timber.log.Timber

/**
 * Installs XNA Framework 3.x or older from the redistributable the game's Steam install script names.
 *
 * Wine replaces XNA 4 with its own implementation and has none for the older versions, so a game
 * built on XNA 2.0, 3.0 or 3.1 only starts when Microsoft's assemblies are in the prefix. The XNA 4
 * redistributable is never run: Wine does not load it.
 */
object XnaRedistStep : PreInstallStep {
    private const val TAG = "XnaRedistStep"
    private const val FIRST_REPLACED_MAJOR = 4
    private val INSTALLER = Regex("(?i)^xnafx(\\d)\\d_redist\\.msi$")
    private val COMMAND_PATH = Regex("\"([^\"]+)\"|(\\S+)")
    private const val ASSEMBLY = "drive_c/windows/assembly/GAC_32/Microsoft.Xna.Framework"

    override val marker: Marker = Marker.XNA_REDIST_RUN

    override val viaShell: Boolean = false

    override val keepsBootSplash: Boolean = true

    override fun appliesTo(container: Container, gameSource: GameSource, gameDirPath: String): Boolean =
        gameSource == GameSource.STEAM && !MarkerUtils.hasMarker(gameDirPath, marker)

    override fun buildCommand(
        container: Container,
        appId: String,
        gameSource: GameSource,
        gameDir: File,
        gameDirPath: String,
    ): String? {
        val scriptName = runCatching {
            SteamService.getAppInfoOf(ContainerUtils.extractGameIdFromContainerId(container.id))?.installScript
        }.getOrNull()
        val path = installer(steps(gameDir, scriptName), gameDir)
        if (path == null) {
            MarkerUtils.addMarker(gameDirPath, marker)
            return null
        }
        return "msiexec /i \"$path\" /quiet /norestart"
    }

    /** Steps of the scripts Steam would run for the game, and of the redistributable scripts beside it. */
    private fun steps(gameDir: File, scriptName: String?): List<SteamInstallScriptRegistry.RunProcessStep> =
        (KnownInstallScriptStep.installScripts(gameDir, scriptName) + SteamInstallScriptRegistry.findCommonRedistScripts(gameDir))
            .distinctBy { it.absolutePath }
            .flatMap { script ->
                runCatching { SteamInstallScriptRegistry.parseRunProcessSteps(script.readText(), script, gameDir) }
                    .onFailure { Timber.tag(TAG).w(it, "Failed to read ${script.absolutePath}") }
                    .getOrDefault(emptyList())
            }

    override fun beforeRun(container: Container) = InstallWatchdog.start(File(container.rootDir, ".wine"))

    override fun afterRun(container: Container) {
        val stalled = InstallWatchdog.stop()
        val installed = File(File(container.rootDir, ".wine"), ASSEMBLY).isDirectory
        Timber.tag(TAG).i(
            "XNA redistributable for %s: assembly %s%s",
            container.id,
            if (installed) "installed" else "missing",
            if (stalled) ", installer ended after making no progress" else "",
        )
    }

    /**
     * The Windows path of the first XNA redistributable older than the version Wine replaces. A
     * script names it as the step's program, or as an argument of a step that runs `msiexec`.
     */
    internal fun installer(steps: List<SteamInstallScriptRegistry.RunProcessStep>, gameDir: File): String? =
        steps.asSequence()
            .filter { it.requires64BitWindows != false }
            .flatMap { step -> sequenceOf(step.path) + commandPaths(step.command) }
            .firstOrNull { path ->
                val name = path.substringAfterLast('\\').substringAfterLast('/')
                val major = INSTALLER.find(name)?.groupValues?.get(1)?.toIntOrNull() ?: return@firstOrNull false
                major < FIRST_REPLACED_MAJOR && SteamInstallScriptRegistry.hostFileFor(gameDir, path)?.isFile == true
            }

    private fun commandPaths(command: String?): Sequence<String> =
        COMMAND_PATH.findAll(command.orEmpty()).map { it.groupValues[1].ifEmpty { it.groupValues[2] } }
}
