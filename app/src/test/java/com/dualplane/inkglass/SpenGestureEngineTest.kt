package com.dualplane.inkglass

import com.dualplane.inkglass.overlay.OverlayCoexistenceProtocol
import com.dualplane.inkglass.overlay.SpenGestureEngine
import com.dualplane.inkglass.overlay.SpenGestureEngine.Action
import com.dualplane.inkglass.overlay.SpenGestureEngine.ModeSwitchGesture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpenGestureEngineTest {

    @Test
    fun hoverDoubleClickFiresImmediatelyOnPress2EvenAt450ms() {
        val eng = SpenGestureEngine()
        // Click 1
        assertEquals(Action.NONE, eng.onHoverButtonState(true, 1000L, ModeSwitchGesture.SMART_HYBRID, true))
        assertEquals(Action.NONE, eng.onHoverButtonState(false, 1120L, ModeSwitchGesture.SMART_HYBRID, true))
        assertTrue(eng.hasPendingSingleHoverClick())
        // Click 2 pressed 450ms after Release 1 -> MUST toggle immediately & cancel pending Air Command yield!
        assertEquals(Action.TOGGLE_MODE, eng.onHoverButtonState(true, 1570L, ModeSwitchGesture.SMART_HYBRID, true))
        assertFalse(eng.hasPendingSingleHoverClick())
        // Release 2 must NOT re-arm single-click yield
        assertEquals(Action.NONE, eng.onHoverButtonState(false, 1700L, ModeSwitchGesture.SMART_HYBRID, true))
        assertFalse(eng.hasPendingSingleHoverClick())
        assertEquals(Action.NONE, eng.onPendingSingleHoverClickExpired(2500L, true))
    }

    @Test
    fun singleHoverClickYieldsToAirCommandOnlyAfterFullWindow() {
        val eng = SpenGestureEngine()
        assertEquals(Action.NONE, eng.onHoverButtonState(true, 1000L, ModeSwitchGesture.SMART_HYBRID, true))
        assertEquals(Action.NONE, eng.onHoverButtonState(false, 1100L, ModeSwitchGesture.SMART_HYBRID, true))
        assertTrue(eng.hasPendingSingleHoverClick())
        assertEquals(Action.NONE, eng.onPendingSingleHoverClickExpired(1550L, true))
        assertEquals(Action.YIELD_NATIVE_SPEN, eng.onPendingSingleHoverClickExpired(1720L, true))
    }

    @Test
    fun smartHybridButtonQuickTapTogglesButBarrelDragErases() {
        val eng = SpenGestureEngine()
        // Quick tap with barrel button held -> TOGGLE_MODE
        assertFalse(eng.onTipDown(300f, 300f, barrelHeld = true, nowMs = 2000L, profile = ModeSwitchGesture.SMART_HYBRID))
        eng.onTipMove(306f, 304f)
        assertEquals(
            Action.TOGGLE_MODE,
            eng.onTipUp(306f, 304f, density = 2f, barrelHeld = true, nowMs = 2120L, profile = ModeSwitchGesture.SMART_HYBRID, nativeCoexistence = true)
        )
        // Drag >20dp with barrel button held -> NONE (barrel eraser stays active)
        eng.onTipDown(300f, 300f, barrelHeld = true, nowMs = 3000L, profile = ModeSwitchGesture.SMART_HYBRID)
        eng.onTipMove(420f, 300f)
        assertEquals(
            Action.NONE,
            eng.onTipUp(420f, 300f, density = 2f, barrelHeld = true, nowMs = 3150L, profile = ModeSwitchGesture.SMART_HYBRID, nativeCoexistence = true)
        )
    }

    @Test
    fun clickThenTapSuppressesDotAndTogglesMode() {
        val eng = SpenGestureEngine()
        assertEquals(Action.NONE, eng.onHoverButtonState(true, 1000L, ModeSwitchGesture.CLICK_THEN_TAP, true))
        assertEquals(Action.NONE, eng.onHoverButtonState(false, 1080L, ModeSwitchGesture.CLICK_THEN_TAP, true))
        assertTrue(eng.onTipDown(400f, 500f, barrelHeld = false, nowMs = 1280L, profile = ModeSwitchGesture.CLICK_THEN_TAP))
        assertEquals(
            Action.TOGGLE_MODE,
            eng.onTipUp(405f, 502f, density = 2f, barrelHeld = false, nowMs = 1380L, profile = ModeSwitchGesture.CLICK_THEN_TAP, nativeCoexistence = true)
        )
    }

    @Test
    fun hoverLongPressTogglesAt420ms() {
        val eng = SpenGestureEngine()
        assertEquals(Action.NONE, eng.onHoverButtonState(true, 1000L, ModeSwitchGesture.HOVER_LONG_PRESS, true))
        assertEquals(Action.NONE, eng.onHoverButtonState(true, 1300L, ModeSwitchGesture.HOVER_LONG_PRESS, true))
        assertEquals(Action.TOGGLE_MODE, eng.onHoverButtonState(true, 1450L, ModeSwitchGesture.HOVER_LONG_PRESS, true))
        assertEquals(Action.NONE, eng.onHoverButtonState(false, 1600L, ModeSwitchGesture.HOVER_LONG_PRESS, true))
    }

    @Test
    fun quickNoteHoldBarrelDoubleTapYieldsWhenHoverDoubleClickProfileActive() {
        val eng = SpenGestureEngine()
        eng.onTipDown(500f, 500f, barrelHeld = true, nowMs = 1000L, profile = ModeSwitchGesture.HOVER_DOUBLE_CLICK)
        assertEquals(
            Action.NONE,
            eng.onTipUp(502f, 501f, density = 2f, barrelHeld = true, nowMs = 1090L, profile = ModeSwitchGesture.HOVER_DOUBLE_CLICK, nativeCoexistence = true)
        )
        eng.onTipDown(503f, 501f, barrelHeld = true, nowMs = 1200L, profile = ModeSwitchGesture.HOVER_DOUBLE_CLICK)
        assertEquals(
            Action.YIELD_NATIVE_SPEN,
            eng.onTipUp(504f, 502f, density = 2f, barrelHeld = true, nowMs = 1290L, profile = ModeSwitchGesture.HOVER_DOUBLE_CLICK, nativeCoexistence = true)
        )
    }

    @Test
    fun standbyStylusKeyDoubleClickWakesOnPress2() {
        val eng = SpenGestureEngine()
        assertEquals(Action.NONE, eng.onStylusKeyButton(true, 1000L, ModeSwitchGesture.SMART_HYBRID))
        assertEquals(Action.NONE, eng.onStylusKeyButton(false, 1100L, ModeSwitchGesture.SMART_HYBRID))
        assertEquals(Action.TOGGLE_MODE, eng.onStylusKeyButton(true, 1450L, ModeSwitchGesture.SMART_HYBRID))
        assertEquals(Action.NONE, eng.onStylusKeyButton(false, 1550L, ModeSwitchGesture.SMART_HYBRID))
    }

    @Test
    fun nativeSpenSystemPackagesRecognized() {
        assertTrue(OverlayCoexistenceProtocol.isNativeSpenSystemWindow("com.samsung.android.service.aircommand"))
        assertTrue(OverlayCoexistenceProtocol.isNativeSpenSystemWindow("xyz.inspoapps.spenpro"))
        assertFalse(OverlayCoexistenceProtocol.isNativeSpenSystemWindow("com.android.chrome"))
    }
}
