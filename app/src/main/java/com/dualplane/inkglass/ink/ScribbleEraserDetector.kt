package com.dualplane.inkglass.ink

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Context-Aware Intersection + Segment-Crossing Scribble-to-Erase Engine (InkGlass v14.3.0).
 *
 * Unlike naive geometry-only heuristics that misfire on cursive letters (m, w, M, W, Z, 8)
 * or miss natural horizontal scratch-outs across a word, this engine uses a 2-stage pipeline:
 *
 *  Stage 1 — dp-normalized kinematic leg segmentation:
 *    Resamples the stroke at 6dp intervals and detects sharp back-and-forth zig-zag reversals
 *    (turn angle > 115 deg, dot < -0.42f, min leg >= 8dp). Requires >= 2 reversals (3+ legs).
 *
 *  Stage 2 — True 2D Segment-Segment Intersection against existing canvas ink:
 *    Catches fast 120Hz S Pen strokes even when consecutive sample points jump across a thin line.
 *    A stroke is erased ONLY when the scribble genuinely crosses existing ink across multiple
 *    distinct zig-zag legs (never in empty space, never on a single accidental brush, and never
 *    on ultra-fresh strokes < 260ms old like crossing a 't' or 'x').
 */
object ScribbleEraserDetector {

    data class ScratchOutResult(
        val erasedStrokes: List<InkStroke>,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float
    )

    private data class ResampledPt(val x: Float, val y: Float)

    private data class ZigZagLeg(
        val pts: List<ResampledPt>,
        val minX: Float,
        val minY: Float,
        val maxX: Float,
        val maxY: Float
    )

    /**
     * Context-aware evaluation against the live canvas strokes.
     * Returns a [ScratchOutResult] with the exact strokes to erase and their union bounds,
     * or null if the gesture should be kept as normal handwriting.
     */
    fun evaluateScratchOut(
        scribblePoints: List<StrokePoint>,
        existingStrokes: List<InkStroke>,
        density: Float = 1f,
        nowUptimeMs: Long = Long.MAX_VALUE,
        hitMarginPx: Float = 14f * density.coerceAtLeast(1f)
    ): ScratchOutResult? {
        if (scribblePoints.size < 5 || existingStrokes.isEmpty()) return null
        val dp = density.coerceAtLeast(1f)

        val durationMs = (scribblePoints.last().timestampNs - scribblePoints.first().timestampNs) / 1_000_000L
        if (durationMs < 60L || durationMs > 1800L) return null

        var sMinX = Float.MAX_VALUE
        var sMinY = Float.MAX_VALUE
        var sMaxX = -Float.MAX_VALUE
        var sMaxY = -Float.MAX_VALUE
        var arcLen = 0f

        for (i in scribblePoints.indices) {
            val pt = scribblePoints[i]
            if (pt.x < sMinX) sMinX = pt.x
            if (pt.y < sMinY) sMinY = pt.y
            if (pt.x > sMaxX) sMaxX = pt.x
            if (pt.y > sMaxY) sMaxY = pt.y
            if (i > 0) {
                arcLen += hypot(pt.x - scribblePoints[i - 1].x, pt.y - scribblePoints[i - 1].y)
            }
        }

        val width = sMaxX - sMinX
        val height = sMaxY - sMinY
        val diag = hypot(width, height)
        if (diag < 16f * dp) return null
        if (arcLen < max(48f * dp, diag * 1.95f)) return null

        val legs = extractZigZagLegs(scribblePoints, dp)
        if (legs.size < 3) return null // Need >= 2 sharp reversals (3+ back-and-forth legs)

        val margin = hitMarginPx.coerceAtLeast(10f * dp)
        val boxLeft = sMinX - margin
        val boxTop = sMinY - margin
        val boxRight = sMaxX + margin
        val boxBottom = sMaxY + margin

        val directHits = ArrayList<InkStroke>()
        val secondaryHits = ArrayList<Pair<InkStroke, Int>>()
        val globalHitLegs = HashSet<Int>()
        var hasStrongSingleStrokeHit = false

        for (existing in existingStrokes) {
            if (existing.snapped is SnappedGeometry.SpotlightRect) continue
            if (nowUptimeMs != Long.MAX_VALUE && (nowUptimeMs - existing.createdAtMs) < 260L) continue

            val existingPts = extractStrokePolyline(existing)
            if (existingPts.isEmpty()) continue

            // Fast AABB reject
            var eMinX = Float.MAX_VALUE
            var eMinY = Float.MAX_VALUE
            var eMaxX = -Float.MAX_VALUE
            var eMaxY = -Float.MAX_VALUE
            var insideCount = 0
            for (ep in existingPts) {
                if (ep.x < eMinX) eMinX = ep.x
                if (ep.y < eMinY) eMinY = ep.y
                if (ep.x > eMaxX) eMaxX = ep.x
                if (ep.y > eMaxY) eMaxY = ep.y
                if (ep.x >= boxLeft && ep.x <= boxRight &&
                    ep.y >= boxTop && ep.y <= boxBottom
                ) {
                    insideCount++
                }
            }
            if (eMaxX < boxLeft || eMinX > boxRight ||
                eMaxY < boxTop || eMinY > boxBottom
            ) {
                continue
            }

            val overlapRatio = insideCount.toFloat() / existingPts.size.toFloat()
            val strokeMargin = max(margin, existing.baseWidth * 0.75f + 6f * dp)
            var distinctLegsHit = 0

            for (legIdx in legs.indices) {
                val leg = legs[legIdx]
                if (leg.maxX + strokeMargin < eMinX || leg.minX - strokeMargin > eMaxX ||
                    leg.maxY + strokeMargin < eMinY || leg.minY - strokeMargin > eMaxY
                ) {
                    continue
                }
                if (legIntersectsPolyline(leg.pts, existingPts, strokeMargin)) {
                    distinctLegsHit++
                    globalHitLegs.add(legIdx)
                }
            }

            if (distinctLegsHit >= 2) {
                directHits.add(existing)
                hasStrongSingleStrokeHit = true
            } else if (distinctLegsHit == 1 && overlapRatio >= 0.50f) {
                // Small letter/dot/stroke fully covered inside a multi-pass word scratch-out
                secondaryHits.add(existing to distinctLegsHit)
            }
        }

        // Confidence gate:
        // - Either >= 1 stroke was crossed by 2+ distinct zig-zag legs (single letter/symbol scratch-out),
        // - OR >= 2 strokes in a word were crossed across >= 3 distinct zig-zag legs (horizontal word scratch-out).
        val multiStrokeWordScratch = (directHits.size + secondaryHits.size) >= 2 && globalHitLegs.size >= 3
        if (!hasStrongSingleStrokeHit && !multiStrokeWordScratch) {
            return null
        }

        val erased = ArrayList<InkStroke>(directHits.size + secondaryHits.size)
        erased.addAll(directHits)
        for ((st, _) in secondaryHits) {
            erased.add(st)
        }
        if (erased.isEmpty()) return null

        return ScratchOutResult(
            erasedStrokes = erased,
            left = sMinX,
            top = sMinY,
            right = sMaxX,
            bottom = sMaxY
        )
    }

