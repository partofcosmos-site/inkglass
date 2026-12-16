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
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.dualplane.inkglass.ink.BrushType
import com.dualplane.inkglass.ink.InkCanvasView
import com.dualplane.inkglass.ink.InkStroke
import com.dualplane.inkglass.ink.StrokePoint
import kotlin.math.max
import kotlin.math.min

/**
 * InkGlass v6.0.0 — Mobile STEM Auto-Advancing Zoom-Box Magnifier Strip.
 *
 * Maps a magnified writing strip (3.0x) to a compact target box on the main canvas so
 * finger-writing dense math/physics equations on a 6.7" phone looks crisp and effortless.
 * Auto-advances smoothly when a stroke ends past 72% width, preserving 25% left anchor.
 */
class ZoomBoxStripView(
    context: Context,
    private val canvasView: InkCanvasView,
    private val onTargetChanged: (RectF?) -> Unit,
    private val onClose: () -> Unit
) : LinearLayout(context) {

    private val dp = context.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private val zoomFactor = 3.0f

    val targetRect = RectF(48f, 220f, 360f, 340f)
    private var leftMarginX = 48f
    private var autoAdvanceRunnable: Runnable? = null

    private val writeSurface: MagnifierWriteSurface

    init {
        orientation = VERTICAL
        background = GradientDrawable().apply {
            setColor(0xF20B1220.toInt())
            cornerRadii = floatArrayOf(18 * dp, 18 * dp, 18 * dp, 18 * dp, 0f, 0f, 0f, 0f)
            setStroke((1.2f * dp).toInt(), 0x8838BDF8.toInt())
        }
        elevation = 16 * dp

        // Header controls row
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((12 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt(), (4 * dp).toInt())
        }

        header.addView(TextView(context).apply {
            text = "STEM ZOOM 3×"
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(0xFF38BDF8.toInt())
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        })

        fun addControlBtn(label: String, bg: Int = 0x24FFFFFF, textColor: Int = Color.WHITE, onClick: () -> Unit) {
            header.addView(TextView(context).apply {
                text = label
                textSize = 11.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(textColor)
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    setColor(bg)
                    cornerRadius = 8 * dp
                }
                setPadding((9 * dp).toInt(), (4 * dp).toInt(), (9 * dp).toInt(), (4 * dp).toInt())
                layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    marginStart = (5 * dp).toInt()
                }
                setOnClickListener {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    onClick()
                }
            })
        }

        addControlBtn("←") { shiftTarget(-targetRect.width() * 0.55f, 0f) }
        addControlBtn("→") { shiftTarget(targetRect.width() * 0.55f, 0f) }
        addControlBtn("↑") { shiftTarget(0f, -targetRect.height() * 0.8f) }
        addControlBtn("↓") { shiftTarget(0f, targetRect.height() * 0.8f) }
        addControlBtn("↵ Line", bg = 0x3338BDF8, textColor = 0xFF7DD3FC.toInt()) { carriageReturn() }
        addControlBtn("✕", bg = 0x33FB7185, textColor = 0xFFFDA4AF.toInt()) {
            cancelPendingAdvance()
            onTargetChanged(null)
            onClose()
        }

        addView(header)

        writeSurface = MagnifierWriteSurface(context)
        addView(writeSurface, LayoutParams(LayoutParams.MATCH_PARENT, (144 * dp).toInt()))
    }

    fun initializeForCanvas(canvasW: Int, canvasH: Int) {
        if (canvasW <= 0 || canvasH <= 0) return
        val stripW = (canvasW * 0.92f).coerceAtLeast(300f)
        val boxW = (stripW / zoomFactor).coerceIn(180f, canvasW * 0.55f)
        val boxH = ((144 * dp) / zoomFactor).coerceIn(48f, canvasH * 0.22f)
        leftMarginX = (canvasW * 0.06f).coerceAtLeast(16f)
        val startY = (canvasH * 0.24f).coerceAtLeast(96f)
        targetRect.set(leftMarginX, startY, leftMarginX + boxW, startY + boxH)
        notifyTarget()
    }

    fun moveTargetTo(centerX: Float, centerY: Float) {
        val w = targetRect.width()
        val h = targetRect.height()
        val cw = max(canvasView.width.toFloat(), w + 16f)
        val ch = max(canvasView.height.toFloat(), h + 16f)
        val left = (centerX - w / 2f).coerceIn(8f, cw - w - 8f)
        val top = (centerY - h / 2f).coerceIn(24f, ch - h - 180 * dp)
        targetRect.set(left, top, left + w, top + h)
        leftMarginX = left
        notifyTarget()
    }

    fun shiftTarget(dx: Float, dy: Float) {
        cancelPendingAdvance()
        val w = targetRect.width()
        val h = targetRect.height()
        val cw = max(canvasView.width.toFloat(), w + 16f)
        val ch = max(canvasView.height.toFloat(), h + 16f)
        val newLeft = (targetRect.left + dx).coerceIn(8f, max(8f, cw - w - 8f))
        val newTop = (targetRect.top + dy).coerceIn(24f, max(24f, ch - h - 180 * dp))
        targetRect.set(newLeft, newTop, newLeft + w, newTop + h)
        notifyTarget()
    }

    fun carriageReturn() {
        cancelPendingAdvance()
        val w = targetRect.width()
        val h = targetRect.height()
        val ch = max(canvasView.height.toFloat(), h + 16f)
        val nextTop = (targetRect.top + h * 1.12f).coerceAtMost(max(24f, ch - h - 180 * dp))
        targetRect.set(leftMarginX, nextTop, leftMarginX + w, nextTop + h)
        notifyTarget()
    }

    fun autoAdvance() {
        val w = targetRect.width()
        val cw = max(canvasView.width.toFloat(), w + 16f)
        val step = w * 0.55f
        if (targetRect.right + step <= cw - 8f) {
            shiftTarget(step, 0f)
        } else {
            carriageReturn()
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

    private fun notifyTarget() {
        onTargetChanged(RectF(targetRect))
        writeSurface.invalidate()
    }

    private inner class MagnifierWriteSurface(context: Context) : View(context) {
        private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x2294A3B8
            strokeWidth = 1f * dp
            pathEffect = DashPathEffect(floatArrayOf(6 * dp, 6 * dp), 0f)
        }
        private val advanceZonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x1638BDF8
            style = Paint.Style.FILL
        }
        private val anchorZonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x12FFFFFF
            style = Paint.Style.FILL
        }
        private val livePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val livePath = Path()
        private val activePts = ArrayList<StrokePoint>(128)
        private var maxLocalX = 0f

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            // Subtle anchor zone (left 25%) and auto-advance trigger zone (right 28%)
            canvas.drawRect(0f, 0f, w * 0.25f, h, anchorZonePaint)
            canvas.drawRect(w * 0.72f, 0f, w, h, advanceZonePaint)

            // Math baseline guides
            canvas.drawLine(0f, h * 0.35f, w, h * 0.35f, guidePaint)
            canvas.drawLine(0f, h * 0.72f, w, h * 0.72f, guidePaint)

            // Render existing canvas strokes inside targetRect at magnified scale
            val sx = w / targetRect.width().coerceAtLeast(1f)
            val sy = h / targetRect.height().coerceAtLeast(1f)
            canvas.save()
            canvas.scale(sx, sy)
            canvas.translate(-targetRect.left, -targetRect.top)
            canvasView.renderStrokesToCanvas(canvas, canvasView.getStrokesSnapshot())
            canvas.restore()

            // Render active in-progress stroke
            if (activePts.isNotEmpty()) {
                livePaint.color = canvasView.activeColor
                livePaint.alpha = (canvasView.activeOpacity * 255f).toInt().coerceIn(40, 255)
                livePaint.strokeWidth = (canvasView.baseStrokeWidth * 1.6f).coerceAtLeast(3.5f)
                canvas.drawPath(livePath, livePaint)
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val w = width.toFloat().coerceAtLeast(1f)
            val h = height.toFloat().coerceAtLeast(1f)
            val sx = targetRect.width() / w
            val sy = targetRect.height() / h

            fun toCanvasPoint(lx: Float, ly: Float, pressure: Float, timeMs: Long): StrokePoint {
                val cx = targetRect.left + lx * sx
                val cy = targetRect.top + ly * sy
                return StrokePoint(cx, cy, pressure.coerceIn(0.25f, 1.0f), timeMs * 1_000_000L)
            }

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelPendingAdvance()
                    activePts.clear()
                    livePath.reset()
                    maxLocalX = event.x
                    livePath.moveTo(event.x, event.y)
                    activePts.add(toCanvasPoint(event.x, event.y, event.pressure, event.eventTime))
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    for (i in 0 until event.historySize) {
                        val hx = event.getHistoricalX(i)
                        val hy = event.getHistoricalY(i)
                        maxLocalX = max(maxLocalX, hx)
                        livePath.lineTo(hx, hy)
                        activePts.add(toCanvasPoint(hx, hy, event.getHistoricalPressure(i), event.getHistoricalEventTime(i)))
                    }
                    maxLocalX = max(maxLocalX, event.x)
                    livePath.lineTo(event.x, event.y)
                    activePts.add(toCanvasPoint(event.x, event.y, event.pressure, event.eventTime))
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val canceled = event.actionMasked == MotionEvent.ACTION_CANCEL
                    if (!canceled && activePts.isNotEmpty()) {
                        val stroke = InkStroke(
                            brush = if (canvasView.activeBrush == BrushType.FOUNTAIN) BrushType.FOUNTAIN else BrushType.PEN,
                            color = canvasView.activeColor,
                            baseWidth = (canvasView.baseStrokeWidth * 0.62f).coerceAtLeast(2.2f),
                            opacity = canvasView.activeOpacity,
                            points = activePts.toList()
                        )
                        canvasView.commitExternalStroke(stroke)
                        if (maxLocalX >= w * 0.72f) {
                            scheduleAutoAdvance()
                        }
                    }
                    activePts.clear()
                    livePath.reset()
                    invalidate()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }
}
