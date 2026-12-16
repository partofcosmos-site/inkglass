package com.dualplane.inkglass.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import com.dualplane.inkglass.ink.BrushType
import com.dualplane.inkglass.ink.LiquidInkBuilder
import com.dualplane.inkglass.ink.StrokePoint
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Unmistakable 1-tap Primary Dock Mode Pill (InkGlass v3.0.0):
 * - DRAW (Emerald): Finger + S Pen draw on screen
 * - SCROLL (Amber): Finger scrolls & taps underlying apps freely
 * - S PEN (Cyan): Simultaneous S Pen writing + Finger scrolling active!
 */
class ScrollDrawPillView(context: Context) : View(context) {

    enum class Mode(val label: String, val color: Int) {
        DRAW("DRAW", 0xFF34D399.toInt()),
        SCROLL("SCROLL", 0xFFFACC15.toInt()),
        SPEN_SPLIT("S PEN", 0xFF38BDF8.toInt())
    }

    var mode: Mode = Mode.DRAW
        set(value) {
            if (field != value) {
                field = value
                animate().scaleX(0.92f).scaleY(0.92f).setDuration(60).withEndAction {
                    animate().scaleX(1f).scaleY(1f).setDuration(110).start()
                }.start()
            }
            invalidate()
        }

    private val dp = context.resources.displayMetrics.density
    private val rect = RectF()
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.35f * dp
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 10.5f * dp
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        textAlign = Paint.Align.LEFT
    }

    init {
        isClickable = true
        isFocusable = false
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension((64 * dp).toInt(), (28 * dp).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val r = h * 0.5f
        val col = mode.color

        bgPaint.color = Color.argb(42, Color.red(col), Color.green(col), Color.blue(col))
        strokePaint.color = Color.argb(185, Color.red(col), Color.green(col), Color.blue(col))
        rect.set(1f * dp, 1f * dp, w - 1f * dp, h - 1f * dp)
        canvas.drawRoundRect(rect, r, r, bgPaint)
        canvas.drawRoundRect(rect, r, r, strokePaint)

        // Glowing status dot
        dotPaint.color = col
        val dotX = 11.5f * dp
        val cy = h * 0.5f
        canvas.drawCircle(dotX, cy, 3.3f * dp, dotPaint)

        // Crisp label
        textPaint.color = col
        val fm = textPaint.fontMetrics
        val textY = cy - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(mode.label, dotX + 6.5f * dp, textY, textPaint)
    }
}

/**
 * Tactile Liquid-Glass continuous slider for Stroke Width & Opacity.
 */
class InkSliderView(
    context: Context,
    private val minValue: Float,
    private val maxValue: Float,
    initialValue: Float,
    var accentColor: Int = 0xFF38BDF8.toInt(),
    var onValueChanged: ((Float) -> Unit)? = null
) : View(context) {

    var value: Float = initialValue.coerceIn(minValue, maxValue)
        set(v) {
            field = v.coerceIn(minValue, maxValue)
            invalidate()
        }

    private val dp = context.resources.displayMetrics.density
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 4.5f * dp
        color = 0x3894A3B8
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 4.5f * dp
    }
    private val thumbFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val thumbRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.0f * dp
    }
    private var lastTickBucket = -1

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast((140 * dp).toInt())
        setMeasuredDimension(w, (26 * dp).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val pad = 11f * dp
        val cy = height * 0.5f
        val usableW = (width - 2f * pad).coerceAtLeast(1f)
        val frac = ((value - minValue) / (maxValue - minValue)).coerceIn(0f, 1f)
        val thumbX = pad + frac * usableW

        canvas.drawLine(pad, cy, width - pad, cy, trackPaint)
        fillPaint.color = accentColor
        canvas.drawLine(pad, cy, thumbX, cy, fillPaint)

        thumbRingPaint.color = accentColor
        canvas.drawCircle(thumbX, cy, 7.2f * dp, thumbFillPaint)
        canvas.drawCircle(thumbX, cy, 7.2f * dp, thumbRingPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val pad = 11f * dp
                val usableW = (width - 2f * pad).coerceAtLeast(1f)
                val frac = ((event.x - pad) / usableW).coerceIn(0f, 1f)
                val next = minValue + frac * (maxValue - minValue)
                value = next
                val bucket = (frac * 10f).roundToInt()
                if (bucket != lastTickBucket) {
                    lastTickBucket = bucket
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
                onValueChanged?.invoke(value)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                lastTickBucket = -1
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}

/**
 * Live S-curve stroke preview inside the Style Popover showing exact brush, color, width, and opacity.
 */
class LiveStrokePreviewView(context: Context) : View(context) {

    var previewBrush: BrushType = BrushType.PEN
    var previewColor: Int = 0xFF38BDF8.toInt()
    var previewWidth: Float = 7.5f
    var previewOpacity: Float = 1.0f

    private val dp = context.resources.displayMetrics.density
    private val bgRect = RectF()
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x441E293B
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val previewPath = Path()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast((160 * dp).toInt())
        setMeasuredDimension(w, (38 * dp).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        bgRect.set(0f, 0f, w, h)
        canvas.drawRoundRect(bgRect, 10f * dp, 10f * dp, bgPaint)

        val padX = 18f * dp
        val cy = h * 0.5f
        val amp = h * 0.22f
        val col = previewColor or (0xFF shl 24)
        val alphaInt = ((if (previewBrush == BrushType.HIGHLIGHTER) previewOpacity * 0.45f else previewOpacity) * 255f)
            .toInt().coerceIn(25, 255)
        val drawColor = Color.argb(alphaInt, Color.red(col), Color.green(col), Color.blue(col))

        if (previewBrush == BrushType.ARROW) {
            strokePaint.color = drawColor
            strokePaint.strokeWidth = (previewWidth * 0.7f).coerceIn(2f, 14f)
            val x1 = padX
            val x2 = w - padX
            canvas.drawLine(x1, cy, x2, cy, strokePaint)
            canvas.drawLine(x2, cy, x2 - 12f * dp, cy - 6.5f * dp, strokePaint)
            canvas.drawLine(x2, cy, x2 - 12f * dp, cy + 6.5f * dp, strokePaint)
            return
        }

        if (previewBrush == BrushType.HIGHLIGHTER) {
            strokePaint.color = drawColor
            strokePaint.strokeCap = Paint.Cap.SQUARE
            strokePaint.strokeWidth = (previewWidth * 1.4f).coerceIn(6f, h * 0.62f)
            canvas.drawLine(padX, cy, w - padX, cy, strokePaint)
            strokePaint.strokeCap = Paint.Cap.ROUND
            return
        }

        val pts = ArrayList<StrokePoint>(18)
        for (i in 0..17) {
            val u = i / 17f
            val x = padX + u * (w - 2f * padX)
            val y = cy + (sin(u * Math.PI * 2.0) * amp).toFloat()
            val p = 0.45f + 0.55f * sin(u * Math.PI).toFloat()
            pts.add(StrokePoint(x, y, p, i * 1_000_000L))
        }
        LiquidInkBuilder.buildRibbonPath(
            points = pts,
            baseWidth = previewWidth.coerceIn(2f, 22f),
            isFountain = (previewBrush == BrushType.FOUNTAIN),
            outPath = previewPath
        )
        fillPaint.color = drawColor
        canvas.drawPath(previewPath, fillPaint)
    }
}
