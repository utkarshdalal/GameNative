package com.winlator.xenvironment.components

import com.winlator.core.envvars.EnvVars
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LinuxFexHybridTest {

    @get:Rule val tmp = TemporaryFolder()

    private val files = File("/data/data/app.gamenative/files")
    private val nativeDir = "/data/app/~~x==/app.gamenative-y==/lib/arm64"
    private val commit = "0123456789"
    private val layout = LinuxFexHybrid.layout(files, File(nativeDir), commit)
    private val root = "/data/data/app.gamenative/files/linuxfex-hybrid"
    private val wine = "$root/wine-$commit"
    private val proton = File("/data/data/app.gamenative/files/imagefs/opt/proton-11.0-2-arm64ec-1124")
    private val x11 = "/data/data/app.gamenative/files/imagefs/tmp/.X11-unix/X0"
    private val prefix = "/data/data/app.gamenative/files/imagefs/home/xuser/.wine"
    private val fex = "/system/bin/linker64 $root/fex-bionic/FEX"

    private fun launchEnv() = EnvVars(
        "LD_PRELOAD=/i/usr/lib/libandroid-sysvshm.so:$nativeDir/libevshim.so LD_LIBRARY_PATH=/i/usr/lib:/system/lib64 " +
            "HOME=/i/home/xuser TMPDIR=/i/usr/tmp DISPLAY=:0 PATH=/i/opt/wine/bin:/i/usr/bin HODLL=libwow64fex.dll " +
            "FEX_TSOENABLED=1 REDIRECT_EXEC__PROC_SELF_EXE=/i/opt/wine/bin/wine WINEDEBUG=+process " +
            "FFP_MARKERS=/steamapps/common/;/dosdevices/a: LINUXFEX_FEX_SYSCALLLOG=1 LINUXFEX_HYBRID_EXES=game.exe;launcher.exe " +
            "LINUXFEX_WINEDLLOVERRIDES=a=n;b=n VK_ICD_FILENAMES=/i/usr/share/vulkan/icd.d/wrapper_icd.aarch64.json " +
            "VK_LAYER_PATH=/i/usr/share/vulkan/implicit_layer.d WRAPPER_VK_VERSION=1.3.0 " +
            "WINEESYNC=1 WINEFSYNC=1",
    )

    private fun envOf(list: String): Map<String, String> =
        list.split(';').associate { it.substringBefore('=') to it.substringAfter('=') }

    @Test
    fun `the x86-64 wine is named by the first ten characters of the proton build commit`() {
        val dir = tmp.newFolder("commit")
        assertNull(LinuxFexHybrid.wineCommit(dir))
        val file = File(dir, LinuxFexHybrid.WINE_COMMIT_FILE).apply { parentFile!!.mkdirs() }
        file.writeText("  0123456789ABCDEF0123\n")
        assertEquals(commit, LinuxFexHybrid.wineCommit(dir))
        file.writeText("012345678\n")
        assertNull(LinuxFexHybrid.wineCommit(dir))
        file.writeText("not-a-commit\n")
        assertNull(LinuxFexHybrid.wineCommit(dir))
        assertEquals("x64-guest-wine-$commit.tzst", LinuxFexHybrid.wineArchive(commit))
        assertEquals("$root/wine-$commit", LinuxFexHybrid.wineDir(files, commit).path)
        assertEquals("$root/.runtime-x64-guest-runtime-20261201.tzst", LinuxFexHybrid.runtimeMarker(files).path)
    }

    @Test
    fun `a proton without a build commit or process routing is not supported`() {
        val dir = tmp.newFolder("supported")
        File(dir, "lib/wine/aarch64-unix").mkdirs()
        File(dir, "lib/wine/aarch64-unix/ntdll.so").writeBytes("WINE_HYBRID_X64_LOADER".toByteArray())
        assertFalse(LinuxFexHybrid.isSupportedProton(dir))
        File(dir, LinuxFexHybrid.WINE_COMMIT_FILE).apply { parentFile!!.mkdirs() }.writeText("$commit\n")
        assertTrue(LinuxFexHybrid.isSupportedProton(dir))
        File(dir, "lib/wine/aarch64-unix/ntdll.so").writeBytes(ByteArray(16))
        assertFalse(LinuxFexHybrid.isSupportedProton(dir))
    }

    @Test
    fun `default selection is the game directory under the drive and the Steam library path`() {
        assertEquals(
            "A:\\;C:\\Program Files (x86)\\Steam\\steamapps\\common\\Tropics\\",
            LinuxFexHybrid.defaultExes("A", "/storage/emulated/0/CustomGames/Tropics"),
        )
        assertEquals("", LinuxFexHybrid.defaultExes("A", ""))
    }

    @Test
    fun `x86-64 loader starts the parent helper, FEX through the system linker and wine64`() {
        assertEquals(
            "/system/bin/linker64 $root/fex-bionic/gnparent 1 $fex $wine/lib/wine/x86_64-unix/wine64",
            LinuxFexHybrid.x64Loader(layout),
        )
        assertEquals("$root/fex-bionic/FEXServer", layout.fexServer.path)
        assertEquals("/system/bin/linker64 ${proton.path}/bin/wine", LinuxFexHybrid.nativeLoader(proton))
    }

    @Test
    fun `the bionic Vulkan settings move to the host side and the guest has no driver`() {
        val env = LinuxFexHybrid.x64Changes(layout, x11, prefix, launchEnv())
        assertEquals("/i/usr/share/vulkan/icd.d/wrapper_icd.aarch64.json", env.get("WINE_HYBRID_HOST_VK_ICD_FILENAMES"))
        assertEquals("/i/usr/lib:/system/lib64", env.get("WINE_HYBRID_HOST_LD_LIBRARY_PATH"))
        assertEquals("1.3.0", env.get("WINE_HYBRID_HOST_WRAPPER_VK_VERSION"))
        assertEquals("", env.get("VK_ICD_FILENAMES"))
        assertEquals("/dev/null", env.get("VK_DRIVER_FILES"))
        assertEquals("$root/native-vk/guest", env.get("LD_LIBRARY_PATH"))
        assertEquals("$root/native-vk", env.get("FEX_THUNKHOSTLIBS"))
        assertEquals("", env.get("WRAPPER_VK_VERSION"))
    }

    @Test
    fun `the session socket is the image's own unless gamescope names one`() {
        val imagefs = "/data/data/app.gamenative/files/imagefs"
        assertEquals(x11, LinuxFexHybrid.sessionX11Socket(launchEnv(), imagefs))

        val gamescope = "$imagefs/usr/tmp/.X11-unix/X0"
        val env = launchEnv()
        env.put(LinuxFexHybrid.GAMESCOPE_X11_DISPLAY, gamescope)
        assertEquals(gamescope, LinuxFexHybrid.sessionX11Socket(env, imagefs))
    }

    @Test
    fun `a gamescope session gives the x86-64 processes its Xwayland socket`() {
        val imagefs = "/data/data/app.gamenative/files/imagefs"
        val gamescope = "$imagefs/usr/tmp/.X11-unix/X0"
        val env = launchEnv()
        env.put(LinuxFexHybrid.GAMESCOPE_X11_DISPLAY, gamescope)
        LinuxFexHybrid.apply(env, layout, proton, LinuxFexHybrid.sessionX11Socket(env, imagefs), prefix, "A:\\")

        assertEquals(gamescope, envOf(env.get("WINE_HYBRID_X64_ENV"))["DISPLAY"])
        assertEquals(":0", envOf(env.get("WINE_HYBRID_NATIVE_ENV"))["DISPLAY"])
    }

    @Test
    fun `a gamescope session that sets no DISPLAY keeps the socket for both sides`() {
        val imagefs = "/data/data/app.gamenative/files/imagefs"
        val gamescope = "$imagefs/usr/tmp/.X11-unix/X0"
        val env = launchEnv()
        env.remove("DISPLAY")
        env.put(LinuxFexHybrid.GAMESCOPE_X11_DISPLAY, gamescope)
        LinuxFexHybrid.apply(env, layout, proton, LinuxFexHybrid.sessionX11Socket(env, imagefs), prefix, "A:\\")

        assertEquals(gamescope, envOf(env.get("WINE_HYBRID_X64_ENV"))["DISPLAY"])
        assertEquals(gamescope, envOf(env.get("WINE_HYBRID_NATIVE_ENV"))["DISPLAY"])
    }

    @Test
    fun `a gamescope session passes the wayland socket to the x86-64 side by path`() {
        val runDir = tmp.newFolder("xdg-run")
        val env = launchEnv()
        env.put("XDG_RUNTIME_DIR", runDir.path)
        env.put(LinuxFexHybrid.GAMESCOPE_X11_DISPLAY, "$runDir/.X11-unix/X0")
        LinuxFexHybrid.apply(env, layout, proton, x11, prefix, "A:\\")

        val socket = File(runDir, LinuxFexHybrid.GAMESCOPE_WAYLAND_DISPLAY).path
        assertEquals(socket, envOf(env.get("WINE_HYBRID_X64_ENV"))["WAYLAND_DISPLAY"])
        assertEquals(LinuxFexHybrid.GAMESCOPE_WAYLAND_DISPLAY, envOf(env.get("WINE_HYBRID_NATIVE_ENV"))["WAYLAND_DISPLAY"])
        assertEquals(runDir.path, envOf(env.get("WINE_HYBRID_NATIVE_ENV"))["XDG_RUNTIME_DIR"])
    }

    @Test
    fun `no gamescope session leaves WAYLAND_DISPLAY unchanged`() {
        val runDir = tmp.newFolder("xdg-run-empty")
        val env = launchEnv()
        env.put("XDG_RUNTIME_DIR", runDir.path)
        LinuxFexHybrid.apply(env, layout, proton, x11, prefix, "A:\\")

        assertFalse(envOf(env.get("WINE_HYBRID_X64_ENV")).containsKey("WAYLAND_DISPLAY"))
    }

    @Test
    fun `routing variables are added and the launch environment is kept`() {
        val env = launchEnv()
        val skipped = LinuxFexHybrid.apply(env, layout, proton, x11, prefix, "A:\\")

        assertEquals("/i/usr/lib/libandroid-sysvshm.so:$nativeDir/libevshim.so", env.get("LD_PRELOAD"))
        assertEquals(":0", env.get("DISPLAY"))
        assertEquals("1", env.get("PROTON_NO_NTSYNC"))
        assertEquals("0", env.get("WINEESYNC"))
        assertEquals("0", env.get("WINEFSYNC"))
        assertEquals("A:\\", env.get("WINE_HYBRID_X64_EXES"))
        assertEquals(LinuxFexHybrid.NATIVE_EXES, env.get("WINE_HYBRID_NATIVE_EXES"))
        assertEquals(listOf("WINEDLLOVERRIDES"), skipped)

        val x64 = envOf(env.get("WINE_HYBRID_X64_ENV"))
        for (name in listOf("LD_PRELOAD", "HODLL", "FEX_TSOENABLED", "REDIRECT_EXEC__PROC_SELF_EXE", "VK_LAYER_PATH", "WRAPPER_VK_VERSION")) {
            assertEquals(name, "", x64[name])
        }
        assertEquals("$root/home", x64["HOME"])
        assertEquals("$root/run", x64["TMPDIR"])
        assertEquals("/i/usr/tmp/ntsync_userspace.shm", x64["NTSYNC_SHM"])
        assertEquals("$wine/bin:/usr/bin:/bin", x64["PATH"])
        assertEquals("$root/rootfs", x64["FEX_ROOTFS"])
        assertEquals("1", x64["FEX_HIGHVAWINDOW"])
        assertEquals("1", x64["FEX_NEEDSSECCOMP"])
        assertEquals("1", x64["FEX_PROCHIDEPIDFILTER"])
        assertEquals(fex, x64["FEX_EXECPREFIX"])
        assertEquals("wow64", x64["WINEARCH"])
        assertEquals(prefix, x64["WINEPREFIX"])
        assertEquals(x11, x64["DISPLAY"])
        assertEquals("1", x64["FEX_SYSCALLLOG"])
        assertEquals("", x64["VK_ICD_FILENAMES"])
        assertEquals("shell", x64["WINE_HYBRID_DESKTOP"])
        assertEquals("xuser", x64["USER"])
        assertEquals("xuser", x64["LOGNAME"])
        assertFalse(x64.containsKey("HYBRID_EXES"))
        assertFalse(x64.containsKey("FFP_MARKERS"))
        assertFalse(x64.containsKey("WINEDLLOVERRIDES"))
        assertFalse(x64.containsKey("WINEDEBUG"))

        val native = envOf(env.get("WINE_HYBRID_NATIVE_ENV"))
        assertEquals(x64.keys, native.keys)
        assertEquals("/i/usr/lib/libandroid-sysvshm.so:$nativeDir/libevshim.so", native["LD_PRELOAD"])
        assertEquals("libwow64fex.dll", native["HODLL"])
        assertEquals("1", native["FEX_TSOENABLED"])
        assertEquals("/i/home/xuser", native["HOME"])
        assertEquals(":0", native["DISPLAY"])
        assertEquals("", native["FEX_ROOTFS"])
        assertEquals("", native["WINEARCH"])
        assertEquals("", native["FEX_SYSCALLLOG"])
        assertEquals("/i/usr/share/vulkan/icd.d/wrapper_icd.aarch64.json", native["VK_ICD_FILENAMES"])
        assertEquals("/i/usr/share/vulkan/implicit_layer.d", native["VK_LAYER_PATH"])
        assertEquals("", native["WINE_HYBRID_DESKTOP"])
        assertEquals("", native["NTSYNC_SHM"])
    }

    @Test
    fun `in-process sync stays on when the x86-64 wine can join the server's region`() {
        val hybridLayout = LinuxFexHybrid.layout(tmp.newFolder("files"), File(nativeDir), commit)
        val ntdll = LinuxFexHybrid.x64Ntdll(hybridLayout)
        ntdll.parentFile!!.mkdirs()
        ntdll.writeBytes(ByteArray(70000))
        val old = launchEnv()
        LinuxFexHybrid.apply(old, hybridLayout, proton, x11, prefix, "A:\\")
        assertEquals("1", old.get("PROTON_NO_NTSYNC"))

        ntdll.writeBytes(ByteArray(70000) + "in-process sync: userspace ntsync region attached (%s)".toByteArray())
        val env = launchEnv()
        LinuxFexHybrid.apply(env, hybridLayout, proton, x11, prefix, "A:\\")
        assertFalse(env.has("PROTON_NO_NTSYNC"))
        assertEquals("0", env.get("WINEFSYNC"))
        assertEquals("/i/usr/tmp/ntsync_userspace.shm", envOf(env.get("WINE_HYBRID_X64_ENV"))["NTSYNC_SHM"])

        val off = launchEnv().apply { put("PROTON_NO_NTSYNC", "1") }
        LinuxFexHybrid.apply(off, hybridLayout, proton, x11, prefix, "A:\\")
        assertEquals("1", off.get("PROTON_NO_NTSYNC"))

        val named = EnvVars("TMPDIR=/i/usr/tmp NTSYNC_SHM=/i/shm/region.shm")
        assertEquals("/i/shm/region.shm", LinuxFexHybrid.x64Changes(hybridLayout, x11, prefix, named).get("NTSYNC_SHM"))
        assertFalse(LinuxFexHybrid.x64Changes(hybridLayout, x11, prefix, EnvVars("HOME=/i/home/xuser")).has("NTSYNC_SHM"))
    }

    @Test
    fun `fexserver gets the complete x86-64 environment`() {
        val env = LinuxFexHybrid.x64Env(launchEnv(), layout, x11, prefix)
        assertFalse(env.has("LD_PRELOAD"))
        assertFalse(env.has("FEX_TSOENABLED"))
        assertEquals("$root/rootfs", env.get("FEX_ROOTFS"))
        assertEquals("$root/home", env.get("HOME"))
        assertEquals("+process", env.get("WINEDEBUG"))
    }

    @Test
    fun `complete anti-cheat runtimes reach both sides and a container value is kept`() {
        val filesDir = tmp.newFolder("acfiles")
        val eac = LinuxFexHybrid.acRuntimeDir(filesDir, LinuxFexHybrid.EAC_RUNTIME_APP_ID)
        val battleye = LinuxFexHybrid.acRuntimeDir(filesDir, LinuxFexHybrid.BATTLEYE_RUNTIME_APP_ID)
        File(eac, "v2/lib64").mkdirs()
        File(eac, ".DepotDownloader").mkdirs()
        File(battleye, "runtime/v1/lib64/wine").mkdirs()

        val incomplete = launchEnv()
        LinuxFexHybrid.putAcRuntimes(incomplete, filesDir)
        assertFalse(incomplete.has("PROTON_EAC_RUNTIME"))
        assertFalse(incomplete.has("PROTON_BATTLEYE_RUNTIME"))

        File(eac, LinuxFexHybrid.AC_RUNTIME_COMPLETE).writeText("")
        File(battleye, LinuxFexHybrid.AC_RUNTIME_COMPLETE).writeText("")
        val env = launchEnv()
        LinuxFexHybrid.putAcRuntimes(env, filesDir)
        assertEquals(eac.path, env.get("PROTON_EAC_RUNTIME"))
        assertEquals(File(battleye, "runtime").path, env.get("PROTON_BATTLEYE_RUNTIME"))
        val x64 = LinuxFexHybrid.x64Changes(layout, x11, prefix, env)
        assertFalse(x64.has("PROTON_EAC_RUNTIME"))
        assertFalse(x64.has("PROTON_BATTLEYE_RUNTIME"))

        val container = launchEnv().apply { put("PROTON_EAC_RUNTIME", "/own") }
        LinuxFexHybrid.putAcRuntimes(container, filesDir)
        assertEquals("/own", container.get("PROTON_EAC_RUNTIME"))
    }

    @Test
    fun `a wine without process routing or a missing piece is reported`() {
        val dir = tmp.newFolder("proton")
        File(dir, "lib/wine/aarch64-unix").mkdirs()
        File(dir, "lib/wine/aarch64-unix/ntdll.so").writeBytes(ByteArray(70000) + "WINE_HYBRID_X64_LOADER".toByteArray())
        assertTrue(LinuxFexHybrid.fileContains(LinuxFexHybrid.nativeNtdll(dir), LinuxFexHybrid.NTDLL_MARKER))
        File(dir, "lib/wine/aarch64-unix/ntdll.so").writeBytes(ByteArray(70000))
        assertFalse(LinuxFexHybrid.fileContains(LinuxFexHybrid.nativeNtdll(dir), LinuxFexHybrid.NTDLL_MARKER))
        val hybridLayout = LinuxFexHybrid.layout(tmp.newFolder("files"), tmp.newFolder("lib"), commit)
        val missing = LinuxFexHybrid.missing(hybridLayout, dir, false)
        assertTrue(missing.any { it.endsWith("fex-bionic/gnparent") })
        assertTrue(missing.any { it.endsWith("x86_64-unix/wine64") })
        assertTrue(missing.any { it.endsWith("fex-bionic/FEX") })
        assertTrue(missing.any { it.endsWith("native-vk/winevk-host.so") })
        assertTrue(missing.any { it.endsWith("native-vk/guest/libvulkan.so.1") })
        assertTrue(missing.any { it.contains("no hybrid process routing") })
        assertFalse(missing.any { it.contains("overlay") })
        assertTrue(LinuxFexHybrid.missing(hybridLayout, dir, true).any { it.endsWith("rootfs/usr/lib/x86_64-linux-gnu/libgnoverlay.so (x86-64 overlay for a thin prefix)") })
        LinuxFexHybrid.overlayLib(hybridLayout).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(1)) }
        assertFalse(LinuxFexHybrid.missing(hybridLayout, dir, true).any { it.contains("overlay") })
    }
}
