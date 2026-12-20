package app.gamenative.gamefixes

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.winlator.container.Container
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PrefixIniKeyFixTest {

    private lateinit var context: Context
    private lateinit var tempDir: File
    private lateinit var container: Container
    private val relativePath = "users/xuser/Documents/My Games/Game/Config.ini"
    private val target get() = File(tempDir, ".wine/drive_c/$relativePath")

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = Files.createTempDirectory("prefix_ini_key_fix_test_").toFile()
        container = mockk(relaxed = true)
        every { container.rootDir } returns tempDir
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun apply(): Boolean =
        PrefixIniKeyFix(relativePath, "DISPLAY", mapOf("renderer_type" to "DirectX12"))
            .apply(context, "2694490", tempDir.absolutePath, "A:\\", container)

    @Test
    fun apply_createsFile_whenMissing() {
        assertTrue(apply())
        assertEquals("[DISPLAY]\nrenderer_type=DirectX12\n", target.readText(StandardCharsets.UTF_8))
    }

    @Test
    fun apply_fillsEmptyFile() {
        target.parentFile?.mkdirs()
        target.writeText("")
        assertTrue(apply())
        assertEquals("[DISPLAY]\nrenderer_type=DirectX12\n", target.readText(StandardCharsets.UTF_8))
    }

    @Test
    fun apply_replacesKeyInSection_andKeepsOtherLines() {
        target.parentFile?.mkdirs()
        target.writeText("[DISPLAY]\r\nvsync=false\r\nrenderer_type=Vulkan\r\n[SOUND]\r\nrenderer_type=keep\r\n")
        assertTrue(apply())
        assertEquals(
            "[DISPLAY]\r\nvsync=false\r\nrenderer_type=DirectX12\r\n[SOUND]\r\nrenderer_type=keep\r\n",
            target.readText(StandardCharsets.UTF_8),
        )
    }

    @Test
    fun apply_addsKeyUnderExistingSection() {
        target.parentFile?.mkdirs()
        target.writeText("[GENERAL]\nlanguage=en\n[DISPLAY]\nvsync=false\n[SOUND]\nvolume=1\n")
        assertTrue(apply())
        assertEquals(
            "[GENERAL]\nlanguage=en\n[DISPLAY]\nrenderer_type=DirectX12\nvsync=false\n[SOUND]\nvolume=1\n",
            target.readText(StandardCharsets.UTF_8),
        )
    }

    @Test
    fun apply_addsSection_whenFileHasOtherSectionsOnly() {
        target.parentFile?.mkdirs()
        target.writeText("[SOUND]\nvolume=1\n")
        assertTrue(apply())
        assertEquals("[SOUND]\nvolume=1\n\n[DISPLAY]\nrenderer_type=DirectX12\n", target.readText(StandardCharsets.UTF_8))
    }

    @Test
    fun apply_returnsFalse_whenValueAlreadySet() {
        target.parentFile?.mkdirs()
        target.writeText("[DISPLAY]\nrenderer_type=DirectX12\nvsync=false\n")
        val before = target.lastModified()
        assertFalse(apply())
        assertEquals(before, target.lastModified())
    }

    @Test
    fun apply_keepsUtf16Encoding() {
        target.parentFile?.mkdirs()
        val bom = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
        target.writeBytes(bom + "[DISPLAY]\r\nrenderer_type=Vulkan\r\n".toByteArray(StandardCharsets.UTF_16LE))
        assertTrue(apply())
        assertArrayEquals(
            bom + "[DISPLAY]\r\nrenderer_type=DirectX12\r\n".toByteArray(StandardCharsets.UTF_16LE),
            target.readBytes(),
        )
    }
}
