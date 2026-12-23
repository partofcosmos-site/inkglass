package com.dualplane.inkglass.overlay

import android.accessibilityservice.AccessibilityService
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Dedicated Quick Settings Tile ("Circle to Search") for 1-tap zero-misfire activation.
 * Waits 480ms after dismissing One UI 8.5/9.0 Quick Panel so Google captures the clean
 * underlying app instead of the collapsing shade.
 */
class CircleToSearchTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = Tile.STATE_INACTIVE
            subtitle = "Tap to circle"
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        val action = Runnable {
            val a11y = InkAccessibilityService.instance
            if (Build.VERSION.SDK_INT >= 31 && a11y != null) {
                runCatching {
                    a11y.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
                }
                CircleToSearchTrigger.launch(applicationContext, delayMs = 480L, withHaptic = true)
            } else {
                val intent = Intent(this, CircleToSearchLaunchActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra(CircleToSearchLaunchActivity.EXTRA_DELAY_MS, 480L)
                }
                if (Build.VERSION.SDK_INT >= 34) {
                    val pi = PendingIntent.getActivity(
                        this, 3101, intent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    startActivityAndCollapse(pi)
                } else {
                    @Suppress("DEPRECATION")
                    startActivityAndCollapse(intent)
                }
            }
        }
        if (isLocked) {
            unlockAndRun(action)
        } else {
            action.run()
        }
    }
}