    /**
     * Standalone geometry-only scratch-out check (used when no canvas context is supplied).
     * Rejects advancing cursive letters (m, w, M, W, mmmm) while accepting dense overlapping scribbles.
     */
    fun isScratchOut(points: List<StrokePoint>, density: Float = 1f): Boolean {
        if (points.size < 8) return false
        val dp = density.coerceAtLeast(1f)
        val durationMs = (points.last().timestampNs - points.first().timestampNs) / 1_000_000L
        if (durationMs < 75L || durationMs > 1600L) return false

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
        if (diag < 20f * dp) return false
        if (arcLen < max(100f * dp, diag * 2.8f)) return false

        val netDrift = hypot(points.last().x - points.first().x, points.last().y - points.first().y)
        if (netDrift > arcLen * 0.32f) return false

        val legs = extractZigZagLegs(points, dp)
        if (legs.size < 4) return false // >= 3 sharp reversals

        val horizontalDominant = width >= height
        var overlappingPairs = 0
        for (i in 1 until legs.size) {
            val a0 = if (horizontalDominant) legs[i - 1].minX else legs[i - 1].minY
            val a1 = if (horizontalDominant) legs[i - 1].maxX else legs[i - 1].maxY
            val b0 = if (horizontalDominant) legs[i].minX else legs[i].minY
            val b1 = if (horizontalDominant) legs[i].maxX else legs[i].maxY
            val overlap = min(a1, b1) - max(a0, b0)
            val minLen = max(1f, min(a1 - a0, b1 - b0))
            if (overlap >= minLen * 0.40f) {
                overlappingPairs++
            }
        }
        return overlappingPairs >= 2
    }

