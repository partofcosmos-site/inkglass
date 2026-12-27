package com.dualplane.inkglass.beam

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import java.util.concurrent.Executors

/**
 * Zero-flicker Android Share target ("Beam to InkGlass") for instant cross-device photo/screenshot
 * sharing. Compresses and pushes the shared image over InkBeam v2 without interrupting foreground
 * video playback or switching apps.
 */
class InkGlassBeamActivity : Activity() {

    companion object {
        private val io = Executors.newSingleThreadExecutor()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val appCtx = applicationContext
        val uri: Uri? = if (intent?.action == Intent.ACTION_SEND) {
            if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
        } else null

        if (uri == null) {
            Toast.makeText(appCtx, "InkBeam: No image attached", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        // Read bytes before finishing (ContentProvider URI grant is tied to this Activity's lifecycle)
        val bytes = runCatching {
            InkBeamClient.compressUriToJpeg(this, uri, maxDim = 1920, quality = 85)
        }.getOrNull()

        if (bytes == null || bytes.isEmpty()) {
            Toast.makeText(appCtx, "InkBeam: Could not read image", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val kb = (bytes.size + 512) / 1024
        val mainHandler = Handler(Looper.getMainLooper())
        io.execute {
            val res = InkBeamClient.pushBytesDetailed(appCtx, bytes)
            mainHandler.post {
                val msg = if (res.ok) {
                    "\u26A1 Beamed via ${res.transportLabel} (${kb} KB)"
                } else {
                    "InkBeam Error: ${res.errorReason}"
                }
                Toast.makeText(appCtx, msg, Toast.LENGTH_SHORT).show()
            }
        }
        finish()
    }
}
