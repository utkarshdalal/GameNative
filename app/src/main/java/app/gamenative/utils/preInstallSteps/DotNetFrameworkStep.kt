package app.gamenative.utils

import app.gamenative.data.GameSource
import app.gamenative.enums.Marker
import app.gamenative.service.SteamService
import com.winlator.container.Container
import com.winlator.core.WineRegistryEditor
import com.winlator.xenvironment.ImageFs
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
 * A 4.5 or later installer leaves `mscoree.dll`, the loader every .NET program starts through, to
 * Windows, so [DotNetFramework40Step] runs Microsoft's 4.0 installer first, the one that still ships
 * it, and this step runs the game's own on top.
 *
 * Before the first of the two sessions: a copy of what the installers may change is kept, Wine Mono's
 * installer records come out of the registry, and `fusion` and `ngen.exe` are set builtin. Each
 * session runs under the Windows version its installer accepts. After this step's session: with
 * `NDP\v4\Full` `Release` present and Microsoft's `mscoree.dll` in place, `mscoree` is set native and
 * the Windows version, `fusion` and `ngen.exe` restored, the setup leftovers removed and the framework
 * trimmed to what the game's own .NET programs load ([trim]); otherwise the copy is put back, so the
 * container is on Wine Mono exactly as before. The framework's marker is written after either outcome,
 * so a failed install is not retried until Verify Files or a new prefix clears it.
 */
object DotNetFrameworkStep : PreInstallStep {
    private const val TAG = "DotNetFrameworkStep"

    const val ENABLED_EXTRA = "installDotNetFramework"
    /**
     * Measured on device: the two installs add about 0.9 GB to the container, the self-extracting
     * installers about 0.25 GB each while they run, the 4.0 download 48 MB; about 1.4 GB at the peak,
     * with room for what was not sampled. [trim] runs after the peak.
     */
    internal const val REQUIRED_FREE_BYTES = 2560L * 1024 * 1024

    private const val NDP_FULL_KEY = "Software\\Microsoft\\NET Framework Setup\\NDP\\v4\\Full"
    private const val NDP_FULL_KEY_32 = "Software\\Wow6432Node\\Microsoft\\NET Framework Setup\\NDP\\v4\\Full"
    private const val WINE_KEY = "Software\\Wine"
    private const val DLL_OVERRIDES_KEY = "Software\\Wine\\DllOverrides"
    private const val INSTALLER_WINDOWS_VERSION = "win7"
    private const val ROLLBACK_DIR = ".dotnet_framework_rollback"
    private const val ABSENT_LIST = "absent"
    private const val MONO_MSCOREE_MARK = "WINE_MONO_OVERRIDES"
    private val INSTALL_OVERRIDES = listOf("fusion", "ngen.exe")
    private val OPTIMIZATION_SERVICES = listOf("32", "64").map { "System\\ControlSet001\\Services\\clr_optimization_v4.0.30319_$it" }
    private const val SERVICE_DISABLED = 4
    private val MSCOREE = listOf("drive_c/windows/system32/mscoree.dll", "drive_c/windows/syswow64/mscoree.dll")

    /**
     * Everything the 4.0 and 4.x installers' MSIs, their setup and the MSI cache write outside the
     * user's temp folder, taken from the MSIs' Component and Directory tables.
     */
    internal val ROLLBACK_PATHS = listOf("system.reg", "user.reg", "userdef.reg") +
        listOf("system32", "syswow64").flatMap { dir ->
            listOf(
                "mscoree.dll",
                "mscorier.dll",
                "dfshim.dll",
                "netfxperf.dll",
                "PresentationHost.exe",
                "PresentationHostProxy.dll",
                "UIAutomationCore.dll",
                "dxva2.dll",
                "evr.dll",
                "rgb9rast_2.dll",
                "aspnet_counters.dll",
                "msvcp110_clr0400.dll",
                "msvcp120_clr0400.dll",
                "msvcr100_clr0400.dll",
                "msvcr110_clr0400.dll",
                "msvcr120_clr0400.dll",
                "MUI/0409/mscorees.dll",
                "en-US/dfshim.dll.mui",
                "en-US/UIAutomationCore.dll.mui",
            ).map { "drive_c/windows/$dir/$it" }
        } +
        listOf(
            "drive_c/windows/Microsoft.NET",
            "drive_c/windows/assembly",
            "drive_c/windows/Installer",
            "drive_c/windows/Migration",
            "drive_c/windows/dd_SetupUtility.txt",
            "drive_c/Program Files/Microsoft.NET",
            "drive_c/Program Files (x86)/Microsoft.NET",
            "drive_c/ProgramData/Microsoft/NetFramework",
        )
    private val SETUP_LEFTOVERS = listOf(
        "drive_c/windows/Installer",
        "drive_c/windows/Migration",
        "drive_c/windows/dd_SetupUtility.txt",
        "drive_c/ProgramData/Microsoft/NetFramework",
    )
    private val SETUP_LOGS = listOf("dd_", "Microsoft .NET Framework 4", "ASPNETSetup_")
    private val SETUP_TEMP_FILES = listOf("msi", "STO")
    private val SETUP_HTML = Regex("HFI[0-9a-f]+\\.tmp\\.html")
    private val EXTRACTION_FOLDER = Regex("[0-9a-f]{16,}")
    private val DOTNET_4_RUN_KEY = Regex("(?i)\\\\CommonRedist\\\\\\.NET\\\\4\\.")

