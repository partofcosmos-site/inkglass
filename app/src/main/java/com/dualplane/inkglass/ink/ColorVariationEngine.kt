package com.dualplane.inkglass.ink

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * InkGlass v14.5.0 — God-Tier Color Variation & Pro Palette Engine.
 *
 * Pure-Kotlin sRGB / HSV / HSL / WCAG 2.1 math (zero Android framework dependency in core math
 * so every algorithm is 100% JVM unit-testable and deterministic across Android 12-17).
 */
object ColorVariationEngine {

    data class Hsv(val h: Float, val s: Float, val v: Float)
    data class Hsl(val h: Float, val s: Float, val l: Float)

    data class ContrastVariant(
        val label: String,
        val color: Int,
        val background: Int,
        val ratio: Double
    )

    data class ColorVariationSet(
        val baseColor: Int,
        val tints: List<Int>,
        val shades: List<Int>,
        val tones: List<Int>,
        val complementary: List<Int>,
        val analogous: List<Int>,
        val contrastVariants: List<ContrastVariant>
    )

    const val DARK_CANVAS_BG: Int = 0xFF0F172A.toInt()
    const val LIGHT_CANVAS_BG: Int = 0xFFFFFFFF.toInt()

    fun red(color: Int): Int = (color ushr 16) and 0xFF
    fun green(color: Int): Int = (color ushr 8) and 0xFF
    fun blue(color: Int): Int = color and 0xFF
    fun alpha(color: Int): Int = (color ushr 24) and 0xFF

    fun argb(a: Int, r: Int, g: Int, b: Int): Int =
        ((a and 0xFF) shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    fun rgb(r: Int, g: Int, b: Int): Int = argb(0xFF, r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255))

    fun opaque(color: Int): Int = color or 0xFF000000.toInt()

    fun toHex(color: Int): String =
        String.format("#%02X%02X%02X", red(color), green(color), blue(color))

    fun parseHex(raw: String): Int? {
        val cleaned = raw.trim().removePrefix("#").removePrefix("0x").removePrefix("0X")
        return when (cleaned.length) {
            3 -> {
                val r = cleaned[0].digitToIntOrNull(16) ?: return null
                val g = cleaned[1].digitToIntOrNull(16) ?: return null
                val b = cleaned[2].digitToIntOrNull(16) ?: return null
                rgb(r * 17, g * 17, b * 17)
            }
            6 -> {
                val v = cleaned.toIntOrNull(16) ?: return null
                v or 0xFF000000.toInt()
            }
            8 -> {
                val v = cleaned.toLongOrNull(16) ?: return null
                (v and 0xFFFFFFFFL).toInt() or 0xFF000000.toInt()
            }
            else -> null
        }
    }

    fun rgbToHsv(color: Int): Hsv {
        val r = red(color) / 255f
        val g = green(color) / 255f
        val b = blue(color) / 255f
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        val d = mx - mn
        val h = when {
            d < 1e-6f -> 0f
            mx == r -> (60f * (((g - b) / d) % 6f) + 360f) % 360f
            mx == g -> (60f * (((b - r) / d) + 2f) + 360f) % 360f
            else -> (60f * (((r - g) / d) + 4f) + 360f) % 360f
        }
        val s = if (mx < 1e-6f) 0f else d / mx
        return Hsv(h, s.coerceIn(0f, 1f), mx.coerceIn(0f, 1f))
    }

