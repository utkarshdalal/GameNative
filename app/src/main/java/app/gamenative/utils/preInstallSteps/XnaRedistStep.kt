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
        val step = installer(SteamInstallScriptRegistry.runProcessSteps(gameDir, scriptName))
        if (step == null) {
            MarkerUtils.addMarker(gameDirPath, marker)
            return null
        }
        return "msiexec /i \"${step.path}\" /quiet /norestart"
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

    /** The first step whose program is an XNA redistributable older than the version Wine replaces. */
    internal fun installer(steps: List<SteamInstallScriptRegistry.RunProcessStep>): SteamInstallScriptRegistry.RunProcessStep? =
        steps.firstOrNull { step ->
            val file = step.file ?: return@firstOrNull false
            val major = INSTALLER.find(file.name)?.groupValues?.get(1)?.toIntOrNull() ?: return@firstOrNull false
            file.isFile && major < FIRST_REPLACED_MAJOR && step.requires64BitWindows != false
        }
}