    private const val ASSEMBLY_DIR = "drive_c/windows/assembly"
    /** The precompiled native image caches: a speed-up the runtime does without, and nothing rebuilds them with the optimizer off. */
    private const val NATIVE_IMAGES_PREFIX = "NativeImages_"
    /** The copy of the installer each runtime keeps for repair and uninstall. */
    private val SETUP_CACHES = listOf("Framework", "Framework64").map { "drive_c/windows/Microsoft.NET/$it/v4.0.30319/SetupCache" }
    /** The 64-bit runtime and its assemblies, not loaded by a process that runs .NET as 32-bit. */
    internal val RUNTIME_64_PATHS = listOf(
        "drive_c/windows/Microsoft.NET/Framework64",
        "drive_c/windows/Microsoft.NET/assembly/GAC_64",
    )
    private const val CLR_ILONLY = 0x1
    private const val CLR_32BIT_REQUIRED = 0x2

    override val marker: Marker = Marker.DOTNET_FRAMEWORK_RUN

    override val viaShell: Boolean = false

    override val keepsBootSplash: Boolean = true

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
        if (!hasFreeSpace(wine)) return null
        // Without Microsoft's mscoree.dll the game's installer cannot finish: wait for the 4.0 installer.
        if (!MarkerUtils.hasMarker(gameDirPath, DotNetFramework40Step.marker) && !DotNetFramework40Step.installer(container).isFile) {
            Timber.tag(TAG).w("waiting: %s has not been downloaded", DotNetFramework40Step.FILE_NAME)
            return null
        }
        val args = step.command.orEmpty()
        return if (args.isEmpty()) "\"${step.path}\"" else "\"${step.path}\" $args"
    }

    override fun beforeRun(container: Container) = prepare(container, INSTALLER_WINDOWS_VERSION)

    override fun afterRun(container: Container) {
        val stalled = InstallWatchdog.stop()
        val wine = wineDir(container)
        val rollback = File(wine, ROLLBACK_DIR)
        DotNetFramework40Step.installer(container).delete()
        removeInstallerFolders(wine)
        if (!rollback.isDirectory) return
        val release = release(wine)
        val nativeMscoree = MSCOREE.filter { isNative(File(wine, it)) }
        if (!stalled && release != null && nativeMscoree.size == MSCOREE.size) {
            val (previousVersion, previousOverrides) = WineRegistryEditor(File(rollback, "user.reg")).use { saved ->
                saved.getStringValue(WINE_KEY, "Version") to INSTALL_OVERRIDES.associateWith { saved.getStringValue(DLL_OVERRIDES_KEY, it) }
            }
            editRegistry(File(wine, "user.reg")) { editor ->
                editor.setStringValue(DLL_OVERRIDES_KEY, "mscoree", "native")
                editor.restore(WINE_KEY, "Version", previousVersion)
                previousOverrides.forEach { (dll, value) -> editor.restore(DLL_OVERRIDES_KEY, dll, value) }
            }
            disableOptimizationService(wine)
            removeSetupLeftovers(wine, rollback)
            trim(container, wine)
            Timber.tag(TAG).i("installed .NET Framework in %s: Release %d, mscoree native", container.id, release)
        } else {
            restoreRollback(wine, rollback)
            Timber.tag(TAG).w(
                "install failed in %s (Release %s, native mscoree %s, stalled %s), back on Wine Mono",
                container.id,
                release,
                nativeMscoree,
                stalled,
            )
        }
        rollback.deleteRecursively()
    }

    /**
     * Every launch of an opted-in container, before anything runs in it: keeps the framework's
     * optimization service off once .NET Framework is installed, and gives up an install that was
     * left unfinished when there is no longer the space to finish it.
     */
    internal fun onLaunch(container: Container) {
        val wine = wineDir(container)
        if (isInstalled(wine)) {
            disableOptimizationService(wine)
        } else if (File(wine, ROLLBACK_DIR).isDirectory && wine.usableSpace < REQUIRED_FREE_BYTES) {
            abandon(container, "not enough free space")
        }
    }

    /**
     * The 4.x installer registers `mscorsvw.exe`, the service that compiles native images, to start
     * with Windows. Under Wine it crashes and is restarted over and over while the game runs.
     */
    private fun disableOptimizationService(wine: File) {
        val systemReg = File(wine, "system.reg")
        if (!systemReg.isFile) return
        WineRegistryEditor(systemReg).use { editor ->
            for (key in OPTIMIZATION_SERVICES) {
                val start = editor.getDwordValue(key, "Start") ?: continue
                if (start != SERVICE_DISABLED) editor.setDwordValue(key, "Start", SERVICE_DISABLED)
            }
        }
    }

    /** True once the prefix has .NET Framework 4 registered and `mscoree` loads Microsoft's copy. */
    fun isInstalled(wineDir: File): Boolean {
        if (release(wineDir) == null) return false
        val userReg = File(wineDir, "user.reg")
        if (!userReg.isFile) return false
        return WineRegistryEditor(userReg).use { it.getStringValue(DLL_OVERRIDES_KEY, "mscoree") } == "native"
    }

    /** True while this container is opted in and has neither .NET Framework nor a finished attempt. */
    internal fun isPending(container: Container, gameDirPath: String): Boolean =
        container.getExtra(ENABLED_EXTRA).toBoolean() &&
            !MarkerUtils.hasMarker(gameDirPath, marker) &&
            !isInstalled(wineDir(container))

    internal fun installerStep(gameDir: File): SteamInstallScriptRegistry.RunProcessStep? =
        SteamInstallScriptRegistry.runProcessSteps(gameDir, null).firstOrNull { step ->
            step.hasRunKey?.let { DOTNET_4_RUN_KEY.containsMatchIn(it) } == true &&
                step.file?.isFile == true &&
                step.requires64BitWindows != false &&
                step.requirementOs.none { (key, value) -> key.equals("OSType", ignoreCase = true) && value.contains("XP", ignoreCase = true) }
        }

    internal fun hasFreeSpace(dir: File): Boolean {
        val free = dir.usableSpace
        if (free >= REQUIRED_FREE_BYTES) return true
        Timber.tag(TAG).w(
            "skipped: %d MB free, the .NET Framework installers need about %d MB",
            free / (1024 * 1024),
            REQUIRED_FREE_BYTES / (1024 * 1024),
        )
        return false
    }

    /**
     * The state both installers start from: the rollback copy, no Wine Mono records, `fusion` builtin
     * (as winetricks runs them), `ngen.exe` builtin and [windowsVersion].
     *
     * Microsoft's `ngen.exe executeQueuedItems`, which the 4.0 installer runs, waits on its worker
     * process forever under Wine; Wine's own `ngen.exe` returns at once. Native images are only a
     * speed-up.
     */
    internal fun prepare(container: Container, windowsVersion: String) {
        val wine = wineDir(container)
        val rollback = File(wine, ROLLBACK_DIR)
        // An earlier run that never reached afterRun left its copy: that copy is the state to return to.
        if (!rollback.isDirectory) saveRollback(wine, rollback)
        removeInstallerFolders(wine)
        val monoRemoved = WineMono.unregister(container, wine)
        editRegistry(File(wine, "user.reg")) { editor ->
            editor.setStringValue(WINE_KEY, "Version", windowsVersion)
            INSTALL_OVERRIDES.forEach { editor.setStringValue(DLL_OVERRIDES_KEY, it, "builtin") }
        }
        InstallWatchdog.start(wine)
        Timber.tag(TAG).i("prepared %s: Wine Mono records removed %s, Windows version %s", container.id, monoRemoved, windowsVersion)
    }

    /**
     * Puts back the state before an install this container started and never finished (the player
     * quit during it, or it cannot go on), and marks both steps done so the next launch starts the
     * game as before. Verify Files clears the markers.
     */
    internal fun abandon(container: Container, why: String) {
        val wine = wineDir(container)
        val rollback = File(wine, ROLLBACK_DIR)
        DotNetFramework40Step.installer(container).delete()
        removeInstallerFolders(wine)
        if (!rollback.isDirectory) return
        restoreRollback(wine, rollback)
        rollback.deleteRecursively()
        PreInstallSteps.getGameDir(container)?.absolutePath?.let { gameDirPath ->
            MarkerUtils.addMarker(gameDirPath, DotNetFramework40Step.marker)
            MarkerUtils.addMarker(gameDirPath, marker)
        }
        Timber.tag(TAG).w("abandoned the unfinished install in %s (%s), back on Wine Mono", container.id, why)
    }

    /**
     * What the installers keep only for repair, uninstall or diagnosis: the MSI cache and the setup
     * logs. Removed after a verified install, and only where the install created them.
     */
    private fun removeSetupLeftovers(wine: File, rollback: File) {
        val created = File(rollback, ABSENT_LIST).readLines().toSet()
        SETUP_LEFTOVERS.filter { it in created }.forEach { File(wine, it).deleteRecursively() }
        File(wine, "drive_c/users/${ImageFs.USER}/AppData/Local/Temp").listFiles().orEmpty()
            .filter { file ->
                SETUP_LOGS.any { file.name.startsWith(it) } ||
                    (file.name.endsWith(".tmp", ignoreCase = true) && SETUP_TEMP_FILES.any { file.name.startsWith(it) }) ||
                    file.name.matches(SETUP_HTML)
            }
            .forEach { it.deleteRecursively() }
    }

    /**
     * Removes what the game's own .NET programs do not load: always the native image caches and the
     * installer copies kept for repair, and the
     * 64-bit runtime when every .NET program the game launches runs as 32-bit ([needs64BitRuntime]).
     * Runs only after a verified install; registry state, `mscoree.dll` and the 32-bit runtime stay.
     * A file that cannot be removed stays and the install still counts.
     */
    private fun trim(container: Container, wine: File) {
        runCatching {
            val executables = launchExecutables(container)
            val keep64 = needs64BitRuntime(executables.map { (_, info) -> info })
            val paths = trimPaths(wine, keep64)
            val failed = paths.filterNot { it.deleteRecursively() }
            Timber.tag(TAG).i(
                "trimmed %s: launch executables %s, 64-bit runtime %s, removed %s, could not remove %s",
                container.id,
                executables.map { (file, info) -> "${file.name} (machine ${info?.machine}, CLR flags ${info?.clrFlags})" },
                if (keep64) "kept" else "removed",
                (paths - failed.toSet()).map { it.relativeTo(wine).path },
                failed.map { it.relativeTo(wine).path },
            )
        }.onFailure { Timber.tag(TAG).w(it, "trim failed in %s, the framework stays as installed", container.id) }
    }

    /**
     * The paths [trim] removes: the native image caches and the runtimes' setup caches, plus the
     * 64-bit runtime unless [keep64BitRuntime] (its setup cache goes with it).
     */
    internal fun trimPaths(wine: File, keep64BitRuntime: Boolean): List<File> {
        val nativeImages = File(wine, ASSEMBLY_DIR).listFiles().orEmpty()
            .filter { it.isDirectory && it.name.startsWith(NATIVE_IMAGES_PREFIX, ignoreCase = true) }
        val runtime64 = if (keep64BitRuntime) emptyList() else RUNTIME_64_PATHS.map { File(wine, it) }.filter { it.exists() }
        val setupCaches = SETUP_CACHES.map { File(wine, it) }
            .filter { it.isDirectory && runtime64.none { runtime -> it.startsWith(runtime) } }
        return nativeImages + setupCaches + runtime64
    }

    /**
     * False only when every program read is a .NET program that runs as 32-bit: the CLR header asks
     * for 32-bit (`32BITREQUIRED`, also set for AnyCPU "prefer 32-bit"), or the image is x86 with
     * native code in it (no `ILONLY`). An AnyCPU or 64-bit .NET program, a program that cannot be
     * read (null), or no .NET program at all keeps the 64-bit runtime. Native programs are left out.
     */
    internal fun needs64BitRuntime(executables: List<PeVersionReader.Info?>): Boolean {
        if (executables.any { it == null }) return true
        val managed = executables.filterNotNull().filter { it.clrFlags != null }
        if (managed.isEmpty()) return true
        return managed.any { !runsAs32Bit(it) }
    }

    private fun runsAs32Bit(info: PeVersionReader.Info): Boolean {
        val flags = info.clrFlags ?: return false
        if (info.machine != PeVersionReader.MACHINE_I386) return false
        return (flags and CLR_32BIT_REQUIRED) != 0 || (flags and CLR_ILONLY) == 0
    }

    /**
     * The programs the game is launched through that are on disk: the container's executable and
     * every Windows launch entry of the game's Steam config, each read with [PeVersionReader] (null
     * when it cannot be read). A container executable outside the game folder counts as unreadable.
     */
    private fun launchExecutables(container: Container): List<Pair<File, PeVersionReader.Info?>> {
        val gameDir = PreInstallSteps.getGameDir(container) ?: return emptyList()
        val executable = container.executablePath
        val containerEntry = when {
            !ContainerUtils.isAbsoluteWindowsPath(executable) -> executable
            executable.startsWith("A:", ignoreCase = true) -> executable.substring(2)
            else -> return listOf(File(executable) to null)
        }
        val steamEntries = runCatching {
            SteamService.getWindowsLaunchInfos(ContainerUtils.extractGameIdFromContainerId(container.id)).map { it.executable }
        }.getOrDefault(emptyList())
        return (listOf(containerEntry) + steamEntries)
            .filter { it.isNotBlank() }
            .mapNotNull { FileUtils.findFileCaseInsensitive(gameDir, it.replace('\\', '/').trimStart('/')) }
            .filter { it.isFile }
            .distinctBy { it.absolutePath }
            .map { it to PeVersionReader.read(it) }
    }

    /** The folders the installers' self-extractors leave at the root of `C:` when they do not finish. */
    private fun removeInstallerFolders(wine: File) {
        File(wine, "drive_c").listFiles().orEmpty()
            .filter { it.isDirectory && EXTRACTION_FOLDER.matches(it.name) && File(it, "Setup.exe").isFile }
            .forEach { it.deleteRecursively() }
    }

    internal fun nativeMscoreeInPlace(container: Container): Boolean =
        MSCOREE.all { isNative(File(wineDir(container), it)) }

    internal fun setMscoreeNative(container: Container) =
        editRegistry(File(wineDir(container), "user.reg")) { it.setStringValue(DLL_OVERRIDES_KEY, "mscoree", "native") }

    internal fun wineDir(container: Container) = File(container.rootDir, ".wine")

    private fun WineRegistryEditor.restore(key: String, name: String, value: String?) {
        if (value == null) removeValue(key, name) else setStringValue(key, name, value)
    }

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