    private fun extractZigZagLegs(points: List<StrokePoint>, dp: Float): List<ZigZagLeg> {
        val minStepPx = 6f * dp
        val resampled = ArrayList<ResampledPt>(points.size)
        resampled.add(ResampledPt(points[0].x, points[0].y))
        var lastX = points[0].x
        var lastY = points[0].y

        for (i in 1 until points.size) {
            val pt = points[i]
            val d = hypot(pt.x - lastX, pt.y - lastY)
            if (d >= minStepPx || i == points.lastIndex) {
                resampled.add(ResampledPt(pt.x, pt.y))
                lastX = pt.x
                lastY = pt.y
            }
        }
        if (resampled.size < 3) return emptyList()

        val legs = ArrayList<ZigZagLeg>(10)
        var currentPts = ArrayList<ResampledPt>()
        currentPts.add(resampled[0])
        var prevUx = 0f
        var prevUy = 0f
        var hasDir = false
        var currentLegLen = 0f
        val minLegBeforeTurnPx = 8f * dp

        for (i in 1 until resampled.size) {
            val a = resampled[i - 1]
            val b = resampled[i]
            val dx = b.x - a.x
            val dy = b.y - a.y
            val seg = hypot(dx, dy)
            if (seg < 1e-3f) continue
            val ux = dx / seg
            val uy = dy / seg

            if (hasDir) {
                val dot = prevUx * ux + prevUy * uy
                if (dot < -0.42f && currentLegLen >= minLegBeforeTurnPx) {
                    // Sharp reversal (> 115 deg): finalize current leg at apex `a`
                    legs.add(buildLeg(currentPts))
                    currentPts = ArrayList()
                    currentPts.add(a)
                    currentPts.add(b)
                    currentLegLen = seg
                    prevUx = ux
                    prevUy = uy
                } else {
                    currentPts.add(b)
                    currentLegLen += seg
                    if (dot < 0.75f) {
                        prevUx = ux
                        prevUy = uy
                    }
                }
            } else {
                currentPts.add(b)
                currentLegLen += seg
                prevUx = ux
                prevUy = uy
                hasDir = true
            }
        }
        if (currentPts.size >= 2) {
            legs.add(buildLeg(currentPts))
        }
        return legs
    }

    private fun buildLeg(pts: List<ResampledPt>): ZigZagLeg {
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (p in pts) {
            if (p.x < minX) minX = p.x
            if (p.y < minY) minY = p.y
            if (p.x > maxX) maxX = p.x
            if (p.y > maxY) maxY = p.y
        }
        return ZigZagLeg(pts, minX, minY, maxX, maxY)
    }

    private fun extractStrokePolyline(stroke: InkStroke): List<ResampledPt> {
        val snap = stroke.snapped
        if (snap != null) {
            return when (snap) {
                is SnappedGeometry.Line -> listOf(
                    ResampledPt(snap.x1, snap.y1),
                    ResampledPt(snap.x2, snap.y2)
                )
                is SnappedGeometry.Arrow -> listOf(
                    ResampledPt(snap.x1, snap.y1),
                    ResampledPt(snap.x2, snap.y2)
                )
                is SnappedGeometry.Rectangle -> listOf(
                    ResampledPt(snap.left, snap.top),
                    ResampledPt(snap.right, snap.top),
                    ResampledPt(snap.right, snap.bottom),
                    ResampledPt(snap.left, snap.bottom),
                    ResampledPt(snap.left, snap.top)
                )
                is SnappedGeometry.RedactRect -> listOf(
                    ResampledPt(snap.left, snap.top),
                    ResampledPt(snap.right, snap.top),
                    ResampledPt(snap.right, snap.bottom),
                    ResampledPt(snap.left, snap.bottom),
                    ResampledPt(snap.left, snap.top)
                )
                is SnappedGeometry.Circle -> {
                    val out = ArrayList<ResampledPt>(17)
                    for (k in 0..16) {
                        val a = (k * Math.PI * 2.0 / 16.0)
                        out.add(
                            ResampledPt(
                                snap.cx + (kotlin.math.cos(a) * snap.radius).toFloat(),
                                snap.cy + (kotlin.math.sin(a) * snap.radius).toFloat()
                            )
                        )
                    }
                    out
                }
                is SnappedGeometry.CalloutBadge -> listOf(
                    ResampledPt(snap.cx, snap.cy),
                    ResampledPt(snap.targetX, snap.targetY)
                )
                is SnappedGeometry.SpotlightRect -> emptyList()
            }
        }
        if (stroke.points.isEmpty()) return emptyList()
        // Downsample long freehand strokes lightly for O(1) microsecond intersection checks
        val step = if (stroke.points.size > 48) 2 else 1
        val out = ArrayList<ResampledPt>((stroke.points.size / step) + 2)
        var i = 0
        while (i < stroke.points.size) {
            val p = stroke.points[i]
            out.add(ResampledPt(p.x, p.y))
            i += step
        }
        val last = stroke.points.last()
        if (out.last().x != last.x || out.last().y != last.y) {
            out.add(ResampledPt(last.x, last.y))
        }
        return out
    }

