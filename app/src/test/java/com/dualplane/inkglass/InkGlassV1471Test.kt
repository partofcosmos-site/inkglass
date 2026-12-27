package com.dualplane.inkglass

import com.dualplane.inkglass.overlay.DualWindowOverlayHost
import com.dualplane.inkglass.overlay.SpenGestureEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v14.7.1 Regression Guards:
 * 1. Beam Auto-Receive must NEVER hijack InkGlass on Volume Up/Down open with stale or tiny relay payloads.
 * 2. S Pen hover double-click grace window keeps SOURCE_STYLUS alive through Samsung Air Command popup
 *    so Press #2 fires TOGGLE_MODE immediately while single-click still yields after 600ms.
 */
class InkGlassV1471Test {

    @Test
    fun beamAutoReceive_rejectsStaleOrTinyVerifyBotPayloadOnOpen() {
        val attachedAt = 1_798_408_000_000L
        assertFalse(
            DualWindowOverlayHost.shouldAutoReceiveBeam(
                metaId = "beam_1798405607711",
                lastLoadedId = "",
                metaTsMs = 1_798_405_607_711L,
                attachedAtMs = attachedAt,
                metaSizeBytes = 161L,
                metaDevice = "VerifyBot",
                localDevice = "SM-X610"
            )
        )
        assertFalse(
            DualWindowOverlayHost.shouldAutoReceiveBeam(
                metaId = "beam_probe",
                lastLoadedId = "",
                metaTsMs = attachedAt + 500L,
                attachedAtMs = attachedAt,
                metaSizeBytes = 161L,
                metaDevice = "VerifyBot",
                localDevice = "SM-X610"
            )
        )
        assertFalse(
            DualWindowOverlayHost.shouldAutoReceiveBeam(
                metaId = "beam_fresh_1",
                lastLoadedId = "beam_fresh_1",
                metaTsMs = attachedAt + 1000L,
                attachedAtMs = attachedAt,
                metaSizeBytes = 42_000L,
                metaDevice = "SM-M566B",
                localDevice = "SM-X610"
            )
        )
        assertTrue(
            DualWindowOverlayHost.shouldAutoReceiveBeam(
                metaId = "beam_fresh_2",
                lastLoadedId = "beam_fresh_1",
                metaTsMs = attachedAt + 1500L,
                attachedAtMs = attachedAt,
                metaSizeBytes = 64_000L,
                metaDevice = "SM-M566B",
                localDevice = "SM-X610"
            )
        )
    }

    @Test
    fun spenHoverDoubleClick_graceWindowStaysActiveForClick2ThenToggles() {
        val engine = SpenGestureEngine()
        val profile = SpenGestureEngine.ModeSwitchGesture.SMART_HYBRID

        assertEquals(SpenGestureEngine.Action.NONE, engine.onHoverButtonState(true, 1000L, profile, true))
        assertTrue(engine.isAwaitingSecondHoverClick(1050L))
        assertEquals(SpenGestureEngine.Action.NONE, engine.onHoverButtonState(false, 1100L, profile, true))

        // Samsung Air Command opens at 1160ms -> grace window MUST still be true!
        assertTrue(engine.isAwaitingSecondHoverClick(1160L))
        assertTrue(engine.isAwaitingSecondHoverClick(1550L))

        // Press #2 at 1400ms fires TOGGLE_MODE immediately!
        assertEquals(SpenGestureEngine.Action.TOGGLE_MODE, engine.onHoverButtonState(true, 1400L, profile, true))
        assertEquals(SpenGestureEngine.Action.NONE, engine.onHoverButtonState(false, 1480L, profile, true))
        assertFalse(engine.isAwaitingSecondHoverClick(1500L))
    }

    @Test
    fun spenSingleHoverClick_expiresGraceWindowAndYieldsToAirCommand() {
        val engine = SpenGestureEngine()
        val profile = SpenGestureEngine.ModeSwitchGesture.SMART_HYBRID

        engine.onHoverButtonState(true, 2000L, profile, true)
        engine.onHoverButtonState(false, 2080L, profile, true)
        assertTrue(engine.isAwaitingSecondHoverClick(2400L))
        assertFalse(engine.isAwaitingSecondHoverClick(2750L))
        assertEquals(SpenGestureEngine.Action.YIELD_NATIVE_SPEN, engine.onPendingSingleHoverClickExpired(2750L, true))
    }
}
