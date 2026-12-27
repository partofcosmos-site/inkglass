package com.dualplane.inkglass

import com.dualplane.inkglass.ink.ColorVariationEngine
import com.dualplane.inkglass.ink.StrokePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ColorVariationEngineTest {

    @Test
    fun hexRoundTripAndParsing() {
        val cyan = 0xFF38BDF8.toInt()
        assertEquals("#38BDF8", ColorVariationEngine.toHex(cyan))
        assertEquals(cyan, ColorVariationEngine.parseHex("#38BDF8"))
        assertEquals(cyan, ColorVariationEngine.parseHex("38bdf8"))
        assertEquals(cyan, ColorVariationEngine.parseHex("  #FF38BDF8  "))
        assertEquals(0xFFFF00AA.toInt(), ColorVariationEngine.parseHex("#F0A"))
        assertNull(ColorVariationEngine.parseHex("not-a-color"))
        assertNull(ColorVariationEngine.parseHex("#12345"))
    }

    @Test
    fun hsvAndHslRoundTripsStayAccurate() {
        val samples = intArrayOf(
            0xFF38BDF8.toInt(),
            0xFFFB7185.toInt(),
            0xFFFACC15.toInt(),
            0xFF34D399.toInt(),
            0xFFA78BFA.toInt(),
            0xFFFFFFFF.toInt(),
            0xFF0F172A.toInt()
        )
        for (c in samples) {
            val hsv = ColorVariationEngine.rgbToHsv(c)
            val fromHsv = ColorVariationEngine.hsvToRgb(hsv.h, hsv.s, hsv.v)
            assertTrue("HSV roundtrip diff too large for ${ColorVariationEngine.toHex(c)}", channelDiff(c, fromHsv) <= 2)

            val hsl = ColorVariationEngine.rgbToHsl(c)
            val fromHsl = ColorVariationEngine.hslToRgb(hsl.h, hsl.s, hsl.l)
            assertTrue("HSL roundtrip diff too large for ${ColorVariationEngine.toHex(c)}", channelDiff(c, fromHsl) <= 2)
        }
    }

    @Test
    fun wcagContrastMathAndSmartAutoContrast() {
        val bw = ColorVariationEngine.contrastRatio(0xFF000000.toInt(), 0xFFFFFFFF.toInt())
        assertEquals(21.0, bw, 0.05)
        assertEquals(1.0, ColorVariationEngine.contrastRatio(0xFF38BDF8.toInt(), 0xFF38BDF8.toInt()), 0.001)

        // Worst-case dark ink on dark background -> auto-contrasted to WCAG AA >= 4.5
        val darkBlue = 0xFF1E293B.toInt()
        val readableOnDark = ColorVariationEngine.smartAutoContrast(darkBlue, ColorVariationEngine.DARK_CANVAS_BG, 4.5)
        assertTrue(
            "Expected >= 4.5 contrast on dark canvas, got ${ColorVariationEngine.contrastRatio(readableOnDark, ColorVariationEngine.DARK_CANVAS_BG)}",
            ColorVariationEngine.contrastRatio(readableOnDark, ColorVariationEngine.DARK_CANVAS_BG) >= 4.5
        )

        // Worst-case bright yellow on white background -> auto-contrasted to WCAG AA >= 4.5
        val brightYellow = 0xFFFDE047.toInt()
        val readableOnLight = ColorVariationEngine.smartAutoContrast(brightYellow, ColorVariationEngine.LIGHT_CANVAS_BG, 4.5)
        assertTrue(
            "Expected >= 4.5 contrast on light canvas, got ${ColorVariationEngine.contrastRatio(readableOnLight, ColorVariationEngine.LIGHT_CANVAS_BG)}",
            ColorVariationEngine.contrastRatio(readableOnLight, ColorVariationEngine.LIGHT_CANVAS_BG) >= 4.5
        )
    }

    @Test
    fun generateVariationsProducesOrderedTintsShadesTonesHarmoniesAndContrast() {
        val base = 0xFF38BDF8.toInt()
        val sampledBg = 0xFF1E1B4B.toInt()
        val vars = ColorVariationEngine.generateVariations(base, sampledBg)

        assertEquals(4, vars.tints.size)
        assertEquals(4, vars.shades.size)
        assertEquals(4, vars.tones.size)
        assertEquals(4, vars.complementary.size)
        assertEquals(4, vars.analogous.size)
        assertEquals(3, vars.contrastVariants.size)

        // Tints become monotonically lighter; shades become monotonically darker
        for (i in 0 until vars.tints.lastIndex) {
            assertTrue(ColorVariationEngine.relativeLuminance(vars.tints[i + 1]) > ColorVariationEngine.relativeLuminance(vars.tints[i]))
            assertTrue(ColorVariationEngine.relativeLuminance(vars.shades[i + 1]) < ColorVariationEngine.relativeLuminance(vars.shades[i]))
        }

        // All contrast variants meet WCAG AA >= 4.5
        for (cv in vars.contrastVariants) {
            assertNotNull(cv.label)
            assertTrue("Contrast variant ${cv.label} below 4.5: ${cv.ratio}", cv.ratio >= 4.5)
        }
    }

    @Test
    fun dynamicInkVariationModulatesByPressureAndVelocity() {
        val base = 0xFF38BDF8.toInt()
        val heavySlow = List(8) { i -> StrokePoint(i * 4f, 0f, pressure = 0.95f, timestampNs = i * 16_000_000L, velocityPxPerSec = 150f) }
        val lightFast = List(8) { i -> StrokePoint(i * 30f, 0f, pressure = 0.18f, timestampNs = i * 8_000_000L, velocityPxPerSec = 2000f) }

        val heavyColor = ColorVariationEngine.computeDynamicStrokeColor(base, heavySlow)
        val lightColor = ColorVariationEngine.computeDynamicStrokeColor(base, lightFast)

        assertNotEquals(heavyColor, lightColor)
        assertTrue(
            "Heavy slow stroke should be deeper (lower luminance) than light fast flick",
            ColorVariationEngine.relativeLuminance(heavyColor) < ColorVariationEngine.relativeLuminance(lightColor)
        )
        // Hue stays cohesive with base color
        val baseH = ColorVariationEngine.rgbToHsl(base).h
        assertTrue(abs(ColorVariationEngine.rgbToHsl(heavyColor).h - baseH) < 5f)
        assertTrue(abs(ColorVariationEngine.rgbToHsl(lightColor).h - baseH) < 5f)
    }

    private fun channelDiff(a: Int, b: Int): Int = maxOf(
        abs(ColorVariationEngine.red(a) - ColorVariationEngine.red(b)),
        abs(ColorVariationEngine.green(a) - ColorVariationEngine.green(b)),
        abs(ColorVariationEngine.blue(a) - ColorVariationEngine.blue(b))
    )
}
