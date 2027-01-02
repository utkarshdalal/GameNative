package com.winlator.widget

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.os.Looper
import android.view.Display
import android.view.InputDevice
import android.view.MotionEvent
import android.view.Surface
import androidx.test.core.app.ApplicationProvider
import app.gamenative.data.TouchpadRotationMode
import com.winlator.inputcontrols.ExternalController
import com.winlator.renderer.XServerRenderer
import com.winlator.winhandler.MouseEventFlags
import com.winlator.winhandler.WinHandler
import com.winlator.xserver.Pointer
import com.winlator.xserver.ScreenInfo
import com.winlator.xserver.XServer
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.InputDeviceBuilder

@RunWith(RobolectricTestRunner::class)
@Config(
    application = Application::class,
    sdk = [35],
    shadows = [TouchpadViewCapturedRotationTest.NoNativeWinHandler::class],
)
class TouchpadViewCapturedRotationTest {

    @Implements(value = WinHandler::class, isInAndroidSdk = false)
    class NoNativeWinHandler {
        companion object {
            @JvmStatic
            @Implementation
            @Suppress("ktlint:standard:function-naming")
            fun __staticInitializer__() {}
        }
    }

    private class CapturingTouchpadView(
        context: Context,
        xServer: XServer,
        var isCaptured: Boolean = true,
    ) : TouchpadView(context, xServer, true) {
        private var attachedToWindowOverride: Boolean = false

        override fun hasPointerCapture(): Boolean = isCaptured

        override fun isAttachedToWindow(): Boolean = attachedToWindowOverride || super.isAttachedToWindow()

        fun simulateAttachToWindow() {
            attachedToWindowOverride = true
            onAttachedToWindow()
        }

        fun simulateDetachFromWindow() {
            attachedToWindowOverride = false
            onDetachedFromWindow()
        }
    }

    private fun TouchpadView.cachedRotation(): Int =
        TouchpadView::class.java.getDeclaredField("cachedBuiltInDisplayRotation").run {
            isAccessible = true
            getInt(this@cachedRotation)
        }

    private fun TouchpadView.isDisplayListenerRegistered(): Boolean =
        TouchpadView::class.java.getDeclaredField("builtInDisplayListenerRegistered").run {
            isAccessible = true
            getBoolean(this@isDisplayListenerRegistered)
        }

    private val createdEvents = mutableListOf<MotionEvent>()
    private val createdDeviceIds = mutableListOf<Int>()

    @After
    fun tearDown() {
        for (event in createdEvents) {
            event.recycle()
        }
        createdEvents.clear()
        for (id in createdDeviceIds) {
            ExternalController.forgetDevice(id)
        }
        createdDeviceIds.clear()
    }

    private data class ViewFixture(
        val view: CapturingTouchpadView,
        val xServer: XServer,
        val winHandler: WinHandler,
        val pointer: Pointer,
    )

