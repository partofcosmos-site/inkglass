package com.dualplane.inkglass.ai

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream

/**
 * Direct handoff to the official Android Gemini App (com.google.android.apps.bard)
 * and Gemini Live / Assist screen overlay ("Ask about screen" / Spark Voice mode).
 */
object GeminiAppHandoff {

    private const val BARD_PACKAGE = "com.google.android.apps.bard"
    private const val BARD_ENTRY_ACTIVITY = "com.google.android.apps.bard.shellapp.BardEntryPointActivity"
    private const val GOOGLE_ASSIST_PKG = "com.google.android.googlequicksearchbox"
    private const val GOOGLE_ASSIST_ACTIVITY = "com.google.android.googlequicksearchbox.GoogleAppImplicitActionAssistGatewayInternal"

    /**
     * Saves the composite screenshot + ink to FileProvider cache and shares it directly into
     * the official Gemini Android App so the user gets full Gemini 4 / Spark / Pro mode standalone.
     */
    fun sendToGeminiApp(context: Context, bitmap: Bitmap, prompt: String = ""): Boolean {
        return try {
            val exportsDir = File(context.cacheDir, "exports").apply { mkdirs() }
            val outFile = File(exportsDir, "inkglass_gemini_share.png")
            FileOutputStream(outFile).use { fos ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 92, fos)
            }
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                outFile
            )
            val baseIntent = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                if (prompt.isNotBlank()) {
                    putExtra(Intent.EXTRA_TEXT, prompt)
                }
                clipData = ClipData.newRawUri("InkGlass Capture", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }

            // Try explicit Gemini App entry point first
            val directBard = Intent(baseIntent).apply {
                setPackage(BARD_PACKAGE)
            }
            val launchedDirect = runCatching {
                context.grantUriPermission(BARD_PACKAGE, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                context.startActivity(directBard)
                true
            }.getOrDefault(false)

            if (launchedDirect) return true

            // Fallback: explicit BardEntryPointActivity component
            val compBard = Intent(baseIntent).apply {
                component = ComponentName(BARD_PACKAGE, BARD_ENTRY_ACTIVITY)
            }
            val launchedComp = runCatching {
                context.grantUriPermission(BARD_PACKAGE, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                context.startActivity(compBard)
                true
            }.getOrDefault(false)

            if (launchedComp) return true

            // Final fallback: system share sheet
            val chooser = Intent.createChooser(baseIntent, "Send to Gemini").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
            true
        } catch (t: Throwable) {
            Toast.makeText(context, "Could not open Gemini App: ${t.message}", Toast.LENGTH_SHORT).show()
            false
        }
    }

    /**
     * Triggers the official Gemini Live / Assist overlay ("Ask about screen" / Spark Voice mode)
     * while keeping InkGlass strokes visible on screen.
     */
    fun launchGeminiLiveAssist(context: Context): Boolean {
        val attempts = listOf(
            Intent(Intent.ACTION_ASSIST).apply {
                component = ComponentName(GOOGLE_ASSIST_PKG, GOOGLE_ASSIST_ACTIVITY)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent(Intent.ACTION_ASSIST).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent(Intent.ACTION_VOICE_COMMAND).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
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
