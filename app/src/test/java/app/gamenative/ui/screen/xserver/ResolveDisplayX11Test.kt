package app.gamenative.ui.screen.xserver

import com.winlator.container.Container
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ResolveDisplayX11Test {

    private fun container(variant: String, displayServer: String, hybrid: Boolean = false) =
        Container("test-id").apply {
            setContainerVariant(variant)
            setDisplayServer(displayServer)
            setEnableAnticheat(hybrid)
        }

    @Test
    fun `no container launches on X11`() {
        assertTrue(resolveDisplayX11(null))
    }

    @Test
    fun `a bionic gamescope container launches on gamescope`() {
        assertFalse(resolveDisplayX11(container(Container.BIONIC, Container.DISPLAY_SERVER_GAMESCOPE)))
    }

    @Test
    fun `a bionic gamescope container launches on gamescope with the x86-64 switch on`() {
        assertFalse(resolveDisplayX11(container(Container.BIONIC, Container.DISPLAY_SERVER_GAMESCOPE, hybrid = true)))
    }

    @Test
    fun `a bionic X11 container launches on X11 with the x86-64 switch on`() {
        assertTrue(resolveDisplayX11(container(Container.BIONIC, Container.DISPLAY_SERVER_X11, hybrid = true)))
    }

    @Test
    fun `a glibc container launches on X11`() {
        assertTrue(resolveDisplayX11(container(Container.GLIBC, Container.DISPLAY_SERVER_X11)))
    }
}
