package com.dualplane.inkglass.ink

import android.graphics.Path
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * True Liquid-Ink Filled Ribbon Builder (InkGlass v6.1.0 Samsung-Notes-grade tuning):
 * - Finer 2.4px centripetal Catmull-Rom subdivision for razor-smooth cursive loops
 * - Non-linear power-gamma pressure response (p^0.68) with responsive 0.58 EMA blend
 * - Smoothstep entry/exit tapering, 45-degree Fountain nib projection, and semicircular caps
 */
object LiquidInkBuilder {

    data class RibbonSample(
        val x: Float,
        val y: Float,
        val halfWidth: Float
    )

    private const val TARGET_STEP_PX = 2.4f
    private const val CAP_SEGMENTS = 6

    fun tessellateSamples(
        points: List<StrokePoint>,
        baseWidth: Float,
        isFountain: Boolean
    ): List<RibbonSample> {
        if (points.isEmpty()) return emptyList()
        if (points.size == 1) {
            val pGamma = points[0].pressure.coerceIn(0.05f, 1.0f).toDouble().pow(0.68).toFloat()
            val hw = (baseWidth * (0.40f + 0.72f * pGamma) * 0.5f).coerceAtLeast(1.0f)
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
            if (segLen < 0.35f) continue
            val steps = (segLen / TARGET_STEP_PX).toInt().coerceIn(1, 28)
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

        val n = subdivided.size
        val arcDist = FloatArray(n)
        for (i in 1 until n) {
            arcDist[i] = arcDist[i - 1] + hypot(
                subdivided[i].x - subdivided[i - 1].x,
                subdivided[i].y - subdivided[i - 1].y
            )
        }
        val totalLen = arcDist[n - 1].coerceAtLeast(1f)
        val entryTaperLen = minOf(maxOf(6f, baseWidth * 1.9f), totalLen * 0.22f).coerceAtLeast(1f)
        val exitTaperLen = minOf(maxOf(8f, baseWidth * 2.6f), totalLen * 0.26f).coerceAtLeast(1f)

        val out = ArrayList<RibbonSample>(n)
        var smoothedHw = -1f
        for (i in 0 until n) {
            val prev = subdivided[(i - 1).coerceAtLeast(0)]
            val cur = subdivided[i]
            val next = subdivided[(i + 1).coerceAtMost(n - 1)]

            val pGamma = cur.pressure.coerceIn(0.06f, 1.0f).toDouble().pow(0.68).toFloat()
            val rawWidth = baseWidth * (0.34f + 1.02f * pGamma)
            val nibFactor = if (isFountain) {
                val tx = next.x - prev.x
                val ty = next.y - prev.y
                if (tx * tx + ty * ty > 1e-4f) {
                    val angle = atan2(ty.toDouble(), tx.toDouble())
                    0.34f + 0.98f * abs(sin(angle - PI / 4.0)).toFloat()
                } else {
                    0.75f
                }
            } else {
                1.0f
            }

            val dStart = arcDist[i]
            val dEnd = totalLen - dStart
            val entryGain = if (dStart < entryTaperLen) {
                0.58f + 0.42f * smoothstep(dStart / entryTaperLen)
            } else 1.0f
            val exitGain = if (dEnd < exitTaperLen && totalLen > 20f) {
                0.40f + 0.60f * smoothstep(dEnd / exitTaperLen)
            } else 1.0f

            val targetHw = (rawWidth * nibFactor * entryGain * exitGain * 0.5f).coerceAtLeast(0.75f)
            smoothedHw = if (smoothedHw < 0f) targetHw else smoothedHw + 0.58f * (targetHw - smoothedHw)
            out.add(RibbonSample(cur.x, cur.y, smoothedHw))
        }
        return out
    }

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

        outPath.moveTo(leftX[0], leftY[0])
        for (i in 1 until n) {
            outPath.lineTo(leftX[i], leftY[i])
        }

        val end = samples[n - 1]
        val endAngle = atan2((leftY[n - 1] - end.y).toDouble(), (leftX[n - 1] - end.x).toDouble())
        for (k in 1..CAP_SEGMENTS) {
            val a = endAngle - PI * k / CAP_SEGMENTS
            outPath.lineTo(
                end.x + (end.halfWidth * cos(a)).toFloat(),
                end.y + (end.halfWidth * sin(a)).toFloat()
            )
        }

        for (i in n - 1 downTo 0) {
            outPath.lineTo(rightX[i], rightY[i])
        }

        val start = samples[0]
        val startAngle = atan2((rightY[0] - start.y).toDouble(), (rightX[0] - start.x).toDouble())
        for (k in 1..CAP_SEGMENTS) {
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
