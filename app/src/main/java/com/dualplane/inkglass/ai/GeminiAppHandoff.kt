package com.dualplane.inkglass.ai

import android.app.ActivityOptions
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream

/**
 * Direct handoff to installed AI apps in a floating One UI / Android Freeform pop-up window
 * matched to the InkGlass AI popup bounds (so it never hijacks full screen over active lectures/notes).
 */
object GeminiAppHandoff {

    const val BARD_PACKAGE = "com.google.android.apps.bard"
    private const val BARD_ENTRY_ACTIVITY = "com.google.android.apps.bard.shellapp.BardEntryPointActivity"
    const val DUALPLANE_GEMINI_PACKAGE = "com.dualplane.gemini"
    const val CLAUDE_PACKAGE = "com.anthropic.claude"
    const val CHATGPT_PACKAGE = "com.openai.chatgpt"
    const val PERPLEXITY_PACKAGE = "ai.perplexity.app.android"
    private const val GOOGLE_ASSIST_PKG = "com.google.android.googlequicksearchbox"
    private const val GOOGLE_ASSIST_ACTIVITY = "com.google.android.googlequicksearchbox.GoogleAppImplicitActionAssistGatewayInternal"

    // WindowConfiguration.WINDOWING_MODE_FREEFORM = 5 on Android 10-17 / One UI 6-9
    internal const val WINDOWING_MODE_FREEFORM = 5

    data class AiAppTarget(
        val label: String,
        val packageName: String,
        val accentColor: Int
    )

    val KNOWN_AI_APPS = listOf(
        AiAppTarget("\uD83C\uDF10 DP Gemini", DUALPLANE_GEMINI_PACKAGE, 0xFF38BDF8.toInt()),
        AiAppTarget("\u2726 Gemini", BARD_PACKAGE, 0xFF60A5FA.toInt()),
        AiAppTarget("\uD83D\uDFE0 Claude", CLAUDE_PACKAGE, 0xFFFB923C.toInt()),
        AiAppTarget("\uD83D\uDFE2 ChatGPT", CHATGPT_PACKAGE, 0xFF34D399.toInt()),
        AiAppTarget("\uD83D\uDD35 Perplexity", PERPLEXITY_PACKAGE, 0xFF22D3EE.toInt())
    )

    fun isInstalled(context: Context, packageName: String): Boolean =
        runCatching {
            context.packageManager.getLaunchIntentForPackage(packageName) != null
        }.getOrDefault(false)

