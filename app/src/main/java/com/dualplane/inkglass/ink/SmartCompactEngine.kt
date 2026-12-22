package com.dualplane.inkglass.ink

import android.graphics.Path
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * InkGlass v12.8.0 — Smart Auto-Fit 2.0 ("Write Big -> Compact") Engine.
 *
 * Designed for real phone note-taking, math, and chemistry without hijacking diagrams:
 * - Never shrinks single strokes, straight bond lines, slashes, or tall 2D structures.
 * - Respects spatial attachment: skips labels drawn vertically attached to existing bonds/diagrams
 *   so chemical formulas (e.g. (CH3)3C-CH=CH2) and circuits never detach or shatter.
 * - Triggers only on genuinely large handwriting (>78dp) after a human 1.45s thinking pause,
 *   compacting to a comfortable readable 50dp target (0.58x–0.82x) with bold legibility.
 * - Supports explicit on-demand manualTrigger (long-press Fit) with looser gates.
 * - Fully reversible via UndoCommand.ReplaceStrokes.
 */
object SmartCompactEngine {

    private data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
    }

    data class CompactPlan(
        val before: List<InkStroke>,
        val after: List<InkStroke>,
        val scale: Float,
        val pivotX: Float,
        val pivotY: Float,
        val angleRad: Float,
        val translateX: Float = 0f,
        val translateY: Float = 0f,
        val movedToWhitespace: Boolean = false,
        val targetLeft: Float = 0f,
        val targetTop: Float = 0f,
        val targetRight: Float = 0f,
        val targetBottom: Float = 0f
    )

    private fun pointsBox(st: InkStroke): Box? {
        val pts = st.points
        if (pts.isEmpty()) return null
        var l = Float.MAX_VALUE
        var t = Float.MAX_VALUE
        var r = -Float.MAX_VALUE
        var b = -Float.MAX_VALUE
        for (p in pts) {
            if (p.x < l) l = p.x
            if (p.y < t) t = p.y
            if (p.x > r) r = p.x
            if (p.y > b) b = p.y
        }
        return Box(l, t, r, b)
    }

    private fun strokePathLength(st: InkStroke): Float {
        val pts = st.points
        if (pts.size < 2) return 0f
        var sum = 0f
        for (i in 1 until pts.size) {
            sum += hypot((pts[i].x - pts[i - 1].x).toDouble(), (pts[i].y - pts[i - 1].y).toDouble()).toFloat()
        }
        return sum
    }

    private fun isSimpleConnectorOrLine(st: InkStroke, density: Float): Boolean {
        val pts = st.points
        if (pts.size < 2) return true
        val pathLen = strokePathLength(st)
        if (pathLen < 32f * density) return true
        val endToEnd = hypot(
            (pts.last().x - pts.first().x).toDouble(),
            (pts.last().y - pts.first().y).toDouble()
        ).toFloat()
        // Straight bond line, slash, underline, or axis (>= 84% straight)
        return (endToEnd / pathLen) >= 0.84f
    }

    private fun isVerticallyAttachedToDiagram(
        clusterBox: Box,
        existingStrokes: List<InkStroke>,
        density: Float
    ): Boolean {
        if (existingStrokes.isEmpty()) return false
        val vGapTol = 18f * density
        val hOverlapTol = 8f * density
        for (ex in existingStrokes) {
            val eb = pointsBox(ex) ?: continue
            // Check horizontal overlap (cluster sits directly above, below, or overlapping existing ink)
            val horizOverlap = min(clusterBox.right, eb.right) - max(clusterBox.left, eb.left)
            if (horizOverlap < -hOverlapTol) continue

            // Check if vertically touching, overlapping, or directly above/below within bond gap
            val vertGap = max(0f, max(clusterBox.top - eb.bottom, eb.top - clusterBox.bottom))
            if (vertGap <= vGapTol) {
                // Allow normal left-to-right same-line continuation ONLY if existing stroke is strictly to the left
                val strictlyLeftSameLine = eb.right <= clusterBox.left + 10f * density
                if (!strictlyLeftSameLine) {
                    return true
                }
            }
        }
        return false
    }

    fun buildPlan(
        cluster: List<InkStroke>,
        density: Float,
        existingStrokes: List<InkStroke> = emptyList(),
        manualTrigger: Boolean = false,
        saliencyGrid: ScreenSaliencyLayoutEngine.OccupancyGrid? = null
    ): CompactPlan? {
        if (cluster.isEmpty()) return null
        val eligible = cluster.filter {
            it.snapped == null &&
                (it.brush == BrushType.PEN || it.brush == BrushType.FOUNTAIN) &&
                it.points.size >= 2
        }
        if (eligible.isEmpty()) return null

        var left = Float.MAX_VALUE
        var top = Float.MAX_VALUE
        var right = -Float.MAX_VALUE
        var bottom = -Float.MAX_VALUE
        val boxes = ArrayList<Box>(eligible.size)
        for (st in eligible) {
            val b = pointsBox(st) ?: continue
            boxes.add(b)
            left = min(left, b.left)
            top = min(top, b.top)
            right = max(right, b.right)
            bottom = max(bottom, b.bottom)
        }
        if (boxes.isEmpty()) return null
        val box = Box(left, top, right, bottom)
        val clusterW = box.width
        val clusterH = box.height
        if (clusterH <= 1f || clusterW <= 1f) return null

        val minTriggerH = (if (manualTrigger) 48f else 78f) * density
        val targetH = 50f * density
        if (clusterH < minTriggerH) return null

        // Skip huge full-screen diagrams/boxes (only compact handwriting-sized clusters)
        val maxHandwritingH = (if (manualTrigger) 300f else 220f) * density
        if (clusterH > maxHandwritingH) return null

        if (!manualTrigger) {
            // 1. Never auto-shrink a single stroke unless it is clearly a long looped cursive word
            if (eligible.size == 1) {
                val st = eligible[0]
                val pathLen = strokePathLength(st)
                val isLongCursiveWord = clusterW >= 145f * density &&
                    !isSimpleConnectorOrLine(st, density) &&
                    pathLen >= 3.2f * max(clusterW, clusterH)
                if (!isLongCursiveWord) return null
            }

            // 2. Never auto-shrink clusters made solely of straight connector/bond lines (e.g. =, +, |, /)
            if (eligible.all { isSimpleConnectorOrLine(it, density) }) return null

            // 3. Never auto-shrink tall vertical diagrams / chemical stacks (height > width)
            if (clusterH > 105f * density && clusterW < clusterH * 0.90f) return null

            // 4. Never detach a label/group drawn vertically attached to an existing bond or diagram
            if (isVerticallyAttachedToDiagram(box, existingStrokes, density)) return null
        }

        val minScale = if (manualTrigger) 0.55f else 0.58f
        val maxScale = if (manualTrigger) 0.85f else 0.82f
        val scale = (targetH / clusterH).coerceIn(minScale, maxScale)
        if (!manualTrigger && scale > 0.86f) return null

        val pivotX = box.left
        val pivotY = box.top + clusterH * 0.78f

        // Gentle baseline leveling only on horizontal multi-stroke words (width >= 1.85 * height, <= 6 deg)
        var angleRad = 0f
        if (boxes.size >= 3 && clusterW >= clusterH * 1.85f) {
            var sumX = 0.0
            var sumY = 0.0
            for (b in boxes) {
                sumX += (b.left + b.right) * 0.5
                sumY += b.bottom.toDouble()
            }
            val meanX = sumX / boxes.size
            val meanY = sumY / boxes.size
            var num = 0.0
            var den = 0.0
            for (b in boxes) {
                val dx = (b.left + b.right) * 0.5 - meanX
                val dy = b.bottom.toDouble() - meanY
                num += dx * dy
                den += dx * dx
            }
            if (den > (28.0 * density) * (28.0 * density)) {
                val slope = num / den
                val rawAngle = -atan(slope).toFloat()
                val maxRad = Math.toRadians(6.0).toFloat()
                angleRad = rawAngle.coerceIn(-maxRad, maxRad)
            }
        }

        // Compute post-scale bounding box first so Vision-Saliency can place the compacted note into clean whitespace
        val scaledPreview = transformStrokes(eligible, pivotX, pivotY, scale, angleRad, 0f, 0f)
        var sLeft = Float.MAX_VALUE
        var sTop = Float.MAX_VALUE
        var sRight = -Float.MAX_VALUE
        var sBottom = -Float.MAX_VALUE
        for (st in scaledPreview) {
            val sb = pointsBox(st) ?: continue
            sLeft = min(sLeft, sb.left)
            sTop = min(sTop, sb.top)
            sRight = max(sRight, sb.right)
            sBottom = max(sBottom, sb.bottom)
        }

        var tx = 0f
        var ty = 0f
        var moved = false
        if (saliencyGrid != null && sRight > sLeft && sBottom > sTop) {
            val existingBoxes = existingStrokes.mapNotNull { st ->
                pointsBox(st)?.let { floatArrayOf(it.left, it.top, it.right, it.bottom) }
            }
            val slot = ScreenSaliencyLayoutEngine.findBestSlot(
                grid = saliencyGrid,
                clusterLeft = sLeft,
                clusterTop = sTop,
                targetW = sRight - sLeft,
                targetH = sBottom - sTop,
                existingStrokeBoxes = existingBoxes,
                density = density
            )
            if (slot.movedToWhitespace) {
                tx = slot.dx
                ty = slot.dy
                moved = true
            }
        }

        val after = if (moved) {
            transformStrokes(eligible, pivotX, pivotY, scale, angleRad, tx, ty)
        } else {
            scaledPreview
        }

        return CompactPlan(
            before = eligible,
            after = after,
            scale = scale,
            pivotX = pivotX,
            pivotY = pivotY,
            angleRad = angleRad,
            translateX = tx,
            translateY = ty,
            movedToWhitespace = moved,
            targetLeft = sLeft + tx,
            targetTop = sTop + ty,
            targetRight = sRight + tx,
            targetBottom = sBottom + ty
        )
    }

    fun interpolate(plan: CompactPlan, t: Float): List<InkStroke> {
        val clamped = t.coerceIn(0f, 1f)
        // Cubic ease-out
        val inv = 1f - clamped
        val ease = 1f - inv * inv * inv
        val s = 1f + (plan.scale - 1f) * ease
        val a = plan.angleRad * ease
        val tx = plan.translateX * ease
        val ty = plan.translateY * ease
        return transformStrokes(plan.before, plan.pivotX, plan.pivotY, s, a, tx, ty)
    }

    private fun transformStrokes(
        source: List<InkStroke>,
        pivotX: Float,
        pivotY: Float,
        scale: Float,
        angleRad: Float,
        translateX: Float = 0f,
        translateY: Float = 0f
    ): List<InkStroke> {
        val cosA = cos(angleRad)
        val sinA = sin(angleRad)
        return source.map { st ->
            val newPts = st.points.map { p ->
                val dx = (p.x - pivotX) * scale
                val dy = (p.y - pivotY) * scale
                val rx = pivotX + dx * cosA - dy * sinA + translateX
                val ry = pivotY + dx * sinA + dy * cosA + translateY
                p.copy(x = rx, y = ry)
            }
            // Keep shrunk handwriting crisp and readable over dark video backgrounds
            val newWidth = (st.baseWidth * (0.55f + 0.45f * scale)).coerceIn(2.6f, 48f)
            val newRibbon = if (st.snapped == null && (st.brush == BrushType.PEN || st.brush == BrushType.FOUNTAIN)) {
                LiquidInkBuilder.buildRibbonPath(newPts, newWidth, st.brush == BrushType.FOUNTAIN, Path())
            } else null
            st.copy(
                baseWidth = newWidth,
                points = newPts,
                bounds = InkStroke.computeBounds(newPts, st.snapped, newWidth * 1.4f + 6f),
                cachedRibbonPath = newRibbon
            )
        }
    }
}
