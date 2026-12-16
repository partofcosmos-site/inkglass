package com.dualplane.inkglass.overlay

import android.content.Intent
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Quick Settings Tile: wakes InkGlass on demand with 0% CPU and ~0 MB RAM when idle.
 */
class OverlayTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        if (InkAccessibilityService.isRunning) {
            InkAccessibilityService.instance?.showOverlay(glassPad = false)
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
        tile.updateTile()
    }
}
