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
import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.dualplane.inkglass.InkSettings
import com.dualplane.inkglass.MainActivity
import com.dualplane.inkglass.ai.InkAiClient
import java.util.Locale

/**
 * InkGlass v6.2.0 - Ink-Native AI Studio Overlay Sheet.
 * Goes far beyond built-in Circle to Search with 7 ink-native workflows:
 *   1. Red-Pen Grade (diagnoses exact line where handwritten math/work went wrong)
 *   2. Socratic Hint (1 targeted nudge without spoiling the final answer)
 *   3. LaTeX / MD (clean copy-ready LaTeX + Markdown from handwriting/diagrams)
 *   4. Flashcards (Anki/Quizlet Q&A deck extracted from annotated notes)
 *   5. Clean Diagram (structured Mermaid / ASCII diagram + labeled component map)
 *   6. Deep Solve (full step-by-step derivation & verified final answer)
 *   7. Explain (connects circled/annotated content to underlying concepts)
 * Plus inline Multi-Turn Follow-Up / Custom Prompt input & sentence-chunked TTS.
 */
class AiResultSheetView(
    context: Context,
    private val capturedBitmap: Bitmap,
    private val onClose: () -> Unit
) : LinearLayout(context) {

    private data class StudioMode(
        val id: String,
        val label: String,
        val accentColor: Int,
        val prompt: String
    )

    private val modes = listOf(
        StudioMode(
            id = "grade",
            label = "Red-Pen Grade",
            accentColor = 0xFFFB7185.toInt(),
            prompt = "Act as a sharp red-pen STEM & exam tutor inspecting this annotated screen + handwritten ink. " +
                "If handwritten work is present, check every step: pinpoint the EXACT line of any sign error, algebra slip, formula mistake, or logic gap, give a quick verdict (Correct / Almost / Needs Fix), and show the minimal red-pen fix. " +
                "If there is no handwritten attempt yet, clearly state the problem shown and give the cleanest solution path."
        ),
        StudioMode(
            id = "hint",
            label = "Socratic Hint",
            accentColor = 0xFFFBBF24.toInt(),
            prompt = "Do NOT give away the final answer. Look at the annotated screen and any handwritten ink, identify where the user is currently stuck or what the next key insight is, and give ONE concise Socratic hint + one guiding question so they can finish it themselves."
        ),
        StudioMode(
            id = "latex",
            label = "LaTeX / MD",
            accentColor = 0xFF38BDF8.toInt(),
            prompt = "Transcribe all handwritten math, chemical equations, tables, code, and structured annotations in this image into clean, copy-ready Markdown with standard LaTeX (\$...\$ inline and \$\$...\$\$ display). Output ONLY the clean transcription with no filler."
        ),
        StudioMode(
            id = "cards",
            label = "Flashcards",
            accentColor = 0xFF34D399.toInt(),
            prompt = "Extract 3 to 5 high-yield study flashcards (Anki/Quizlet format) from the highlighted, circled, or handwritten material in this image. Format strictly as:\nQ1: ...\nA1: ...\nKeep each answer crisp, accurate, and exam-ready."
        ),
        StudioMode(
            id = "diagram",
            label = "Clean Diagram",
            accentColor = 0xFFA78BFA.toInt(),
            prompt = "Convert the handwritten sketch, flowchart, circuit, architecture, or annotated figure in this image into: (1) a clean Mermaid diagram block (```mermaid ... ```) OR crisp ASCII schematic, and (2) a concise bullet list of each labeled component and its role."
        ),
        StudioMode(
            id = "solve",
            label = "Deep Solve",
            accentColor = 0xFF60A5FA.toInt(),
            prompt = "Solve the circled, underlined, or handwritten problem in this image completely. Show clear numbered steps, key formulas/assumptions, edge cases if any, and a bold Final Answer at the end."
        ),
        StudioMode(
            id = "explain",
            label = "Explain",
            accentColor = 0xFFC084FC.toInt(),
            prompt = "Explain the circled or annotated concept in this image with crystal clarity. Connect any handwritten notes directly to the underlying text/diagram, give one intuitive mental model, and list 2 common pitfalls to watch out for."
        )
    )

    private val dp = context.resources.displayMetrics.density
    private val statusLabel: TextView
    private val resultView: TextView
    private val scrollView: ScrollView
    private val speakBtn: TextView
    private val followUpInput: EditText
    private val modeChips = mutableMapOf<String, TextView>()

    private var activeModeId: String = modes.first().id
    private var activeHandle: InkAiClient.StreamHandle? = null
    private var latestText = ""
    private var turnCount = 0
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var ttsEnabled = InkSettings.isAiTtsAutoEnabled(context)
    private var spokenOffset = 0

    init {
        orientation = VERTICAL
        background = GradientDrawable().apply {
            setColor(0xF60B1220.toInt())
            cornerRadius = 20 * dp
            setStroke((1.3f * dp).toInt(), 0x99A78BFA.toInt())
        }
        elevation = 22 * dp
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
            text = "✦ Ink-Native AI Studio"
            textSize = 13.5f
            setTextColor(0xFFE9D5FF.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        })

        statusLabel = TextView(context).apply {
            text = "Ready"
            textSize = 10.5f
            setTextColor(0xFF94A3B8.toInt())
            setPadding((6 * dp).toInt(), 0, (8 * dp).toInt(), 0)
        }
        header.addView(statusLabel)

        header.addView(TextView(context).apply {
            text = "✕"
            textSize = 15f
            setTextColor(0xFFCBD5E1.toInt())
            gravity = Gravity.CENTER
            setPadding((8 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt())
            setOnClickListener {
                dispose()
                onClose()
            }
        })
        addView(header)

        // Scrollable 7-Mode Ink-Native Studio Bar
        val modeScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = (8 * dp).toInt()
            }
        }
        val chipRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        modes.forEachIndexed { idx, mode ->
            val chip = TextView(context).apply {
                text = mode.label
                textSize = 11.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setPadding((11 * dp).toInt(), (6 * dp).toInt(), (11 * dp).toInt(), (6 * dp).toInt())
                layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    if (idx > 0) leftMargin = (6 * dp).toInt()
                }
                setOnClickListener {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    selectMode(mode)
                }
            }
            modeChips[mode.id] = chip
            chipRow.addView(chip)
        }
        modeScroll.addView(chipRow)
        addView(modeScroll)
        refreshModeChipStyles()

        // Scrollable streaming answer body
        scrollView = ScrollView(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, (235 * dp).toInt()).apply {
                topMargin = (10 * dp).toInt()
            }
        }
        resultView = TextView(context).apply {
            text = "Analyzing your screen & handwritten ink…"
            textSize = 13.5f
            setTextColor(0xFFF1F5F9.toInt())
            setLineSpacing(0f, 1.32f)
            setTextIsSelectable(true)
        }
        scrollView.addView(resultView)
        addView(scrollView)

        // Multi-Turn Follow-Up / Custom Prompt Bar
        val followRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = (9 * dp).toInt()
            }
        }
        followUpInput = EditText(context).apply {
            hint = "Ask a follow-up or custom ink prompt…"
            textSize = 12.5f
            setTextColor(0xFFF8FAFC.toInt())
            setHintTextColor(0xFF64748B.toInt())
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_SEND
            background = GradientDrawable().apply {
                setColor(0xFF131D31.toInt())
                cornerRadius = 11 * dp
                setStroke((1 * dp).toInt(), 0x5538BDF8.toInt())
            }
            setPadding((11 * dp).toInt(), (7 * dp).toInt(), (11 * dp).toInt(), (7 * dp).toInt())
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) {
                    submitFollowUp()
                    true
                } else {
                    false
                }
            }
        }
        followRow.addView(followUpInput)

        val askBtn = TextView(context).apply {
            text = "Ask"
            textSize = 12f
            setTextColor(0xFF0B1220.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(0xFF38BDF8.toInt())
                cornerRadius = 11 * dp
            }
            setPadding((14 * dp).toInt(), (8 * dp).toInt(), (14 * dp).toInt(), (8 * dp).toInt())
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                leftMargin = (7 * dp).toInt()
            }
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                submitFollowUp()
            }
        }
        followRow.addView(askBtn)
        addView(followRow)

        // Footer actions: Copy | Voice | Setup
        val footer = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = (9 * dp).toInt()
            }
        }
        val copyBtn = makeActionBtn("Copy", 0xFF38BDF8.toInt()) {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("InkGlass AI", latestText.ifBlank { resultView.text }))
            Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
        }
        speakBtn = makeActionBtn(if (ttsEnabled) "Voice: ON" else "Voice: OFF", 0xFFA78BFA.toInt()) {
            ttsEnabled = !ttsEnabled
            InkSettings.setAiTtsAutoEnabled(context, ttsEnabled)
            speakBtn.text = if (ttsEnabled) "Voice: ON" else "Voice: OFF"
            if (!ttsEnabled) {
                runCatching { tts?.stop() }
            } else if (latestText.isNotBlank()) {
                spokenOffset = 0
                speakNewSentences(latestText, flushFirst = true)
            }
        }
        val setupBtn = makeActionBtn("Setup", 0xFF94A3B8.toInt()) {
            dispose()
            onClose()
            runCatching {
                context.startActivity(Intent(context, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            }
        }
        footer.addView(copyBtn, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        footer.addView(speakBtn, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = (6 * dp).toInt() })
        footer.addView(setupBtn, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = (6 * dp).toInt() })
        addView(footer)

        // Auto-run Red-Pen Grade if configured, else show instant setup guide
        if (InkSettings.hasAiConfigured(context)) {
            selectMode(modes.first())
        } else {
            statusLabel.text = "Key Needed"
            resultView.text = "Set your free Gemini AI Studio key (or Cloudflare Worker URL) in InkGlass -> Tap Setup below.\n\nOnce configured, Ink-Native AI Studio unlocks Red-Pen Grading, Socratic Hints, LaTeX/Markdown export, Flashcards, Clean Diagrams, Deep Solve, and Multi-Turn Follow-Ups directly over any app."
        }
    }

    private fun refreshModeChipStyles() {
        modes.forEach { mode ->
            val chip = modeChips[mode.id] ?: return@forEach
            val active = (mode.id == activeModeId)
            chip.setTextColor(if (active) 0xFF0B1220.toInt() else 0xFFE2E8F0.toInt())
            chip.background = GradientDrawable().apply {
                setColor(if (active) mode.accentColor else 0xFF1E293B.toInt())
                cornerRadius = 11 * dp
                setStroke((1 * dp).toInt(), if (active) mode.accentColor else 0x4494A3B8.toInt())
            }
        }
    }

    private fun selectMode(mode: StudioMode) {
        activeModeId = mode.id
        refreshModeChipStyles()
        runPrompt(mode.prompt, mode.label)
    }

    private fun submitFollowUp() {
        val q = followUpInput.text?.toString()?.trim().orEmpty()
        if (q.isBlank()) return
        followUpInput.setText("")
        val contextSnippet = latestText.take(1600)
        val combinedPrompt = if (contextSnippet.isNotBlank()) {
            "Context from previous analysis of this same annotated screen:\n---\n$contextSnippet\n---\n\nUser follow-up question: $q\nAnswer directly, concisely, and accurately referencing both the image and prior analysis."
        } else {
            "User question about this annotated screen & handwritten ink: $q"
        }
        runPrompt(combinedPrompt, "Follow-Up")
    }

    private fun runPrompt(prompt: String, tag: String) {
        activeHandle?.cancel()
        runCatching { tts?.stop() }
        latestText = ""
        spokenOffset = 0
        turnCount++
        statusLabel.text = "$tag…"
        statusLabel.setTextColor(0xFFA78BFA.toInt())
        resultView.text = "Streaming $tag…"

        activeHandle = InkAiClient.solveAsync(
            context = context,
            compositeBitmap = capturedBitmap,
            userPrompt = prompt,
            onDelta = { _, full ->
                latestText = full
                resultView.text = full
                scrollView.post { scrollView.fullScroll(ScrollView.FOCUS_DOWN) }
                if (ttsEnabled) speakNewSentences(full, flushFirst = false)
            },
            onComplete = { full, model ->
                latestText = full
                resultView.text = full
                statusLabel.text = "$tag · $model"
                statusLabel.setTextColor(0xFF4ADE80.toInt())
                if (ttsEnabled) speakNewSentences(full, flushFirst = false, flushTail = true)
            },
            onError = { err ->
                statusLabel.text = "Error"
                statusLabel.setTextColor(0xFFF87171.toInt())
                resultView.text = err
            }
        )
    }

    private fun speakNewSentences(full: String, flushFirst: Boolean, flushTail: Boolean = false) {
        if (!ttsReady) return
        val remaining = if (spokenOffset < full.length) full.substring(spokenOffset) else return
        val boundary = maxOf(remaining.lastIndexOf(". "), remaining.lastIndexOf("? "), remaining.lastIndexOf("! "), remaining.lastIndexOf('\n'))
        val chunk = when {
            boundary >= 0 -> {
                spokenOffset += boundary + 1
                remaining.substring(0, boundary + 1)
            }
            flushTail && remaining.isNotBlank() -> {
                spokenOffset = full.length
                remaining
            }
            else -> return
        }
        val clean = chunk.replace(Regex("[*#`]"), "").replace("$", "").trim()
        if (clean.isNotBlank()) {
            val mode = if (flushFirst) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            runCatching { tts?.speak(clean, mode, null, "ink_${spokenOffset}") }
        }
    }

    private fun makeActionBtn(label: String, strokeColor: Int, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            textSize = 12f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            background = GradientDrawable().apply {
                setColor(0xFF172236.toInt())
                cornerRadius = 11 * dp
                setStroke((1 * dp).toInt(), (strokeColor and 0x00FFFFFF) or 0x77000000)
            }
            setPadding(0, (8 * dp).toInt(), 0, (8 * dp).toInt())
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onClick()
            }
        }
    }

    fun dispose() {
        activeHandle?.cancel()
        activeHandle = null
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
    }
}
