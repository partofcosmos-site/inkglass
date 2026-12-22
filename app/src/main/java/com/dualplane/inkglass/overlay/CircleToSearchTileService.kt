package com.dualplane.inkglass.overlay

import android.accessibilityservice.AccessibilityService
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Dedicated Quick Settings Tile ("Circle to Search") for 1-tap zero-misfire activation.
 * Collapses the notification shade first so Google Circle to Search captures the underlying app cleanly.
 */
class CircleToSearchTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = Tile.STATE_INACTIVE
            subtitle = "God-Tier CTS"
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
                CircleToSearchTrigger.launch(applicationContext, delayMs = 240L, withHaptic = true)
            } else {
                val intent = Intent(this, CircleToSearchLaunchActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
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
