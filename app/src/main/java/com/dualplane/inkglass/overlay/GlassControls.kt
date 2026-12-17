package com.dualplane.inkglass.overlay

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import com.dualplane.inkglass.ink.BrushType
import com.dualplane.inkglass.ink.LiquidInkBuilder
import com.dualplane.inkglass.ink.StrokePoint
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Unified Obsidian Glass design token system for InkGlass v8.0.0.
 * OLED dark slate surfaces, 1dp specular hairline borders, restrained cobalt-ice accents,
 * and smooth 120Hz tactile press feedback.
 */
object ObsidianGlass {
    const val BG_DEEP = 0xFF0B0D12.toInt()
    const val BG_SURFACE = 0xFF131720.toInt()
    const val BG_ELEVATED = 0xFF1B212E.toInt()
    const val BG_GLASS_PANEL = 0xF50B0D12.toInt()
    const val BG_GLASS_DOCK = 0xF00B0D12.toInt()

    const val BORDER_SUBTLE = 0x24FFFFFF
    const val BORDER_SPECULAR = 0x44FFFFFF

    const val ACCENT_ICE = 0xFF38BDF8.toInt()
    const val ACCENT_ICE_DEEP = 0xFF0EA5E9.toInt()
    const val SEMANTIC_EMERALD = 0xFF34D399.toInt()
    const val SEMANTIC_AMBER = 0xFFF59E0B.toInt()
    const val SEMANTIC_CORAL = 0xFFF43F5E.toInt()

    const val TEXT_PRIMARY = 0xFFF8FAFC.toInt()
    const val TEXT_SECONDARY = 0xFFCBD5E1.toInt()
    const val TEXT_MUTED = 0xFF94A3B8.toInt()

    fun surface(
        dp: Float,
        fill: Int = BG_SURFACE,
        border: Int = BORDER_SUBTLE,
        radiusDp: Float = 16f,
        strokeDp: Float = 1f
    ): GradientDrawable = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = radiusDp * dp
        if (strokeDp > 0f) {
            setStroke((strokeDp * dp).roundToInt().coerceAtLeast(1), border)
        }
    }

    fun attachTactilePress(view: View, ripple: Int = 0x2638BDF8, radiusDp: Float = 14f) {
        val dp = view.resources.displayMetrics.density
        val mask = GradientDrawable().apply {
            cornerRadius = radiusDp * dp
            setColor(Color.WHITE)
        }
        view.foreground = RippleDrawable(ColorStateList.valueOf(ripple), null, mask)
        view.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN ->
                    v.animate().scaleX(0.965f).scaleY(0.965f).setDuration(65).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setDuration(110).start()
            }
            false
        }
    }
}

/**
 * Unmistakable 1-tap Primary Dock Mode Pill (InkGlass v8.0.0):
 * - DRAW (Emerald): Finger + S Pen draw on screen
 * - SCROLL (Amber): Finger scrolls & taps underlying apps freely
 * - S PEN (Ice): Simultaneous S Pen writing + Finger scrolling active
 */
class ScrollDrawPillView(context: Context) : View(context) {

    enum class Mode(val label: String, val color: Int) {
        DRAW("DRAW", ObsidianGlass.SEMANTIC_EMERALD),
        SCROLL("SCROLL", ObsidianGlass.SEMANTIC_AMBER),
        SPEN_SPLIT("S PEN", ObsidianGlass.ACCENT_ICE)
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
    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ObsidianGlass.BG_SURFACE
    }
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.15f * dp
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 10.2f * dp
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

        rect.set(1f * dp, 1f * dp, w - 1f * dp, h - 1f * dp)
        canvas.drawRoundRect(rect, r, r, basePaint)

        bgPaint.color = Color.argb(34, Color.red(col), Color.green(col), Color.blue(col))
        strokePaint.color = Color.argb(145, Color.red(col), Color.green(col), Color.blue(col))
        canvas.drawRoundRect(rect, r, r, bgPaint)
        canvas.drawRoundRect(rect, r, r, strokePaint)

        dotPaint.color = col
        val dotX = 11.5f * dp
        val cy = h * 0.5f
        canvas.drawCircle(dotX, cy, 3.1f * dp, dotPaint)

        textPaint.color = col
        val fm = textPaint.fontMetrics
        val textY = cy - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(mode.label, dotX + 6.5f * dp, textY, textPaint)
    }
}

/**
 * Tactile Obsidian-Glass continuous slider for Stroke Width & Opacity.
 */
class InkSliderView(
    context: Context,
    private val minValue: Float,
    private val maxValue: Float,
    initialValue: Float,
    var accentColor: Int = ObsidianGlass.ACCENT_ICE,
    var onValueChanged: ((Float) -> Unit)? = null
) : View(context) {

    var value: Float = initialValue.coerceIn(minValue, maxValue)
        set(v) {
            field = v.coerceIn(minValue, maxValue)
            invalidate()
        }

    private val dp = context.resources.displayMetrics.density
    private var isDragging = false
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 3.6f * dp
        color = ObsidianGlass.BORDER_SUBTLE
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 3.6f * dp
    }
    private val thumbFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ObsidianGlass.TEXT_PRIMARY
    }
    private val thumbRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * dp
    }
    private var lastTickBucket = -1

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast((140 * dp).toInt())
        setMeasuredDimension(w, (28 * dp).toInt())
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

        val thumbR = (if (isDragging) 8.2f else 6.8f) * dp
        thumbRingPaint.color = accentColor
        canvas.drawCircle(thumbX, cy, thumbR, thumbFillPaint)
        canvas.drawCircle(thumbX, cy, thumbR, thumbRingPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                isDragging = true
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
                isDragging = false
                lastTickBucket = -1
                invalidate()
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
    var previewColor: Int = ObsidianGlass.ACCENT_ICE
    var previewWidth: Float = 7.5f
    var previewOpacity: Float = 1.0f

    private val dp = context.resources.displayMetrics.density
    private val bgRect = RectF()
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ObsidianGlass.BG_DEEP
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * dp
        color = ObsidianGlass.BORDER_SUBTLE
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
        setMeasuredDimension(w, (40 * dp).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val inset = 0.5f * dp
        bgRect.set(inset, inset, w - inset, h - inset)
        canvas.drawRoundRect(bgRect, 12f * dp, 12f * dp, bgPaint)
        canvas.drawRoundRect(bgRect, 12f * dp, 12f * dp, borderPaint)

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
