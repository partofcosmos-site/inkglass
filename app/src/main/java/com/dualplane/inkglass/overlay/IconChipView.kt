package com.dualplane.inkglass.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View

/**
 * Ultra-crisp custom Canvas-drawn vector icon button for the InkGlass v3.0.0 Liquid-Glass Dock.
 * Zero XML drawable/Compose bloat, pixel-sharp at any DPI, with smooth active glow halo & spring lift.
 */
class IconChipView(
    context: Context,
    var icon: IconType,
    var tintColor: Int = 0xFFE2E8F0.toInt(),
    var accentColor: Int = 0xFF38BDF8.toInt(),
    chipDp: Float = 29f
) : View(context) {

    var chipDp: Float = chipDp
        set(value) {
            val clamped = value.coerceIn(16f, 52f)
            if (field != clamped) {
                field = clamped
                requestLayout()
                invalidate()
            }
        }

    enum class IconType {
        DRAG_GRIP,
        DRAW_ACTIVE,
        PASSTHROUGH_HAND,
        PEN,
        FOUNTAIN,
        HIGHLIGHTER,
        ARROW,
        LASER,
        ERASER,
        COLOR_DOT,
        EYEDROPPER,
        UNDO,
        REDO,
        EYE_VISIBLE,
        EYE_HIDDEN,
        GLASS_PAD,
        FULL_SCREEN,
        FROSTED_BLUR,
        EXPORT_PNG,
        COMPOSITE_SHOT,
        CLEAR_TRASH,
        EXPAND_MORE,
        COLLAPSE_ORB,
        SPOTLIGHT,
        REDACT,
        CALLOUT,
        FADE_INK,
        APP_PIN,
        CUTOUT_CROP,
        LASSO,
        PASTE,
        MINIMIZE_EDGE,
        RESIZE_HANDLE,
        CLOSE_X
    }

    var isToolActive: Boolean = false
        set(value) {
            val changed = (field != value)
            field = value
            if (changed && isAttachedToWindow) {
                animate()
                    .scaleX(if (value) 1.08f else 1.0f)
                    .scaleY(if (value) 1.08f else 1.0f)
                    .translationY(if (value) -1.5f * dp else 0f)
                    .setDuration(120)
                    .start()
            } else {
                scaleX = if (value) 1.05f else 1.0f
                scaleY = if (value) 1.05f else 1.0f
            }
            invalidate()
        }

    var isToolEnabled: Boolean = true
        set(value) {
            field = value
            alpha = if (value) 1.0f else 0.34f
            invalidate()
        }

    private val dp = context.resources.displayMetrics.density

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.45f * dp
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 1.75f * dp
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val path = Path()
    private val rect = RectF()

    init {
        isClickable = true
        isFocusable = false
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val sz = (chipDp * dp).toInt()
        setMeasuredDimension(sz, sz)
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width * 0.5f
        val cy = height * 0.5f
        val r = (minOf(width, height) * 0.5f) - 1.8f * dp

        if (isToolActive) {
            bgPaint.color = Color.argb(48, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
            canvas.drawCircle(cx, cy, r, bgPaint)
            ringPaint.color = Color.argb(185, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
            canvas.drawCircle(cx, cy, r, ringPaint)
        }

        val col = if (isToolActive && icon != IconType.COLOR_DOT) accentColor else tintColor
        strokePaint.color = col
        fillPaint.color = col
        val u = (chipDp * 0.23f) * dp // proportional half-icon unit

        when (icon) {
            IconType.DRAG_GRIP -> {
                for (row in -1..1) {
                    canvas.drawCircle(cx - 2.3f * dp, cy + row * 3.8f * dp, 1.25f * dp, fillPaint)
                    canvas.drawCircle(cx + 2.3f * dp, cy + row * 3.8f * dp, 1.25f * dp, fillPaint)
                }
            }
            IconType.PEN -> {
                path.reset()
                path.moveTo(cx - u * 0.75f, cy + u * 0.85f)
                path.lineTo(cx - u * 0.5f, cy + u * 0.15f)
                path.lineTo(cx + u * 0.45f, cy - u * 0.8f)
                path.lineTo(cx + u * 0.85f, cy - u * 0.4f)
                path.lineTo(cx - u * 0.1f, cy + u * 0.55f)
                path.close()
                canvas.drawPath(path, strokePaint)
                canvas.drawLine(cx + u * 0.18f, cy - u * 0.52f, cx + u * 0.58f, cy - u * 0.12f, strokePaint)
            }
            IconType.FOUNTAIN -> {
                path.reset()
                path.moveTo(cx, cy - u * 0.9f)
                path.lineTo(cx + u * 0.58f, cy + u * 0.15f)
                path.lineTo(cx + u * 0.3f, cy + u * 0.85f)
                path.lineTo(cx - u * 0.3f, cy + u * 0.85f)
                path.lineTo(cx - u * 0.58f, cy + u * 0.15f)
                path.close()
                canvas.drawPath(path, strokePaint)
                canvas.drawLine(cx, cy - u * 0.85f, cx, cy + u * 0.05f, strokePaint)
                canvas.drawCircle(cx, cy + u * 0.1f, 1.5f * dp, fillPaint)
            }
            IconType.HIGHLIGHTER -> {
                path.reset()
                path.moveTo(cx - u * 0.45f, cy + u * 0.45f)
                path.lineTo(cx + u * 0.35f, cy - u * 0.75f)
                path.lineTo(cx + u * 0.85f, cy - u * 0.35f)
                path.lineTo(cx + u * 0.05f, cy + u * 0.65f)
                path.close()
                canvas.drawPath(path, strokePaint)
                strokePaint.strokeWidth = 2.4f * dp
                canvas.drawLine(cx - u * 0.85f, cy + u * 0.85f, cx + u * 0.65f, cy + u * 0.85f, strokePaint)
                strokePaint.strokeWidth = 1.75f * dp
            }
            IconType.ARROW -> {
                // Crisp diagonal vector arrow
                canvas.drawLine(cx - u * 0.75f, cy + u * 0.75f, cx + u * 0.72f, cy - u * 0.72f, strokePaint)
                path.reset()
                path.moveTo(cx + u * 0.08f, cy - u * 0.72f)
                path.lineTo(cx + u * 0.72f, cy - u * 0.72f)
                path.lineTo(cx + u * 0.72f, cy - u * 0.08f)
                canvas.drawPath(path, strokePaint)
            }
            IconType.LASER -> {
                canvas.drawLine(cx - u * 0.8f, cy + u * 0.8f, cx + u * 0.25f, cy - u * 0.25f, strokePaint)
                canvas.drawCircle(cx + u * 0.35f, cy - u * 0.35f, 2.8f * dp, fillPaint)
                canvas.drawLine(cx + u * 0.35f, cy - u * 0.95f, cx + u * 0.35f, cy - u * 0.65f, strokePaint)
                canvas.drawLine(cx + u * 0.95f, cy - u * 0.35f, cx + u * 0.65f, cy - u * 0.35f, strokePaint)
                canvas.drawLine(cx + u * 0.8f, cy - u * 0.8f, cx + u * 0.6f, cy - u * 0.6f, strokePaint)
            }
            IconType.ERASER -> {
                path.reset()
                path.moveTo(cx - u * 0.8f, cy + u * 0.25f)
                path.lineTo(cx + u * 0.1f, cy - u * 0.65f)
                path.lineTo(cx + u * 0.85f, cy + u * 0.1f)
                path.lineTo(cx + u * 0.2f, cy + u * 0.75f)
                path.lineTo(cx - u * 0.35f, cy + u * 0.75f)
                path.close()
                canvas.drawPath(path, strokePaint)
                canvas.drawLine(cx - u * 0.35f, cy + u * 0.75f, cx + u * 0.85f, cy + u * 0.75f, strokePaint)
            }
            IconType.COLOR_DOT -> {
                fillPaint.color = tintColor
                canvas.drawCircle(cx, cy, 6.6f * dp, fillPaint)
                ringPaint.color = 0xE6FFFFFF.toInt()
                canvas.drawCircle(cx, cy, 8.2f * dp, ringPaint)
            }
            IconType.DRAW_ACTIVE -> {
                rect.set(cx - u * 0.75f, cy - u * 0.65f, cx + u * 0.75f, cy + u * 0.65f)
                canvas.drawRoundRect(rect, 3f * dp, 3f * dp, strokePaint)
                canvas.drawLine(cx - u * 0.35f, cy + u * 0.2f, cx + u * 0.35f, cy - u * 0.2f, strokePaint)
            }
            IconType.PASSTHROUGH_HAND -> {
                canvas.drawCircle(cx, cy - u * 0.25f, 3.0f * dp, strokePaint)
                path.reset()
                path.moveTo(cx, cy - u * 0.25f)
                path.lineTo(cx, cy + u * 0.8f)
                path.moveTo(cx - u * 0.45f, cy + u * 0.35f)
                path.lineTo(cx, cy + u * 0.8f)
                path.lineTo(cx + u * 0.45f, cy + u * 0.35f)
                canvas.drawPath(path, strokePaint)
            }
            IconType.UNDO -> {
                path.reset()
                path.moveTo(cx - u * 0.75f, cy - u * 0.15f)
                path.lineTo(cx - u * 0.25f, cy - u * 0.65f)
                path.moveTo(cx - u * 0.75f, cy - u * 0.15f)
                path.lineTo(cx - u * 0.25f, cy + u * 0.35f)
                canvas.drawPath(path, strokePaint)
                rect.set(cx - u * 0.7f, cy - u * 0.15f, cx + u * 0.75f, cy + u * 0.9f)
                canvas.drawArc(rect, -90f, 165f, false, strokePaint)
            }
            IconType.REDO -> {
                path.reset()
                path.moveTo(cx + u * 0.75f, cy - u * 0.15f)
                path.lineTo(cx + u * 0.25f, cy - u * 0.65f)
                path.moveTo(cx + u * 0.75f, cy - u * 0.15f)
                path.lineTo(cx + u * 0.25f, cy + u * 0.35f)
                canvas.drawPath(path, strokePaint)
                rect.set(cx - u * 0.75f, cy - u * 0.15f, cx + u * 0.7f, cy + u * 0.9f)
                canvas.drawArc(rect, -90f, -165f, false, strokePaint)
            }
            IconType.EYE_VISIBLE -> {
                path.reset()
                path.moveTo(cx - u * 0.9f, cy)
                path.quadTo(cx, cy - u * 0.85f, cx + u * 0.9f, cy)
                path.quadTo(cx, cy + u * 0.85f, cx - u * 0.9f, cy)
                canvas.drawPath(path, strokePaint)
                canvas.drawCircle(cx, cy, 2.3f * dp, fillPaint)
            }
            IconType.EYE_HIDDEN -> {
                path.reset()
                path.moveTo(cx - u * 0.9f, cy)
                path.quadTo(cx, cy - u * 0.85f, cx + u * 0.9f, cy)
                path.quadTo(cx, cy + u * 0.85f, cx - u * 0.9f, cy)
                canvas.drawPath(path, strokePaint)
                canvas.drawLine(cx - u * 0.75f, cy + u * 0.75f, cx + u * 0.75f, cy - u * 0.75f, strokePaint)
            }
            IconType.GLASS_PAD -> {
                rect.set(cx - u * 0.75f, cy - u * 0.55f, cx + u * 0.75f, cy + u * 0.55f)
                canvas.drawRoundRect(rect, 3f * dp, 3f * dp, strokePaint)
                canvas.drawLine(cx - u * 0.3f, cy - u * 0.25f, cx + u * 0.3f, cy - u * 0.25f, strokePaint)
            }
            IconType.FULL_SCREEN -> {
                val a = u * 0.78f
                val b = u * 0.35f
                path.reset()
                path.moveTo(cx - a, cy - b); path.lineTo(cx - a, cy - a); path.lineTo(cx - b, cy - a)
                path.moveTo(cx + b, cy - a); path.lineTo(cx + a, cy - a); path.lineTo(cx + a, cy - b)
                path.moveTo(cx + a, cy + b); path.lineTo(cx + a, cy + a); path.lineTo(cx + b, cy + a)
                path.moveTo(cx - b, cy + a); path.lineTo(cx - a, cy + a); path.lineTo(cx - a, cy + b)
                canvas.drawPath(path, strokePaint)
            }
            IconType.FROSTED_BLUR -> {
                rect.set(cx - u * 0.7f, cy - u * 0.7f, cx + u * 0.25f, cy + u * 0.25f)
                canvas.drawRoundRect(rect, 2.5f * dp, 2.5f * dp, strokePaint)
                rect.set(cx - u * 0.25f, cy - u * 0.25f, cx + u * 0.7f, cy + u * 0.7f)
                canvas.drawRoundRect(rect, 2.5f * dp, 2.5f * dp, strokePaint)
            }
            IconType.EXPORT_PNG -> {
                canvas.drawLine(cx, cy - u * 0.75f, cx, cy + u * 0.25f, strokePaint)
                path.reset()
                path.moveTo(cx - u * 0.45f, cy - u * 0.1f)
                path.lineTo(cx, cy + u * 0.35f)
                path.lineTo(cx + u * 0.45f, cy - u * 0.1f)
                path.moveTo(cx - u * 0.75f, cy + u * 0.45f)
                path.lineTo(cx - u * 0.75f, cy + u * 0.78f)
                path.lineTo(cx + u * 0.75f, cy + u * 0.78f)
                path.lineTo(cx + u * 0.75f, cy + u * 0.45f)
                canvas.drawPath(path, strokePaint)
            }
            IconType.COMPOSITE_SHOT -> {
                rect.set(cx - u * 0.8f, cy - u * 0.55f, cx + u * 0.8f, cy + u * 0.65f)
                canvas.drawRoundRect(rect, 3f * dp, 3f * dp, strokePaint)
                canvas.drawCircle(cx, cy + u * 0.05f, 3.0f * dp, strokePaint)
            }
            IconType.CLEAR_TRASH -> {
                canvas.drawLine(cx - u * 0.7f, cy - u * 0.45f, cx + u * 0.7f, cy - u * 0.45f, strokePaint)
                rect.set(cx - u * 0.52f, cy - u * 0.45f, cx + u * 0.52f, cy + u * 0.75f)
                canvas.drawRoundRect(rect, 2f * dp, 2f * dp, strokePaint)
                canvas.drawLine(cx - u * 0.25f, cy - u * 0.75f, cx + u * 0.25f, cy - u * 0.75f, strokePaint)
            }
            IconType.EXPAND_MORE -> {
                path.reset()
                path.moveTo(cx - u * 0.55f, cy - u * 0.2f)
                path.lineTo(cx, cy + u * 0.35f)
                path.lineTo(cx + u * 0.55f, cy - u * 0.2f)
                canvas.drawPath(path, strokePaint)
            }
            IconType.COLLAPSE_ORB -> {
                canvas.drawCircle(cx, cy, 5.2f * dp, strokePaint)
                canvas.drawCircle(cx, cy, 2.0f * dp, fillPaint)
            }
            IconType.SPOTLIGHT -> {
                // Cinema focus frame with glowing center dot
                val b = r * 0.72f
                val k = r * 0.34f
                canvas.drawLine(cx - b, cy - b, cx - b + k, cy - b, strokePaint)
                canvas.drawLine(cx - b, cy - b, cx - b, cy - b + k, strokePaint)
                canvas.drawLine(cx + b, cy - b, cx + b - k, cy - b, strokePaint)
                canvas.drawLine(cx + b, cy - b, cx + b, cy - b + k, strokePaint)
                canvas.drawLine(cx - b, cy + b, cx - b + k, cy + b, strokePaint)
                canvas.drawLine(cx - b, cy + b, cx - b, cy + b - k, strokePaint)
                canvas.drawLine(cx + b, cy + b, cx + b - k, cy + b, strokePaint)
                canvas.drawLine(cx + b, cy + b, cx + b, cy + b - k, strokePaint)
                canvas.drawCircle(cx, cy, r * 0.24f, fillPaint)
            }
            IconType.REDACT -> {
                // Diagonal-hatched privacy redaction bar
                val rw = r * 0.78f; val rh = r * 0.48f
                canvas.drawRoundRect(cx - rw, cy - rh, cx + rw, cy + rh, 3f * dp, 3f * dp, strokePaint)
                canvas.drawLine(cx - rw * 0.55f, cy + rh, cx - rw * 0.05f, cy - rh, strokePaint)
                canvas.drawLine(cx + rw * 0.05f, cy + rh, cx + rw * 0.55f, cy - rh, strokePaint)
            }
            IconType.CALLOUT -> {
                // Numbered step badge "1"
                canvas.drawCircle(cx, cy, r * 0.68f, strokePaint)
                canvas.drawLine(cx, cy - r * 0.32f, cx, cy + r * 0.34f, strokePaint)
                canvas.drawLine(cx - r * 0.18f, cy - r * 0.16f, cx, cy - r * 0.32f, strokePaint)
            }
            IconType.FADE_INK -> {
                // 3-step dissolving trail dots
                val oldA = fillPaint.alpha
                canvas.drawCircle(cx + r * 0.45f, cy - r * 0.25f, r * 0.24f, fillPaint)
                fillPaint.alpha = (oldA * 0.55f).toInt()
                canvas.drawCircle(cx, cy, r * 0.20f, fillPaint)
                fillPaint.alpha = (oldA * 0.28f).toInt()
                canvas.drawCircle(cx - r * 0.45f, cy + r * 0.25f, r * 0.16f, fillPaint)
                fillPaint.alpha = oldA
            }
            IconType.APP_PIN -> {
                // Pin / anchor icon for per-app ink sheets
                canvas.drawCircle(cx, cy - r * 0.26f, r * 0.34f, strokePaint)
                canvas.drawLine(cx, cy + r * 0.08f, cx, cy + r * 0.72f, strokePaint)
            }
            IconType.CUTOUT_CROP -> {
                // Tight crop frame
                val b = r * 0.56f
                canvas.drawLine(cx - b, cy - r * 0.78f, cx - b, cy + b, strokePaint)
                canvas.drawLine(cx - r * 0.78f, cy + b, cx + r * 0.78f, cy + b, strokePaint)
                canvas.drawLine(cx - r * 0.78f, cy - b, cx + b, cy - b, strokePaint)
                canvas.drawLine(cx + b, cy - b, cx + b, cy + r * 0.78f, strokePaint)
            }
            IconType.LASSO -> {
                // Dashed oval lasso loop + bottom knot tail
                val oldEffect = strokePaint.pathEffect
                strokePaint.pathEffect = android.graphics.DashPathEffect(floatArrayOf(r * 0.32f, r * 0.22f), 0f)
                val oval = RectF(cx - r * 0.68f, cy - r * 0.54f, cx + r * 0.68f, cy + r * 0.36f)
                canvas.drawOval(oval, strokePaint)
                strokePaint.pathEffect = oldEffect
                canvas.drawCircle(cx + r * 0.14f, cy + r * 0.42f, r * 0.14f, fillPaint)
                canvas.drawLine(cx + r * 0.14f, cy + r * 0.42f, cx + r * 0.56f, cy + r * 0.78f, strokePaint)
            }
            IconType.PASTE -> {
                // Clipboard body + top clip bar
                val body = RectF(cx - r * 0.52f, cy - r * 0.42f, cx + r * 0.52f, cy + r * 0.70f)
                canvas.drawRoundRect(body, r * 0.16f, r * 0.16f, strokePaint)
                val clip = RectF(cx - r * 0.26f, cy - r * 0.66f, cx + r * 0.26f, cy - r * 0.32f)
                canvas.drawRoundRect(clip, r * 0.10f, r * 0.10f, fillPaint)
                canvas.drawLine(cx - r * 0.24f, cy + r * 0.06f, cx + r * 0.24f, cy + r * 0.06f, strokePaint)
                canvas.drawLine(cx - r * 0.24f, cy + r * 0.34f, cx + r * 0.14f, cy + r * 0.34f, strokePaint)
            }
            IconType.MINIMIZE_EDGE -> {
                // Crisp horizontal minimize bar + right-edge dock rail
                canvas.drawLine(cx - u * 0.72f, cy + u * 0.15f, cx + u * 0.30f, cy + u * 0.15f, strokePaint)
                canvas.drawLine(cx + u * 0.72f, cy - u * 0.55f, cx + u * 0.72f, cy + u * 0.55f, strokePaint)
            }
            IconType.RESIZE_HANDLE -> {
                // Classic 3-ridge diagonal resize corner grip
                val oldW = strokePaint.strokeWidth
                strokePaint.strokeWidth = 1.45f * dp
                canvas.drawLine(cx - u * 0.65f, cy + u * 0.65f, cx + u * 0.65f, cy - u * 0.65f, strokePaint)
                canvas.drawLine(cx - u * 0.12f, cy + u * 0.68f, cx + u * 0.68f, cy - u * 0.12f, strokePaint)
                canvas.drawLine(cx + u * 0.35f, cy + u * 0.68f, cx + u * 0.68f, cy + u * 0.35f, strokePaint)
                strokePaint.strokeWidth = oldW
            }
            IconType.EYEDROPPER -> {
                // Crisp angled pipette dropper icon
                path.reset()
                path.moveTo(cx - u * 0.78f, cy + u * 0.78f)
                path.lineTo(cx - u * 0.56f, cy + u * 0.24f)
                path.lineTo(cx + u * 0.16f, cy - u * 0.48f)
                path.lineTo(cx + u * 0.48f, cy - u * 0.16f)
                path.lineTo(cx - u * 0.24f, cy + u * 0.56f)
                path.close()
                canvas.drawPath(path, strokePaint)
                // Collar + bulb
                canvas.drawLine(cx + u * 0.04f, cy - u * 0.62f, cx + u * 0.62f, cy - u * 0.04f, strokePaint)
                canvas.drawCircle(cx + u * 0.54f, cy - u * 0.54f, u * 0.28f, fillPaint)
            }
            IconType.CLOSE_X -> {
                val d = u * 0.56f
                canvas.drawLine(cx - d, cy - d, cx + d, cy + d, strokePaint)
                canvas.drawLine(cx + d, cy - d, cx - d, cy + d, strokePaint)
            }
        }
    }
}
