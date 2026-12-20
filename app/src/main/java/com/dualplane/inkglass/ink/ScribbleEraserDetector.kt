package com.dualplane.inkglass.ink

import kotlin.math.hypot
import kotlin.math.max

/**
 * Pure-Kotlin zero-ML Scribble-to-Erase (Scratch-Out) gesture detector (InkGlass v12.0.0).
 * Recognizes rapid back-and-forth zig-zag scribbles drawn with a finger or stylus over existing ink
 * (>= 3 sharp direction reversals within 850ms, compact high-density path) without false-triggering
 * on normal handwriting, circles, lines, or smooth waves.
 */
object ScribbleEraserDetector {

    fun isScratchOut(points: List<StrokePoint>): Boolean {
        if (points.size < 8) return false
        val durationMs = (points.last().timestampNs - points.first().timestampNs) / 1_000_000L
        if (durationMs > 850L) return false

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

        val diag = hypot(maxX - minX, maxY - minY)
        if (diag < 26f || arcLen < max(110f, diag * 1.75f)) return false

        var reversals = 0
        var lastAnchorX = points[0].x
        var lastAnchorY = points[0].y
        var prevUx = 0f
        var prevUy = 0f
        var hasPrevDir = false

        for (i in 1 until points.size) {
            val dx = points[i].x - lastAnchorX
            val dy = points[i].y - lastAnchorY
            val seg = hypot(dx, dy)
            if (seg < 10f) continue
            val ux = dx / seg
            val uy = dy / seg
            if (hasPrevDir) {
                val dot = prevUx * ux + prevUy * uy
                if (dot < -0.35f) {
                    reversals++
                    prevUx = ux
                    prevUy = uy
                } else if (dot < 0.7f) {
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

        return reversals >= 3
    }
}
