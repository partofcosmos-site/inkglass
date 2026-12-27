package com.dualplane.inkglass.overlay

import kotlin.math.hypot

/**
 * InkGlass v14.6.0 ? Zero-Conflict S Pen Gesture & Native Coexistence Engine.
 *
 * Pure-Kotlin state machine (100% JVM unit-testable) solving two One UI 9 / Android 17 S Pen problems:
 *  1. Hands-free S Pen Draw <-> Standby mode switching without tapping the on-screen pill,
 *     with 5 user-selectable zero-conflict profiles.
 *  2. Native Samsung S Pen coexistence (Air Command hover single-click, Quick Note barrel+2-tap,
 *     Air View) so InkGlass never permanently hijacks Samsung's built-in S Pen shortcuts.
 */
class SpenGestureEngine {

    enum class ModeSwitchGesture(val id: String, val label: String, val summary: String) {
        HOVER_DOUBLE_CLICK(
            id = "HOVER_DOUBLE_CLICK",
            label = "Hover 2? Click",
            summary = "Double-click barrel button while hovering (<380ms, tip off screen) to toggle S Pen ? Standby. Single hover-click yields to native Air Command."
        ),
        CLICK_THEN_TAP(
            id = "CLICK_THEN_TAP",
            label = "Barrel Click + Tap",
            summary = "Click & release barrel button while hovering, then tap screen within 380ms to toggle S Pen ? Standby. Zero conflict with Air Command or Eraser."
        ),
        HOVER_LONG_PRESS(
            id = "HOVER_LONG_PRESS",
            label = "Hover Long-Press",
            summary = "Hold barrel button ?420ms while hovering (tip off screen) to toggle S Pen ? Standby. Short single click yields to Air Command."
        ),
        BUTTON_SINGLE_TAP(
            id = "BUTTON_SINGLE_TAP",
            label = "Hold Button + Tap",
            summary = "Hold barrel button + quick single tip tap (<240ms, no drag) to toggle S Pen ? Standby. Dragging with button held still erases."
        ),
        OFF(
            id = "OFF",
            label = "Manual Pill Only",
            summary = "Disable hands-free S Pen gesture switching; tap the on-screen mode pill instead."
        );

        fun next(): ModeSwitchGesture {
            val all = entries
            return all[(ordinal + 1) % all.size]
        }

        companion object {
            fun fromId(id: String?): ModeSwitchGesture =
                entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: HOVER_DOUBLE_CLICK
        }
    }

    enum class Action {
        NONE,
        TOGGLE_MODE,
        YIELD_NATIVE_SPEN
    }

    companion object {
        const val DOUBLE_CLICK_WINDOW_MS = 380L
        const val LONG_PRESS_MIN_MS = 420L
        const val CLICK_THEN_TAP_WINDOW_MS = 380L
        const val QUICK_TAP_MAX_MS = 240L
        const val QUICK_TAP_MAX_DRIFT_DP = 18f
        const val CLICK_TAP_MAX_DRIFT_DP = 20f
        const val QUICK_NOTE_DOUBLE_TAP_MS = 360L
        const val TOGGLE_COOLDOWN_MS = 450L
    }

    private var hoverButtonDown = false
    private var hoverButtonDownMs = 0L
    private var hoverLongPressFired = false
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

    /**
     * Feed stylus hover barrel-button state (tip NOT touching glass).
     * Returns Action.TOGGLE_MODE immediately on double-click or long-press release/hold.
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
            if (hoverLongPressFired) {
                hoverLongPressFired = false
                return Action.NONE
            }
            if (profile == ModeSwitchGesture.HOVER_LONG_PRESS && holdMs >= LONG_PRESS_MIN_MS) {
                pendingSingleHoverClickMs = 0L
                return if (canFireToggle(nowMs)) Action.TOGGLE_MODE else Action.NONE
            }
            if (profile == ModeSwitchGesture.HOVER_DOUBLE_CLICK) {
                if (lastHoverReleaseMs > 0L && (nowMs - lastHoverReleaseMs) in 1L..DOUBLE_CLICK_WINDOW_MS) {
                    lastHoverReleaseMs = 0L
                    pendingSingleHoverClickMs = 0L
                    return if (canFireToggle(nowMs)) Action.TOGGLE_MODE else Action.NONE
                }
                lastHoverReleaseMs = nowMs
                if (nativeCoexistence && holdMs < 350L) {
                    pendingSingleHoverClickMs = nowMs
                }
                return Action.NONE
            }
            if (profile == ModeSwitchGesture.CLICK_THEN_TAP && holdMs < 350L) {
                clickTapArmedUntilMs = nowMs + CLICK_THEN_TAP_WINDOW_MS
                if (nativeCoexistence) {
                    pendingSingleHoverClickMs = nowMs
                }
                return Action.NONE
            }
            if (nativeCoexistence && holdMs < 350L) {
                pendingSingleHoverClickMs = nowMs
            }
        }
        return Action.NONE
    }

    /**
     * Called after DOUBLE_CLICK_WINDOW_MS + 20ms when a single hover-click was not followed by
     * a second click or tap. Yields to Samsung native Air Command if coexistence is enabled.
     */
    fun onPendingSingleHoverClickExpired(nowMs: Long, nativeCoexistence: Boolean): Action {
        if (!nativeCoexistence || pendingSingleHoverClickMs == 0L) return Action.NONE
        if (nowMs - pendingSingleHoverClickMs >= DOUBLE_CLICK_WINDOW_MS) {
            pendingSingleHoverClickMs = 0L
            lastHoverReleaseMs = 0L
            return Action.YIELD_NATIVE_SPEN
        }
        return Action.NONE
    }

    fun hasPendingSingleHoverClick(): Boolean = pendingSingleHoverClickMs > 0L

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
            // Check Samsung native Quick Note double-tap (hold barrel + 2 quick taps) first if coexistence ON
            if (nativeCoexistence &&
                profile != ModeSwitchGesture.BUTTON_SINGLE_TAP &&
                lastBarrelQuickTapUpMs > 0L &&
                (nowMs - lastBarrelQuickTapUpMs) in 1L..QUICK_NOTE_DOUBLE_TAP_MS
            ) {
                lastBarrelQuickTapUpMs = 0L
                return Action.YIELD_NATIVE_SPEN
            }
            if (profile == ModeSwitchGesture.BUTTON_SINGLE_TAP) {
                lastBarrelQuickTapUpMs = 0L
                return if (canFireToggle(nowMs)) Action.TOGGLE_MODE else Action.NONE
            }
            lastBarrelQuickTapUpMs = nowMs
        } else {
            lastBarrelQuickTapUpMs = 0L
        }
        return Action.NONE
    }

    /**
     * Feed KEYCODE_STYLUS_BUTTON_PRIMARY from AccessibilityService.onKeyEvent() while in Standby
     * (when motionEventSources == 0 so native Samsung S Pen works 100% untouched).
     * Caller should ALWAYS return false from onKeyEvent on single click so Air Command is never blocked.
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
            // Double-click of KEYCODE_STYLUS_BUTTON_PRIMARY wakes Standby -> S Pen Draw for double-click/click-tap/button-tap profiles
            if (lastKeyReleaseMs > 0L && (nowMs - lastKeyReleaseMs) in 1L..DOUBLE_CLICK_WINDOW_MS) {
                lastKeyReleaseMs = 0L
                return if (canFireToggle(nowMs)) Action.TOGGLE_MODE else Action.NONE
            }
            lastKeyReleaseMs = nowMs
            return Action.NONE
        }
    }
}
