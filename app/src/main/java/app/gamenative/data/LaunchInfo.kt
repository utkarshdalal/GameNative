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
    val eligible = filter { it.isOfferedOnBranch(branch) }
    return eligible.ifEmpty { this }
}

private fun LaunchInfo.isOfferedOnBranch(branch: String): Boolean =
    betaKey.isBlank() || betaKey.split(',').any { it.trim().equals(branch, ignoreCase = true) }

private fun LaunchInfo.isWindowsOrUntagged(): Boolean =
    configOS.contains(OS.windows) || (!configOS.contains(OS.linux) && !configOS.contains(OS.macos))

private val auxiliaryLaunchTypes = setOf("config", "server", "editor", "manual", "benchmark")

private fun LaunchInfo.typeRank(): Int {
    val t = type.trim().lowercase()
    return when {
        t.isEmpty() || t == "default" || t == "none" || t.startsWith("option") -> 0
        t in auxiliaryLaunchTypes || t.contains("vr") -> 2
        else -> 1
    }
}

/**
 * The launch entries Steam itself would offer a Windows client on [installedBranch] (null or blank = "public"):
 * Windows or untagged OS, a BetaKey that is empty or names the branch, and 32-bit entries only when no other
 * entry qualifies. Unlike [forBranch] an empty result stays empty.
 */
fun List<LaunchInfo>.eligibleForWindowsClient(installedBranch: String?): List<LaunchInfo> {
    val branch = installedBranch?.takeIf { it.isNotBlank() } ?: "public"
    val eligible = filter { it.option >= 0 && it.isWindowsOrUntagged() && it.isOfferedOnBranch(branch) }
    val notArch32 = eligible.filter { it.configArch != OSArch.Arch32 }
    return notArch32.ifEmpty { eligible }
}

/**
 * The launch option key to request from Steam, which does not filter an explicit key. [current] is kept when
 * it is eligible (see [eligibleForWindowsClient]); otherwise the lowest eligible key, preferring default-type
 * entries over config/server/editor/manual/benchmark/VR ones. When nothing is eligible [current] is returned.
 */
fun List<LaunchInfo>.steamLaunchOption(current: Int?, installedBranch: String?): Int? {
    val eligible = eligibleForWindowsClient(installedBranch)
    if (eligible.isEmpty() || eligible.any { it.option == current }) return current
    return eligible.minWith(compareBy<LaunchInfo>({ it.typeRank() }, { it.option })).option
}
