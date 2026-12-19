package app.gamenative.utils

import android.annotation.SuppressLint
import android.content.Context
import android.provider.Settings
import app.gamenative.PluviaApp
import app.gamenative.PrefManager
import app.gamenative.data.DepotInfo
import app.gamenative.data.LaunchInfo
import app.gamenative.data.ManifestInfo
import app.gamenative.data.SteamApp
import app.gamenative.enums.LoginResult
import `in`.dragonbra.javasteam.enums.EDepotFileFlag
import `in`.dragonbra.javasteam.types.DepotManifest
import app.gamenative.enums.Marker
import app.gamenative.enums.SpecialGameSaveMapping
import app.gamenative.enums.SteamRealm
import app.gamenative.events.SteamEvent
import app.gamenative.launch.BaseAppResolver
import app.gamenative.service.SteamService
import app.gamenative.service.SteamService.Companion.getAppDirName
import app.gamenative.service.SteamService.Companion.getAppInfoOf
import app.gamenative.ui.STEAM_EMULATOR_ARCHIVE
import app.gamenative.ui.component.TIMEOUT_SHOW_OFFLINE_OPTION_SECONDS
import app.gamenative.workshop.compatibility.SlayTheSpireModTheSpireCompatibility
import com.winlator.container.Container
import com.winlator.core.TarCompressorUtils
import com.winlator.core.WineRegistryEditor
import com.winlator.xenvironment.ImageFs
import `in`.dragonbra.javasteam.types.KeyValue
import `in`.dragonbra.javasteam.util.HardwareUtils
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.io.path.absolutePathString
import kotlin.io.path.name
import timber.log.Timber
import okhttp3.*
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.file.attribute.FileTime
import java.util.concurrent.TimeUnit
import kotlin.io.path.setLastModifiedTime

object SteamUtils {
    internal data class ColdClientLaunchConfig(
        val executablePath: String,
        val exeCommandLine: String,
        val exeRunDirOverride: String? = null,
    )

    /**
     * True when a stored Steam session exists (offline-launch gate).
     * Matches GOG/Epic/Amazon AuthManager.hasStoredCredentials convention.
     */
    fun hasStoredCredentials(): Boolean =
        PrefManager.username.isNotEmpty() && PrefManager.hasRefreshToken

    // fall back at the same moment the banner would offer "Continue Offline".
    const val STEAM_LOGIN_AWAIT_MS: Long = TIMEOUT_SHOW_OFFLINE_OPTION_SECONDS * 1000L

