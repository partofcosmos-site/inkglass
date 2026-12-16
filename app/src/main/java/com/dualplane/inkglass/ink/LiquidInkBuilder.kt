package com.dualplane.inkglass.ink

import android.graphics.Path
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * True Liquid-Ink Filled Ribbon Builder (InkGlass v3.0.0):
 * Converts raw/filtered StrokePoints into a single closed, variable-width filled polygon Path
 * using centripetal Catmull-Rom subdivision (~3.5px spacing), smoothstep entry/exit tapering,
 * 45-degree Fountain nib projection, and semicircular start/end caps.
 *
 * Benefits over per-segment Canvas.drawLine/drawPath:
 * - Zero bead bumps / zero circle-joint artifacts at pressure transitions
 * - Zero alpha-joint stacking when drawing translucent strokes
 * - Single Paint.Style.FILL draw call per committed stroke
 */
object LiquidInkBuilder {

    data class RibbonSample(
        val x: Float,
        val y: Float,
        val halfWidth: Float
    )

    private const val TARGET_STEP_PX = 3.5f
    private const val CAP_SEGMENTS = 6

    /**
     * Pure-Kotlin ribbon sample tessellation (JVM unit-testable without Android Path).
     */
    fun tessellateSamples(
        points: List<StrokePoint>,
        baseWidth: Float,
        isFountain: Boolean
    ): List<RibbonSample> {
        if (points.isEmpty()) return emptyList()
        if (points.size == 1) {
            val hw = (baseWidth * (0.45f + 0.65f * points[0].pressure) * 0.5f).coerceAtLeast(1.0f)
            return listOf(RibbonSample(points[0].x, points[0].y, hw))
        }

        val subdivided = ArrayList<StrokePoint>(points.size * 3)
        subdivided.add(points[0])

        for (i in 0 until points.size - 1) {
            val p0 = points[(i - 1).coerceAtLeast(0)]
            val p1 = points[i]
            val p2 = points[i + 1]
            val p3 = points[(i + 2).coerceAtMost(points.size - 1)]

            val segLen = hypot(p2.x - p1.x, p2.y - p1.y)
            if (segLen < 0.4f) continue
            val steps = (segLen / TARGET_STEP_PX).toInt().coerceIn(1, 24)
            for (s in 1..steps) {
                val t = s.toFloat() / steps
                val x = catmullRom(p0.x, p1.x, p2.x, p3.x, t)
                val y = catmullRom(p0.y, p1.y, p2.y, p3.y, t)
                val pr = p1.pressure + (p2.pressure - p1.pressure) * t
                val ts = p1.timestampNs + ((p2.timestampNs - p1.timestampNs) * t).toLong()
                subdivided.add(StrokePoint(x, y, pr, ts))
            }
        }

        if (subdivided.size < 2) {
            val hw = (baseWidth * 0.5f).coerceAtLeast(1.0f)
            return listOf(RibbonSample(points[0].x, points[0].y, hw))
        }

        // Compute cumulative arc length for smooth entry/exit taper
        val n = subdivided.size
        val arcDist = FloatArray(n)
        for (i in 1 until n) {
            arcDist[i] = arcDist[i - 1] + hypot(
                subdivided[i].x - subdivided[i - 1].x,
                subdivided[i].y - subdivided[i - 1].y
            )
        }
        val totalLen = arcDist[n - 1].coerceAtLeast(1f)
        val entryTaperLen = minOf(maxOf(8f, baseWidth * 2.2f), totalLen * 0.25f).coerceAtLeast(1f)
        val exitTaperLen = minOf(maxOf(10f, baseWidth * 3.0f), totalLen * 0.30f).coerceAtLeast(1f)

        val out = ArrayList<RibbonSample>(n)
        var smoothedHw = -1f
        for (i in 0 until n) {
            val prev = subdivided[(i - 1).coerceAtLeast(0)]
            val cur = subdivided[i]
            val next = subdivided[(i + 1).coerceAtMost(n - 1)]

            val rawWidth = baseWidth * (0.36f + 0.96f * cur.pressure.coerceIn(0.12f, 1.0f))
            val nibFactor = if (isFountain) {
                val tx = next.x - prev.x
                val ty = next.y - prev.y
                if (tx * tx + ty * ty > 1e-4f) {
                    val angle = atan2(ty.toDouble(), tx.toDouble())
                    // 45-degree calligraphic nib: lush downstrokes, razor-fine hairlines
                    0.34f + 0.98f * abs(sin(angle - PI / 4.0)).toFloat()
                } else {
                    0.75f
                }
            } else {
                1.0f
            }

            // Smoothstep entry & exit tapers (organic calligraphic start/tail)
            val dStart = arcDist[i]
            val dEnd = totalLen - dStart
            val entryGain = if (dStart < entryTaperLen) {
                0.55f + 0.45f * smoothstep(dStart / entryTaperLen)
            } else 1.0f
            val exitGain = if (dEnd < exitTaperLen && totalLen > 24f) {
                0.38f + 0.62f * smoothstep(dEnd / exitTaperLen)
            } else 1.0f

            val targetHw = (rawWidth * nibFactor * entryGain * exitGain * 0.5f).coerceAtLeast(0.75f)
            smoothedHw = if (smoothedHw < 0f) targetHw else smoothedHw + 0.45f * (targetHw - smoothedHw)
            out.add(RibbonSample(cur.x, cur.y, smoothedHw))
        }
        return out
    }

