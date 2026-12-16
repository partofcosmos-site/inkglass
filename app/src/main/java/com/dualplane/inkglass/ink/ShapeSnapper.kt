package com.dualplane.inkglass.ink

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Zero-ML analytic geometric recognizer (InkGlass v3.0.0):
 * - Hold-to-snap: Arrowhead hook snap, ±4.5° H/V axis-locked Straight Line,
 *   64-vertex centroid Circle, and axis-aligned Rectangle.
 * - Live Arrow builder (`buildArrowFromEndpoints`) for BrushType.ARROW.
 * - Laser-straight Highlighter auto-straightener (`tryStraightenHighlighter`).
 * Pure Kotlin math (zero Android dependencies, 100% JVM unit-testable).
 */
object ShapeSnapper {

    private const val AXIS_LOCK_RAD = 4.5 * PI / 180.0
    private const val HI_HORIZ_LOCK_RAD = 7.5 * PI / 180.0
    private const val ARROW_WING_RAD = 26.0 * PI / 180.0

    data class SnapResult(
        val points: List<StrokePoint>,
        val geometry: SnappedGeometry
    )

    /**
     * Legacy helper returning snapped StrokePoints (used by existing tests & callers).
     */
    fun trySnap(points: List<StrokePoint>, strokeWidth: Float = 7f): List<StrokePoint>? {
        return trySnapGeometry(points, strokeWidth)?.points
    }

    /**
     * Full geometry recognizer returning both StrokePoints (for eraser hit-testing)
     * and typed SnappedGeometry (for crisp vector rendering & SVG export).
     */
    fun trySnapGeometry(points: List<StrokePoint>, strokeWidth: Float = 7f): SnapResult? {
        if (points.size < 6) return null
        val arcLen = pathLength(points)
        if (arcLen < 60f) return null

        val first = points.first()
        val last = points.last()
        val chord = hypot(last.x - first.x, last.y - first.y)

        // 1. Arrowhead Hook Snap: straight shaft ending with a short backward barb
        trySnapArrowHook(points, strokeWidth)?.let { return it }

        // 2. Straight Line with ±4.5° horizontal/vertical axis magnet
        if (chord / arcLen >= 0.93f) {
            val maxDev = maxPerpendicularDeviation(points, first, last)
            if (maxDev / max(chord, 1f) <= 0.075f) {
                val (ex, ey) = applyAxisLock(first.x, first.y, last.x, last.y, AXIS_LOCK_RAD)
                val pts = listOf(
                    StrokePoint(first.x, first.y, 0.72f, first.timestampNs),
                    StrokePoint(ex, ey, 0.72f, last.timestampNs)
                )
                return SnapResult(pts, SnappedGeometry.Line(first.x, first.y, ex, ey))
            }
        }

        // Pure-Kotlin bounding box
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var sumX = 0f
        var sumY = 0f
        for (p in points) {
            if (p.x < minX) minX = p.x
            if (p.y < minY) minY = p.y
            if (p.x > maxX) maxX = p.x
            if (p.y > maxY) maxY = p.y
            sumX += p.x
            sumY += p.y
        }
        val width = maxX - minX
        val height = maxY - minY

        // Closure gate for Circle & Rectangle
        val diag = max(width, height).coerceAtLeast(1f)
        if (chord / diag > 0.28f) return null

        // 3. Circle (centroid radial fit, 64 crisp vertices)
        val cx = sumX / points.size
        val cy = sumY / points.size
        var sumR = 0f
        for (p in points) sumR += hypot(p.x - cx, p.y - cy)
        val meanR = sumR / points.size
        if (meanR > 18f) {
            var sqErr = 0f
            for (p in points) {
                val d = hypot(p.x - cx, p.y - cy) - meanR
                sqErr += d * d
            }
            val rmsRel = sqrt(sqErr / points.size) / meanR
            if (rmsRel <= 0.145f) {
                val steps = 64
                val out = ArrayList<StrokePoint>(steps + 1)
                for (i in 0..steps) {
                    val a = (2.0 * PI * i / steps).toFloat()
                    out.add(StrokePoint(cx + meanR * cos(a), cy + meanR * sin(a), 0.72f, last.timestampNs))
                }
                return SnapResult(out, SnappedGeometry.Circle(cx, cy, meanR))
            }
        }

        // 4. Rectangle (axis-aligned hull fit if points hug perimeter closely)
        var edgeDistSum = 0f
        for (p in points) {
            val dLeft = abs(p.x - minX)
            val dRight = abs(p.x - maxX)
            val dTop = abs(p.y - minY)
            val dBottom = abs(p.y - maxY)
            edgeDistSum += minOf(dLeft, dRight, dTop, dBottom)
        }
        val avgEdgeRel = (edgeDistSum / points.size) / diag
        if (avgEdgeRel <= 0.088f && width > 30f && height > 30f) {
            val t = last.timestampNs
            val out = listOf(
                StrokePoint(minX, minY, 0.72f, t),
                StrokePoint(maxX, minY, 0.72f, t),
                StrokePoint(maxX, maxY, 0.72f, t),
                StrokePoint(minX, maxY, 0.72f, t),
                StrokePoint(minX, minY, 0.72f, t)
            )
            return SnapResult(out, SnappedGeometry.Rectangle(minX, minY, maxX, maxY))
        }

        return null
    }

