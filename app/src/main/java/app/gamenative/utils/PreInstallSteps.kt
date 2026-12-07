package app.gamenative.utils

import app.gamenative.data.GameSource
import app.gamenative.enums.Marker
import com.winlator.container.Container
import java.io.File
import timber.log.Timber

/**
 * Determines whether pre-install steps (GOG script interpreter, Ubisoft Connect) need to run
 * as Wine guest programs before the game launches. These installers require wine explorer
 * and cannot be run via execShellCommand.
 *
 * Each returned entry contains the marker and complete guest executable string for one
 * Wine session. The caller chains them via termination callbacks and persists markers
 * per-step as they complete.
 *
 * Completion is tracked via marker files in the game directory (not container config),
 * so importing a container config won't incorrectly skip pre-install steps.
 */
object PreInstallSteps {
    data class PreInstallCommand(
        val marker: Marker,
        val executable: String,
        /** See [PreInstallStep.viaShell]: false means the command runs without a `cmd` wrapper. */
        val viaShell: Boolean,
    )

    private val steps: List<PreInstallStep> = listOf(
        GogScriptInterpreterStep,
        GogSupportCommandsStep,
        GogBonusInstallerStep,
        UbisoftConnectStep,
        KnownInstallScriptStep,
        DotNetFramework40Step,
        DotNetFrameworkStep,
        XnaRedistStep,
        StoreFirstRunStep,
    )

    private var stepsProvider: () -> List<PreInstallStep> = { steps }
    private fun currentSteps(): List<PreInstallStep> = stepsProvider()
    private fun allMarkers(): List<Marker> = currentSteps().map { it.marker }.distinct()

    /**
     * Returns a list of pre-install commands (marker + guest executable). Each entry is a
     * separate Wine session. Returns empty list if nothing needs installing.
     */
    fun getPreInstallCommands(
        container: Container,
        appId: String,
        gameSource: GameSource,
        screenInfo: String,
        containerVariantChanged: Boolean,
    ): List<PreInstallCommand> {
        running = null
        val gameDir = getGameDir(container) ?: return emptyList()
        val gameDirPath = gameDir.absolutePath

        if (markersStale(container, containerVariantChanged)) resetMarkers(gameDirPath)

        val commands = mutableListOf<PreInstallCommand>()

        for (step in currentSteps()) {
            if (step.appliesTo(
                    container = container,
                    gameSource = gameSource,
                    gameDirPath = gameDirPath,
                )
            ) {
                step.buildCommand(
                    container = container,
                    appId = appId,
                    gameSource = gameSource,
                    gameDir = gameDir,
                    gameDirPath = gameDirPath,
                )?.let { cmd ->
                    // Logged here rather than by the step: a step's `buildCommand` also runs for
                    // `hasPendingSteps`, which stops at the first hit and launches nothing.
                    Timber.i(
                        "pre-install: %s -> %s%s",
                        step.marker.name,
                        cmd,
                        if (step.viaShell) "" else " (no shell)",
                    )
                    commands.add(
                        PreInstallCommand(
                            marker = step.marker,
                            executable = wrapAsGuestExecutable(cmd, screenInfo, step.viaShell),
                            viaShell = step.viaShell,
                        ),
                    )
                }
            }
        }

        if (commands.isEmpty()) touchPrefixStamp(container)
        return commands
    }

    /** Whether any pre-install step would run for this launch; asked before the session's server is chosen. */
    fun hasPendingSteps(
        container: Container,
        appId: String,
        gameSource: GameSource,
        containerVariantChanged: Boolean,
    ): Boolean {
        val gameDir = getGameDir(container) ?: return false
        val gameDirPath = gameDir.absolutePath
        if (markersStale(container, containerVariantChanged, prefixMayNotExistYet = true)) resetMarkers(gameDirPath)
        return currentSteps().any { step ->
            step.appliesTo(container, gameSource, gameDirPath) &&
                step.buildCommand(container, appId, gameSource, gameDir, gameDirPath) != null
        }
    }

    fun markAllDone(container: Container) {
        val gameDir = getGameDir(container) ?: return
        val gameDirPath = gameDir.absolutePath
        for (marker in allMarkers()) {
            MarkerUtils.addMarker(gameDirPath, marker)
        }
        touchPrefixStamp(container)
    }

    fun markStepDone(container: Container, marker: Marker) {
        val gameDir = getGameDir(container) ?: return
        val gameDirPath = gameDir.absolutePath
        MarkerUtils.addMarker(gameDirPath, marker)
        touchPrefixStamp(container)
    }

