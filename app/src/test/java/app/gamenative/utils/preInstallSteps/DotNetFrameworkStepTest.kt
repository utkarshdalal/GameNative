package app.gamenative.utils.preInstallSteps

import app.gamenative.data.GameSource
import app.gamenative.enums.Marker
import app.gamenative.utils.DotNetFramework40Step
import app.gamenative.utils.DotNetFrameworkStep
import app.gamenative.utils.MarkerUtils
import app.gamenative.utils.PeVersionReader
import app.gamenative.utils.SyntheticPe
import com.winlator.container.Container
import com.winlator.core.WineRegistryEditor
import io.mockk.every
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.io.path.createTempDirectory

@RunWith(RobolectricTestRunner::class)
class DotNetFrameworkStepTest {
    private lateinit var container: Container
    private lateinit var root: File
    private lateinit var gameDir: File
    private lateinit var wine: File

    /** Assetto Corsa's `_CommonRedist\DotNet\4.7\installscript.vdf`: a no-op block for Windows XP, then the real one. */
    private val vdf = """
        "InstallScript"
        {
            "Run Process"
            {
                "4.7.2"
                {
                    "HasRunKey"		"HKEY_LOCAL_MACHINE\\Software\\Valve\\Steam\\Apps\\CommonRedist\\.NET\\4.7.2"
                    "process 1"		"%INSTALLDIR%\\_CommonRedist\\DotNet\\4.7\\noop.cmd"
                    "NoCleanUp"		"1"
                    "Requirement_OS"
                    {
                        "OSType"		"Windows XP"
                    }
                }
                "4.7.2"
                {
                    "HasRunKey"		"HKEY_LOCAL_MACHINE\\Software\\Valve\\Steam\\Apps\\CommonRedist\\.NET\\4.7.2"
                    "process 1"		"%INSTALLDIR%\\_CommonRedist\\DotNet\\4.7\\Microsoft .NET Framework 4.7.2.cmd"
                    "NoCleanUp"		"1"
                }
            }
        }
    """.trimIndent()

