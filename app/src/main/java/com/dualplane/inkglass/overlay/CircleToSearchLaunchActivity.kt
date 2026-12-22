package com.dualplane.inkglass.overlay

import android.app.Activity
import android.os.Bundle

/**
 * Headless zero-flicker Circle to Search launcher activity (InkGlass v13.1.0).
 * Bindable directly to Samsung Side Button double-press, One Hand Operation+ swipe,
 * Good Lock RegiStar Back-Tap, Edge Panel, or S Pen Air Command.
 */
class CircleToSearchLaunchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CircleToSearchTrigger.launch(applicationContext, delayMs = 40L, withHaptic = true)
        finish()
    }
}