    private fun legIntersectsPolyline(
        legPts: List<ResampledPt>,
        targetPts: List<ResampledPt>,
        marginPx: Float
    ): Boolean {
        val marginSq = marginPx * marginPx
        if (targetPts.size == 1) {
            val tp = targetPts[0]
            for (i in 1 until legPts.size) {
                if (pointToSegmentDistSq(tp.x, tp.y, legPts[i - 1].x, legPts[i - 1].y, legPts[i].x, legPts[i].y) <= marginSq) {
                    return true
                }
            }
            return false
        }

        for (i in 1 until legPts.size) {
            val ax = legPts[i - 1].x
            val ay = legPts[i - 1].y
            val bx = legPts[i].x
            val by = legPts[i].y
            val segMinX = min(ax, bx) - marginPx
            val segMaxX = max(ax, bx) + marginPx
            val segMinY = min(ay, by) - marginPx
            val segMaxY = max(ay, by) + marginPx

            for (j in 1 until targetPts.size) {
                val cx = targetPts[j - 1].x
                val cy = targetPts[j - 1].y
                val dx = targetPts[j].x
                val dy = targetPts[j].y

                if (max(cx, dx) < segMinX || min(cx, dx) > segMaxX ||
                    max(cy, dy) < segMinY || min(cy, dy) > segMaxY
                ) {
                    continue
                }

                if (segmentsIntersect(ax, ay, bx, by, cx, cy, dx, dy)) {
                    return true
                }
                if (pointToSegmentDistSq(cx, cy, ax, ay, bx, by) <= marginSq ||
                    pointToSegmentDistSq(dx, dy, ax, ay, bx, by) <= marginSq ||
                    pointToSegmentDistSq(ax, ay, cx, cy, dx, dy) <= marginSq ||
                    pointToSegmentDistSq(bx, by, cx, cy, dx, dy) <= marginSq
                ) {
                    return true
                }
            }
        }
        return false
    }

    private fun segmentsIntersect(
        ax: Float, ay: Float, bx: Float, by: Float,
        cx: Float, cy: Float, dx: Float, dy: Float
    ): Boolean {
        val d1 = cross(cx, cy, dx, dy, ax, ay)
        val d2 = cross(cx, cy, dx, dy, bx, by)
        val d3 = cross(ax, ay, bx, by, cx, cy)
        val d4 = cross(ax, ay, bx, by, dx, dy)
        if (((d1 > 0f && d2 < 0f) || (d1 < 0f && d2 > 0f)) &&
            ((d3 > 0f && d4 < 0f) || (d3 < 0f && d4 > 0f))
        ) {
            return true
        }
        return (abs(d1) < 1e-4f && onSegment(cx, cy, dx, dy, ax, ay)) ||
            (abs(d2) < 1e-4f && onSegment(cx, cy, dx, dy, bx, by)) ||
            (abs(d3) < 1e-4f && onSegment(ax, ay, bx, by, cx, cy)) ||
            (abs(d4) < 1e-4f && onSegment(ax, ay, bx, by, dx, dy))
    }

    private fun cross(ax: Float, ay: Float, bx: Float, by: Float, px: Float, py: Float): Float =
        (bx - ax) * (py - ay) - (by - ay) * (px - ax)

    private fun onSegment(ax: Float, ay: Float, bx: Float, by: Float, px: Float, py: Float): Boolean =
        px >= min(ax, bx) - 1e-3f && px <= max(ax, bx) + 1e-3f &&
            py >= min(ay, by) - 1e-3f && py <= max(ay, by) + 1e-3f

    private fun pointToSegmentDistSq(
        px: Float, py: Float,
        ax: Float, ay: Float,
        bx: Float, by: Float
    ): Float {
        val abx = bx - ax
        val aby = by - ay
        val lenSq = abx * abx + aby * aby
        if (lenSq < 1e-5f) {
            val dx = px - ax
            val dy = py - ay
            return dx * dx + dy * dy
        }
        val t = (((px - ax) * abx + (py - ay) * aby) / lenSq).coerceIn(0f, 1f)
        val projX = ax + t * abx
        val projY = ay + t * aby
        val dx = px - projX
        val dy = py - projY
        return dx * dx + dy * dy
    }
}
