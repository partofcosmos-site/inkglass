package com.dualplane.inkglass.overlay

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.ServiceCompat
import com.dualplane.inkglass.R
import java.util.concurrent.atomic.AtomicBoolean

/**
 * InkGlass v14.5.0 — 100% Standalone Android 12-17 MediaProjection Single-Frame Screen Grab
 * (Fallback used only when InkAccessibilityService is disabled; when AccessibilityService is
 * bound, InkGlass uses zero-dialog AccessibilityService.takeScreenshot directly).
 */
class EyedropperProjectionActivity : Activity() {

    private var dispatched = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        if (mpm == null) {
            deliverResult(null)
            finish()
            return
        }
        runCatching {
            @Suppress("DEPRECATION")
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_PROJECTION)
        }.onFailure {
            deliverResult(null)
            finish()
        }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PROJECTION) return
        if (resultCode != RESULT_OK || data == null) {
            deliverResult(null)
            finish()
            return
        }
        dispatched = true
        val svcIntent = Intent(this, EyedropperProjectionService::class.java).apply {
            putExtra(EXTRA_RESULT_CODE, resultCode)
            putExtra(EXTRA_RESULT_DATA, data)
        }
        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(svcIntent)
        } else {
            startService(svcIntent)
        }
        finish()
    }

    override fun onDestroy() {
        if (!dispatched && isFinishing) {
            deliverResult(null)
        }
        super.onDestroy()
    }

    companion object {
        private const val REQ_PROJECTION = 4501
        const val EXTRA_RESULT_CODE = "eyedropper_result_code"
        const val EXTRA_RESULT_DATA = "eyedropper_result_data"

        @Volatile
        private var pendingCallback: ((Bitmap?) -> Unit)? = null

        fun requestSingleFrame(context: Context, onCaptured: (Bitmap?) -> Unit) {
            pendingCallback = onCaptured
            val i = Intent(context, EyedropperProjectionActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            }
            runCatching { context.startActivity(i) }.onFailure {
                deliverResult(null)
            }
        }

        internal fun deliverResult(bmp: Bitmap?) {
            val cb = pendingCallback
            pendingCallback = null
            if (cb != null) {
                Handler(Looper.getMainLooper()).post { cb(bmp) }
            } else {
                bmp?.recycle()
            }
        }
    }
}

/**
 * Ephemeral single-shot MediaProjection Foreground Service (Android 14-17 compliant).
 * Captures exactly 1 RGBA frame from the display, delivers the Bitmap, releases the VirtualDisplay
 * & MediaProjection immediately, and stops itself (0% idle background usage).
 */
class EyedropperProjectionService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val capturedOnce = AtomicBoolean(false)
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        val notif = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile_ink)
            .setContentTitle("InkGlass Eyedropper")
            .setContentText("Sampling screen color\u2026")
            .build()
        runCatching {
            if (Build.VERSION.SDK_INT >= 29) {
                ServiceCompat.startForeground(this, NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        }.onFailure {
            finishWith(null)
            return START_NOT_STICKY
        }

        val resultCode = intent?.getIntExtra(EyedropperProjectionActivity.EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION")
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(EyedropperProjectionActivity.EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            intent?.getParcelableExtra(EyedropperProjectionActivity.EXTRA_RESULT_DATA)
        }
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        if (resultCode != Activity.RESULT_OK || data == null || mpm == null) {
            finishWith(null)
            return START_NOT_STICKY
        }

        val mp = runCatching { mpm.getMediaProjection(resultCode, data) }.getOrNull()
        if (mp == null) {
            finishWith(null)
            return START_NOT_STICKY
        }
        projection = mp
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                if (capturedOnce.compareAndSet(false, true)) {
                    finishWith(null)
                }
            }
        }, mainHandler)

        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val bounds = if (Build.VERSION.SDK_INT >= 30) {
            wm.currentWindowMetrics.bounds
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            android.graphics.Rect(0, 0, dm.widthPixels, dm.heightPixels)
        }
        val w = bounds.width().coerceAtLeast(1)
        val h = bounds.height().coerceAtLeast(1)
        val dpi = resources.displayMetrics.densityDpi

        val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        reader.setOnImageAvailableListener({ r ->
            if (!capturedOnce.compareAndSet(false, true)) return@setOnImageAvailableListener
            val img = runCatching { r.acquireLatestImage() }.getOrNull()
            if (img == null) {
                finishWith(null)
                return@setOnImageAvailableListener
            }
            val bmp = runCatching {
                val plane = img.planes[0]
                val buf = plane.buffer
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val rowPadding = rowStride - pixelStride * w
                val padded = Bitmap.createBitmap(w + rowPadding / pixelStride, h, Bitmap.Config.ARGB_8888)
                padded.copyPixelsFromBuffer(buf)
                if (padded.width == w && padded.height == h) {
                    padded
                } else {
                    Bitmap.createBitmap(padded, 0, 0, w, h).also { padded.recycle() }
                }
            }.getOrNull()
            img.close()
            finishWith(bmp)
        }, mainHandler)

        // Small delay so permission dialog fully dismisses before grabbing frame
        mainHandler.postDelayed({
            if (capturedOnce.get()) return@postDelayed
            runCatching {
                virtualDisplay = mp.createVirtualDisplay(
                    "InkGlass-Eyedropper",
                    w, h, dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.surface,
                    null,
                    mainHandler
                )
            }.onFailure {
                if (capturedOnce.compareAndSet(false, true)) finishWith(null)
            }
        }, 120L)

        // Safety timeout
        mainHandler.postDelayed({
            if (capturedOnce.compareAndSet(false, true)) finishWith(null)
        }, 2500L)

        return START_NOT_STICKY
    }

    private fun finishWith(bmp: Bitmap?) {
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { projection?.stop() }
        projection = null
        EyedropperProjectionActivity.deliverResult(bmp)
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "InkGlass Screen Sampler", NotificationManager.IMPORTANCE_MIN)
            )
        }
    }

    companion object {
        private const val CHANNEL_ID = "inkglass_eyedropper"
        private const val NOTIF_ID = 4202
    }
}
