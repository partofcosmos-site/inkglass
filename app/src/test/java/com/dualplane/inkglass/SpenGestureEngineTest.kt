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
    fun hoverDoubleClickTogglesModeWithoutTriggeringSingleClickYield() {
        val eng = SpenGestureEngine()
        assertEquals(Action.NONE, eng.onHoverButtonState(true, 1000L, ModeSwitchGesture.HOVER_DOUBLE_CLICK, true))
        assertEquals(Action.NONE, eng.onHoverButtonState(false, 1080L, ModeSwitchGesture.HOVER_DOUBLE_CLICK, true))
        assertTrue(eng.hasPendingSingleHoverClick())
        assertEquals(Action.NONE, eng.onHoverButtonState(true, 1200L, ModeSwitchGesture.HOVER_DOUBLE_CLICK, true))
        assertEquals(Action.TOGGLE_MODE, eng.onHoverButtonState(false, 1270L, ModeSwitchGesture.HOVER_DOUBLE_CLICK, true))
        assertFalse(eng.hasPendingSingleHoverClick())
    }

    @Test
    fun hoverSingleClickYieldsToNativeAirCommandAfterWindowExpires() {
        val eng = SpenGestureEngine()
        assertEquals(Action.NONE, eng.onHoverButtonState(true, 1000L, ModeSwitchGesture.HOVER_DOUBLE_CLICK, true))
        assertEquals(Action.NONE, eng.onHoverButtonState(false, 1090L, ModeSwitchGesture.HOVER_DOUBLE_CLICK, true))
        assertEquals(Action.NONE, eng.onPendingSingleHoverClickExpired(1200L, true))
        assertEquals(Action.YIELD_NATIVE_SPEN, eng.onPendingSingleHoverClickExpired(1500L, true))
    }

    @Test
    fun clickThenTapTogglesOnQuickTapAndIgnoresLongDrag() {
        val eng = SpenGestureEngine()
        // Arm with hover click
        eng.onHoverButtonState(true, 1000L, ModeSwitchGesture.CLICK_THEN_TAP, true)
        eng.onHoverButtonState(false, 1070L, ModeSwitchGesture.CLICK_THEN_TAP, true)
        // Quick tap within 380ms
        assertTrue(eng.onTipDown(100f, 100f, barrelHeld = false, nowMs = 1200L, profile = ModeSwitchGesture.CLICK_THEN_TAP))
        assertEquals(Action.TOGGLE_MODE, eng.onTipUp(106f, 104f, density = 2f, barrelHeld = false, nowMs = 1280L, profile = ModeSwitchGesture.CLICK_THEN_TAP, nativeCoexistence = true))

        // Arm again, but drag far -> must NOT toggle
        eng.onHoverButtonState(true, 2000L, ModeSwitchGesture.CLICK_THEN_TAP, true)
        eng.onHoverButtonState(false, 2060L, ModeSwitchGesture.CLICK_THEN_TAP, true)
        eng.onTipDown(100f, 100f, barrelHeld = false, nowMs = 2150L, profile = ModeSwitchGesture.CLICK_THEN_TAP)
        eng.onTipMove(250f, 100f)
        assertEquals(Action.NONE, eng.onTipUp(250f, 100f, density = 2f, barrelHeld = false, nowMs = 2230L, profile = ModeSwitchGesture.CLICK_THEN_TAP, nativeCoexistence = true))
    }

    @Test
    fun hoverLongPressTogglesAt420ms() {
        val eng = SpenGestureEngine()
        assertEquals(Action.NONE, eng.onHoverButtonState(true, 1000L, ModeSwitchGesture.HOVER_LONG_PRESS, true))
        assertEquals(Action.NONE, eng.onHoverButtonState(true, 1300L, ModeSwitchGesture.HOVER_LONG_PRESS, true))
        assertEquals(Action.TOGGLE_MODE, eng.onHoverButtonState(true, 1450L, ModeSwitchGesture.HOVER_LONG_PRESS, true))
        // Release after already firing must not double-fire
        assertEquals(Action.NONE, eng.onHoverButtonState(false, 1520L, ModeSwitchGesture.HOVER_LONG_PRESS, true))
    }

    @Test
    fun holdButtonSingleTapTogglesWhileBarrelDragRemainsEraser() {
        val eng = SpenGestureEngine()
        // Quick tap with barrel held -> toggle
        eng.onTipDown(200f, 200f, barrelHeld = true, nowMs = 1000L, profile = ModeSwitchGesture.BUTTON_SINGLE_TAP)
        assertEquals(Action.TOGGLE_MODE, eng.onTipUp(205f, 203f, density = 2f, barrelHeld = true, nowMs = 1120L, profile = ModeSwitchGesture.BUTTON_SINGLE_TAP, nativeCoexistence = true))

        // Drag >18dp with barrel held -> NOT toggle (stays Eraser!)
        eng.onTipDown(200f, 200f, barrelHeld = true, nowMs = 2000L, profile = ModeSwitchGesture.BUTTON_SINGLE_TAP)
        eng.onTipMove(320f, 200f)
        assertEquals(Action.NONE, eng.onTipUp(320f, 200f, density = 2f, barrelHeld = true, nowMs = 2150L, profile = ModeSwitchGesture.BUTTON_SINGLE_TAP, nativeCoexistence = true))
    }

    @Test
    fun barrelDoubleTapYieldsToNativeQuickNoteWhenCoexistenceEnabled() {
        val eng = SpenGestureEngine()
        eng.onTipDown(300f, 300f, barrelHeld = true, nowMs = 1000L, profile = ModeSwitchGesture.HOVER_DOUBLE_CLICK)
        assertEquals(Action.NONE, eng.onTipUp(302f, 302f, density = 2f, barrelHeld = true, nowMs = 1070L, profile = ModeSwitchGesture.HOVER_DOUBLE_CLICK, nativeCoexistence = true))
        eng.onTipDown(305f, 305f, barrelHeld = true, nowMs = 1220L, profile = ModeSwitchGesture.HOVER_DOUBLE_CLICK)
        assertEquals(Action.YIELD_NATIVE_SPEN, eng.onTipUp(306f, 306f, density = 2f, barrelHeld = true, nowMs = 1290L, profile = ModeSwitchGesture.HOVER_DOUBLE_CLICK, nativeCoexistence = true))
    }

    @Test
    fun standbyStylusKeyButtonDoubleClickWakesDrawMode() {
        val eng = SpenGestureEngine()
        assertEquals(Action.NONE, eng.onStylusKeyButton(true, 1000L, ModeSwitchGesture.HOVER_DOUBLE_CLICK))
        assertEquals(Action.NONE, eng.onStylusKeyButton(false, 1080L, ModeSwitchGesture.HOVER_DOUBLE_CLICK))
        assertEquals(Action.NONE, eng.onStylusKeyButton(true, 1210L, ModeSwitchGesture.HOVER_DOUBLE_CLICK))
        assertEquals(Action.TOGGLE_MODE, eng.onStylusKeyButton(false, 1270L, ModeSwitchGesture.HOVER_DOUBLE_CLICK))
    }

    @Test
    fun nativeAirCommandWindowIsRecognizedForAutoYield() {
        assertTrue(OverlayCoexistenceProtocol.isNativeSpenSystemWindow("com.samsung.android.service.aircommand"))
        assertTrue(OverlayCoexistenceProtocol.isNativeSpenSystemWindow("xyz.inspoapps.spenpro"))
        assertFalse(OverlayCoexistenceProtocol.isNativeSpenSystemWindow("org.mozilla.fenix"))
    }
}
