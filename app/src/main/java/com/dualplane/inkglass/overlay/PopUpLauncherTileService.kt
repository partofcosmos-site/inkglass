package com.dualplane.inkglass.overlay

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Dedicated Quick Settings Tile ("Pop-Up Apps") for zero-misfire landscape pop-up launching.
 * Swipe down once from top in any fullscreen video -> tap Pop-Up Apps -> launch any app in a floating window.
 */
class PopUpLauncherTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = if (PopUpLauncherOverlay.isShowing()) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            subtitle = "Floating window"
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        if (Build.VERSION.SDK_INT >= 31 && InkAccessibilityService.isRunning) {
            runCatching {
                InkAccessibilityService.instance?.performGlobalAction(
                    AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE
                )
            }
        }
        PopUpLauncherOverlay.show(this)
    }
}