    /**
     * Detects a single-stroke arrow (straight shaft -> sharp backward hook/barb at tip).
     */
    private fun trySnapArrowHook(points: List<StrokePoint>, strokeWidth: Float): SnapResult? {
        if (points.size < 10) return null
        val first = points.first()
        var apexIdx = -1
        var maxDist = 0f
        for (i in 2 until points.size - 1) {
            val d = hypot(points[i].x - first.x, points[i].y - first.y)
            if (d > maxDist) {
                maxDist = d
                apexIdx = i
            }
        }
        if (apexIdx < 4 || apexIdx >= points.size - 2 || maxDist < 75f) return null

        val apex = points[apexIdx]
        val end = points.last()
        val tailLen = hypot(end.x - apex.x, end.y - apex.y)
        // Barb must be 12%..48% of shaft length
        if (tailLen < max(16f, maxDist * 0.12f) || tailLen > maxDist * 0.48f) return null

        // Shaft from first..apex must be straight
        val shaftPts = points.subList(0, apexIdx + 1)
        val shaftArc = pathLength(shaftPts)
        if (maxDist / max(shaftArc, 1f) < 0.90f) return null
        val shaftDev = maxPerpendicularDeviation(shaftPts, first, apex)
        if (shaftDev / maxDist > 0.09f) return null

        // Barb must turn sharply backward (> 105 deg from forward shaft direction)
        val sx = (apex.x - first.x) / maxDist
        val sy = (apex.y - first.y) / maxDist
        val bx = (end.x - apex.x) / tailLen
        val by = (end.y - apex.y) / tailLen
        val dot = sx * bx + sy * by
        if (dot > -0.25f) return null

        return buildArrowFromEndpoints(first, apex, strokeWidth)
    }

    /**
     * Constructs a crisp proportional vector arrow from [start] to [end] with ±4.5° H/V axis lock.
     */
    fun buildArrowFromEndpoints(start: StrokePoint, end: StrokePoint, strokeWidth: Float): SnapResult {
        val (ex, ey) = applyAxisLock(start.x, start.y, end.x, end.y, AXIS_LOCK_RAD)
        val dx = ex - start.x
        val dy = ey - start.y
        val len = hypot(dx, dy).coerceAtLeast(1f)
        val angle = atan2(dy.toDouble(), dx.toDouble())
        val headLen = minOf(max(18f, strokeWidth * 3.4f), len * 0.38f).coerceAtLeast(4f)

        val w1x = ex - (headLen * cos(angle - ARROW_WING_RAD)).toFloat()
        val w1y = ey - (headLen * sin(angle - ARROW_WING_RAD)).toFloat()
        val w2x = ex - (headLen * cos(angle + ARROW_WING_RAD)).toFloat()
        val w2y = ey - (headLen * sin(angle + ARROW_WING_RAD)).toFloat()

        val geom = SnappedGeometry.Arrow(start.x, start.y, ex, ey, w1x, w1y, w2x, w2y)
        val pts = listOf(
            StrokePoint(start.x, start.y, 0.72f, start.timestampNs),
            StrokePoint(ex, ey, 0.72f, end.timestampNs),
            StrokePoint(w1x, w1y, 0.72f, end.timestampNs),
            StrokePoint(ex, ey, 0.72f, end.timestampNs),
            StrokePoint(w2x, w2y, 0.72f, end.timestampNs)
        )
        return SnapResult(pts, geom)
    }

    /**
     * Laser-straight Highlighter auto-straightener:
     * - If stroke is roughly horizontal (±7.5°), snaps cleanly to exact mean-Y across text lines.
     * - If stroke is generally straight (chord/arc >= 0.88), straightens cleanly between endpoints.
     */
    fun tryStraightenHighlighter(points: List<StrokePoint>): List<StrokePoint>? {
        if (points.size < 4) return null
        val arcLen = pathLength(points)
        if (arcLen < 45f) return null
        val first = points.first()
        val last = points.last()
        val dx = last.x - first.x
        val dy = last.y - first.y
        val chord = hypot(dx, dy)
        if (chord / arcLen < 0.88f) return null

        val angle = abs(atan2(dy.toDouble(), dx.toDouble()))
        val nearHoriz = angle <= HI_HORIZ_LOCK_RAD || abs(angle - PI) <= HI_HORIZ_LOCK_RAD
        return if (nearHoriz) {
            var sumY = 0f
            for (p in points) sumY += p.y
            val meanY = sumY / points.size
            listOf(
                StrokePoint(first.x, meanY, 0.8f, first.timestampNs),
                StrokePoint(last.x, meanY, 0.8f, last.timestampNs)
            )
        } else {
            listOf(
                StrokePoint(first.x, first.y, 0.8f, first.timestampNs),
                StrokePoint(last.x, last.y, 0.8f, last.timestampNs)
            )
        }
    }

    private fun applyAxisLock(x1: Float, y1: Float, x2: Float, y2: Float, tolRad: Double): Pair<Float, Float> {
        val dx = x2 - x1
        val dy = y2 - y1
        if (hypot(dx, dy) < 20f) return x2 to y2
        val a = abs(atan2(dy.toDouble(), dx.toDouble()))
        return when {
            a <= tolRad || abs(a - PI) <= tolRad -> x2 to y1
            abs(a - PI / 2.0) <= tolRad -> x1 to y2
            else -> x2 to y2
        }
    }

    private fun pathLength(pts: List<StrokePoint>): Float {
        var len = 0f
        for (i in 1 until pts.size) {
            len += hypot(pts[i].x - pts[i - 1].x, pts[i].y - pts[i - 1].y)
        }
        return len
    }

    private fun maxPerpendicularDeviation(pts: List<StrokePoint>, a: StrokePoint, b: StrokePoint): Float {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val len = hypot(dx, dy).coerceAtLeast(1f)
        var maxD = 0f
        for (p in pts) {
            val d = abs(dy * p.x - dx * p.y + b.x * a.y - b.y * a.x) / len
            if (d > maxD) maxD = d
        }
        return maxD
    }
}