/**
 * Microsoft's .NET Framework 4.0 installer, run before [DotNetFrameworkStep] for the one file the
 * game's 4.5 or later installer leaves to Windows: `mscoree.dll`. Its MSI installs that file only on
 * Windows XP, so it runs under that version, as winetricks does. The installer is downloaded before
 * the launch by `DotNetFramework40Dependency` into the container's `C:\ProgramData` (the launch
 * empties `C:\windows\temp`) and deleted after the session.
 */
object DotNetFramework40Step : PreInstallStep {
    private const val TAG = "DotNetFramework40Step"

    const val FILE_NAME = "dotNetFx40_Full_x86_x64.exe"
    const val URL = "https://download.microsoft.com/download/9/5/A/95A9616B-7A37-4AF6-BC36-D6EA96C8DAAE/$FILE_NAME"
    const val SHA256 = "65e064258f2e418816b304f646ff9e87af101e4c9552ab064bb74d281c38659f"
    private const val INSTALLER_WINDOWS_VERSION = "winxp64"

    override val marker: Marker = Marker.DOTNET_FRAMEWORK_40_RUN

    override val viaShell: Boolean = false

    override val keepsBootSplash: Boolean = true

    fun installer(container: Container) = File(DotNetFrameworkStep.wineDir(container), "drive_c/ProgramData/$FILE_NAME")

