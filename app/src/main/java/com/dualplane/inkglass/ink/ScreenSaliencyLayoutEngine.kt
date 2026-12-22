package com.dualplane.inkglass.ink

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * InkGlass v13.0.0 - Sub-15ms On-Device Vision-Saliency & Whitespace Auto-Layout Engine.
 *
 * Computes a compact 2D visual-density occupancy grid from a downscaled screen capture
 * (edge-gradient energy + local luminance variance) in <10ms on ARM64 with zero network calls.
 * When a user writes a large note over busy lecture slides, video text, or dense UI, this engine
 * finds the closest open blank margin / dark letterbox pocket (avoiding existing ink strokes)
 * so SmartCompactEngine can smoothly scale AND glide the note into open space.
 *
 * Pure-Kotlin core (IntArray + FloatArray) for deterministic JVM unit testing without Robolectric.
 */
object ScreenSaliencyLayoutEngine {

    data class OccupancyGrid(
        val cols: Int,
        val rows: Int,
        val screenW: Int,
        val screenH: Int,
        val busyScores: FloatArray,
        val capturedAtMs: Long = 0L,
        val computeMs: Long = 0L
    ) {
        fun cellBusy(col: Int, row: Int): Float {
            if (col < 0 || col >= cols || row < 0 || row >= rows) return 1f
            return busyScores[row * cols + col]
        }

        fun regionBusyness(left: Float, top: Float, right: Float, bottom: Float): Pair<Float, Float> {
            if (screenW <= 0 || screenH <= 0 || cols <= 0 || rows <= 0) return 0f to 0f
            val c0 = ((left / screenW) * cols).toInt().coerceIn(0, cols - 1)
            val c1 = ((right / screenW) * cols).toInt().coerceIn(c0, cols - 1)
            val r0 = ((top / screenH) * rows).toInt().coerceIn(0, rows - 1)
            val r1 = ((bottom / screenH) * rows).toInt().coerceIn(r0, rows - 1)
            var sum = 0f
            var peak = 0f
            var count = 0
            for (r in r0..r1) {
                val base = r * cols
                for (c in c0..c1) {
                    val v = busyScores[base + c]
                    sum += v
                    if (v > peak) peak = v
                    count++
                }
            }
            val mean = if (count > 0) sum / count else 0f
            return mean to peak
        }
    }

    data class PlacementSlot(
        val targetLeft: Float,
        val targetTop: Float,
        val dx: Float,
        val dy: Float,
        val inPlaceBusy: Float,
        val targetBusy: Float,
        val movedToWhitespace: Boolean
    )

    /**
     * Downscales a hardware/software screen capture to ~96x160 (or 160x96 in landscape) and
     * builds a 24x40 (or 40x24) occupancy grid in <10ms.
     */
    fun fromBitmap(bitmap: Bitmap, screenW: Int, screenH: Int, capturedAtMs: Long = System.currentTimeMillis()): OccupancyGrid {
        val t0 = System.nanoTime()
        val landscape = screenW > screenH
        val sampleW = if (landscape) 160 else 96
        val sampleH = if (landscape) 96 else 160
        val cols = if (landscape) 36 else 22
        val rows = if (landscape) 22 else 36

        val scaled = if (bitmap.width == sampleW && bitmap.height == sampleH) {
            bitmap
        } else {
            Bitmap.createScaledBitmap(bitmap, sampleW, sampleH, false)
        }
        val pixels = IntArray(sampleW * sampleH)
        scaled.getPixels(pixels, 0, sampleW, 0, 0, sampleW, sampleH)
        if (scaled !== bitmap) scaled.recycle()

        val grid = fromArgbPixels(
            pixels = pixels,
            bmpW = sampleW,
            bmpH = sampleH,
            screenW = screenW,
            screenH = screenH,
            cols = cols,
            rows = rows,
            capturedAtMs = capturedAtMs
        )
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        return grid.copy(computeMs = elapsedMs)
    }

