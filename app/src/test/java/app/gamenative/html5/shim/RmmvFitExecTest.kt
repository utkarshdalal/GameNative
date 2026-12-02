package app.gamenative.html5.shim

import org.junit.Assert.assertEquals
import org.junit.Test

// EXECUTES shims/packs/rmmv.js under Rhino against a stub Graphics. pinned: the YEP fit scales to the
// VISIBLE viewport (clientWidth/Height), not innerWidth/Height, which a canvas wider than the screen
// inflates by overflowing before the first fit (Ark's Wonder Dungeon: 1104px game, ~833 CSS px screen).
class RmmvFitExecTest {

    private fun runtime(innerW: Int, innerH: Int, clientW: Int, clientH: Int): ShimJsRuntime {
        val js = ShimJsRuntime()
        js.eval(
            """
            function setTimeout(fn, ms) { return 0; }
            var document = {
                addEventListener: function () {},
                createElement: function () { return { style: {} }; },
                head: { appendChild: function () {} },
                documentElement: { appendChild: function () {}, clientWidth: $clientW, clientHeight: $clientH },
            };
            window.document = document;
            window.addEventListener = function () {};
            window.innerWidth = $innerW;
            window.innerHeight = $innerH;
            var Imported = { YEP_CoreEngine: true };
            window.Imported = Imported;
            var Graphics = {
                initialize: function (w, h) { this._width = w; this._height = h; this._canvas = {}; },
                _updateRealScale: function () { this._realScale = 1; },
                _updateAllElements: function () { this._updateRealScale(); },
            };
            window.Graphics = Graphics;
            """.trimIndent(),
        )
        js.load("packs/rmmv.js")
        js.eval("Graphics.initialize(1104, 624);")
        return js
    }

    @Test
    fun fitsToVisibleViewport_notInflatedInnerWidth() {
        // the device state captured on Ark's Wonder Dungeon: innerWidth grown to 973, visible 833x469.
        runtime(innerW = 973, innerH = 548, clientW = 833, clientH = 469).use { js ->
            assertEquals(469.0 / 624.0, js.evalString("Graphics._realScale").toDouble(), 1e-9)
            assertEquals("true", js.evalString("String(Graphics._stretchEnabled)"))
        }
    }

    @Test
    fun fallsBackToInnerSize_whenClientSizeIsUnavailable() {
        runtime(innerW = 833, innerH = 469, clientW = 0, clientH = 0).use { js ->
            assertEquals(469.0 / 624.0, js.evalString("Graphics._realScale").toDouble(), 1e-9)
        }
    }
}
