package com.dualplane.inkglass

import com.dualplane.inkglass.overlay.VolumeChordStateMachine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VolumeChordStateMachineTest {

    private class FakeCallbacks : VolumeChordStateMachine.Callbacks {
        var inkGlassToggles = 0
        var ctsLaunches = 0
        val replayedKeys = mutableListOf<Int>()
        var eraserEngaged = false
        var scheduledReplayKey: Int? = null
        var scheduledCtsDelayMs: Long? = null
        var scheduledEraserDelayMs: Long? = null

        override fun scheduleReplay(keyCode: Int, delayMs: Long) { scheduledReplayKey = keyCode }
        override fun cancelPendingReplay() { scheduledReplayKey = null }
        override fun replayVolumeStep(keyCode: Int) { replayedKeys.add(keyCode) }

        override fun scheduleChordHoldCts(delayMs: Long) { scheduledCtsDelayMs = delayMs }
        override fun cancelChordHoldCts() { scheduledCtsDelayMs = null }

        override fun scheduleVolDownEraserArm(delayMs: Long) { scheduledEraserDelayMs = delayMs }
        override fun cancelVolDownEraserArm() { scheduledEraserDelayMs = null }
        override fun engageVolDownEraser() { eraserEngaged = true }
        override fun disengageVolDownEraser() { eraserEngaged = false }

        override fun toggleInkGlassOverlay() { inkGlassToggles++ }
        override fun launchCircleToSearch() { ctsLaunches++ }
    }

    @Test
    fun firmPress420msTogglesInkGlassNotCts() {
        val cb = FakeCallbacks()
        val sm = VolumeChordStateMachine(cb)

        // Human firm two-finger chord held for 420ms (used to be hijacked by v13.2.0's 320ms CTS hold!)
        sm.onKeyDown(VolumeChordStateMachine.KEY_VOL_UP, 1000L, 0, overlayVisible = false, isActivelyTouchingCanvas = false, ctsHoldEnabled = true)
        sm.onKeyDown(VolumeChordStateMachine.KEY_VOL_DOWN, 1050L, 0, overlayVisible = false, isActivelyTouchingCanvas = false, ctsHoldEnabled = true)
        assertEquals(VolumeChordStateMachine.VOL_CHORD_HOLD_CTS_MS, cb.scheduledCtsDelayMs)

        // Release at +420ms (< 700ms) -> MUST toggle InkGlass, NOT CTS
        sm.onKeyUp(VolumeChordStateMachine.KEY_VOL_UP, 1470L)
        sm.onKeyUp(VolumeChordStateMachine.KEY_VOL_DOWN, 1495L)

        assertEquals(1, cb.inkGlassToggles)
        assertEquals(0, cb.ctsLaunches)
        assertTrue(cb.replayedKeys.isEmpty())
        assertFalse(sm.chordConsumed)
    }

    @Test
    fun deliberateHold700msFiresCtsWithoutTogglingInkGlass() {
        val cb = FakeCallbacks()
        val sm = VolumeChordStateMachine(cb)

        sm.onKeyDown(VolumeChordStateMachine.KEY_VOL_UP, 1000L, 0, overlayVisible = false, isActivelyTouchingCanvas = false, ctsHoldEnabled = true)
        sm.onKeyDown(VolumeChordStateMachine.KEY_VOL_DOWN, 1040L, 0, overlayVisible = false, isActivelyTouchingCanvas = false, ctsHoldEnabled = true)
        sm.onChordHoldCtsTimeout()

        assertEquals(1, cb.ctsLaunches)
        assertEquals(0, cb.inkGlassToggles)

        // Release after CTS fired -> must NOT toggle InkGlass or replay volume
        sm.onKeyUp(VolumeChordStateMachine.KEY_VOL_UP, 1800L)
        sm.onKeyUp(VolumeChordStateMachine.KEY_VOL_DOWN, 1820L)

        assertEquals(1, cb.ctsLaunches)
        assertEquals(0, cb.inkGlassToggles)
        assertTrue(cb.replayedKeys.isEmpty())
        assertFalse(sm.chordConsumed)
    }

    @Test
    fun ctsHoldDisabledTogglesInkGlassImmediatelyOnPress() {
        val cb = FakeCallbacks()
        val sm = VolumeChordStateMachine(cb)

        sm.onKeyDown(VolumeChordStateMachine.KEY_VOL_UP, 1000L, 0, overlayVisible = false, isActivelyTouchingCanvas = false, ctsHoldEnabled = false)
        sm.onKeyDown(VolumeChordStateMachine.KEY_VOL_DOWN, 1060L, 0, overlayVisible = false, isActivelyTouchingCanvas = false, ctsHoldEnabled = false)

        // Instant toggle on ACTION_DOWN without waiting for ACTION_UP
        assertEquals(1, cb.inkGlassToggles)
        assertEquals(0, cb.ctsLaunches)
        assertEquals(null, cb.scheduledCtsDelayMs)

        // Release must NOT double-toggle
        sm.onKeyUp(VolumeChordStateMachine.KEY_VOL_UP, 1300L)
        sm.onKeyUp(VolumeChordStateMachine.KEY_VOL_DOWN, 1320L)
        assertEquals(1, cb.inkGlassToggles)
        assertFalse(sm.chordConsumed)
    }

    @Test
    fun volDownFirstWhileOverlayVisibleClosesInkGlassWithoutEraserRace() {
        val cb = FakeCallbacks()
        val sm = VolumeChordStateMachine(cb)

        // Overlay is open; user presses Vol Down 150ms before Vol Up (eraser arms at 210ms > 180ms chord window)
        sm.onKeyDown(VolumeChordStateMachine.KEY_VOL_DOWN, 2000L, 0, overlayVisible = true, isActivelyTouchingCanvas = false, ctsHoldEnabled = true)
        assertFalse(cb.eraserEngaged)
        sm.onKeyDown(VolumeChordStateMachine.KEY_VOL_UP, 2150L, 0, overlayVisible = true, isActivelyTouchingCanvas = false, ctsHoldEnabled = true)
        sm.onKeyUp(VolumeChordStateMachine.KEY_VOL_DOWN, 2260L)
        sm.onKeyUp(VolumeChordStateMachine.KEY_VOL_UP, 2280L)

        assertEquals(1, cb.inkGlassToggles)
        assertFalse(cb.eraserEngaged)
        assertTrue(cb.replayedKeys.isEmpty())
    }

    @Test
    fun droppedActionUpSelfHealsInsteadOfWedgingVolumeKeys() {
        val cb = FakeCallbacks()
        val sm = VolumeChordStateMachine(cb)

        // Start chord + CTS fires, then OS drops BOTH ACTION_UP events (focus stolen by Google overlay)
        sm.onKeyDown(VolumeChordStateMachine.KEY_VOL_UP, 1000L, 0, overlayVisible = false, isActivelyTouchingCanvas = false, ctsHoldEnabled = true)
        sm.onKeyDown(VolumeChordStateMachine.KEY_VOL_DOWN, 1020L, 0, overlayVisible = false, isActivelyTouchingCanvas = false, ctsHoldEnabled = true)
        sm.onChordHoldCtsTimeout()
        assertTrue(sm.chordConsumed)

        // 4 seconds later, user presses Vol Up + Vol Down for InkGlass -> stale state MUST auto-reset!
        sm.onKeyDown(VolumeChordStateMachine.KEY_VOL_UP, 5100L, 0, overlayVisible = false, isActivelyTouchingCanvas = false, ctsHoldEnabled = true)
        assertFalse(sm.chordConsumed)
        sm.onKeyDown(VolumeChordStateMachine.KEY_VOL_DOWN, 5140L, 0, overlayVisible = false, isActivelyTouchingCanvas = false, ctsHoldEnabled = true)
        sm.onKeyUp(VolumeChordStateMachine.KEY_VOL_UP, 5250L)
        sm.onKeyUp(VolumeChordStateMachine.KEY_VOL_DOWN, 5270L)

        assertEquals(1, cb.inkGlassToggles)
        assertEquals(1, cb.ctsLaunches)
        assertFalse(sm.chordConsumed)
    }

    @Test
    fun canceledKeyUpAfterCtsDoesNotDoubleFireOrWedge() {
        val cb = FakeCallbacks()
        val sm = VolumeChordStateMachine(cb)

        sm.onKeyDown(VolumeChordStateMachine.KEY_VOL_UP, 1000L, 0, overlayVisible = false, isActivelyTouchingCanvas = false, ctsHoldEnabled = true)
        sm.onKeyDown(VolumeChordStateMachine.KEY_VOL_DOWN, 1020L, 0, overlayVisible = false, isActivelyTouchingCanvas = false, ctsHoldEnabled = true)
        sm.onChordHoldCtsTimeout()

        // OS sends FLAG_CANCELED for Vol Up and drops Vol Down
        sm.onKeyUp(VolumeChordStateMachine.KEY_VOL_UP, 1750L, isCanceled = true)
        assertFalse(sm.chordConsumed)
        assertEquals(0, cb.inkGlassToggles)

        // Next single Vol Up tap works immediately
        sm.onKeyDown(VolumeChordStateMachine.KEY_VOL_UP, 2000L, 0, overlayVisible = false, isActivelyTouchingCanvas = false, ctsHoldEnabled = true)
        sm.onKeyUp(VolumeChordStateMachine.KEY_VOL_UP, 2060L)
        assertEquals(listOf(VolumeChordStateMachine.KEY_VOL_UP), cb.replayedKeys)
    }

    @Test
    fun lateOverlapHold280msPromotesToCts() {
        val cb = FakeCallbacks()
        val sm = VolumeChordStateMachine(cb)

        // Key 1 pressed at t=1000, replay fires at 1190, Key 2 lands at t=1280 while Key 1 is STILL held
        sm.onKeyDown(VolumeChordStateMachine.KEY_VOL_UP, 1000L, 0, overlayVisible = false, isActivelyTouchingCanvas = false, ctsHoldEnabled = true)
        sm.onReplayTimeout(VolumeChordStateMachine.KEY_VOL_UP)
        sm.onKeyDown(VolumeChordStateMachine.KEY_VOL_DOWN, 1280L, 0, overlayVisible = false, isActivelyTouchingCanvas = false, ctsHoldEnabled = true)

        assertTrue(sm.chordConsumed)
        assertTrue(sm.lateOverlapChord)
        assertEquals(VolumeChordStateMachine.VOL_CHORD_LATE_HOLD_CTS_MS, cb.scheduledCtsDelayMs)

        sm.onChordHoldCtsTimeout()
        assertEquals(1, cb.ctsLaunches)
        assertEquals(0, cb.inkGlassToggles)

        sm.onKeyUp(VolumeChordStateMachine.KEY_VOL_UP, 1800L)
        sm.onKeyUp(VolumeChordStateMachine.KEY_VOL_DOWN, 1820L)
        assertFalse(sm.chordConsumed)
        assertEquals(0, cb.inkGlassToggles)
    }

    @Test
    fun lateOverlapEarlyReleaseDoesNotHijackInkGlass() {
        val cb = FakeCallbacks()
        val sm = VolumeChordStateMachine(cb)

        sm.onKeyDown(VolumeChordStateMachine.KEY_VOL_UP, 1000L, 0, overlayVisible = false, isActivelyTouchingCanvas = false, ctsHoldEnabled = true)
        sm.onReplayTimeout(VolumeChordStateMachine.KEY_VOL_UP)
        sm.onKeyDown(VolumeChordStateMachine.KEY_VOL_DOWN, 1300L, 0, overlayVisible = false, isActivelyTouchingCanvas = false, ctsHoldEnabled = true)
        sm.onKeyUp(VolumeChordStateMachine.KEY_VOL_UP, 1450L)
        sm.onKeyUp(VolumeChordStateMachine.KEY_VOL_DOWN, 1470L)

        assertEquals(0, cb.ctsLaunches)
        assertEquals(0, cb.inkGlassToggles)
        assertFalse(sm.chordConsumed)
    }

    @Test
    fun stylusTabletNeverHijacksVolDownAsPhoneEraser() {
        val cb = FakeCallbacks()
        val sm = VolumeChordStateMachine(cb)

        sm.onKeyDown(
            VolumeChordStateMachine.KEY_VOL_DOWN,
            1000L,
            0,
            overlayVisible = true,
            isActivelyTouchingCanvas = false,
            ctsHoldEnabled = true,
            allowVolDownEraser = false
        )
        assertEquals(VolumeChordStateMachine.KEY_VOL_DOWN, cb.scheduledReplayKey)
        assertFalse(cb.eraserEngaged)
        sm.onKeyDown(
            VolumeChordStateMachine.KEY_VOL_DOWN,
            1250L,
            1,
            overlayVisible = true,
            isActivelyTouchingCanvas = false,
            ctsHoldEnabled = true,
            allowVolDownEraser = false
        )
        assertFalse(cb.eraserEngaged)
        assertEquals(listOf(VolumeChordStateMachine.KEY_VOL_DOWN), cb.replayedKeys)
    }
}