    /**
     * Pure-Kotlin saliency analyzer: computes per-cell Sobel/gradient edge density + local
     * luminance spread from raw ARGB_8888 pixels. Flat regions (black letterbox bars, blank
     * PDF/slide margins, uniform canvas) score near 0.0; text, formulas, UI chrome, and faces
     * score 0.45..1.0.
     */
    fun fromArgbPixels(
        pixels: IntArray,
        bmpW: Int,
        bmpH: Int,
        screenW: Int,
        screenH: Int,
        cols: Int = 22,
        rows: Int = 36,
        capturedAtMs: Long = 0L
    ): OccupancyGrid {
        val t0 = System.nanoTime()
        val safeCols = cols.coerceAtLeast(4)
        val safeRows = rows.coerceAtLeast(4)
        val scores = FloatArray(safeCols * safeRows)
        if (pixels.size < bmpW * bmpH || bmpW < 2 || bmpH < 2) {
            return OccupancyGrid(safeCols, safeRows, screenW, screenH, scores, capturedAtMs, 0L)
        }

        // Fast integer luma plane: Y = (77*R + 150*G + 29*B) >> 8
        val luma = IntArray(bmpW * bmpH)
        for (i in 0 until bmpW * bmpH) {
            val argb = pixels[i]
            val r = (argb ushr 16) and 0xFF
            val g = (argb ushr 8) and 0xFF
            val b = argb and 0xFF
            luma[i] = (77 * r + 150 * g + 29 * b) ushr 8
        }

        for (r in 0 until safeRows) {
            val y0 = (r * bmpH) / safeRows
            val y1 = (((r + 1) * bmpH) / safeRows).coerceAtLeast(y0 + 1).coerceAtMost(bmpH)
            for (c in 0 until safeCols) {
                val x0 = (c * bmpW) / safeCols
                val x1 = (((c + 1) * bmpW) / safeCols).coerceAtLeast(x0 + 1).coerceAtMost(bmpW)

                var edgeSum = 0
                var minY = 255
                var maxY = 0
                var count = 0
                for (y in y0 until y1) {
                    val rowOff = y * bmpW
                    val nextRowOff = min(y + 1, bmpH - 1) * bmpW
                    for (x in x0 until x1) {
                        val yVal = luma[rowOff + x]
                        if (yVal < minY) minY = yVal
                        if (yVal > maxY) maxY = yVal
                        val rightY = luma[rowOff + min(x + 1, bmpW - 1)]
                        val downY = luma[nextRowOff + x]
                        edgeSum += abs(yVal - rightY) + abs(yVal - downY)
                        count++
                    }
                }
                val meanEdge = if (count > 0) edgeSum.toFloat() / count.toFloat() else 0f
                val spread = (maxY - minY).toFloat()
                // Text & busy slides have meanEdge >= 16..45 and spread >= 50..200.
                // Uniform margins / letterbox bars have meanEdge < 4 and spread < 14.
                val edgeNorm = ((meanEdge - 4f) / 28f).coerceIn(0f, 1f)
                val spreadNorm = ((spread - 14f) / 90f).coerceIn(0f, 1f)
                var busy = (edgeNorm * 0.68f + spreadNorm * 0.32f).coerceIn(0f, 1f)

                // Soft-penalize extreme status bar (top 4%) and gesture/dock strip (bottom 8%)
                val yFrac = (r + 0.5f) / safeRows.toFloat()
                if (yFrac < 0.045f || yFrac > 0.91f) {
                    busy = max(busy, 0.72f)
                }
                scores[r * safeCols + c] = busy
            }
        }

        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        return OccupancyGrid(safeCols, safeRows, screenW, screenH, scores, capturedAtMs, elapsedMs)
    }