    fun hsvToRgb(h: Float, s: Float, v: Float): Int {
        val hh = ((h % 360f) + 360f) % 360f
        val ss = s.coerceIn(0f, 1f)
        val vv = v.coerceIn(0f, 1f)
        val c = vv * ss
        val x = c * (1f - abs((hh / 60f) % 2f - 1f))
        val m = vv - c
        val (r1, g1, b1) = when {
            hh < 60f -> Triple(c, x, 0f)
            hh < 120f -> Triple(x, c, 0f)
            hh < 180f -> Triple(0f, c, x)
            hh < 240f -> Triple(0f, x, c)
            hh < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        return rgb(
            ((r1 + m) * 255f).roundToInt(),
            ((g1 + m) * 255f).roundToInt(),
            ((b1 + m) * 255f).roundToInt()
        )
    }

    fun rgbToHsl(color: Int): Hsl {
        val r = red(color) / 255f
        val g = green(color) / 255f
        val b = blue(color) / 255f
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        val l = (mx + mn) * 0.5f
        val d = mx - mn
        if (d < 1e-6f) return Hsl(0f, 0f, l.coerceIn(0f, 1f))
        val s = d / (1f - abs(2f * l - 1f)).coerceAtLeast(1e-6f)
        val h = when (mx) {
            r -> (60f * (((g - b) / d) % 6f) + 360f) % 360f
            g -> (60f * (((b - r) / d) + 2f) + 360f) % 360f
            else -> (60f * (((r - g) / d) + 4f) + 360f) % 360f
        }
        return Hsl(h, s.coerceIn(0f, 1f), l.coerceIn(0f, 1f))
    }

    fun hslToRgb(h: Float, s: Float, l: Float): Int {
        val hh = ((h % 360f) + 360f) % 360f
        val ss = s.coerceIn(0f, 1f)
        val ll = l.coerceIn(0f, 1f)
        val c = (1f - abs(2f * ll - 1f)) * ss
        val x = c * (1f - abs((hh / 60f) % 2f - 1f))
        val m = ll - c * 0.5f
        val (r1, g1, b1) = when {
            hh < 60f -> Triple(c, x, 0f)
            hh < 120f -> Triple(x, c, 0f)
            hh < 180f -> Triple(0f, c, x)
            hh < 240f -> Triple(0f, x, c)
            hh < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        return rgb(
            ((r1 + m) * 255f).roundToInt(),
            ((g1 + m) * 255f).roundToInt(),
            ((b1 + m) * 255f).roundToInt()
        )
    }

    fun blend(c1: Int, c2: Int, ratio: Float): Int {
        val t = ratio.coerceIn(0f, 1f)
        val r = (red(c1) * (1f - t) + red(c2) * t).roundToInt()
        val g = (green(c1) * (1f - t) + green(c2) * t).roundToInt()
        val b = (blue(c1) * (1f - t) + blue(c2) * t).roundToInt()
        return rgb(r, g, b)
    }

    /** WCAG 2.1 relative luminance in [0.0, 1.0]. */
    fun relativeLuminance(color: Int): Double {
        fun lin(c: Int): Double {
            val s = c / 255.0
            return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * lin(red(color)) + 0.7152 * lin(green(color)) + 0.0722 * lin(blue(color))
    }

    /** WCAG 2.1 contrast ratio in [1.0, 21.0]. */
    fun contrastRatio(fg: Int, bg: Int): Double {
        val l1 = relativeLuminance(fg)
        val l2 = relativeLuminance(bg)
        val hi = max(l1, l2)
        val lo = min(l1, l2)
        return (hi + 0.05) / (lo + 0.05)
    }

    /**
     * Adjusts [baseColor] lightness while preserving its hue/identity until it achieves at least
     * [minRatio] WCAG contrast against [bgColor] (defaults to 4.5:1 AA readability).
     */
    fun smartAutoContrast(baseColor: Int, bgColor: Int, minRatio: Double = 4.5): Int {
        val base = opaque(baseColor)
        val bg = opaque(bgColor)
        if (contrastRatio(base, bg) >= minRatio) return base

        val hsl = rgbToHsl(base)
        val bgLum = relativeLuminance(bg)
        val goLighter = bgLum < 0.42
        val targetSat = hsl.s.coerceAtLeast(if (hsl.s < 0.08f) hsl.s else 0.48f)

        var best = base
        var bestRatio = contrastRatio(base, bg)
        for (step in 1..40) {
            val frac = step / 40f
            val candL = if (goLighter) {
                hsl.l + (0.97f - hsl.l) * frac
            } else {
                hsl.l * (1f - frac) + 0.05f * frac
            }
            val cand = hslToRgb(hsl.h, targetSat, candL.coerceIn(0.03f, 0.98f))
            val ratio = contrastRatio(cand, bg)
            if (ratio > bestRatio) {
                bestRatio = ratio
                best = cand
            }
            if (ratio >= minRatio) return cand
        }
        if (bestRatio < minRatio) {
            val fallback = if (goLighter) 0xFFF8FAFC.toInt() else 0xFF090D16.toInt()
            if (contrastRatio(fallback, bg) > bestRatio) return fallback
        }
        return best
    }

    /**
     * Generates all 1-tap pro variations from [baseColor]:
     * - Tints (mixed toward white)
     * - Shades (mixed toward black)
     * - Tones (desaturated toward neutral gray)
     * - Complementary + Split-Complementary
     * - Analogous (-30°, -15°, +15°, +30°)
     * - Smart Auto-Contrast (WCAG AA readable variants for Dark, Light, and optional sampled screen BG)
     */
    fun generateVariations(baseColor: Int, sampledBgColor: Int? = null): ColorVariationSet {
        val base = opaque(baseColor)
        val hsl = rgbToHsl(base)

        val tints = listOf(
            blend(base, 0xFFFFFFFF.toInt(), 0.22f),
            blend(base, 0xFFFFFFFF.toInt(), 0.45f),
            blend(base, 0xFFFFFFFF.toInt(), 0.68f),
            blend(base, 0xFFFFFFFF.toInt(), 0.84f)
        )
        val shades = listOf(
            blend(base, 0xFF000000.toInt(), 0.20f),
            blend(base, 0xFF000000.toInt(), 0.40f),
            blend(base, 0xFF000000.toInt(), 0.60f),
            blend(base, 0xFF000000.toInt(), 0.78f)
        )
        val midGray = 0xFF808080.toInt()
        val tones = listOf(
            blend(base, midGray, 0.20f),
            blend(base, midGray, 0.40f),
            blend(base, midGray, 0.60f),
            blend(base, midGray, 0.78f)
        )

        val effectiveSat = if (hsl.s < 0.12f) 0.55f else hsl.s
        val effectiveLight = hsl.l.coerceIn(0.28f, 0.72f)
        val complementary = listOf(
            hslToRgb(hsl.h + 180f, effectiveSat, effectiveLight),
            hslToRgb(hsl.h + 150f, effectiveSat, effectiveLight),
            hslToRgb(hsl.h + 210f, effectiveSat, effectiveLight),
            hslToRgb(hsl.h + 120f, effectiveSat, effectiveLight)
        )
        val analogous = listOf(
            hslToRgb(hsl.h - 32f, effectiveSat, effectiveLight),
            hslToRgb(hsl.h - 16f, effectiveSat, effectiveLight),
            hslToRgb(hsl.h + 16f, effectiveSat, effectiveLight),
            hslToRgb(hsl.h + 32f, effectiveSat, effectiveLight)
        )

        val contrastList = ArrayList<ContrastVariant>(3)
        val onDark = smartAutoContrast(base, DARK_CANVAS_BG, 4.5)
        contrastList.add(ContrastVariant("On Dark", onDark, DARK_CANVAS_BG, contrastRatio(onDark, DARK_CANVAS_BG)))
        val onLight = smartAutoContrast(base, LIGHT_CANVAS_BG, 4.5)
        contrastList.add(ContrastVariant("On Light", onLight, LIGHT_CANVAS_BG, contrastRatio(onLight, LIGHT_CANVAS_BG)))
        if (sampledBgColor != null) {
            val sBg = opaque(sampledBgColor)
            val onScreen = smartAutoContrast(base, sBg, 4.5)
            contrastList.add(ContrastVariant("On Screen", onScreen, sBg, contrastRatio(onScreen, sBg)))
        }

        return ColorVariationSet(
            baseColor = base,
            tints = tints,
            shades = shades,
            tones = tones,
            complementary = complementary,
            analogous = analogous,
            contrastVariants = contrastList
        )
    }

    /**
     * Pro Dynamic Ink Variation mode:
     * Subtle pressure- & velocity-linked saturation & luminance micro-variation for expressive
     * S Pen and finger writing. Heavier pressure produces richer, deeper ink pooling; faster
     * light flicks lift luminance slightly while keeping the stroke unmistakably cohesive with [baseColor].
     */
    fun computeDynamicStrokeColor(baseColor: Int, points: List<StrokePoint>): Int {
        val base = opaque(baseColor)
        if (points.isEmpty()) return base
        var sumP = 0f
        var sumV = 0f
        for (p in points) {
            sumP += p.pressure.coerceIn(0.1f, 1.0f)
            sumV += p.velocityPxPerSec.coerceIn(0f, 2400f)
        }
        val avgP = sumP / points.size
        val avgV = (sumV / points.size) / 2400f // normalized 0..1

        // Centered around typical writing pressure (~0.52) and moderate speed (~0.25)
        val pressureBias = (avgP - 0.52f).coerceIn(-0.42f, 0.48f)
        val velocityBias = (avgV - 0.25f).coerceIn(-0.25f, 0.75f)

        val satDelta = (pressureBias * 0.14f - velocityBias * 0.06f).coerceIn(-0.08f, 0.10f)
        val lightDelta = (-pressureBias * 0.12f + velocityBias * 0.08f).coerceIn(-0.09f, 0.09f)

        val hsl = rgbToHsl(base)
        // Preserve neutral whites/blacks subtly without introducing artificial hue
        val newS = if (hsl.s < 0.04f) hsl.s else (hsl.s + satDelta).coerceIn(0.04f, 1.0f)
        val newL = (hsl.l + lightDelta).coerceIn(0.05f, 0.96f)
        return hslToRgb(hsl.h, newS, newL)
    }
}
