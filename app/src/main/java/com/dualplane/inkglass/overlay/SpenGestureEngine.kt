package com.dualplane.inkglass.overlay

import kotlin.math.hypot

/**
 * Pure-Kotlin state machine for zero-conflict S Pen mode switching (S Pen Draw <-> Standby)
 * and Native Samsung S Pen Coexistence on passive Wacom EMR devices (Galaxy Tab S9 FE+, One UI 9 / Android 17).
 *
 * v14.6.1 Critical Hardware Fix:
 * - Fires TOGGLE_MODE immediately on Press #2 of a hover double-click (within 600ms of Release #1)
 *   instead of waiting for Release #2, AND cancels any pending single-click native yield on Press #2.
 *   This eliminates the race where click #2 was handed to Samsung Air Command (Air_Cmd(Floating)).
 * - Default SMART_HYBRID profile supports BOTH Hover Double-Click AND Hold-Button + Quick Single Tap
 *   simultaneously, while preserving Hold-Button + Drag (>20dp) as the Barrel Eraser.
 */
class SpenGestureEngine {

    enum class ModeSwitchGesture(val id: String, val label: String, val summary: String) {
        SMART_HYBRID(
            id = "SMART_HYBRID",
            label = "2\u00D7 Hover / Btn+Tap",
            summary = "Hover double-click OR hold barrel + quick tap to toggle S Pen \u2194 Standby (drag still erases)"
        ),
        HOVER_DOUBLE_CLICK(
            id = "HOVER_DOUBLE_CLICK",
            label = "Hover 2\u00D7 Click",
            summary = "Hover near screen & double-click S Pen barrel button to toggle S Pen \u2194 Standby"
        ),
        CLICK_THEN_TAP(
            id = "CLICK_THEN_TAP",
            label = "Click \u2192 Tap",
            summary = "Click S Pen barrel button while hovering, then quick-tap screen to toggle mode"
        ),
        HOVER_LONG_PRESS(
            id = "HOVER_LONG_PRESS",
            label = "Hover Long-Press",
            summary = "Hover near screen & hold S Pen barrel button (0.42s) to toggle S Pen \u2194 Standby"
        ),
        BUTTON_SINGLE_TAP(
            id = "BUTTON_SINGLE_TAP",
            label = "Hold + Quick Tap",
            summary = "Hold S Pen barrel button & single-tap screen (no drag) to toggle mode; drag still erases"
        ),
        OFF(
            id = "OFF",
            label = "Off (Pill Only)",
            summary = "Use the on-screen mode pill or edge strip to switch between S Pen & Standby"
        );

        fun next(): ModeSwitchGesture {
            val all = entries
            return all[(ordinal + 1) % all.size]
        }

        companion object {
            fun fromId(id: String?): ModeSwitchGesture =
                entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: SMART_HYBRID
        }
    }

    enum class Action {
        NONE,
        TOGGLE_MODE,
        YIELD_NATIVE_SPEN
    }

    companion object {
        const val DOUBLE_CLICK_WINDOW_MS = 600L
        const val LONG_PRESS_MIN_MS = 420L
        const val CLICK_THEN_TAP_WINDOW_MS = 450L
        const val QUICK_TAP_MAX_MS = 280L
        const val QUICK_TAP_MAX_DRIFT_DP = 20f
        const val CLICK_TAP_MAX_DRIFT_DP = 22f
        const val QUICK_NOTE_DOUBLE_TAP_MS = 380L
        const val TOGGLE_COOLDOWN_MS = 450L
    }

    private var hoverButtonDown = false
    private var hoverButtonDownMs = 0L
    private var hoverLongPressFired = false
    private var suppressNextHoverRelease = false
    private var lastHoverReleaseMs = 0L
    private var pendingSingleHoverClickMs = 0L

    private var clickTapArmedUntilMs = 0L

    private var tipDownMs = 0L
    private var tipDownX = 0f
    private var tipDownY = 0f
    private var tipDownWithBarrel = false
    private var tipMaxDriftPx = 0f
    private var lastBarrelQuickTapUpMs = 0L

    private var keyButtonDown = false
    private var keyButtonDownMs = 0L
    private var lastKeyReleaseMs = 0L

    private var lastToggleMs = -10_000L

    fun reset() {
        hoverButtonDown = false
        hoverButtonDownMs = 0L
        hoverLongPressFired = false
        suppressNextHoverRelease = false
        lastHoverReleaseMs = 0L
        pendingSingleHoverClickMs = 0L
        clickTapArmedUntilMs = 0L
        tipDownMs = 0L
        tipDownWithBarrel = false
        tipMaxDriftPx = 0f
        lastBarrelQuickTapUpMs = 0L
        keyButtonDown = false
        keyButtonDownMs = 0L
        lastKeyReleaseMs = 0L
    }