    /**
     * Finds the nearest clean whitespace pocket for a compacted handwriting cluster.
     * - If the in-place position is already clean (< 0.22 busy) and free of ink collisions,
     *   keeps it in place (dx = 0, dy = 0) to avoid surprising movement.
     * - If written over busy slide text/video content, slides to the closest open margin pocket
     *   that does not collide with existing strokes.
     */
    fun findBestSlot(
        grid: OccupancyGrid,
        clusterLeft: Float,
        clusterTop: Float,
        targetW: Float,
        targetH: Float,
        existingStrokeBoxes: List<FloatArray>,
        density: Float
    ): PlacementSlot {
        val sw = grid.screenW.toFloat()
        val sh = grid.screenH.toFloat()
        if (sw <= 1f || sh <= 1f || targetW <= 1f || targetH <= 1f) {
            return PlacementSlot(clusterLeft, clusterTop, 0f, 0f, 0f, 0f, false)
        }

        val pad = 10f * density
        val safeLeft = 12f * density
        val safeTop = max(sh * 0.055f, 24f * density)
        val safeRight = (sw - 12f * density - targetW).coerceAtLeast(safeLeft)
        val safeBottom = (sh * 0.89f - targetH).coerceAtLeast(safeTop)

        val clampedInPlaceX = clusterLeft.coerceIn(safeLeft, safeRight)
        val clampedInPlaceY = clusterTop.coerceIn(safeTop, safeBottom)
        val (inMean, inPeak) = grid.regionBusyness(
            clampedInPlaceX, clampedInPlaceY,
            clampedInPlaceX + targetW, clampedInPlaceY + targetH
        )
        val inPlaceBusy = inMean * 0.65f + inPeak * 0.35f
        val inPlaceCollides = collidesWithInk(
            clampedInPlaceX, clampedInPlaceY,
            clampedInPlaceX + targetW, clampedInPlaceY + targetH,
            existingStrokeBoxes, pad
        )

        // Already sitting in clean whitespace and not colliding with existing ink -> stay put!
        if (inPlaceBusy < 0.22f && !inPlaceCollides) {
            return PlacementSlot(
                targetLeft = clusterLeft,
                targetTop = clusterTop,
                dx = 0f,
                dy = 0f,
                inPlaceBusy = inPlaceBusy,
                targetBusy = inPlaceBusy,
                movedToWhitespace = false
            )
        }

        val maxDim = max(sw, sh)
        val maxGlideDist = maxDim * 0.58f
        val cellW = sw / grid.cols.toFloat()
        val cellH = sh / grid.rows.toFloat()

        var bestCost = Float.MAX_VALUE
        var bestX = clampedInPlaceX
        var bestY = clampedInPlaceY
        var bestBusy = inPlaceBusy
        var foundCleaner = false

        val originCx = clusterLeft + targetW * 0.5f
        val originCy = clusterTop + targetH * 0.5f

        for (r in 1 until grid.rows - 1) {
            val candY = (r * cellH).coerceIn(safeTop, safeBottom)
            if (candY + targetH > sh * 0.90f) continue
            for (c in 0 until grid.cols) {
                val candX = (c * cellW).coerceIn(safeLeft, safeRight)
                if (candX + targetW > sw - 8f * density) continue

                val dist = hypot(
                    ((candX + targetW * 0.5f) - originCx).toDouble(),
                    ((candY + targetH * 0.5f) - originCy).toDouble()
                ).toFloat()
                if (dist > maxGlideDist) continue

                if (collidesWithInk(candX, candY, candX + targetW, candY + targetH, existingStrokeBoxes, pad)) {
                    continue
                }

                val (meanB, peakB) = grid.regionBusyness(candX, candY, candX + targetW, candY + targetH)
                val busy = meanB * 0.65f + peakB * 0.35f
                if (busy > 0.28f) continue

                // Prefer clean open space that is close to where the user wrote
                val distCost = 0.30f * (dist / maxDim)
                val cost = busy + distCost
                if (cost < bestCost) {
                    bestCost = cost
                    bestX = candX
                    bestY = candY
                    bestBusy = busy
                    foundCleaner = true
                }
            }
        }

        // Only move if the destination is meaningfully cleaner than staying in-place
        val improvement = inPlaceBusy - bestBusy
        val moved = foundCleaner && (improvement >= 0.14f || (inPlaceCollides && bestBusy <= 0.25f))
        return if (moved) {
            PlacementSlot(
                targetLeft = bestX,
                targetTop = bestY,
                dx = bestX - clusterLeft,
                dy = bestY - clusterTop,
                inPlaceBusy = inPlaceBusy,
                targetBusy = bestBusy,
                movedToWhitespace = true
            )
        } else {
            PlacementSlot(
                targetLeft = clusterLeft,
                targetTop = clusterTop,
                dx = 0f,
                dy = 0f,
                inPlaceBusy = inPlaceBusy,
                targetBusy = inPlaceBusy,
                movedToWhitespace = false
            )
        }
    }

    private fun collidesWithInk(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        existingBoxes: List<FloatArray>,
        pad: Float
    ): Boolean {
        for (b in existingBoxes) {
            if (b.size < 4) continue
            val overlaps = left < b[2] + pad && right > b[0] - pad && top < b[3] + pad && bottom > b[1] - pad
            if (overlaps) return true
        }
        return false
    }
}
