package com.dualplane.inkglass.overlay

import kotlin.math.abs

/**
 * Pure-Kotlin state machine for InkGlass Volume Up + Volume Down hardware triggers.
 *
 * Design invariants (v13.3.0):
 * 1. Quick simultaneous press (gap <= 180ms, held < 700ms) ALWAYS toggles InkGlass cleanly.
 * 2. When CTS hold is disabled, simultaneous press toggles InkGlass IMMEDIATELY on ACTION_DOWN (0ms release delay).
 * 3. When CTS hold is enabled, deliberate hold (>= 700ms) fires Circle to Search without hijacking normal InkGlass taps,
 *    and stays well below Android's 3000ms system Accessibility Shortcut.
 * 4. Vol Down barrel-button eraser arms at 210ms (> 180ms chord window), so pressing Vol Down slightly before Vol Up
 *    while the overlay is visible closes InkGlass instead of getting hijacked by the eraser.
 * 5. Self-healing stale-state guard (3500ms) + FLAG_CANCELED handling ensure a dropped ACTION_UP (e.g. from screen-off,
 *    CTS focus steal, or Samsung KeyCombinationManager) can NEVER permanently wedge volume keys or InkGlass.
 */
class VolumeChordStateMachine(
    private val callbacks: Callbacks,
    private val chordWindowMs: Long = VOL_CHORD_WINDOW_MS,
    private val chordHoldCtsMs: Long = VOL_CHORD_HOLD_CTS_MS,
    private val eraserArmMs: Long = VOL_DOWN_ERASER_ARM_MS,
    private val staleResetMs: Long = VOL_CHORD_STALE_RESET_MS
) {
    interface Callbacks {
        fun scheduleReplay(keyCode: Int, delayMs: Long)
        fun cancelPendingReplay()
        fun replayVolumeStep(keyCode: Int)

        fun scheduleChordHoldCts(delayMs: Long)
        fun cancelChordHoldCts()

        fun scheduleVolDownEraserArm(delayMs: Long)
        fun cancelVolDownEraserArm()
        fun engageVolDownEraser()
        fun disengageVolDownEraser()

        fun toggleInkGlassOverlay()
        fun launchCircleToSearch()
        fun onDebugEvent(event: String) = Unit
    }

    var volUpDownMs: Long = 0L
        private set
    var volDownDownMs: Long = 0L
        private set
    var chordStartMs: Long = 0L
        private set
    var chordConsumed: Boolean = false
        private set
    var chordHoldFired: Boolean = false
        private set
    var pendingReplayKey: Int = 0
        private set
    var volDownEraserArmed: Boolean = false
        private set
    var volDownArmScheduled: Boolean = false
        private set

    fun onKeyDown(
        keyCode: Int,
        nowMs: Long,
        repeatCount: Int,
        overlayVisible: Boolean,
        isActivelyTouchingCanvas: Boolean,
        ctsHoldEnabled: Boolean
    ): Boolean {
        if (keyCode != KEY_VOL_UP && keyCode != KEY_VOL_DOWN) return false

        // Self-heal stale chord / stuck key-down state if a previous ACTION_UP was dropped by the OS
        if (repeatCount == 0) {
            if (chordConsumed && chordStartMs > 0L && (nowMs - chordStartMs) > staleResetMs) {
                callbacks.onDebugEvent("stale_chord_reset:${nowMs - chordStartMs}ms")
                resetAll()
            } else {
                if (volUpDownMs > 0L && (nowMs - volUpDownMs) > staleResetMs) {
                    volUpDownMs = 0L
                }
                if (volDownDownMs > 0L && (nowMs - volDownDownMs) > staleResetMs) {
                    volDownDownMs = 0L
                }
            }
        }

        if (chordConsumed) {
            // Suppress key repeats while holding Vol Up + Vol Down chord
            return true
        }
        if (keyCode == KEY_VOL_DOWN && volDownEraserArmed && repeatCount > 0) {
            return true
        }
        if (repeatCount > 0) {
            if (keyCode == KEY_VOL_DOWN && overlayVisible) {
                cancelReplayInternal()
                engageEraserInternal()
                return true
            }
            cancelReplayInternal()
            callbacks.replayVolumeStep(keyCode)
            return true
        }

        if (keyCode == KEY_VOL_UP) volUpDownMs = nowMs else volDownDownMs = nowMs
        val otherMs = if (keyCode == KEY_VOL_UP) volDownDownMs else volUpDownMs

        if (otherMs > 0L && abs(nowMs - otherMs) <= chordWindowMs) {
            chordConsumed = true
            chordStartMs = nowMs
            cancelReplayInternal()
            disengageEraserInternal()

            if (!ctsHoldEnabled) {
                // Instant InkGlass toggle on ACTION_DOWN (zero release delay, zero CTS hijack)
                chordHoldFired = true
                callbacks.onDebugEvent("chord_instant_inkglass")
                callbacks.toggleInkGlassOverlay()
            } else {
                chordHoldFired = false
                callbacks.onDebugEvent("chord_armed_dual_action")
                callbacks.scheduleChordHoldCts(chordHoldCtsMs)
            }
            return true
        }

        chordConsumed = false
        chordStartMs = 0L

        // Phone-first Barrel Button Eraser: while overlay is visible, holding Vol Down switches to Eraser.
        // Arm delay (210ms) > chordWindowMs (180ms) so Vol Down + Vol Up to close InkGlass never races with eraser.
        if (keyCode == KEY_VOL_DOWN && overlayVisible) {
            if (isActivelyTouchingCanvas) {
                engageEraserInternal()
            } else {
                volDownArmScheduled = true
                callbacks.scheduleVolDownEraserArm(eraserArmMs)
            }
            return true
        }

        pendingReplayKey = keyCode
        callbacks.scheduleReplay(keyCode, chordWindowMs + 10L)
        return true
    }

    fun onKeyUp(
        keyCode: Int,
        nowMs: Long,
        isCanceled: Boolean = false
    ): Boolean {
        if (keyCode != KEY_VOL_UP && keyCode != KEY_VOL_DOWN) return false

        if (keyCode == KEY_VOL_UP) volUpDownMs = 0L else volDownDownMs = 0L

        if (chordConsumed) {
            callbacks.cancelChordHoldCts()
            if (!chordHoldFired) {
                chordHoldFired = true
                callbacks.onDebugEvent(
                    if (isCanceled) "chord_release_canceled_toggle_inkglass" else "chord_quick_toggle_inkglass"
                )
                callbacks.toggleInkGlassOverlay()
            }
            if (isCanceled || (volUpDownMs == 0L && volDownDownMs == 0L)) {
                volUpDownMs = 0L
                volDownDownMs = 0L
                chordConsumed = false
                chordHoldFired = false
                chordStartMs = 0L
            }
            return true
        }

        if (keyCode == KEY_VOL_DOWN) {
            if (volDownEraserArmed) {
                disengageEraserInternal()
                return true
            }
            if (volDownArmScheduled) {
                volDownArmScheduled = false
                callbacks.cancelVolDownEraserArm()
                if (!isCanceled) {
                    callbacks.replayVolumeStep(keyCode)
                }
                return true
            }
        }

        if (pendingReplayKey == keyCode) {
            cancelReplayInternal()
            if (!isCanceled) {
                callbacks.replayVolumeStep(keyCode)
            }
        }
        return true
    }

    fun onReplayTimeout(keyCode: Int) {
        if (!chordConsumed && pendingReplayKey == keyCode) {
            pendingReplayKey = 0
            callbacks.replayVolumeStep(keyCode)
        }
    }

    fun onChordHoldCtsTimeout() {
        if (chordConsumed && !chordHoldFired && volUpDownMs > 0L && volDownDownMs > 0L) {
            chordHoldFired = true
            callbacks.onDebugEvent("chord_hold_fire_cts")
            callbacks.launchCircleToSearch()
        }
    }

    fun onVolDownEraserArmTimeout(overlayVisible: Boolean) {
        volDownArmScheduled = false
        if (!chordConsumed && volDownDownMs > 0L && overlayVisible) {
            engageEraserInternal()
        }
    }

    fun onOverlayHidden() {
        disengageEraserInternal()
    }

    fun resetAll() {
        cancelReplayInternal()
        callbacks.cancelChordHoldCts()
        disengageEraserInternal()
        volUpDownMs = 0L
        volDownDownMs = 0L
        chordStartMs = 0L
        chordConsumed = false
        chordHoldFired = false
    }

    private fun cancelReplayInternal() {
        pendingReplayKey = 0
        callbacks.cancelPendingReplay()
    }

    private fun engageEraserInternal() {
        volDownArmScheduled = false
        callbacks.cancelVolDownEraserArm()
        if (volDownEraserArmed) return
        volDownEraserArmed = true
        callbacks.engageVolDownEraser()
    }

    private fun disengageEraserInternal() {
        volDownArmScheduled = false
        callbacks.cancelVolDownEraserArm()
        if (!volDownEraserArmed) return
        volDownEraserArmed = false
        callbacks.disengageVolDownEraser()
    }

    companion object {
        const val KEY_VOL_UP = 24       // KeyEvent.KEYCODE_VOLUME_UP
        const val KEY_VOL_DOWN = 25     // KeyEvent.KEYCODE_VOLUME_DOWN
        const val VOL_CHORD_WINDOW_MS = 180L
        const val VOL_CHORD_HOLD_CTS_MS = 700L
        const val VOL_DOWN_ERASER_ARM_MS = 210L
        const val VOL_CHORD_STALE_RESET_MS = 3500L
    }
}
