package com.dualplane.inkglass.ai

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream

/**
 * Direct handoff to installed AI apps:
 * - Official Gemini Android App (com.google.android.apps.bard)
 * - DualPlane Gemini Web multi-account app (com.dualplane.gemini)
 * - Claude (com.anthropic.claude), ChatGPT (com.openai.chatgpt), Perplexity (ai.perplexity.app.android)
 * - Gemini Live / Assist screen overlay ("Ask about screen")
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
     * Sends the composite screenshot + ink directly into a chosen AI app.
     * For DualPlane Gemini (WebView multi-account app), places the image URI on the clipboard
     * and launches DualPlane Gemini directly so the user can paste immediately into any Gemini Web tab.
     */
    fun sendToSpecificAiApp(
        context: Context,
        bitmap: Bitmap,
        packageName: String,
        appLabel: String,
        prompt: String = ""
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
                if (launch != null) {
                    context.startActivity(launch)
                    Toast.makeText(context, "Opened DualPlane Gemini \u2014 capture copied to clipboard", Toast.LENGTH_SHORT).show()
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
            val ok = runCatching {
                context.grantUriPermission(packageName, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                context.startActivity(shareIntent)
                true
            }.getOrDefault(false)
            if (ok) return true

            if (packageName == BARD_PACKAGE) {
                return sendToGeminiApp(context, bitmap, prompt)
            }

            // Fallback: system chooser
            val chooser = Intent.createChooser(
                Intent(shareIntent).apply { setPackage(null) },
                "Send to $appLabel"
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
            true
        } catch (t: Throwable) {
            Toast.makeText(context, "Could not open $appLabel: ${t.message}", Toast.LENGTH_SHORT).show()
            false
        }
    }

    /**
     * Saves the composite screenshot + ink to FileProvider cache and shares it directly into
     * the official Gemini Android App so the user gets full Gemini 4 / Spark / Pro mode standalone.
     */
    fun sendToGeminiApp(context: Context, bitmap: Bitmap, prompt: String = ""): Boolean {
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

            val directBard = Intent(baseIntent).apply {
                setPackage(BARD_PACKAGE)
            }
            val launchedDirect = runCatching {
                context.grantUriPermission(BARD_PACKAGE, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                context.startActivity(directBard)
                true
            }.getOrDefault(false)

            if (launchedDirect) return true

            val compBard = Intent(baseIntent).apply {
                component = ComponentName(BARD_PACKAGE, BARD_ENTRY_ACTIVITY)
            }
            val launchedComp = runCatching {
                context.grantUriPermission(BARD_PACKAGE, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                context.startActivity(compBard)
                true
            }.getOrDefault(false)

            if (launchedComp) return true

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
