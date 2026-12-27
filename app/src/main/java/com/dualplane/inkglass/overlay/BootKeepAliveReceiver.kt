package com.dualplane.inkglass.overlay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.util.Log

/**
 * Reboot-proof self-healing receiver (InkGlass v14.0.0).
 * On BOOT_COMPLETED, LOCKED_BOOT_COMPLETED, or MY_PACKAGE_REPLACED, verifies that
 * InkAccessibilityService is still present in Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES.
 * If One UI / Android dropped it during reboot or upgrade and WRITE_SECURE_SETTINGS is granted,
 * atomically re-appends InkAccessibilityService WITHOUT clobbering any other enabled services.
 */
class BootKeepAliveReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_LOCKED_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) return

        runCatching {
            val cr = context.contentResolver
            val fullComponent = "${context.packageName}/com.dualplane.inkglass.overlay.InkAccessibilityService"
            val shortComponent = "${context.packageName}/.overlay.InkAccessibilityService"
            val current = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            val entries = current.split(':').map { it.trim() }.filter { it.isNotEmpty() }
            val alreadyPresent = entries.any {
                it.equals(fullComponent, ignoreCase = true) ||
                    it.equals(shortComponent, ignoreCase = true)
            }
            if (!alreadyPresent) {
                val updated = (entries + fullComponent).joinToString(":")
                Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, updated)
                Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
                Log.i("InkGlassBoot", "Self-healed InkAccessibilityService on $action")
            } else if (Settings.Secure.getInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 0) != 1) {
                Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
                Log.i("InkGlassBoot", "Re-enabled master accessibility flag on $action")
            } else {
                Log.d("InkGlassBoot", "InkAccessibilityService already active on $action")
            }
        }.onFailure { err ->
            Log.w("InkGlassBoot", "Boot self-heal skipped (grant WRITE_SECURE_SETTINGS via ADB): ${err.message}")
        }

        // Crash-recovery guard: restore air_cmd_with_pen_button if InkGlass died while overlay was active
        AirCommandSuppressor.recoverIfOrphaned(
            context,
            overlayActive = InkAccessibilityService.isOverlayVisible || InkOverlayService.isActive
        )
    }
}
