package com.dualplane.inkglass.ink

import android.graphics.Path
import android.graphics.RectF
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * InkGlass v12.5.0 — Non-Intrusive Phone-User "Write Big -> Auto-Compact" Engine.
 *
 * Lets phone users write naturally large with a finger without cramped zoom boxes:
 * - Zero mid-stroke interference (only runs after a quiet ~750ms post-stroke pause).
 * - Triggers only when the uncompacted handwriting cluster exceeds comfortable reading height.
 * - Smoothly compacts (0.45x–0.72x) anchored at the cluster's left-baseline origin,
 *   scales stroke width proportionally, and gently levels accidental wrist tilt (<= 10 deg).
 * - Fully reversible via UndoCommand.ReplaceStrokes.
 */
object SmartCompactEngine {

    data class CompactPlan(
        val before: List<InkStroke>,
        val after: List<InkStroke>,
        val scale: Float,
        val pivotX: Float,
        val pivotY: Float,
        val angleRad: Float
    )

    fun buildPlan(
        cluster: List<InkStroke>,
        density: Float
    ): CompactPlan? {
        if (cluster.isEmpty()) return null
        val eligible = cluster.filter {
            it.snapped == null &&
                (it.brush == BrushType.PEN || it.brush == BrushType.FOUNTAIN) &&
                it.points.size >= 2
        }
        if (eligible.isEmpty()) return null

        val box = RectF(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
        for (st in eligible) {
            box.left = min(box.left, st.bounds.left)
            box.top = min(box.top, st.bounds.top)
            box.right = max(box.right, st.bounds.right)
            box.bottom = max(box.bottom, st.bounds.bottom)
        }
        val clusterW = box.width()
        val clusterH = box.height()
        if (clusterH <= 1f || clusterW <= 1f) return null

        val minTriggerH = 56f * density
        val targetH = 34f * density
        if (clusterH < minTriggerH) return null

        // Skip huge full-screen diagrams/boxes (only compact handwriting-sized strokes)
        val maxHandwritingH = 260f * density
        if (clusterH > maxHandwritingH) return null

        val scale = (targetH / clusterH).coerceIn(0.45f, 0.72f)
        val pivotX = box.left
        val pivotY = box.top + clusterH * 0.78f

        // Gentle baseline leveling only on horizontal word-like clusters (width >= 1.6 * height)
        var angleRad = 0f
        if (eligible.size >= 2 && clusterW >= clusterH * 1.6f) {
            var sumX = 0.0
            var sumY = 0.0
            var count = 0
            for (st in eligible) {
                val cx = (st.bounds.left + st.bounds.right) * 0.5
                val by = st.bounds.bottom.toDouble()
                sumX += cx
                sumY += by
                count++
            }
            if (count >= 2) {
                val meanX = sumX / count
                val meanY = sumY / count
                var num = 0.0
                var den = 0.0
                for (st in eligible) {
                    val dx = (st.bounds.left + st.bounds.right) * 0.5 - meanX
                    val dy = st.bounds.bottom.toDouble() - meanY
                    num += dx * dy
                    den += dx * dx
                }
                if (den > (24.0 * density) * (24.0 * density)) {
                    val slope = num / den
                    val rawAngle = -atan(slope).toFloat()
                    val maxRad = Math.toRadians(10.0).toFloat()
                    angleRad = rawAngle.coerceIn(-maxRad, maxRad)
                }
            }
        }

        val after = transformStrokes(eligible, pivotX, pivotY, scale, angleRad)
        return CompactPlan(
            before = eligible,
            after = after,
            scale = scale,
            pivotX = pivotX,
            pivotY = pivotY,
            angleRad = angleRad
        )
    }

    fun interpolate(plan: CompactPlan, t: Float): List<InkStroke> {
        val clamped = t.coerceIn(0f, 1f)
        // Cubic ease-out
        val inv = 1f - clamped
        val ease = 1f - inv * inv * inv
        val s = 1f + (plan.scale - 1f) * ease
        val a = plan.angleRad * ease
        return transformStrokes(plan.before, plan.pivotX, plan.pivotY, s, a)
    }

    private fun transformStrokes(
        source: List<InkStroke>,
        pivotX: Float,
        pivotY: Float,
        scale: Float,
        angleRad: Float
    ): List<InkStroke> {
        val cosA = cos(angleRad)
        val sinA = sin(angleRad)
        return source.map { st ->
            val newPts = st.points.map { p ->
                val dx = (p.x - pivotX) * scale
                val dy = (p.y - pivotY) * scale
                val rx = pivotX + dx * cosA - dy * sinA
                val ry = pivotY + dx * sinA + dy * cosA
                p.copy(x = rx, y = ry)
            }
            val newWidth = (st.baseWidth * (0.35f + 0.65f * scale)).coerceIn(2.0f, 48f)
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