    /**
     * Pure helper: clamps an anchor popup Rect to safe, comfortable One UI Freeform Pop-up View
     * bounds (never tiny, never full-screen takeover, always inside screen margins).
     */
    data class PopupBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
    }

    fun computeClampedPopupBounds(
        anchorLeft: Int?,
        anchorTop: Int?,
        anchorW: Int?,
        anchorH: Int?,
        screenW: Int,
        screenH: Int,
        density: Float
    ): PopupBounds {
        val dp = density.coerceAtLeast(1f)
        val margin = (24 * dp).toInt()
        val availW = (screenW - margin * 2).coerceAtLeast(100)
        val availH = (screenH - margin * 2).coerceAtLeast(100)
        val maxW = (520 * dp).toInt().coerceAtMost(availW)
        val minW = (340 * dp).toInt().coerceAtMost(maxW)
        val maxH = (760 * dp).toInt().coerceAtMost((screenH * 0.82f).toInt().coerceAtMost(availH))
        val minH = (480 * dp).toInt().coerceAtMost(maxH)

        val targetW = (anchorW ?: (420 * dp).toInt()).coerceIn(minW, maxW.coerceAtLeast(minW))
        val targetH = (anchorH ?: (620 * dp).toInt()).coerceIn(minH, maxH.coerceAtLeast(minH))

        val desiredLeft = anchorLeft ?: ((screenW - targetW) / 2)
        val desiredTop = anchorTop ?: ((screenH - targetH) / 2)

        val maxLeft = (screenW - targetW - margin).coerceAtLeast(margin)
        val maxTop = (screenH - targetH - margin).coerceAtLeast(margin)
        val left = desiredLeft.coerceIn(margin, maxLeft)
        val top = desiredTop.coerceIn(margin, maxTop)
        return PopupBounds(left, top, left + targetW, top + targetH)
    }

    fun computeClampedPopupRect(
        anchor: Rect?,
        screenW: Int,
        screenH: Int,
        density: Float
    ): Rect {
        val b = computeClampedPopupBounds(
            anchorLeft = anchor?.left,
            anchorTop = anchor?.top,
            anchorW = anchor?.width(),
            anchorH = anchor?.height(),
            screenW = screenW,
            screenH = screenH,
            density = density
        )
        return Rect(b.left, b.top, b.right, b.bottom)
    }

    private fun buildFreeformPopupOptions(context: Context, preferredBounds: Rect?): Bundle? {
        return runCatching {
            val dm = context.resources.displayMetrics
            val rect = computeClampedPopupRect(preferredBounds, dm.widthPixels, dm.heightPixels, dm.density)
            val opts = ActivityOptions.makeBasic()
            opts.launchBounds = rect
            // Reflective One UI / Android Freeform Pop-up View windowing mode (WINDOWING_MODE_FREEFORM = 5)
            runCatching {
                val m = ActivityOptions::class.java.getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType)
                m.invoke(opts, WINDOWING_MODE_FREEFORM)
            }
            if (Build.VERSION.SDK_INT >= 34) {
                runCatching {
                    opts.setPendingIntentBackgroundActivityStartMode(
                        ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                    )
                }
            }
            opts.toBundle()
        }.getOrNull()
    }

    private fun startInFloatingPopup(context: Context, intent: Intent, preferredBounds: Rect?): Boolean {
        val popupBundle = buildFreeformPopupOptions(context, preferredBounds)
        if (popupBundle != null) {
            val popupIntent = Intent(intent).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            }
            val ok = runCatching {
                context.startActivity(popupIntent, popupBundle)
                true
            }.getOrDefault(false)
            if (ok) return true
        }
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    private fun exportTempCaptureUri(context: Context, bitmap: Bitmap): android.net.Uri {
        val exportsDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val outFile = File(exportsDir, "inkglass_ai_share.png")
        FileOutputStream(outFile).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 92, fos)
        }
        return FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            outFile
        )
    }

    /**
     * Sends the composite screenshot + ink directly into a chosen AI app inside a floating
     * pop-up window matched to the InkGlass AI popup bounds.
     */
    fun sendToSpecificAiApp(
        context: Context,
        bitmap: Bitmap,
        packageName: String,
        appLabel: String,
        prompt: String = "",
        preferredPopupBounds: Rect? = null
    ): Boolean {
        return try {
            val uri = exportTempCaptureUri(context, bitmap)

            if (packageName == DUALPLANE_GEMINI_PACKAGE) {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                runCatching {
                    context.grantUriPermission(DUALPLANE_GEMINI_PACKAGE, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    cm?.setPrimaryClip(ClipData.newUri(context.contentResolver, "InkGlass Capture", uri))
                }
                val launch = context.packageManager.getLaunchIntentForPackage(DUALPLANE_GEMINI_PACKAGE)?.apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    putExtra(Intent.EXTRA_STREAM, uri)
                    if (prompt.isNotBlank()) putExtra(Intent.EXTRA_TEXT, prompt)
                }
                if (launch != null && startInFloatingPopup(context, launch, preferredPopupBounds)) {
                    Toast.makeText(context, "Opened DP Gemini pop-up \u2014 capture on clipboard", Toast.LENGTH_SHORT).show()
                    return true
                }
            }

            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                setPackage(packageName)
                putExtra(Intent.EXTRA_STREAM, uri)
                if (prompt.isNotBlank()) putExtra(Intent.EXTRA_TEXT, prompt)
                clipData = ClipData.newRawUri("InkGlass Capture", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.grantUriPermission(packageName, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (startInFloatingPopup(context, shareIntent, preferredPopupBounds)) return true

            if (packageName == BARD_PACKAGE) {
                return sendToGeminiApp(context, bitmap, prompt, preferredPopupBounds)
            }

            val chooser = Intent.createChooser(
                Intent(shareIntent).apply { setPackage(null) },
                "Send to $appLabel"
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startInFloatingPopup(context, chooser, preferredPopupBounds)
        } catch (t: Throwable) {
            Toast.makeText(context, "Could not open $appLabel: ${t.message}", Toast.LENGTH_SHORT).show()
            false
        }
    }

    fun sendToGeminiApp(
        context: Context,
        bitmap: Bitmap,
        prompt: String = "",
        preferredPopupBounds: Rect? = null
    ): Boolean {
        return try {
            val uri = exportTempCaptureUri(context, bitmap)
            val baseIntent = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                if (prompt.isNotBlank()) {
                    putExtra(Intent.EXTRA_TEXT, prompt)
                }
                clipData = ClipData.newRawUri("InkGlass Capture", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }

            val directBard = Intent(baseIntent).apply { setPackage(BARD_PACKAGE) }
            context.grantUriPermission(BARD_PACKAGE, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (startInFloatingPopup(context, directBard, preferredPopupBounds)) return true

            val compBard = Intent(baseIntent).apply { component = ComponentName(BARD_PACKAGE, BARD_ENTRY_ACTIVITY) }
            if (startInFloatingPopup(context, compBard, preferredPopupBounds)) return true

            val chooser = Intent.createChooser(baseIntent, "Send to Gemini").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startInFloatingPopup(context, chooser, preferredPopupBounds)
        } catch (t: Throwable) {
            Toast.makeText(context, "Could not open Gemini App: ${t.message}", Toast.LENGTH_SHORT).show()
            false
        }
    }

    fun launchGeminiLiveAssist(context: Context): Boolean {
        val attempts = listOf(
            Intent(Intent.ACTION_ASSIST).apply {
                component = ComponentName(GOOGLE_ASSIST_PKG, GOOGLE_ASSIST_ACTIVITY)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent(Intent.ACTION_ASSIST).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) },
            Intent(Intent.ACTION_VOICE_COMMAND).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        )
        for (intent in attempts) {
            val ok = runCatching {
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            if (ok) return true
        }
        Toast.makeText(context, "Gemini Assist overlay unavailable on this device", Toast.LENGTH_SHORT).show()
        return false
    }
}
