package com.dualplane.inkglass.ink

import kotlin.math.PI
import kotlin.math.abs

/**
 * Speed-adaptive 1-Euro low-pass filter (Casiez et al., CHI 2012).
 * v6.1.0 Samsung-Notes-grade tuning for 90 Hz EMR S Pen & 120 Hz AMOLED finger:
 * high minCutoff + agile beta eliminates "sticky" honey-lag while suppressing sub-pixel tremor.
 */
class OneEuroFilter(
    private var minCutoff: Float = 5.5f,
    private var beta: Float = 0.085f,
    private val dCutoff: Float = 1.4f
) {
    private var xPrev: Float = 0f
    private var dxPrev: Float = 0f
    private var tPrevNs: Long = -1L

    fun configureForStylus() {
        minCutoff = 6.5f
        beta = 0.095f
    }

    fun configureForFinger() {
        minCutoff = 3.8f
        beta = 0.045f
    }

    fun configureForCapacitivePen() {
        minCutoff = 2.6f
        beta = 0.055f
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
