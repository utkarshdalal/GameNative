package app.gamenative.data

import app.gamenative.enums.OS
import app.gamenative.enums.OSArch
import java.util.EnumSet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LaunchInfoForBranchTest {
    private fun entry(option: Int, exe: String, betaKey: String = "", os: OS = OS.windows, arch: OSArch = OSArch.Arch64) =
        LaunchInfo(
            executable = exe,
            workingDir = "",
            description = "option $option",
            type = "default",
            configOS = EnumSet.of(os),
            configArch = arch,
            option = option,
            betaKey = betaKey,
        )

    private val hogwarts = listOf(
        entry(0, "Phoenix/Binaries/Win64/HogwartsLegacy.exe", betaKey = "development"),
        entry(9, "HogwartsLegacy.exe", betaKey = "release"),
        entry(13, "HogwartsLegacy.exe"),
    )

    @Test
    fun listWithoutBetaKeysIsReturnedAsIsWithoutLookingUpTheBranch() {
        val list = listOf(
            entry(0, "game32.exe", arch = OSArch.Arch32),
            entry(1, "game.exe", os = OS.linux),
            entry(2, "game64.exe"),
        )
        var asked = false
        val result = list.forBranch { asked = true; "beta" }
        assertSame(list, result)
        assertFalse(asked)
    }

    @Test
    fun publicBranchSkipsBetaOnlyEntries() {
        assertEquals(listOf(13), hogwarts.forBranch { "public" }.map { it.option })
        assertEquals(listOf(13), hogwarts.forBranch { null }.map { it.option })
        assertEquals(listOf(13), hogwarts.forBranch { "" }.map { it.option })
    }

    @Test
    fun installedBetaBranchKeepsItsEntryFirst() {
        assertEquals(listOf(0, 13), hogwarts.forBranch { "development" }.map { it.option })
        assertEquals(listOf(9, 13), hogwarts.forBranch { "release" }.map { it.option })
    }

    @Test
    fun betaKeyListsSeveralBranches() {
        val list = listOf(entry(0, "check.exe", betaKey = "check_monstars, dev_monstars"), entry(1, "game.exe", betaKey = "public"))
        assertEquals(listOf(0), list.forBranch { "dev_monstars" }.map { it.option })
        assertEquals(listOf(0), list.forBranch { "CHECK_MONSTARS" }.map { it.option })
        assertEquals(listOf(1), list.forBranch { "public" }.map { it.option })
    }

    @Test
    fun filterThatLeavesNothingReturnsTheListUnchanged() {
        val list = listOf(entry(0, "a.exe", betaKey = "development"), entry(1, "b.exe", betaKey = "release"))
        assertSame(list, list.forBranch { "public" })
    }

    private val scriptLaunched = listOf(
        entry(0, "Game.exe", betaKey = "legacy"),
        entry(3, "start-Game.bat"),
        entry(4, "start-Game.sh", os = OS.macos),
        entry(5, "start-Game.sh", os = OS.linux),
    )

    @Test
    fun scriptEntryIsUsedWhenNoExeIsOfferedOnTheBranch() {
        assertEquals(listOf(3), scriptLaunched.windowsLaunchEntries { "public" }.map { it.option })
        assertEquals(listOf(3), scriptLaunched.windowsLaunchEntries { null }.map { it.option })
    }

    @Test
    fun exeEntryWinsOverScriptOnItsOwnBranch() {
        assertEquals(listOf(0), scriptLaunched.windowsLaunchEntries { "legacy" }.map { it.option })
    }

    @Test
    fun exeEntriesAreKeptAsBeforeWhenAScriptSitsNextToThem() {
        val list = listOf(entry(0, "launcher.cmd"), entry(1, "game.exe"), entry(2, "tool.exe"))
        assertEquals(listOf(1, 2), list.windowsLaunchEntries { "public" }.map { it.option })
    }

    @Test
    fun nonWindowsFilesAreNeverReturned() {
        val list = listOf(entry(0, "game.sh", os = OS.linux), entry(1, "Game.app", os = OS.macos))
        assertEquals(emptyList<Int>(), list.windowsLaunchEntries { "public" }.map { it.option })
    }

    private val jojo = listOf(
        entry(0, "start_protected_game.exe"),
        entry(1, "ASBR.exe", betaKey = "development, dev-release"),
        entry(2, "ASB.exe", betaKey = "build-review, compat"),
    )

    @Test
    fun exeOfferedOnlyOnADevBranchIsNotStartedOnPublic() {
        val onPublic = jojo.windowsLaunchEntries { "public" }
        assertNull(onPublic.entryFor("ASBR.exe"))
        assertTrue(onPublic.startsOtherExecutable("ASBR.exe"))
    }

    @Test
    fun exeOfferedOnTheInstalledBranchKeepsItsEntry() {
        val onDev = jojo.windowsLaunchEntries { "dev-release" }
        assertEquals(1, onDev.entryFor("ASBR.exe")?.option)
        assertFalse(onDev.startsOtherExecutable("ASBR.exe"))
    }

    @Test
    fun anyEntryOfTheBranchCountsNotOnlyTheFirst() {
        val list = listOf(
            entry(0, "mcclauncher.exe"),
            entry(1, "mcc/binaries/win64/mcc-win64-shipping.exe"),
            entry(2, "mcc/binaries/win64/mcc.exe", betaKey = "dailybuild-main dailybuild-release"),
        ).windowsLaunchEntries { "public" }
        assertEquals(1, list.entryFor("MCC\\Binaries\\Win64\\MCC-Win64-Shipping.exe")?.option)
        assertEquals(0, list.entryFor("/MCCLauncher.EXE")?.option)
        assertFalse(list.startsOtherExecutable("mcc/binaries/win64/mcc-win64-shipping.exe"))
        assertTrue(list.startsOtherExecutable("mcc/binaries/win64/mcc.exe"))
    }

    @Test
    fun emptyExeOrUnknownEntriesAssumeNothing() {
        assertFalse(jojo.startsOtherExecutable(""))
        assertFalse(jojo.startsOtherExecutable(" / "))
        assertNull(jojo.entryFor(""))
        assertFalse(emptyList<LaunchInfo>().startsOtherExecutable("ASBR.exe"))
    }
}