    /**
     * Builds a closed filled ribbon Path into [outPath].
     */
    fun buildRibbonPath(
        points: List<StrokePoint>,
        baseWidth: Float,
        isFountain: Boolean,
        outPath: Path
    ): Path {
        outPath.reset()
        val samples = tessellateSamples(points, baseWidth, isFountain)
        if (samples.isEmpty()) return outPath

        if (samples.size == 1) {
            val s = samples[0]
            outPath.addCircle(s.x, s.y, s.halfWidth, Path.Direction.CW)
            return outPath
        }

        val n = samples.size
        val leftX = FloatArray(n)
        val leftY = FloatArray(n)
        val rightX = FloatArray(n)
        val rightY = FloatArray(n)

        var lastNx = 0f
        var lastNy = -1f
        for (i in 0 until n) {
            val prev = samples[(i - 1).coerceAtLeast(0)]
            val next = samples[(i + 1).coerceAtMost(n - 1)]
            val dx = next.x - prev.x
            val dy = next.y - prev.y
            val len = sqrt(dx * dx + dy * dy)
            val nx: Float
            val ny: Float
            if (len > 1e-4f) {
                nx = -dy / len
                ny = dx / len
                lastNx = nx
                lastNy = ny
            } else {
                nx = lastNx
                ny = lastNy
            }
            val hw = samples[i].halfWidth
            leftX[i] = samples[i].x + nx * hw
            leftY[i] = samples[i].y + ny * hw
            rightX[i] = samples[i].x - nx * hw
            rightY[i] = samples[i].y - ny * hw
        }

        // Start at first left edge
        outPath.moveTo(leftX[0], leftY[0])
        for (i in 1 until n) {
            outPath.lineTo(leftX[i], leftY[i])
        }

        // Semicircular end cap around samples[n - 1]
        val end = samples[n - 1]
        val endAngle = atan2((leftY[n - 1] - end.y).toDouble(), (leftX[n - 1] - end.x).toDouble())
        for (k in 1..CAP_SEGMENTS) {
            val a = endAngle - PI * k / CAP_SEGMENTS
            outPath.lineTo(
                end.x + (end.halfWidth * cos(a)).toFloat(),
                end.y + (end.halfWidth * sin(a)).toFloat()
            )
        }

        // Return along right edge
        for (i in n - 1 downTo 0) {
            outPath.lineTo(rightX[i], rightY[i])
        }

        // Semicircular start cap around samples[0]
        val start = samples[0]
        val startAngle = atan2((rightY[0] - start.y).toDouble(), (rightX[0] - start.x).toDouble())
        for (k in 1 until CAP_SEGMENTS) {
            val a = startAngle - PI * k / CAP_SEGMENTS
            outPath.lineTo(
                start.x + (start.halfWidth * cos(a)).toFloat(),
                start.y + (start.halfWidth * sin(a)).toFloat()
            )
        }

        outPath.close()
        return outPath
    }

    private fun catmullRom(p0: Float, p1: Float, p2: Float, p3: Float, t: Float): Float {
        val t2 = t * t
        val t3 = t2 * t
        return 0.5f * (
            (2f * p1) +
                (-p0 + p2) * t +
                (2f * p0 - 5f * p1 + 4f * p2 - p3) * t2 +
                (-p0 + 3f * p1 - 3f * p2 + p3) * t3
            )
    }

    private fun smoothstep(x: Float): Float {
        val t = x.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
