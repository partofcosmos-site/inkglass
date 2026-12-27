package com.dualplane.inkglass.overlay

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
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
    // InkGlass v14.0.0 — Neutral Matte Graphite Ramp (zero blue-slate tint, zero neon slop)
    const val BG_DEEP = 0xFF0D0D0F.toInt()
    const val BG_SURFACE = 0xFF141417.toInt()
    const val BG_ELEVATED = 0xFF1C1C20.toInt()
    const val BG_GLASS_PANEL = 0xF5111114.toInt()
    const val BG_GLASS_DOCK = 0xF2111114.toInt()

    const val BORDER_SUBTLE = 0x18FFFFFF
    const val BORDER_SPECULAR = 0x2AFFFFFF

    const val ACCENT_ICE = 0xFFF4F4F5.toInt()
    const val ACCENT_ICE_DEEP = 0xFFD4D4D8.toInt()
    const val SEMANTIC_EMERALD = 0xFF22C55E.toInt()
    const val SEMANTIC_AMBER = 0xFFEAB308.toInt()
    const val SEMANTIC_CORAL = 0xFFEF4444.toInt()

    const val TEXT_PRIMARY = 0xFFF4F4F5.toInt()
    const val TEXT_SECONDARY = 0xFFA1A1AA.toInt()
    const val TEXT_MUTED = 0xFF71717A.toInt()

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

    fun attachTactilePress(view: View, ripple: Int = 0x1FFFFFFF, radiusDp: Float = 14f) {
        val dp = view.resources.displayMetrics.density
        val mask = GradientDrawable().apply {
            cornerRadius = radiusDp * dp
            setColor(Color.WHITE)
        }
        view.foreground = RippleDrawable(ColorStateList.valueOf(ripple), null, mask)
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
        DRAW("Draw", ObsidianGlass.SEMANTIC_EMERALD),
        SCROLL("Scroll", ObsidianGlass.SEMANTIC_AMBER),
        SPEN_SPLIT("S Pen", ObsidianGlass.ACCENT_ICE),
        STANDBY("Standby", ObsidianGlass.SEMANTIC_AMBER)
    }

    var mode: Mode = Mode.DRAW
        set(value) {
            if (field != value) {
                field = value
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

    var uiScale: Float = 1.0f
        set(value) {
            val clamped = value.coerceIn(0.75f, 1.40f)
            if (field != clamped) {
                field = clamped
                textPaint.textSize = 10.2f * dp * clamped
                requestLayout()
                invalidate()
            }
        }

    init {
        isClickable = true
        isFocusable = false
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val minW = if (mode == Mode.STANDBY) 74f else 64f
        setMeasuredDimension((minW * dp * uiScale).roundToInt(), (28f * dp * uiScale).roundToInt())
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val r = h * 0.5f
        val col = mode.color
        val s = uiScale

        rect.set(1f * dp, 1f * dp, w - 1f * dp, h - 1f * dp)
        canvas.drawRoundRect(rect, r, r, basePaint)

        bgPaint.color = Color.argb(34, Color.red(col), Color.green(col), Color.blue(col))
        strokePaint.color = Color.argb(145, Color.red(col), Color.green(col), Color.blue(col))
        canvas.drawRoundRect(rect, r, r, bgPaint)
        canvas.drawRoundRect(rect, r, r, strokePaint)

        dotPaint.color = col
        val dotX = 11.5f * dp * s
        val cy = h * 0.5f
        canvas.drawCircle(dotX, cy, 3.1f * dp * s, dotPaint)

        textPaint.color = col
        val fm = textPaint.fontMetrics
        val textY = cy - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(mode.label, dotX + 6.5f * dp * s, textY, textPaint)
    }
}

/**
 * Zero-footprint Split-Bezel Edge Handle (InkGlass v11.1.0):
 * Flush against the left/right screen edge (22dp x 84dp ? virtually zero screen footprint).
 * - Top zone (42%): crisp inward chevron ? 1-tap expands full dock bar
 * - Bottom zone (58%): glowing mode rail + vector Pen / Scroll / S-Pen icon ? 1-tap toggles
 *   DRAW <-> SCROLL instantaneously WITHOUT expanding the full dock!
 * - Registers systemGestureExclusionRects on API 29+ so Android back-swipe never steals touches.
 */
class EdgePeekHandleView(context: Context) : View(context) {

    enum class PressedZone { NONE, EXPAND, TOGGLE, ERASER, UNDO }

    var mode: ScrollDrawPillView.Mode = ScrollDrawPillView.Mode.DRAW
        set(value) {
            if (field != value) {
                field = value
                animate().scaleX(0.92f).scaleY(0.96f).setDuration(55).withEndAction {
                    animate().scaleX(1f).scaleY(1f).setDuration(105).start()
                }.start()
            }
            updateAccessibilityDesc()
            invalidate()
        }

    var inkColor: Int = ObsidianGlass.ACCENT_ICE
        set(value) {
            field = value
            invalidate()
        }

    var eraserActive: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var canUndo: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var snappedRight: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var pressedZone: PressedZone = PressedZone.NONE
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private val dp = context.resources.displayMetrics.density
    private val pillPath = Path()
    private val iconPath = Path()
    private val rectF = RectF()
    private val exclusionRect = Rect()

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xF00B0D12.toInt()
    }
    private val zoneWashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val pressWashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x2EFFFFFF
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.15f * dp
    }
    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.85f * dp
        color = 0x2EFFFFFF
    }
    private val railPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2.8f * dp
    }
    private val chevronPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 1.7f * dp
        color = ObsidianGlass.TEXT_SECONDARY
    }
    private val iconStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 1.65f * dp
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    init {
        isClickable = true
        isFocusable = false
        updateAccessibilityDesc()
    }

    fun zoneForY(localY: Float): PressedZone {
        val h = height.toFloat().coerceAtLeast(1f)
        val frac = localY / h
        return when {
            frac < SLOT_1_END -> PressedZone.EXPAND
            frac < SLOT_2_END -> PressedZone.TOGGLE
            frac < SLOT_3_END -> PressedZone.ERASER
            else -> PressedZone.UNDO
        }
    }

    fun isPointInToggleZone(localY: Float): Boolean = zoneForY(localY) == PressedZone.TOGGLE

    private fun updateAccessibilityDesc() {
        contentDescription = "InkGlass quick sidebar (${mode.label}). 4 buttons: Expand dock, Draw/Scroll toggle, Eraser toggle, Undo."
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension((WIDTH_DP * dp).roundToInt(), (HEIGHT_DP * dp).roundToInt())
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        applySystemGestureExclusion()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        applySystemGestureExclusion()
    }

    private fun applySystemGestureExclusion() {
        if (Build.VERSION.SDK_INT >= 29 && width > 0 && height > 0) {
            exclusionRect.set(0, 0, width, height)
            runCatching { systemGestureExclusionRects = listOf(exclusionRect) }
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 1f || h <= 1f) return

        val y1 = h * SLOT_1_END
        val y2 = h * SLOT_2_END
        val y3 = h * SLOT_3_END
        val r = 12f * dp
        val radii = if (snappedRight) {
            floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r)
        } else {
            floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f)
        }

        val modeCol = mode.color
        val activeBorderCol = if (eraserActive && (mode == ScrollDrawPillView.Mode.DRAW || mode == ScrollDrawPillView.Mode.SPEN_SPLIT)) {
            ObsidianGlass.SEMANTIC_CORAL
        } else {
            modeCol
        }

        val halfStroke = 0.6f * dp
        rectF.set(
            if (snappedRight) halfStroke else -halfStroke,
            halfStroke,
            if (snappedRight) w + halfStroke else w - halfStroke,
            h - halfStroke
        )
        pillPath.reset()
        pillPath.addRoundRect(rectF, radii, Path.Direction.CW)
        canvas.drawPath(pillPath, bgPaint)

        val save = canvas.save()
        canvas.clipPath(pillPath)

        // Subtle active glow wash on the active slot (Slot 2 for Draw/Scroll, Slot 3 for Eraser)
        if (eraserActive && (mode == ScrollDrawPillView.Mode.DRAW || mode == ScrollDrawPillView.Mode.SPEN_SPLIT)) {
            zoneWashPaint.color = Color.argb(48, Color.red(ObsidianGlass.SEMANTIC_CORAL), Color.green(ObsidianGlass.SEMANTIC_CORAL), Color.blue(ObsidianGlass.SEMANTIC_CORAL))
            canvas.drawRect(0f, y2, w, y3, zoneWashPaint)
        } else {
            zoneWashPaint.color = Color.argb(38, Color.red(modeCol), Color.green(modeCol), Color.blue(modeCol))
            canvas.drawRect(0f, y1, w, y2, zoneWashPaint)
        }

        // Tactile press highlight per slot
        when (pressedZone) {
            PressedZone.EXPAND -> canvas.drawRect(0f, 0f, w, y1, pressWashPaint)
            PressedZone.TOGGLE -> canvas.drawRect(0f, y1, w, y2, pressWashPaint)
            PressedZone.ERASER -> canvas.drawRect(0f, y2, w, y3, pressWashPaint)
            PressedZone.UNDO -> canvas.drawRect(0f, y3, w, h, pressWashPaint)
            PressedZone.NONE -> Unit
        }

        // Crisp hairline dividers between the 4 visible buttons
        canvas.drawLine(4f * dp, y1, w - 4f * dp, y1, dividerPaint)
        canvas.drawLine(4f * dp, y2, w - 4f * dp, y2, dividerPaint)
        canvas.drawLine(4f * dp, y3, w - 4f * dp, y3, dividerPaint)

        // Active accent rail on inner edge of the active slot
        val railX = if (snappedRight) 2.2f * dp else w - 2.2f * dp
        if (eraserActive && (mode == ScrollDrawPillView.Mode.DRAW || mode == ScrollDrawPillView.Mode.SPEN_SPLIT)) {
            railPaint.color = ObsidianGlass.SEMANTIC_CORAL
            canvas.drawLine(railX, y2 + 6f * dp, railX, y3 - 6f * dp, railPaint)
        } else {
            railPaint.color = modeCol
            canvas.drawLine(railX, y1 + 6f * dp, railX, y2 - 6f * dp, railPaint)
        }

        canvas.restoreToCount(save)

        borderPaint.color = Color.argb(155, Color.red(activeBorderCol), Color.green(activeBorderCol), Color.blue(activeBorderCol))
        canvas.drawPath(pillPath, borderPaint)

        val cx = w * 0.5f + (if (snappedRight) 0.9f * dp else -0.9f * dp)

        // === SLOT 1: Expand Chevron (< / >) ===
        val cy1 = y1 * 0.52f
        val chevW = 3.8f * dp
        val chevH = 4.6f * dp
        chevronPaint.color = if (pressedZone == PressedZone.EXPAND) ObsidianGlass.TEXT_PRIMARY else ObsidianGlass.TEXT_SECONDARY
        iconPath.reset()
        if (snappedRight) {
            iconPath.moveTo(cx + chevW * 0.5f, cy1 - chevH)
            iconPath.lineTo(cx - chevW * 0.5f, cy1)
            iconPath.lineTo(cx + chevW * 0.5f, cy1 + chevH)
        } else {
            iconPath.moveTo(cx - chevW * 0.5f, cy1 - chevH)
            iconPath.lineTo(cx + chevW * 0.5f, cy1)
            iconPath.lineTo(cx - chevW * 0.5f, cy1 + chevH)
        }
        canvas.drawPath(iconPath, chevronPaint)

        // === SLOT 2: DRAW / SCROLL Mode Toggle ===
        val cy2 = (y1 + y2) * 0.5f
        iconStrokePaint.color = if (eraserActive && (mode == ScrollDrawPillView.Mode.DRAW || mode == ScrollDrawPillView.Mode.SPEN_SPLIT)) ObsidianGlass.TEXT_MUTED else modeCol
        when (mode) {
            ScrollDrawPillView.Mode.DRAW -> {
                val s = 4.8f * dp
                iconPath.reset()
                iconPath.moveTo(cx - s * 0.85f, cy2 + s * 0.7f)
                iconPath.lineTo(cx - s * 0.65f, cy2 + s * 0.05f)
                iconPath.lineTo(cx + s * 0.45f, cy2 - s * 1.05f)
                iconPath.lineTo(cx + s * 0.95f, cy2 - s * 0.55f)
                iconPath.lineTo(cx - s * 0.15f, cy2 + s * 0.55f)
                iconPath.close()
                canvas.drawPath(iconPath, iconStrokePaint)

                dotPaint.color = inkColor or (0xFF shl 24)
                canvas.drawCircle(cx, cy2 + 10.5f * dp, 2.5f * dp, dotPaint)
            }
            ScrollDrawPillView.Mode.SCROLL -> {
                val halfH = 7.4f * dp
                val head = 3.2f * dp
                canvas.drawLine(cx, cy2 - halfH + 1f * dp, cx, cy2 + halfH - 1f * dp, iconStrokePaint)
                iconPath.reset()
                iconPath.moveTo(cx - head, cy2 - halfH + head + 0.5f * dp)
                iconPath.lineTo(cx, cy2 - halfH)
                iconPath.lineTo(cx + head, cy2 - halfH + head + 0.5f * dp)
                canvas.drawPath(iconPath, iconStrokePaint)
                iconPath.reset()
                iconPath.moveTo(cx - head, cy2 + halfH - head - 0.5f * dp)
                iconPath.lineTo(cx, cy2 + halfH)
                iconPath.lineTo(cx + head, cy2 + halfH - head - 0.5f * dp)
                canvas.drawPath(iconPath, iconStrokePaint)
            }
            ScrollDrawPillView.Mode.SPEN_SPLIT -> {
                val s = 4.4f * dp
                iconPath.reset()
                iconPath.moveTo(cx - s * 0.8f, cy2 + s * 0.5f)
                iconPath.lineTo(cx + s * 0.7f, cy2 - s * 1.0f)
                canvas.drawPath(iconPath, iconStrokePaint)
                dotPaint.color = modeCol
                canvas.drawCircle(cx - s * 0.85f, cy2 + s * 0.55f, 1.9f * dp, dotPaint)
                canvas.drawLine(cx - 4f * dp, cy2 + 9f * dp, cx + 4f * dp, cy2 + 9f * dp, iconStrokePaint)
            }
            ScrollDrawPillView.Mode.STANDBY -> {
                val halfH = 6.2f * dp
                val gap = 2.8f * dp
                canvas.drawLine(cx - gap, cy2 - halfH, cx - gap, cy2 + halfH, iconStrokePaint)
                canvas.drawLine(cx + gap, cy2 - halfH, cx + gap, cy2 + halfH, iconStrokePaint)
            }
        }

        // === SLOT 3: Visible 1-Tap ERASER ===
        val cy3 = (y2 + y3) * 0.5f
        val erCol = if (eraserActive && (mode == ScrollDrawPillView.Mode.DRAW || mode == ScrollDrawPillView.Mode.SPEN_SPLIT)) ObsidianGlass.SEMANTIC_CORAL else ObsidianGlass.TEXT_SECONDARY
        iconStrokePaint.color = erCol
        val es = 5.4f * dp
        iconPath.reset()
        // Tilted rubber eraser block
        iconPath.moveTo(cx - es * 0.9f, cy3 + es * 0.2f)
        iconPath.lineTo(cx + es * 0.1f, cy3 - es * 0.85f)
        iconPath.lineTo(cx + es * 0.95f, cy3 - es * 0.05f)
        iconPath.lineTo(cx + es * 0.05f, cy3 + es * 0.85f)
        iconPath.lineTo(cx - es * 0.55f, cy3 + es * 0.85f)
        iconPath.close()
        canvas.drawPath(iconPath, iconStrokePaint)
        // Baseline under eraser
        canvas.drawLine(cx - es * 0.85f, cy3 + es * 0.85f, cx + es * 0.9f, cy3 + es * 0.85f, iconStrokePaint)

        // === SLOT 4: Visible 1-Tap UNDO ===
        val cy4 = (y3 + h) * 0.5f
        iconStrokePaint.color = if (canUndo) ObsidianGlass.TEXT_PRIMARY else 0x4D94A3B8
        val ur = 4.6f * dp
        iconPath.reset()
        // Curved undo arrow pointing left
        iconPath.moveTo(cx - ur * 0.9f, cy4 - ur * 0.25f)
        iconPath.lineTo(cx + ur * 0.3f, cy4 - ur * 0.25f)
        iconPath.quadTo(cx + ur * 1.05f, cy4 - ur * 0.25f, cx + ur * 1.05f, cy4 + ur * 0.45f)
        iconPath.quadTo(cx + ur * 1.05f, cy4 + ur * 1.05f, cx + ur * 0.2f, cy4 + ur * 1.05f)
        canvas.drawPath(iconPath, iconStrokePaint)
        // Arrowhead
        iconPath.reset()
        iconPath.moveTo(cx - ur * 0.35f, cy4 - ur * 0.85f)
        iconPath.lineTo(cx - ur * 1.0f, cy4 - ur * 0.25f)
        iconPath.lineTo(cx - ur * 0.35f, cy4 + ur * 0.35f)
        canvas.drawPath(iconPath, iconStrokePaint)
    }

    companion object {
        const val WIDTH_DP = 28f
        const val HEIGHT_DP = 160f
        const val SLOT_1_END = 0.22f
        const val SLOT_2_END = 0.50f
        const val SLOT_3_END = 0.76f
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
