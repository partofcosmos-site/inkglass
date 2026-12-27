package com.dualplane.inkglass.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.dualplane.inkglass.ink.BrushType
import com.dualplane.inkglass.ink.InkCanvasView
import com.dualplane.inkglass.ink.InkStroke
import com.dualplane.inkglass.ink.StrokePoint
import kotlin.math.max
import kotlin.math.min

/**
 * InkGlass v6.5.0 - Precision STEM Auto-Advancing Zoom-Box Magnifier Strip.
 *
 * Fixes thick-stroke bloat by scaling committed width by (1 / zoomFactor) and keeping
 * live writing width in 1:1 visual parity with the magnified canvas. Includes 2x/3x/4x
 * zoom cycling, Fine nib mode (0.65x), S Pen palm rejection, and crisp UTF-8 controls.
 */
class ZoomBoxStripView(
    context: Context,
    private val canvasView: InkCanvasView,
    private val onTargetChanged: (RectF?) -> Unit,
    private val onClose: () -> Unit
) : LinearLayout(context) {

    private val dp = context.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private val zoomLevels = floatArrayOf(2.0f, 3.0f, 4.0f)
    private var zoomIdx = 1 // default 3.0x
    private var zoomFactor: Float = zoomLevels[zoomIdx]
    private var fineNibMode: Boolean = true // crisp fine nib by default for dense STEM writing
    private var autoAdvanceEnabled: Boolean = true

    val targetRect = RectF(48f, 220f, 360f, 340f)
    private var leftMarginX = 48f
    private var lastCanvasW = 0
    private var lastCanvasH = 0
    private var autoAdvanceRunnable: Runnable? = null

    private val zoomCycleBtn: TextView
    private val fineBtn: TextView
    private val autoBtn: TextView
    private val writeSurface: MagnifierWriteSurface

    init {
        orientation = VERTICAL
        background = GradientDrawable().apply {
            setColor(ObsidianGlass.BG_GLASS_PANEL)
            cornerRadii = floatArrayOf(20 * dp, 20 * dp, 20 * dp, 20 * dp, 0f, 0f, 0f, 0f)
            setStroke((1f * dp).toInt(), ObsidianGlass.BORDER_SUBTLE)
        }
        elevation = 16 * dp

        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((10 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt(), (5 * dp).toInt())
        }

        zoomCycleBtn = TextView(context).apply {
            text = "ZOOM 3\u00D7"
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(0xFF38BDF8.toInt())
            background = GradientDrawable().apply {
                setColor(0x2238BDF8)
                cornerRadius = 8 * dp
                setStroke((1 * dp).toInt(), 0x6638BDF8)
            }
            setPadding((8 * dp).toInt(), (4 * dp).toInt(), (8 * dp).toInt(), (4 * dp).toInt())
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                cycleZoomLevel()
            }
        }
        header.addView(zoomCycleBtn)

        fineBtn = TextView(context).apply {
            text = "Fine"
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding((8 * dp).toInt(), (4 * dp).toInt(), (8 * dp).toInt(), (4 * dp).toInt())
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = (5 * dp).toInt()
            }
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                fineNibMode = !fineNibMode
                refreshFineBtnStyle()
                writeSurface.invalidate()
            }
        }
        refreshFineBtnStyle()
        header.addView(fineBtn)

        autoBtn = TextView(context).apply {
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding((8 * dp).toInt(), (4 * dp).toInt(), (8 * dp).toInt(), (4 * dp).toInt())
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = (5 * dp).toInt()
            }
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                autoAdvanceEnabled = !autoAdvanceEnabled
                if (!autoAdvanceEnabled) cancelPendingAdvance()
                refreshAutoBtnStyle()
            }
        }
        refreshAutoBtnStyle()
        header.addView(autoBtn)

        // Spacer pushes nav + close controls to the right cleanly
        header.addView(View(context).apply {
            layoutParams = LayoutParams(0, 1, 1f)
        })

        fun addControlBtn(label: String, bg: Int = 0x24FFFFFF, textColor: Int = Color.WHITE, onClick: () -> Unit) {
            header.addView(TextView(context).apply {
                text = label
                textSize = 11.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(textColor)
                gravity = Gravity.CENTER
                minWidth = (28 * dp).toInt()
                background = GradientDrawable().apply {
                    setColor(bg)
                    cornerRadius = 8 * dp
                }
                setPadding((8 * dp).toInt(), (4 * dp).toInt(), (8 * dp).toInt(), (4 * dp).toInt())
                layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    marginStart = (4 * dp).toInt()
                }
                setOnClickListener {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    onClick()
                }
            })
        }

        addControlBtn("\u2190") { shiftTarget(-targetRect.width() * 0.55f, 0f) }
        addControlBtn("\u2192") { shiftTarget(targetRect.width() * 0.55f, 0f) }
        addControlBtn("\u2191") { shiftTarget(0f, -targetRect.height() * 0.8f) }
        addControlBtn("\u2193") { shiftTarget(0f, targetRect.height() * 0.8f) }
        addControlBtn("\u21B5 Line", bg = 0x3338BDF8, textColor = 0xFF7DD3FC.toInt()) { carriageReturn() }
        addControlBtn("\u2715", bg = 0x44FB7185, textColor = 0xFFFDA4AF.toInt()) {
            cancelPendingAdvance()
            onTargetChanged(null)
            onClose()
        }

        addView(header)

        writeSurface = MagnifierWriteSurface(context)
        addView(writeSurface, LayoutParams(LayoutParams.MATCH_PARENT, (148 * dp).toInt()))
    }

    private fun refreshFineBtnStyle() {
        fineBtn.text = if (fineNibMode) "Fine ON" else "Std"
        fineBtn.setTextColor(if (fineNibMode) 0xFF0B1220.toInt() else 0xFFCBD5E1.toInt())
        fineBtn.background = GradientDrawable().apply {
            setColor(if (fineNibMode) 0xFF34D399.toInt() else 0x24FFFFFF)
            cornerRadius = 8 * dp
        }
    }

    private fun refreshAutoBtnStyle() {
        autoBtn.text = if (autoAdvanceEnabled) "Auto ON" else "Auto OFF"
        autoBtn.setTextColor(if (autoAdvanceEnabled) 0xFF0B1220.toInt() else 0xFFCBD5E1.toInt())
        autoBtn.background = GradientDrawable().apply {
            setColor(if (autoAdvanceEnabled) 0xFF38BDF8.toInt() else 0x24FFFFFF)
            cornerRadius = 8 * dp
        }
    }

    fun setTargetRectFromUser(rect: RectF) {
        cancelPendingAdvance()
        targetRect.set(rect)
        leftMarginX = rect.left.coerceAtLeast(12f)
        if (lastCanvasW > 0 && rect.width() > 40f) {
            val stripW = (lastCanvasW * 0.92f).coerceAtLeast(300f)
            zoomFactor = (stripW / rect.width()).coerceIn(1.4f, 5.0f)
            zoomCycleBtn.text = "ZOOM ${"%.1f".format(zoomFactor)}×"
        }
        notifyTarget()
    }

    private fun cycleZoomLevel() {
        zoomIdx = (zoomIdx + 1) % zoomLevels.size
        zoomFactor = zoomLevels[zoomIdx]
        zoomCycleBtn.text = "ZOOM ${zoomFactor.toInt()}\u00D7"
        if (lastCanvasW > 0 && lastCanvasH > 0) {
            val cx = targetRect.centerX()
            val cy = targetRect.centerY()
            val stripW = (lastCanvasW * 0.92f).coerceAtLeast(300f)
            val boxW = (stripW / zoomFactor).coerceIn(130f, lastCanvasW * 0.65f)
            val boxH = ((148 * dp) / zoomFactor).coerceIn(38f, lastCanvasH * 0.25f)
            val left = (cx - boxW / 2f).coerceIn(12f, max(12f, lastCanvasW - boxW - 12f))
            val top = (cy - boxH / 2f).coerceIn(60f, max(60f, lastCanvasH - boxH - (210 * dp)))
            targetRect.set(left, top, left + boxW, top + boxH)
            notifyTarget()
        }
    }

    fun initializeForCanvas(canvasW: Int, canvasH: Int) {
        if (canvasW <= 0 || canvasH <= 0) return
        lastCanvasW = canvasW
        lastCanvasH = canvasH
        val stripW = (canvasW * 0.92f).coerceAtLeast(300f)
        val boxW = (stripW / zoomFactor).coerceIn(150f, canvasW * 0.55f)
        val boxH = ((148 * dp) / zoomFactor).coerceIn(42f, canvasH * 0.22f)
        leftMarginX = (canvasW * 0.06f).coerceAtLeast(16f)
        val startY = (canvasH * 0.28f).coerceAtLeast(120f)
        targetRect.set(leftMarginX, startY, leftMarginX + boxW, startY + boxH)
        notifyTarget()
    }

    private fun notifyTarget() {
        onTargetChanged(RectF(targetRect))
        writeSurface.invalidate()
        canvasView.invalidate()
    }

    private fun shiftTarget(dx: Float, dy: Float) {
        cancelPendingAdvance()
        val cw = canvasView.width.toFloat().coerceAtLeast(targetRect.width() + 20f)
        val ch = canvasView.height.toFloat().coerceAtLeast(targetRect.height() + 240f)
        val newLeft = (targetRect.left + dx).coerceIn(12f, max(12f, cw - targetRect.width() - 12f))
        val newTop = (targetRect.top + dy).coerceIn(60f, max(60f, ch - targetRect.height() - (210 * dp)))
        targetRect.offsetTo(newLeft, newTop)
        notifyTarget()
    }

    fun carriageReturn() {
        cancelPendingAdvance()
        val cw = canvasView.width.toFloat().coerceAtLeast(targetRect.width() + 20f)
        val ch = canvasView.height.toFloat().coerceAtLeast(targetRect.height() + 240f)
        val nextLeft = leftMarginX.coerceIn(12f, max(12f, cw - targetRect.width() - 12f))
        val nextTop = (targetRect.top + targetRect.height() * 0.92f)
            .coerceIn(60f, max(60f, ch - targetRect.height() - (210 * dp)))
        targetRect.offsetTo(nextLeft, nextTop)
        notifyTarget()
    }

    fun autoAdvance() {
        val cw = canvasView.width.toFloat().coerceAtLeast(targetRect.width() + 20f)
        val advanceDx = targetRect.width() * 0.65f
        if (targetRect.right + advanceDx * 0.5f >= cw - 16f) {
            carriageReturn()
        } else {
            shiftTarget(advanceDx, 0f)
        }
    }

    private fun scheduleAutoAdvance() {
        cancelPendingAdvance()
        val r = Runnable { autoAdvance() }
        autoAdvanceRunnable = r
        handler.postDelayed(r, 420L)
    }

    private fun cancelPendingAdvance() {
        autoAdvanceRunnable?.let { handler.removeCallbacks(it) }
        autoAdvanceRunnable = null
    }

    override fun onDetachedFromWindow() {
        cancelPendingAdvance()
        super.onDetachedFromWindow()
    }

    private inner class MagnifierWriteSurface(context: Context) : View(context) {
        private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x33FFFFFF
            strokeWidth = 1f * dp
            style = Paint.Style.STROKE
        }
        private val advanceZonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x1A38BDF8
            style = Paint.Style.FILL
        }
        private val advanceLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x8838BDF8.toInt()
            strokeWidth = 1.2f * dp
            style = Paint.Style.STROKE
            pathEffect = DashPathEffect(floatArrayOf(6 * dp, 5 * dp), 0f)
        }
        private val livePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        private val activePoints = mutableListOf<StrokePoint>()
        private val activePath = Path()
        private var activeMaxLocalX = 0f
        private var trackingPointerId = -1
        private var lastStylusSeenMs = 0L

        private fun currentNibScale(): Float = if (fineNibMode) 0.65f else 1.0f

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            canvas.drawColor(0xFF0F172A.toInt())

            // Ruled baseline guides
            canvas.drawLine(0f, h * 0.28f, w, h * 0.28f, guidePaint)
            canvas.drawLine(0f, h * 0.74f, w, h * 0.74f, guidePaint)

            // Right auto-advance trigger zone (72% -> 100%)
            val advX = w * 0.72f
            canvas.drawRect(advX, 0f, w, h, advanceZonePaint)
            canvas.drawLine(advX, 0f, advX, h, advanceLinePaint)

            // Render existing canvas strokes clipped & magnified into the strip
            if (targetRect.width() > 1f && targetRect.height() > 1f) {
                canvas.save()
                val sx = w / targetRect.width()
                val sy = h / targetRect.height()
                canvas.scale(sx, sy)
                canvas.translate(-targetRect.left, -targetRect.top)
                canvasView.renderStrokesToCanvas(canvas, canvasView.getStrokesSnapshot())
                canvas.restore()
            }

            // Render live stroke in exact 1:1 visual parity with magnified committed width
            if (activePoints.isNotEmpty()) {
                livePaint.color = canvasView.activeColor
                val nib = currentNibScale()
                livePaint.strokeWidth = (canvasView.baseStrokeWidth * nib).coerceIn(1.5f, 11f)
                livePaint.alpha = (canvasView.activeOpacity * 255f).toInt().coerceIn(40, 255)
                canvas.drawPath(activePath, livePaint)
            }
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            if (width <= 0 || height <= 0) return false
            val action = ev.actionMasked
            val toolType = ev.getToolType(ev.actionIndex)

            if (toolType == MotionEvent.TOOL_TYPE_STYLUS) {
                lastStylusSeenMs = System.currentTimeMillis()
            } else if (toolType == MotionEvent.TOOL_TYPE_FINGER && (System.currentTimeMillis() - lastStylusSeenMs) < 3000L) {
                // Automatic S Pen palm rejection inside Zoom-Box
                return true
            }

            when (action) {
                MotionEvent.ACTION_DOWN -> {
                    cancelPendingAdvance()
                    trackingPointerId = ev.getPointerId(0)
                    activePoints.clear()
                    activePath.reset()
                    activeMaxLocalX = ev.x
                    val p = toCanvasPoint(ev.x, ev.y, ev.pressure, ev.eventTime)
                    activePoints.add(p)
                    activePath.moveTo(ev.x, ev.y)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val ptrIdx = ev.findPointerIndex(trackingPointerId)
                    if (ptrIdx < 0) return true
                    val hist = ev.historySize
                    for (hIdx in 0 until hist) {
                        val hx = ev.getHistoricalX(ptrIdx, hIdx)
                        val hy = ev.getHistoricalY(ptrIdx, hIdx)
                        val hp = ev.getHistoricalPressure(ptrIdx, hIdx)
                        val ht = ev.getHistoricalEventTime(hIdx)
                        activeMaxLocalX = max(activeMaxLocalX, hx)
                        activePoints.add(toCanvasPoint(hx, hy, hp, ht))
                        activePath.lineTo(hx, hy)
                    }
                    val cx = ev.getX(ptrIdx)
                    val cy = ev.getY(ptrIdx)
                    activeMaxLocalX = max(activeMaxLocalX, cx)
                    activePoints.add(toCanvasPoint(cx, cy, ev.getPressure(ptrIdx), ev.eventTime))
                    activePath.lineTo(cx, cy)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    trackingPointerId = -1
                    val canceled = (action == MotionEvent.ACTION_CANCEL)
                    if (!canceled && activePoints.isNotEmpty()) {
                        val brush = if (canvasView.activeBrush == BrushType.FOUNTAIN) BrushType.FOUNTAIN else BrushType.PEN
                        val nib = currentNibScale()
                        // CRITICAL FIX: Divide by zoomFactor so magnified rendering is 1:1 and main-canvas writing is razor-sharp!
                        val committedWidth = (canvasView.baseStrokeWidth / zoomFactor * nib).coerceIn(0.85f, 5.2f)
                        val stroke = InkStroke(
                            brush = brush,
                            color = canvasView.activeColor,
                            baseWidth = committedWidth,
                            opacity = canvasView.activeOpacity,
                            points = activePoints.toList()
                        )
                        canvasView.commitExternalStroke(stroke)
                        val shouldAdvance = activeMaxLocalX >= width * 0.72f
                        activePoints.clear()
                        activePath.reset()
                        invalidate()
                        if (shouldAdvance && autoAdvanceEnabled) {
                            scheduleAutoAdvance()
                        }
                    } else {
                        activePoints.clear()
                        activePath.reset()
                        invalidate()
                    }
                    return true
                }
            }
            return super.onTouchEvent(ev)
        }

        private fun toCanvasPoint(lx: Float, ly: Float, pressure: Float, timeMs: Long): StrokePoint {
            val nx = min(1f, max(0f, lx / width.toFloat()))
            val ny = min(1f, max(0f, ly / height.toFloat()))
            val cx = targetRect.left + nx * targetRect.width()
            val cy = targetRect.top + ny * targetRect.height()
            return StrokePoint(cx, cy, pressure.coerceIn(0.25f, 1.0f), timeMs * 1_000_000L)
        }
    }
}