    @Before
    fun setUp() {
        root = createTempDirectory(prefix = "dotnet-step").toFile()
        gameDir = File(root, "game").apply { mkdirs() }
        wine = File(root, "home/.wine").apply { mkdirs() }
        File(wine, "system.reg").writeText("WINE REGISTRY Version 2\n\n")
        File(wine, "user.reg").writeText("WINE REGISTRY Version 2\n\n")
        container = mockk(relaxed = true)
        every { container.rootDir } returns wine.parentFile
        every { container.drives } returns "A:${gameDir.absolutePath}"
        every { container.getExtra(DotNetFrameworkStep.ENABLED_EXTRA) } returns "true"
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun shipRedist() {
        val dir = File(gameDir, "_CommonRedist/DotNet/4.7").apply { mkdirs() }
        File(dir, "installscript.vdf").writeText(vdf)
        File(dir, "noop.cmd").writeText("@echo off\r\n")
        File(dir, "Microsoft .NET Framework 4.7.2.cmd").writeText("@ECHO OFF\r\n")
    }

    private fun userValue(key: String, name: String): String? =
        WineRegistryEditor(File(wine, "user.reg")).use { it.getStringValue(key, name) }

    @Test
    fun theStepIsTheWindowsBlockOfTheNetRedist() {
        shipRedist()

        val step = DotNetFrameworkStep.installerStep(gameDir)!!

        assertEquals("A:\\_CommonRedist\\DotNet\\4.7\\Microsoft .NET Framework 4.7.2.cmd", step.path)
        assertNull(step.command)
    }

    @Test
    fun noNetRedistMeansNoStep() {
        assertNull(DotNetFrameworkStep.installerStep(gameDir))
    }

    @Test
    fun onlyAnOptedInSteamContainerWithoutTheMarkerGetsIt() {
        assertTrue(DotNetFrameworkStep.appliesTo(container, GameSource.STEAM, gameDir.absolutePath))
        assertFalse(DotNetFrameworkStep.appliesTo(container, GameSource.GOG, gameDir.absolutePath))

        MarkerUtils.addMarker(gameDir.absolutePath, Marker.DOTNET_FRAMEWORK_RUN)
        assertFalse(DotNetFrameworkStep.appliesTo(container, GameSource.STEAM, gameDir.absolutePath))

        every { container.getExtra(DotNetFrameworkStep.ENABLED_EXTRA) } returns ""
        MarkerUtils.removeMarker(gameDir.absolutePath, Marker.DOTNET_FRAMEWORK_RUN)
        assertFalse(DotNetFrameworkStep.appliesTo(container, GameSource.STEAM, gameDir.absolutePath))
    }

    @Test
    fun aFailedInstallLeavesThePrefixAsItWas() {
        val userReg = File(wine, "user.reg").readText()
        DotNetFrameworkStep.beforeRun(container)
        assertEquals("win7", userValue("Software\\Wine", "Version"))

        File(wine, "drive_c/windows/Microsoft.NET/Framework").mkdirs()
        File(wine, "drive_c/windows/syswow64").mkdirs()
        File(wine, "drive_c/windows/syswow64/mscoree.dll").writeText("MZ")
        DotNetFrameworkStep.afterRun(container)

        assertEquals(userReg, File(wine, "user.reg").readText())
        assertFalse(File(wine, "drive_c/windows/Microsoft.NET").exists())
        assertFalse(File(wine, "drive_c/windows/syswow64/mscoree.dll").exists())
        assertFalse(File(wine, ".dotnet_framework_rollback").exists())
        assertFalse(DotNetFrameworkStep.isInstalled(wine))
    }

    @Test
    fun aVerifiedInstallSetsMscoreeNativeAndRestoresTheWindowsVersion() {
        DotNetFrameworkStep.beforeRun(container)

        WineRegistryEditor(File(wine, "system.reg")).use { editor ->
            editor.setCreateKeyIfNotExist(true)
            editor.setDwordValue("Software\\Microsoft\\NET Framework Setup\\NDP\\v4\\Full", "Release", 461814)
        }
        for (dir in listOf("system32", "syswow64")) {
            File(wine, "drive_c/windows/$dir").mkdirs()
            File(wine, "drive_c/windows/$dir/mscoree.dll").writeText("MZ")
        }
        DotNetFrameworkStep.afterRun(container)

        assertTrue(DotNetFrameworkStep.isInstalled(wine))
        assertEquals("native", userValue("Software\\Wine\\DllOverrides", "mscoree"))
        assertNull(userValue("Software\\Wine", "Version"))
        assertNull(userValue("Software\\Wine\\DllOverrides", "fusion"))
        assertNull(userValue("Software\\Wine\\DllOverrides", "ngen.exe"))
        assertFalse(File(wine, ".dotnet_framework_rollback").exists())
    }

    @Test
    fun wineMonoMscoreeIsNotAnInstall() {
        DotNetFrameworkStep.beforeRun(container)
        WineRegistryEditor(File(wine, "system.reg")).use { editor ->
            editor.setCreateKeyIfNotExist(true)
            editor.setDwordValue("Software\\Microsoft\\NET Framework Setup\\NDP\\v4\\Full", "Release", 461814)
        }
        for (dir in listOf("system32", "syswow64")) {
            File(wine, "drive_c/windows/$dir").mkdirs()
            File(wine, "drive_c/windows/$dir/mscoree.dll").writeText("MZ WINE_MONO_OVERRIDES")
        }
        DotNetFrameworkStep.afterRun(container)

        assertFalse(DotNetFrameworkStep.isInstalled(wine))
        assertNull(userValue("Software\\Wine\\DllOverrides", "mscoree"))
    }

    @Test
    fun theFourZeroInstallerRunsFirstAndOnlyWhileTheGameInstallerIsPending() {
        shipRedist()
        val path = gameDir.absolutePath

        assertTrue(DotNetFramework40Step.appliesTo(container, GameSource.STEAM, path))

        MarkerUtils.addMarker(path, Marker.DOTNET_FRAMEWORK_40_RUN)
        assertFalse(DotNetFramework40Step.appliesTo(container, GameSource.STEAM, path))
        assertTrue(DotNetFrameworkStep.appliesTo(container, GameSource.STEAM, path))

        MarkerUtils.removeMarker(path, Marker.DOTNET_FRAMEWORK_40_RUN)
        MarkerUtils.addMarker(path, Marker.DOTNET_FRAMEWORK_RUN)
        assertFalse(DotNetFramework40Step.appliesTo(container, GameSource.STEAM, path))
    }

    @Test
    fun theFourZeroInstallerRunsUnderWindowsXpAndLeavesMscoreeNative() {
        File(wine, "drive_c/ProgramData").mkdirs()
        DotNetFramework40Step.installer(container).writeText("MZ")
        DotNetFramework40Step.beforeRun(container)
        assertEquals("winxp64", userValue("Software\\Wine", "Version"))
        assertEquals("builtin", userValue("Software\\Wine\\DllOverrides", "fusion"))
        assertEquals("builtin", userValue("Software\\Wine\\DllOverrides", "ngen.exe"))

        for (dir in listOf("system32", "syswow64")) {
            File(wine, "drive_c/windows/$dir").mkdirs()
            File(wine, "drive_c/windows/$dir/mscoree.dll").writeText("MZ")
        }
        DotNetFramework40Step.afterRun(container)

        assertFalse(DotNetFramework40Step.installer(container).exists())
        assertEquals("native", userValue("Software\\Wine\\DllOverrides", "mscoree"))
        assertTrue(File(wine, ".dotnet_framework_rollback").isDirectory)
    }

    @Test
    fun anUnfinishedInstallIsRolledBackAndNotRetried() {
        val userReg = File(wine, "user.reg").readText()
        File(wine, "drive_c/ProgramData").mkdirs()
        DotNetFramework40Step.installer(container).writeText("MZ")
        DotNetFramework40Step.beforeRun(container)
        File(wine, "drive_c/0123456789abcdef0123").mkdirs()
        File(wine, "drive_c/0123456789abcdef0123/Setup.exe").writeText("MZ")
        File(wine, "drive_c/windows/Microsoft.NET/Framework").mkdirs()

        DotNetFrameworkStep.abandon(container, "test")

        assertEquals(userReg, File(wine, "user.reg").readText())
        assertFalse(File(wine, "drive_c/windows/Microsoft.NET").exists())
        assertFalse(File(wine, "drive_c/0123456789abcdef0123").exists())
        assertFalse(DotNetFramework40Step.installer(container).exists())
        assertFalse(File(wine, ".dotnet_framework_rollback").exists())
        assertTrue(MarkerUtils.hasMarker(gameDir.absolutePath, Marker.DOTNET_FRAMEWORK_40_RUN))
        assertTrue(MarkerUtils.hasMarker(gameDir.absolutePath, Marker.DOTNET_FRAMEWORK_RUN))
    }

    @Test
    fun anInstalledFrameworkKeepsItsOptimizationServiceOff() {
        val service = "System\\ControlSet001\\Services\\clr_optimization_v4.0.30319_32"
        WineRegistryEditor(File(wine, "system.reg")).use { editor ->
            editor.setCreateKeyIfNotExist(true)
            editor.setDwordValue("Software\\Microsoft\\NET Framework Setup\\NDP\\v4\\Full", "Release", 461814)
            editor.setDwordValue(service, "Start", 2)
        }
        WineRegistryEditor(File(wine, "user.reg")).use { editor ->
            editor.setCreateKeyIfNotExist(true)
            editor.setStringValue("Software\\Wine\\DllOverrides", "mscoree", "native")
        }

        DotNetFrameworkStep.onLaunch(container)

        assertEquals(4, WineRegistryEditor(File(wine, "system.reg")).use { it.getDwordValue(service, "Start") })
    }

    private fun pe(machine: Int, clrFlags: Int?) = PeVersionReader.Info(machine, null, emptyMap(), clrFlags = clrFlags)

    @Test
    fun aThirtyTwoBitOnlyDotNetLauncherDoesNotNeedThe64BitRuntime() {
        val launcher = pe(PeVersionReader.MACHINE_I386, 0x3)
        val nativeGame = pe(PeVersionReader.MACHINE_AMD64, null)

        assertFalse(DotNetFrameworkStep.needs64BitRuntime(listOf(launcher)))
        assertFalse(DotNetFrameworkStep.needs64BitRuntime(listOf(launcher, nativeGame)))
        assertFalse(DotNetFrameworkStep.needs64BitRuntime(listOf(pe(PeVersionReader.MACHINE_I386, 0x20003))))
        assertFalse(DotNetFrameworkStep.needs64BitRuntime(listOf(pe(PeVersionReader.MACHINE_I386, 0x0))))
    }

    @Test
    fun anyCpuOr64BitOrUnreadableOrNativeOnlyKeepsThe64BitRuntime() {
        val launcher = pe(PeVersionReader.MACHINE_I386, 0x3)

        assertTrue(DotNetFrameworkStep.needs64BitRuntime(listOf(pe(PeVersionReader.MACHINE_I386, 0x1))))
        assertTrue(DotNetFrameworkStep.needs64BitRuntime(listOf(pe(PeVersionReader.MACHINE_AMD64, 0x1))))
        assertTrue(DotNetFrameworkStep.needs64BitRuntime(listOf(launcher, pe(PeVersionReader.MACHINE_I386, 0x1))))
        assertTrue(DotNetFrameworkStep.needs64BitRuntime(listOf(launcher, null)))
        assertTrue(DotNetFrameworkStep.needs64BitRuntime(listOf(pe(PeVersionReader.MACHINE_AMD64, null))))
        assertTrue(DotNetFrameworkStep.needs64BitRuntime(emptyList()))
    }

    private fun installedFramework() {
        for (path in listOf(
            "drive_c/windows/Microsoft.NET/Framework/v4.0.30319/mscoreei.dll",
            "drive_c/windows/Microsoft.NET/Framework64/v4.0.30319/mscoreei.dll",
            "drive_c/windows/Microsoft.NET/Framework/v4.0.30319/SetupCache/v4.7.03062/Setup.exe",
            "drive_c/windows/Microsoft.NET/Framework64/v4.0.30319/SetupCache/v4.7.03062/Setup.exe",
            "drive_c/windows/Microsoft.NET/assembly/GAC_32/mscorlib/mscorlib.dll",
            "drive_c/windows/Microsoft.NET/assembly/GAC_64/mscorlib/mscorlib.dll",
            "drive_c/windows/Microsoft.NET/assembly/GAC_MSIL/System/System.dll",
            "drive_c/windows/assembly/NativeImages_v4.0.30319_32/mscorlib/mscorlib.ni.dll",
            "drive_c/windows/assembly/NativeImages_v4.0.30319_64/mscorlib/mscorlib.ni.dll",
            "drive_c/windows/assembly/GAC_MSIL/old/old.dll",
            "drive_c/windows/system32/mscoree.dll",
            "drive_c/windows/syswow64/mscoree.dll",
        )) {
            File(wine, path).apply { parentFile!!.mkdirs() }.writeText("MZ")
        }
    }

    private fun relative(files: List<File>) = files.map { it.relativeTo(wine).path }.toSet()

    @Test
    fun aThirtyTwoBitTrimRemovesNativeImagesAndThe64BitRuntimeOnly() {
        installedFramework()

        assertEquals(
            setOf(
                "drive_c/windows/assembly/NativeImages_v4.0.30319_32",
                "drive_c/windows/assembly/NativeImages_v4.0.30319_64",
                "drive_c/windows/Microsoft.NET/Framework/v4.0.30319/SetupCache",
                "drive_c/windows/Microsoft.NET/Framework64",
                "drive_c/windows/Microsoft.NET/assembly/GAC_64",
            ),
            relative(DotNetFrameworkStep.trimPaths(wine, keep64BitRuntime = false)),
        )
    }

    @Test
    fun keepingThe64BitRuntimeRemovesOnlyNativeImagesAndSetupCaches() {
        installedFramework()

        assertEquals(
            setOf(
                "drive_c/windows/assembly/NativeImages_v4.0.30319_32",
                "drive_c/windows/assembly/NativeImages_v4.0.30319_64",
                "drive_c/windows/Microsoft.NET/Framework/v4.0.30319/SetupCache",
                "drive_c/windows/Microsoft.NET/Framework64/v4.0.30319/SetupCache",
            ),
            relative(DotNetFrameworkStep.trimPaths(wine, keep64BitRuntime = true)),
        )
    }

    @Test
    fun everyTrimmedPathIsInTheRollbackCopy() {
        installedFramework()

        for (path in relative(DotNetFrameworkStep.trimPaths(wine, keep64BitRuntime = false))) {
            assertTrue(path, DotNetFrameworkStep.ROLLBACK_PATHS.any { path == it || path.startsWith("$it/") })
        }
    }

    @Test
    fun aVerifiedInstallOfA32BitLauncherKeepsOnlyThe32BitRuntime() {
        File(gameDir, "Launcher.exe").writeBytes(SyntheticPe.build(PeVersionReader.MACHINE_I386, clrFlags = 0x3))
        every { container.executablePath } returns "Launcher.exe"
        DotNetFrameworkStep.beforeRun(container)
        WineRegistryEditor(File(wine, "system.reg")).use { editor ->
            editor.setCreateKeyIfNotExist(true)
            editor.setDwordValue("Software\\Microsoft\\NET Framework Setup\\NDP\\v4\\Full", "Release", 461814)
        }
        installedFramework()

        DotNetFrameworkStep.afterRun(container)

        assertTrue(DotNetFrameworkStep.isInstalled(wine))
        assertTrue(File(wine, "drive_c/windows/Microsoft.NET/Framework/v4.0.30319/mscoreei.dll").isFile)
        assertTrue(File(wine, "drive_c/windows/Microsoft.NET/assembly/GAC_32").isDirectory)
        assertTrue(File(wine, "drive_c/windows/Microsoft.NET/assembly/GAC_MSIL").isDirectory)
        assertTrue(File(wine, "drive_c/windows/system32/mscoree.dll").isFile)
        assertTrue(File(wine, "drive_c/windows/syswow64/mscoree.dll").isFile)
        assertFalse(File(wine, "drive_c/windows/Microsoft.NET/Framework64").exists())
        assertFalse(File(wine, "drive_c/windows/Microsoft.NET/assembly/GAC_64").exists())
        assertFalse(File(wine, "drive_c/windows/assembly/NativeImages_v4.0.30319_32").exists())
        assertTrue(File(wine, "drive_c/windows/assembly/GAC_MSIL").isDirectory)
    }
}
