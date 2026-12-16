package com.dualplane.inkglass.ink

import kotlin.math.PI
import kotlin.math.abs

/**
 * Speed-adaptive 1-Euro low-pass filter (Casiez et al., CHI 2012).
 * Tuned for high-DPI 90 Hz / 120 Hz Android screens (Tab S9 FE+ & Galaxy M56):
 * suppresses low-speed hand jitter while keeping high-speed flick latency near zero.
 */
class OneEuroFilter(
    private var minCutoff: Float = 2.0f,
    private var beta: Float = 0.022f,
    private val dCutoff: Float = 1.0f
) {
    private var xPrev: Float = 0f
    private var dxPrev: Float = 0f
    private var tPrevNs: Long = -1L

    fun configureForStylus() {
        minCutoff = 2.5f
        beta = 0.025f
    }

    fun configureForFinger() {
        minCutoff = 1.2f
        beta = 0.020f
    }

    fun reset() {
        tPrevNs = -1L
        dxPrev = 0f
    }

    fun filter(x: Float, timestampNs: Long): Float {
        if (tPrevNs < 0L) {
            tPrevNs = timestampNs
            xPrev = x
            dxPrev = 0f
            return x
        }
        val dt = ((timestampNs - tPrevNs) * 1e-9f).coerceIn(1e-4f, 0.2f)
        tPrevNs = timestampNs

        val dx = (x - xPrev) / dt
        val aD = smoothingFactor(dt, dCutoff)
        val dxHat = aD * dx + (1f - aD) * dxPrev
        dxPrev = dxHat

        val cutoff = minCutoff + beta * abs(dxHat)
        val a = smoothingFactor(dt, cutoff)
        val xHat = a * x + (1f - a) * xPrev
        xPrev = xHat
        return xHat
    }

    private fun smoothingFactor(dt: Float, cutoff: Float): Float {
        val r = 2f * PI.toFloat() * cutoff * dt
        return r / (r + 1f)
    }
}
