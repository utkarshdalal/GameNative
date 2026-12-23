package app.gamenative.ui.screen.xserver

import android.view.ViewGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PortraitGameHostHeightTest {

    @Test
    fun parseScreenSize_acceptsValidValues() {
        assertEquals(800 to 600, parseScreenSize("800x600"))
        assertEquals(1920 to 1080, parseScreenSize(" 1920 X 1080 "))
    }

    @Test
    fun parseScreenSize_rejectsInvalidValues() {
        assertNull(parseScreenSize(""))
        assertNull(parseScreenSize("800"))
        assertNull(parseScreenSize("800x"))
        assertNull(parseScreenSize("0x600"))
        assertNull(parseScreenSize("800x-600"))
    }

    @Test
    fun portraitGameHostHeight_usesSelectedAspectRatioInPortraitMode() {
        assertEquals(900, portraitGameHostHeight(
            isPortrait = true,
            screenWidth = 1200,
            availableHeight = 0,
            screenSize = "800x600",
        ))
    }

    @Test
    fun portraitGameHostHeight_clampsToAvailableTopArea() {
        assertEquals(700, portraitGameHostHeight(
            isPortrait = true,
            screenWidth = 1200,
            availableHeight = 700,
            screenSize = "800x600",
        ))
    }

    @Test
    fun portraitGameHostHeight_fallsBackOutsidePortraitAspectLayout() {
        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, portraitGameHostHeight(
            isPortrait = false,
            screenWidth = 1200,
            availableHeight = 0,
            screenSize = "800x600",
        ))
        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, portraitGameHostHeight(
            isPortrait = true,
            screenWidth = 1200,
            availableHeight = 0,
            screenSize = "bad",
        ))
    }

    @Test
    fun landscapeImeShift_liftsTheGameJustEnoughForTheLastTouchedPoint() {
        // 1000 px tall view, 400 px keyboard: a touch 900 px down is covered by 300 px, so the view lifts 300.
        assertEquals(300, landscapeImeShift(isPortrait = false, imeBottom = 400, touchY = 900, viewHeight = 1000))
        // A touch above the keyboard needs no lift.
        assertEquals(0, landscapeImeShift(isPortrait = false, imeBottom = 400, touchY = 300, viewHeight = 1000))
        // On the keyboard's edge it lifts by exactly the overlap.
        assertEquals(50, landscapeImeShift(isPortrait = false, imeBottom = 400, touchY = 650, viewHeight = 1000))
        // Never more than the keyboard's own height.
        assertEquals(400, landscapeImeShift(isPortrait = false, imeBottom = 400, touchY = 1200, viewHeight = 1000))
    }

    @Test
    fun landscapeImeShift_isZeroWithoutAKeyboardOrInPortrait() {
        assertEquals(0, landscapeImeShift(isPortrait = false, imeBottom = 0, touchY = 900, viewHeight = 1000))
        assertEquals(0, landscapeImeShift(isPortrait = true, imeBottom = 400, touchY = 900, viewHeight = 1000))
    }

    @Test
    fun portraitCutoutTopInset_isZeroWhenOptionIsOff() {
        assertEquals(0, portraitCutoutTopInset(belowCutout = false, cutoutTop = 120, hostTopInWindow = 0))
    }

    @Test
    fun portraitCutoutTopInset_usesCutoutHeightBelowHostTop() {
        assertEquals(120, portraitCutoutTopInset(belowCutout = true, cutoutTop = 120, hostTopInWindow = 0))
        assertEquals(80, portraitCutoutTopInset(belowCutout = true, cutoutTop = 120, hostTopInWindow = 40))
        assertEquals(0, portraitCutoutTopInset(belowCutout = true, cutoutTop = 120, hostTopInWindow = 200))
        assertEquals(0, portraitCutoutTopInset(belowCutout = true, cutoutTop = 0, hostTopInWindow = 0))
    }
}