    // disconnect listener ignores non-terminal events on purpose: SteamService.reconnect()
    // emits Disconnected(isTerminal=false) before each retry, and a wifi blip mid-login should
    // resolve via the eventual LogonEnded(Success), not bail the wait.
    suspend fun awaitSteamLogin(timeoutMs: Long = STEAM_LOGIN_AWAIT_MS): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        val onLogon: (SteamEvent.LogonEnded) -> Unit = { e ->
            when (e.loginResult) {
                LoginResult.Success -> deferred.complete(true)
                LoginResult.Failed -> deferred.complete(false)
                else -> Unit
            }
        }
        val onDisconnect: (SteamEvent.Disconnected) -> Unit = { e ->
            if (e.isTerminal) deferred.complete(false)
        }
        PluviaApp.events.on<SteamEvent.LogonEnded, Unit>(onLogon)
        PluviaApp.events.on<SteamEvent.Disconnected, Unit>(onDisconnect)
        try {
            // register-then-check: a flag check before registration would race events
            // fired in the gap.
            if (SteamService.isLoggedIn) return true
            return withTimeoutOrNull(timeoutMs) { deferred.await() } ?: false
        } finally {
            PluviaApp.events.off<SteamEvent.LogonEnded, Unit>(onLogon)
            PluviaApp.events.off<SteamEvent.Disconnected, Unit>(onDisconnect)
        }
    }

    fun getDownloadBytes(manifest: ManifestInfo?): Long {
        if (manifest == null) return 0L
        // Cap DownloadSize to installSize due to incorrectly gigantic sizes
        // DL size should always be smaller than installSize.
        val hasSaneDownload = manifest.download > 0L && manifest.download <= manifest.size
        return if (hasSaneDownload) manifest.download else manifest.size
    }

    /**
     * The language [depots] should be filtered by: the requested one when the app ships an
     * installable depot in it, otherwise English, otherwise any language it ships. Used for both the
     * base game and its DLC so a title that omits the container's language still resolves instead of
     * yielding zero depots. Untagged (neutral) depots pass the language filter regardless.
     */
    fun effectiveDepotLanguage(
        depots: Map<Int, DepotInfo>,
        preferredLanguage: String,
        ownedDlc: Map<Int, DepotInfo>?,
        licensedDepotIds: Set<Int>?,
        hasSteamUnlockedBranch: Boolean = false,
    ): String {
        // A depot installs once its language is chosen if it passes every check except language
        // and arch. Arch is left out because it is a per-language preference, not a gate.
        fun DepotInfo.installableInItsLanguage(): Boolean {
            val isDlc = dlcAppId != SteamService.INVALID_APP_ID
            val hasContent = manifests.isNotEmpty() || sharedInstall ||
                (hasSteamUnlockedBranch && encryptedManifests.isNotEmpty())
            val ownedIfDlc = !isDlc || ownedDlc == null || ownedDlc.containsKey(depotId)
            val licensedIfBaseGame = isDlc || systemDefined ||
                licensedDepotIds == null || depotId in licensedDepotIds
            // Mirror the SteamChina realm gate in filterForDownloadableDepots, or we could pick a
            // language only the final pass drops and lose the real fallback.
            return isWindowsCompatible && realm != SteamRealm.SteamChina &&
                hasContent && ownedIfDlc && licensedIfBaseGame
        }

        // Base-game depots only, so an owned in-app DLC's language can't steer the base game.
        val installableBaseGameDepots = depots.values
            .filter { it.dlcAppId == SteamService.INVALID_APP_ID && it.installableInItsLanguage() }
        val availableLanguages = installableBaseGameDepots
            .filter { it.language.isNotEmpty() }
            .mapTo(mutableSetOf()) { it.language }
        val hasNeutralDepot = installableBaseGameDepots.any { it.language.isEmpty() }
        return when {
            preferredLanguage in availableLanguages -> preferredLanguage
            hasNeutralDepot -> preferredLanguage
            "english" in availableLanguages -> "english"
            else -> availableLanguages.firstOrNull() ?: preferredLanguage
        }
    }

    fun getBaseAchievementIconUrl(appId: Int): String = "https://steamcdn-a.akamaihd.net/steamcommunity/public/images/apps/$appId/"

    /**
     * Steam achievement-schema language name for the app's current UI locale. Steam's names are the
     * lowercase English name of the language (german, french, ukrainian, romanian, …) apart from a
     * few proprietary ones, so we special-case those and derive the rest. A name the schema doesn't
     * carry falls back to English per-achievement when it is read.
     */
    fun steamLanguageForAppLocale(locale: Locale = Locale.getDefault()): String {
        return when (locale.language) {
            "ko" -> "koreana"
            // Steam splits Spanish into Castilian ("spanish") and Latin American ("latam").
            "es" -> if (locale.country.isNotEmpty() && !locale.country.equals("ES", true)) "latam" else "spanish"
            "pt" -> if (locale.country.equals("BR", true)) "brazilian" else "portuguese"
            "zh" -> if (locale.country.equals("TW", true) || locale.country.equals("HK", true) ||
                locale.country.equals("MO", true) || locale.script.equals("Hant", true)
            ) {
                "tchinese"
            } else {
                "schinese"
            }
            // substringBefore drops variant suffixes like "Norwegian Bokmål" -> "norwegian".
            else -> locale.getDisplayLanguage(Locale.ENGLISH).lowercase(Locale.ENGLISH).substringBefore(' ')
        }
    }

    internal val http = Net.http.newBuilder()
        .readTimeout(5, TimeUnit.MINUTES)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .protocols(listOf(Protocol.HTTP_1_1))
        .build()

    private val sfd by lazy {
        SimpleDateFormat("MMM d - h:mm a", Locale.getDefault()).apply {
            timeZone = TimeZone.getDefault()
        }
    }

    /**
     * Converts steam time to actual time
     * @return a string in the 'MMM d - h:mm a' format.
     */
    // Note: Mostly correct, has a slight skew when near another minute
    fun fromSteamTime(rtime: Int): String = sfd.format(rtime * 1000L)

    /**
     * Converts steam time from the playtime of a friend into an approximate double representing hours.
     * @return A string representing how many hours were played, ie: 1.5 hrs
     */
    fun formatPlayTime(time: Int): String {
        val hours = time / 60.0
        return if (hours % 1 == 0.0) {
            hours.toInt().toString()
        } else {
            String.format(Locale.getDefault(), "%.1f", time / 60.0)
        }
    }

    // Steam strips all non-ASCII characters from usernames and passwords
    // source: https://github.com/steevp/UpdogFarmer/blob/8f2d185c7260bc2d2c92d66b81f565188f2c1a0e/app/src/main/java/com/steevsapps/idledaddy/LoginActivity.java#L166C9-L168C104
    // more: https://github.com/winauth/winauth/issues/368#issuecomment-224631002
    /**
     * Strips non-ASCII characters from String
     */
    fun removeSpecialChars(s: String): String = s.replace(Regex("[^\\u0000-\\u007F]"), "")

    private fun generateInterfacesFile(dllPath: Path) {
        val outFile = dllPath.parent.resolve("steam_interfaces.txt")
        if (Files.exists(outFile)) return          // already generated on a previous boot

        // -------- read DLL into memory ----------------------------------------
        val bytes = Files.readAllBytes(dllPath)
        val strings = mutableSetOf<String>()

        val sb = StringBuilder()
        fun flush() {
            if (sb.length >= 10) {                 // only consider reasonably long strings
                val candidate = sb.toString()
                if (candidate.matches(Regex("^Steam[A-Za-z]+[0-9]{3}\$", RegexOption.IGNORE_CASE)))
                    strings += candidate
            }
            sb.setLength(0)
        }

        for (b in bytes) {
            val ch = b.toInt() and 0xFF
            if (ch in 0x20..0x7E) {                // printable ASCII
                sb.append(ch.toChar())
            } else {
                flush()
            }
        }
        flush()                                    // catch trailing string

        if (strings.isEmpty()) {
            Timber.w("No Steam interface strings found in ${dllPath.fileName}")
            return
        }

        val sorted = strings.sorted()
        Files.write(outFile, sorted)
        Timber.i("Generated steam_interfaces.txt (${sorted.size} interfaces)")
    }

    private fun copyOriginalSteamDll(dllPath: Path, appDirPath: String): String? {
        // 1️⃣  back-up next to the original DLL
        val backup = dllPath.parent.resolve("${dllPath.fileName}.orig")
        if (Files.notExists(backup)) {
            try {
                Files.copy(dllPath, backup)
                Timber.i("Copied original ${dllPath.fileName} to $backup")
            } catch (e: IOException) {
                Timber.w(e, "Failed to back up ${dllPath.fileName}")
                return null
            }
        }
        // 2️⃣  return the relative path inside the app directory (even if backup already existed)
        return try {
            val relPath = Paths.get(appDirPath).relativize(backup)
            relPath.toString()
        } catch (e: Exception) {
            Timber.w(e, "Failed to compute relative path for ${dllPath.fileName}")
            null
        }
    }

    /**
     * Replaces any existing `steam_api.dll` or `steam_api64.dll` in the app directory
     * with our pipe dll stored in assets
     */
    suspend fun replaceSteamApi(context: Context, appId: String, isOffline: Boolean = false) {
        val steamAppId = ContainerUtils.extractGameIdFromContainerId(appId)
        val appDirPath = SteamService.getAppDirPath(steamAppId)
        if (MarkerUtils.hasMarker(appDirPath, Marker.STEAM_DLL_REPLACED)) {
            val container = ContainerUtils.getContainer(context, appId)
            replacedSteamApiSettingsDirs(appDirPath).forEach {
                syncSteamInputActionSets(container, steamAppId, it)
                updateBaseAppPaths(it, container)
            }
            return
        }
        MarkerUtils.removeMarker(appDirPath, Marker.STEAM_DLL_RESTORED)
        MarkerUtils.removeMarker(appDirPath, Marker.STEAM_COLDCLIENT_USED)
        Timber.i("Starting replaceSteamApi for appId: $appId")
        Timber.i("Checking directory: $appDirPath")
        var replaced32Count = 0
        var replaced64Count = 0
        val backupPaths = mutableSetOf<String>()
        val imageFs = ImageFs.find(context)
        autoLoginUserChanges(imageFs)
        // userdata is keyed by Steam3 accountID (matches restoreSteamApi). userSteamId is null on offline.
        setupLightweightSteamConfig(imageFs, getSteam3AccountId()?.toString())

        val rootPath = Paths.get(appDirPath)
        // Get ticket once for all DLLs
        val ticketBase64 = SteamService.instance?.getEncryptedAppTicketBase64(steamAppId)

        rootPath.toFile().walkTopDown().maxDepth(10).forEach { file ->
            val path = file.toPath()
            if (!file.isFile || !path.name.startsWith("steam_api", ignoreCase = true)) return@forEach

            val is64Bit = path.name.equals("steam_api64.dll", ignoreCase = true)
            val is32Bit = path.name.equals("steam_api.dll", ignoreCase = true)

            if (is64Bit || is32Bit) {
                val dllName = if (is64Bit) "steam_api64.dll" else "steam_api.dll"
                Timber.i("Found $dllName at ${path.absolutePathString()}, replacing...")
                generateInterfacesFile(path)
                val relPath = copyOriginalSteamDll(path, appDirPath)
                if (relPath != null) {
                    backupPaths.add(relPath)
                }
                Files.delete(path)
                Files.createFile(path)
                FileOutputStream(path.absolutePathString()).use { fos ->
                    context.assets.open("steampipe/$dllName").use { fs ->
                        fs.copyTo(fos)
                    }
                }
                Timber.i("Replaced $dllName")
                if (is64Bit) replaced64Count++ else replaced32Count++
                ensureSteamSettings(context, path, appId, ticketBase64, isOffline)
            }
        }

        // Write all collected backup paths to orig_dll_path.txt
        if (backupPaths.isNotEmpty()) {
            try {
                Files.write(
                    Paths.get(appDirPath).resolve("orig_dll_path.txt"),
                    backupPaths.sorted(),
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING
                )
                Timber.i("Wrote ${backupPaths.size} DLL backup paths to orig_dll_path.txt")
            } catch (e: IOException) {
                Timber.w(e, "Failed to write orig_dll_path.txt")
            }
        }

        Timber.i("Finished replaceSteamApi for appId: $appId. Replaced 32bit: $replaced32Count, Replaced 64bit: $replaced64Count")

        // Restore unpacked executable if it exists (for DRM-free mode)
        restoreUnpackedExecutable(context, steamAppId)

        // Restore original steamclient.dll files if they exist
        restoreSteamclientFiles(context, steamAppId)

        val container = ContainerUtils.getOrCreateContainer(context, appId)

        // Create Steam ACF manifest for real Steam compatibility
        createAppManifest(context, steamAppId, container.language)

        // Game-specific Handling
        ensureSaveLocationsForGames(context, steamAppId, container)

        // Generate achievements.json
        generateAchievementsFile(rootPath.resolve("steam_settings"), appId)

        MarkerUtils.addMarker(appDirPath, Marker.STEAM_DLL_REPLACED)
    }

    /**
     * Replaces any existing `steamclient.dll` or `steamclient64.dll` in the Steam directory
     */
    suspend fun replaceSteamclientDll(context: Context, appId: String, isOffline: Boolean = false) {
        val steamAppId = ContainerUtils.extractGameIdFromContainerId(appId)
        val appDirPath = SteamService.getAppDirPath(steamAppId)
        val container = ContainerUtils.getContainer(context, appId)
        val steamRootDir = File(container.getRootDir(), ".wine/drive_c/Program Files (x86)/Steam")

        val archiveMarker = File(steamRootDir, ".gamenative_coldclient")
        // The emulator's steamclient DLLs replace the real client's in this directory. A headless marker that still
        // names the client archive would make the next headless boot skip its reinstall, so make it name none; the
        // marker stays, so the GUI-Steam path still sees a client tree to replace.
        File(steamRootDir, ".gamenative_headless").takeIf { it.isFile }?.writeText("emulator")
        if (MarkerUtils.hasMarker(appDirPath, Marker.STEAM_COLDCLIENT_USED) && File(steamRootDir, "steamclient_loader_x64.exe").exists() &&
            archiveMarker.exists() && archiveMarker.readText().trim() == STEAM_EMULATOR_ARCHIVE
        ) {
            val settingsDir = File(steamRootDir, "steam_settings").toPath()
            syncSteamInputActionSets(container, steamAppId, settingsDir)
            updateBaseAppPaths(settingsDir, container)
            return
        }
        MarkerUtils.removeMarker(appDirPath, Marker.STEAM_DLL_REPLACED)
        MarkerUtils.removeMarker(appDirPath, Marker.STEAM_DLL_RESTORED)

        // Make a backup before extracting
        backupSteamclientFiles(context, steamAppId)

        // Delete extra_dlls folder before extraction to prevent conflicts
        val extraDllDir = File(container.getRootDir(), ".wine/drive_c/Program Files (x86)/Steam/extra_dlls")
        if (extraDllDir.exists()) {
            extraDllDir.deleteRecursively()
            Timber.i("Deleted extra_dlls directory before extraction for appId: $steamAppId")
        }

        val imageFs = ImageFs.find(context)
        val downloaded = File(imageFs.getFilesDir(), STEAM_EMULATOR_ARCHIVE)
        TarCompressorUtils.extract(
            TarCompressorUtils.Type.ZSTD,
            downloaded,
            imageFs.getRootDir(),
        )
        archiveMarker.writeText(STEAM_EMULATOR_ARCHIVE)
        putBackSteamDlls(appDirPath)
        restoreUnpackedExecutable(context, steamAppId)

        // Get ticket and pass to ensureSteamSettings
        val ticketBase64 = SteamService.instance?.getEncryptedAppTicketBase64(steamAppId)
        val path = File(steamRootDir, "steamclient.dll").toPath()
        ensureSteamSettings(context, path, appId, ticketBase64, isOffline)
        generateAchievementsFile(path, appId)

        // Game-specific Handling
        ensureSaveLocationsForGames(context, steamAppId, container)

        MarkerUtils.addMarker(appDirPath, Marker.STEAM_COLDCLIENT_USED)
    }

    fun steamClientFiles() : Array<String> {
        return arrayOf(
            "GameOverlayRenderer.dll",
            "GameOverlayRenderer64.dll",
            "steamclient.dll",
            "steamclient64.dll",
            "steamclient_loader_x32.exe",
            "steamclient_loader_x64.exe",
        )
    }

    fun backupSteamclientFiles(context: Context, steamAppId: Int) {
        val imageFs = ImageFs.find(context)

        var backupCount = 0

        val backupDir = File(imageFs.wineprefix, "drive_c/Program Files (x86)/Steam/steamclient_backup")
        backupDir.mkdirs()

        steamClientFiles().forEach { file ->
            val dll = File(imageFs.wineprefix, "drive_c/Program Files (x86)/Steam/$file")
            if (dll.exists()) {
                Files.copy(dll.toPath(), File(backupDir, "$file.orig").toPath(), StandardCopyOption.REPLACE_EXISTING)
                backupCount++
            }
        }

        Timber.i("Finished backupSteamclientFiles for appId: $steamAppId. Backed up $backupCount file(s)")
    }

    fun restoreSteamclientFiles(context: Context, steamAppId: Int) {
        val imageFs = ImageFs.find(context)

        var restoredCount = 0

        val origDir = File(imageFs.wineprefix, "drive_c/Program Files (x86)/Steam")

        val backupDir = File(imageFs.wineprefix, "drive_c/Program Files (x86)/Steam/steamclient_backup")
        if (backupDir.exists()) {
            steamClientFiles().forEach { file ->
                val dll = File(backupDir, "$file.orig")
                if (dll.exists()) {
                    Files.copy(dll.toPath(), File(origDir, file).toPath(), StandardCopyOption.REPLACE_EXISTING)
                    restoredCount++
                }
            }
        }

        val extraDllDir = File(imageFs.wineprefix, "drive_c/Program Files (x86)/Steam/extra_dlls")
        if (extraDllDir.exists()) {
            extraDllDir.deleteRecursively()
        }

        Timber.i("Finished restoreSteamclientFiles for appId: $steamAppId. Restored $restoredCount file(s)")
    }

    internal fun generateColdClientIni(
        gameName: String,
        executablePath: String,
        exeCommandLine: String,
        steamAppId: Int,
        workingDir: String?,
        isUnpackFiles: Boolean,
        exeRunDirOverride: String? = null,
    ): String {
        val sanitizedExecutablePath = sanitizeColdClientArgumentText(executablePath)
        val sanitizedExeCommandLine = sanitizeColdClientArgumentText(exeCommandLine)
        val sanitizedExeRunDirOverride = exeRunDirOverride?.let(::sanitizeColdClientArgumentText)
        val exeBaseDir = sanitizedExeRunDirOverride ?: "steamapps\\common\\$gameName"
        val exePath = "$exeBaseDir\\${sanitizedExecutablePath.replace("/", "\\")}"
        val exeRunDir = sanitizedExeRunDirOverride
            ?: if (workingDir.isNullOrEmpty()) exePath.substringBeforeLast("\\") else ""

        // Only include DllsToInjectFolder if unpackFiles is enabled
        val injectionSection = if (isUnpackFiles) {
            """
                [Injection]
                IgnoreLoaderArchDifference=1
                DllsToInjectFolder=extra_dlls
            """
        } else {
            """
                [Injection]
                IgnoreLoaderArchDifference=1
            """
        }

        return """
                [SteamClient]

                Exe=$exePath
                ExeRunDir=$exeRunDir
                ExeCommandLine=$sanitizedExeCommandLine
                AppId=$steamAppId

                # path to the steamclient dlls, both must be set, absolute paths or relative to the loader directory
                SteamClientDll=steamclient.dll
                SteamClient64Dll=steamclient64.dll

                $injectionSection
            """.trimIndent()
    }

    internal fun resolveColdClientLaunchConfig(
        steamAppId: Int,
        executablePath: String,
        exeCommandLine: String,
        gameRootDir: File,
    ): ColdClientLaunchConfig {
        val sanitizedExecutablePath = sanitizeColdClientArgumentText(executablePath)
        val sanitizedExeCommandLine = sanitizeColdClientArgumentText(exeCommandLine)
        if (steamAppId == SlayTheSpireModTheSpireCompatibility.APP_ID) {
            SlayTheSpireModTheSpireCompatibility.resolveLaunchConfig(
                gameRootDir = gameRootDir,
                fallbackCommandLine = sanitizedExeCommandLine,
            )?.let { slayLaunchConfig ->
                Timber.i("Using Slay the Spire ModTheSpire Workshop launch")
                return ColdClientLaunchConfig(
                    executablePath = sanitizeColdClientArgumentText(slayLaunchConfig.executablePath),
                    exeCommandLine = sanitizeColdClientArgumentText(slayLaunchConfig.exeCommandLine),
                    exeRunDirOverride = sanitizeColdClientArgumentText(
                        slayLaunchConfig.exeRunDirOverride
                    ),
                )
            }
        }

        return ColdClientLaunchConfig(
            executablePath = sanitizedExecutablePath,
            exeCommandLine = sanitizedExeCommandLine,
        )
    }

    /** Like Steam: a launch config's arguments only go to that config's own executable. */
    internal fun launchConfigArguments(launchInfo: LaunchInfo?, exePath: String): String {
        val info = launchInfo ?: return ""
        val launchExe = normalizeLaunchExe(info.executable)
        if (launchExe.isEmpty() || !normalizeLaunchExe(exePath).equals(launchExe, ignoreCase = true)) return ""
        return info.arguments.trim()
    }


    private fun normalizeLaunchExe(path: String): String = path.replace('\\', '/').trim().trim('/')

    private fun sanitizeColdClientArgumentText(value: String): String =
        value.filter { char ->
            !Character.isISOControl(char) &&
                Character.getType(char) != Character.FORMAT.toInt()
        }.trim()

    internal fun writeColdClientIni(steamAppId: Int, container: Container, launchInfo: LaunchInfo? = null) {
        val gameName = getAppDirName(getAppInfoOf(steamAppId))
        val workingDir = launchInfo?.workingDir
        val iniFile = File(container.getRootDir(), ".wine/drive_c/Program Files (x86)/Steam/ColdClientLoader.ini")
        val steamRootDir = iniFile.parentFile
            ?: File(container.getRootDir(), ".wine/drive_c/Program Files (x86)/Steam")
        val launchConfig = resolveColdClientLaunchConfig(
            steamAppId = steamAppId,
            executablePath = container.executablePath,
            exeCommandLine = container.execArgs,
            gameRootDir = File(SteamService.getAppDirPath(steamAppId)),
        )
        iniFile.parentFile?.mkdirs()
        iniFile.writeText(
            generateColdClientIni(
                gameName = gameName,
                executablePath = launchConfig.executablePath,
                exeCommandLine = launchConfig.exeCommandLine,
                steamAppId = steamAppId,
                workingDir = workingDir,
                isUnpackFiles = container.isUnpackFiles,
                exeRunDirOverride = launchConfig.exeRunDirOverride,
            )
        )
    }

    fun autoLoginUserChanges(imageFs: ImageFs) {
        // userSteamId is null on offline launch — fall back to persisted ID, else writer puts "null" in vdf
        val steamId64 = SteamService.userSteamId?.convertToUInt64()?.toString()
            ?: PrefManager.steamUserSteamId64.takeIf { it != 0L }?.toString()
            ?: "0"
        val vdfFileText = SteamService.getLoginUsersVdfOauth(
            steamId64 = steamId64,
            account = PrefManager.username,
            refreshToken = PrefManager.refreshToken,
            accessToken = PrefManager.accessToken,      // may be blank
            personaName = SteamService.instance?.localPersona?.value?.name ?: PrefManager.username
        )
        val steamConfigDir = File(imageFs.wineprefix, "drive_c/Program Files (x86)/Steam/config")
        try {
            File(steamConfigDir, "loginusers.vdf").writeText(vdfFileText)
            val rootDir = imageFs.rootDir
            val userRegFile = File(rootDir, ImageFs.WINEPREFIX + "/user.reg")
            val steamRoot = "C:\\Program Files (x86)\\Steam"
            val steamExe = "$steamRoot\\steam.exe"
            val hkcu = "Software\\Valve\\Steam"
            WineRegistryEditor(userRegFile).use { reg ->
                reg.setStringValue("Software\\Valve\\Steam", "AutoLoginUser", PrefManager.username)
                reg.setStringValue(hkcu, "SteamExe", steamExe)
                reg.setStringValue(hkcu, "SteamPath", steamRoot)
                reg.setStringValue(hkcu, "InstallPath", steamRoot)
            }
        } catch (e: Exception) {
            Timber.w("Could not add steam config options: $e")
        }
    }

    /**
     * Creates configuration files that make Steam run in lightweight mode
     * with reduced resource usage and disabled community features
     */
    private fun setupLightweightSteamConfig(imageFs: ImageFs, steamId64: String?) {
        Timber.i("Setting up lightweight steam configs")
        try {
            val steamPath = File(imageFs.wineprefix, "drive_c/Program Files (x86)/Steam")

            // Create necessary directories
            val userDataPath = File(steamPath, "userdata/$steamId64")
            val configPath = File(userDataPath, "config")
            val remotePath = File(userDataPath, "7/remote")

            configPath.mkdirs()
            remotePath.mkdirs()

            // Create localconfig.vdf for small mode and low resource usage
            val localConfigContent = """
                "UserLocalConfigStore"
                {
                  "Software"
                  {
                    "Valve"
                    {
                      "Steam"
                      {
                        "SmallMode"                      "1"
                        "LibraryDisableCommunityContent" "1"
                        "LibraryLowBandwidthMode"        "1"
                        "LibraryLowPerfMode"             "1"
                      }
                    }
                  }
                  "friends"
                  {
                    "SignIntoFriends" "0"
                  }
                }
            """.trimIndent()

            // Create sharedconfig.vdf for additional optimizations
            val sharedConfigContent = """
                "UserRoamingConfigStore"
                {
                  "Software"
                  {
                    "Valve"
                    {
                      "Steam"
                      {
                        "SteamDefaultDialog" "#app_games"
                        "FriendsUI"
                        {
                          "FriendsUIJSON" "{\"bSignIntoFriends\":false,\"bAnimatedAvatars\":false,\"PersonaNotifications\":0,\"bDisableRoomEffects\":true}"
                        }
                      }
                    }
                  }
                }
            """.trimIndent()

            // Write the configuration files if they don't exist
            val localConfigFile = File(configPath, "localconfig.vdf")
            val sharedConfigFile = File(remotePath, "sharedconfig.vdf")

            if (!localConfigFile.exists()) {
                localConfigFile.writeText(localConfigContent)
                Timber.i("Created lightweight Steam localconfig.vdf")
            }

            if (!sharedConfigFile.exists()) {
                sharedConfigFile.writeText(sharedConfigContent)
                Timber.i("Created lightweight Steam sharedconfig.vdf")
            }
        } catch (e: Exception) {
            Timber.w(e, "Failed to setup lightweight Steam configuration")
        }
    }

    /**
     * Restores the unpacked executable (.unpacked.exe) if it exists and is different from current .exe
     * This ensures we use the DRM-free version when not using real Steam
     */
    private fun restoreUnpackedExecutable(context: Context, steamAppId: Int) {
        try {
            val imageFs = ImageFs.find(context)
            val appDirPath = SteamService.getAppDirPath(steamAppId)

            // Convert to Wine path format
            val container = ContainerUtils.getContainer(context, "STEAM_$steamAppId")
            val executablePath = container.executablePath
            val drives = container.drives
            val driveIndex = drives.indexOf(appDirPath)
            val drive = if (driveIndex > 1) {
                drives[driveIndex - 2]
            } else {
                Timber.e("Could not locate game drive")
                'D'
            }
            val executableFile = "$drive:\\${executablePath}"

            val exe = File(imageFs.wineprefix + "/dosdevices/" + executableFile.replace("A:", "a:").replace('\\', '/'))
            val unpackedExe = File(imageFs.wineprefix + "/dosdevices/" + executableFile.replace("A:", "a:").replace('\\', '/') + ".unpacked.exe")

            if (unpackedExe.exists()) {
                // Check if files are different (compare size and last modified time for efficiency)
                val areFilesDifferent = !exe.exists() ||
                    exe.length() != unpackedExe.length() ||
                    exe.lastModified() != unpackedExe.lastModified()

                if (areFilesDifferent) {
                    Files.copy(unpackedExe.toPath(), exe.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    Timber.i("Restored unpacked executable from ${unpackedExe.name} to ${exe.name}")
                } else {
                    Timber.i("Unpacked executable is already current, no restore needed")
                }
            } else {
                Timber.i("No unpacked executable found, using current executable")
            }
        } catch (e: Exception) {
            Timber.e(e, "Failed to restore unpacked executable for appId $steamAppId")
        }
    }

    /**
     * Creates a Steam ACF (Application Cache File) manifest for the given app
     * This allows real Steam to detect the game as installed
     */
    private fun customExecutables(depots: Map<Int, DepotInfo>, installedBranch: String, appDirPath: String): List<String> =
        depots.flatMap { (depotId, depotInfo) ->
            val gid = (depotInfo.manifests[installedBranch]
                ?: depotInfo.manifests["public"]
                ?: depotInfo.manifests.values.firstOrNull())?.gid ?: return@flatMap emptyList()
            val manifest = runCatching {
                DepotManifest.loadFromFile(DepotManifestFiles.manifestFile(appDirPath, depotId, gid).absolutePath)
            }.getOrNull()
            manifest?.files.orEmpty()
                .filter { it.flags.contains(EDepotFileFlag.CustomExecutable) }
                .map { it.fileName.replace('/', '\\') }
        }

    fun hasCustomExecutables(steamAppId: Int): Boolean {
        val installedBranch = SteamService.getInstalledApp(steamAppId)?.branch ?: "public"
        return customExecutables(
            SteamService.getDownloadableDepots(steamAppId),
            installedBranch,
            SteamService.getAppDirPath(steamAppId),
        ).isNotEmpty()
    }

    private fun createAppManifest(context: Context, steamAppId: Int, language: String) {
        val steamappsDir = File(ImageFs.find(context).wineprefix, "drive_c/Program Files (x86)/Steam/steamapps")
        writeAppLibraryEntry(steamappsDir, steamAppId, language, isBaseApp = false)
    }

    /**
     * Links the app's install dir under steamapps/common and writes its appmanifest and depotcache.
     * A base app gets no Steamworks redistributables manifest, only updates when launched, and is
     * skipped when its link name is [reservedLinkName] or a real folder. Returns the link name, or
     * null when nothing was written.
     */
    private fun writeAppLibraryEntry(
        steamappsDir: File,
        steamAppId: Int,
        language: String,
        isBaseApp: Boolean,
        reservedLinkName: String? = null,
    ): String? {
        try {
            Timber.i("Attempting to createAppManifest for appId: $steamAppId")
            val appInfo = SteamService.getAppInfoOf(steamAppId)
            if (appInfo == null) {
                Timber.w("No app info found for appId: $steamAppId")
                return null
            }

            // Create the steamapps folder structure
            if (!steamappsDir.exists()) {
                steamappsDir.mkdirs()
            }

            // Create the common folder
            val commonDir = File(steamappsDir, "common")
            if (!commonDir.exists()) {
                commonDir.mkdirs()
            }

            // Get game directory info
            val gameDir = File(SteamService.getAppDirPath(steamAppId))
            val gameName = gameDir.name
            // Use the actual install directory name
            val actualInstallDir = appInfo.config.installDir.takeIf { SteamService.isSafeAppDirName(it) } ?: gameName
            // Steam finds a base app it never launches by its installdir, so link it under that name
            val linkName = if (isBaseApp && actualInstallDir.none { it == '/' || it == '\\' }) actualInstallDir else gameName
            if (isBaseApp && linkName == reservedLinkName) {
                Timber.w("Base app $steamAppId would take the launched app's folder name $linkName; not linking it")
                return null
            }

            // Create symlink from Steam common directory to actual game directory
            val steamGameLink = File(commonDir, linkName)
            if (!linkAppDir(steamGameLink.toPath(), gameDir.toPath()) && isBaseApp) return null
            val sizeOnDisk = calculateDirectorySize(gameDir)

            val installedBranch = SteamService.getInstalledApp(steamAppId)?.branch ?: "public"
            val buildId = (appInfo.branches[installedBranch] ?: appInfo.branches["public"])?.buildId ?: 0L
            val downloadableDepots = SteamService.getDownloadableDepots(steamAppId)

            val regularDepots = mutableMapOf<Int, DepotInfo>()
            val sharedDepots = mutableMapOf<Int, DepotInfo>()

            downloadableDepots.forEach { (depotId, depotInfo) ->
                val manifest = depotInfo.manifests[installedBranch]
                    ?: depotInfo.manifests["public"]
                    ?: depotInfo.manifests.values.firstOrNull()
                if (manifest != null && manifest.gid != 0L) {
                    if (DepotManifestFiles.manifestFile(gameDir.absolutePath, depotId, manifest.gid).isFile) regularDepots[depotId] = depotInfo
                } else {
                    sharedDepots[depotId] = depotInfo
                }
            }

            // Find the main content depot (owner) - typically the one with the lowest ID that has content
            val mainDepotId = regularDepots.keys.minOrNull()

            // Create ACF content
            val acfContent = buildString {
                appendLine("\"AppState\"")
                appendLine("{")
                appendLine("\t\"appid\"\t\t\"$steamAppId\"")
                appendLine("\t\"Universe\"\t\t\"1\"")
                appendLine("\t\"name\"\t\t\"${escapeString(appInfo.name)}\"")
                appendLine("\t\"StateFlags\"\t\t\"4\"") // 4 = fully installed
                appendLine("\t\"LastUpdated\"\t\t\"${System.currentTimeMillis() / 1000}\"")
                appendLine("\t\"SizeOnDisk\"\t\t\"$sizeOnDisk\"")
                appendLine("\t\"buildid\"\t\t\"$buildId\"")
                appendLine("\t\"installdir\"\t\t\"${escapeString(if (isBaseApp) linkName else actualInstallDir)}\"")

                appendLine("\t\"LastOwner\"\t\t\"0\"")
                appendLine("\t\"BytesToDownload\"\t\t\"0\"")
                appendLine("\t\"BytesDownloaded\"\t\t\"0\"")
                appendLine("\t\"AutoUpdateBehavior\"\t\t\"${if (isBaseApp) 1 else 0}\"")
                appendLine("\t\"AllowOtherDownloadsWhileRunning\"\t\t\"0\"")
                appendLine("\t\"ScheduledAutoUpdate\"\t\t\"0\"")

                // Add InstalledDepots section (only regular depots with actual manifests)
                if (regularDepots.isNotEmpty()) {
                    appendLine("\t\"InstalledDepots\"")
                    appendLine("\t{")
                    regularDepots.forEach { (depotId, depotInfo) ->
                        val manifest = depotInfo.manifests[installedBranch]
                            ?: depotInfo.manifests["public"]
                            ?: depotInfo.manifests.values.firstOrNull()
                        appendLine("\t\t\"$depotId\"")
                        appendLine("\t\t{")
                        appendLine("\t\t\t\"manifest\"\t\t\"${manifest?.gid ?: "0"}\"")
                        appendLine("\t\t\t\"size\"\t\t\"${manifest?.size ?: 0}\"")
                        appendLine("\t\t}")
                    }
                    appendLine("\t}")
                }

                val customExecutables = customExecutables(regularDepots, installedBranch, gameDir.absolutePath)
                if (customExecutables.isNotEmpty()) {
                    appendLine("\t\"CheckGuid\"")
                    appendLine("\t{")
                    customExecutables.forEachIndexed { index, path -> appendLine("\t\t\"$index\"\t\t\"${escapeString(path)}\"") }
                    appendLine("\t}")
                }

                appendLine("\t\"UserConfig\" { \"language\" \"${escapeString(language)}\" }")
                appendLine("\t\"MountedConfig\" { \"language\" \"${escapeString(language)}\" }")

                appendLine("}")
            }

            // Write ACF file
            val acfFile = File(steamappsDir, "appmanifest_$steamAppId.acf")
            acfFile.writeText(acfContent)

            Timber.i("Created ACF manifest for ${appInfo.name} at ${acfFile.absolutePath}")

            val depotCacheDir = File(steamappsDir, "depotcache").apply { mkdirs() }
            regularDepots.forEach { (depotId, depotInfo) ->
                val gid = (depotInfo.manifests[installedBranch]
                    ?: depotInfo.manifests["public"]
                    ?: depotInfo.manifests.values.firstOrNull())?.gid ?: return@forEach
                val src = DepotManifestFiles.manifestFile(gameDir.absolutePath, depotId, gid)
                val dst = File(depotCacheDir, src.name)
                if (src.isFile && (!dst.isFile || dst.length() != src.length())) {
                    src.copyTo(dst, overwrite = true)
                    Timber.i("Copied depot manifest ${src.name} to depotcache")
                }
            }

            // Create separate ACF for Steamworks Common Redistributables if we have shared depots
            if (!isBaseApp && sharedDepots.isNotEmpty()) {
                val steamworksAcfContent = buildString {
                    appendLine("\"AppState\"")
                    appendLine("{")
                    appendLine("\t\"appid\"\t\t\"228980\"")
                    appendLine("\t\"Universe\"\t\t\"1\"")
                    appendLine("\t\"name\"\t\t\"Steamworks Common Redistributables\"")
                    appendLine("\t\"StateFlags\"\t\t\"4\"")
                    appendLine("\t\"installdir\"\t\t\"Steamworks Shared\"")
                    appendLine("\t\"buildid\"\t\t\"1\"")

                    appendLine("\t\"BytesToDownload\"\t\t\"0\"")
                    appendLine("\t\"BytesDownloaded\"\t\t\"0\"")
                    appendLine("}")
                }

                // Write Steamworks ACF file
                val steamworksAcfFile = File(steamappsDir, "appmanifest_228980.acf")
                steamworksAcfFile.writeText(steamworksAcfContent)

                Timber.i("Created Steamworks Common Redistributables ACF manifest at ${steamworksAcfFile.absolutePath}")
            }
            return linkName
        } catch (e: Exception) {
            Timber.e(e, "Failed to create ACF manifest for appId $steamAppId")
            return null
        }
    }

    /**
     * Points [link] at [target]. A symlink to anywhere else is replaced; a real file or folder is left
     * alone and the call returns false.
     */
    internal fun linkAppDir(link: Path, target: Path): Boolean {
        if (Files.isSymbolicLink(link)) {
            if (Files.readSymbolicLink(link) == target) return true
            Files.delete(link)
            Timber.i("Replacing symlink $link, which did not point to $target")
        } else if (Files.exists(link, LinkOption.NOFOLLOW_LINKS)) {
            Timber.w("$link is not a symlink; leaving it in place")
            return false
        }
        Files.createSymbolicLink(link, target)
        Timber.i("Created symlink from $link to $target")
        return true
    }

    private const val BASE_APPS_RECORD = ".gamenative_base_apps"

    private fun steamappsDirOf(container: Container): File =
        File(container.getRootDir(), ".wine/drive_c/Program Files (x86)/Steam/steamapps")

    /** Base apps a previous [syncBaseAppLibrary] linked in this steamapps dir: app id to link name. */
    internal fun readLinkedBaseApps(steamappsDir: File): Map<Int, String> {
        val record = File(steamappsDir, BASE_APPS_RECORD)
        if (!record.isFile) return emptyMap()
        return record.readLines().mapNotNull { line ->
            val parts = line.split('\t', limit = 2)
            val id = parts[0].trim().toIntOrNull() ?: return@mapNotNull null
            id to parts.getOrElse(1) { "" }.trim()
        }.toMap()
    }

    /**
     * Adds the installed base game an add-on runs on to the add-on container's Steam library, so Steam
     * and the emulator see it as installed, and removes base games linked by an earlier call that no
     * longer apply. True when the linked set changed.
     */
    fun syncBaseAppLibrary(context: Context, container: Container, steamAppId: Int): Boolean = try {
        val steamappsDir = steamappsDirOf(container)
        // without app info nothing is known about the base game, so the links of an earlier launch stay
        val app = SteamService.getAppInfoOf(steamAppId) ?: return false
        val baseAppId =
            BaseAppResolver.baseAppToLink(app, { id -> getAppInfoOf(id) }, { id -> SteamService.isAppInstalled(id) })
        val mainLinkName = File(SteamService.getAppDirPath(steamAppId)).name
        syncBaseAppLibrary(steamappsDir, steamAppId, mainLinkName, baseAppId) { baseId ->
            writeAppLibraryEntry(steamappsDir, baseId, container.language, isBaseApp = true, reservedLinkName = mainLinkName)
        }
    } catch (e: Exception) {
        Timber.e(e, "Failed to sync the base app library for appId $steamAppId")
        false
    }

    internal fun syncBaseAppLibrary(
        steamappsDir: File,
        steamAppId: Int,
        mainLinkName: String,
        baseAppId: Int?,
        writeBaseApp: (Int) -> String?,
    ): Boolean {
        val recorded = readLinkedBaseApps(steamappsDir)
        val linked = baseAppId?.let { id -> writeBaseApp(id)?.let { mapOf(id to it) } }.orEmpty()
        val commonDir = File(steamappsDir, "common")
        recorded.forEach { (id, linkName) ->
            if (id == steamAppId) return@forEach
            if (id !in linked) File(steamappsDir, "appmanifest_$id.acf").delete()
            if (linkName.isEmpty() || linkName == mainLinkName || linkName in linked.values) return@forEach
            val link = File(commonDir, linkName).toPath()
            if (Files.isSymbolicLink(link)) {
                Files.delete(link)
                Timber.i("Removed base app link $link")
            }
        }
        val record = File(steamappsDir, BASE_APPS_RECORD)
        if (linked.isEmpty()) {
            record.delete()
        } else {
            steamappsDir.mkdirs()
            record.writeText(linked.entries.joinToString("") { (id, linkName) -> "$id\t$linkName\n" })
        }
        return recorded != linked
    }

    /** `[app::paths]` entries for the base apps linked into [container]'s Steam library. */
    private fun baseAppPathLines(container: Container): List<String> =
        readLinkedBaseApps(steamappsDirOf(container)).map { (id, linkName) ->
            "$id=C:\\Program Files (x86)\\Steam\\steamapps\\common\\${linkName.replace('/', '\\')}"
        }

    private val BASE_APP_PATH_LINE = Regex("""^\d+=C:\\Program Files \(x86\)\\Steam\\steamapps\\common\\.*""")

    /**
     * [ini] with its `[app::paths]` base app entries replaced by [baseLines]. The launched app's own
     * entry is relative, so only absolute steamapps\common entries are treated as base apps.
     */
    internal fun withBaseAppPaths(ini: String, baseLines: List<String>): String {
        val lines = ini.lines().toMutableList()
        if (lines.lastOrNull()?.isEmpty() == true) lines.removeAt(lines.size - 1)
        val header = lines.indexOfFirst { it.trim().equals("[app::paths]", ignoreCase = true) }
        if (header < 0) {
            if (baseLines.isEmpty()) return ini
            if (lines.isNotEmpty()) lines.add("")
            lines.add("[app::paths]")
            lines.addAll(baseLines)
            return lines.joinToString("\n", postfix = "\n")
        }
        var end = header + 1
        while (end < lines.size && !lines[end].trim().startsWith("[")) end++
        val section = lines.subList(header + 1, end).filterNot { BASE_APP_PATH_LINE.matches(it.trim()) }.toMutableList()
        var insertAt = section.size
        while (insertAt > 0 && section[insertAt - 1].isBlank()) insertAt--
        section.addAll(insertAt, baseLines)
        val result = lines.subList(0, header + 1) + section + lines.subList(end, lines.size)
        return result.joinToString("\n", postfix = "\n")
    }

    /** Brings an existing configs.app.ini up to date with the base apps linked into [container]. */
    private fun updateBaseAppPaths(settingsDir: Path, container: Container) {
        val appIni = settingsDir.resolve("configs.app.ini").toFile()
        if (!appIni.isFile) return
        try {
            val current = appIni.readText()
            val updated = withBaseAppPaths(current, baseAppPathLines(container))
            if (updated != current) appIni.writeText(updated)
        } catch (e: IOException) {
            Timber.w(e, "Failed to update base app paths in ${appIni.absolutePath}")
        }
    }

    internal fun escapeString(input: String?): String {
        if (input == null) return ""
        // Backslash first: KeyValues text treats it as the escape character, so a CheckGuid path like
        // Binaries\Win32\XComGame.exe must be written Binaries\\Win32\\XComGame.exe, as Steam writes it.
        return input.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r")
    }

    private fun calculateDirectorySize(directory: File): Long {
        return StorageUtils.directorySizeOnDisk(directory.toPath())
    }

    /**
     * Restores the original steam_api.dll and steam_api64.dll files from their .orig backups
     * if they exist. Does not error if backup files are not found.
     */
    fun restoreSteamApi(context: Context, appId: String) {

        Timber.i("Starting restoreSteamApi for appId: ${appId}")
        val steamAppId = ContainerUtils.extractGameIdFromContainerId(appId)
        val imageFs = ImageFs.find(context)
        val container = ContainerUtils.getOrCreateContainer(context, appId)
        val cfgFile = File(imageFs.wineprefix, "drive_c/Program Files (x86)/Steam/steam.cfg")
        if (!cfgFile.exists()){
            cfgFile.parentFile?.mkdirs()
            Files.createFile(cfgFile.toPath())
            cfgFile.writeText("BootStrapperInhibitAll=Enable\nBootStrapperForceSelfUpdate=False")
        }

        // Update or modify localconfig.vdf
        val steam3AccountId = getSteam3AccountId()?.toString().orEmpty()
        updateOrModifyLocalConfig(imageFs, container, steamAppId.toString(), steam3AccountId)
        writeSteamHostControllerLayout(imageFs, container, steamAppId)

        skipFirstTimeSteamSetup(imageFs.rootDir)
        val appDirPath = SteamService.getAppDirPath(steamAppId)
        if (MarkerUtils.hasMarker(appDirPath, Marker.STEAM_DLL_RESTORED)) {
            createAppManifest(context, steamAppId, container.language)
            return
        }
        MarkerUtils.removeMarker(appDirPath, Marker.STEAM_DLL_REPLACED)
        MarkerUtils.removeMarker(appDirPath, Marker.STEAM_COLDCLIENT_USED)
        Timber.i("Checking directory: $appDirPath")

        autoLoginUserChanges(imageFs)
        setupLightweightSteamConfig(imageFs, steam3AccountId)

        putBackSteamDlls(appDirPath)

        Timber.i("Finished restoreSteamApi for appId: ${appId}")

        // Restore original executable if it exists (real Steam + bionic Steam)
        restoreOriginalExecutable(context, steamAppId)

        // Restore original steamclient.dll files if they exist
        restoreSteamclientFiles(context, steamAppId)

        // Create Steam ACF manifest for real Steam compatibility
        createAppManifest(context, steamAppId, container.language)

        // Game-specific Handling
        ensureSaveLocationsForGames(context, steamAppId, container)

        MarkerUtils.addMarker(appDirPath, Marker.STEAM_DLL_RESTORED)
    }

    fun findSteamApiDllRootFile(file: File, depth: Int): File? {
        if (depth < 0) return null
        val (files, directories) = file.walkTopDown().maxDepth(1).partition { it.isFile }

        val steamApi = files.firstOrNull {
            it.toPath().name.startsWith("steam_api", true)
            && (
                it.toPath().name.endsWith(".dll", true)
                || it.toPath().name.endsWith(".dll.orig", true)
            )
        }

        if (steamApi != null)
            return steamApi.parentFile

        return directories.filter { it != file }.firstNotNullOfOrNull { findSteamApiDllRootFile(it, depth - 1) }
    }

    fun putBackSteamDlls(appDirPath: String) {
        val rootPath = Paths.get(appDirPath)

        val dllRootFile = findSteamApiDllRootFile(rootPath.toFile(), 10)

        if (dllRootFile == null) {
            Timber.w("Failed to find steam_api.dll/steam_api64.dll on a Steam game")
            return
        }

        dllRootFile.walkTopDown().maxDepth(1).forEach { file ->
            val path = file.toPath()
            if (!file.isFile || !path.name.startsWith("steam_api", ignoreCase = true) || !path.name.endsWith(".orig", ignoreCase = true)) return@forEach

            val is64Bit = path.name.equals("steam_api64.dll.orig", ignoreCase = true)
            val is32Bit = path.name.equals("steam_api.dll.orig", ignoreCase = true)

            if (!is32Bit && !is64Bit) return@forEach

            if (is64Bit || is32Bit) {
                try {
                    val dllName = if (is64Bit) "steam_api64.dll" else "steam_api.dll"
                    val originalPath = path.parent.resolve(dllName)
                    Timber.i("Found ${path.name} at ${path.absolutePathString()}, restoring...")

                    // Delete the current DLL if it exists
                    if (Files.exists(originalPath)) {
                        Files.delete(originalPath)
                    }

                    // Copy the backup back to the original location
                    Files.copy(path, originalPath)

                    Timber.i("Restored $dllName from backup")
                } catch (e: IOException) {
                    Timber.w(e, "Failed to restore ${path.name} from backup")
                }
            }
        }
    }

    /** How deep a game directory is scanned for DRM backup artifacts. */
    private const val DRM_BACKUP_MAX_DEPTH = 10

    /**
     * The DRM backup artifacts an emulated-mode launch leaves behind, and the file each one
     * protects: `X.original.exe` and `X.unpacked.exe` are copies of `X` taken before it was
     * patched, and `steam_api*.dll.orig` is the pre-patch dll. Null for anything else.
     *
     * This is the ONE definition of the naming convention — creation, restore and cleanup all key
     * off it, and the engine is told which files are patched (see [drmPatchedPaths]).
     */
    private fun drmBackupTarget(file: File): String? {
        val name = file.name
        return when {
            name.endsWith(".original.exe", ignoreCase = true) ->
                name.dropLast(".original.exe".length)
            name.endsWith(".unpacked.exe", ignoreCase = true) ->
                name.dropLast(".unpacked.exe".length)
            name.startsWith("steam_api", ignoreCase = true) && name.endsWith(".dll.orig", ignoreCase = true) ->
                name.dropLast(".orig".length)
            else -> null
        }
    }

    /**
     * The files this app has PATCHED, relative to [appDirPath] and `/`-separated — i.e. the ones a
     * DRM backup exists for. A patched file no longer holds the manifest's bytes, so the depot
     * engine must revalidate and rewrite it rather than trust it in an update delta; the plan
     * carries these paths as `untrusted_paths` for exactly that reason.
     */
    fun drmPatchedPaths(appDirPath: String): List<String> {
        val root = File(appDirPath)
        if (!root.exists()) return emptyList()
        val rootPath = root.toPath()
        return root.walkTopDown()
            .maxDepth(DRM_BACKUP_MAX_DEPTH)
            .filter { it.isFile }
            .mapNotNull { file ->
                val target = drmBackupTarget(file) ?: return@mapNotNull null
                val parent = file.parentFile ?: return@mapNotNull null
                // A target outside the install dir is never handed to the engine.
                runCatching {
                    rootPath.relativize(File(parent, target).toPath())
                        .toString()
                        .replace(File.separatorChar, '/')
                }.getOrNull()?.takeIf { it.isNotEmpty() && !it.startsWith("..") }
            }
            .toList()
    }

    /**
     * Deletes the DRM backup artifacts (.original.exe, .unpacked.exe, steam_api*.dll.orig) of a
     * game directory. They hold the PREVIOUS build, so after an update restored pristine files they
     * would let a later restore pass overwrite the fresh files with stale ones.
     *
     * Only safe once the download has rewritten every backed-up file — which is what
     * [drmPatchedPaths] forces (the engine never trusts a patched path, so it always rewrites it).
     * Callers must therefore run this AFTER a successful download, never before it started.
     */
    fun clearStaleDrmBackups(appDirPath: String) {
        val root = File(appDirPath)
        if (!root.exists()) return
        var deleted = 0
        root.walkTopDown().maxDepth(DRM_BACKUP_MAX_DEPTH).forEach { file ->
            if (file.isFile && drmBackupTarget(file) != null && file.delete()) deleted++
        }
        if (deleted > 0) {
            Timber.i("Deleted $deleted stale DRM backup file(s) in $appDirPath")
        }
    }


    /**
     * Restores the original executable files from their .original.exe backups
     * if they exist. Does not error if backup files are not found.
     */
    fun restoreOriginalExecutable(context: Context, steamAppId: Int) {
        Timber.i("Starting restoreOriginalExecutable for appId: $steamAppId")
        val appDirPath = SteamService.getAppDirPath(steamAppId)
        Timber.i("Checking directory: $appDirPath")
        var restoredCount = 0

        val imageFs = ImageFs.find(context)
        val dosDevicesPath = File(imageFs.wineprefix, "dosdevices/a:")

        dosDevicesPath.walkTopDown().maxDepth(10)
            .filter { it.isFile && it.name.endsWith(".original.exe", ignoreCase = true) }
            .forEach { file ->
                try {
                    val origPath = file.toPath()
                    val originalPath = origPath.parent.resolve(origPath.name.removeSuffix(".original.exe"))
                    Timber.i("Found ${origPath.name} at ${origPath.absolutePathString()}, restoring...")

                    // Delete the current exe if it exists
                    if (Files.exists(originalPath)) {
                        Files.delete(originalPath)
                    }

                    // Copy the backup back to the original location
                    Files.copy(origPath, originalPath)

                    Timber.i("Restored ${originalPath.fileName} from backup")
                    restoredCount++
                } catch (e: IOException) {
                    Timber.w(e, "Failed to restore ${file.name} from backup")
                }
            }

        Timber.i("Finished restoreOriginalExecutable for appId: $steamAppId. Restored $restoredCount executable(s)")
    }

    /**
     * Migrates save files from GSE Saves directory to Steam userdata directory.
     * This function copies all files from the GSE saves location to the proper Steam userdata
     * location and then removes the original GSE directory to complete the migration.
     */
    fun migrateGSESavesToSteamUserdata(context: Context, appId: Int) {
        val imageFs = ImageFs.find(context)
        val accountId = SteamService.userSteamId?.accountID?.toInt()
            ?: PrefManager.steamUserAccountId.takeIf { it != 0 }

        if (accountId == null) {
            Timber.tag("migrateGSESavesToSteamUserdata").w("Cannot migrate GSE saves: no Steam account ID available")
            return
        }

        val gseDir = File(
            imageFs.rootDir,
            "${ImageFs.WINEPREFIX}/drive_c/users/xuser/AppData/Roaming/GSE Saves/$appId"
        )

        val steamUserdataDir = File(
            imageFs.rootDir,
            "${ImageFs.WINEPREFIX}/drive_c/Program Files (x86)/Steam/userdata/$accountId/$appId"
        )

        fun isDirectoryEmpty(file: File): Boolean {
            return file.isDirectory && file.list()?.isEmpty() ?: true
        }

        if (
            !gseDir.exists() ||
            !gseDir.isDirectory ||
            isDirectoryEmpty(gseDir) // No files inside gseDir
        ) {
            Timber.tag("migrateGSESavesToSteamUserdata").d("No GSE save directory found for appId=$appId")
            return
        }

        Timber.tag("migrateGSESavesToSteamUserdata").i("Starting GSE Saves Migration for appId=$appId")

        if (!steamUserdataDir.exists()) {
            try {
                Files.createDirectories(steamUserdataDir.toPath())
                Timber.tag("migrateGSESavesToSteamUserdata").i("Created Steam userdata directory: ${steamUserdataDir.absolutePath}")
            } catch (e: IOException) {
                Timber.tag("migrateGSESavesToSteamUserdata").e(e, "Failed to create Steam userdata directory")
                return
            }
        }

        var migratedCount = 0
        var migrationFailed = false

        gseDir.walkTopDown()
            .filter { it.isFile }
            .forEach { file ->
                val relativePath = gseDir.toPath().relativize(file.toPath())
                val targetFile = steamUserdataDir.toPath().resolve(relativePath)
                try {
                    Files.createDirectories(targetFile.parent)

                    val fileTimestamp = file.lastModified()

                    // As Files.move use linux rename syscall (or simply mv command we know, no need to manually remove the target file)
                    Files.move(
                        file.toPath(),
                        targetFile,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE   // will throw if the FS can’t guarantee atomicity
                    )

                    // Preserve file timestamp
                    targetFile.setLastModifiedTime(FileTime.fromMillis(fileTimestamp))

                    Timber.tag("migrateGSESavesToSteamUserdata").i("Migrated ${file.name} from GSE saves to Steam userdata")
                    migratedCount++
                } catch (e: Exception) {
                    migrationFailed = true
                    Timber.tag("migrateGSESavesToSteamUserdata").w(e, "Failed to migrate ${file.name}")
                }
            }

        if (!migrationFailed) {
            gseDir.deleteRecursively()
        }

        Timber.tag("migrateGSESavesToSteamUserdata").i("Migration completed for appId=$appId. Migrated $migratedCount file(s)")
    }

    /**
     * Sibling folder "steam_settings" + empty "offline.txt" file, no-ops if they already exist.
     */
    private fun ensureSteamSettings(context: Context, dllPath: Path, appId: String, ticketBase64: String? = null, isOffline: Boolean = false) {
        val steamAppId = ContainerUtils.extractGameIdFromContainerId(appId)
        val steamDir = dllPath.parent
        Files.createDirectories(steamDir)
        val appIdFileUpper = dllPath.parent.resolve("steam_appid.txt")
        if (Files.notExists(appIdFileUpper)) {
            Files.createFile(appIdFileUpper)
            appIdFileUpper.toFile().writeText(steamAppId.toString())
        }
        val settingsDir = dllPath.parent.resolve("steam_settings")
        if (Files.notExists(settingsDir)) {
            Files.createDirectories(settingsDir)
        }
        val appIdFile = settingsDir.resolve("steam_appid.txt")
        if (Files.notExists(appIdFile)) {
            Files.createFile(appIdFile)
            appIdFile.toFile().writeText(steamAppId.toString())
        }
        val depotsFile = settingsDir.resolve("depots.txt")
        if (Files.exists(depotsFile)) {
            Files.delete(depotsFile)
        }
        SteamService.getInstalledDepotsOf(steamAppId)?.sorted()?.let { depotsList ->
            Files.createFile(depotsFile)
            depotsFile.toFile().writeText(depotsList.joinToString(System.lineSeparator()))
        }

        val configsIni = settingsDir.resolve("configs.user.ini")
        val accountName   = SteamService.instance?.localPersona?.value?.name ?: PrefManager.username
        val accountSteamId = SteamService.userSteamId?.convertToUInt64()?.toString()
            ?: PrefManager.steamUserSteamId64.takeIf { it != 0L }?.toString()
            ?: "0"
        val accountId = SteamService.userSteamId?.accountID
            ?: PrefManager.steamUserAccountId.takeIf { it != 0 }?.toLong()
            ?: 0L
        val container = ContainerUtils.getOrCreateContainer(context, appId)
        val language = runCatching {
            (container.getExtra("language", null)
                ?: container.javaClass.getMethod("getLanguage").invoke(container) as? String)
                ?: "english"
        }.getOrDefault("english").lowercase()
        // Get appInfo to check if saveFilePatterns exist (used for both user and app configs)
        val appInfo = getAppInfoOf(steamAppId)

        val iniContent = buildString {
            appendLine("[user::general]")
            appendLine("account_name=$accountName")
            appendLine("account_steamid=$accountSteamId")
            appendLine("language=$language")
            if (!ticketBase64.isNullOrEmpty()) {
                appendLine("ticket=$ticketBase64")
            }

            // Migrate GSE Saves to Steam userdata
            migrateGSESavesToSteamUserdata(context, steamAppId)

            // Add [user::saves] section
            val steamUserDataPath = "C:\\Program Files (x86)\\Steam\\userdata\\$accountId"
            appendLine()
            appendLine("[user::saves]")
            appendLine("local_save_path=$steamUserDataPath")
        }

        if (Files.notExists(configsIni)) Files.createFile(configsIni)
        configsIni.toFile().writeText(iniContent)

        val appIni = settingsDir.resolve("configs.app.ini")
        val dlcIds = SteamService.getInstalledDlcDepotsOf(steamAppId)
        val dlcApps = SteamService.getDownloadableDlcAppsOf(steamAppId)
        val hiddenDlcApps = SteamService.getHiddenDlcAppsOf(steamAppId)
        val appendedDlcIds = mutableListOf<Int>()

        val forceDlc = container.isForceDlc()
        val appIniContent = buildString {
            appendLine("[app::dlcs]")
            appendLine("unlock_all=${if (forceDlc) 1 else 0}")
            dlcIds?.sorted()?.forEach {
                appendLine("$it=dlc$it")
                appendedDlcIds.add(it)
            }

            dlcApps?.forEach { dlcApp ->
                val installedDlcApp = SteamService.getInstalledApp(dlcApp.id)
                if (installedDlcApp != null && !appendedDlcIds.contains(dlcApp.id)) {
                    appendLine("${dlcApp.id}=dlc${dlcApp.id}")
                    appendedDlcIds.add(dlcApp.id)
                }
            }

            // only add hidden dlc apps if not found in appendedDlcIds
            hiddenDlcApps?.forEach { hiddenDlcApp ->
                if (!appendedDlcIds.contains(hiddenDlcApp.id) &&
                    // only add hidden dlc apps if it is not a DLC of the main app
                    appInfo!!.depots.filter { (_, depot) -> depot.dlcAppId == hiddenDlcApp.id }.size <= 1) {
                    appendLine("${hiddenDlcApp.id}=dlc${hiddenDlcApp.id}")
                }
            }

            // Add app paths and cloud save config sections if appInfo exists
            if (appInfo != null) {
                // Some games required this path to be setup for detecting dlc, e.g. Vampire Survivors
                val gameDir = File(SteamService.getAppDirPath(steamAppId))
                val gameName = gameDir.name
                val actualInstallDir = appInfo.config.installDir.takeIf { SteamService.isSafeAppDirName(it) } ?: gameName
                appendLine()
                appendLine("[app::paths]")
                appendLine("$steamAppId=./steamapps/common/$actualInstallDir")
                baseAppPathLines(container).forEach { appendLine(it) }

                // Setup for cloud save
                appendLine()
                append(generateCloudSaveConfig(appInfo))
            }
        }

        if (Files.notExists(appIni)) Files.createFile(appIni)
        appIni.toFile().writeText(appIniContent)

        val mainIni = settingsDir.resolve("configs.main.ini")

        val steamOfflineMode = container.isSteamOfflineMode()
        val useOfflineConfig = steamOfflineMode || isOffline
        val mainIniContent = buildString {
            appendLine("[main::connectivity]")
            appendLine("disable_lan_only=${if (useOfflineConfig) 0 else 1}")
            if (useOfflineConfig) {
                appendLine("offline=1")
            }
        }

        if (Files.notExists(mainIni)) Files.createFile(mainIni)
        mainIni.toFile().writeText(mainIniContent)

        syncSteamInputActionSets(container, steamAppId, settingsDir)

        // Write supported languages list
        val supportedLanguagesFile = settingsDir.resolve("supported_languages.txt")
        if (Files.notExists(supportedLanguagesFile)) {
            Files.createFile(supportedLanguagesFile)
        }
        val supportedLanguages = listOf(
            "arabic",
            "bulgarian",
            "schinese",
            "tchinese",
            "czech",
            "danish",
            "dutch",
            "english",
            "finnish",
            "french",
            "german",
            "greek",
            "hungarian",
            "italian",
            "japanese",
            "koreana",
            "norwegian",
            "polish",
            "portuguese",
            "brazilian",
            "romanian",
            "russian",
            "spanish",
            "latam",
            "swedish",
            "thai",
            "turkish",
            "ukrainian",
            "vietnamese",
        )
        supportedLanguagesFile.toFile().writeText(supportedLanguages.joinToString("\n"))
    }

    /**
     * Generates cloud save configuration sections for configs.app.ini
     * Returns empty string if no Windows save patterns are found
     */
    private fun generateCloudSaveConfig(appInfo: SteamApp): String {
        // Filter to only Windows save patterns
        val windowsPatterns = appInfo.ufs.saveFilePatterns.filter { it.root.isWindows }

        return buildString {
            if (windowsPatterns.isNotEmpty()) {
                appendLine("[app::cloud_save::general]")
                appendLine("create_default_dir=1")
                appendLine("create_specific_dirs=1")
                appendLine()
                appendLine("[app::cloud_save::win]")
                val uniqueDirs = LinkedHashSet<String>()
                windowsPatterns.forEach { pattern ->
                    val root = if (pattern.root.name == "GameInstall") "gameinstall" else pattern.root.name
                    val path = gseSteamIdPlaceholders(pattern.path)
                    uniqueDirs.add("{::$root::}/$path")
                }

                uniqueDirs.forEachIndexed { index, dir ->
                    appendLine("dir${index + 1}=$dir")
                }
            }
        }
    }

    private fun convertToWindowsPath(unixPath: String): String {
        // Find the drive_c component and convert everything after to Windows semantics
        val marker = "/drive_c/"
        val idx = unixPath.indexOf(marker)
        val tail = if (idx >= 0) {
            unixPath.substring(idx + marker.length)
        } else if (unixPath.contains("drive_c/")) {
            val i = unixPath.indexOf("drive_c/")
            unixPath.substring(i + "drive_c/".length)
        } else {
            // Fallback: best-effort replacement of leading wineprefix
            unixPath
        }
        val windowsTail = tail.replace('/', '\\')
        return "C:" + if (windowsTail.startsWith("\\")) windowsTail else "\\" + windowsTail
    }

    /**
     * Gets the Android user-editable device name or falls back to [HardwareUtils.getMachineName]
     */
    fun getMachineName(context: Context): String {
        return try {
            // Try different methods to get device name
            Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
                ?: Settings.System.getString(context.contentResolver, "device_name")
                // ?: Settings.Secure.getString(context.contentResolver, "bluetooth_name")
                // ?: BluetoothAdapter.getDefaultAdapter()?.name
                ?: HardwareUtils.getMachineName() // Fallback to machine name if all else fails
        } catch (e: Exception) {
            HardwareUtils.getMachineName() // Return machine name as last resort
        }
    }

    // Set LoginID to a non-zero value if you have another client connected using the same account,
    // the same private ip, and same public ip.
    // source: https://github.com/Longi94/JavaSteam/blob/08690d0aab254b44b0072ed8a4db2f86d757109b/javasteam-samples/src/main/java/in/dragonbra/javasteamsamples/_000_authentication/SampleLogonAuthentication.java#L146C13-L147C56
    /**
     * This ID is unique to the device and app combination
     */
    @SuppressLint("HardwareIds")
    fun getUniqueDeviceId(context: Context): Int {
        val androidId = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)

        return androidId.hashCode()
    }

    private fun skipFirstTimeSteamSetup(rootDir: File?) {
        val systemRegFile = File(rootDir, ImageFs.WINEPREFIX + "/system.reg")
        val redistributables = listOf(
            "DirectX\\Jun2010" to "DXSetup",              // DirectX Jun 2010
            ".NET\\3.5" to "3.5 SP1",              // .NET 3.5
            ".NET\\3.5 Client Profile" to "3.5 Client Profile SP1",
            ".NET\\4.0" to "4.0",                   // .NET 4.0
            ".NET\\4.0 Client Profile" to "4.0 Client Profile",
            ".NET\\4.5.2" to "4.5.2",
            ".NET\\4.6" to "4.6",
            ".NET\\4.7" to "4.7",
            ".NET\\4.8" to "4.8",
            "XNA\\3.0" to "3.0",                   // XNA 3.0
            "XNA\\3.1" to "3.1",
            "XNA\\4.0" to "4.0",
            "OpenAL\\2.0.7.0" to "2.0.7.0",               // OpenAL 2.0.7.0
            ".NET\\4.5.1" to "4.5.1",   // some Unity 5 titles
            ".NET\\4.6.1" to "4.6.1",   // Space Engineers, Far Cry 5 :contentReference[oaicite:1]{index=1}
            ".NET\\4.6.2" to "4.6.2",
            ".NET\\4.7.1" to "4.7.1",
            ".NET\\4.7.2" to "4.7.2",   // common fix loops :contentReference[oaicite:2]{index=2}
            ".NET\\4.8.1" to "4.8.1",
        )

        WineRegistryEditor(systemRegFile).use { registryEditor ->
            redistributables.forEach { (subPath, valueName) ->
                registryEditor.setDwordValue(
                    "Software\\Valve\\Steam\\Apps\\CommonRedist\\$subPath",
                    valueName,
                    1,
                )
                registryEditor.setDwordValue(
                    "Software\\Wow6432Node\\Valve\\Steam\\Apps\\CommonRedist\\$subPath",
                    valueName,
                    1,
                )
            }
        }
    }

    fun fetchDirect3DMajor(steamAppId: Int, callback: (Int) -> Unit) {
        // Build a single Cargo query: SELECT API.direct3d_versions WHERE steam_appid="<appId>"
        Timber.i("[DX Fetch] Starting fetchDirect3DMajor for appId=%d", steamAppId)
        val where = URLEncoder.encode("Infobox_game.Steam_AppID HOLDS \"$steamAppId\"", "UTF-8")
        val url =
            "https://pcgamingwiki.com/w/api.php" +
                    "?action=cargoquery" +
                    "&tables=Infobox_game,AP" +
                    "I&join_on=Infobox_game._pageID=API._pageID" +
                    "&fields=API.Direct3D_versions" +
                    "&where=$where" +
                    "&format=json"

        Timber.i("[DX Fetch] Starting fetchDirect3DMajor for query=%s", url)

        http.newCall(Request.Builder().url(url).build()).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = callback(-1)

            override fun onResponse(call: Call, res: Response) {
                res.use {
                    try {
                        val body = it.body?.string() ?: run { callback(-1); return }
                        Timber.i("[DX Fetch] Raw body fetchDirect3DMajor for body=%s", body)
                        val arr = JSONObject(body)
                            .optJSONArray("cargoquery") ?: run { callback(-1); return }

                        // There should be at most one row; take the first.
                        val raw = arr.optJSONObject(0)
                            ?.optJSONObject("title")
                            ?.optString("Direct3D versions")
                            ?.trim() ?: ""

                        Timber.i("[DX Fetch] Raw fetchDirect3DMajor for raw=%s", raw)

                        // Extract highest DX major number present.
                        val dx = Regex("\\b(9|10|11|12)\\b")
                            .findAll(raw)
                            .map { it.value.toInt() }
                            .maxOrNull() ?: -1

                        Timber.i("[DX Fetch] dx fetchDirect3DMajor is dx=%d", dx)

                        callback(dx)
                    } catch (e: Exception){
                        callback(-1)
                    }
                }
            }
        })
    }

    /**
     * Rebuilds the emulator's Steam Input action sets when Steam Input is on for the game and removes them
     * when it is off or no layout resolves. The emulator takes the mere presence of `steam_settings/controller`
     * as Steam Input being on, so this runs on every emulator launch, including the ones that keep the
     * installed emulator files and skip the full settings rewrite, and never leaves an older layout behind.
     */
    private fun syncSteamInputActionSets(container: Container, steamAppId: Int, settingsDir: Path) {
        val controllerDir = settingsDir.resolve("controller")
        if (Files.exists(controllerDir) && !controllerDir.toFile().deleteRecursively()) {
            Timber.w("Failed to delete controller config for $steamAppId at $controllerDir")
        }
        if (!isSteamInputEnabled(container, steamAppId)) return
        val controllerVdfText = SteamService.resolveSteamControllerVdfText(steamAppId)
        if (controllerVdfText.isNullOrEmpty()) return
        runCatching {
            SteamControllerVdfUtils.generateControllerConfig(controllerVdfText, controllerDir)
        }.onFailure { error ->
            Timber.w(error, "Failed to generate controller config for $steamAppId")
        }
    }

    /** The emulator settings directories next to each replaced steam_api dll, as recorded at replacement time. */
    private fun replacedSteamApiSettingsDirs(appDirPath: String): List<Path> {
        val root = Paths.get(appDirPath)
        val list = root.resolve("orig_dll_path.txt")
        if (Files.notExists(list)) return emptyList()
        return Files.readAllLines(list)
            .filter { it.isNotBlank() }
            .mapNotNull { root.resolve(it.trim()).parent?.resolve("steam_settings") }
            .distinct()
            .filter { Files.isDirectory(it) }
    }

    /**
     * A game that ships its own Steam Input action manifest hands input to Steam Input and gets nothing
     * otherwise, so under the real Steam client (headless, GUI or Bionic) it is driven whenever that manifest
     * has a layout for a pad type the client can present, whatever the container switch says. The emulator
     * follows the container switch for every game: it never hides the physical pad, so its Steam Input
     * controller sits next to the XInput one, and a layout it converts only partly loses actions.
     */
    fun isSteamInputEnabled(container: Container, appId: Int): Boolean =
        steamInputEnabledFor(
            realClient = container.isLaunchRealSteam || container.isLaunchBionicSteam,
            switchOn = container.getExtra("useSteamInput", "false").toBoolean(),
            ownManifest = SteamService.hasOwnSteamInputManifest(appId),
            compatibleManifest = { SteamService.hasCompatibleSteamInputManifest(appId, container.isLaunchHeadlessSteam) },
        )

    internal fun steamInputEnabledFor(
        realClient: Boolean,
        switchOn: Boolean,
        ownManifest: Boolean,
        compatibleManifest: () -> Boolean,
    ): Boolean = if (realClient && ownManifest) compatibleManifest() else switchOn

    /**
     * Per-app Steam Input preference the client reads from localconfig
     * (UserLocalConfigStore/apps/<appid>/UseSteamControllerConfig): 2 = force on, 0 = global default;
     * the SteamController_*Support keys at the root are the global opt-in the client checks first.
     */
    private fun setSteamInputPreference(root: KeyValue, appId: String, container: Container) {
        val useSteamInput = isSteamInputEnabled(container, appId.toInt())
        for (key in listOf("SteamController_XBoxSupport", "SteamController_GenericGamepadSupport")) {
            val existing = root.children.firstOrNull { it.name == key }
            val value = if (useSteamInput) "1" else "0"
            if (existing != null) existing.value = value else root.children.add(KeyValue(key, value))
        }
        var apps = root.children.firstOrNull { it.name == "apps" }
        if (apps == null) { apps = KeyValue("apps"); root.children.add(apps) }
        var app = apps.children.firstOrNull { it.name == appId }
        if (app == null) { app = KeyValue(appId); apps.children.add(app) }
        val value = if (useSteamInput) "2" else "0"
        val key = app.children.firstOrNull { it.name == "UseSteamControllerConfig" }
        if (key != null) key.value = value else app.children.add(KeyValue("UseSteamControllerConfig", value))
    }

    /** The layout the headless host loads and activates for the game (Steam\steamhost_controller_<appid>.vdf). */
    private fun writeSteamHostControllerLayout(imageFs: ImageFs, container: Container, appId: Int) {
        val layoutFile = File(imageFs.wineprefix, "drive_c/Program Files (x86)/Steam/steamhost_controller_$appId.vdf")
        if (!isSteamInputEnabled(container, appId)) { layoutFile.delete(); return }
        val text = SteamService.resolveSteamHostControllerVdfText(appId)
        if (text.isNullOrEmpty()) { Timber.w("No Steam Input layout available for $appId"); layoutFile.delete(); return }
        layoutFile.parentFile?.mkdirs()
        layoutFile.writeText(text, Charsets.UTF_8)
    }

    fun updateOrModifyLocalConfig(imageFs: ImageFs, container: Container, appId: String, steamUserId64: String) {
        try {
            val exeCommandLine = container.execArgs

            val steamPath = File(imageFs.wineprefix, "drive_c/Program Files (x86)/Steam")

            // Create necessary directories
            val userDataPath = File(steamPath, "userdata/$steamUserId64")
            val configPath = File(userDataPath, "config")
            configPath.mkdirs()

            val localConfigFile = File(configPath, "localconfig.vdf")

            if (localConfigFile.exists()) {
                val vdfContent = FileUtils.readFileAsString(localConfigFile.absolutePath)
                val vdfData = KeyValue.loadFromString(vdfContent!!)!!
                val app = vdfData["Software"]["Valve"]["Steam"]["apps"][appId]
                val option = app.children.firstOrNull { it.name == "LaunchOptions" }
                if (option != null) {
                    option.value = exeCommandLine.orEmpty()
                } else {
                    app.children.add(KeyValue("LaunchOptions", exeCommandLine))
                }

                setSteamInputPreference(vdfData, appId, container)
                vdfData.saveToFile(localConfigFile, false)
            } else {
                val vdfData = KeyValue(name = "UserLocalConfigStore")
                val option = KeyValue("LaunchOptions", exeCommandLine)
                val software = KeyValue("Software")
                val valve = KeyValue("Valve")
                val steam = KeyValue("Steam")
                val apps = KeyValue("apps")
                val app = KeyValue(appId)

                app.children.add(option)
                apps.children.add(app)
                steam.children.add(apps)
                valve.children.add(steam)
                software.children.add(valve)
                vdfData.children.add(software)
                setSteamInputPreference(vdfData, appId, container)

                vdfData.saveToFile(localConfigFile, false)
            }

            val userLanguage = container.language
            val steamappsDir = File(steamPath, "steamapps")
            val appManifestFile = File(steamappsDir, "appmanifest_$appId.acf")

            if (appManifestFile.exists()) {
                val manifestContent = FileUtils.readFileAsString(appManifestFile.absolutePath)
                val manifestData = KeyValue.loadFromString(manifestContent!!)!!

                val userConfig = manifestData.children.firstOrNull { it.name == "UserConfig" }
                if (userConfig != null) {
                    val languageKey = userConfig.children.firstOrNull { it.name == "language" }
                    if (languageKey != null) {
                        languageKey.value = userLanguage
                    } else {
                        userConfig.children.add(KeyValue("language", userLanguage))
                    }
                } else {
                    val newUserConfig = KeyValue("UserConfig")
                    newUserConfig.children.add(KeyValue("language", userLanguage))
                    manifestData.children.add(newUserConfig)
                }

                val mountedConfig = manifestData.children.firstOrNull { it.name == "MountedConfig" }
                if (mountedConfig != null) {
                    val languageKey = mountedConfig.children.firstOrNull { it.name == "language" }
                    if (languageKey != null) {
                        languageKey.value = userLanguage
                    } else {
                        mountedConfig.children.add(KeyValue("language", userLanguage))
                    }
                } else {
                    val newMountedConfig = KeyValue("MountedConfig")
                    newMountedConfig.children.add(KeyValue("language", userLanguage))
                    manifestData.children.add(newMountedConfig)
                }

                manifestData.saveToFile(appManifestFile, false)
                Timber.i("Updated app manifest language to $userLanguage for appId $appId")
            }
        } catch (e: Exception) {
            Timber.e(e, "Failed to update or modify local config")
        }
    }

    fun getSteamId64(): Long? {
        return SteamService.userSteamId?.convertToUInt64()?.toLong()
            ?: PrefManager.steamUserSteamId64.takeIf { it != 0L }
    }

    private val steamId64Placeholder = Regex("\\{64BitSteamID\\}", RegexOption.IGNORE_CASE)
    private val steam3AccountIdPlaceholder = Regex("\\{Steam3AccountID\\}", RegexOption.IGNORE_CASE)

    fun substituteSteamIdPlaceholders(path: String): String =
        steam3AccountIdPlaceholder.replace(
            steamId64Placeholder.replace(path, getSteamId64().toString()),
            getSteam3AccountId().toString(),
        )

    fun gseSteamIdPlaceholders(path: String): String =
        steam3AccountIdPlaceholder.replace(
            steamId64Placeholder.replace(path, "{::64BitSteamID::}"),
            "{::Steam3AccountID::}",
        )

    fun getSteam3AccountId(): Long? {
        return SteamService.userSteamId?.accountID?.toLong()
            ?: PrefManager.steamUserAccountId.takeIf { it != 0 }?.toLong()
    }

    /**
     * Ensures save locations for games that require special handling (e.g., symlinks)
     * This function checks if the current game needs any save location mappings
     * and applies them automatically.
     *
     * Supports placeholders in paths:
     * - {64BitSteamID} - Replaced with the user's 64-bit Steam ID
     * - {Steam3AccountID} - Replaced with the user's Steam3 account ID
     */
    fun ensureSaveLocationsForGames(context: Context, steamAppId: Int, container: Container) {
        val mapping = SpecialGameSaveMapping.registry.find { it.appId == steamAppId } ?: return

        try {
            // safe accessors fall back to PrefManager — match siblings (SteamAutoCloud, SaveFilePattern)
            val accountId = getSteam3AccountId() ?: 0L
            val steamId64 = getSteamId64()?.toString() ?: "0"
            val steam3AccountId = accountId.toString()

            val basePath = mapping.pathType.toAbsPath(container, steamAppId, accountId)

            // Substitute placeholders in paths
            val sourceRelativePath = mapping.sourceRelativePath
                .replace("{64BitSteamID}", steamId64)
                .replace("{Steam3AccountID}", steam3AccountId)
            val targetRelativePath = mapping.targetRelativePath
                .replace("{64BitSteamID}", steamId64)
                .replace("{Steam3AccountID}", steam3AccountId)

            val sourcePath = File(basePath, sourceRelativePath)
            val targetPath = File(basePath, targetRelativePath)

            if (!sourcePath.exists()) {
                Timber.i("[${mapping.description}] Source save folder does not exist yet: ${sourcePath.absolutePath}")
                return
            }

            if (targetPath.exists()) {
                if (Files.isSymbolicLink(targetPath.toPath())) {
                    Timber.i("[${mapping.description}] Symlink already exists: ${targetPath.absolutePath}")
                    return
                } else {
                    Timber.w("[${mapping.description}] Target path exists but is not a symlink: ${targetPath.absolutePath}")
                    return
                }
            }

            targetPath.parentFile?.mkdirs()

            Files.createSymbolicLink(targetPath.toPath(), sourcePath.toPath())
            Timber.i("[${mapping.description}] Created symlink: ${targetPath.absolutePath} -> ${sourcePath.absolutePath}")
        } catch (e: Exception) {
            Timber.e(e, "[${mapping.description}] Failed to create save location symlink")
        }
    }

    fun generateAchievementsFile(dllPath: Path, appId: String) {
        if (!SteamService.isLoggedIn) {
            Timber.w("Skipping achievements generation for $appId — Steam not logged in")
            return
        }

        val steamAppId = ContainerUtils.extractGameIdFromContainerId(appId)
        val settingsDir = dllPath.parent.resolve("steam_settings")
        if (Files.notExists(settingsDir)) {
            Files.createDirectories(settingsDir)
        }

        try {
            runBlocking {
                SteamService.generateAchievements(steamAppId, settingsDir.absolutePathString())
            }
        } catch (e: Exception) {
            Timber.e(e, "Failed to generate achievements for $appId")
        }
    }
}

