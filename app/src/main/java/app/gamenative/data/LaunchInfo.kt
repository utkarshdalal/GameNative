package app.gamenative.data

import app.gamenative.db.serializers.OsEnumSetSerializer
import app.gamenative.enums.OS
import app.gamenative.enums.OSArch
import java.util.EnumSet
import kotlinx.serialization.Serializable

@Serializable
data class LaunchInfo(
    val executable: String,
    val workingDir: String,
    val description: String,
    val type: String,
    @Serializable(with = OsEnumSetSerializer::class)
    val configOS: EnumSet<OS>,
    val configArch: OSArch,
    val arguments: String = "",
    val option: Int = -1,
    val betaKey: String = "",
)

/**
 * Keeps the entries Steam offers on the installed branch ([installedBranch] returns null or empty for "public").
 * An entry with no BetaKey is offered on every branch; a BetaKey can list several branches separated by commas.
 * A list without any BetaKey is returned as is, without asking for the branch, and so is a list the filter
 * would empty.
 */
fun List<LaunchInfo>.forBranch(installedBranch: () -> String?): List<LaunchInfo> {
    if (none { it.betaKey.isNotBlank() }) return this
    val branch = installedBranch()?.takeIf { it.isNotBlank() } ?: "public"
    val eligible = filter { entry ->
        entry.betaKey.isBlank() ||
            entry.betaKey.split(',').any { it.trim().equals(branch, ignoreCase = true) }
    }
    return eligible.ifEmpty { this }
}

private val windowsScriptExtensions = listOf(".bat", ".cmd")

/**
 * The entries a Windows client can start on the installed branch. A .bat or .cmd entry counts only when no
 * .exe entry is offered on that branch, so a game that ships both keeps its .exe.
 */
fun List<LaunchInfo>.windowsLaunchEntries(installedBranch: () -> String?): List<LaunchInfo> {
    val runnable = filter { entry ->
        entry.executable.endsWith(".exe", ignoreCase = true) ||
            windowsScriptExtensions.any { entry.executable.endsWith(it, ignoreCase = true) }
    }.forBranch(installedBranch)
    return runnable.filter { it.executable.endsWith(".exe", ignoreCase = true) }.ifEmpty { runnable }
}

private fun normalizeExecutable(path: String): String = path.replace('\\', '/').trim().trim('/')

/** The entry that starts [exePath], comparing paths without case and with either slash. */
fun List<LaunchInfo>.entryFor(exePath: String): LaunchInfo? {
    val exe = normalizeExecutable(exePath)
    if (exe.isEmpty()) return null
    return firstOrNull { normalizeExecutable(it.executable).equals(exe, ignoreCase = true) }
}

/**
 * True when Steam, asked to launch the game, would start another executable than [exePath]: [exePath] names a
 * file and no entry starts it. An empty list means the entries are not known, so nothing is assumed.
 */
fun List<LaunchInfo>.startsOtherExecutable(exePath: String): Boolean =
    isNotEmpty() && normalizeExecutable(exePath).isNotEmpty() && entryFor(exePath) == null