    private fun canFireToggle(nowMs: Long): Boolean {
        if (nowMs - lastToggleMs < TOGGLE_COOLDOWN_MS) return false
        lastToggleMs = nowMs
        return true
    }

    private fun usesHoverDoubleClick(profile: ModeSwitchGesture): Boolean =
        profile == ModeSwitchGesture.SMART_HYBRID || profile == ModeSwitchGesture.HOVER_DOUBLE_CLICK

    private fun usesButtonQuickTap(profile: ModeSwitchGesture): Boolean =
        profile == ModeSwitchGesture.SMART_HYBRID || profile == ModeSwitchGesture.BUTTON_SINGLE_TAP

    /**
     * Feed stylus hover barrel-button state (tip NOT touching glass).
     * Fires Action.TOGGLE_MODE IMMEDIATELY on Press #2 of a double-click so pending single-click
     * native yield can NEVER race with Click #2 and pop up Samsung Air Command.
     */
    fun onHoverButtonState(
        pressed: Boolean,
        nowMs: Long,
        profile: ModeSwitchGesture,
        nativeCoexistence: Boolean
    ): Action {
        if (pressed && !hoverButtonDown) {
            hoverButtonDown = true
            hoverButtonDownMs = nowMs
            hoverLongPressFired = false
            // Always cancel any pending single-click yield immediately on a new press!
            pendingSingleHoverClickMs = 0L

            if (usesHoverDoubleClick(profile) &&
                lastHoverReleaseMs > 0L &&
                (nowMs - lastHoverReleaseMs) in 1L..DOUBLE_CLICK_WINDOW_MS
            ) {
                lastHoverReleaseMs = 0L
                suppressNextHoverRelease = true
                return if (canFireToggle(nowMs)) Action.TOGGLE_MODE else Action.NONE
            }
            return Action.NONE
        }
        if (pressed && hoverButtonDown) {
            if (profile == ModeSwitchGesture.HOVER_LONG_PRESS &&
                !hoverLongPressFired &&
                nowMs - hoverButtonDownMs >= LONG_PRESS_MIN_MS
            ) {
                hoverLongPressFired = true
                pendingSingleHoverClickMs = 0L
                return if (canFireToggle(nowMs)) Action.TOGGLE_MODE else Action.NONE
            }
            return Action.NONE
        }
        if (!pressed && hoverButtonDown) {
            hoverButtonDown = false
            val holdMs = nowMs - hoverButtonDownMs
            if (suppressNextHoverRelease) {
                suppressNextHoverRelease = false
                return Action.NONE
            }
            if (hoverLongPressFired) {
                hoverLongPressFired = false
                return Action.NONE
            }
            if (profile == ModeSwitchGesture.HOVER_LONG_PRESS && holdMs >= LONG_PRESS_MIN_MS) {
                pendingSingleHoverClickMs = 0L
                return if (canFireToggle(nowMs)) Action.TOGGLE_MODE else Action.NONE
            }
            if (usesHoverDoubleClick(profile)) {
                lastHoverReleaseMs = nowMs
                if (nativeCoexistence && holdMs < 400L) {
                    pendingSingleHoverClickMs = nowMs
                }
                return Action.NONE
            }
            if (profile == ModeSwitchGesture.CLICK_THEN_TAP && holdMs < 400L) {
                clickTapArmedUntilMs = nowMs + CLICK_THEN_TAP_WINDOW_MS
                if (nativeCoexistence) {
                    pendingSingleHoverClickMs = nowMs
                }
                return Action.NONE
            }
            if (nativeCoexistence && holdMs < 400L) {
                pendingSingleHoverClickMs = nowMs
            }
        }
        return Action.NONE
    }

    /**
     * Called after DOUBLE_CLICK_WINDOW_MS + 25ms when a single hover-click was NOT followed by
     * a second press or tap. Yields to Samsung native Air Command if coexistence is enabled.
     */
    fun onPendingSingleHoverClickExpired(nowMs: Long, nativeCoexistence: Boolean): Action {
        if (!nativeCoexistence || pendingSingleHoverClickMs == 0L || hoverButtonDown) return Action.NONE
        if (nowMs - pendingSingleHoverClickMs >= DOUBLE_CLICK_WINDOW_MS) {
            pendingSingleHoverClickMs = 0L
            lastHoverReleaseMs = 0L
            return Action.YIELD_NATIVE_SPEN
        }
        return Action.NONE
    }

    fun hasPendingSingleHoverClick(): Boolean = pendingSingleHoverClickMs > 0L

    /**
     * True while the user has pressed or just released Hover Click #1 and may be mid-double-click
     * (within DOUBLE_CLICK_WINDOW_MS). Used by InkAccessibilityService to keep SOURCE_STYLUS alive
     * even if Samsung SpenGestureManagerService pops up Air Command on Click #1.
     */
    fun isAwaitingSecondHoverClick(nowMs: Long): Boolean =
        hoverButtonDown || (lastHoverReleaseMs > 0L && (nowMs - lastHoverReleaseMs) in 0L..DOUBLE_CLICK_WINDOW_MS)

