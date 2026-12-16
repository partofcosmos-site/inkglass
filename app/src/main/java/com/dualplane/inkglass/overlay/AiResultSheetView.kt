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
import android.view.MotionEvent
import android.view.View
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
import kotlin.math.abs

/**
 * InkGlass v6.4.0 - God-Tier 3-State Ink-Native AI Studio.
 *   - 3 Window States: FULL (drag-anywhere) <-> PINNED (translucent corner card) <-> MINIMIZED (48dp draggable AI Orb preserving session!)
 *   - Long-press Minimized Orb for 1-gesture silent Live Re-Check on updated S Pen ink
 *   - 7 Ink-Native Studio Modes + 5 Zero-Keyboard Smart Follow-Up Pills + Inline Multi-Turn Prompt Bar + Sentence-Chunked TTS
 */
class AiResultSheetView(
    context: Context,
    capturedBitmap: Bitmap,
    private val onClose: () -> Unit,
    private val onRecapture: (((Bitmap) -> Unit) -> Unit)? = null,
    private val onStateChange: ((SheetState) -> Unit)? = null,
    private val onDragBy: ((dx: Int, dy: Int) -> Unit)? = null
) : LinearLayout(context) {

    enum class SheetState { FULL, PINNED, MINIMIZED }

    private data class StudioMode(
        val id: String,
        val label: String,
        val accentColor: Int,
        val prompt: String
    )

    private data class QuickFollowUp(
        val label: String,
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

    private val quickFollowUps = listOf(
        QuickFollowUp("Simpler", "Explain that much more simply with a crisp everyday mental model."),
        QuickFollowUp("Why?", "Explain WHY that rule or step works from first principles in 3 concise bullets."),
        QuickFollowUp("Practice Q", "Give me 1 similar exam-level practice problem I can write and solve with my S Pen right now. Do NOT reveal the answer yet."),
        QuickFollowUp("Check Units", "Double-check all units, signs, assumptions, and edge cases in this solution."),
        QuickFollowUp("To LaTeX", "Rewrite the key steps and final result in clean, copy-ready LaTeX.")
    )

    private val dp = context.resources.displayMetrics.density
    private var currentBitmap: Bitmap = capturedBitmap
    private var sheetState: SheetState = SheetState.FULL

    private val orbView: TextView
    private val panelContainer: LinearLayout
    private val headerBar: LinearLayout
    private val titleLabel: TextView
    private val statusLabel: TextView
    private val recheckBtn: TextView
    private val pinBtn: TextView
    private val minBtn: TextView
    private val modeScroll: HorizontalScrollView
    private val resultView: TextView
    private val scrollView: ScrollView
    private val quickFollowScroll: HorizontalScrollView
    private val followRow: LinearLayout
    private val followUpInput: EditText
    private val footerRow: LinearLayout
    private val speakBtn: TextView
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
        elevation = 22 * dp

        // Init native Android TTS for sentence-chunked streaming audio
        tts = TextToSpeech(context.applicationContext) { status ->
            ttsReady = (status == TextToSpeech.SUCCESS)
            if (ttsReady) {
                runCatching { tts?.language = Locale.US }
            }
        }

        // === 1. MINIMIZED FLOATING AI ORB (48dp glowing circle, drag-anywhere, tap=restore, long-press=Re-Check) ===
        orbView = TextView(context).apply {
            text = "\u2726"
            textSize = 20f
            setTextColor(0xFFE9D5FF.toInt())
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xF2121B30.toInt())
                setStroke((2f * dp).toInt(), 0xFF38BDF8.toInt())
            }
            elevation = 16 * dp
            layoutParams = LayoutParams((48 * dp).toInt(), (48 * dp).toInt())
            visibility = View.GONE
            attachDraggableOrbTouch(this)
        }
        addView(orbView)

        // === 2. MAIN STUDIO / PINNED PANEL ===
        panelContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            background = GradientDrawable().apply {
                setColor(0xF60B1220.toInt())
                cornerRadius = 20 * dp
                setStroke((1.3f * dp).toInt(), 0x99A78BFA.toInt())
            }
            setPadding((14 * dp).toInt(), (11 * dp).toInt(), (14 * dp).toInt(), (11 * dp).toInt())
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        addView(panelContainer)

        // Header (Drag-anywhere handle!): Title | Status | Re-Check | Pin | Minimize (?) | Close (?)
        headerBar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        attachDraggableHeaderTouch(headerBar)

        titleLabel = TextView(context).apply {
            text = "\u2726 Ink AI Studio"
            textSize = 13f
            setTextColor(0xFFE9D5FF.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        headerBar.addView(titleLabel)

        statusLabel = TextView(context).apply {
            text = "Ready"
            textSize = 10f
            setTextColor(0xFF94A3B8.toInt())
            setPadding((4 * dp).toInt(), 0, (6 * dp).toInt(), 0)
        }
        headerBar.addView(statusLabel)

        recheckBtn = TextView(context).apply {
            text = "\u21BB Re-Check"
            textSize = 10.5f
            setTextColor(0xFF0B1220.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            background = GradientDrawable().apply {
                setColor(0xFF34D399.toInt())
                cornerRadius = 9 * dp
            }
            setPadding((8 * dp).toInt(), (4 * dp).toInt(), (8 * dp).toInt(), (4 * dp).toInt())
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                rightMargin = (5 * dp).toInt()
            }
            visibility = if (onRecapture != null) View.VISIBLE else View.GONE
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                triggerLiveRecheck()
            }
        }
        headerBar.addView(recheckBtn)

        pinBtn = TextView(context).apply {
            text = "Pin"
            textSize = 10.5f
            setTextColor(0xFFE2E8F0.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            background = GradientDrawable().apply {
                setColor(0xFF1E293B.toInt())
                cornerRadius = 9 * dp
                setStroke((1 * dp).toInt(), 0x6638BDF8.toInt())
            }
            setPadding((8 * dp).toInt(), (4 * dp).toInt(), (8 * dp).toInt(), (4 * dp).toInt())
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                rightMargin = (5 * dp).toInt()
            }
            visibility = if (onStateChange != null) View.VISIBLE else View.GONE
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                setState(if (sheetState == SheetState.PINNED) SheetState.FULL else SheetState.PINNED)
            }
        }
        headerBar.addView(pinBtn)

        minBtn = TextView(context).apply {
            text = "\u2014"
            textSize = 12f
            setTextColor(0xFF38BDF8.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(0xFF1E293B.toInt())
                cornerRadius = 9 * dp
                setStroke((1 * dp).toInt(), 0x66A78BFA.toInt())
            }
            setPadding((8 * dp).toInt(), (3 * dp).toInt(), (8 * dp).toInt(), (3 * dp).toInt())
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                rightMargin = (5 * dp).toInt()
            }
            visibility = if (onStateChange != null) View.VISIBLE else View.GONE
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                setState(SheetState.MINIMIZED)
            }
        }
        headerBar.addView(minBtn)

        headerBar.addView(TextView(context).apply {
            text = "\u2715"
            textSize = 15f
            setTextColor(0xFFCBD5E1.toInt())
            gravity = Gravity.CENTER
            setPadding((5 * dp).toInt(), (3 * dp).toInt(), (2 * dp).toInt(), (3 * dp).toInt())
            setOnClickListener {
                dispose()
                onClose()
            }
        })
        panelContainer.addView(headerBar)

        // Scrollable 7-Mode Ink-Native Studio Bar
        modeScroll = HorizontalScrollView(context).apply {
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
        panelContainer.addView(modeScroll)
        refreshModeChipStyles()

        // Scrollable streaming answer body
        scrollView = ScrollView(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, (215 * dp).toInt()).apply {
                topMargin = (9 * dp).toInt()
            }
        }
        resultView = TextView(context).apply {
            text = "Analyzing your screen & handwritten ink\u2026"
            textSize = 13.5f
            setTextColor(0xFFF1F5F9.toInt())
            setLineSpacing(0f, 1.32f)
            setTextIsSelectable(true)
        }
        scrollView.addView(resultView)
        panelContainer.addView(scrollView)

        // 1-Tap Zero-Keyboard Smart Follow-Up Pills
        quickFollowScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = (8 * dp).toInt()
            }
        }
        val quickRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        quickFollowUps.forEachIndexed { idx, qf ->
            quickRow.addView(TextView(context).apply {
                text = qf.label
                textSize = 10.5f
                setTextColor(0xFFBAE6FD.toInt())
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                background = GradientDrawable().apply {
                    setColor(0xFF102038.toInt())
                    cornerRadius = 10 * dp
                    setStroke((1 * dp).toInt(), 0x5538BDF8.toInt())
                }
                setPadding((10 * dp).toInt(), (4 * dp).toInt(), (10 * dp).toInt(), (4 * dp).toInt())
                layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    if (idx > 0) leftMargin = (6 * dp).toInt()
                }
                setOnClickListener {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    submitFollowUpText(qf.prompt, qf.label)
                }
            })
        }
        quickFollowScroll.addView(quickRow)
        panelContainer.addView(quickFollowScroll)

        // Multi-Turn Follow-Up / Custom Prompt Bar
        followRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = (8 * dp).toInt()
            }
        }
        followUpInput = EditText(context).apply {
            hint = "Ask a follow-up or custom ink prompt\u2026"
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
        panelContainer.addView(followRow)

        // Footer actions: Copy | Voice | Setup
        footerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = (8 * dp).toInt()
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
        footerRow.addView(copyBtn, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        footerRow.addView(speakBtn, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = (6 * dp).toInt() })
        footerRow.addView(setupBtn, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = (6 * dp).toInt() })
        panelContainer.addView(footerRow)

        // Auto-run Red-Pen Grade if configured (including Personal Key Vault!), else show instant setup guide
        if (InkSettings.hasAiConfigured(context)) {
            selectMode(modes.first())
        } else {
            statusLabel.text = "Key Needed"
            resultView.text = "Set your free Gemini AI Studio key (or Cloudflare Worker URL) in InkGlass -> Tap Setup below.\n\nOnce configured, Ink-Native AI Studio unlocks Red-Pen Grading, Socratic Hints, LaTeX/Markdown export, Flashcards, Clean Diagrams, Deep Solve, Live Re-Check Loop, Pin-to-Screen, and Minimize-to-Orb directly over any app."
        }
    }

    private fun attachDraggableHeaderTouch(v: View) {
        var lastX = 0f
        var lastY = 0f
        var dragging = false
        v.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastX = ev.rawX
                    lastY = ev.rawY
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - lastX).toInt()
                    val dy = (ev.rawY - lastY).toInt()
                    if (dragging || abs(dx) > (4 * dp) || abs(dy) > (4 * dp)) {
                        dragging = true
                        onDragBy?.invoke(dx, dy)
                        lastX = ev.rawX
                        lastY = ev.rawY
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragging = false
                    true
                }
                else -> false
            }
        }
    }

    private fun attachDraggableOrbTouch(v: View) {
        var downX = 0f
        var downY = 0f
        var lastX = 0f
        var lastY = 0f
        var moved = false
        var longPressTriggered = false
        val longPressRunnable = Runnable {
            if (!moved && sheetState == SheetState.MINIMIZED) {
                longPressTriggered = true
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                setState(SheetState.FULL)
                triggerLiveRecheck()
            }
        }
        v.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    lastX = ev.rawX
                    lastY = ev.rawY
                    moved = false
                    longPressTriggered = false
                    v.postDelayed(longPressRunnable, 420L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - lastX).toInt()
                    val dy = (ev.rawY - lastY).toInt()
                    if (moved || abs(ev.rawX - downX) > (6 * dp) || abs(ev.rawY - downY) > (6 * dp)) {
                        if (!moved) {
                            moved = true
                            v.removeCallbacks(longPressRunnable)
                        }
                        onDragBy?.invoke(dx, dy)
                        lastX = ev.rawX
                        lastY = ev.rawY
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    v.removeCallbacks(longPressRunnable)
                    if (!moved && !longPressTriggered) {
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        setState(SheetState.FULL)
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(longPressRunnable)
                    true
                }
                else -> false
            }
        }
    }

    fun setState(newState: SheetState) {
        sheetState = newState
        when (newState) {
            SheetState.MINIMIZED -> {
                panelContainer.visibility = View.GONE
                orbView.visibility = View.VISIBLE
                alpha = 0.95f
            }
            SheetState.PINNED -> {
                orbView.visibility = View.GONE
                panelContainer.visibility = View.VISIBLE
                alpha = 0.88f
                pinBtn.text = "Expand"
                recheckBtn.text = "\u21BB"
                titleLabel.text = "\u2726 Pinned"
                statusLabel.visibility = View.GONE
                modeScroll.visibility = View.GONE
                quickFollowScroll.visibility = View.GONE
                followRow.visibility = View.GONE
                footerRow.visibility = View.GONE
                scrollView.layoutParams = (scrollView.layoutParams as LayoutParams).apply {
                    height = (125 * dp).toInt()
                    topMargin = (6 * dp).toInt()
                }
                resultView.textSize = 12f
            }
            SheetState.FULL -> {
                orbView.visibility = View.GONE
                panelContainer.visibility = View.VISIBLE
                alpha = 1.0f
                pinBtn.text = "Pin"
                recheckBtn.text = "\u21BB Re-Check"
                titleLabel.text = "\u2726 Ink AI Studio"
                statusLabel.visibility = View.VISIBLE
                modeScroll.visibility = View.VISIBLE
                quickFollowScroll.visibility = View.VISIBLE
                followRow.visibility = View.VISIBLE
                footerRow.visibility = View.VISIBLE
                scrollView.layoutParams = (scrollView.layoutParams as LayoutParams).apply {
                    height = (215 * dp).toInt()
                    topMargin = (9 * dp).toInt()
                }
                resultView.textSize = 13.5f
            }
        }
        onStateChange?.invoke(newState)
    }

    private fun triggerLiveRecheck() {
        val recap = onRecapture ?: return
        statusLabel.text = "Capturing\u2026"
        statusLabel.setTextColor(0xFF34D399.toInt())
        val prevContext = latestText.take(1400)
        recap.invoke { freshBitmap ->
            currentBitmap = freshBitmap
            val recheckPrompt = if (prevContext.isNotBlank()) {
                "LIVE INK RE-CHECK: The user just updated their handwritten work on screen after your previous feedback:\n---\n$prevContext\n---\n\nInspect their NEW handwriting in this fresh composite screenshot. Immediately say whether they fixed the issue (Verified / Almost / Still Off), grade the new step concisely, and give the next minimal red-pen nudge."
            } else {
                modes.first().prompt
            }
            runPrompt(recheckPrompt, "Re-Check")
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
        submitFollowUpText(q, "Follow-Up")
    }

    private fun submitFollowUpText(q: String, tag: String) {
        val contextSnippet = latestText.take(1600)
        val combinedPrompt = if (contextSnippet.isNotBlank()) {
            "Context from previous analysis of this same annotated screen:\n---\n$contextSnippet\n---\n\nUser follow-up request: $q\nAnswer directly, concisely, and accurately referencing both the image and prior analysis."
        } else {
            "User question about this annotated screen & handwritten ink: $q"
        }
        runPrompt(combinedPrompt, tag)
    }

    private fun runPrompt(prompt: String, tag: String) {
        activeHandle?.cancel()
        runCatching { tts?.stop() }
        latestText = ""
        spokenOffset = 0
        turnCount++
        statusLabel.text = "T$turnCount \u00b7 $tag\u2026"
        statusLabel.setTextColor(0xFFA78BFA.toInt())
        resultView.text = "Streaming $tag\u2026"

        activeHandle = InkAiClient.solveAsync(
            context = context,
            compositeBitmap = currentBitmap,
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
                statusLabel.text = "T$turnCount \u00b7 $tag \u00b7 $model"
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
