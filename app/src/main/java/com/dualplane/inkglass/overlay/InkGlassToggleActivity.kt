package com.dualplane.inkglass.overlay

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings

/**
 * Headless zero-flicker Activity (Theme.NoDisplay) that toggles InkGlass and finishes synchronously.
 * Enables zero-clutter hardware triggers with ZERO floating buttons when inactive:
 * - Samsung Side Key double-press
 * - Good Lock One Hand Operation+ edge swipes
 * - Good Lock RegiStar Back-Tap
 * - Good Lock Pentastic (Hold S-Pen Button + Double-Tap on Tab S9 FE+)
 */
class InkGlassToggleActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val glassPad = intent?.getBooleanExtra(InkOverlayService.EXTRA_GLASS_PAD, false) ?: false
        val targetDisplayId = intent?.getIntExtra(InkOverlayService.EXTRA_DISPLAY_ID, -1) ?: -1

        when {
            targetDisplayId < 0 && InkAccessibilityService.isRunning && InkAccessibilityService.instance != null -> {
                InkAccessibilityService.instance?.toggleOverlay(glassPad = glassPad)
            }
            Settings.canDrawOverlays(this) -> {
                val svcIntent = Intent(this, InkOverlayService::class.java).apply {
                    action = if (InkOverlayService.isActive) {
                        InkOverlayService.ACTION_STOP
                    } else {
                        InkOverlayService.ACTION_START
                    }
                    putExtra(InkOverlayService.EXTRA_GLASS_PAD, glassPad)
                    if (targetDisplayId >= 0) putExtra(InkOverlayService.EXTRA_DISPLAY_ID, targetDisplayId)
                }
                if (InkOverlayService.isActive) {
                    startService(svcIntent)
                } else {
                    startForegroundService(svcIntent)
                }
            }
            else -> {
                startActivity(Intent(this, com.dualplane.inkglass.MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            }
        }

        OverlayTileService.requestSync(this)

        if (Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
        finish()
    }
}
