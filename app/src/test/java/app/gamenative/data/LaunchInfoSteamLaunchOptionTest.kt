package app.gamenative.data

import app.gamenative.enums.OS
import app.gamenative.enums.OSArch
import java.util.EnumSet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LaunchInfoSteamLaunchOptionTest {
    private fun entry(
        option: Int,
        exe: String,
        type: String = "default",
        betaKey: String = "",
        os: EnumSet<OS> = EnumSet.of(OS.windows),
        arch: OSArch = OSArch.Unknown,
    ) = LaunchInfo(
        executable = exe,
        workingDir = "",
        description = "option $option",
        type = type,
        configOS = os,
        configArch = arch,
        option = option,
        betaKey = betaKey,
    )

    private val tModLoader = listOf(
        entry(0, "tModLoader.exe", betaKey = "1.3-legacy"),
        entry(3, "start-tModLoader.bat", type = "none"),
        entry(4, "start-tModLoader.sh", os = EnumSet.of(OS.macos)),
        entry(5, "start-tModLoader.sh", os = EnumSet.of(OS.linux)),
    )

    @Test
    fun ineligiblePickIsReplacedByTheOnlyWindowsEntryOnTheBranch() {
        assertEquals(3, tModLoader.steamLaunchOption(0, "public"))
        assertEquals(3, tModLoader.steamLaunchOption(0, null))
    }

    @Test
    fun eligiblePickIsKeptOnItsBranch() {
        assertEquals(0, tModLoader.steamLaunchOption(0, "1.3-legacy"))
    }

    @Test
    fun eligiblePickWithoutKeyZeroIsKept() {
        val list = listOf(entry(2, "game.exe"), entry(7, "launcher.exe"), entry(9, "game.sh", os = EnumSet.of(OS.linux)))
        assertEquals(7, list.steamLaunchOption(7, "public"))
    }

    @Test
    fun missingOrIneligiblePickTakesTheLowestEligibleDefaultEntry() {
        val list = listOf(
            entry(1, "game.sh", os = EnumSet.of(OS.linux)),
            entry(2, "game.app", os = EnumSet.of(OS.macos)),
            entry(4, "config.exe", type = "config"),
            entry(5, "beta.exe", betaKey = "beta"),
            entry(8, "game.exe", type = "option1"),
            entry(9, "other.exe"),
            entry(10, "server.exe", type = "server"),
        )
        assertEquals(8, list.steamLaunchOption(null, "public"))
        assertEquals(8, list.steamLaunchOption(1, "public"))
        assertEquals(8, list.steamLaunchOption(5, "public"))
        assertEquals(5, list.steamLaunchOption(5, "beta"))
    }

    @Test
    fun untaggedOsIsEligible() {
        val list = listOf(entry(1, "game.sh", os = EnumSet.of(OS.linux)), entry(6, "game.exe", os = EnumSet.of(OS.none)))
        assertEquals(6, list.steamLaunchOption(1, "public"))
    }

    @Test
    fun arch32EntryIsDroppedOnlyWhenAnAlternativeExists() {
        val pair = listOf(entry(0, "game32.exe", arch = OSArch.Arch32), entry(1, "game64.exe", arch = OSArch.Arch64))
        assertEquals(1, pair.steamLaunchOption(0, "public"))
        val only32 = listOf(entry(0, "game32.exe", arch = OSArch.Arch32), entry(1, "game.sh", os = EnumSet.of(OS.linux)))
        assertEquals(0, only32.steamLaunchOption(0, "public"))
        assertEquals(0, only32.steamLaunchOption(1, "public"))
    }

    @Test
    fun onlyAuxiliaryEntriesFallBackToTheLowestEligible() {
        val list = listOf(
            entry(1, "game.sh", os = EnumSet.of(OS.linux)),
            entry(5, "setup.exe", type = "config"),
            entry(3, "settings.exe", type = "config"),
            entry(7, "vr.exe", type = "vr"),
        )
        assertEquals(3, list.steamLaunchOption(1, "public"))
    }

    @Test
    fun nothingEligibleLeavesThePickUnchanged() {
        val list = listOf(entry(0, "game.exe", betaKey = "beta"), entry(1, "game.sh", os = EnumSet.of(OS.linux)))
        assertEquals(0, list.steamLaunchOption(0, "public"))
        assertNull(list.steamLaunchOption(null, "public"))
        assertNull(emptyList<LaunchInfo>().steamLaunchOption(null, "public"))
    }
}