    /** True while the game's own installer still has to run and this one has not. */
    fun isPending(container: Container, gameDirPath: String): Boolean =
        !MarkerUtils.hasMarker(gameDirPath, marker) &&
            DotNetFrameworkStep.isPending(container, gameDirPath) &&
            DotNetFrameworkStep.installerStep(File(gameDirPath)) != null

    override fun appliesTo(container: Container, gameSource: GameSource, gameDirPath: String): Boolean =
        gameSource == GameSource.STEAM && isPending(container, gameDirPath)

    override fun buildCommand(
        container: Container,
        appId: String,
        gameSource: GameSource,
        gameDir: File,
        gameDirPath: String,
    ): String? {
        if (!installer(container).isFile || !DotNetFrameworkStep.hasFreeSpace(gameDir)) return null
        return "C:\\ProgramData\\$FILE_NAME /q /norestart"
    }

    override fun beforeRun(container: Container) = DotNetFrameworkStep.prepare(container, INSTALLER_WINDOWS_VERSION)

    override fun afterRun(container: Container) {
        val stalled = InstallWatchdog.stop()
        installer(container).delete()
        if (!stalled && DotNetFrameworkStep.nativeMscoreeInPlace(container)) {
            DotNetFrameworkStep.setMscoreeNative(container)
            Timber.tag(TAG).i("Microsoft's mscoree.dll in place in %s, mscoree native", container.id)
        } else {
            DotNetFrameworkStep.abandon(container, if (stalled) "the 4.0 installer stalled" else "no Microsoft mscoree.dll after the 4.0 installer")
        }
    }
}

