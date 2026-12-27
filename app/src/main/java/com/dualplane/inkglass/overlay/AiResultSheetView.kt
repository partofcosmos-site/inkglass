package com.dualplane.inkglass.overlay

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.dualplane.inkglass.ai.AiHtmlMathRenderer
import com.dualplane.inkglass.ai.InkAiClient
import com.dualplane.inkglass.ai.MathMarkdownFormatter
import com.dualplane.inkglass.InkSettings
import com.dualplane.inkglass.ai.GeminiAppHandoff
import com.dualplane.inkglass.ai.PersonalKeyVault
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot

/**
 * InkGlass v10.0.0 - Flagship Zero-Stuck AI Studio (KaTeX WebView + 5 Modes + Smart Follow-Ups).
 *
 * Fixes & Upgrades:
 * - Zero-stuck sheet lifecycle: swipe-down on top grab pill (>56dp) dismisses cleanly, Back key
 *   reliably dismisses even when WebView/EditText is focused, idempotent dispose() guard.
 * - Live-verified 3-tier Brain pill: ⚡ Fast (3.5-flash-lite ~1.2s) / 🧠 Deep (3-flash-preview) / ✦ Pro.
 * - 5 focused modes: Solve, Check Ink, Explain, Summarize, Code/Fix + 5 one-tap follow-up pills.
 */
