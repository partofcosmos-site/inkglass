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
import com.dualplane.inkglass.ai.PersonalKeyVault
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * InkGlass v6.8.0 - God-Tier KaTeX WebView + 3-Brain (Neon/Deep/Fast) + Screenshotable AI Studio.
 *
 * Upgrades:
 * - Real KaTeX 0.16.11 HTML5 WebView math & Markdown typesetter (stacked fractions, tall brackets,
 *   integrals, matrices, tables, code blocks, zero floating brackets) with 100% offline CSS fallback.
 * - 1-tap Brain Tier pill in header: ✦ Neon (Gemini-4-Hydrogen + high-IQ failover) / 🧠 Deep / ⚡ Fast.
 * - 1-tap Shot button in footer: saves a crisp PNG of the entire AI card directly to Pictures/InkGlass.
 * - Rendered inside TYPE_APPLICATION_OVERLAY so Samsung One UI / Android system screenshots capture it natively.
 */
class AiResultSheetView(
    context: Context,
    capturedBitmap: Bitmap,
    private val onClose: () -> Unit,
    private val onRecapture: (((Bitmap) -> Unit) -> Unit)? = null,
    private val onStateChange: ((SheetState) -> Unit)? = null,
    private val onDragBy: ((dx: Int, dy: Int) -> Unit)? = null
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
            label = "\u2726 Circle & Solve",
            accentColor = 0xFFA78BFA.toInt(),
            prompt = "Look closely at what I circled, underlined, boxed, or handwrote in ink on this screen " +
                "(or the main visible question/problem if no ink is present). " +
                "Lead immediately with the exact final answer, then give crisp, clean step-by-step reasoning."
        ),
        StudioMode(
            id = "grade",
            label = "\u270F\uFE0F Red-Pen Grade",
            accentColor = 0xFFFB7185.toInt(),
            prompt = "Inspect my handwritten work on this screen like a sharp professor with a red pen. " +
                "1) Give a clear verdict (Correct / Almost / Mistake Found). " +
                "2) Point out the EXACT line or term where any sign, algebra, unit, or logic error occurred. " +
                "3) Give ONLY the minimal corrective nudge so I can fix it myself."
        ),
        StudioMode(
            id = "socratic",
            label = "\uD83D\uDCA1 Hint Only",
            accentColor = 0xFFFBBF24.toInt(),
            prompt = "Do NOT give me the final answer! Give ONLY the single smallest Socratic hint or first-step nudge " +
                "to unlock my own thinking on what is circled/written."
        ),
        StudioMode(
            id = "latex",
            label = "\u2211 Clean LaTeX",
            accentColor = 0xFF38BDF8.toInt(),
            prompt = "Transcribe all handwritten math, equations, formulas, or diagrams cleanly into copy-ready LaTeX " +
                "inside a fenced ```latex code block, and also show the rendered equations cleanly below."
        ),
        StudioMode(
            id = "summarize",
            label = "\uD83D\uDCDD Summarize",
            accentColor = 0xFF34D399.toInt(),
            prompt = "Distill the circled passage, slide, code, or chart into 3-5 ultra-dense, high-signal bullets " +
                "plus 1 key takeaway."
        ),
        StudioMode(
            id = "eli5",
            label = "\uD83E\uDDE0 Intuitive",
            accentColor = 0xFFF472B6.toInt(),
            prompt = "Explain this concept intuitively from first principles using a concrete physical analogy " +
                "so it clicks immediately without jargon."
        ),
        StudioMode(
            id = "flashcards",
            label = "\uD83C\uDCCF Flashcards",
            accentColor = 0xFF60A5FA.toInt(),
            prompt = "Turn the highlighted/written material into 3 crisp active-recall Q&A flashcards (Q: ... / A: ...) " +
                "targeting the highest-yield exam/interview traps."
        )
    )

    private val quickFollowUps = listOf(
        QuickFollowUp("Simpler", "Explain that again much more simply in 3 short lines with an intuitive example."),
        QuickFollowUp("Why?", "Why is that true? Prove or justify the key step clearly."),
        QuickFollowUp("Practice Q", "Give me 1 similar practice problem to test myself (no answer yet)."),
        QuickFollowUp("Check Units", "Verify all units, dimensions, signs, and edge cases in my work."),
        QuickFollowUp("To LaTeX", "Output the key equations from this answer as clean copy-ready LaTeX inside a ```latex block.")
    )

    private val dp = context.resources.displayMetrics.density
    private var currentBitmap: Bitmap = capturedBitmap
    private var sheetState: SheetState = SheetState.FULL
    private var brainTier: InkAiClient.BrainTier =
        if (PersonalKeyVault.isDeviceAuthorized()) InkAiClient.BrainTier.NEON else InkAiClient.BrainTier.FAST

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
    private var pendingPreserveLatex = false
    private var lastJsPushMs = 0L
    private var fallbackScrollView: ScrollView? = null
    private var fallbackTextView: TextView? = null
    private val quickFollowScroll: HorizontalScrollView
    private val followRow: LinearLayout
    private val followUpInput: EditText
    private val footerRow: LinearLayout
    private val ttsBtn: TextView
    private val modeChips = LinkedHashMap<String, TextView>()

    private var activeModeId = modes.first().id
    private var preserveRawLatexForRun = false
    private var lastPrompt: String = modes.first().prompt
    private var lastTag: String = modes.first().label
    private var activeHandle: InkAiClient.StreamHandle? = null
    private var latestRawText: String = ""
    private var turnCount = 0

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var ttsEnabled = false
    private var spokenOffset = 0
    private var speechRecognizer: SpeechRecognizer? = null
    private var isListeningVoice = false
    private lateinit var micBtn: TextView

    init {
        isFocusableInTouchMode = true
        val screenH = context.resources.displayMetrics.heightPixels
        val bodyHeightPx = (screenH * 0.30f).toInt().coerceIn((165 * dp).toInt(), (290 * dp).toInt())

        // === 1. MINIMIZED FLOATING AI ORB (48dp draggable bubble) ===
        orbView = TextView(context).apply {
            text = "\u2726"
            textSize = 20f
            setTextColor(0xFFE9D5FF.toInt())
            gravity = Gravity.CENTER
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
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(0xFA0B1220.toInt())
                cornerRadius = 20 * dp
                setStroke((1.3f * dp).toInt(), 0x99A78BFA.toInt())
            }
            setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        addView(panelContainer)

        // Row 1: Drag Handle + Brain Tier Pill + Re-Check / Pin / Min / Close
        headerBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        titleLabel = TextView(context).apply {
            text = "\u2726 AI Studio"
            textSize = 13f
            setTextColor(0xFFE9D5FF.toInt())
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
                brainTier = brainTier.next()
                refreshBrainBtnStyle()
                Toast.makeText(context, "Brain: ${brainTier.label}", Toast.LENGTH_SHORT).show()
                runPrompt(lastPrompt, lastTag, preserveRawLatexForRun)
            }
        }
        refreshBrainBtnStyle()
        headerBar.addView(brainBtn)

        recheckBtn = TextView(context).apply {
            text = "\u21BB"
            textSize = 13f
            setTextColor(0xFF0B1220.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            minWidth = (32 * dp).toInt()
            minHeight = (28 * dp).toInt()
            background = GradientDrawable().apply {
                setColor(0xFF34D399.toInt())
                cornerRadius = 9 * dp
            }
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
            setTextColor(0xFFE2E8F0.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            minWidth = (34 * dp).toInt()
            minHeight = (28 * dp).toInt()
            background = GradientDrawable().apply {
                setColor(0xFF1E293B.toInt())
                cornerRadius = 9 * dp
                setStroke((1 * dp).toInt(), 0x6638BDF8.toInt())
            }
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
            setTextColor(0xFF38BDF8.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            minWidth = (30 * dp).toInt()
            minHeight = (28 * dp).toInt()
            background = GradientDrawable().apply {
                setColor(0xFF1E293B.toInt())
                cornerRadius = 9 * dp
                setStroke((1 * dp).toInt(), 0x66A78BFA.toInt())
            }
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
            setTextColor(0xFFFDA4AF.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            minWidth = (32 * dp).toInt()
            minHeight = (28 * dp).toInt()
            background = GradientDrawable().apply {
                setColor(0x44FB7185.toInt())
                cornerRadius = 9 * dp
                setStroke((1 * dp).toInt(), 0x99FB7185.toInt())
            }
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
        statusLabel = TextView(context).apply {
            text = if (vaultCount > 0) "${brainTier.label} \u00B7 Vault Ready ($vaultCount keys)" else "Ready"
            textSize = 10.5f
            setTextColor(0xFF94A3B8.toInt())
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, (2 * dp).toInt(), 0, (2 * dp).toInt())
            attachDraggableHeaderTouch(this)
        }
        panelContainer.addView(statusLabel)

        // Scrollable 7-Mode Ink-Native Studio Bar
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

        // Answer Body Host: Hardware-accelerated KaTeX WebView (with native TextView fallback)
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
        panelContainer.addView(quickFollowScroll)

        // Conversational Follow-up Input Row
        followRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = (6 * dp).toInt()
            }
        }
        followUpInput = EditText(context).apply {
            hint = "Tap \uD83C\uDF99 to talk or type a question..."
            setHintTextColor(0xFF64748B.toInt())
            setTextColor(Color.WHITE)
            textSize = 12.5f
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEND
            background = GradientDrawable().apply {
                setColor(0xFF172236.toInt())
                cornerRadius = 11 * dp
                setStroke((1 * dp).toInt(), 0x44A78BFA.toInt())
            }
            setPadding((11 * dp).toInt(), (7 * dp).toInt(), (11 * dp).toInt(), (7 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = (6 * dp).toInt()
            }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) {
                    submitFollowUp()
                    true
                } else false
            }
        }
        micBtn = TextView(context).apply {
            text = "\uD83C\uDF99"
            textSize = 14f
            setTextColor(0xFF38BDF8.toInt())
            gravity = Gravity.CENTER
            minWidth = (38 * dp).toInt()
            minHeight = (34 * dp).toInt()
            background = GradientDrawable().apply {
                setColor(0xFF172236.toInt())
                cornerRadius = 11 * dp
                setStroke((1.2f * dp).toInt(), 0x8838BDF8.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = (6 * dp).toInt()
            }
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                toggleVoiceTalk()
            }
        }
        followRow.addView(micBtn)
        followRow.addView(followUpInput)
        followRow.addView(TextView(context).apply {
            text = "Ask"
            textSize = 12f
            setTextColor(0xFF0B1220.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(0xFFA78BFA.toInt())
                cornerRadius = 11 * dp
            }
            setPadding((13 * dp).toInt(), (7 * dp).toInt(), (13 * dp).toInt(), (7 * dp).toInt())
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
        val shotBtn = makeActionBtn("Shot", 0xFFFBBF24.toInt()) {
            captureCardPng()
        }
        ttsBtn = makeActionBtn("Read", 0xFFA78BFA.toInt()) {
            ttsEnabled = !ttsEnabled
            ttsBtn.text = if (ttsEnabled) "Mute" else "Read"
            if (!ttsEnabled) {
                runCatching { tts?.stop() }
            } else {
                spokenOffset = 0
                speakNewSentences(latestRawText, flushFirst = true, flushTail = true)
            }
        }
        val retryBtn = makeActionBtn("Retry", 0xFF34D399.toInt()) {
            runPrompt(lastPrompt, lastTag, preserveRawLatexForRun)
        }
        val footerCloseBtn = makeActionBtn("Close", 0xFFFB7185.toInt()) {
            dismissSelf()
        }

        val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        val gap = (5 * dp).toInt()
        footerRow.addView(copyBtn, lp)
        footerRow.addView(View(context), LinearLayout.LayoutParams(gap, 1))
        footerRow.addView(shotBtn, lp)
        footerRow.addView(View(context), LinearLayout.LayoutParams(gap, 1))
        footerRow.addView(ttsBtn, lp)
        footerRow.addView(View(context), LinearLayout.LayoutParams(gap, 1))
        footerRow.addView(retryBtn, lp)
        footerRow.addView(View(context), LinearLayout.LayoutParams(gap, 1))
        footerRow.addView(footerCloseBtn, lp)
        panelContainer.addView(footerRow)

        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                runCatching { tts?.language = Locale.US }
                ttsReady = true
            }
        }

        // Auto-start with Circle & Solve
        selectMode(modes.first())
    }

    private fun initAnswerRenderer() {
        val created = runCatching {
            val wv = WebView(context.applicationContext).apply {
                setBackgroundColor(0xFF0B1220.toInt())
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
                        pendingHtmlRaw?.let { raw ->
                            pushToWebView(raw, pendingPreserveLatex, force = true)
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
        val wv = mathWebView
        if (wv != null && webViewReady) {
            wv.evaluateJavascript(AiHtmlMathRenderer.buildStatusJs(msg), null)
        } else {
            fallbackTextView?.text = msg
        }
    }

    private fun pushToWebView(raw: String, preserveRawLatex: Boolean, force: Boolean) {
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
        brainBtn.text = brainTier.label
        brainBtn.setTextColor(0xFF0B1220.toInt())
        brainBtn.background = GradientDrawable().apply {
            setColor(brainTier.accentColor)
            cornerRadius = 9 * dp
        }
    }

    fun getCurrentState(): SheetState = sheetState

    private fun dismissSelf() {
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
        val screenH = context.resources.displayMetrics.heightPixels
        val fullBodyH = (screenH * 0.30f).toInt().coerceIn((165 * dp).toInt(), (290 * dp).toInt())
        when (newState) {
            SheetState.MINIMIZED -> {
                panelContainer.visibility = View.GONE
                orbView.visibility = View.VISIBLE
                alpha = 0.95f
            }
            SheetState.PINNED -> {
                orbView.visibility = View.GONE
                panelContainer.visibility = View.VISIBLE
                alpha = 0.92f
                pinBtn.text = "Full"
                titleLabel.text = "\u2726 Pinned"
                brainBtn.visibility = View.GONE
                statusLabel.visibility = View.GONE
                modeScroll.visibility = View.GONE
                quickFollowScroll.visibility = View.GONE
                followRow.visibility = View.GONE
                footerRow.visibility = View.GONE
                bodyHost.layoutParams = (bodyHost.layoutParams as LinearLayout.LayoutParams).apply {
                    height = (135 * dp).toInt()
                    topMargin = (5 * dp).toInt()
                }
            }
            SheetState.FULL -> {
                orbView.visibility = View.GONE
                panelContainer.visibility = View.VISIBLE
                alpha = 1.0f
                pinBtn.text = "Pin"
                titleLabel.text = "\u2726 AI Studio"
                brainBtn.visibility = View.VISIBLE
                statusLabel.visibility = View.VISIBLE
                modeScroll.visibility = View.VISIBLE
                quickFollowScroll.visibility = View.VISIBLE
                followRow.visibility = View.VISIBLE
                footerRow.visibility = View.VISIBLE
                bodyHost.layoutParams = (bodyHost.layoutParams as LinearLayout.LayoutParams).apply {
                    height = fullBodyH
                    topMargin = (7 * dp).toInt()
                }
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
        runPrompt(mode.prompt, mode.label, preserveRawLatex = false)
    }

    private fun submitFollowUp() {
        val q = followUpInput.text?.toString()?.trim().orEmpty()
        if (q.isBlank()) return
        followUpInput.setText("")
        submitFollowUpText(q, "Follow-Up")
    }

    private fun submitFollowUpText(q: String, tag: String) {
        val contextSnippet = latestRawText.take(1600)
        val combinedPrompt = if (contextSnippet.isNotBlank()) {
            "Context from previous analysis of this same annotated screen:\n---\n$contextSnippet\n---\n\nUser follow-up request: $q\nAnswer directly, concisely, and accurately referencing both the image and prior analysis."
        } else {
            "User question about this annotated screen & handwritten ink: $q"
        }
        runPrompt(combinedPrompt, tag, preserveRawLatex = false)
    }

    private fun runPrompt(prompt: String, tag: String, preserveRawLatex: Boolean) {
        lastPrompt = prompt
        lastTag = tag
        preserveRawLatexForRun = preserveRawLatex
        activeHandle?.cancel()
        runCatching { tts?.stop() }
        latestRawText = ""
        spokenOffset = 0
        turnCount++
        val vaultTag = PersonalKeyVault.activeKeyCount().let { if (it > 0) " \u00B7 Vault ${it}K" else "" }
        statusLabel.text = "T$turnCount \u00B7 ${brainTier.label} \u00B7 $tag\u2026$vaultTag"
        statusLabel.setTextColor(brainTier.accentColor)
        pushStatusToBody("Streaming $tag with ${brainTier.label}\u2026")

        activeHandle = InkAiClient.solveAsync(
            context = context,
            compositeBitmap = currentBitmap,
            userPrompt = prompt,
            tier = brainTier,
            onDelta = { _, fullRaw ->
                latestRawText = fullRaw
                pushToWebView(fullRaw, preserveRawLatex, force = false)
                if (ttsEnabled) speakNewSentences(fullRaw, flushFirst = false)
            },
            onComplete = { fullRaw, model ->
                latestRawText = fullRaw
                pushToWebView(fullRaw, preserveRawLatex, force = true)
                statusLabel.text = "T$turnCount \u00B7 $tag \u00B7 $model"
                statusLabel.setTextColor(0xFF4ADE80.toInt())
                if (ttsEnabled) speakNewSentences(fullRaw, flushFirst = false, flushTail = true)
            },
            onError = { err ->
                statusLabel.text = "Error \u00B7 Tap Retry"
                statusLabel.setTextColor(0xFFF87171.toInt())
                pushStatusToBody(err)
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
        micBtn.text = if (isListeningVoice) "\u23F9" else "\uD83C\uDF99"
        micBtn.setTextColor(if (isListeningVoice) 0xFFFDA4AF.toInt() else 0xFF38BDF8.toInt())
        micBtn.background = GradientDrawable().apply {
            setColor(if (isListeningVoice) 0x44FB7185.toInt() else 0xFF172236.toInt())
            cornerRadius = 11 * dp
            setStroke((1.2f * dp).toInt(), if (isListeningVoice) 0xCCFB7185.toInt() else 0x8838BDF8.toInt())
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
                statusLabel.text = "\uD83C\uDF99 Listening\u2026 speak your question now"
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
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Didn't catch that — tap \uD83C\uDF99 to try again"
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
                    submitFollowUpText(spoken, "\uD83C\uDF99 Voice")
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
        statusLabel.text = "\uD83C\uDF99 Starting mic\u2026"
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