    /**
     * Feed stylus tip ACTION_DOWN.
     * Returns true if this touch is a Click-Then-Tap candidate (so caller can suppress an accidental ink dot).
     */
    fun onTipDown(
        x: Float,
        y: Float,
        barrelHeld: Boolean,
        nowMs: Long,
        profile: ModeSwitchGesture
    ): Boolean {
        hoverButtonDown = false
        suppressNextHoverRelease = false
        pendingSingleHoverClickMs = 0L
        tipDownMs = nowMs
        tipDownX = x
        tipDownY = y
        tipDownWithBarrel = barrelHeld
        tipMaxDriftPx = 0f
        return profile == ModeSwitchGesture.CLICK_THEN_TAP && !barrelHeld && nowMs <= clickTapArmedUntilMs
    }

    fun onTipMove(x: Float, y: Float) {
        val d = hypot((x - tipDownX).toDouble(), (y - tipDownY).toDouble()).toFloat()
        if (d > tipMaxDriftPx) tipMaxDriftPx = d
    }

    /**
     * Feed stylus tip ACTION_UP.
     */
    fun onTipUp(
        x: Float,
        y: Float,
        density: Float,
        barrelHeld: Boolean,
        nowMs: Long,
        profile: ModeSwitchGesture,
        nativeCoexistence: Boolean
    ): Action {
        onTipMove(x, y)
        val dur = nowMs - tipDownMs
        val driftDp = tipMaxDriftPx / density.coerceAtLeast(1f)
        val wasBarrel = tipDownWithBarrel || barrelHeld

        // 1. Click-Then-Tap profile: hover barrel click released -> quick screen tap
        if (profile == ModeSwitchGesture.CLICK_THEN_TAP &&
            !wasBarrel &&
            nowMs <= clickTapArmedUntilMs &&
            dur in 0L..QUICK_TAP_MAX_MS &&
            driftDp <= CLICK_TAP_MAX_DRIFT_DP
        ) {
            clickTapArmedUntilMs = 0L
            return if (canFireToggle(nowMs)) Action.TOGGLE_MODE else Action.NONE
        }
        clickTapArmedUntilMs = 0L

        // 2. Hold Button + Single Quick Tap (no drag!)
        if (wasBarrel && dur in 0L..QUICK_TAP_MAX_MS && driftDp <= QUICK_TAP_MAX_DRIFT_DP) {
            if (usesButtonQuickTap(profile)) {
                lastBarrelQuickTapUpMs = 0L
                return if (canFireToggle(nowMs)) Action.TOGGLE_MODE else Action.NONE
            }
            // For non-button-tap profiles, hold barrel + 2 quick taps yields to Samsung Notes Quick Note
            if (nativeCoexistence &&
                lastBarrelQuickTapUpMs > 0L &&
                (nowMs - lastBarrelQuickTapUpMs) in 1L..QUICK_NOTE_DOUBLE_TAP_MS
            ) {
                lastBarrelQuickTapUpMs = 0L
                return Action.YIELD_NATIVE_SPEN
            }
            lastBarrelQuickTapUpMs = nowMs
        } else {
            lastBarrelQuickTapUpMs = 0L
        }
        return Action.NONE
    }

    /**
     * Feed KEYCODE_STYLUS_BUTTON_PRIMARY from AccessibilityService.onKeyEvent() while in Standby.
     * Fires immediately on Press #2 within DOUBLE_CLICK_WINDOW_MS.
     */
    fun onStylusKeyButton(
        isDown: Boolean,
        nowMs: Long,
        profile: ModeSwitchGesture
    ): Action {
        if (profile == ModeSwitchGesture.OFF) return Action.NONE
        if (isDown) {
            if (!keyButtonDown) {
                keyButtonDown = true
                keyButtonDownMs = nowMs
                if (profile != ModeSwitchGesture.HOVER_LONG_PRESS &&
                    lastKeyReleaseMs > 0L &&
                    (nowMs - lastKeyReleaseMs) in 1L..DOUBLE_CLICK_WINDOW_MS
                ) {
                    lastKeyReleaseMs = 0L
                    return if (canFireToggle(nowMs)) Action.TOGGLE_MODE else Action.NONE
                }
            }
            return Action.NONE
        } else {
            if (!keyButtonDown) return Action.NONE
            keyButtonDown = false
            val holdMs = nowMs - keyButtonDownMs
            if (profile == ModeSwitchGesture.HOVER_LONG_PRESS && holdMs >= LONG_PRESS_MIN_MS) {
                lastKeyReleaseMs = 0L
                return if (canFireToggle(nowMs)) Action.TOGGLE_MODE else Action.NONE
            }
            lastKeyReleaseMs = nowMs
            return Action.NONE
        }
    }
}
