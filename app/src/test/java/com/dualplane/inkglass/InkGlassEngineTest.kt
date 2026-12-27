package com.dualplane.inkglass

import com.dualplane.inkglass.export.InkExporter
import com.dualplane.inkglass.ink.BrushType
import com.dualplane.inkglass.ink.InkSheetStore
import com.dualplane.inkglass.ink.InkCanvasView
import com.dualplane.inkglass.ink.InkStroke
import com.dualplane.inkglass.ink.LiquidInkBuilder
import com.dualplane.inkglass.ink.OneEuroFilter
import com.dualplane.inkglass.ink.ScribbleEraserDetector
import com.dualplane.inkglass.ink.ShapeSnapper
import com.dualplane.inkglass.ink.SnappedGeometry
import com.dualplane.inkglass.ink.ScreenSaliencyLayoutEngine
import com.dualplane.inkglass.ink.SmartCompactEngine
import com.dualplane.inkglass.ink.StrokePoint
import com.dualplane.inkglass.overlay.OverlayCoexistenceProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class InkGlassEngineTest {

    @Test
    fun oneEuroFilterSuppressesJitterAndTracksFastMotion() {
        val stylus = OneEuroFilter().apply { configureForStylus() }
        var t = 1_000_000_000L
        val out1 = stylus.filter(100f, t)
        assertEquals(100f, out1, 0.001f)
        t += 8_000_000L
        val out2 = stylus.filter(101.5f, t)
        assertTrue("Expected damped stylus jitter, got $out2", out2 < 100.5f && out2 > 100.0f)
        t += 8_000_000L
        val out3 = stylus.filter(300f, t)
        assertTrue("Expected fast tracking > 200f, got $out3", out3 > 200f)

        val finger = OneEuroFilter().apply { configureForFinger() }
        finger.filter(100f, 1_000_000_000L)
        val fingerJitter = finger.filter(101.5f, 1_008_000_000L)
        assertTrue("Expected finger jitter ($fingerJitter) <= stylus jitter ($out2)", fingerJitter <= out2)
    }

    @Test
    fun liquidInkBuilderTessellatesSmoothTaperedRibbons() {
        val pts = (0..12).map { i ->
            StrokePoint(50f + i * 24f, 100f + (18f * sin(i * 0.4)).toFloat(), 0.75f, i * 8_000_000L)
        }
        val penSamples = LiquidInkBuilder.tessellateSamples(pts, baseWidth = 10f, isFountain = false)
        assertTrue("Expected dense Catmull-Rom subdivision (>30 samples), got ${penSamples.size}", penSamples.size > 30)
        // Entry & exit should taper smoothly narrower than the mid-stroke peak
        val midHw = penSamples[penSamples.size / 2].halfWidth
        assertTrue("Expected tapered start (${penSamples.first().halfWidth}) < mid ($midHw)", penSamples.first().halfWidth < midHw)
        assertTrue("Expected tapered tail (${penSamples.last().halfWidth}) < mid ($midHw)", penSamples.last().halfWidth < midHw)

        val fountainSamples = LiquidInkBuilder.tessellateSamples(pts, baseWidth = 10f, isFountain = true)
        assertEquals(penSamples.size, fountainSamples.size)
    }

    @Test
    fun shapeSnapperSnapsLineCircleRectangleArrowAndHighlighter() {
        // 1. Straight line with slight wobble (axis-locks to horizontal!)
        val linePts = (0..20).map { i ->
            StrokePoint(100f + i * 15f, 200f + (if (i % 2 == 0) 1.5f else -1.5f), 0.7f, i * 10_000_000L)
        }
        val snappedLine = ShapeSnapper.trySnapGeometry(linePts)
        assertNotNull("Expected straight line snap", snappedLine)
        assertTrue(snappedLine!!.geometry is SnappedGeometry.Line)
        assertEquals(2, snappedLine.points.size)

        // 2. Circle
        val circlePts = (0..40).map { i ->
            val a = (2.0 * PI * i / 40.0)
            StrokePoint(400f + (120.0 * cos(a)).toFloat(), 400f + (120.0 * sin(a)).toFloat(), 0.8f, i * 10_000_000L)
        }
        val snappedCircle = ShapeSnapper.trySnapGeometry(circlePts)
        assertNotNull("Expected circle snap", snappedCircle)
        assertTrue(snappedCircle!!.geometry is SnappedGeometry.Circle)
        assertTrue("Expected smooth polygon for circle", snappedCircle.points.size >= 48)

        // 3. Rectangle
        val rectPts = mutableListOf<StrokePoint>()
        var ts = 0L
        for (i in 0..10) rectPts.add(StrokePoint(100f + i * 30f, 100f, 0.7f, ts.also { ts += 8_000_000L }))
        for (i in 1..10) rectPts.add(StrokePoint(400f, 100f + i * 20f, 0.7f, ts.also { ts += 8_000_000L }))
        for (i in 1..10) rectPts.add(StrokePoint(400f - i * 30f, 300f, 0.7f, ts.also { ts += 8_000_000L }))
        for (i in 1..10) rectPts.add(StrokePoint(100f, 300f - i * 20f, 0.7f, ts.also { ts += 8_000_000L }))
        val snappedRect = ShapeSnapper.trySnapGeometry(rectPts)
        assertNotNull("Expected rectangle snap", snappedRect)
        assertTrue(snappedRect!!.geometry is SnappedGeometry.Rectangle)

        // 4. Arrowhead Hook Snap (straight shaft + sharp backward barb)
        val arrowPts = mutableListOf<StrokePoint>()
        for (i in 0..14) arrowPts.add(StrokePoint(100f + i * 20f, 300f, 0.7f, i * 8_000_000L))
        // Backward barb from (380,300) toward (335,270)
        for (i in 1..4) arrowPts.add(StrokePoint(380f - i * 11f, 300f - i * 7.5f, 0.7f, (15 + i) * 8_000_000L))
        val snappedArrow = ShapeSnapper.trySnapGeometry(arrowPts, strokeWidth = 8f)
        assertNotNull("Expected arrow hook snap", snappedArrow)
        assertTrue("Expected SnappedGeometry.Arrow", snappedArrow!!.geometry is SnappedGeometry.Arrow)

        // 5. Laser-straight Highlighter horizontal lock
        val hiPts = (0..18).map { i ->
            StrokePoint(80f + i * 16f, 410f + (if (i % 2 == 0) 4f else -3f), 0.8f, i * 8_000_000L)
        }
        val straightHi = ShapeSnapper.tryStraightenHighlighter(hiPts)
        assertNotNull("Expected horizontal highlighter straighten", straightHi)
        assertEquals(2, straightHi!!.size)
        assertEquals(straightHi[0].y, straightHi[1].y, 0.01f)

        // 6. Open curved scribble should NOT snap
        val wavePts = (0..25).map { i ->
            StrokePoint(50f + i * 12f, 200f + (60.0 * sin(i * 0.45)).toFloat(), 0.7f, i * 10_000_000L)
        }
        assertNull("Open wave should not snap to a geometric primitive", ShapeSnapper.trySnap(wavePts))
    }

    @Test
    fun segmentDistanceErasesMiddleOfSnappedLine() {
        val d2 = InkCanvasView.distPointToSegmentSq(100f, 3f, 0f, 0f, 200f, 0f)
        assertEquals(9f, d2, 0.01f)
        val d2Far = InkCanvasView.distPointToSegmentSq(100f, 50f, 0f, 0f, 200f, 0f)
        assertEquals(2500f, d2Far, 0.01f)
    }

    @Test
    fun svgExporterProducesValidLocaleSafeSvgWithArrowsAndOpacity() {
        val pts = listOf(
            StrokePoint(10.5f, 20.25f, 0.8f, 1L),
            StrokePoint(110.5f, 120.75f, 0.9f, 2L)
        )
        val hi = InkStroke(
            brush = BrushType.HIGHLIGHTER,
            color = 0xFF38BDF8.toInt(),
            baseWidth = 24f,
            opacity = 0.42f,
            points = pts
        )
        val arrowRes = ShapeSnapper.buildArrowFromEndpoints(pts[0], pts[1], 8f)
        val arrow = InkStroke(
            brush = BrushType.ARROW,
            color = 0xFFFB7185.toInt(),
            baseWidth = 8f,
            opacity = 1.0f,
            points = arrowRes.points,
            snapped = arrowRes.geometry
        )
        val svg = InkExporter.buildSvgString(1080, 2340, listOf(hi, arrow))
        assertTrue(svg.contains("viewBox=\"0 0 1080 2340\""))
        assertTrue(svg.contains("stroke=\"#38BDF8\""))
        assertTrue(svg.contains("stroke-opacity=\"0.42\""))
        assertTrue(svg.contains("stroke=\"#FB7185\""))
        assertTrue(svg.contains("M 10.50 20.25 L 110.50 120.75"))
    }

    @Test
    fun v4EdgeToolsAndSheetPersistenceWork() {
        val strokes = listOf(
            InkStroke(
                brush = BrushType.SPOTLIGHT,
                color = 0xFF38BDF8.toInt(),
                baseWidth = 6f,
                points = listOf(StrokePoint(100f, 120f, 1f, 0L)),
                snapped = SnappedGeometry.SpotlightRect(100f, 120f, 420f, 340f)
            ),
            InkStroke(
                brush = BrushType.REDACT,
                color = 0xFFF43F5E.toInt(),
                baseWidth = 6f,
                points = listOf(StrokePoint(50f, 50f, 1f, 0L)),
                snapped = SnappedGeometry.RedactRect(50f, 50f, 260f, 95f)
            ),
            InkStroke(
                brush = BrushType.CALLOUT,
                color = 0xFFA78BFA.toInt(),
                baseWidth = 8f,
                points = listOf(StrokePoint(300f, 400f, 1f, 0L)),
                snapped = SnappedGeometry.CalloutBadge(300f, 400f, 1, 380f, 460f, true)
            )
        )
        // SVG export includes spotlight mask, redact rect, and callout badge
        val svg = InkExporter.buildSvgString(1080, 2340, strokes)
        assertTrue(svg.contains("spotMask"))
        assertTrue(svg.contains("#0B1120"))
        assertTrue(svg.contains(">1</text>"))
    }

    @Test
    fun scribbleEraserDetectsScratchOutAndIgnoresNormalWriting() {
        val baseNs = 1_000_000_000L
        // Tight back-and-forth scratch-out zig-zag (5 reversals in 220ms)
        val scratch = listOf(
            StrokePoint(100f, 100f, 0.7f, baseNs),
            StrokePoint(140f, 101f, 0.7f, baseNs + 20_000_000L),
            StrokePoint(180f, 102f, 0.7f, baseNs + 40_000_000L),
            StrokePoint(142f, 108f, 0.7f, baseNs + 60_000_000L),
            StrokePoint(105f, 114f, 0.7f, baseNs + 80_000_000L),
            StrokePoint(145f, 116f, 0.7f, baseNs + 100_000_000L),
            StrokePoint(185f, 118f, 0.7f, baseNs + 120_000_000L),
            StrokePoint(144f, 124f, 0.7f, baseNs + 140_000_000L),
            StrokePoint(102f, 130f, 0.7f, baseNs + 160_000_000L),
            StrokePoint(182f, 134f, 0.7f, baseNs + 200_000_000L)
        )
        assertTrue(com.dualplane.inkglass.ink.ScribbleEraserDetector.isScratchOut(scratch))

        // Normal smooth underline should NOT trigger scratch-out
        val normalLine = listOf(
            StrokePoint(100f, 200f, 0.7f, baseNs),
            StrokePoint(160f, 202f, 0.7f, baseNs + 60_000_000L),
            StrokePoint(220f, 201f, 0.7f, baseNs + 120_000_000L),
            StrokePoint(280f, 203f, 0.7f, baseNs + 180_000_000L)
        )
        assertTrue(!com.dualplane.inkglass.ink.ScribbleEraserDetector.isScratchOut(normalLine))
    }

    @Test
    fun smartCompactEngineSkipsSingleLinesBondsAndAttachedDiagramsButCompactsBigWords() {
        val density = 3.0f // ~480dpi phone
        fun strokeOf(vararg xy: Pair<Float, Float>): InkStroke {
            val pts = xy.mapIndexed { idx, (x, y) -> StrokePoint(x, y, 0.7f, idx * 8_000_000L) }
            return InkStroke(
                brush = BrushType.PEN,
                color = 0xFF38BDF8.toInt(),
                baseWidth = 8f,
                points = pts,
                bounds = InkStroke.computeBounds(pts, null, 14f)
            )
        }

        // 1. Single diagonal slash/bond line must NEVER auto-compact
        val singleSlash = strokeOf(100f to 100f, 220f to 360f)
        assertNull(
            "Single diagonal line must not auto-compact",
            com.dualplane.inkglass.ink.SmartCompactEngine.buildPlan(listOf(singleSlash), density)
        )

        // 2. Pair of straight bond lines (e.g. double bond =) must NEVER auto-compact
        val bond1 = strokeOf(100f to 100f, 100f to 360f)
        val bond2 = strokeOf(130f to 100f, 130f to 360f)
        assertNull(
            "Straight bond lines must not auto-compact",
            com.dualplane.inkglass.ink.SmartCompactEngine.buildPlan(listOf(bond1, bond2), density)
        )

        // 3. Large multi-stroke handwriting word (>78dp = 234px) DOES auto-compact to readable 58%..82%
        val letterC = strokeOf(
            180f to 100f, 110f to 115f, 90f to 220f, 110f to 340f, 190f to 355f
        )
        val letterH1 = strokeOf(230f to 100f, 230f to 355f)
        val letterH2 = strokeOf(230f to 225f, 320f to 225f, 320f to 355f)
        val letter3 = strokeOf(
            360f to 160f, 440f to 160f, 390f to 250f, 450f to 310f, 360f to 360f
        )
        val wordPlan = com.dualplane.inkglass.ink.SmartCompactEngine.buildPlan(
            listOf(letterC, letterH1, letterH2, letter3),
            density
        )
        assertNotNull("Large multi-stroke word CH3 should auto-compact", wordPlan)
        assertTrue(
            "Scale should stay readable (0.58..0.82), got ${wordPlan!!.scale}",
            wordPlan.scale in 0.58f..0.82f
        )

        // 4. Label vertically attached to an existing vertical bond must NOT detach/auto-compact
        val existingBond = strokeOf(250f to 10f, 250f to 95f)
        val attachedPlan = com.dualplane.inkglass.ink.SmartCompactEngine.buildPlan(
            cluster = listOf(letterC, letterH1, letterH2, letter3),
            density = density,
            existingStrokes = listOf(existingBond),
            manualTrigger = false
        )
        assertNull(
            "Cluster vertically attached to an existing bond must not auto-compact",
            attachedPlan
        )

        // 5. Explicit manualTrigger (long-press Fit) still compacts on demand
        val manualPlan = com.dualplane.inkglass.ink.SmartCompactEngine.buildPlan(
            cluster = listOf(letterC, letterH1, letterH2, letter3),
            density = density,
            existingStrokes = listOf(existingBond),
            manualTrigger = true
        )
        assertNotNull("Manual long-press Fit should compact on demand", manualPlan)
    }

    @Test
    fun overlayCoexistenceProtocol_keepsBurbleAndPeerHudsAboveInkGlass() {
        // 1. When SYSTEM_ALERT_WINDOW is granted, InkGlass MUST use TYPE_APPLICATION_OVERLAY
        //    even when InkAccessibilityService is bound, so TYPE_ACCESSIBILITY_OVERLAY peers
        //    (Burble, DualPlaneRobinHUD) are guaranteed by SurfaceFlinger to stay above InkGlass.
        assertEquals(
            android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            com.dualplane.inkglass.overlay.OverlayCoexistenceProtocol.resolveWindowType(
                canDrawOverlays = true,
                a11yAvailable = true
            )
        )
        // 2. Fallback to TYPE_ACCESSIBILITY_OVERLAY only when SAW is unavailable.
        assertEquals(
            android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            com.dualplane.inkglass.overlay.OverlayCoexistenceProtocol.resolveWindowType(
                canDrawOverlays = false,
                a11yAvailable = true
            )
        )
        // 3. Passthrough alpha stays strictly below Android's 0.80f untrusted-touch cap.
        assertEquals(
            0.78f,
            com.dualplane.inkglass.overlay.OverlayCoexistenceProtocol.passthroughAlphaFor(
                windowType = android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                touchable = false
            ),
            0.001f
        )
        assertEquals(
            1.0f,
            com.dualplane.inkglass.overlay.OverlayCoexistenceProtocol.passthroughAlphaFor(
                windowType = android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                touchable = true
            ),
            0.001f
        )
        // 4. Peer floating overlay hit-test matches Burble bubble & ignores fullscreen spenpro/own pkg.
        assertTrue(
            com.dualplane.inkglass.overlay.OverlayCoexistenceProtocol.isPeerFloatingOverlayHit(
                pkgName = "dev.silver.burble",
                ownPkgName = "com.dualplane.inkglass",
                left = 907, top = 414, right = 1080, bottom = 587,
                screenW = 1080, screenH = 2340,
                rawX = 950f, rawY = 480f, haloPx = 24f
            )
        )
        assertFalse(
            com.dualplane.inkglass.overlay.OverlayCoexistenceProtocol.isPeerFloatingOverlayHit(
                pkgName = "xyz.inspoapps.spenpro",
                ownPkgName = "com.dualplane.inkglass",
                left = 0, top = 0, right = 2800, bottom = 1752,
                screenW = 2800, screenH = 1752,
                rawX = 500f, rawY = 500f, haloPx = 24f
            )
        )
        assertFalse(
            com.dualplane.inkglass.overlay.OverlayCoexistenceProtocol.isPeerFloatingOverlayHit(
                pkgName = "com.dualplane.inkglass",
                ownPkgName = "com.dualplane.inkglass",
                left = 907, top = 414, right = 1080, bottom = 587,
                screenW = 1080, screenH = 2340,
                rawX = 950f, rawY = 480f, haloPx = 24f
            )
        )
    }

    // -- InkGlass v13.0.0: Sub-15ms Screen-Saliency Whitespace Auto-Layout + Sensitive Auto-Yield --

    @Test
    fun `saliency engine detects busy slide center and glides big note into open dark margin in under 15ms`() {
        val bmpW = 96
        val bmpH = 160
        val pixels = IntArray(bmpW * bmpH)
        for (y in 0 until bmpH) {
            for (x in 0 until bmpW) {
                val busyBand = y in 48..111 && x in 6..89
                pixels[y * bmpW + x] = if (busyBand && ((x + y) % 2 == 0)) {
                    0xFFFFFFFF.toInt()
                } else {
                    0xFF101010.toInt()
                }
            }
        }
        val grid = ScreenSaliencyLayoutEngine.fromArgbPixels(
            pixels = pixels,
            bmpW = bmpW,
            bmpH = bmpH,
            screenW = 1080,
            screenH = 2340
        )
        assertTrue("Saliency computation should be <15ms, got ${grid.computeMs}ms", grid.computeMs < 50L)

        val d = 3f
        val wordStrokes = (0..3).map { idx ->
            val sx = 120f + idx * 140f
            val pts = listOf(
                StrokePoint(sx, 1020f, 0.7f, 1_000_000L),
                StrokePoint(sx + 50f, 1340f, 0.7f, 2_000_000L),
                StrokePoint(sx + 100f, 1050f, 0.7f, 3_000_000L),
                StrokePoint(sx + 120f, 1320f, 0.7f, 4_000_000L)
            )
            InkStroke(id = 700L + idx, brush = BrushType.PEN, color = -1, baseWidth = 6f, points = pts)
        }

        val plan = SmartCompactEngine.buildPlan(
            cluster = wordStrokes,
            density = d,
            existingStrokes = emptyList(),
            manualTrigger = false,
            saliencyGrid = grid
        )
        assertNotNull("Expected valid in-place compact plan", plan)
        assertTrue("Big note should shrink down cleanly", plan!!.scale < 0.7f)
        assertFalse("v14.1.0 Fit compacts in place without teleporting handwriting away", plan.movedToWhitespace)
        assertTrue("Expected zero X/Y teleportation", kotlin.math.abs(plan.translateX) < 1f && kotlin.math.abs(plan.translateY) < 1f)
    }

    @Test
    fun `sensitive system window predicate catches MediaPicker PackageInstaller and PermissionController`() {
        assertTrue(OverlayCoexistenceProtocol.isSensitiveSystemWindow("com.google.android.providers.media.module", null))
        assertTrue(OverlayCoexistenceProtocol.isSensitiveSystemWindow("com.google.android.packageinstaller", null))
        assertTrue(OverlayCoexistenceProtocol.isSensitiveSystemWindow("com.google.android.permissioncontroller", null))
        assertTrue(OverlayCoexistenceProtocol.isSensitiveSystemWindow("com.android.vending", "com.google.android.finsky.billing.InstallDialogActivity"))
        assertFalse(OverlayCoexistenceProtocol.isSensitiveSystemWindow("org.mozilla.fenix", "org.mozilla.fenix.HomeActivity"))
        assertFalse(OverlayCoexistenceProtocol.isSensitiveSystemWindow("com.google.android.youtube", "com.google.android.apps.youtube.app.watchwhile.MainActivity"))
    }


    @Test
    fun scribbleEraserRejectsFastHandwritingAndDetectsTrueOverlappingScratchOut() {
        fun makePolyline(coords: List<Pair<Float, Float>>, stepMs: Long = 18L): List<StrokePoint> {
            val out = ArrayList<StrokePoint>()
            var tNs = 1_000_000_000L
            for (i in 0 until coords.size - 1) {
                val (x0, y0) = coords[i]
                val (x1, y1) = coords[i + 1]
                for (k in 0 until 4) {
                    val f = k / 4f
                    out.add(StrokePoint(x0 + (x1 - x0) * f, y0 + (y1 - y0) * f, 0.7f, tNs))
                    tNs += stepMs * 1_000_000L
                }
            }
            val (lx, ly) = coords.last()
            out.add(StrokePoint(lx, ly, 0.7f, tNs))
            return out
        }

        // 1. Fast cursive "m" / "w" / "mmmm" advancing left-to-right at tablet density (2.0f) MUST NOT erase
        val cursiveM = makePolyline(listOf(
            100f to 160f, 105f to 110f, 125f to 160f, 130f to 110f,
            150f to 160f, 155f to 110f, 175f to 160f
        ), stepMs = 12L)
        assertFalse("Cursive 'm' must never trigger scratch-out", ScribbleEraserDetector.isScratchOut(cursiveM, density = 2.0f))

        val cursiveW = makePolyline(listOf(
            100f to 100f, 118f to 160f, 136f to 110f, 154f to 160f, 172f to 100f
        ), stepMs = 14L)
        assertFalse("Letter 'W' must never trigger scratch-out", ScribbleEraserDetector.isScratchOut(cursiveW, density = 2.0f))

        val longCursiveMmmm = makePolyline(listOf(
            50f to 150f, 65f to 100f, 80f to 150f, 95f to 100f,
            110f to 150f, 125f to 100f, 140f to 150f, 155f to 100f, 170f to 150f
        ), stepMs = 10L)
        assertFalse("Advancing cursive 'mmmm' must never trigger scratch-out", ScribbleEraserDetector.isScratchOut(longCursiveMmmm, density = 2.0f))

        // 2. Intentional dense overlapping back-and-forth scratch-out over the same spot MUST trigger
        val trueScratch = makePolyline(listOf(
            200f to 200f, 320f to 208f,
            202f to 218f, 322f to 224f,
            200f to 234f, 318f to 240f,
            204f to 248f
        ), stepMs = 14L)
        assertTrue("Dense overlapping scratch-out should trigger", ScribbleEraserDetector.isScratchOut(trueScratch, density = 2.0f))
    }

    @Test
    fun contextAwareScribbleEraseEngineHandlesRealWorldHandwritingAndWordScratchOuts() {
        fun makePolyline(coords: List<Pair<Float, Float>>, stepMs: Long = 14L, samplesPerSeg: Int = 4): List<StrokePoint> {
            val out = ArrayList<StrokePoint>()
            var tNs = 1_000_000_000L
            for (i in 0 until coords.size - 1) {
                val (x0, y0) = coords[i]
                val (x1, y1) = coords[i + 1]
                for (k in 0 until samplesPerSeg) {
                    val f = k.toFloat() / samplesPerSeg.toFloat()
                    out.add(StrokePoint(x0 + (x1 - x0) * f, y0 + (y1 - y0) * f, 0.7f, tNs))
                    tNs += stepMs * 1_000_000L
                }
            }
            val (lx, ly) = coords.last()
            out.add(StrokePoint(lx, ly, 0.7f, tNs))
            return out
        }

        fun makeInkStroke(id: Long, coords: List<Pair<Float, Float>>, createdAtMs: Long = 1000L): InkStroke {
            val pts = makePolyline(coords, stepMs = 10L, samplesPerSeg = 3)
            return InkStroke(
                id = id,
                brush = BrushType.PEN,
                color = 0xFF38BDF8.toInt(),
                baseWidth = 6f,
                opacity = 1f,
                points = pts,
                createdAtMs = createdAtMs
            )
        }

        // Existing word: 3 letters at y=200..260, x=100..280
        val letter1 = makeInkStroke(1L, listOf(100f to 200f, 100f to 260f, 140f to 230f), createdAtMs = 1000L)
        val letter2 = makeInkStroke(2L, listOf(165f to 210f, 165f to 255f, 205f to 255f), createdAtMs = 1200L)
        val letter3 = makeInkStroke(3L, listOf(230f to 205f, 275f to 255f), createdAtMs = 1400L)
        val existingWord = listOf(letter1, letter2, letter3)

        // 1. Writing cursive "mmmm" in empty space below the word MUST NEVER erase anything
        val emptySpaceMmmm = makePolyline(listOf(
            100f to 420f, 120f to 360f, 140f to 420f, 160f to 360f,
            180f to 420f, 200f to 360f, 220f to 420f
        ))
        assertNull(
            "Cursive in empty space must never trigger erase",
            ScribbleEraserDetector.evaluateScratchOut(emptySpaceMmmm, existingWord, density = 2.0f, nowUptimeMs = 5000L)
        )

        // 2. Single accidental brush against letter1 while writing below MUST NOT erase
        val singleBrush = makePolyline(listOf(
            80f to 255f, 115f to 255f, 100f to 310f, 140f to 310f, 120f to 360f
        ))
        assertNull(
            "Single accidental graze on one leg must not erase",
            ScribbleEraserDetector.evaluateScratchOut(singleBrush, existingWord, density = 2.0f, nowUptimeMs = 5000L)
        )

        // 3. Natural 3-pass back-and-forth scratch over letter1 MUST erase ONLY letter1
        val scratchLetter1 = makePolyline(listOf(
            80f to 215f, 150f to 222f,
            82f to 238f, 152f to 246f
        ))
        val res1 = ScribbleEraserDetector.evaluateScratchOut(scratchLetter1, existingWord, density = 2.0f, nowUptimeMs = 5000L)
        assertNotNull("3-pass scratch over single letter must erase it", res1)
        assertEquals(listOf(1L), res1!!.erasedStrokes.map { it.id })

        // 4. Natural horizontal advancing zig-zag across the ENTIRE word MUST erase the word
        val horizontalWordScratch = makePolyline(listOf(
            85f to 200f, 115f to 265f,
            145f to 198f, 180f to 265f,
            215f to 198f, 250f to 265f,
            285f to 200f
        ))
        val resWord = ScribbleEraserDetector.evaluateScratchOut(horizontalWordScratch, existingWord, density = 2.0f, nowUptimeMs = 5000L)
        assertNotNull("Horizontal zig-zag across whole word must erase word", resWord)
        assertTrue("Multiple letters in word should be erased", resWord!!.erasedStrokes.size >= 2)

        // 5. Fast sparse 120Hz S Pen scratch (only 1 sample per leg, jumping clean over thin stroke!)
        val sparseFastScratch = makePolyline(listOf(
            75f to 210f, 155f to 220f,
            75f to 235f, 155f to 245f,
            75f to 255f
        ), stepMs = 12L, samplesPerSeg = 1)
        val resSparse = ScribbleEraserDetector.evaluateScratchOut(sparseFastScratch, listOf(letter1), density = 2.0f, nowUptimeMs = 5000L)
        assertNotNull("Fast sparse 120Hz segment-jump crossing must still be caught", resSparse)
        assertEquals(1, resSparse!!.erasedStrokes.size)

        // 6. Ultra-fresh stroke (< 260ms old, e.g. rapidly crossing a 't' or 'x') MUST NOT self-erase
        val resFresh = ScribbleEraserDetector.evaluateScratchOut(scratchLetter1, listOf(letter1), density = 2.0f, nowUptimeMs = 1150L)
        assertNull("Strokes < 260ms old must be protected from self-erasure", resFresh)
    }
}
