package com.dualplane.inkglass.overlay

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Quick Settings Tile (ACTIVE_TILE + TOGGLEABLE_TILE):
 * Wakes InkGlass on demand with 0% CPU and ~0 MB RAM when idle, and cleanly collapses
 * the One UI Quick Settings shade on click.
 */
class OverlayTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        if (InkAccessibilityService.isRunning && InkAccessibilityService.instance != null) {
            val svc = InkAccessibilityService.instance!!
            svc.toggleOverlay(glassPad = false)
            if (Build.VERSION.SDK_INT >= 31) {
                runCatching { svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE) }
            }
            refreshTile()
            return
        }
        if (!Settings.canDrawOverlays(this)) return

        val intent = Intent(this, InkOverlayService::class.java).apply {
            action = if (InkOverlayService.isActive) InkOverlayService.ACTION_STOP else InkOverlayService.ACTION_START
            putExtra(InkOverlayService.EXTRA_GLASS_PAD, false)
        }
        if (InkOverlayService.isActive) {
            startService(intent)
        } else {
            startForegroundService(intent)
        }
        refreshTile()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val active = InkOverlayService.isActive || InkAccessibilityService.isOverlayVisible
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.subtitle = if (active) "Active" else "Tap to draw"
        tile.updateTile()
    }

    companion object {
        fun requestSync(context: Context) {
            runCatching {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, OverlayTileService::class.java)
                )
            }
        }
    }
}
