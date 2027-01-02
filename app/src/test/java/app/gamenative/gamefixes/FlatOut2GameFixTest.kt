package app.gamenative.gamefixes

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.winlator.container.Container
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FlatOut2GameFixTest {
    @get:Rule val temporary = TemporaryFolder()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun restoresThe720pHeight() {
        val gameDir = temporary.newFolder()
        val config = writeConfig(gameDir, height = 1024)

        assertTrue(apply(gameDir, screenSize = "1280x720"))
        assertArrayEquals(body(height = 720), config.readBytes())
    }

    @Test
    fun leavesOtherDesktopSizesAlone() {
        val gameDir = temporary.newFolder()
        val config = writeConfig(gameDir, height = 1024)

        assertFalse(apply(gameDir, screenSize = "1280x1024"))
        assertArrayEquals(body(height = 1024), config.readBytes())
    }

    @Test
    fun skipsWhenThereIsNoConfigYet() {
        assertFalse(apply(temporary.newFolder(), screenSize = "1280x720"))
    }

    private fun apply(gameDir: File, screenSize: String): Boolean {
        val container = mockk<Container>(relaxed = true)
        every { container.screenSize } returns screenSize
        return STEAM_Fix_2990.apply(context, "2990", gameDir.absolutePath, "A:\\", container)
    }

    private fun writeConfig(gameDir: File, height: Int): File =
        File(gameDir, "Savegame/device.cfg").apply {
            parentFile!!.mkdirs()
            writeBytes(body(height))
        }

    private fun body(height: Int): ByteArray =
        ByteBuffer.allocate(172).order(ByteOrder.LITTLE_ENDIAN).putInt(0x78, 1280).putInt(0x7C, height).array()
}
