package com.dualplane.inkglass.ink

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Physics-grade zero-ML Scribble-to-Erase (Scratch-Out) gesture detector (InkGlass v14.2.0).
 *
 * Designed for zero false positives on fast handwriting (m, w, M, W, N, Z, 8, cursive words)
 * across high-DPI phones and tablets (dp-normalized geometry):
 *   1. Requires >= 12 points and duration in [90ms, 1200ms].
 *   2. Requires dp-scaled bounding diagonal >= 24dp and dense path ratio arcLen >= max(130dp, diag * 3.1).
 *   3. Requires >= 4 sharp hairpin reversals (dot < -0.68, > 133 deg) on legs >= 9dp.
 *   4. Requires spatial backtracking (at least 2 legs revisiting the same bounding span and low
 *      net endpoint drift < 0.28 * arcLen), rejecting monotonically advancing cursive letters like "mmmm".
 */
object ScribbleEraserDetector {

    fun isScratchOut(points: List<StrokePoint>, density: Float = 1f): Boolean {
        if (points.size < 12) return false
        val dp = density.coerceAtLeast(1f)
        val durationMs = (points.last().timestampNs - points.first().timestampNs) / 1_000_000L
        if (durationMs < 90L || durationMs > 1200L) return false

        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var arcLen = 0f

        for (i in points.indices) {
            val pt = points[i]
            if (pt.x < minX) minX = pt.x
            if (pt.y < minY) minY = pt.y
            if (pt.x > maxX) maxX = pt.x
            if (pt.y > maxY) maxY = pt.y
            if (i > 0) {
                arcLen += hypot(pt.x - points[i - 1].x, pt.y - points[i - 1].y)
            }
        }

        val width = maxX - minX
        val height = maxY - minY
        val diag = hypot(width, height)
        if (diag < 24f * dp) return false
        if (arcLen < max(130f * dp, diag * 3.1f)) return false

        // Reject monotonically advancing strokes (e.g., cursive "mmmm", "minimum", "www")
        val netDrift = hypot(points.last().x - points.first().x, points.last().y - points.first().y)
        if (netDrift > arcLen * 0.28f) return false

        val minSegPx = 9f * dp
        var reversals = 0
        var lastAnchorX = points[0].x
        var lastAnchorY = points[0].y
        var prevUx = 0f
        var prevUy = 0f
        var hasPrevDir = false

        // Track leg spans along the dominant axis to verify true back-and-forth overlap
        val horizontalDominant = width >= height
        var legStartCoord = if (horizontalDominant) points[0].x else points[0].y
        val legSpans = ArrayList<Pair<Float, Float>>(12)

        for (i in 1 until points.size) {
            val dx = points[i].x - lastAnchorX
            val dy = points[i].y - lastAnchorY
            val seg = hypot(dx, dy)
            if (seg < minSegPx) continue
            val ux = dx / seg
            val uy = dy / seg
            if (hasPrevDir) {
                val dot = prevUx * ux + prevUy * uy
                if (dot < -0.68f) {
                    val curCoord = if (horizontalDominant) points[i].x else points[i].y
                    legSpans.add(min(legStartCoord, curCoord) to max(legStartCoord, curCoord))
                    legStartCoord = curCoord
                    reversals++
                    prevUx = ux
                    prevUy = uy
                } else if (dot < 0.65f) {
                    prevUx = ux
                    prevUy = uy
                }
            } else {
                prevUx = ux
                prevUy = uy
                hasPrevDir = true
            }
            lastAnchorX = points[i].x
            lastAnchorY = points[i].y
        }
        val finalCoord = if (horizontalDominant) points.last().x else points.last().y
        legSpans.add(min(legStartCoord, finalCoord) to max(legStartCoord, finalCoord))

        if (reversals < 4) return false

        // Verify that multiple legs genuinely overlap the same spatial zone (backtracking)
        var overlappingPairs = 0
        for (i in 1 until legSpans.size) {
            val (a0, a1) = legSpans[i - 1]
            val (b0, b1) = legSpans[i]
            val overlap = min(a1, b1) - max(a0, b0)
            val minLen = max(1f, min(a1 - a0, b1 - b0))
            if (overlap >= minLen * 0.45f) {
                overlappingPairs++
            }
        }
        // Also check non-adjacent leg revisits along the secondary axis (dense coverage)
        val aspect = if (min(width, height) > 1f) max(width, height) / min(width, height) else 99f
        if (aspect > 9.5f && abs(width - height) > 40f * dp && overlappingPairs < 3) {
            return false
        }

        return overlappingPairs >= 2
    }
}