/**
 * Samsung Notes-style draggable & bottom-right corner-resizable Target Frame overlay.
 */
class ZoomTargetBoxView(
    context: Context,
    private val getBounds: () -> RectF,
    private val getMaxCanvas: () -> Pair<Float, Float>,
    private val onRectMovedOrResized: (RectF) -> Unit
) : View(context) {

    private val dp = context.resources.displayMetrics.density
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x1638BDF8
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xDD38BDF8.toInt()
        strokeWidth = 2f * dp
        style = Paint.Style.STROKE
    }
    private val gripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF38BDF8.toInt()
        style = Paint.Style.FILL
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFBAE6FD.toInt()
        textSize = 9.5f * dp
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    private var dragMode = 0
    private var startRawX = 0f
    private var startRawY = 0f
    private val startRect = RectF()

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 4f || h <= 4f) return
        val r = 8f * dp
        canvas.drawRoundRect(1f * dp, 1f * dp, w - 1f * dp, h - 1f * dp, r, r, fillPaint)
        canvas.drawRoundRect(1f * dp, 1f * dp, w - 1f * dp, h - 1f * dp, r, r, borderPaint)
        canvas.drawText("DRAG", 6f * dp, 12f * dp, labelPaint)
        val gripSize = 14f * dp
        canvas.drawCircle(w - gripSize * 0.65f, h - gripSize * 0.65f, 5.5f * dp, gripPaint)
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        val gripHit = 28f * dp
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startRawX = ev.rawX
                startRawY = ev.rawY
                startRect.set(getBounds())
                dragMode = if (ev.x >= width - gripHit && ev.y >= height - gripHit) 2 else 1
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragMode == 0) return false
                val dx = ev.rawX - startRawX
                val dy = ev.rawY - startRawY
                val (maxW, maxH) = getMaxCanvas()
                val bottomLimit = (maxH - 195f * dp).coerceAtLeast(160f * dp)
                val next = RectF(startRect)
                if (dragMode == 1) {
                    val nl = (startRect.left + dx).coerceIn(8f, (maxW - startRect.width() - 8f).coerceAtLeast(8f))
                    val nt = (startRect.top + dy).coerceIn(36f, (bottomLimit - startRect.height()).coerceAtLeast(36f))
                    next.offsetTo(nl, nt)
                } else {
                    val minW = 100f * dp
                    val minH = 38f * dp
                    val nw = (startRect.width() + dx).coerceIn(minW, (maxW - startRect.left - 8f).coerceAtLeast(minW))
                    val nh = (startRect.height() + dy).coerceIn(minH, (bottomLimit - startRect.top).coerceAtLeast(minH))
                    next.set(startRect.left, startRect.top, startRect.left + nw, startRect.top + nh)
                }
                onRectMovedOrResized(next)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragMode = 0
                return true
            }
        }
        return super.onTouchEvent(ev)
    }
}
