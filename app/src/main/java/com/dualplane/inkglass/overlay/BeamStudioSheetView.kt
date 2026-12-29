package com.dualplane.inkglass.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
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
 * InkGlass v14.8.0 — Obsidian Hardware Console InkBeam Panel (Archetype-D/A).
 *
 * - Live canvas signal-flow topology: [THIS DEVICE] <-- :18802 --> [PC RELAY]
 * - Zero AI slop: matte obsidian surfaces, 1px structural hairlines, 2dp industrial radii,
 *   custom vector grip & close indicators, monospace tabular-nums readouts.
 * - Silky 240Hz S Pen (TOOL_TYPE_STYLUS) & finger dragging via unmodified hardware screen
 *   coordinates (DualWindowOverlayHost.effectiveRawX/Y), immune to offsetLocation jitter-lock.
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

    companion object {
        private const val COL_CHASSIS = 0xFA08090C.toInt()
        private const val COL_MODULE = 0xFF0F1218.toInt()
        private const val COL_BTN = 0xFF151922.toInt()
        private const val COL_BORDER = 0xFF232834.toInt()
        private const val COL_BORDER_HI = 0xFF333B4D.toInt()
        private const val COL_TEXT_PRI = 0xFFF1F5F9.toInt()
        private const val COL_TEXT_SEC = 0xFF94A3B8.toInt()
        private const val COL_TEXT_DIM = 0xFF64748B.toInt()
        private const val COL_GREEN = 0xFF00E575.toInt()
        private const val COL_AMBER = 0xFFFFB800.toInt()
        private const val COL_RED = 0xFFFF3B5C.toInt()
        private const val COL_COBALT = 0xFF3B82F6.toInt()
    }

    private val dp = context.resources.displayMetrics.density
    private val slopPx = 6f * dp

    private val topologyView: BeamTopologyView
    private val statusLed: View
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

    private fun boxBg(fill: Int, stroke: Int = COL_BORDER, radiusDp: Float = 2f): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = radiusDp * dp
            setStroke((1f * dp).toInt().coerceAtLeast(1), stroke)
        }

    /** Custom machined 6-dot knurled grip vector (zero Unicode emojis). */
    private inner class VectorGripView(ctx: Context) : View(ctx) {
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COL_TEXT_DIM
            style = Paint.Style.FILL
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val r = 1.25f * dp
            val cx = width / 2f
            val cy = height / 2f
            val dx = 4.5f * dp
            val dy = 3.5f * dp
            for (ix in -1..1) {
                for (iy in listOf(-0.5f, 0.5f)) {
                    canvas.drawCircle(cx + ix * dx, cy + iy * dy, r, dotPaint)
                }
            }
        }
    }

    /** Crisp 1.6dp vector close icon (zero Unicode X characters). */
    private inner class VectorCloseView(ctx: Context) : View(ctx) {
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COL_TEXT_SEC
            style = Paint.Style.STROKE
            strokeWidth = 1.6f * dp
            strokeCap = Paint.Cap.SQUARE
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val m = 8.5f * dp
            canvas.drawLine(m, m, width - m, height - m, strokePaint)
            canvas.drawLine(width - m, m, m, height - m, strokePaint)
        }
    }

    /**
     * Live Hardware Signal-Flow Canvas:
     * Renders [THIS DEVICE] <---- LINK :18802 ----> [PC RELAY] with live transport,
     * latency (tabular-nums), and queued photo payload state.
     */
    private inner class BeamTopologyView(ctx: Context) : View(ctx) {
        var state: InkBeamClient.ConnState = InkBeamClient.ConnState.IDLE
        var transportLabel: String = "PROBING"
        var latencyMs: Long = 0L
        var hasPhoto: Boolean = false
        var photoSummary: String = "QUEUE EMPTY"
        private var tickPhase = 0f

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF060709.toInt()
            style = Paint.Style.FILL
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COL_BORDER
            style = Paint.Style.STROKE
            strokeWidth = 1f * dp
        }
        private val nodeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COL_MODULE
            style = Paint.Style.FILL
        }
        private val nodeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COL_BORDER_HI
            style = Paint.Style.STROKE
            strokeWidth = 1f * dp
        }
        private val linkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COL_BORDER_HI
            style = Paint.Style.STROKE
            strokeWidth = 1.4f * dp
        }
        private val pulsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COL_GREEN
            style = Paint.Style.FILL
        }
        private val monoTitle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COL_TEXT_PRI
            typeface = Typeface.MONOSPACE
            textSize = 9.5f * dp
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
        }
        private val monoSub = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COL_TEXT_SEC
            typeface = Typeface.MONOSPACE
            textSize = 8.5f * dp
            textAlign = Paint.Align.CENTER
        }
        private val rectTmp = RectF()

        private val animator = object : Runnable {
            override fun run() {
                if (!isAttachedToWindow) return
                if (state == InkBeamClient.ConnState.CONNECTED || state == InkBeamClient.ConnState.SEARCHING) {
                    tickPhase = (tickPhase + 0.045f) % 1f
                    invalidate()
                    postDelayed(this, 42L)
                }
            }
        }

        fun updateTelemetry(
            newState: InkBeamClient.ConnState,
            transport: String,
            ms: Long,
            queued: Boolean,
            queueText: String
        ) {
            state = newState
            transportLabel = transport.uppercase()
            latencyMs = ms
            hasPhoto = queued
            photoSummary = queueText
            removeCallbacks(animator)
            if (isAttachedToWindow && (state == InkBeamClient.ConnState.CONNECTED || state == InkBeamClient.ConnState.SEARCHING)) {
                postDelayed(animator, 42L)
            }
            invalidate()
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            removeCallbacks(animator)
            if (state == InkBeamClient.ConnState.CONNECTED || state == InkBeamClient.ConnState.SEARCHING) {
                postDelayed(animator, 42L)
            }
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(animator)
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            // Recessed dark screen + 1px structural hairline
            rectTmp.set(0.5f * dp, 0.5f * dp, w - 0.5f * dp, h - 0.5f * dp)
            canvas.drawRoundRect(rectTmp, 2f * dp, 2f * dp, bgPaint)
            canvas.drawRoundRect(rectTmp, 2f * dp, 2f * dp, borderPaint)

            val pad = 10f * dp
            val nodeW = (w * 0.30f).coerceIn(76f * dp, 112f * dp)
            val nodeH = 34f * dp
            val nodeTop = (h - nodeH) * 0.42f
            val cy = nodeTop + nodeH / 2f

            val accentColor = when (state) {
                InkBeamClient.ConnState.CONNECTED -> COL_GREEN
                InkBeamClient.ConnState.SEARCHING -> COL_AMBER
                InkBeamClient.ConnState.ERROR -> COL_RED
                InkBeamClient.ConnState.IDLE -> COL_TEXT_DIM
            }

            // Left Node: THIS DEVICE
            val leftRect = RectF(pad, nodeTop, pad + nodeW, nodeTop + nodeH)
            canvas.drawRoundRect(leftRect, 2f * dp, 2f * dp, nodeFillPaint)
            nodeStrokePaint.color = COL_BORDER_HI
            canvas.drawRoundRect(leftRect, 2f * dp, 2f * dp, nodeStrokePaint)
            monoTitle.color = COL_TEXT_PRI
            canvas.drawText("THIS DEVICE", leftRect.centerX(), leftRect.top + 14.5f * dp, monoTitle)
            monoSub.color = COL_TEXT_SEC
            canvas.drawText(InkBeamClient.deviceLabel().take(12).uppercase(), leftRect.centerX(), leftRect.top + 26.5f * dp, monoSub)

            // Right Node: PC RELAY
            val rightRect = RectF(w - pad - nodeW, nodeTop, w - pad, nodeTop + nodeH)
            canvas.drawRoundRect(rightRect, 2f * dp, 2f * dp, nodeFillPaint)
            nodeStrokePaint.color = if (state == InkBeamClient.ConnState.CONNECTED) accentColor else COL_BORDER_HI
            canvas.drawRoundRect(rightRect, 2f * dp, 2f * dp, nodeStrokePaint)
            monoTitle.color = if (state == InkBeamClient.ConnState.CONNECTED) accentColor else COL_TEXT_PRI
            canvas.drawText("PC RELAY", rightRect.centerX(), rightRect.top + 14.5f * dp, monoTitle)
            monoSub.color = if (hasPhoto) COL_GREEN else COL_TEXT_SEC
            canvas.drawText(photoSummary.take(14), rightRect.centerX(), rightRect.top + 26.5f * dp, monoSub)

            // Center Signal Rail
            val x1 = leftRect.right + 4f * dp
            val x2 = rightRect.left - 4f * dp
            linkPaint.color = if (state == InkBeamClient.ConnState.CONNECTED) (accentColor and 0x00FFFFFF) or 0x66000000 else COL_BORDER_HI
            canvas.drawLine(x1, cy, x2, cy, linkPaint)

            // Animated packet ticks along the rail
            if (x2 > x1 + 12f * dp && (state == InkBeamClient.ConnState.CONNECTED || state == InkBeamClient.ConnState.SEARCHING)) {
                pulsePaint.color = accentColor
                val px = x1 + (x2 - x1) * tickPhase
                canvas.drawRect(px - 4f * dp, cy - 1.5f * dp, px + 4f * dp, cy + 1.5f * dp, pulsePaint)
            }

            // Center telemetry labels (transport + latency)
            val midX = (x1 + x2) / 2f
            monoTitle.color = accentColor
            canvas.drawText(transportLabel.take(12), midX, cy - 5.5f * dp, monoTitle)
            monoSub.color = COL_TEXT_SEC
            val bottomTag = when (state) {
                InkBeamClient.ConnState.CONNECTED -> "${latencyMs}ms · :18802"
                InkBeamClient.ConnState.SEARCHING -> "SCANNING :18802"
                InkBeamClient.ConnState.ERROR -> "NO ROUTE :18802"
                InkBeamClient.ConnState.IDLE -> "STANDBY"
            }
            canvas.drawText(bottomTag, midX, cy + 12.5f * dp, monoSub)
        }
    }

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
            val rx = DualWindowOverlayHost.effectiveRawX(ev)
            val ry = DualWindowOverlayHost.effectiveRawY(ev)
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = rx
                    downRawY = ry
                    val pos = onDragStart()
                    startWinX = pos.first
                    startWinY = pos.second
                    dragging = false
                    return false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (isInsideInteractive(downRawX, downRawY)) return false
                    val dx = rx - downRawX
                    val dy = ry - downRawY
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
            val rx = DualWindowOverlayHost.effectiveRawX(ev)
            val ry = DualWindowOverlayHost.effectiveRawY(ev)
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = rx
                    downRawY = ry
                    val pos = onDragStart()
                    startWinX = pos.first
                    startWinY = pos.second
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    onDragMove(startWinX, startWinY, (rx - downRawX).toInt(), (ry - downRawY).toInt())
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
        val root = DraggableBeamContainer(context).apply {
            orientation = LinearLayout.VERTICAL
            background = boxBg(COL_CHASSIS, COL_BORDER_HI, 2f)
            elevation = 14f * dp
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt())
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        addView(root)

        // 1. Machined 30dp Top Header Bar (Full S Pen + Finger Drag Handle)
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = (30 * dp).toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (8 * dp).toInt() }
        }
        attachDrag(header)

        val grip = VectorGripView(context).apply {
            layoutParams = LinearLayout.LayoutParams((20 * dp).toInt(), (24 * dp).toInt()).apply {
                rightMargin = (6 * dp).toInt()
            }
        }
        header.addView(grip)

        statusLed = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(COL_AMBER)
            }
            layoutParams = LinearLayout.LayoutParams((7 * dp).toInt(), (7 * dp).toInt()).apply {
                rightMargin = (7 * dp).toInt()
            }
        }
        header.addView(statusLed)

        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(context).apply {
            text = "01 // INKBEAM RELAY"
            textSize = 11.5f
            setTextColor(COL_TEXT_PRI)
            typeface = Typeface.MONOSPACE
            paint.isFakeBoldText = true
            isSingleLine = true
        })
        statusBadge = TextView(context).apply {
            text = "INITIALIZING..."
            textSize = 9.5f
            setTextColor(COL_AMBER)
            typeface = Typeface.MONOSPACE
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        titleCol.addView(statusBadge)
        header.addView(titleCol)

        val closeBtn = VectorCloseView(context).apply {
            background = boxBg(COL_MODULE, COL_BORDER, 2f)
            layoutParams = LinearLayout.LayoutParams((28 * dp).toInt(), (28 * dp).toInt())
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onClose()
            }
        }
        interactiveViews.add(closeBtn)
        header.addView(closeBtn)
        root.addView(header)

        // 2. Live Hardware Signal-Flow Canvas
        topologyView = BeamTopologyView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (58 * dp).toInt()
            ).apply { bottomMargin = (8 * dp).toInt() }
        }
        attachDrag(topologyView)
        root.addView(topologyView)

        // 3. Plain-English Status / Guidance Strip
        detailLine = TextView(context).apply {
            text = "Probing ADB Tunnel & LAN Wi-Fi (:18802)..."
            textSize = 10.5f
            setTextColor(COL_TEXT_SEC)
            typeface = Typeface.SANS_SERIF
            setLineSpacing(2f * dp, 1f)
            background = boxBg(COL_MODULE, COL_BORDER, 2f)
            setPadding((9 * dp).toInt(), (7 * dp).toInt(), (9 * dp).toInt(), (7 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (9 * dp).toInt() }
        }
        root.addView(detailLine)

        // 4. Primary 2-Action Deck: SEND SCREEN | PULL PHOTO
        val primaryRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (7 * dp).toInt() }
        }
        sendBtn = makeActionBtn(
            label = "SEND SCREEN",
            fill = COL_COBALT,
            textColor = Color.WHITE,
            stroke = 0xFF60A5FA.toInt(),
            onClick = onSendScreen
        )
        receiveBtn = makeActionBtn(
            label = "PULL PHOTO",
            fill = COL_BTN,
            textColor = COL_TEXT_PRI,
            stroke = COL_BORDER_HI,
            onClick = onReceivePhoto
        )
        primaryRow.addView(sendBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            rightMargin = (6 * dp).toInt()
        })
        primaryRow.addView(receiveBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(primaryRow)

        // 5. Secondary 3-Control Utility Spine: CLEAR | AUTO-PULL | PING RELAY
        val utilRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (7 * dp).toInt() }
        }
        clearBtn = makeUtilBtn("CLEAR", onClearPhoto)
        autoToggleBtn = makeUtilBtn("AUTO: OFF") {
            val next = !InkSettings.isBeamAutoReceiveEnabled(context)
            InkSettings.setBeamAutoReceiveEnabled(context, next)
            refreshAutoReceiveUi(next)
            onAutoReceiveToggled(next)
        }
        reconnectBtn = makeUtilBtn("PING RELAY", onProbeRelay)
        utilRow.addView(clearBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.85f).apply {
            rightMargin = (5 * dp).toInt()
        })
        utilRow.addView(autoToggleBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.1f).apply {
            rightMargin = (5 * dp).toInt()
        })
        utilRow.addView(reconnectBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.05f))
        root.addView(utilRow)

        // 6. Relay Endpoint Config Toggle & Collapsible Drawer
        val savedUrl = InkSettings.getBeamRelayUrl(context)
        urlToggleBtn = TextView(context).apply {
            text = if (savedUrl.isBlank()) "RELAY CONFIG [AUTO]" else "RELAY CONFIG [${savedUrl.removePrefix("http://").take(22)}]"
            textSize = 9.5f
            setTextColor(COL_TEXT_DIM)
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER_VERTICAL
            setPadding((2 * dp).toInt(), (4 * dp).toInt(), (2 * dp).toInt(), (2 * dp).toInt())
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                urlEditorOpen = !urlEditorOpen
                urlEditorRow.visibility = if (urlEditorOpen) View.VISIBLE else View.GONE
            }
        }
        interactiveViews.add(urlToggleBtn)
        root.addView(urlToggleBtn)

        urlEditorRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (6 * dp).toInt() }
        }
        urlInput = EditText(context).apply {
            setText(savedUrl)
            hint = "http://192.168.0.7:18802"
            textSize = 10.5f
            typeface = Typeface.MONOSPACE
            setTextColor(COL_TEXT_PRI)
            setHintTextColor(COL_TEXT_DIM)
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_DONE
            background = boxBg(0xFF060709.toInt(), COL_BORDER_HI, 2f)
            setPadding((8 * dp).toInt(), (6 * dp).toInt(), (8 * dp).toInt(), (6 * dp).toInt())
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    saveRelayUrl()
                    true
                } else false
            }
        }
        interactiveViews.add(urlInput)
        val saveUrlBtn = makeUtilBtn("SAVE") { saveRelayUrl() }
        val autoUrlBtn = makeUtilBtn("AUTO") {
            urlInput.setText("")
            saveRelayUrl()
        }
        urlEditorRow.addView(urlInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            rightMargin = (5 * dp).toInt()
        })
        urlEditorRow.addView(saveUrlBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            rightMargin = (4 * dp).toInt()
        })
        urlEditorRow.addView(autoUrlBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(urlEditorRow)

        refreshAutoReceiveUi(InkSettings.isBeamAutoReceiveEnabled(context))
        refreshClearButtonState()
    }

    private fun saveRelayUrl() {
        val raw = urlInput.text?.toString()?.trim().orEmpty()
        val norm = if (raw.isBlank()) "" else InkBeamClient.normalizeBaseUrl(raw)
        InkSettings.setBeamRelayUrl(context, norm)
        InkBeamClient.resetCachedTransport()
        urlInput.setText(norm)
        urlToggleBtn.text = if (norm.isBlank()) "RELAY CONFIG [AUTO]" else "RELAY CONFIG [${norm.removePrefix("http://").take(22)}]"
        urlEditorOpen = false
        urlEditorRow.visibility = View.GONE
        onRelayUrlSaved(norm)
    }

    private fun attachDrag(v: View) {
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        v.setOnTouchListener { view, ev ->
            val rx = DualWindowOverlayHost.effectiveRawX(ev)
            val ry = DualWindowOverlayHost.effectiveRawY(ev)
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = rx
                    downY = ry
                    val pos = onDragStart()
                    startX = pos.first
                    startY = pos.second
                    dragging = false
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = rx - downX
                    val dy = ry - downY
                    if (!dragging && hypot(dx.toDouble(), dy.toDouble()) > slopPx) {
                        dragging = true
                        view.parent?.requestDisallowInterceptTouchEvent(true)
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

    private fun makeActionBtn(
        label: String,
        fill: Int,
        textColor: Int,
        stroke: Int,
        onClick: () -> Unit
    ): TextView {
        val btn = TextView(context).apply {
            text = label
            textSize = 11f
            setTextColor(textColor)
            typeface = Typeface.MONOSPACE
            paint.isFakeBoldText = true
            gravity = Gravity.CENTER
            isSingleLine = true
            background = boxBg(fill, stroke, 2f)
            setPadding((8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt())
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onClick()
            }
        }
        interactiveViews.add(btn)
        return btn
    }

    private fun makeUtilBtn(label: String, onClick: () -> Unit): TextView {
        val btn = TextView(context).apply {
            text = label
            textSize = 9.5f
            setTextColor(COL_TEXT_PRI)
            typeface = Typeface.MONOSPACE
            paint.isFakeBoldText = true
            gravity = Gravity.CENTER
            isSingleLine = true
            background = boxBg(COL_BTN, COL_BORDER, 2f)
            setPadding((7 * dp).toInt(), (7 * dp).toInt(), (7 * dp).toInt(), (7 * dp).toInt())
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onClick()
            }
        }
        interactiveViews.add(btn)
        return btn
    }

    private fun refreshAutoReceiveUi(enabled: Boolean) {
        autoToggleBtn.text = if (enabled) "AUTO: ON" else "AUTO: OFF"
        autoToggleBtn.setTextColor(if (enabled) COL_GREEN else COL_TEXT_SEC)
        autoToggleBtn.background = boxBg(
            fill = if (enabled) 0xFF0A2418.toInt() else COL_BTN,
            stroke = if (enabled) COL_GREEN else COL_BORDER,
            radiusDp = 2f
        )
    }

    private fun styleReceiveBtn(hasQueuedPhoto: Boolean) {
        if (hasQueuedPhoto) {
            receiveBtn.setTextColor(0xFF05140C.toInt())
            receiveBtn.background = boxBg(COL_GREEN, 0xFF4ADE80.toInt(), 2f)
        } else {
            receiveBtn.setTextColor(COL_TEXT_PRI)
            receiveBtn.background = boxBg(COL_BTN, COL_BORDER_HI, 2f)
        }
    }

    fun refreshClearButtonState() {
        val active = hasBackdropPhoto()
        clearBtn.isEnabled = active
        clearBtn.alpha = if (active) 1f else 0.38f
    }

    fun setSearching(detail: String) {
        setLedColor(COL_AMBER)
        statusBadge.text = "PROBING RELAY..."
        statusBadge.setTextColor(COL_AMBER)
        detailLine.text = detail
        topologyView.updateTelemetry(InkBeamClient.ConnState.SEARCHING, "PROBING", 0L, false, "SCANNING")
        styleReceiveBtn(false)
        refreshClearButtonState()
    }

    fun setBusyAction(badge: String, detail: String) {
        setLedColor(COL_COBALT)
        statusBadge.text = badge.uppercase()
        statusBadge.setTextColor(0xFF93C5FD.toInt())
        detailLine.text = detail
        refreshClearButtonState()
    }

    fun applyProbeResult(res: InkBeamClient.BeamProbeResult) {
        when (res.state) {
            InkBeamClient.ConnState.CONNECTED -> {
                setLedColor(COL_GREEN)
                statusBadge.text = "ONLINE · ${res.transportLabel.uppercase()} (${res.latencyMs}ms)"
                statusBadge.setTextColor(COL_GREEN)
                val hasImg = res.hasPhoto && res.meta != null
                val queueTag = if (hasImg) "${(res.meta!!.size + 512) / 1024} KB READY" else "QUEUE EMPTY"
                topologyView.updateTelemetry(InkBeamClient.ConnState.CONNECTED, res.transportLabel, res.latencyMs, hasImg, queueTag)
                styleReceiveBtn(hasImg)
                detailLine.text = if (hasImg) {
                    val kb = (res.meta!!.size + 512) / 1024
                    "Photo ready from ${res.meta.device} ($kb KB). Tap PULL PHOTO to place it on your canvas."
                } else {
                    "Connected via ${res.transportLabel} (${res.baseUrl}). Tap SEND SCREEN here, then PULL PHOTO on your other device."
                }
            }
            InkBeamClient.ConnState.ERROR -> {
                setLedColor(COL_RED)
                statusBadge.text = "OFFLINE · ${res.errorReason.uppercase()}"
                statusBadge.setTextColor(COL_RED)
                topologyView.updateTelemetry(InkBeamClient.ConnState.ERROR, "OFFLINE", 0L, false, "UNREACHABLE")
                styleReceiveBtn(false)
                detailLine.text = "Cannot reach PC Relay (:18802). Connect USB/ADB or tap RELAY CONFIG and enter your PC LAN IP (e.g. http://192.168.0.7:18802)."
            }
            InkBeamClient.ConnState.SEARCHING -> setSearching("Probing ADB Tunnel, LAN Wi-Fi & Tailscale (:18802)...")
            InkBeamClient.ConnState.IDLE -> {
                setLedColor(COL_TEXT_DIM)
                statusBadge.text = "STANDBY"
                statusBadge.setTextColor(COL_TEXT_SEC)
                topologyView.updateTelemetry(InkBeamClient.ConnState.IDLE, "STANDBY", 0L, false, "IDLE")
                styleReceiveBtn(false)
            }
        }
        refreshClearButtonState()
    }

    fun showActionResult(ok: Boolean, badge: String, detail: String) {
        val col = if (ok) COL_GREEN else COL_RED
        setLedColor(col)
        statusBadge.text = badge.uppercase()
        statusBadge.setTextColor(col)
        detailLine.text = detail
        refreshClearButtonState()
    }

    private fun setLedColor(color: Int) {
        (statusLed.background as? GradientDrawable)?.setColor(color)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
            onClose()
            return true
        }
        return super.dispatchKeyEvent(event)
    }
}