    private fun setDisplayRotation(rotation: Int) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val displayManager = context.getSystemService(DisplayManager::class.java)
        val display = displayManager.getDisplay(Display.DEFAULT_DISPLAY)
        Shadows.shadowOf(display).setRotation(rotation)
    }

    private fun createView(
        relativeMouse: Boolean = false,
        captured: Boolean = true,
        mode: TouchpadRotationMode = TouchpadRotationMode.ROTATE_90_CCW,
    ): ViewFixture {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val winHandler = mockk<WinHandler>(relaxed = true)
        val pointer = mockk<Pointer>(relaxed = true)
        val renderer = mockk<XServerRenderer>(relaxed = true).also {
            every { it.isFullscreen } returns true
        }
        val screenInfo = ScreenInfo(1280, 720)
        val xServer = mockk<XServer>(relaxed = true).also {
            every { it.effectiveScreenInfo } returns screenInfo
            every { it.renderer } returns renderer
            every { it.winHandler } returns winHandler
            every { it.isRelativeMouseMovement } returns relativeMouse
        }
        XServer::class.java.getDeclaredField("screenInfo").apply {
            isAccessible = true
            set(xServer, screenInfo)
        }
        XServer::class.java.getDeclaredField("pointer").apply {
            isAccessible = true
            set(xServer, pointer)
        }
        val view = CapturingTouchpadView(context, xServer, isCaptured = captured)
        view.layout(0, 0, 1280, 720)
        view.touchpadRotationMode = mode
        return ViewFixture(view, xServer, winHandler, pointer)
    }

    private var nextDeviceId = 1

    private fun mockDevice(
        sources: Int,
        isVirtual: Boolean = false,
        hasGamepadKeys: Boolean = false,
    ): InputDevice {
        val rawId = nextDeviceId++
        val deviceId = if (isVirtual) -rawId else rawId
        createdDeviceIds.add(deviceId)
        val realDevice = InputDeviceBuilder.newBuilder()
            .setId(deviceId)
            .setSources(sources)
            .build()
        return spyk(realDevice).also { device ->
            every { device.isVirtual } returns isVirtual
            every { device.hasKeys(*anyIntVararg()) } returns BooleanArray(4) { hasGamepadKeys }
        }
    }

    private fun obtainEvent(
        action: Int,
        x: Float,
        y: Float,
        source: Int,
        device: InputDevice,
        relX: Float = 0f,
        relY: Float = 0f,
        historicalRelSamples: List<Pair<Float, Float>> = emptyList(),
        historicalXY: List<Pair<Float, Float>> = emptyList(),
        hScroll: Float = 0f,
        vScroll: Float = 0f,
        downTime: Long = 0L,
        eventTime: Long = 10L,
    ): MotionEvent {
        val raw = MotionEvent.obtain(downTime, eventTime, action, x, y, 0)
        createdEvents.add(raw)
        val historyCount = maxOf(historicalRelSamples.size, historicalXY.size)
        return spyk(raw).also { event ->
            event.source = source
            every { event.device } returns device
            every { event.deviceId } returns device.id
            every { event.historySize } returns historyCount
            for (i in 0 until historyCount) {
                val rel = historicalRelSamples.getOrNull(i) ?: (0f to 0f)
                val xy = historicalXY.getOrNull(i) ?: (0f to 0f)
                every { event.getHistoricalAxisValue(MotionEvent.AXIS_RELATIVE_X, i) } returns rel.first
                every { event.getHistoricalAxisValue(MotionEvent.AXIS_RELATIVE_Y, i) } returns rel.second
                every { event.getHistoricalAxisValue(MotionEvent.AXIS_X, i) } returns xy.first
                every { event.getHistoricalAxisValue(MotionEvent.AXIS_Y, i) } returns xy.second
            }
            every { event.getAxisValue(MotionEvent.AXIS_RELATIVE_X) } returns relX
            every { event.getAxisValue(MotionEvent.AXIS_RELATIVE_Y) } returns relY
            every { event.getAxisValue(MotionEvent.AXIS_X) } returns x
            every { event.getAxisValue(MotionEvent.AXIS_Y) } returns y
            every { event.getAxisValue(MotionEvent.AXIS_HSCROLL) } returns hScroll
            every { event.getAxisValue(MotionEvent.AXIS_VSCROLL) } returns vScroll
        }
    }

    private fun obtainMultiTouchEvent(
        action: Int,
        points: List<Triple<Int, Float, Float>>,
        source: Int,
        device: InputDevice,
        downTime: Long = 0L,
        eventTime: Long = 10L,
    ): MotionEvent {
        val props = Array(points.size) { idx ->
            MotionEvent.PointerProperties().apply {
                id = points[idx].first
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
        }
        val coords = Array(points.size) { idx ->
            MotionEvent.PointerCoords().apply {
                x = points[idx].second
                y = points[idx].third
                pressure = 1f
                size = 1f
            }
        }
        val raw = MotionEvent.obtain(
            downTime,
            eventTime,
            action,
            points.size,
            props,
            coords,
            0,
            0,
            1f,
            1f,
            device.id,
            0,
            source,
            0,
        )
        createdEvents.add(raw)
        return spyk(raw).also { event ->
            event.source = source
            every { event.device } returns device
            every { event.deviceId } returns device.id
        }
    }

    @Test
    fun capturedSourceTouchpad_offMode_preservesUnrotatedAxes() {
        val fixture = createView(mode = TouchpadRotationMode.OFF)
        val pogoDevice = mockDevice(InputDevice.SOURCE_TOUCHPAD or InputDevice.SOURCE_KEYBOARD)
        val down = obtainEvent(MotionEvent.ACTION_DOWN, 100f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice)
        val move = obtainEvent(MotionEvent.ACTION_MOVE, 140f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice)

        fixture.view.onCapturedPointer(fixture.view, down)
        fixture.view.onCapturedPointer(fixture.view, move)

        verify { fixture.xServer.injectPointerMoveDelta(match { it > 0 }, 0) }
    }

    @Test
    fun capturedSourceTouchpad_rotatesHardwarePlusXToUpward2DCursorDelta() {
        val fixture = createView(relativeMouse = false, mode = TouchpadRotationMode.ROTATE_90_CCW)
        val pogoDevice = mockDevice(InputDevice.SOURCE_TOUCHPAD or InputDevice.SOURCE_KEYBOARD)
        val down = obtainEvent(MotionEvent.ACTION_DOWN, 100f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice)
        val move = obtainEvent(MotionEvent.ACTION_MOVE, 140f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice)

        fixture.view.onCapturedPointer(fixture.view, down)
        fixture.view.onCapturedPointer(fixture.view, move)

        verify { fixture.xServer.injectPointerMoveDelta(0, match { it < 0 }) }
    }

    @Test
    fun capturedSourceTouchpad_rotatesHardwarePlusXToUpward3DWinHandlerDelta() {
        val fixture = createView(relativeMouse = true, mode = TouchpadRotationMode.ROTATE_90_CCW)
        val pogoDevice = mockDevice(InputDevice.SOURCE_TOUCHPAD or InputDevice.SOURCE_KEYBOARD)
        val down = obtainEvent(MotionEvent.ACTION_DOWN, 100f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice)
        val move = obtainEvent(MotionEvent.ACTION_MOVE, 140f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice)

        fixture.view.onCapturedPointer(fixture.view, down)
        fixture.view.onCapturedPointer(fixture.view, move)

        verify { fixture.winHandler.mouseEvent(MouseEventFlags.MOVE, 0, match { it < 0 }, 0) }
    }

    @Test
    fun capturedSourceTouchpad_rotate180And90Cw_transform2DCursorDeltas() {
        val pogoDevice = mockDevice(InputDevice.SOURCE_TOUCHPAD or InputDevice.SOURCE_KEYBOARD)

        val fixture180 = createView(mode = TouchpadRotationMode.ROTATE_180)
        fixture180.view.onCapturedPointer(
            fixture180.view,
            obtainEvent(MotionEvent.ACTION_DOWN, 100f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice),
        )
        fixture180.view.onCapturedPointer(
            fixture180.view,
            obtainEvent(MotionEvent.ACTION_MOVE, 140f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice),
        )
        verify { fixture180.xServer.injectPointerMoveDelta(match { it < 0 }, 0) }

        val fixtureCw = createView(mode = TouchpadRotationMode.ROTATE_90_CW)
        fixtureCw.view.onCapturedPointer(
            fixtureCw.view,
            obtainEvent(MotionEvent.ACTION_DOWN, 100f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice),
        )
        fixtureCw.view.onCapturedPointer(
            fixtureCw.view,
            obtainEvent(MotionEvent.ACTION_MOVE, 140f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice),
        )
        verify { fixtureCw.xServer.injectPointerMoveDelta(0, match { it > 0 }) }
    }

    @Test
    fun autoMode_followsDisplayRotationAndFreezesRotationMidStroke() {
        val pogoDevice = mockDevice(InputDevice.SOURCE_TOUCHPAD or InputDevice.SOURCE_KEYBOARD)
        setDisplayRotation(Surface.ROTATION_0)
        val fixture = createView(mode = TouchpadRotationMode.AUTO)

        // ROTATION_0 -> OFF: (+40, 0) stays (+, 0)
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_DOWN, 100f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice),
        )
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_MOVE, 140f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice),
        )
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_UP, 140f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice),
        )
        verify { fixture.xServer.injectPointerMoveDelta(match { it > 0 }, 0) }

        // ROTATION_90 -> ROTATE_90_CCW: (+40, 0) -> (0, -)
        clearMocks(fixture.xServer, answers = false)
        setDisplayRotation(Surface.ROTATION_90)
        fixture.view.onConfigurationChanged(Configuration())
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_DOWN, 100f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice),
        )
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_MOVE, 140f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice),
        )
        verify { fixture.xServer.injectPointerMoveDelta(0, match { it < 0 }) }

        // Rotate display mid-stroke to ROTATION_270; active stroke must stay frozen at ROTATE_90_CCW
        clearMocks(fixture.xServer, answers = false)
        setDisplayRotation(Surface.ROTATION_270)
        fixture.view.onConfigurationChanged(Configuration())
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_MOVE, 180f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice),
        )
        verify { fixture.xServer.injectPointerMoveDelta(0, match { it < 0 }) }
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_UP, 180f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice),
        )

        // Next stroke after ACTION_UP uses ROTATION_270 -> ROTATE_90_CW: (+40, 0) -> (0, +)
        clearMocks(fixture.xServer, answers = false)
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_DOWN, 100f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice),
        )
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_MOVE, 140f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice),
        )
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_UP, 140f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice),
        )
        verify { fixture.xServer.injectPointerMoveDelta(0, match { it > 0 }) }

        // ROTATION_180 -> ROTATE_180: (+40, 0) -> (-, 0)
        clearMocks(fixture.xServer, answers = false)
        setDisplayRotation(Surface.ROTATION_180)
        fixture.view.onConfigurationChanged(Configuration())
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_DOWN, 100f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice),
        )
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_MOVE, 140f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice),
        )
        verify { fixture.xServer.injectPointerMoveDelta(match { it < 0 }, 0) }
    }

    @Test
    fun autoMode_displayListenerRefreshesRotationWithoutConfigurationChanged() {
        val pogoDevice = mockDevice(InputDevice.SOURCE_TOUCHPAD or InputDevice.SOURCE_KEYBOARD)
        setDisplayRotation(Surface.ROTATION_0)
        val fixture = createView(mode = TouchpadRotationMode.AUTO)
        assertFalse(fixture.view.isDisplayListenerRegistered())

        try {
            fixture.view.simulateAttachToWindow()
            assertTrue(fixture.view.isDisplayListenerRegistered())

            // Rotate display via DisplayManager without calling onConfigurationChanged
            setDisplayRotation(Surface.ROTATION_90)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            fixture.view.onCapturedPointer(
                fixture.view,
                obtainEvent(MotionEvent.ACTION_DOWN, 100f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice),
            )
            fixture.view.onCapturedPointer(
                fixture.view,
                obtainEvent(MotionEvent.ACTION_MOVE, 140f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice),
            )
            fixture.view.onCapturedPointer(
                fixture.view,
                obtainEvent(MotionEvent.ACTION_UP, 140f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice),
            )
            verify { fixture.xServer.injectPointerMoveDelta(0, match { it < 0 }) }
            verify(exactly = 0) { fixture.xServer.injectPointerMoveDelta(match { it > 0 }, any()) }

            // Rotate again to ROTATION_270 without calling onConfigurationChanged
            clearMocks(fixture.xServer, answers = false)
            setDisplayRotation(Surface.ROTATION_270)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            fixture.view.onCapturedPointer(
                fixture.view,
                obtainEvent(MotionEvent.ACTION_DOWN, 100f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice),
            )
            fixture.view.onCapturedPointer(
                fixture.view,
                obtainEvent(MotionEvent.ACTION_MOVE, 140f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice),
            )
            fixture.view.onCapturedPointer(
                fixture.view,
                obtainEvent(MotionEvent.ACTION_UP, 140f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice),
            )
            verify { fixture.xServer.injectPointerMoveDelta(0, match { it > 0 }) }
        } finally {
            fixture.view.simulateDetachFromWindow()
        }
    }

    @Test
    fun autoMode_switchingAwayFromAutoOrDetaching_unregistersDisplayListenerAndStopsCacheRefresh() {
        val pogoDevice = mockDevice(InputDevice.SOURCE_TOUCHPAD or InputDevice.SOURCE_KEYBOARD)
        setDisplayRotation(Surface.ROTATION_90)
        val fixture = createView(mode = TouchpadRotationMode.AUTO)
        assertFalse(fixture.view.isDisplayListenerRegistered())

        try {
            fixture.view.simulateAttachToWindow()
            assertTrue(fixture.view.isDisplayListenerRegistered())
            assertEquals(Surface.ROTATION_90, fixture.view.cachedRotation())

            // Switching out of AUTO unregisters the listener and prevents cache refresh
            fixture.view.touchpadRotationMode = TouchpadRotationMode.OFF
            assertFalse(fixture.view.isDisplayListenerRegistered())

            setDisplayRotation(Surface.ROTATION_270)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(Surface.ROTATION_90, fixture.view.cachedRotation())

            // Switching back to AUTO while attached re-registers and applies ROTATION_270 clockwise rotation
            fixture.view.touchpadRotationMode = TouchpadRotationMode.AUTO
            assertTrue(fixture.view.isDisplayListenerRegistered())

            clearMocks(fixture.xServer, answers = false)
            fixture.view.onCapturedPointer(
                fixture.view,
                obtainEvent(MotionEvent.ACTION_DOWN, 100f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice),
            )
            fixture.view.onCapturedPointer(
                fixture.view,
                obtainEvent(MotionEvent.ACTION_MOVE, 140f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice),
            )
            fixture.view.onCapturedPointer(
                fixture.view,
                obtainEvent(MotionEvent.ACTION_UP, 140f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice),
            )
            verify { fixture.xServer.injectPointerMoveDelta(0, match { it > 0 }) }
            verify(exactly = 0) { fixture.xServer.injectPointerMoveDelta(match { it > 0 }, any()) }
            verify(exactly = 0) { fixture.xServer.injectPointerMoveDelta(0, match { it < 0 }) }

            // Detaching unregisters the listener and prevents cache refresh
            fixture.view.simulateDetachFromWindow()
            assertFalse(fixture.view.isDisplayListenerRegistered())

            setDisplayRotation(Surface.ROTATION_180)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(Surface.ROTATION_270, fixture.view.cachedRotation())
        } finally {
            fixture.view.simulateDetachFromWindow()
        }
    }

    @Test
    fun uncapturedView_onCapturedPointer_isNotRotated() {
        val fixture = createView(captured = false, mode = TouchpadRotationMode.ROTATE_90_CCW)
        val pogoDevice = mockDevice(InputDevice.SOURCE_TOUCHPAD or InputDevice.SOURCE_KEYBOARD)
        val down = obtainEvent(MotionEvent.ACTION_DOWN, 100f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice)
        val move = obtainEvent(MotionEvent.ACTION_MOVE, 140f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice)

        fixture.view.onCapturedPointer(fixture.view, down)
        fixture.view.onCapturedPointer(fixture.view, move)

        verify { fixture.xServer.injectPointerMoveDelta(match { it > 0 }, 0) }
    }

    @Test
    fun touchscreenEvents_areNotRotatedViaOnCapturedPointerOrOnTouchEvent() {
        val fixture = createView(mode = TouchpadRotationMode.ROTATE_90_CCW)
        val touchscreenDevice = mockDevice(InputDevice.SOURCE_TOUCHSCREEN)

        fixture.view.onTouchEvent(
            obtainEvent(MotionEvent.ACTION_DOWN, 100f, 100f, InputDevice.SOURCE_TOUCHSCREEN, touchscreenDevice),
        )
        fixture.view.onTouchEvent(
            obtainEvent(MotionEvent.ACTION_MOVE, 140f, 100f, InputDevice.SOURCE_TOUCHSCREEN, touchscreenDevice),
        )
        fixture.view.onTouchEvent(
            obtainEvent(MotionEvent.ACTION_UP, 140f, 100f, InputDevice.SOURCE_TOUCHSCREEN, touchscreenDevice),
        )
        verify { fixture.xServer.injectPointerMoveDelta(match { it > 0 }, 0) }

        clearMocks(fixture.xServer, answers = false)
        val compositeTouchscreen = mockDevice(InputDevice.SOURCE_TOUCHSCREEN or InputDevice.SOURCE_TOUCHPAD)
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_DOWN, 100f, 100f, InputDevice.SOURCE_TOUCHPAD, compositeTouchscreen),
        )
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_MOVE, 140f, 100f, InputDevice.SOURCE_TOUCHPAD, compositeTouchscreen),
        )
        verify { fixture.xServer.injectPointerMoveDelta(match { it > 0 }, 0) }
    }

    @Test
    fun compositeTouchpadAndMouseEvent_isRotatedWithoutDroppingDownOrWarpingAbsolute() {
        val fixture = createView(mode = TouchpadRotationMode.ROTATE_90_CCW)
        fixture.view.setMoveCursorToTouchpoint(true)
        val compositeSource = InputDevice.SOURCE_TOUCHPAD or InputDevice.SOURCE_MOUSE
        val compositeDevice = mockDevice(compositeSource or InputDevice.SOURCE_KEYBOARD)

        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_DOWN, 100f, 100f, compositeSource, compositeDevice),
        )
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_MOVE, 140f, 100f, compositeSource, compositeDevice),
        )

        verify { fixture.xServer.injectPointerMoveDelta(0, match { it < 0 }) }
        verify(exactly = 0) { fixture.xServer.injectPointerMove(any(), any()) }
    }

    @Test
    fun compositeTouchpadAndMouseEvent_offMode_preservesLegacyMousePath() {
        val fixture = createView(mode = TouchpadRotationMode.OFF)
        val compositeSource = InputDevice.SOURCE_TOUCHPAD or InputDevice.SOURCE_MOUSE
        val compositeDevice = mockDevice(compositeSource or InputDevice.SOURCE_KEYBOARD)

        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_DOWN, 100f, 100f, compositeSource, compositeDevice),
        )
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_MOVE, 140f, 100f, compositeSource, compositeDevice),
        )

        verify { fixture.xServer.injectPointerMove(140, 100) }
        verify(exactly = 0) { fixture.xServer.injectPointerMoveDelta(any(), any()) }
    }

    @Test
    fun compositeTouchpadAndMouseEvent_autoOffDown_staysLegacyAfterMidStrokeRotationAndPointerDown() {
        setDisplayRotation(Surface.ROTATION_0)
        val fixture = createView(mode = TouchpadRotationMode.AUTO)
        val compositeSource = InputDevice.SOURCE_TOUCHPAD or InputDevice.SOURCE_MOUSE
        val compositeDevice = mockDevice(compositeSource or InputDevice.SOURCE_KEYBOARD)

        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_DOWN, 100f, 100f, compositeSource, compositeDevice),
        )

        setDisplayRotation(Surface.ROTATION_90)
        fixture.view.onConfigurationChanged(Configuration())
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainMultiTouchEvent(
                MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                listOf(Triple(0, 100f, 100f), Triple(1, 100f, 150f)),
                compositeSource,
                compositeDevice,
            ),
        )
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_MOVE, 140f, 100f, compositeSource, compositeDevice),
        )

        verify { fixture.xServer.injectPointerMove(140, 100) }
        verify(exactly = 0) { fixture.xServer.injectPointerMoveDelta(any(), any()) }

        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_UP, 140f, 100f, compositeSource, compositeDevice),
        )

        clearMocks(fixture.xServer, answers = false)
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_DOWN, 100f, 100f, compositeSource, compositeDevice),
        )
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_MOVE, 140f, 100f, compositeSource, compositeDevice),
        )

        verify { fixture.xServer.injectPointerMoveDelta(0, match { it < 0 }) }
        verify(exactly = 0) { fixture.xServer.injectPointerMove(any(), any()) }
    }

    @Test
    fun compositeTouchpadAndMouseEvent_canceledRotatedStroke_suppressesResidualMoveUntilNextStroke() {
        val fixture = createView(mode = TouchpadRotationMode.ROTATE_90_CCW)
        val compositeSource = InputDevice.SOURCE_TOUCHPAD or InputDevice.SOURCE_MOUSE
        val compositeDevice = mockDevice(compositeSource or InputDevice.SOURCE_KEYBOARD)

        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_DOWN, 100f, 100f, compositeSource, compositeDevice),
        )
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_MOVE, 140f, 100f, compositeSource, compositeDevice),
        )
        verify { fixture.xServer.injectPointerMoveDelta(0, match { it < 0 }) }

        fixture.view.touchpadRotationMode = TouchpadRotationMode.OFF
        clearMocks(fixture.xServer, answers = false)

        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_MOVE, 160f, 100f, compositeSource, compositeDevice),
        )
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainMultiTouchEvent(
                MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                listOf(Triple(0, 160f, 100f), Triple(1, 160f, 150f)),
                compositeSource,
                compositeDevice,
            ),
        )
        verify(exactly = 0) { fixture.xServer.injectPointerMove(any(), any()) }
        verify(exactly = 0) { fixture.xServer.injectPointerMoveDelta(any(), any()) }

        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_UP, 160f, 100f, compositeSource, compositeDevice),
        )
        clearMocks(fixture.xServer, answers = false)

        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_DOWN, 100f, 100f, compositeSource, compositeDevice),
        )
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_MOVE, 150f, 100f, compositeSource, compositeDevice),
        )
        verify { fixture.xServer.injectPointerMove(150, 100) }
        verify(exactly = 0) { fixture.xServer.injectPointerMoveDelta(any(), any()) }
    }

    @Test
    fun capturedCancelAndCaptureReacquire_resetResidualSuppressionForNextStroke() {
        val fixture = createView(mode = TouchpadRotationMode.ROTATE_90_CCW)
        val compositeSource = InputDevice.SOURCE_TOUCHPAD or InputDevice.SOURCE_MOUSE
        val compositeDevice = mockDevice(compositeSource or InputDevice.SOURCE_KEYBOARD)

        // Captured ACTION_CANCEL terminates the stroke and resets suppression for the next rotated stroke
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_DOWN, 100f, 100f, compositeSource, compositeDevice),
        )
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_MOVE, 140f, 100f, compositeSource, compositeDevice),
        )
        verify { fixture.xServer.injectPointerMoveDelta(0, match { it < 0 }) }

        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_CANCEL, 140f, 100f, compositeSource, compositeDevice),
        )
        clearMocks(fixture.xServer, answers = false)

        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_DOWN, 100f, 100f, compositeSource, compositeDevice),
        )
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_MOVE, 140f, 100f, compositeSource, compositeDevice),
        )
        verify { fixture.xServer.injectPointerMoveDelta(0, match { it < 0 }) }
        verify(exactly = 0) { fixture.xServer.injectPointerMove(any(), any()) }

        // Capture loss suppresses residual composite moves; onPointerCaptureChange(true) resets suppression
        clearMocks(fixture.xServer, answers = false)
        fixture.view.onPointerCaptureChange(false)
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_MOVE, 160f, 100f, compositeSource, compositeDevice),
        )
        verify(exactly = 0) { fixture.xServer.injectPointerMove(any(), any()) }
        verify(exactly = 0) { fixture.xServer.injectPointerMoveDelta(any(), any()) }

        fixture.view.touchpadRotationMode = TouchpadRotationMode.OFF
        fixture.view.onPointerCaptureChange(true)
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_MOVE, 150f, 100f, compositeSource, compositeDevice),
        )
        verify { fixture.xServer.injectPointerMove(150, 100) }
        verify(exactly = 0) { fixture.xServer.injectPointerMoveDelta(any(), any()) }

        clearMocks(fixture.xServer, answers = false)
        fixture.view.touchpadRotationMode = TouchpadRotationMode.ROTATE_90_CCW
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_DOWN, 100f, 100f, compositeSource, compositeDevice),
        )
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_MOVE, 140f, 100f, compositeSource, compositeDevice),
        )
        verify { fixture.xServer.injectPointerMoveDelta(0, match { it < 0 }) }
        verify(exactly = 0) { fixture.xServer.injectPointerMove(any(), any()) }
    }

    @Test
    fun capturedRelativeMouseAndDualSenseTouchpad_areNotRotated() {
        val fixture = createView(mode = TouchpadRotationMode.ROTATE_90_CCW)
        val mouseDevice = mockDevice(InputDevice.SOURCE_MOUSE or InputDevice.SOURCE_MOUSE_RELATIVE)
        val moveWithHistory = obtainEvent(
            action = MotionEvent.ACTION_MOVE,
            x = 0f,
            y = 0f,
            source = InputDevice.SOURCE_MOUSE_RELATIVE,
            device = mouseDevice,
            relX = 10f,
            relY = 2f,
            historicalRelSamples = listOf(8f to -1f, 7f to 3f),
        )
        fixture.view.onCapturedPointer(fixture.view, moveWithHistory)
        verify { fixture.xServer.injectPointerMoveDelta(25, 4) }
        verify(exactly = 0) { mouseDevice.hasKeys(*anyIntVararg()) }

        clearMocks(fixture.xServer, answers = false)
        val dualSenseDevice = mockDevice(
            sources = InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_TOUCHPAD,
            hasGamepadKeys = true,
        )
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_DOWN, 100f, 100f, InputDevice.SOURCE_TOUCHPAD, dualSenseDevice),
        )
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_MOVE, 140f, 100f, InputDevice.SOURCE_TOUCHPAD, dualSenseDevice),
        )
        verify { fixture.xServer.injectPointerMoveDelta(match { it > 0 }, 0) }
    }

    @Test
    fun capturedCompositeMouseRelativeWithJoystickFlag_rotatesRelativeAndFallbackXYDeltas() {
        val fixture = createView(mode = TouchpadRotationMode.ROTATE_90_CCW)
        val compositePogoDevice = mockDevice(
            sources = InputDevice.SOURCE_MOUSE_RELATIVE or
                InputDevice.SOURCE_TOUCHPAD or
                InputDevice.SOURCE_KEYBOARD or
                InputDevice.SOURCE_JOYSTICK,
            hasGamepadKeys = false,
        )

        // Batched AXIS_RELATIVE_X / AXIS_RELATIVE_Y: (10, 2) + (8, -1) + (7, 3) = (25, 4) -> (4, -25)
        val relMove = obtainEvent(
            action = MotionEvent.ACTION_MOVE,
            x = 0f,
            y = 0f,
            source = InputDevice.SOURCE_MOUSE_RELATIVE,
            device = compositePogoDevice,
            relX = 10f,
            relY = 2f,
            historicalRelSamples = listOf(8f to -1f, 7f to 3f),
        )
        fixture.view.onCapturedPointer(fixture.view, relMove)
        verify { fixture.xServer.injectPointerMoveDelta(4, -25) }

        // When AXIS_RELATIVE_X/Y are 0, fall back to AXIS_X/Y (including historical samples):
        // (12, 1) + (8, -2) + (5, 4) = (25, 3) -> (3, -25)
        clearMocks(fixture.xServer, answers = false)
        val xyFallbackMove = obtainEvent(
            action = MotionEvent.ACTION_MOVE,
            x = 12f,
            y = 1f,
            source = InputDevice.SOURCE_MOUSE_RELATIVE,
            device = compositePogoDevice,
            relX = 0f,
            relY = 0f,
            historicalXY = listOf(8f to -2f, 5f to 4f),
        )
        fixture.view.onCapturedPointer(fixture.view, xyFallbackMove)
        verify { fixture.xServer.injectPointerMoveDelta(3, -25) }
    }

    @Test
    fun capturedActionScroll_passesThroughUnmodifiedWithoutRotatingAxes() {
        val fixture = createView(mode = TouchpadRotationMode.ROTATE_90_CCW)
        val compositePogoDevice = mockDevice(
            sources = InputDevice.SOURCE_MOUSE_RELATIVE or
                InputDevice.SOURCE_TOUCHPAD or
                InputDevice.SOURCE_KEYBOARD or
                InputDevice.SOURCE_JOYSTICK,
            hasGamepadKeys = false,
        )

        val horizontalScroll = obtainEvent(
            action = MotionEvent.ACTION_SCROLL,
            x = 0f,
            y = 0f,
            source = InputDevice.SOURCE_MOUSE_RELATIVE,
            device = compositePogoDevice,
            hScroll = 1.0f,
            vScroll = 0.0f,
        )
        fixture.view.onCapturedPointer(fixture.view, horizontalScroll)
        verify(exactly = 0) { fixture.xServer.injectPointerButtonPress(Pointer.Button.BUTTON_SCROLL_UP) }
        verify(exactly = 0) { fixture.xServer.injectPointerButtonPress(Pointer.Button.BUTTON_SCROLL_DOWN) }

        clearMocks(fixture.xServer, answers = false)
        val verticalScroll = obtainEvent(
            action = MotionEvent.ACTION_SCROLL,
            x = 0f,
            y = 0f,
            source = InputDevice.SOURCE_MOUSE_RELATIVE,
            device = compositePogoDevice,
            hScroll = 0.0f,
            vScroll = 1.0f,
        )
        fixture.view.onCapturedPointer(fixture.view, verticalScroll)
        verify { fixture.xServer.injectPointerButtonPress(Pointer.Button.BUTTON_SCROLL_UP) }
        verify { fixture.xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_SCROLL_UP) }
    }

    @Test
    fun capturedRelativeMouse_offMode_doesNotFallbackToXYAxes() {
        val fixture = createView(mode = TouchpadRotationMode.OFF)
        val compositePogoDevice = mockDevice(
            sources = InputDevice.SOURCE_MOUSE_RELATIVE or
                InputDevice.SOURCE_TOUCHPAD or
                InputDevice.SOURCE_KEYBOARD or
                InputDevice.SOURCE_JOYSTICK,
            hasGamepadKeys = false,
        )
        val move = obtainEvent(
            action = MotionEvent.ACTION_MOVE,
            x = 12f,
            y = 1f,
            source = InputDevice.SOURCE_MOUSE_RELATIVE,
            device = compositePogoDevice,
            relX = 0f,
            relY = 0f,
        )

        fixture.view.onCapturedPointer(fixture.view, move)

        verify { fixture.xServer.injectPointerMoveDelta(0, 0) }
    }

    @Test
    fun twoFingerScrollAndTapToClick_workUnderRotate90CcwWhenHasPointerCaptureFlipsBeforeUp() {
        val fixture = createView(mode = TouchpadRotationMode.ROTATE_90_CCW)
        fixture.view.setMoveCursorToTouchpoint(true)
        val pogoDevice = mockDevice(InputDevice.SOURCE_TOUCHPAD or InputDevice.SOURCE_KEYBOARD)

        // Two close fingers moving +X under 90° CCW become -Y scroll (BUTTON_SCROLL_DOWN),
        // and moving back -X becomes +Y scroll (BUTTON_SCROLL_UP).
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainMultiTouchEvent(
                MotionEvent.ACTION_DOWN,
                listOf(Triple(0, 100f, 100f)),
                InputDevice.SOURCE_TOUCHPAD,
                pogoDevice,
            ),
        )
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainMultiTouchEvent(
                MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                listOf(Triple(0, 100f, 100f), Triple(1, 100f, 150f)),
                InputDevice.SOURCE_TOUCHPAD,
                pogoDevice,
            ),
        )
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainMultiTouchEvent(
                MotionEvent.ACTION_MOVE,
                listOf(Triple(0, 250f, 100f), Triple(1, 250f, 150f)),
                InputDevice.SOURCE_TOUCHPAD,
                pogoDevice,
            ),
        )
        verify { fixture.xServer.injectPointerButtonPress(Pointer.Button.BUTTON_SCROLL_DOWN) }
        verify { fixture.xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_SCROLL_DOWN) }

        fixture.view.onCapturedPointer(
            fixture.view,
            obtainMultiTouchEvent(
                MotionEvent.ACTION_MOVE,
                listOf(Triple(0, 100f, 100f), Triple(1, 100f, 150f)),
                InputDevice.SOURCE_TOUCHPAD,
                pogoDevice,
            ),
        )
        verify { fixture.xServer.injectPointerButtonPress(Pointer.Button.BUTTON_SCROLL_UP) }
        verify { fixture.xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_SCROLL_UP) }

        fixture.view.onCapturedPointer(
            fixture.view,
            obtainMultiTouchEvent(
                MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                listOf(Triple(0, 100f, 100f), Triple(1, 100f, 150f)),
                InputDevice.SOURCE_TOUCHPAD,
                pogoDevice,
            ),
        )
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainMultiTouchEvent(
                MotionEvent.ACTION_UP,
                listOf(Triple(0, 100f, 100f)),
                InputDevice.SOURCE_TOUCHPAD,
                pogoDevice,
            ),
        )

        // Tap-to-click under 90° CCW; flip hasPointerCapture() false before ACTION_UP (without
        // running onPointerCaptureChange(false), which is covered separately below) so frozen stroke
        // mode keeps upX/upY in the same coordinate frame and still recognizes the tap.
        clearMocks(fixture.xServer, answers = false)
        val now = System.currentTimeMillis()
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(
                MotionEvent.ACTION_DOWN,
                100f,
                100f,
                InputDevice.SOURCE_TOUCHPAD,
                pogoDevice,
                downTime = now,
                eventTime = now,
            ),
        )
        fixture.view.isCaptured = false
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(
                MotionEvent.ACTION_UP,
                103f,
                100f,
                InputDevice.SOURCE_TOUCHPAD,
                pogoDevice,
                downTime = now,
                eventTime = now + 20L,
            ),
        )
        verify { fixture.xServer.injectPointerButtonPress(Pointer.Button.BUTTON_LEFT) }
        verify(exactly = 0) { fixture.xServer.injectPointerMove(any(), any()) }
    }

    @Test
    fun pointerCaptureLossAndModeChangeMidDrag_resetFingersAndReleaseHeldButton() {
        val pogoDevice = mockDevice(InputDevice.SOURCE_TOUCHPAD or InputDevice.SOURCE_KEYBOARD)

        // Case 1: onPointerCaptureChange(false) mid-drag
        val lossFixture = createView(mode = TouchpadRotationMode.ROTATE_90_CCW)
        every { lossFixture.pointer.isButtonPressed(Pointer.Button.BUTTON_LEFT) } returns false
        startWideTwoFingerLeftDrag(lossFixture.view, pogoDevice)
        verify { lossFixture.xServer.injectPointerButtonPress(Pointer.Button.BUTTON_LEFT) }

        clearMocks(lossFixture.xServer, answers = false)
        every { lossFixture.pointer.isButtonPressed(Pointer.Button.BUTTON_LEFT) } returns true
        lossFixture.view.onPointerCaptureChange(false)
        verify { lossFixture.xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_LEFT) }

        lossFixture.view.onCapturedPointer(
            lossFixture.view,
            obtainMultiTouchEvent(
                MotionEvent.ACTION_MOVE,
                listOf(Triple(0, 180f, 100f), Triple(1, 100f, 500f)),
                InputDevice.SOURCE_TOUCHPAD,
                pogoDevice,
            ),
        )
        verify(exactly = 0) { lossFixture.xServer.injectPointerMoveDelta(any(), any()) }

        // Case 2: setTouchpadRotationMode mid-drag
        val modeFixture = createView(mode = TouchpadRotationMode.ROTATE_90_CCW)
        every { modeFixture.pointer.isButtonPressed(Pointer.Button.BUTTON_LEFT) } returns false
        startWideTwoFingerLeftDrag(modeFixture.view, pogoDevice)
        verify { modeFixture.xServer.injectPointerButtonPress(Pointer.Button.BUTTON_LEFT) }

        clearMocks(modeFixture.xServer, answers = false)
        every { modeFixture.pointer.isButtonPressed(Pointer.Button.BUTTON_LEFT) } returns true
        modeFixture.view.touchpadRotationMode = TouchpadRotationMode.OFF
        verify { modeFixture.xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_LEFT) }

        modeFixture.view.onCapturedPointer(
            modeFixture.view,
            obtainMultiTouchEvent(
                MotionEvent.ACTION_MOVE,
                listOf(Triple(0, 180f, 100f), Triple(1, 100f, 500f)),
                InputDevice.SOURCE_TOUCHPAD,
                pogoDevice,
            ),
        )
        verify(exactly = 0) { modeFixture.xServer.injectPointerMoveDelta(any(), any()) }
    }

    @Test
    fun interleavedTouchscreenDuringCapturedStroke_cancelsPriorStreamWithoutLeakOrNegativeWarp() {
        val fixture = createView(mode = TouchpadRotationMode.ROTATE_90_CCW)
        fixture.view.setMoveCursorToTouchpoint(true)
        val pogoDevice = mockDevice(InputDevice.SOURCE_TOUCHPAD or InputDevice.SOURCE_KEYBOARD)
        val touchscreenDevice = mockDevice(InputDevice.SOURCE_TOUCHSCREEN)

        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_DOWN, 100f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice),
        )
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_MOVE, 140f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice),
        )
        verify { fixture.xServer.injectPointerMoveDelta(0, match { it < 0 }) }

        // Touchscreen finger arrives mid-stroke and cancels the captured stream cleanly
        clearMocks(fixture.xServer, answers = false)
        fixture.view.onTouchEvent(
            obtainEvent(MotionEvent.ACTION_DOWN, 300f, 300f, InputDevice.SOURCE_TOUCHSCREEN, touchscreenDevice),
        )
        // Residual captured events arriving mid-touchscreen stroke must be discarded before collision cleanup
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_MOVE, 160f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice),
        )
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainMultiTouchEvent(
                MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                listOf(Triple(0, 160f, 100f), Triple(1, 160f, 150f)),
                InputDevice.SOURCE_TOUCHPAD,
                pogoDevice,
            ),
        )
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainMultiTouchEvent(
                MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                listOf(Triple(0, 160f, 100f), Triple(1, 160f, 150f)),
                InputDevice.SOURCE_TOUCHPAD,
                pogoDevice,
            ),
        )
        fixture.view.onTouchEvent(
            obtainEvent(MotionEvent.ACTION_MOVE, 350f, 320f, InputDevice.SOURCE_TOUCHSCREEN, touchscreenDevice),
        )
        fixture.view.onTouchEvent(
            obtainEvent(MotionEvent.ACTION_UP, 350f, 320f, InputDevice.SOURCE_TOUCHSCREEN, touchscreenDevice),
        )
        verify { fixture.xServer.injectPointerMove(350, 320) }
        verify(exactly = 0) { fixture.xServer.injectPointerMove(match { it < 0 }, any()) }
        verify(exactly = 0) { fixture.xServer.injectPointerMove(any(), match { it < 0 }) }
        verify(exactly = 0) { fixture.xServer.injectPointerMoveDelta(any(), any()) }

        // Trailing captured MOVE with no active finger must not emit any move or warp
        clearMocks(fixture.xServer, answers = false)
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_MOVE, 160f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice),
        )
        verify(exactly = 0) { fixture.xServer.injectPointerMove(any(), any()) }
        verify(exactly = 0) { fixture.xServer.injectPointerMoveDelta(any(), any()) }

        // A fresh captured touchpad stroke rotates cleanly with no numFingers leak
        clearMocks(fixture.xServer, answers = false)
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_DOWN, 100f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice),
        )
        fixture.view.onCapturedPointer(
            fixture.view,
            obtainEvent(MotionEvent.ACTION_MOVE, 140f, 100f, InputDevice.SOURCE_TOUCHPAD, pogoDevice),
        )
        verify { fixture.xServer.injectPointerMoveDelta(0, match { it < 0 }) }
        verify(exactly = 0) { fixture.xServer.injectPointerMove(any(), any()) }
    }

    private fun startWideTwoFingerLeftDrag(view: CapturingTouchpadView, device: InputDevice) {
        view.onCapturedPointer(
            view,
            obtainMultiTouchEvent(
                MotionEvent.ACTION_DOWN,
                listOf(Triple(0, 100f, 100f)),
                InputDevice.SOURCE_TOUCHPAD,
                device,
            ),
        )
        view.onCapturedPointer(
            view,
            obtainMultiTouchEvent(
                MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                listOf(Triple(0, 100f, 100f), Triple(1, 100f, 500f)),
                InputDevice.SOURCE_TOUCHPAD,
                device,
            ),
        )
        view.onCapturedPointer(
            view,
            obtainMultiTouchEvent(
                MotionEvent.ACTION_MOVE,
                listOf(Triple(0, 120f, 100f), Triple(1, 100f, 500f)),
                InputDevice.SOURCE_TOUCHPAD,
                device,
            ),
        )
    }
}
