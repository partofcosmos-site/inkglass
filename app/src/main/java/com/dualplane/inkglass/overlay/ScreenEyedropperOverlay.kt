package com.dualplane.inkglass.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import com.dualplane.inkglass.ink.ColorVariationEngine
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * InkGlass v14.5.0 — Live Screen Eyedropper Overlay.
 *
 * Renders an ultra-crisp floating magnifier loupe (11x11 pixel nearest-neighbor zoom grid),
 * adaptive crosshair, real-time color ring + HEX readout + WCAG contrast hint while dragging
 * with S Pen or finger. Commits the exact pixel color on release with haptic snap and returns
 * straight to Draw mode. Zero root / zero Shizuku.
 */
class ScreenEyedropperOverlay(
    private val context: Context,
    private val wm: WindowManager,
    private val windowType: Int,
    private val screenBitmap: Bitmap,
    private val initialX: Float,
    private val initialY: Float,
    private val onColorPicked: (pickedColor: Int, surroundingBgColor: Int) -> Unit,
    private val onCancelled: () -> Unit
) {
    private var attached = false
    private val view = EyedropperLoupeView(context, screenBitmap, initialX, initialY)

    /** Returns the attached loupe view so AccessibilityService S Pen routing can dispatch directly to it. */
    val overlayView: View? get() = if (attached) view else null

    fun show() {
        if (attached) return
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            title = "InkGlass-Eyedropper"
        }
        runCatching {
            wm.addView(view, params)
            attached = true
        }.onFailure {
            cleanupBitmap()
            onCancelled()
        }
    }

    fun dismiss() {
        if (attached) {
            runCatching { wm.removeViewImmediate(view) }
            attached = false
        }
        cleanupBitmap()
    }

    private fun cleanupBitmap() {
        if (!screenBitmap.isRecycled) {
            runCatching { screenBitmap.recycle() }
        }
    }

    private inner class EyedropperLoupeView(
        context: Context,
        private val bmp: Bitmap,
        private val startX: Float,
        private val startY: Float
    ) : View(context) {

        private val dp = resources.displayMetrics.density
        private var touchX = startX
        private var touchY = startY
        private var hasDragged = false
        private var sampledColor = sampleAt(startX, startY)
        private var lastHapticColor = sampledColor
        private var lastHapticMs = 0L

        private val cancelRect = RectF()
        private val loupeClipPath = Path()
        private val srcRect = Rect()
        private val dstRect = RectF()
        private val hexPillRect = RectF()

        private val scrimPaint = Paint().apply {
            color = 0x10000000
            style = Paint.Style.FILL
        }
        private val pixelBmpPaint = Paint().apply {
            isFilterBitmap = false
            isAntiAlias = false
        }
        private val gridPaint = Paint().apply {
            style = Paint.Style.STROKE
            strokeWidth = 0.75f * dp
            color = 0x33FFFFFF
        }
        private val colorRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 7.5f * dp
        }
        private val outerRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.5f * dp
            color = 0xEEFFFFFF.toInt()
        }
        private val shadowRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3.2f * dp
            color = 0x88000000.toInt()
        }
        private val crosshairOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.6f * dp
            color = 0xCC000000.toInt()
        }
        private val crosshairInnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.4f * dp
            color = Color.WHITE
        }
        private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0xF2111114.toInt()
        }
        private val pillBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.1f * dp
            color = 0x38FFFFFF
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val hexTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ObsidianGlass.TEXT_PRIMARY
            textSize = 11.5f * dp
            typeface = Typeface.MONOSPACE
            textAlign = Paint.Align.LEFT
        }
        private val hintTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ObsidianGlass.TEXT_PRIMARY
            textSize = 11f * dp
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        private val cancelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0xEE18181B.toInt()
        }

        init {
            isClickable = true
            isFocusable = false
        }

        private fun mapToBitmapCoords(vx: Float, vy: Float): Pair<Int, Int> {
            if (bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0) return 0 to 0
            val vw = width.coerceAtLeast(1).toFloat()
            val vh = height.coerceAtLeast(1).toFloat()
            val bx = ((vx / vw) * bmp.width).roundToInt().coerceIn(0, bmp.width - 1)
            val by = ((vy / vh) * bmp.height).roundToInt().coerceIn(0, bmp.height - 1)
            return bx to by
        }

        private fun sampleAt(vx: Float, vy: Float): Int {
            if (bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0) return 0xFF38BDF8.toInt()
            val (bx, by) = mapToBitmapCoords(vx, vy)
            return ColorVariationEngine.opaque(bmp.getPixel(bx, by))
        }

        /** Samples an average of 4 points 28px away from the target to estimate surrounding background. */
        private fun sampleSurroundingBg(vx: Float, vy: Float): Int {
            if (bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0) return ColorVariationEngine.DARK_CANVAS_BG
            val (bx, by) = mapToBitmapCoords(vx, vy)
            val off = (24 * dp).roundToInt().coerceAtLeast(8)
            val pts = arrayOf(
                (bx - off).coerceIn(0, bmp.width - 1) to by,
                (bx + off).coerceIn(0, bmp.width - 1) to by,
                bx to (by - off).coerceIn(0, bmp.height - 1),
                bx to (by + off).coerceIn(0, bmp.height - 1)
            )
            var sr = 0; var sg = 0; var sb = 0
            for ((x, y) in pts) {
                val c = bmp.getPixel(x, y)
                sr += Color.red(c); sg += Color.green(c); sb += Color.blue(c)
            }
            return ColorVariationEngine.rgb(sr / 4, sg / 4, sb / 4)
        }

        private fun colorDistance(c1: Int, c2: Int): Int {
            return abs(Color.red(c1) - Color.red(c2)) +
                abs(Color.green(c1) - Color.green(c2)) +
                abs(Color.blue(c1) - Color.blue(c2))
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (!hasDragged) {
                touchX = startX.coerceIn(w * 0.1f, w * 0.9f)
                touchY = startY.coerceIn(h * 0.15f, h * 0.85f)
                sampledColor = sampleAt(touchX, touchY)
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val x = event.x
            val y = event.y
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (cancelRect.contains(x, y)) {
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        dismiss()
                        onCancelled()
                        return true
                    }
                    hasDragged = true
                    touchX = x
                    touchY = y
                    sampledColor = sampleAt(x, y)
                    lastHapticColor = sampledColor
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    touchX = x.coerceIn(0f, width.toFloat())
                    touchY = y.coerceIn(0f, height.toFloat())
                    val c = sampleAt(touchX, touchY)
                    sampledColor = c
                    val now = SystemClock.uptimeMillis()
                    if (colorDistance(c, lastHapticColor) > 72 && (now - lastHapticMs) > 65L) {
                        lastHapticColor = c
                        lastHapticMs = now
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    if (cancelRect.contains(x, y)) {
                        dismiss()
                        onCancelled()
                        return true
                    }
                    val finalColor = sampleAt(touchX, touchY)
                    val bgColor = sampleSurroundingBg(touchX, touchY)
                    val haptic = if (Build.VERSION.SDK_INT >= 30) {
                        HapticFeedbackConstants.CONFIRM
                    } else {
                        HapticFeedbackConstants.VIRTUAL_KEY
                    }
                    performHapticFeedback(haptic)
                    dismiss()
                    onColorPicked(finalColor, bgColor)
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    dismiss()
                    onCancelled()
                    return true
                }
            }
            return true
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            // Subtle barely-there dimming scrim so the loupe pops while screen stays crystal-clear
            canvas.drawRect(0f, 0f, w, h, scrimPaint)

            // Top instruction & Cancel pill
            val topY = 44f * dp
            val pillW = 248f * dp
            val pillH = 34f * dp
            val hintRect = RectF((w - pillW) * 0.5f, topY, (w + pillW) * 0.5f, topY + pillH)
            canvas.drawRoundRect(hintRect, pillH * 0.5f, pillH * 0.5f, pillBgPaint)
            canvas.drawRoundRect(hintRect, pillH * 0.5f, pillH * 0.5f, pillBorderPaint)
            val hFm = hintTextPaint.fontMetrics
            canvas.drawText(
                "Drag to sample \u2022 Release to pick",
                hintRect.centerX(),
                hintRect.centerY() - (hFm.ascent + hFm.descent) * 0.5f,
                hintTextPaint
            )

            // Cancel chip to the right of hint pill
            val cW = 68f * dp
            cancelRect.set(hintRect.right + 8f * dp, topY, (hintRect.right + 8f * dp + cW).coerceAtMost(w - 10f * dp), topY + pillH)
            canvas.drawRoundRect(cancelRect, pillH * 0.5f, pillH * 0.5f, cancelBgPaint)
            canvas.drawRoundRect(cancelRect, pillH * 0.5f, pillH * 0.5f, pillBorderPaint)
            canvas.drawText(
                "\u2715 Cancel",
                cancelRect.centerX(),
                cancelRect.centerY() - (hFm.ascent + hFm.descent) * 0.5f,
                hintTextPaint
            )

            // Target dot at exact finger/stylus sample coordinate
            canvas.drawCircle(touchX, touchY, 5.5f * dp, crosshairOuterPaint)
            canvas.drawCircle(touchX, touchY, 4.2f * dp, crosshairInnerPaint)

            // Floating Magnifier Loupe (auto-flips below touch when near top edge)
            val loupeRadius = 62f * dp
            val offsetDist = 96f * dp
            val loupeCx = touchX.coerceIn(loupeRadius + 14f * dp, w - loupeRadius - 14f * dp)
            val loupeCy = if (touchY - offsetDist - loupeRadius > topY + pillH + 10f * dp) {
                touchY - offsetDist
            } else {
                (touchY + offsetDist).coerceAtMost(h - loupeRadius - 42f * dp)
            }

            // 11x11 pixel crop around sampled coordinate
            val halfCells = 5 // 11x11 grid
            val (bx, by) = mapToBitmapCoords(touchX, touchY)
            if (!bmp.isRecycled && bmp.width > 0 && bmp.height > 0) {
                val left = (bx - halfCells).coerceAtLeast(0)
                val top = (by - halfCells).coerceAtLeast(0)
                val right = (bx + halfCells + 1).coerceAtMost(bmp.width)
                val bottom = (by + halfCells + 1).coerceAtMost(bmp.height)
                srcRect.set(left, top, right.coerceAtLeast(left + 1), bottom.coerceAtLeast(top + 1))
                dstRect.set(loupeCx - loupeRadius, loupeCy - loupeRadius, loupeCx + loupeRadius, loupeCy + loupeRadius)

                canvas.save()
                loupeClipPath.reset()
                loupeClipPath.addCircle(loupeCx, loupeCy, loupeRadius - 3.5f * dp, Path.Direction.CW)
                canvas.clipPath(loupeClipPath)
                canvas.drawBitmap(bmp, srcRect, dstRect, pixelBmpPaint)

                // Crisp pixel grid overlay
                val cells = (halfCells * 2 + 1).toFloat()
                val cellSize = (loupeRadius * 2f) / cells
                for (i in 1 until (halfCells * 2 + 1)) {
                    val gx = dstRect.left + i * cellSize
                    val gy = dstRect.top + i * cellSize
                    canvas.drawLine(gx, dstRect.top, gx, dstRect.bottom, gridPaint)
                    canvas.drawLine(dstRect.left, gy, dstRect.right, gy, gridPaint)
                }

                // Center pixel highlight box (exact pixel under crosshair)
                val centerBox = RectF(
                    loupeCx - cellSize * 0.5f,
                    loupeCy - cellSize * 0.5f,
                    loupeCx + cellSize * 0.5f,
                    loupeCy + cellSize * 0.5f
                )
                canvas.drawRect(centerBox, crosshairOuterPaint)
                canvas.drawRect(centerBox, crosshairInnerPaint)
                canvas.restore()
            }

            // Live Color Ring + Outer Specular Rim
            colorRingPaint.color = sampledColor
            canvas.drawCircle(loupeCx, loupeCy, loupeRadius + 3.8f * dp, shadowRimPaint)
            canvas.drawCircle(loupeCx, loupeCy, loupeRadius, colorRingPaint)
            canvas.drawCircle(loupeCx, loupeCy, loupeRadius + 3.8f * dp, outerRimPaint)

            // Live HEX Readout Pill beneath loupe
            val hex = ColorVariationEngine.toHex(sampledColor)
            val hexPillW = 104f * dp
            val hexPillH = 26f * dp
            val hexY = (loupeCy + loupeRadius + 10f * dp).coerceAtMost(h - hexPillH - 8f * dp)
            hexPillRect.set(loupeCx - hexPillW * 0.5f, hexY, loupeCx + hexPillW * 0.5f, hexY + hexPillH)
            canvas.drawRoundRect(hexPillRect, hexPillH * 0.5f, hexPillH * 0.5f, pillBgPaint)
            canvas.drawRoundRect(hexPillRect, hexPillH * 0.5f, hexPillH * 0.5f, pillBorderPaint)

            dotPaint.color = sampledColor
            canvas.drawCircle(hexPillRect.left + 15f * dp, hexPillRect.centerY(), 6f * dp, dotPaint)
            canvas.drawCircle(hexPillRect.left + 15f * dp, hexPillRect.centerY(), 6.5f * dp, pillBorderPaint)

            val fm = hexTextPaint.fontMetrics
            canvas.drawText(
                hex,
                hexPillRect.left + 27f * dp,
                hexPillRect.centerY() - (fm.ascent + fm.descent) * 0.5f,
                hexTextPaint
            )
        }
    }
}
