package com.dualplane.inkglass.overlay

import android.app.Activity
import android.os.Build
import android.os.Bundle

/**
 * Headless zero-flicker Circle to Search launcher activity (InkGlass v13.2.0).
 * Bindable directly to Samsung Side Button double-press, One Hand Operation+ swipe,
 * Good Lock RegiStar Back-Tap, Edge Panel, or S Pen Air Command.
 */
class CircleToSearchLaunchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
        val delayMs = intent?.getLongExtra(EXTRA_DELAY_MS, 180L)?.coerceIn(0L, 1200L) ?: 180L
        CircleToSearchTrigger.launch(applicationContext, delayMs = delayMs, withHaptic = true)
        finish()
        if (Build.VERSION.SDK_INT < 34) {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    companion object {
        const val EXTRA_DELAY_MS = "delay_ms"
    }
}