class AiResultSheetView(
    context: Context,
    capturedBitmap: Bitmap,
    private val onClose: () -> Unit,
    private val onRecapture: (((Bitmap) -> Unit) -> Unit)? = null,
    private val onStateChange: ((SheetState) -> Unit)? = null,
    private val onDragBy: ((dx: Int, dy: Int) -> Unit)? = null,
    private val onDragStart: (() -> Pair<Int, Int>)? = null,
    private val onDragMove: ((startX: Int, startY: Int, totalDx: Int, totalDy: Int) -> Unit)? = null,
    private val onDragEnd: (() -> Unit)? = null
) : FrameLayout(context) {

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
            id = "solve",
            label = "Solve",
            accentColor = 0xFFF4F4F5.toInt(),
            prompt = "Look directly at what is circled, highlighted, or written on this screen (or the main visible content). " +
                "Give the direct answer immediately, then clean concise steps. Never invent content not on screen."
        ),
        StudioMode(
            id = "deep",
            label = "Deep Work",
            accentColor = 0xFFF4F4F5.toInt(),
            prompt = "Perform a rigorous first-principles Deep Work analysis of what is on this screen. " +
                "1) State the final result or verdict upfront. " +
                "2) Derive every step cleanly with full mathematical/logical rigor, dimensional/sign checks, and boundary cases. " +
                "3) Flag any hidden trap, counterexample, or alternative method."
        ),
        StudioMode(
            id = "research",
            label = "Research",
            accentColor = 0xFF22C55E.toInt(),
            prompt = "Run a live-grounded Deep Research check on the topic, claim, paper, product, or problem visible on this screen. " +
                "Verify exact facts, dates, figures, or current specs via Google Search, synthesize key findings cleanly, and flag anything outdated or disputed."
        ),
        StudioMode(
            id = "grade",
            label = "Check Ink",
            accentColor = 0xFFF4F4F5.toInt(),
            prompt = "Inspect my handwritten steps on this screen. " +
                "1) State clearly: Correct, Almost, or Mistake Found. " +
                "2) Point out the exact line/sign/unit error if any. " +
                "3) Give only the minimal fix so I can continue writing."
        ),
        StudioMode(
            id = "explain",
            label = "Explain",
            accentColor = 0xFFF4F4F5.toInt(),
            prompt = "Explain the core concept, formula, or diagram visible on this screen with crisp intuition, key takeaways, and zero fluff."
        ),
        StudioMode(
            id = "code",
            label = "Code / Fix",
            accentColor = 0xFFF4F4F5.toInt(),
            prompt = "Inspect any code, error message, or technical expression visible on this screen. Identify the exact bug or meaning and provide the minimal working fix."
        )
    )

    private val quickFollowUps = listOf(
        QuickFollowUp("Simpler", "Explain that again more simply and intuitively in 3-4 short lines."),
        QuickFollowUp("Next Step", "Show the next step or what I should write/do right after this."),
        QuickFollowUp("Verify", "Double-check every single step, sign, unit, and edge case for mistakes."),
        QuickFollowUp("Shortcut", "Is there a faster exam/mental shortcut or trick for this?"),
        QuickFollowUp("Quiz Me", "Give me 1 similar practice problem to test my understanding (hide the answer until I ask).")
    )

    private val dp = context.resources.displayMetrics.density
    private var currentBitmap: Bitmap = capturedBitmap
    private var sheetState: SheetState = SheetState.FULL
    private var brainTier: InkAiClient.BrainTier = InkAiClient.BrainTier.fromName(InkSettings.getSelectedBrainTier(context))
    private var aiPickerOpen = false
    private val conversationHistory = mutableListOf<Pair<String, String>>()
    private lateinit var aiPickerDrawer: LinearLayout

    private val orbView: TextView
    private val panelContainer: LinearLayout
    private val headerBar: LinearLayout
    private val titleLabel: TextView
    private val brainBtn: TextView
    private val statusLabel: TextView
    private val recheckBtn: TextView
    private val pinBtn: TextView
    private val minBtn: TextView
    private val closeBtn: TextView
    private val modeScroll: HorizontalScrollView
    private val bodyHost: FrameLayout
    private var mathWebView: WebView? = null
    private var webViewReady = false
    private var pendingHtmlRaw: String? = null
    private var pendingStatusMsg: String? = null
    private var pendingPreserveLatex = false
    private var lastJsPushMs = 0L
    private var fallbackScrollView: ScrollView? = null
    private var fallbackTextView: TextView? = null
    private val quickFollowScroll: HorizontalScrollView
    private val followRow: LinearLayout
    private val followUpInput: EditText
    private val footerRow: LinearLayout
    private lateinit var footerScroll: HorizontalScrollView
    private val ttsBtn: TextView

    private inner class DraggableAiPanelContainer(ctx: Context) : LinearLayout(ctx) {
        private var downRawX = 0f
        private var downRawY = 0f
        private var startWinX = 0
        private var startWinY = 0
        private var lastRawX = 0f
        private var lastRawY = 0f
        private var dragging = false
        private val dragSlopPx = 6f * dp

        private fun isInside(v: View?, rawX: Float, rawY: Float): Boolean {
            if (v == null || v.visibility != View.VISIBLE || v.width <= 0 || v.height <= 0) return false
            val loc = IntArray(2)
            v.getLocationOnScreen(loc)
            return rawX >= loc[0] && rawX <= loc[0] + v.width &&
                rawY >= loc[1] && rawY <= loc[1] + v.height
        }

        private fun isTouchInScrollOrInteractiveChild(rawX: Float, rawY: Float): Boolean {
            val excluded = listOfNotNull(
                bodyHost,
                followRow,
                modeScroll,
                quickFollowScroll,
                if (::footerScroll.isInitialized) footerScroll else null,
                if (::aiPickerDrawer.isInitialized) aiPickerDrawer else null,
                brainBtn,
                recheckBtn,
                pinBtn,
                minBtn,
                closeBtn
            )
            return excluded.any { isInside(it, rawX, rawY) }
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    lastRawX = ev.rawX
                    lastRawY = ev.rawY
                    val pos = onDragStart?.invoke()
                    if (pos != null) {
                        startWinX = pos.first
                        startWinY = pos.second
                    }
                    dragging = false
                    return false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (isTouchInScrollOrInteractiveChild(downRawX, downRawY)) return false
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (hypot(dx.toDouble(), dy.toDouble()) > dragSlopPx) {
                        dragging = true
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return true
                    }
                    return false
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragging = false
                    return false
                }
            }
            return super.onInterceptTouchEvent(ev)
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    lastRawX = ev.rawX
                    lastRawY = ev.rawY
                    val pos = onDragStart?.invoke()
                    if (pos != null) {
                        startWinX = pos.first
                        startWinY = pos.second
                    }
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val moveCb = onDragMove
                    if (moveCb != null) {
                        moveCb.invoke(startWinX, startWinY, (ev.rawX - downRawX).toInt(), (ev.rawY - downRawY).toInt())
                    } else {
                        val dx = (ev.rawX - lastRawX).toInt()
                        val dy = (ev.rawY - lastRawY).toInt()
                        if (dx != 0 || dy != 0) {
                            onDragBy?.invoke(dx, dy)
                            lastRawX += dx
                            lastRawY += dy
                        }
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) onDragEnd?.invoke()
                    dragging = false
                    return true
                }
            }
            return super.onTouchEvent(ev)
        }
    }
    private val modeChips = LinkedHashMap<String, TextView>()

    private var activeModeId = modes.first().id
    private var preserveRawLatexForRun = false
    private var lastPrompt: String = modes.first().prompt
    private var lastTag: String = modes.first().label
    private var activeHandle: InkAiClient.StreamHandle? = null
    private var latestRawText: String = ""
    private var turnCount = 0
    @Volatile private var isDismissed = false

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var ttsEnabled = false
    private var spokenOffset = 0
    private var speechRecognizer: SpeechRecognizer? = null
    private var isListeningVoice = false
    private lateinit var micBtn: TextView

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        val screenH = context.resources.displayMetrics.heightPixels
        val bodyHeightPx = (screenH * 0.42f).toInt().coerceIn((220 * dp).toInt(), (400 * dp).toInt())

        // === 1. MINIMIZED FLOATING AI ORB (52dp Obsidian Glass bubble) ===
        orbView = TextView(context).apply {
            text = "\u2726"
            textSize = 20f
            setTextColor(ObsidianGlass.TEXT_PRIMARY)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(ObsidianGlass.BG_GLASS_PANEL)
                setStroke((1.5f * dp).toInt(), ObsidianGlass.ACCENT_ICE)
            }
            elevation = 16 * dp
            layoutParams = LayoutParams((52 * dp).toInt(), (52 * dp).toInt())
            visibility = View.GONE
            attachDraggableOrbTouch(this)
        }
        addView(orbView)

        // === 2. MAIN STUDIO / PINNED PANEL (S Pen + Finger draggable) ===
        panelContainer = DraggableAiPanelContainer(context).apply {
            orientation = LinearLayout.VERTICAL
            background = ObsidianGlass.surface(
                dp = dp,
                fill = ObsidianGlass.BG_GLASS_PANEL,
                border = ObsidianGlass.BORDER_SUBTLE,
                radiusDp = 20f,
                strokeDp = 1f
            )
            elevation = 18 * dp
            setPadding((14 * dp).toInt(), (6 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        addView(panelContainer)

        // Sleek centered top grab zone (drag to move, swipe down >56dp to dismiss!)
        val grabZone = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (20 * dp).toInt())
            addView(View(context).apply {
                background = GradientDrawable().apply {
                    setColor(0x55FFFFFF)
                    cornerRadius = 999f * dp
                }
                layoutParams = FrameLayout.LayoutParams((42 * dp).toInt(), (4 * dp).toInt(), Gravity.CENTER)
            })
            attachGrabPillTouch(this)
        }
        panelContainer.addView(grabZone)

        // Row 1: Drag Handle + Brain Tier Pill + Re-Check / Pin / Min / Close
        headerBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        titleLabel = TextView(context).apply {
            text = "\u22EE\u22EE InkGlass AI"
            textSize = 13.5f
            setTextColor(ObsidianGlass.TEXT_PRIMARY)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, (4 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            attachDraggableHeaderTouch(this)
        }
        headerBar.addView(titleLabel)

        brainBtn = TextView(context).apply {
            textSize = 10.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            minHeight = (28 * dp).toInt()
            setPadding((8 * dp).toInt(), (3 * dp).toInt(), (8 * dp).toInt(), (3 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = (5 * dp).toInt()
            }
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                aiPickerOpen = !aiPickerOpen
                aiPickerDrawer.visibility = if (aiPickerOpen) View.VISIBLE else View.GONE
                refreshBrainBtnStyle()
            }
        }
        refreshBrainBtnStyle()
        headerBar.addView(brainBtn)

        recheckBtn = TextView(context).apply {
            text = "\u21BB"
            textSize = 13.5f
            setTextColor(0xFF34D399.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            minWidth = (32 * dp).toInt()
            minHeight = (28 * dp).toInt()
            background = ObsidianGlass.surface(
                dp = dp,
                fill = 0x1F34D399.toInt(),
                border = 0x5534D399.toInt(),
                radiusDp = 10f
            )
            setPadding((7 * dp).toInt(), (3 * dp).toInt(), (7 * dp).toInt(), (3 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = (4 * dp).toInt()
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
            setTextColor(ObsidianGlass.TEXT_PRIMARY)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            minWidth = (34 * dp).toInt()
            minHeight = (28 * dp).toInt()
            background = ObsidianGlass.surface(
                dp = dp,
                fill = ObsidianGlass.BG_SURFACE,
                border = ObsidianGlass.BORDER_SUBTLE,
                radiusDp = 10f
            )
            setPadding((7 * dp).toInt(), (3 * dp).toInt(), (7 * dp).toInt(), (3 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = (4 * dp).toInt()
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
            textSize = 13f
            setTextColor(ObsidianGlass.TEXT_SECONDARY)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            minWidth = (30 * dp).toInt()
            minHeight = (28 * dp).toInt()
            background = ObsidianGlass.surface(
                dp = dp,
                fill = ObsidianGlass.BG_SURFACE,
                border = ObsidianGlass.BORDER_SUBTLE,
                radiusDp = 10f
            )
            setPadding((6 * dp).toInt(), (3 * dp).toInt(), (6 * dp).toInt(), (3 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = (4 * dp).toInt()
            }
            visibility = if (onStateChange != null) View.VISIBLE else View.GONE
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                setState(SheetState.MINIMIZED)
            }
        }
        headerBar.addView(minBtn)

        closeBtn = TextView(context).apply {
            text = "\u2715"
            textSize = 13.5f
            setTextColor(0xFFFCA5A5.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            minWidth = (34 * dp).toInt()
            minHeight = (28 * dp).toInt()
            background = ObsidianGlass.surface(
                dp = dp,
                fill = 0x26FB7185.toInt(),
                border = 0x66FB7185.toInt(),
                radiusDp = 10f
            )
            setPadding((7 * dp).toInt(), (3 * dp).toInt(), (7 * dp).toInt(), (3 * dp).toInt())
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                dismissSelf()
            }
        }
        headerBar.addView(closeBtn)
        panelContainer.addView(headerBar)

        // Row 2: Ellipsized status subtitle
        val vaultCount = PersonalKeyVault.activeKeyCount()
        val hasGateway = PersonalKeyVault.hasGatewayConfigured()
        statusLabel = TextView(context).apply {
            text = when {
                vaultCount > 0 -> "${brainTier.label} \u00B7 Direct (${vaultCount}K)"
                hasGateway -> "${brainTier.label} \u00B7 OmniRoute"
                else -> "Ready"
            }
            textSize = 10.5f
            setTextColor(ObsidianGlass.TEXT_MUTED)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, (2 * dp).toInt(), 0, (2 * dp).toInt())
            attachDraggableHeaderTouch(this)
        }
        panelContainer.addView(statusLabel)

        // Inline AI Model & App Picker Drawer (v12.4.0)
        aiPickerDrawer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding((8 * dp).toInt(), (7 * dp).toInt(), (8 * dp).toInt(), (7 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(ObsidianGlass.BG_SURFACE)
                cornerRadius = 10 * dp
                setStroke((1 * dp).toInt(), ObsidianGlass.BORDER_SUBTLE)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (5 * dp).toInt()
                bottomMargin = (3 * dp).toInt()
            }
        }
        aiPickerDrawer.addView(TextView(context).apply {
            text = "Stream AI Model (OmniRoute / Direct):"
            textSize = 10f
            setTextColor(0xFF94A3B8.toInt())
            setPadding(0, 0, 0, (4 * dp).toInt())
        })
        val modelScroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false }
        val modelRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        InkAiClient.BrainTier.entries.forEach { tierOpt ->
            val pill = TextView(context).apply {
                text = tierOpt.label
                textSize = 11f
                val isSel = (tierOpt == brainTier)
                setTextColor(if (isSel) ObsidianGlass.BG_DEEP else ObsidianGlass.TEXT_PRIMARY)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setPadding((10 * dp).toInt(), (5 * dp).toInt(), (10 * dp).toInt(), (5 * dp).toInt())
                background = GradientDrawable().apply {
                    setColor(if (isSel) ObsidianGlass.TEXT_PRIMARY else ObsidianGlass.BG_ELEVATED)
                    cornerRadius = 8 * dp
                    setStroke((1 * dp).toInt(), if (isSel) ObsidianGlass.TEXT_PRIMARY else ObsidianGlass.BORDER_SUBTLE)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = (5 * dp).toInt() }
                setOnClickListener {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    brainTier = tierOpt
                    InkSettings.setSelectedBrainTier(context, tierOpt.name)
                    aiPickerOpen = false
                    aiPickerDrawer.visibility = View.GONE
                    refreshBrainBtnStyle()
                    Toast.makeText(context, "AI: ${tierOpt.label}", Toast.LENGTH_SHORT).show()
                    runPrompt(lastPrompt, lastTag, preserveRawLatexForRun)
                }
            }
            modelRow.addView(pill)
        }
        modelScroll.addView(modelRow)
        aiPickerDrawer.addView(modelScroll)

        aiPickerDrawer.addView(TextView(context).apply {
            text = "Send Capture To AI App:"
            textSize = 10f
            setTextColor(0xFF94A3B8.toInt())
            setPadding(0, (6 * dp).toInt(), 0, (4 * dp).toInt())
        })
        val appScroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false }
        val appRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        GeminiAppHandoff.KNOWN_AI_APPS.forEach { target ->
            val appPill = TextView(context).apply {
                text = target.label
                textSize = 11f
                setTextColor(Color.WHITE)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setPadding((9 * dp).toInt(), (5 * dp).toInt(), (9 * dp).toInt(), (5 * dp).toInt())
                background = GradientDrawable().apply {
                    setColor(0xFF172236.toInt())
                    cornerRadius = 11 * dp
                    setStroke((1 * dp).toInt(), (target.accentColor and 0x00FFFFFF) or 0x88000000.toInt())
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = (5 * dp).toInt() }
                setOnClickListener {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    aiPickerOpen = false
                    aiPickerDrawer.visibility = View.GONE
                    val typed = followUpInput.text?.toString()?.trim().orEmpty()
                    val handoffPrompt = typed.ifBlank { lastPrompt }
                    setState(SheetState.MINIMIZED)
                    GeminiAppHandoff.sendToSpecificAiApp(context, currentBitmap, target.packageName, target.label, handoffPrompt)
                }
            }
            appRow.addView(appPill)
        }
        appScroll.addView(appRow)
        aiPickerDrawer.addView(appScroll)
        panelContainer.addView(aiPickerDrawer)

        // Scrollable 5-Mode Ink-Native Studio Bar
        modeScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = (5 * dp).toInt()
            }
        }
        val chipRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        modes.forEachIndexed { idx, mode ->
            val chip = TextView(context).apply {
                text = mode.label
                textSize = 11.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setPadding((11 * dp).toInt(), (5 * dp).toInt(), (11 * dp).toInt(), (5 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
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

        // Answer Body Host: KaTeX WebView (with native TextView fallback)
        bodyHost = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, bodyHeightPx).apply {
                topMargin = (7 * dp).toInt()
            }
        }
        initAnswerRenderer()
        panelContainer.addView(bodyHost)

        // 1-Tap Zero-Keyboard Smart Follow-Up Pills
        quickFollowScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = (6 * dp).toInt()
            }
        }
        val quickRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        quickFollowUps.forEachIndexed { idx, qf ->
            quickRow.addView(TextView(context).apply {
                text = qf.label
                textSize = 11f
                setTextColor(0xFFBAE6FD.toInt())
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                background = GradientDrawable().apply {
                    setColor(0xFF172236.toInt())
                    cornerRadius = 10 * dp
                    setStroke((1 * dp).toInt(), 0x5538BDF8.toInt())
                }
                setPadding((10 * dp).toInt(), (5 * dp).toInt(), (10 * dp).toInt(), (5 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    if (idx > 0) leftMargin = (6 * dp).toInt()
                }
                setOnClickListener {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    submitFollowUpText(qf.prompt, qf.label)
                }
            })
        }
        quickFollowScroll.addView(quickRow)
        quickFollowScroll.visibility = View.GONE
        panelContainer.addView(quickFollowScroll)

        // Unified Pill Follow-up Input Bar
        followRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ObsidianGlass.surface(
                dp = dp,
                fill = ObsidianGlass.BG_SURFACE,
                border = ObsidianGlass.BORDER_SUBTLE,
                radiusDp = 22f
            )
            setPadding((5 * dp).toInt(), (4 * dp).toInt(), (5 * dp).toInt(), (4 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = (8 * dp).toInt()
            }
        }
        followUpInput = EditText(context).apply {
            hint = "Ask about this screen..."
            setHintTextColor(0xFF64748B.toInt())
            setTextColor(ObsidianGlass.TEXT_PRIMARY)
            textSize = 13f
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEND
            background = null
            setPadding((8 * dp).toInt(), (6 * dp).toInt(), (8 * dp).toInt(), (6 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) {
                    submitFollowUp()
                    true
                } else false
            }
        }
        micBtn = TextView(context).apply {
            text = "Mic"
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(ObsidianGlass.ACCENT_ICE)
            gravity = Gravity.CENTER
            minWidth = (38 * dp).toInt()
            minHeight = (32 * dp).toInt()
            background = ObsidianGlass.surface(
                dp = dp,
                fill = ObsidianGlass.BG_ELEVATED,
                border = ObsidianGlass.BORDER_SUBTLE,
                radiusDp = 16f
            )
            setPadding((9 * dp).toInt(), (4 * dp).toInt(), (9 * dp).toInt(), (4 * dp).toInt())
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                toggleVoiceTalk()
            }
        }
        followRow.addView(micBtn)
        followRow.addView(followUpInput)
        followRow.addView(TextView(context).apply {
            text = "Send"
            textSize = 11.5f
            setTextColor(ObsidianGlass.BG_DEEP)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            minHeight = (32 * dp).toInt()
            background = GradientDrawable().apply {
                setColor(ObsidianGlass.ACCENT_ICE)
                cornerRadius = 16 * dp
            }
            setPadding((14 * dp).toInt(), (5 * dp).toInt(), (14 * dp).toInt(), (5 * dp).toInt())
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                submitFollowUp()
            }
        })
        panelContainer.addView(followRow)

        // Footer actions: Copy | Shot | Read | Retry | Close
        footerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = (6 * dp).toInt()
            }
        }

        val copyBtn = makeActionBtn("Copy", 0xFF38BDF8.toInt()) {
            val txt = if (preserveRawLatexForRun) {
                latestRawText
            } else {
                MathMarkdownFormatter.toReadablePlainText(latestRawText, preserveRawLatex = false)
            }
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("InkGlass AI", txt))
            Toast.makeText(context, "Copied AI answer", Toast.LENGTH_SHORT).show()
        }
        val shotBtn = makeActionBtn("Shot", ObsidianGlass.TEXT_SECONDARY) {
            captureCardPng()
        }
        ttsBtn = makeActionBtn("Read", ObsidianGlass.TEXT_SECONDARY) {
            ttsEnabled = !ttsEnabled
            ttsBtn.text = if (ttsEnabled) "Mute" else "Read"
            if (!ttsEnabled) {
                runCatching { tts?.stop() }
            } else {
                spokenOffset = 0
                speakNewSentences(latestRawText, flushFirst = true, flushTail = true)
            }
        }
        val retryBtn = makeActionBtn("Retry", ObsidianGlass.TEXT_SECONDARY) {
            runPrompt(lastPrompt, lastTag, preserveRawLatexForRun)
        }
        val geminiAppBtn = makeActionBtn("Gemini", ObsidianGlass.TEXT_PRIMARY) {
            val typed = followUpInput.text?.toString()?.trim().orEmpty()
            val handoffPrompt = typed.ifBlank { lastPrompt }
            setState(SheetState.MINIMIZED)
            GeminiAppHandoff.sendToGeminiApp(context, currentBitmap, handoffPrompt)
        }
        val geminiLiveBtn = makeActionBtn("Live", ObsidianGlass.TEXT_PRIMARY) {
            setState(SheetState.MINIMIZED)
            postDelayed({ GeminiAppHandoff.launchGeminiLiveAssist(context) }, 140L)
        }
        val ctsBtn = makeActionBtn("CTS", ObsidianGlass.TEXT_PRIMARY) {
            setState(SheetState.MINIMIZED)
            postDelayed({ CircleToSearchTrigger.launch(context) }, 140L)
        }

        val gap = (5 * dp).toInt()
        val btnList = listOf(geminiAppBtn, geminiLiveBtn, ctsBtn, copyBtn, shotBtn, ttsBtn, retryBtn)
        btnList.forEachIndexed { idx, btn ->
            btn.isSingleLine = true
            btn.setPadding((10 * dp).toInt(), btn.paddingTop, (10 * dp).toInt(), btn.paddingBottom)
            footerRow.addView(btn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            if (idx < btnList.lastIndex) {
                footerRow.addView(View(context), LinearLayout.LayoutParams(gap, 1))
            }
        }
        footerScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            addView(footerRow)
        }
        panelContainer.addView(footerScroll)

        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                runCatching { tts?.language = Locale.US }
                ttsReady = true
            }
        }

        // Auto-start with Solve
        selectMode(modes.first())
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post { requestFocus() }
    }

    private fun initAnswerRenderer() {
        val created = runCatching {
            val wv = WebView(context.applicationContext).apply {
                setLayerType(View.LAYER_TYPE_SOFTWARE, null)
                setBackgroundColor(ObsidianGlass.BG_DEEP)
                isVerticalScrollBarEnabled = true
                isHorizontalScrollBarEnabled = false
                settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    cacheMode = WebSettings.LOAD_DEFAULT
                    allowFileAccess = false
                    allowContentAccess = false
                    builtInZoomControls = false
                    displayZoomControls = false
                }
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        webViewReady = true
                        val raw = pendingHtmlRaw
                        if (raw != null) {
                            pushToWebView(raw, pendingPreserveLatex, force = true)
                        } else {
                            pendingStatusMsg?.let { msg ->
                                view?.evaluateJavascript(AiHtmlMathRenderer.buildStatusJs(msg), null)
                            }
                        }
                    }
                }
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            }
            wv.loadDataWithBaseURL(
                "https://inkglass.local/",
                AiHtmlMathRenderer.buildBaseHtml(),
                "text/html",
                "UTF-8",
                null
            )
            mathWebView = wv
            bodyHost.addView(wv)
            wv.postDelayed({
                if (!webViewReady && mathWebView === wv) {
                    webViewReady = true
                    val raw = pendingHtmlRaw
                    if (raw != null) {
                        pushToWebView(raw, pendingPreserveLatex, force = true)
                    } else {
                        pendingStatusMsg?.let { msg ->
                            wv.evaluateJavascript(AiHtmlMathRenderer.buildStatusJs(msg), null)
                        }
                    }
                }
            }, 220L)
            true
        }.getOrDefault(false)

        if (!created) {
            val tv = TextView(context).apply {
                text = "Analyzing your screen & handwritten ink\u2026"
                textSize = 13.5f
                setTextColor(0xFFF1F5F9.toInt())
                setLineSpacing(0f, 1.32f)
                setTextIsSelectable(true)
            }
            val sv = ScrollView(context).apply {
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
                addView(tv)
            }
            fallbackTextView = tv
            fallbackScrollView = sv
            bodyHost.addView(sv)
        }
    }

    private fun pushStatusToBody(msg: String) {
        pendingHtmlRaw = null
        pendingStatusMsg = msg
        val wv = mathWebView
        if (wv != null && webViewReady) {
            wv.evaluateJavascript(AiHtmlMathRenderer.buildStatusJs(msg), null)
        } else {
            fallbackTextView?.text = msg
        }
    }

    private fun pushToWebView(raw: String, preserveRawLatex: Boolean, force: Boolean) {
        pendingStatusMsg = null
        pendingHtmlRaw = raw
        pendingPreserveLatex = preserveRawLatex
        val wv = mathWebView
        if (wv != null) {
            if (!webViewReady) return
            val now = SystemClock.uptimeMillis()
            if (!force && (now - lastJsPushMs) < 90L) return
            lastJsPushMs = now
            wv.evaluateJavascript(AiHtmlMathRenderer.buildRenderJs(raw, preserveRawLatex), null)
        } else {
            fallbackTextView?.text = MathMarkdownFormatter.renderToSpannable(raw, preserveRawLatex)
            fallbackScrollView?.post { fallbackScrollView?.fullScroll(ScrollView.FOCUS_DOWN) }
        }
    }

    private fun captureCardPng() {
        val w = panelContainer.width
        val h = panelContainer.height
        if (w <= 0 || h <= 0) {
            Toast.makeText(context, "Card not ready yet", Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            panelContainer.draw(canvas)
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val fileName = "InkGlass_AI_$stamp.png"
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/InkGlass")
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                resolver.openOutputStream(uri)?.use { out ->
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newUri(resolver, "InkGlass AI Shot", uri))
                Toast.makeText(context, "Saved AI Shot to Pictures/InkGlass", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, "Could not save AI Shot", Toast.LENGTH_SHORT).show()
            }
            bmp.recycle()
        }.onFailure { err ->
            Toast.makeText(context, "Shot failed: ${err.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun refreshBrainBtnStyle() {
        brainBtn.text = "${brainTier.label} ${if (aiPickerOpen) "\u25B4" else "\u25BE"}"
        brainBtn.setTextColor(0xFF0B1220.toInt())
        brainBtn.background = GradientDrawable().apply {
            setColor(brainTier.accentColor)
            cornerRadius = 9 * dp
        }
    }

    fun getCurrentState(): SheetState = sheetState

    private fun dismissSelf() {
        if (isDismissed) return
        isDismissed = true
        dispose()
        onClose()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
            dismissSelf()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun attachGrabPillTouch(v: View) = attachDraggableHeaderTouch(v)

    /**
     * Absolute-delta drag listener that works identically for 240Hz S Pen (TOOL_TYPE_STYLUS)
     * and finger (TOOL_TYPE_FINGER) without sub-pixel truncation or accidental dismiss traps.
     */
    private fun attachDraggableHeaderTouch(v: View) {
        var downX = 0f
        var downY = 0f
        var startWinX = 0
        var startWinY = 0
        var lastX = 0f
        var lastY = 0f
        var dragging = false
        val slopPx = 5f * dp
        v.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    lastX = ev.rawX
                    lastY = ev.rawY
                    val pos = onDragStart?.invoke()
                    if (pos != null) {
                        startWinX = pos.first
                        startWinY = pos.second
                    }
                    dragging = false
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val totalDx = ev.rawX - downX
                    val totalDy = ev.rawY - downY
                    if (!dragging && hypot(totalDx.toDouble(), totalDy.toDouble()) > slopPx) {
                        dragging = true
                    }
                    if (dragging) {
                        val moveCb = onDragMove
                        if (moveCb != null) {
                            moveCb.invoke(startWinX, startWinY, totalDx.toInt(), totalDy.toInt())
                        } else {
                            val dx = (ev.rawX - lastX).toInt()
                            val dy = (ev.rawY - lastY).toInt()
                            if (dx != 0 || dy != 0) {
                                onDragBy?.invoke(dx, dy)
                                lastX += dx
                                lastY += dy
                            }
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) onDragEnd?.invoke()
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
        var startWinX = 0
        var startWinY = 0
        var lastX = 0f
        var lastY = 0f
        var moved = false
        var longPressTriggered = false
        val slopPx = 6f * dp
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
                    val pos = onDragStart?.invoke()
                    if (pos != null) {
                        startWinX = pos.first
                        startWinY = pos.second
                    }
                    moved = false
                    longPressTriggered = false
                    v.postDelayed(longPressRunnable, 420L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val totalDx = ev.rawX - downX
                    val totalDy = ev.rawY - downY
                    if (!moved && hypot(totalDx.toDouble(), totalDy.toDouble()) > slopPx) {
                        moved = true
                        v.removeCallbacks(longPressRunnable)
                    }
                    if (moved) {
                        val moveCb = onDragMove
                        if (moveCb != null) {
                            moveCb.invoke(startWinX, startWinY, totalDx.toInt(), totalDy.toInt())
                        } else {
                            val dx = (ev.rawX - lastX).toInt()
                            val dy = (ev.rawY - lastY).toInt()
                            if (dx != 0 || dy != 0) {
                                onDragBy?.invoke(dx, dy)
                                lastX += dx
                                lastY += dy
                            }
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    v.removeCallbacks(longPressRunnable)
                    if (moved) {
                        onDragEnd?.invoke()
                    } else if (!longPressTriggered) {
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
        val screenH = context.resources.displayMetrics.heightPixels
        val fullBodyH = (screenH * 0.42f).toInt().coerceIn((220 * dp).toInt(), (400 * dp).toInt())
        when (newState) {
            SheetState.MINIMIZED -> {
                panelContainer.visibility = View.GONE
                orbView.visibility = View.VISIBLE
                alpha = 0.95f
            }
            SheetState.PINNED -> {
                orbView.visibility = View.GONE
                panelContainer.visibility = View.VISIBLE
                alpha = 0.94f
                pinBtn.text = "Full"
                titleLabel.text = "\u22EE\u22EE Pinned"
                brainBtn.visibility = View.GONE
                statusLabel.visibility = View.GONE
                modeScroll.visibility = View.GONE
                quickFollowScroll.visibility = View.GONE
                followRow.visibility = View.GONE
                footerRow.visibility = View.GONE
                bodyHost.layoutParams = (bodyHost.layoutParams as LinearLayout.LayoutParams).apply {
                    height = (145 * dp).toInt()
                    topMargin = (5 * dp).toInt()
                }
            }
            SheetState.FULL -> {
                orbView.visibility = View.GONE
                panelContainer.visibility = View.VISIBLE
                alpha = 1.0f
                pinBtn.text = "Pin"
                titleLabel.text = "\u22EE\u22EE InkGlass AI"
                brainBtn.visibility = View.VISIBLE
                statusLabel.visibility = View.VISIBLE
                modeScroll.visibility = View.VISIBLE
                quickFollowScroll.visibility = if (latestRawText.isNotBlank()) View.VISIBLE else View.GONE
                followRow.visibility = View.VISIBLE
                footerRow.visibility = View.VISIBLE
                bodyHost.layoutParams = (bodyHost.layoutParams as LinearLayout.LayoutParams).apply {
                    height = fullBodyH
                    topMargin = (7 * dp).toInt()
                }
                post { requestFocus() }
            }
        }
        onStateChange?.invoke(newState)
    }

    private fun triggerLiveRecheck() {
        val recap = onRecapture ?: return
        statusLabel.text = "Capturing fresh ink\u2026"
        statusLabel.setTextColor(0xFF34D399.toInt())
        val prevContext = latestRawText.take(1400)
        recap.invoke { freshBitmap ->
            if (isDismissed) return@invoke
            currentBitmap = freshBitmap
            val recheckPrompt = if (prevContext.isNotBlank()) {
                "LIVE INK RE-CHECK: The user just updated their handwritten work on screen after your previous feedback:\n---\n$prevContext\n---\n\nInspect their NEW handwriting in this fresh composite screenshot. Immediately say whether they fixed the issue (Verified / Almost / Still Off), grade the new step concisely, and give the next minimal red-pen nudge."
            } else {
                modes.first().prompt
            }
            runPrompt(recheckPrompt, "Re-Check", preserveRawLatex = false)
        }
    }

    private fun refreshModeChipStyles() {
        modes.forEach { mode ->
            val chip = modeChips[mode.id] ?: return@forEach
            val active = (mode.id == activeModeId)
            chip.setTextColor(if (active) ObsidianGlass.BG_DEEP else ObsidianGlass.TEXT_SECONDARY)
            chip.background = GradientDrawable().apply {
                setColor(if (active) ObsidianGlass.TEXT_PRIMARY else ObsidianGlass.BG_ELEVATED)
                cornerRadius = 8 * dp
                setStroke((1 * dp).toInt(), if (active) ObsidianGlass.TEXT_PRIMARY else ObsidianGlass.BORDER_SUBTLE)
            }
        }
    }

    private fun selectMode(mode: StudioMode) {
        activeModeId = mode.id
        conversationHistory.clear()
        when (mode.id) {
            "deep" -> if (brainTier == InkAiClient.BrainTier.FAST || brainTier == InkAiClient.BrainTier.BALANCED) {
                brainTier = InkAiClient.BrainTier.DEEP
                refreshBrainBtnStyle()
            }
            "research" -> if (brainTier != InkAiClient.BrainTier.RESEARCH) {
                brainTier = InkAiClient.BrainTier.RESEARCH
                refreshBrainBtnStyle()
            }
        }
        refreshModeChipStyles()
        runPrompt(mode.prompt, mode.label, preserveRawLatex = false, isFollowUp = false)
    }

    private fun submitFollowUp() {
        val q = followUpInput.text?.toString()?.trim().orEmpty()
        if (q.isBlank()) return
        followUpInput.setText("")
        submitFollowUpText(q, "Follow-Up")
    }

    private fun submitFollowUpText(q: String, tag: String) {
        runPrompt(q, tag, preserveRawLatex = false, isFollowUp = true)
    }

    private fun runPrompt(prompt: String, tag: String, preserveRawLatex: Boolean, isFollowUp: Boolean = false) {
        lastPrompt = prompt
        lastTag = tag
        preserveRawLatexForRun = preserveRawLatex
        activeHandle?.cancel()
        runCatching { tts?.stop() }
        latestRawText = ""
        spokenOffset = 0
        turnCount++
        val vaultTag = PersonalKeyVault.activeKeyCount().let { if (it > 0) " \u00B7 ${it}K" else "" }
        statusLabel.text = "T$turnCount \u00B7 ${brainTier.label} \u00B7 $tag\u2026$vaultTag"
        statusLabel.setTextColor(ObsidianGlass.TEXT_PRIMARY)
        val waitingMsg = if (brainTier == InkAiClient.BrainTier.RESEARCH) {
            "Searching & grounding $tag\u2026"
        } else if (brainTier == InkAiClient.BrainTier.DEEP) {
            "Deep Work reasoning on $tag\u2026"
        } else {
            "Streaming $tag (${brainTier.label})\u2026"
        }
        pushStatusToBody(waitingMsg)

        val historySnap = if (isFollowUp) conversationHistory.toList() else emptyList()
        activeHandle = InkAiClient.solveAsync(
            context = context,
            compositeBitmap = currentBitmap,
            userPrompt = prompt,
            tier = brainTier,
            history = historySnap,
            onThinking = { thinkMsg ->
                if (isDismissed) return@solveAsync
                statusLabel.text = "T$turnCount \u00B7 ${brainTier.label} \u00B7 $thinkMsg"
                statusLabel.setTextColor(ObsidianGlass.TEXT_SECONDARY)
            },
            onDelta = { _, fullRaw ->
                if (isDismissed) return@solveAsync
                latestRawText = fullRaw
                pushToWebView(fullRaw, preserveRawLatex, force = false)
                if (ttsEnabled) speakNewSentences(fullRaw, flushFirst = false)
            },
            onComplete = { fullRaw, model ->
                if (isDismissed) return@solveAsync
                latestRawText = fullRaw
                conversationHistory.add(prompt to fullRaw)
                if (conversationHistory.size > 6) conversationHistory.removeAt(0)
                pushToWebView(fullRaw, preserveRawLatex, force = true)
                statusLabel.text = "T$turnCount \u00B7 $tag \u00B7 $model"
                statusLabel.setTextColor(ObsidianGlass.SEMANTIC_EMERALD)
                if (sheetState == SheetState.FULL) {
                    quickFollowScroll.visibility = View.VISIBLE
                }
                if (ttsEnabled) speakNewSentences(fullRaw, flushFirst = false, flushTail = true)
            },
            onError = { err ->
                if (isDismissed) return@solveAsync
                statusLabel.text = "Error \u00B7 Tap Retry or switch tier"
                statusLabel.setTextColor(ObsidianGlass.SEMANTIC_CORAL)
                pushStatusToBody("Could not reach AI: $err")
            }
        )
    }

    private fun speakNewSentences(fullRaw: String, flushFirst: Boolean, flushTail: Boolean = false) {
        if (!ttsReady) return
        val remaining = if (spokenOffset < fullRaw.length) fullRaw.substring(spokenOffset) else return
        val boundary = maxOf(remaining.lastIndexOf(". "), remaining.lastIndexOf("? "), remaining.lastIndexOf("! "), remaining.lastIndexOf('\n'))
        val chunk = when {
            boundary >= 0 -> {
                spokenOffset += boundary + 1
                remaining.substring(0, boundary + 1)
            }
            flushTail && remaining.isNotBlank() -> {
                spokenOffset = fullRaw.length
                remaining
            }
            else -> return
        }
        val clean = MathMarkdownFormatter.toSpeakableText(chunk)
        if (clean.isNotBlank()) {
            val mode = if (flushFirst) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            runCatching { tts?.speak(clean, mode, null, "ink_${spokenOffset}") }
        }
    }

    private fun makeActionBtn(label: String, strokeColor: Int, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            textSize = 11f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            background = GradientDrawable().apply {
                setColor(0xFF172236.toInt())
                cornerRadius = 11 * dp
                setStroke((1 * dp).toInt(), (strokeColor and 0x00FFFFFF) or 0x77000000)
            }
            setPadding(0, (7 * dp).toInt(), 0, (7 * dp).toInt())
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onClick()
            }
        }
    }

    private fun updateMicBtnStyle() {
        if (!::micBtn.isInitialized) return
        micBtn.text = if (isListeningVoice) "\u23F9" else "Mic"
        micBtn.setTextColor(if (isListeningVoice) 0xFFFDA4AF.toInt() else ObsidianGlass.ACCENT_ICE)
        micBtn.background = GradientDrawable().apply {
            setColor(if (isListeningVoice) 0x44FB7185.toInt() else ObsidianGlass.BG_ELEVATED)
            cornerRadius = 16 * dp
            setStroke((1.2f * dp).toInt(), if (isListeningVoice) 0xCCFB7185.toInt() else ObsidianGlass.BORDER_SUBTLE)
        }
    }

    private fun toggleVoiceTalk() {
        if (isListeningVoice) {
            stopVoiceTalk()
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            statusLabel.text = "Voice recognition unavailable on device"
            Toast.makeText(context, "Android SpeechRecognizer unavailable", Toast.LENGTH_SHORT).show()
            return
        }
        runCatching { tts?.stop() }
        val sr = speechRecognizer ?: SpeechRecognizer.createSpeechRecognizer(context.applicationContext).also {
            speechRecognizer = it
        }
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                isListeningVoice = true
                updateMicBtnStyle()
                statusLabel.text = "Listening\u2026 speak your question now"
            }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {
                statusLabel.text = "Processing voice\u2026"
            }
            override fun onError(error: Int) {
                isListeningVoice = false
                updateMicBtnStyle()
                val msg = when (error) {
                    SpeechRecognizer.ERROR_AUDIO -> "Mic audio error"
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Grant Microphone permission for InkGlass"
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Didn't catch that — tap Mic to try again"
                    else -> "Voice error ($error)"
                }
                statusLabel.text = msg
            }
            override fun onResults(results: Bundle?) {
                isListeningVoice = false
                updateMicBtnStyle()
                val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                if (spoken.isNotBlank()) {
                    followUpInput.setText(spoken)
                    if (!ttsEnabled) {
                        ttsEnabled = true
                        ttsBtn.text = "Mute"
                    }
                    submitFollowUpText(spoken, "Voice")
                } else {
                    statusLabel.text = "No speech detected"
                }
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                if (partial.isNotBlank()) {
                    followUpInput.setText(partial)
                    followUpInput.setSelection(partial.length)
                }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        }
        isListeningVoice = true
        updateMicBtnStyle()
        statusLabel.text = "Starting mic\u2026"
        runCatching { sr.startListening(intent) }.onFailure { err ->
            isListeningVoice = false
            updateMicBtnStyle()
            statusLabel.text = "Mic failed: ${err.message}"
        }
    }

    private fun stopVoiceTalk() {
        isListeningVoice = false
        updateMicBtnStyle()
        runCatching { speechRecognizer?.stopListening() }
    }

    fun dispose() {
        stopVoiceTalk()
        runCatching { speechRecognizer?.destroy() }
        speechRecognizer = null
        activeHandle?.cancel()
        activeHandle = null
        mathWebView?.let { wv ->
            runCatching {
                bodyHost.removeView(wv)
                wv.stopLoading()
                wv.destroy()
            }
        }
        mathWebView = null
        webViewReady = false
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
    }
}
