package com.winlator.core

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.winlator.container.Container
import com.winlator.xenvironment.ImageFs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.io.path.createTempDirectory

@RunWith(RobolectricTestRunner::class)
class WineUtilsTest {
    private lateinit var context: Context
    private lateinit var container: Container
    private lateinit var rootDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        container = mockk(relaxed = true)
        rootDir = createTempDirectory(prefix = "wine-utils-test").toFile()
        File(rootDir, ".wine/dosdevices").mkdirs()
    }

    @After
    fun tearDown() {
        unmockkAll()
        rootDir.deleteRecursively()
    }

    @Test
    fun createDosdevicesSymlinks_usesCanonicalImageFsRootForZDrive() {
        val imageFs = mockk<ImageFs>()
        val nonCanonicalRoot = File(rootDir, "imagefs/../imagefs-real")
        val canonicalRoot = nonCanonicalRoot.absoluteFile.canonicalPath
        val expectedDosdevicesPath = File(rootDir, ".wine/dosdevices").path

        every { container.rootDir } returns rootDir
        every { container.drives } returns "D:/downloads;E:/storage"
        every { container.drivesIterator() } returns emptyList<Array<String>>()

        mockkStatic(ImageFs::class)
        every { ImageFs.find(context) } returns imageFs
        every { imageFs.rootDir } returns nonCanonicalRoot

        mockkStatic(FileUtils::class)
        every { FileUtils.symlink(any<String>(), any<String>()) } just runs

        WineUtils.createDosdevicesSymlinks(context, container)

        verify { FileUtils.symlink("../drive_c", "$expectedDosdevicesPath/c:") }
        verify { FileUtils.symlink(canonicalRoot, "$expectedDosdevicesPath/z:") }
    }

    @Test
    fun usesWineWmDecoders_onlyOnArm64ecProton11AndNewerWithBuiltinDlls() {
        assertEquals(true, WineUtils.usesWineWmDecoders("proton-11.0-3-arm64ec-2", true))
        assertEquals(true, WineUtils.usesWineWmDecoders("proton-12.0-arm64ec", true))
        assertEquals(true, WineUtils.usesWineWmDecoders("proton-11-arm64ec-0", true))
        assertEquals(false, WineUtils.usesWineWmDecoders("proton-10-arm64ec", true))
        assertEquals(false, WineUtils.usesWineWmDecoders("proton-11.0-3-arm64ec-2", false))
        assertEquals(false, WineUtils.usesWineWmDecoders("proton-10.0-4-arm64ec-1", true))
        assertEquals(false, WineUtils.usesWineWmDecoders("proton-9.0-arm64ec", true))
        assertEquals(false, WineUtils.usesWineWmDecoders("proton-11.0-1-x86_64", true))
        assertEquals(false, WineUtils.usesWineWmDecoders("wine-9.2-x86_64", true))
    }

    private fun wmDecoderOverrides(useNative: Boolean, wineDecoders: Boolean): List<String?> {
        val key = "Software\\Wine\\DllOverrides"
        val userReg = File(rootDir, ".wine/user.reg").apply { writeText("REGEDIT4\n") }
        WineRegistryEditor(userReg).use { editor ->
            editor.setCreateKeyIfNotExist(true)
            for (dll in listOf("wmvcore", "wmvdecod", "wmadmod")) editor.setStringValue(key, dll, "native,builtin")
        }

        WineUtils.setWmDecoderDllOverrides(userReg, useNative, wineDecoders)

        return WineRegistryEditor(userReg).use { editor ->
            listOf("wmvcore", "wmvdecod", "wmadmod").map { editor.getStringValue(key, it) }
        }
    }

    @Test
    fun setWmDecoderDllOverrides_servesDecodersFromWineAndKeepsNativeReader() {
        assertEquals(listOf("native,builtin", "builtin", "builtin"), wmDecoderOverrides(useNative = true, wineDecoders = true))
    }

    @Test
    fun setWmDecoderDllOverrides_keepsNativeDecodersWithoutWineDecoders() {
        assertEquals(listOf("native,builtin", "native,builtin", "native,builtin"), wmDecoderOverrides(useNative = true, wineDecoders = false))
    }

    @Test
    fun setWmDecoderDllOverrides_removesDecoderOverridesWhenNotNative() {
        assertEquals(listOf("native,builtin", null, null), wmDecoderOverrides(useNative = false, wineDecoders = true))
    }
}
