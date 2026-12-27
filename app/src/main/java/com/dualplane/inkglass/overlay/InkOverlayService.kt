package com.dualplane.inkglass.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.Context
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.os.IBinder
import android.view.WindowManager
import androidx.core.app.ServiceCompat
import com.dualplane.inkglass.R

/**
 * Standalone zero-background-idle Foreground Service (TYPE_APPLICATION_OVERLAY).
 * Runs ONLY while the user has the overlay open; stops itself immediately on close (0% idle CPU).
 */
class InkOverlayService : Service() {

    private var host: DualWindowOverlayHost? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                closeAndStopSelf()
                return START_NOT_STICKY
            }
            ACTION_START, null -> {
                val glassPad = intent?.getBooleanExtra(EXTRA_GLASS_PAD, false) ?: false
                val targetDisplayId = intent?.getIntExtra(EXTRA_DISPLAY_ID, -1) ?: -1
                val overlayCtx: Context = if (targetDisplayId >= 0) {
                    val dm = getSystemService(DisplayManager::class.java)
                    val disp = dm?.getDisplay(targetDisplayId)
                    if (disp != null) {
                        val dCtx = createDisplayContext(disp)
                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                            dCtx.createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
                        } else dCtx
                    } else this
                } else this
                ensureChannel()
                // Attach visible overlay BEFORE startForeground on Android 15+ (FGS_SAW_RESTRICTIONS)
                if (host == null) {
                    host = DualWindowOverlayHost(
                        context = overlayCtx,
                        windowType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        onCompositeScreenshotRequest = null,
                        onPassthroughModeChanged = null,
                        onCloseRequested = { closeAndStopSelf() },
                        targetDisplayId = targetDisplayId
                    ).also { it.attach(glassPad) }
                }
                ServiceCompat.startForeground(
                    this,
                    NOTIF_ID,
                    buildNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
                isActive = true
                val hasStylus = android.view.InputDevice.getDeviceIds().any {
                    val d = android.view.InputDevice.getDevice(it)
                    d != null && d.supportsSource(android.view.InputDevice.SOURCE_STYLUS) && !d.isVirtual
                }
                AirCommandSuppressor.suppressIfEnabled(this, hasStylus)
            }
        }
        return START_NOT_STICKY
    }

    private fun closeAndStopSelf() {
        AirCommandSuppressor.restoreIfSuppressed(this)
        host?.detach()
        host = null
        isActive = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        host?.reclampForDisplayChange()
    }

    override fun onDestroy() {
        AirCommandSuppressor.restoreIfSuppressed(this)
        host?.detach()
        host = null
        isActive = false
        super.onDestroy()
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "InkGlass Active Overlay", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun buildNotification(): Notification {
        val stopIntent = Intent(this, InkOverlayService::class.java).apply { action = ACTION_STOP }
        val stopPi = PendingIntent.getService(this, 1, stopIntent, PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile_ink)
            .setContentTitle("InkGlass Active")
            .setContentText("Tap Close to exit completely (0% background usage)")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Close", stopPi).build())
            .build()
    }

    companion object {
        const val ACTION_START = "com.dualplane.inkglass.ACTION_START"
        const val ACTION_STOP = "com.dualplane.inkglass.ACTION_STOP"
        const val EXTRA_GLASS_PAD = "extra_glass_pad"
        const val EXTRA_DISPLAY_ID = "extra_display_id"
        private const val CHANNEL_ID = "inkglass_overlay"
        private const val NOTIF_ID = 4201
        @Volatile var isActive: Boolean = false
    }
}