    /** True when [marker] was written after the launch's steps were chosen, by an earlier step of the same launch. */
    fun isDone(container: Container, marker: Marker): Boolean =
        getGameDir(container)?.let { MarkerUtils.hasMarker(it.absolutePath, marker) } == true

    @Volatile private var running: PreInstallStep? = null

    /** Whether the step running now asked to keep the boot splash up; see [PreInstallStep.keepsBootSplash]. */
    fun keepsBootSplash(): Boolean = running?.keepsBootSplash == true

    fun beforeStep(container: Container, marker: Marker) {
        running = currentSteps().firstOrNull { it.marker == marker }
        runCatching { running?.beforeRun(container) }
            .onFailure { Timber.w(it, "pre-install: %s beforeRun failed", marker.name) }
    }

    fun afterStep(container: Container, marker: Marker) {
        running = null
        runCatching { currentSteps().firstOrNull { it.marker == marker }?.afterRun(container) }
            .onFailure { Timber.w(it, "pre-install: %s afterRun failed", marker.name) }
    }

    /**
     * Pre-install steps write into the Wine prefix (registry, system32), so a recreated
     * prefix must re-run them even though the game-dir markers survived. The stamp lives
     * inside the prefix and disappears with it.
     */
    private fun prefixStamp(container: Container): File? {
        val root = container.rootDir?.absolutePath?.takeIf { it.isNotEmpty() } ?: return null
        val prefix = File(root, ".wine")
        if (!prefix.isDirectory) return null
        return File(prefix, ".gamenative_preinstall_done")
    }

    private fun markersStale(
        container: Container,
        containerVariantChanged: Boolean,
        prefixMayNotExistYet: Boolean = false,
    ): Boolean {
        if (containerVariantChanged) return true
        val stamp = prefixStamp(container)
        if (stamp == null) return prefixMayNotExistYet && container.rootDir?.absolutePath?.isNotEmpty() == true
        return !stamp.exists()
    }

    private fun touchPrefixStamp(container: Container) {
        val stamp = prefixStamp(container) ?: return
        runCatching { stamp.createNewFile() }
    }

    private fun resetMarkers(gameDirPath: String) {
        for (marker in allMarkers()) {
            MarkerUtils.removeMarker(gameDirPath, marker)
        }
    }

    private fun wrapAsGuestExecutable(
        cmdChain: String,
        screenInfo: String,
        viaShell: Boolean,
    ): String {
        val desktop = "wine explorer /desktop=shell,$screenInfo"
        // A step that is one program needs neither the shell nor its console: `cmd.exe` is a
        // console application, so wrapping it puts a black window on the virtual desktop for as
        // long as the step runs. The session ends when the program exits, and
        // `chainPreInstallSteps` runs `wineserver -k` after it either way.
        if (!viaShell) return "$desktop ${unquotedArgs(cmdChain)}"
        val wrapped = "winhandler.exe cmd /c \"$cmdChain & taskkill /F /IM explorer.exe & wineserver -k\""
        return "$desktop $wrapped"
    }

    /**
     * [windowsCommand] with its quotes taken out and the spaces inside each argument escaped as `\ `.
     *
     * Explorer hands the rest of its own command line to `CreateProcess` unchanged, and Wine builds that
     * line from the launcher's argv, escaping any quote character an argument carries as `\"`. The
     * launcher's argv split keeps quote characters in the argument, so a quoted program reached
     * `CreateProcess` as `\"A:\x.bat\"` and never started. An argument split on `\ ` carries no quotes;
     * Wine puts back the quotes it needs around an argument with a space.
     */
    internal fun unquotedArgs(windowsCommand: String): String {
        val args = mutableListOf<String>()
        val current = StringBuilder()
        var quoted = false
        for (c in windowsCommand + " ") {
            when {
                c == '"' -> quoted = !quoted
                c.isWhitespace() && !quoted -> {
                    if (current.isNotEmpty()) args += current.toString()
                    current.setLength(0)
                }
                else -> current.append(c)
            }
        }
        return args.joinToString(" ") { it.replace(" ", "\\ ") }
    }

    internal fun getGameDir(container: Container): File? {
        for (drive in Container.drivesIterator(container.drives)) {
            if (drive[0].equals("A", ignoreCase = true)) return File(drive[1])
        }
        return null
    }

    /**
     * Test-only hook to override the pre-install step provider.
     * Not intended for production code paths.
     *
     * @param provider Steps provider for tests; pass null to restore the default provider.
     */
    internal fun setStepsProviderForTests(provider: (() -> List<PreInstallStep>)?) {
        stepsProvider = provider ?: { steps }
    }
}