/**
 * Ends an install session that stops making progress: less than [MIN_CPU_TICKS] of CPU time used by
 * the session's own Wine processes (not Wine's system processes) and no change in the size of the
 * user's temp folder, where the installers write their logs, for [STALL_MS]. Ending the session's
 * Wine processes ends the step; its afterRun then rolls back.
 */
internal object InstallWatchdog {
    private const val TAG = "DotNetInstallWatchdog"
    private const val STALL_MS = 5 * 60_000L
    private const val POLL_MS = 30_000L
    private const val MIN_CPU_TICKS = 200L

    @Volatile private var thread: Thread? = null
    @Volatile private var stalled = false

    fun start(wine: File) {
        stop()
        val temp = File(wine, "drive_c/users/${ImageFs.USER}/AppData/Local/Temp")
        thread = Thread({ watch(temp) }, TAG).apply {
            isDaemon = true
            start()
        }
    }

    /** Stops watching; true when the watched session was ended for making no progress. */
    fun stop(): Boolean {
        thread?.interrupt()
        thread = null
        return stalled.also { stalled = false }
    }

    private fun watch(temp: File) {
        var baseCpu = -1L
        var baseLogs = -1L
        var since = System.currentTimeMillis()
        try {
            while (!Thread.currentThread().isInterrupted) {
                Thread.sleep(POLL_MS)
                val processes = WineProcessSnapshotHelper.readFromProc()
                if (processes.isEmpty()) return
                val cpu = processes.filter { isInstallProcess(it.name) }.sumOf { cpuTicks(it.pid) }
                val logs = temp.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                if (baseCpu < 0 || cpu - baseCpu >= MIN_CPU_TICKS || logs != baseLogs) {
                    baseCpu = cpu
                    baseLogs = logs
                    since = System.currentTimeMillis()
                } else if (System.currentTimeMillis() - since >= STALL_MS) {
                    Timber.tag(TAG).w("no progress for %d s, ending the install session", STALL_MS / 1000)
                    stalled = true
                    processes.forEach { android.os.Process.killProcess(it.pid) }
                    return
                }
            }
        } catch (_: InterruptedException) {
        }
    }

    private fun isInstallProcess(name: String): Boolean =
        name.startsWith("msiexec", ignoreCase = true) || !WineProcessSnapshotHelper.isSystemProcessName(name)

    private fun cpuTicks(pid: Int): Long {
        val stat = runCatching { File("/proc/$pid/stat").readText() }.getOrNull() ?: return 0
        val fields = stat.substringAfterLast(')').trim().split(' ')
        return (fields.getOrNull(11)?.toLongOrNull() ?: 0) + (fields.getOrNull(12)?.toLongOrNull() ?: 0)
    }
}
