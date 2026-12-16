package com.dualplane.inkglass.overlay

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.dualplane.inkglass.InkSettings
import com.dualplane.inkglass.MainActivity
import com.dualplane.inkglass.ai.InkAiClient
import java.util.Locale

/**
 * InkGlass v6.0.0 — Circle-to-Solve AI Overlay Sheet with Sentence-Chunked Voice Readout.
 * Pure stateless HTTP/2 SSE + native Android TextToSpeech (zero WebSockets).
 */
class AiResultSheetView(
    context: Context,
    private val capturedBitmap: Bitmap,
    private val onClose: () -> Unit
) : LinearLayout(context) {

    private val dp = context.resources.displayMetrics.density
    private val statusLabel: TextView
    private val resultView: TextView
    private val scrollView: ScrollView
    private val speakBtn: TextView

    private var activeHandle: InkAiClient.StreamHandle? = null
    private var latestText = ""
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var ttsEnabled = InkSettings.isAiTtsAutoEnabled(context)
    private var spokenOffset = 0

    init {
        orientation = VERTICAL
        background = GradientDrawable().apply {
            setColor(0xF50B1220.toInt())
            cornerRadius = 20 * dp
            setStroke((1.2f * dp).toInt(), 0x88A78BFA.toInt())
        }
        elevation = 20 * dp
        setPadding((14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())

        // Init native Android TTS for sentence-chunked streaming audio
        tts = TextToSpeech(context.applicationContext) { status ->
            ttsReady = (status == TextToSpeech.SUCCESS)
            if (ttsReady) {
                runCatching { tts?.language = Locale.US }
            }
        }

        // Header
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(context).apply {
            text = "✦ InkGlass AI"
            textSize = 13.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(0xFFC4B5FD.toInt())
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        })

        speakBtn = buildActionPill(if (ttsEnabled) "🔊 Voice" else "🔇 Muted", 0x26A78BFA, 0xFFE9D5FF.toInt()) {
            ttsEnabled = !ttsEnabled
            InkSettings.setAiTtsAutoEnabled(context, ttsEnabled)
            speakBtn.text = if (ttsEnabled) "🔊 Voice" else "🔇 Muted"
            if (!ttsEnabled) {
                runCatching { tts?.stop() }
            } else if (latestText.isNotBlank()) {
                speakText(latestText, flush = true)
            }
        }
        header.addView(speakBtn)

        header.addView(buildActionPill("Copy", 0x2438BDF8, 0xFF7DD3FC.toInt()) {
            if (latestText.isNotBlank()) {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("InkGlass AI", latestText))
                Toast.makeText(context, "Copied AI answer", Toast.LENGTH_SHORT).show()
            }
        })

        header.addView(buildActionPill("✕", 0x33FB7185, 0xFFFDA4AF.toInt()) {
            dispose()
            onClose()
        })
        addView(header)

        // Quick prompt chips
        val chipRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            setPadding(0, (8 * dp).toInt(), 0, (6 * dp).toInt())
        }
        val presets = listOf(
            "Solve" to "Solve the circled or handwritten problem step by step. Give the final answer first.",
            "Explain" to "Explain the circled concept, diagram, or formula clearly and concisely.",
            "Check" to "Check my handwritten work for any mistakes and show the exact corrected step.",
            "OCR" to "Transcribe all handwritten notes and math equations cleanly."
        )
        presets.forEach { (label, prompt) ->
            chipRow.addView(buildActionPill(label, 0x22FFFFFF, 0xFFE2E8F0.toInt()) {
                runQuery(prompt)
            })
        }
        if (!InkSettings.hasAiConfigured(context)) {
            chipRow.addView(buildActionPill("⚙ Setup", 0x33FACC15, 0xFFFDE047.toInt()) {
                dispose()
                onClose()
                context.startActivity(Intent(context, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            })
        }
        addView(chipRow)

        statusLabel = TextView(context).apply {
            text = "Capturing screen + ink..."
            textSize = 11f
            setTextColor(0xFF94A3B8.toInt())
            setPadding(0, 0, 0, (4 * dp).toInt())
        }
        addView(statusLabel)

        resultView = TextView(context).apply {
            textSize = 13.5f
            setLineSpacing(4 * dp, 1.0f)
            setTextColor(0xFFF8FAFC.toInt())
            setTextIsSelectable(true)
        }
        scrollView = ScrollView(context).apply {
            addView(resultView)
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, (220 * dp).toInt())
        }
        addView(scrollView)

        // Auto-start with Solve
        runQuery(presets.first().second)
    }

    private fun buildActionPill(label: String, bg: Int, fg: Int, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(fg)
            background = GradientDrawable().apply {
                setColor(bg)
                cornerRadius = 10 * dp
            }
            setPadding((9 * dp).toInt(), (4 * dp).toInt(), (9 * dp).toInt(), (4 * dp).toInt())
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = (6 * dp).toInt()
            }
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onClick()
            }
        }
    }

    private fun runQuery(prompt: String) {
        activeHandle?.cancel()
        runCatching { tts?.stop() }
        latestText = ""
        spokenOffset = 0
        resultView.text = ""
        statusLabel.text = "Streaming answer..."

        activeHandle = InkAiClient.solveAsync(
            context = context,
            compositeBitmap = capturedBitmap,
            userPrompt = prompt,
            onDelta = { _, full ->
                latestText = full
                resultView.text = full
                scrollView.post { scrollView.fullScroll(ScrollView.FOCUS_DOWN) }
                flushCompletedSentencesToTts(full)
            },
            onComplete = { full, model ->
                latestText = full
                resultView.text = full.ifBlank { "No response returned." }
                statusLabel.text = "Done · $model"
                flushRemainingToTts(full)
            },
            onError = { err ->
                statusLabel.text = "AI unavailable"
                resultView.text = err
            }
        )
    }

    private fun flushCompletedSentencesToTts(full: String) {
        if (!ttsEnabled || !ttsReady || full.length <= spokenOffset) return
        val pending = full.substring(spokenOffset)
        val endIdx = pending.indexOfAny(charArrayOf('.', '!', '?', '\n'))
        if (endIdx >= 12) {
            val sentence = pending.substring(0, endIdx + 1).trim()
            spokenOffset += endIdx + 1
            if (sentence.isNotEmpty()) {
                speakText(sentence, flush = false)
            }
        }
    }

    private fun flushRemainingToTts(full: String) {
        if (!ttsEnabled || !ttsReady || full.length <= spokenOffset) return
        val rest = full.substring(spokenOffset).trim()
        spokenOffset = full.length
        if (rest.isNotEmpty()) {
            speakText(rest, flush = false)
        }
    }

    private fun speakText(text: String, flush: Boolean) {
        if (!ttsReady) return
        val clean = text.replace(Regex("[`#*_]"), " ").trim()
        if (clean.isEmpty()) return
        val mode = if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        runCatching { tts?.speak(clean, mode, null, "inkai_${System.nanoTime()}") }
    }

    fun dispose() {
        activeHandle?.cancel()
        activeHandle = null
        runCatching { tts?.stop(); tts?.shutdown() }
        tts = null
        if (!capturedBitmap.isRecycled) {
            runCatching { capturedBitmap.recycle() }
        }
    }
}
