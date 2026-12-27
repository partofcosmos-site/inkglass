package com.dualplane.inkglass.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.dualplane.inkglass.InkSettings
import com.dualplane.inkglass.beam.InkBeamClient
import kotlin.math.hypot

/**
 * InkGlass v14.5.1 — Self-Explanatory, S Pen & Finger Draggable InkBeam Control Panel.
 *
 * Makes cross-device screen & photo beaming 100% transparent in 3 seconds:
 * - Live status badge: Idle / Searching / Connected (<ms>ms · Transport) / Error (exact reason)
 * - Plain-English explanation of what Beam connects to & what happens
 * - Explicit 1-tap actions: Send Screen, Receive Photo, Clear Photo, Test / Reconnect, Auto-Receive
 * - Collapsible custom Relay URL editor (persisted in InkSettings)
 * - Smooth absolute-delta drag with BOTH S Pen (TOOL_TYPE_STYLUS) and finger (TOOL_TYPE_FINGER)
 */
class BeamStudioSheetView(
    context: Context,
    private val hasBackdropPhoto: () -> Boolean,
    private val onSendScreen: () -> Unit,
    private val onReceivePhoto: () -> Unit,
    private val onClearPhoto: () -> Unit,
    private val onProbeRelay: () -> Unit,
    private val onAutoReceiveToggled: (Boolean) -> Unit,
    private val onRelayUrlSaved: (String) -> Unit,
    private val onClose: () -> Unit,
    private val onDragStart: () -> Pair<Int, Int>,
    private val onDragMove: (startX: Int, startY: Int, totalDx: Int, totalDy: Int) -> Unit,
    private val onDragEnd: () -> Unit = {}
) : FrameLayout(context) {

    private val dp = context.resources.displayMetrics.density
    private val slopPx = 6f * dp

    private val statusDot: View
    private val statusBadge: TextView
    private val detailLine: TextView
    private val sendBtn: TextView
    private val receiveBtn: TextView
    private val clearBtn: TextView
    private val autoToggleBtn: TextView
    private val reconnectBtn: TextView
    private val urlToggleBtn: TextView
    private val urlEditorRow: LinearLayout
    private val urlInput: EditText
    private var urlEditorOpen = false

    private val interactiveViews = ArrayList<View>()

    private inner class DraggableBeamContainer(ctx: Context) : LinearLayout(ctx) {
        private var downRawX = 0f
        private var downRawY = 0f
        private var startWinX = 0
        private var startWinY = 0
        private var dragging = false

        private fun isInsideInteractive(rawX: Float, rawY: Float): Boolean {
            val loc = IntArray(2)
            for (v in interactiveViews) {
                if (v.visibility != View.VISIBLE || v.width <= 0 || v.height <= 0) continue
                v.getLocationOnScreen(loc)
                if (rawX >= loc[0] && rawX <= loc[0] + v.width &&
                    rawY >= loc[1] && rawY <= loc[1] + v.height
                ) {
                    return true
                }
            }
            return false
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    val pos = onDragStart()
                    startWinX = pos.first
                    startWinY = pos.second
                    dragging = false
                    return false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (isInsideInteractive(downRawX, downRawY)) return false
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (hypot(dx.toDouble(), dy.toDouble()) > slopPx) {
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
                    val pos = onDragStart()
                    startWinX = pos.first
                    startWinY = pos.second
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    onDragMove(startWinX, startWinY, (ev.rawX - downRawX).toInt(), (ev.rawY - downRawY).toInt())
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) onDragEnd()
                    dragging = false
                    return true
                }
            }
            return super.onTouchEvent(ev)
        }
    }

    init {
        isFocusable = true
        isFocusableInTouchMode = true

        val card = DraggableBeamContainer(context).apply {
            orientation = LinearLayout.VERTICAL
            background = ObsidianGlass.surface(
                dp = dp,
                fill = ObsidianGlass.BG_GLASS_PANEL,
                border = ObsidianGlass.BORDER_SUBTLE,
                radiusDp = 20f,
                strokeDp = 1.2f
            )
            elevation = 18 * dp
            setPadding((14 * dp).toInt(), (8 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        addView(card)

        // Top drag handle bar (works with both S Pen and finger)
        val grabStrip = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (18 * dp).toInt())
            addView(View(context).apply {
                background = GradientDrawable().apply {
                    setColor(0x66FFFFFF)
                    cornerRadius = 999f * dp
                }
                layoutParams = LinearLayout.LayoutParams((44 * dp).toInt(), (4 * dp).toInt())
            })
            attachAbsoluteDrag(this)
        }
        card.addView(grabStrip)

        // Header row: Drag icon + Title + Live Status Badge + Close button
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }

        val titleView = TextView(context).apply {
            text = "\u22EE\u22EE InkBeam"
            textSize = 14f
            setTextColor(ObsidianGlass.TEXT_PRIMARY)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            isSingleLine = true
            setPadding(0, (2 * dp).toInt(), (8 * dp).toInt(), (2 * dp).toInt())
            attachAbsoluteDrag(this)
        }
        header.addView(titleView)

        val badgeWrap = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((8 * dp).toInt(), (3 * dp).toInt(), (8 * dp).toInt(), (3 * dp).toInt())
            background = ObsidianGlass.surface(
                dp = dp,
                fill = ObsidianGlass.BG_SURFACE,
                border = ObsidianGlass.BORDER_SUBTLE,
                radiusDp = 999f
            )
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = (8 * dp).toInt()
            }
            attachAbsoluteDrag(this)
        }

        statusDot = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFF94A3B8.toInt())
            }
            layoutParams = LinearLayout.LayoutParams((7 * dp).toInt(), (7 * dp).toInt()).apply {
                rightMargin = (6 * dp).toInt()
            }
        }
        statusBadge = TextView(context).apply {
            text = "Idle"
            textSize = 11f
            setTextColor(ObsidianGlass.TEXT_PRIMARY)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        badgeWrap.addView(statusDot)
        badgeWrap.addView(statusBadge)
        header.addView(badgeWrap)

        val closeBtn = TextView(context).apply {
            text = "\u2715"
            textSize = 13.5f
            setTextColor(0xFFFCA5A5.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            minWidth = (32 * dp).toInt()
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
                onClose()
            }
        }
        interactiveViews.add(closeBtn)
        header.addView(closeBtn)
        card.addView(header)

        // Plain-English explanation
        val explainView = TextView(context).apply {
            text = "Mirror your screen + ink or pull a photo between your Tab S9 FE+, Galaxy M56, and PC Relay so you can annotate over it."
            textSize = 11.5f
            setTextColor(ObsidianGlass.TEXT_SECONDARY)
            setLineSpacing(0f, 1.25f)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = (6 * dp).toInt()
            }
            attachAbsoluteDrag(this)
        }
        card.addView(explainView)

        // Live target / last-photo detail line
        detailLine = TextView(context).apply {
            text = "Checking ADB Tunnel, LAN Wi-Fi & Tailscale relay\u2026"
            textSize = 11f
            setTextColor(0xFF94A3B8.toInt())
            isSingleLine = false
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding((9 * dp).toInt(), (6 * dp).toInt(), (9 * dp).toInt(), (6 * dp).toInt())
            background = ObsidianGlass.surface(
                dp = dp,
                fill = ObsidianGlass.BG_DEEP,
                border = ObsidianGlass.BORDER_SUBTLE,
                radiusDp = 10f
            )
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = (7 * dp).toInt()
            }
        }
        card.addView(detailLine)

        // Primary 1-tap action row: Send Screen | Receive Photo | Clear Photo
        val actionRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = (9 * dp).toInt()
            }
        }

        sendBtn = makePrimaryBtn("\u2B06 Send Screen", 0xFF38BDF8.toInt(), ObsidianGlass.BG_DEEP) {
            onSendScreen()
        }
        receiveBtn = makePrimaryBtn("\u2B07 Receive", 0xFF1E293B.toInt(), ObsidianGlass.TEXT_PRIMARY, stroke = 0x8838BDF8.toInt()) {
            onReceivePhoto()
        }
        clearBtn = makePrimaryBtn("\u2715 Clear", 0x26FB7185.toInt(), 0xFFFCA5A5.toInt(), stroke = 0x66FB7185.toInt()) {
            onClearPhoto()
        }

        val gap = (6 * dp).toInt()
        actionRow.addView(sendBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.15f))
        actionRow.addView(View(context), LinearLayout.LayoutParams(gap, 1))
        actionRow.addView(receiveBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        actionRow.addView(View(context), LinearLayout.LayoutParams(gap, 1))
        actionRow.addView(clearBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.85f))
        card.addView(actionRow)

        // Secondary controls row: Auto-Receive toggle | Test / Reconnect | Relay URL
        val ctrlRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = (8 * dp).toInt()
            }
        }

        autoToggleBtn = makeSecondaryBtn("") {
            val next = !InkSettings.isBeamAutoReceiveEnabled(context)
            InkSettings.setBeamAutoReceiveEnabled(context, next)
            refreshAutoReceiveUi(next)
            onAutoReceiveToggled(next)
        }
        reconnectBtn = makeSecondaryBtn("\u21BB Test / Connect") {
            onProbeRelay()
        }
        urlToggleBtn = makeSecondaryBtn("Relay URL \u25BE") {
            urlEditorOpen = !urlEditorOpen
            urlEditorRow.visibility = if (urlEditorOpen) View.VISIBLE else View.GONE
            urlToggleBtn.text = if (urlEditorOpen) "Relay URL \u25B4" else "Relay URL \u25BE"
        }

        ctrlRow.addView(autoToggleBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.15f))
        ctrlRow.addView(View(context), LinearLayout.LayoutParams(gap, 1))
        ctrlRow.addView(reconnectBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.05f))
        ctrlRow.addView(View(context), LinearLayout.LayoutParams(gap, 1))
        ctrlRow.addView(urlToggleBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.9f))
        card.addView(ctrlRow)

        // Collapsible custom Relay URL editor
        urlEditorRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            background = ObsidianGlass.surface(
                dp = dp,
                fill = ObsidianGlass.BG_SURFACE,
                border = ObsidianGlass.BORDER_SUBTLE,
                radiusDp = 12f
            )
            setPadding((8 * dp).toInt(), (4 * dp).toInt(), (5 * dp).toInt(), (4 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = (7 * dp).toInt()
            }
        }
        urlInput = EditText(context).apply {
            hint = "Auto (127.0.0.1 / LAN / Tailscale :18802)"
            setText(InkSettings.getBeamRelayUrl(context))
            setHintTextColor(0xFF64748B.toInt())
            setTextColor(ObsidianGlass.TEXT_PRIMARY)
            textSize = 11.5f
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_DONE
            background = null
            setPadding((4 * dp).toInt(), (4 * dp).toInt(), (6 * dp).toInt(), (4 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    saveRelayUrl()
                    true
                } else false
            }
        }
        val saveUrlBtn = TextView(context).apply {
            text = "Save"
            textSize = 11f
            setTextColor(ObsidianGlass.BG_DEEP)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(ObsidianGlass.ACCENT_ICE)
                cornerRadius = 9 * dp
            }
            setPadding((10 * dp).toInt(), (5 * dp).toInt(), (10 * dp).toInt(), (5 * dp).toInt())
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                saveRelayUrl()
            }
        }
        interactiveViews.add(urlInput)
        interactiveViews.add(saveUrlBtn)
        urlEditorRow.addView(urlInput)
        urlEditorRow.addView(saveUrlBtn)
        card.addView(urlEditorRow)

        refreshAutoReceiveUi(InkSettings.isBeamAutoReceiveEnabled(context))
        refreshClearButtonState()
    }

    private fun saveRelayUrl() {
        val cleaned = InkBeamClient.normalizeBaseUrl(urlInput.text?.toString().orEmpty())
        InkSettings.setBeamRelayUrl(context, cleaned)
        urlInput.setText(cleaned)
        onRelayUrlSaved(cleaned)
    }

    private fun attachAbsoluteDrag(v: View) {
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        v.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    val pos = onDragStart()
                    startX = pos.first
                    startY = pos.second
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    if (!dragging && hypot(dx.toDouble(), dy.toDouble()) > slopPx) {
                        dragging = true
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    if (dragging) {
                        onDragMove(startX, startY, dx.toInt(), dy.toInt())
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) onDragEnd()
                    dragging = false
                    true
                }
                else -> false
            }
        }
    }

    private fun makePrimaryBtn(
        label: String,
        fill: Int,
        textColor: Int,
        stroke: Int = fill,
        onClick: () -> Unit
    ): TextView {
        val btn = TextView(context).apply {
            text = label
            textSize = 11.5f
            setTextColor(textColor)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            isSingleLine = true
            background = GradientDrawable().apply {
                setColor(fill)
                cornerRadius = 11 * dp
                setStroke((1 * dp).toInt(), stroke)
            }
            setPadding((8 * dp).toInt(), (9 * dp).toInt(), (8 * dp).toInt(), (9 * dp).toInt())
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onClick()
            }
        }
        interactiveViews.add(btn)
        return btn
    }

    private fun makeSecondaryBtn(label: String, onClick: () -> Unit): TextView {
        val btn = TextView(context).apply {
            text = label
            textSize = 10.5f
            setTextColor(ObsidianGlass.TEXT_PRIMARY)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            isSingleLine = true
            background = ObsidianGlass.surface(
                dp = dp,
                fill = ObsidianGlass.BG_SURFACE,
                border = ObsidianGlass.BORDER_SUBTLE,
                radiusDp = 9f
            )
            setPadding((6 * dp).toInt(), (7 * dp).toInt(), (6 * dp).toInt(), (7 * dp).toInt())
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onClick()
            }
        }
        interactiveViews.add(btn)
        return btn
    }

    private fun refreshAutoReceiveUi(enabled: Boolean) {
        autoToggleBtn.text = if (enabled) "Auto-Rx: ON" else "Auto-Rx: OFF"
        autoToggleBtn.setTextColor(if (enabled) 0xFF34D399.toInt() else ObsidianGlass.TEXT_MUTED)
        autoToggleBtn.background = ObsidianGlass.surface(
            dp = dp,
            fill = if (enabled) 0x1F34D399.toInt() else ObsidianGlass.BG_SURFACE,
            border = if (enabled) 0x6634D399.toInt() else ObsidianGlass.BORDER_SUBTLE,
            radiusDp = 9f
        )
    }

    fun refreshClearButtonState() {
        val active = hasBackdropPhoto()
        clearBtn.isEnabled = active
        clearBtn.alpha = if (active) 1f else 0.42f
    }

    fun setSearching(detail: String) {
        setDotColor(0xFFFBBF24.toInt())
        statusBadge.text = "Searching\u2026"
        statusBadge.setTextColor(0xFFFDE68A.toInt())
        detailLine.text = detail
        refreshClearButtonState()
    }

    fun setBusyAction(badge: String, detail: String) {
        setDotColor(0xFF38BDF8.toInt())
        statusBadge.text = badge
        statusBadge.setTextColor(0xFFBAE6FD.toInt())
        detailLine.text = detail
        refreshClearButtonState()
    }

    fun applyProbeResult(res: InkBeamClient.BeamProbeResult) {
        when (res.state) {
            InkBeamClient.ConnState.CONNECTED -> {
                setDotColor(0xFF22C55E.toInt())
                statusBadge.text = "Connected \u00B7 ${res.transportLabel} (${res.latencyMs}ms)"
                statusBadge.setTextColor(0xFF86EFAC.toInt())
                val photoInfo = if (res.hasPhoto && res.meta != null) {
                    val kb = (res.meta.size + 512) / 1024
                    "Waiting photo: ${res.meta.device} (${kb} KB) \u2014 tap Receive"
                } else {
                    "Relay ready (${res.baseUrl}) \u2014 tap Send Screen or Share \u2192 Beam to InkGlass"
                }
                detailLine.text = photoInfo
            }
            InkBeamClient.ConnState.ERROR -> {
                setDotColor(0xFFFB7185.toInt())
                statusBadge.text = "Error \u00B7 ${res.errorReason}"
                statusBadge.setTextColor(0xFFFCA5A5.toInt())
                detailLine.text = "Could not reach PC Relay (:18802). Check USB/ADB tunnel, Wi-Fi LAN, or Tailscale, then tap Test / Connect."
            }
            InkBeamClient.ConnState.SEARCHING -> setSearching("Probing InkBeam relay\u2026")
            InkBeamClient.ConnState.IDLE -> {
                setDotColor(0xFF94A3B8.toInt())
                statusBadge.text = "Idle"
                statusBadge.setTextColor(ObsidianGlass.TEXT_PRIMARY)
            }
        }
        refreshClearButtonState()
    }

    fun showActionResult(ok: Boolean, badge: String, detail: String) {
        setDotColor(if (ok) 0xFF22C55E.toInt() else 0xFFFB7185.toInt())
        statusBadge.text = badge
        statusBadge.setTextColor(if (ok) 0xFF86EFAC.toInt() else 0xFFFCA5A5.toInt())
        detailLine.text = detail
        refreshClearButtonState()
    }

    private fun setDotColor(color: Int) {
        (statusDot.background as? GradientDrawable)?.setColor(color)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
            onClose()
            return true
        }
        return super.dispatchKeyEvent(event)
    }
}
