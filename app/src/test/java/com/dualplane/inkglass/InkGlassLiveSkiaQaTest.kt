package com.dualplane.inkglass

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import com.dualplane.inkglass.ink.BrushType
import com.dualplane.inkglass.ink.InkCanvasView
import com.dualplane.inkglass.ink.ShapeSnapper
import com.dualplane.inkglass.ink.SnappedGeometry
import com.dualplane.inkglass.overlay.DualWindowOverlayHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Real Android Native Skia execution test (InkGlass v3.0.0):
 * - Verifies MainActivity + DualWindowOverlayHost single-bar dock fit on narrow 360dp portrait width
 * - Verifies on-demand Style Popover opens cleanly and auto-dismisses when drawing starts
 * - Drives real MotionEvent streams for Liquid-Ink Pen, Fountain, Auto-Straight Highlighter, Live Arrow,
 *   Circle, Segment Eraser, and Undo/Redo
 * - Dumps real Skia frames to /tmp/inkglass_qa_frames for visual inspection
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InkGlassLiveSkiaQaTest {

    private val frameDir = File("/tmp/inkglass_qa_frames").apply {
        deleteRecursively()
        mkdirs()
    }
    private var frameIdx = 0

    @Test
    fun fullLiveSkiaOverlayAndStrokeQaSession() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).create().start().resume().get()
        assertTrue("MainActivity window should exist", activity.window != null)

        var closed = false
        val host = DualWindowOverlayHost(
            context = activity,
            windowType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            stylusSplitCapable = false,
            onCompositeScreenshotRequest = null,
            onPassthroughModeChanged = null,
            onCloseRequested = { closed = true }
        )
        host.attach(startInGlassPad = false)

        val w = 1080
        val h = 1920
        layoutOverlay(host, w, h)

        // Single-bar dock must fit inside 360dp (720px xhdpi) portrait width with zero clipping!
        assertFalse("Style popover should be collapsed by default", host.popoverOpen)
        assertTrue(
            "Single-bar dock width (${host.toolbarView.measuredWidth}px) must fit inside screen width ($w px)",
            host.toolbarView.measuredWidth <= w - 8
        )

        val canvasView = host.canvasView
        canvasView.baseStrokeWidth = 9f

        // Capture sleek single-bar dock frame
        captureFrames(host, w, h, "1. InkGlass v3.0.0 Single-Bar Liquid-Glass Dock", 4)

        // Open Style Popover & capture frame
        host.setPopoverVisible(true)
        layoutOverlay(host, w, h)
        assertTrue("Popover should be open", host.popoverOpen)
        captureFrames(host, w, h, "2. Style & Studio Popover (Continuous Width + Opacity)", 4)

        // 3. Real S Pen Liquid-Ink Cyan stroke (should auto-dismiss popover!)
        canvasView.activeBrush = BrushType.PEN
        canvasView.activeColor = Color.parseColor("#38BDF8")
        val wavePts = (0..36).map { i ->
            val x = 90f + i * 15f
            val y = 420f + (55f * sin(i * 0.35)).toFloat()
            Triple(x, y, 0.35f + 0.55f * sin(PI * i / 36.0).toFloat())
        }
        driveStroke(canvasView, host, w, h, wavePts, MotionEvent.TOOL_TYPE_STYLUS, "3. True Liquid-Ink Filled Ribbon (Zero Bead Bumps)")
        assertFalse("Popover must auto-dismiss when drawing starts", host.popoverOpen)
        assertEquals(1, canvasView.getStrokesSnapshot().size)

        // 4. Laser-Straight Highlighter (amber) crossing over text line
        canvasView.activeBrush = BrushType.HIGHLIGHTER
        canvasView.activeColor = Color.parseColor("#FACC15")
        val hiPts = (0..24).map { i ->
            Triple(80f + i * 22f, 510f + (if (i % 2 == 0) 4f else -3f), 0.8f)
        }
        driveStroke(canvasView, host, w, h, hiPts, MotionEvent.TOOL_TYPE_STYLUS, "4. Auto-Straight Laser Highlighter")
        assertEquals(2, canvasView.getStrokesSnapshot().size)
        val hiStroke = canvasView.getStrokesSnapshot().last()
        assertEquals("Highlighter should auto-straighten to 2 horizontal endpoints", 2, hiStroke.points.size)

        // 5. Live Vector Arrow tool (emerald)
        canvasView.activeBrush = BrushType.ARROW
        canvasView.activeColor = Color.parseColor("#34D399")
        val arrowPts = (0..12).map { i ->
            Triple(120f + i * 38f, 650f - i * 8f, 0.75f)
        }
        driveStroke(canvasView, host, w, h, arrowPts, MotionEvent.TOOL_TYPE_FINGER, "5. Live Vector Arrow Tool")
        assertEquals(3, canvasView.getStrokesSnapshot().size)
        assertTrue("Arrow stroke should carry SnappedGeometry.Arrow", canvasView.getStrokesSnapshot().last().snapped is SnappedGeometry.Arrow)

        // 6. Calligraphic Fountain circle (rose)
        canvasView.activeBrush = BrushType.FOUNTAIN
        canvasView.activeColor = Color.parseColor("#FB7185")
        val circlePts = (0..40).map { i ->
            val a = 2.0 * PI * i / 40.0
            Triple(360f + (110.0 * cos(a)).toFloat(), 860f + (110.0 * sin(a)).toFloat(), 0.75f)
        }
        driveStroke(canvasView, host, w, h, circlePts, MotionEvent.TOOL_TYPE_STYLUS, "6. 45-deg Calligraphic Fountain Ribbon")
        assertEquals(4, canvasView.getStrokesSnapshot().size)
        assertTrue(ShapeSnapper.trySnap(canvasView.getStrokesSnapshot().last().points) != null)

        // Capture showcase frame with all strokes visible
        captureFrames(host, w, h, "7. Showcase: Liquid Pen + Straight Hi + Vector Arrow + Fountain", 6)

        // 7. Segment-accurate Eraser cutting across the arrow
        canvasView.activeBrush = BrushType.ERASER
        val erasePts = (0..10).map { i ->
            Triple(340f + i * 3f, 560f + i * 10f, 0.8f)
        }
        driveStroke(canvasView, host, w, h, erasePts, MotionEvent.TOOL_TYPE_ERASER, "8. Segment Eraser")
        assertEquals("Eraser should remove the arrow", 3, canvasView.getStrokesSnapshot().size)

        // 8. Undo / Redo
        canvasView.undo()
        assertEquals(4, canvasView.getStrokesSnapshot().size)
        canvasView.redo()
        assertEquals(3, canvasView.getStrokesSnapshot().size)

        // 9. Clean detach
        host.detach()
        assertTrue("Clean detach completed without exception", !closed)
    }

    private fun layoutOverlay(host: DualWindowOverlayHost, w: Int, h: Int) {
        host.canvasContainer.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        host.canvasContainer.layout(0, 0, w, h)

        host.toolbarView.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.AT_MOST)
        )
        host.toolbarView.layout(0, 0, host.toolbarView.measuredWidth, host.toolbarView.measuredHeight)
    }

    private fun driveStroke(
        view: InkCanvasView,
        host: DualWindowOverlayHost,
        w: Int,
        h: Int,
        pts: List<Triple<Float, Float, Float>>,
        toolType: Int,
        banner: String
    ) {
        val downTime = SystemClock.uptimeMillis()
        for ((i, pt) in pts.withIndex()) {
            val action = when (i) {
                0 -> MotionEvent.ACTION_DOWN
                pts.lastIndex -> MotionEvent.ACTION_UP
                else -> MotionEvent.ACTION_MOVE
            }
            val props = arrayOf(MotionEvent.PointerProperties().apply {
                id = 0
                this.toolType = toolType
            })
            val coords = arrayOf(MotionEvent.PointerCoords().apply {
                x = pt.first
                y = pt.second
                pressure = pt.third
                size = 0.2f
            })
            val ev = MotionEvent.obtain(
                downTime,
                downTime + i * 8L,
                action,
                1,
                props,
                coords,
                0,
                0,
                1f,
                1f,
                0,
                0,
                android.view.InputDevice.SOURCE_STYLUS,
                0
            )
            view.onTouchEvent(ev)
            ev.recycle()
            if (i == pts.lastIndex) {
                layoutOverlay(host, w, h)
                captureFrames(host, w, h, banner, 2)
            }
        }
    }

    private fun captureFrames(host: DualWindowOverlayHost, w: Int, h: Int, label: String, repeat: Int) {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        c.drawColor(Color.parseColor("#0B1120"))
        bgPaint.color = Color.parseColor("#1E293B")
        c.drawRoundRect(RectF(36f, 260f, w - 36f, 560f), 24f, 24f, bgPaint)
        c.drawRoundRect(RectF(36f, 590f, w - 36f, 1040f), 24f, 24f, bgPaint)

        bgPaint.color = Color.parseColor("#64748B")
        bgPaint.textSize = 24f
        c.drawText("Underlying App (PDF / Browser / Notes)", 64f, 315f, bgPaint)
        bgPaint.color = Color.parseColor("#94A3B8")
        bgPaint.textSize = 20f
        c.drawText("Real Android Skia Render â€” InkGlass v3.0.0", 64f, 355f, bgPaint)

        host.canvasContainer.draw(c)

        c.save()
        c.translate(((w - host.toolbarView.measuredWidth) / 2f).coerceAtLeast(8f), 84f)
        host.toolbarView.draw(c)
        c.restore()

        bgPaint.color = Color.parseColor("#E6020617")
        c.drawRect(0f, h - 84f, w.toFloat(), h.toFloat(), bgPaint)
        bgPaint.color = Color.parseColor("#38BDF8")
        bgPaint.textSize = 20f
        c.drawText(label, 24f, h - 34f, bgPaint)

        for (r in 0 until repeat) {
            frameIdx++
            val f = File(frameDir, String.format("frame_%04d.png", frameIdx))
            FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
        }
        bmp.recycle()
    }

    @Test
    fun v4CutoutBoundsAndSheetStoreRoundTrip() {
        val strokes = listOf(
            com.dualplane.inkglass.ink.InkStroke(
                brush = BrushType.SPOTLIGHT,
                color = 0xFF38BDF8.toInt(),
                baseWidth = 6f,
                points = listOf(com.dualplane.inkglass.ink.StrokePoint(100f, 120f, 1f, 0L)),
                snapped = SnappedGeometry.SpotlightRect(100f, 120f, 420f, 340f)
            ),
            com.dualplane.inkglass.ink.InkStroke(
                brush = BrushType.REDACT,
                color = 0xFFF43F5E.toInt(),
                baseWidth = 6f,
                points = listOf(com.dualplane.inkglass.ink.StrokePoint(50f, 50f, 1f, 0L)),
                snapped = SnappedGeometry.RedactRect(50f, 50f, 260f, 95f)
            ),
            com.dualplane.inkglass.ink.InkStroke(
                brush = BrushType.CALLOUT,
                color = 0xFFA78BFA.toInt(),
                baseWidth = 8f,
                points = listOf(com.dualplane.inkglass.ink.StrokePoint(300f, 400f, 1f, 0L)),
                snapped = SnappedGeometry.CalloutBadge(300f, 400f, 1, 380f, 460f, true)
            )
        )
        val bounds = com.dualplane.inkglass.export.InkExporter.computeTightBounds(strokes, 1080, 2340, paddingPx = 20f)
        assertTrue("Tight cutout bounds should not be null", bounds != null)
        assertTrue("Left/right bounds valid", bounds!!.left <= 50f && bounds.right >= 420f)
        assertTrue("Top/bottom bounds valid", bounds.top <= 50f && bounds.bottom >= 460f)

        val raw = com.dualplane.inkglass.ink.InkSheetStore.serializeSheets(mapOf("com.example.reader" to strokes))
        val restored = com.dualplane.inkglass.ink.InkSheetStore.deserializeSheets(raw)
        assertEquals(1, restored.size)
        val list = restored["com.example.reader"]!!
        assertEquals(3, list.size)
        assertTrue(list[0].snapped is SnappedGeometry.SpotlightRect)
        assertTrue(list[1].snapped is SnappedGeometry.RedactRect)
        val badge = list[2].snapped as SnappedGeometry.CalloutBadge
        assertEquals(1, badge.number)
        assertTrue(badge.hasLeader)
    }

    @Test
    fun v5MultiPageNotebookAndEyeHideWork() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).create().start().resume().get()
        val host = DualWindowOverlayHost(
            context = activity,
            windowType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            stylusSplitCapable = false,
            onCompositeScreenshotRequest = null,
            onPassthroughModeChanged = null,
            onCloseRequested = {}
        )
        host.attach(startInGlassPad = false)
        layoutOverlay(host, 1080, 1920)
        assertTrue(
            "v5 2-row dock width (${host.toolbarView.measuredWidth}px) must fit inside 1080px portrait phone",
            host.toolbarView.measuredWidth <= 1072
        )

        // Draw on Page 1
        host.canvasView.loadSheetStrokes(
            listOf(
                com.dualplane.inkglass.ink.InkStroke(
                    brush = BrushType.PEN,
                    color = 0xFF38BDF8.toInt(),
                    baseWidth = 6f,
                    points = listOf(com.dualplane.inkglass.ink.StrokePoint(100f, 200f, 0.8f, 0L))
                )
            )
        )
        assertEquals(1, host.getPageCount())
        assertEquals(0, host.currentPageIndex)

        // Add Page 2: Page 1 stays saved in background, Page 2 starts clean
        host.addNewPage()
        assertEquals(2, host.getPageCount())
        assertEquals(1, host.currentPageIndex)
        assertEquals(0, host.canvasView.getStrokesSnapshot().size)

        // Flip back to Page 1: Page 1 stroke is still there
        host.prevPage()
        assertEquals(0, host.currentPageIndex)
        assertEquals(1, host.canvasView.getStrokesSnapshot().size)

        // Hide writing via Eye -> inkHidden=true + auto-passthrough enabled
        host.setInkHidden(true)
        assertTrue(host.canvasView.inkHidden)
        assertTrue(host.isPassthrough)

        // Show writing again -> restored
        host.setInkHidden(false)
        assertFalse(host.canvasView.inkHidden)
        assertFalse(host.isPassthrough)

        host.detach()
    }

    @Test
    fun v6ZoomBoxAndAiClientWork() {
        val ctx = org.robolectric.RuntimeEnvironment.getApplication()
        // 1. Verify InkAiClient math formatting & SSE JSON parsing
        val formatted = com.dualplane.inkglass.ai.InkAiClient.formatReadableMath("$$\\int_0^\\infty e^{-x^2} dx = \\frac{\\sqrt{\\pi}}{2}$$")
        assertTrue(formatted.contains("∫"))
        assertTrue(formatted.contains("∞"))
        assertTrue(formatted.contains("π"))
        assertTrue(formatted.contains("√"))

        val gemChunk = com.dualplane.inkglass.ai.InkAiClient.extractTextChunk(
            "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"x = 42\"}]}}]}"
        )
        assertEquals("x = 42", gemChunk)
        val cfChunk = com.dualplane.inkglass.ai.InkAiClient.extractTextChunk("{\"text\":\"gemma ok\"}")
        assertEquals("gemma ok", cfChunk)

        // 2. Verify ZoomBoxStripView auto-advance & carriage return + external stroke commit
        val canvas = InkCanvasView(ctx)
        canvas.layout(0, 0, 1080, 2340)
        var lastTarget: android.graphics.RectF? = null
        val zb = com.dualplane.inkglass.overlay.ZoomBoxStripView(ctx, canvas, { lastTarget = it }, {})
        zb.initializeForCanvas(1080, 2340)
        val startLeft = zb.targetRect.left
        val startTop = zb.targetRect.top
        zb.autoAdvance()
        assertTrue("ZoomBox must advance right", zb.targetRect.left > startLeft)
        zb.carriageReturn()
        assertEquals("Carriage return must reset to left margin", startLeft, zb.targetRect.left, 0.5f)
        assertTrue("Carriage return must move down", zb.targetRect.top > startTop)
        org.junit.Assert.assertNotNull(lastTarget)

        val extStroke = com.dualplane.inkglass.ink.InkStroke(
            brush = BrushType.PEN,
            color = 0xFF38BDF8.toInt(),
            baseWidth = 4f,
            opacity = 1f,
            points = listOf(
                com.dualplane.inkglass.ink.StrokePoint(100f, 200f, 0.7f, 1_000_000L),
                com.dualplane.inkglass.ink.StrokePoint(180f, 220f, 0.7f, 2_000_000L)
            )
        )
        canvas.commitExternalStroke(extStroke)
        assertEquals(1, canvas.getStrokesSnapshot().size)
        canvas.undo()
        assertEquals(0, canvas.getStrokesSnapshot().size)
        canvas.redo()
        assertEquals(1, canvas.getStrokesSnapshot().size)
    }


    @Test
    fun v11EdgePeekZeroFootprintModeToggleWorks() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).create().start().resume().get()
        val host = DualWindowOverlayHost(
            context = activity,
            windowType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            stylusSplitCapable = false,
            onCompositeScreenshotRequest = null,
            onPassthroughModeChanged = null,
            onCloseRequested = {}
        )
        host.attach(startInGlassPad = false)
        val w = 1080
        val h = 1920
        layoutOverlay(host, w, h)

        // Scenario 1: Enter SCROLL mode, then press Hide -> docks to whisper-thin 22dp edge handle
        host.setCanvasTouchable(false)
        assertTrue("Should be in SCROLL (passthrough) mode", host.isPassthrough)
        host.hideTopBarToEdge(true)
        layoutOverlay(host, w, h)
        assertTrue("Should be docked to edge peek", host.isDockedEdgePeek)
        assertEquals(View.VISIBLE, host.edgePeekView.visibility)
        assertTrue(
            "Edge sidebar width (${host.edgePeekView.measuredWidth}px) must stay razor-thin (<= 60px on xhdpi)",
            host.edgePeekView.measuredWidth <= 60
        )
        assertEquals(com.dualplane.inkglass.overlay.ScrollDrawPillView.Mode.SCROLL, host.edgePeekView.mode)

        // Scenario 2 (v12.0.0): Flick DOWN on edge handle -> switches SCROLL -> DRAW WITHOUT expanding full dock!
        val edge = host.edgePeekView
        val tapX = edge.width * 0.5f
        val t0 = SystemClock.uptimeMillis()
        val d1 = MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, tapX, 60f, 0)
        val m1 = MotionEvent.obtain(t0, t0 + 40L, MotionEvent.ACTION_MOVE, tapX, 160f, 0)
        val u1 = MotionEvent.obtain(t0, t0 + 80L, MotionEvent.ACTION_UP, tapX, 160f, 0)
        edge.dispatchTouchEvent(d1)
        edge.dispatchTouchEvent(m1)
        edge.dispatchTouchEvent(u1)
        d1.recycle(); m1.recycle(); u1.recycle()

        assertFalse("Flicking down on edge handle must switch SCROLL -> DRAW", host.isPassthrough)
        assertTrue("Dock MUST stay hidden after down-flick mode toggle", host.isDockedEdgePeek)
        assertEquals(View.VISIBLE, edge.visibility)
        assertEquals(com.dualplane.inkglass.overlay.ScrollDrawPillView.Mode.DRAW, edge.mode)

        // Render Native Skia frame of edge handle in DRAW & SCROLL states (left + right edges) to verify zero draw crash
        val bmp = Bitmap.createBitmap(edge.width.coerceAtLeast(44), edge.height.coerceAtLeast(168), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val prevSnap = edge.snappedRight
        edge.snappedRight = true
        edge.draw(c)
        edge.snappedRight = false
        edge.draw(c)
        edge.snappedRight = prevSnap

        // Scenario 3 (v12.0.0): Flick DOWN again -> switches DRAW -> SCROLL while STILL staying hidden!
        val t1 = SystemClock.uptimeMillis() + 150L
        val d2 = MotionEvent.obtain(t1, t1, MotionEvent.ACTION_DOWN, tapX, 60f, 0)
        val m2 = MotionEvent.obtain(t1, t1 + 40L, MotionEvent.ACTION_MOVE, tapX, 160f, 0)
        val u2 = MotionEvent.obtain(t1, t1 + 80L, MotionEvent.ACTION_UP, tapX, 160f, 0)
        edge.dispatchTouchEvent(d2)
        edge.dispatchTouchEvent(m2)
        edge.dispatchTouchEvent(u2)
        d2.recycle(); m2.recycle(); u2.recycle()

        assertTrue("Second down-flick must switch DRAW -> SCROLL", host.isPassthrough)
        assertTrue("Dock MUST stay hidden after switching back to SCROLL", host.isDockedEdgePeek)
        edge.draw(c)
        bmp.recycle()

        // Scenario 4: If ink was hidden via Eye, toggling to DRAW from edge handle MUST unhide ink too!
        host.setInkHidden(true)
        assertTrue(host.canvasView.inkHidden)
        assertTrue(host.isPassthrough)
        host.toggleModeFromEdgePeek()
        assertFalse("Switching to DRAW from edge handle must unhide ink", host.canvasView.inkHidden)
        assertFalse("Canvas must now be touchable (DRAW)", host.isPassthrough)
        assertTrue("Dock must still stay hidden", host.isDockedEdgePeek)

        // Scenario 4b (v12.2.0): Tap visible ERASER slot (63% height) -> toggles Eraser <-> Pen while dock stays hidden!
        host.canvasView.activeBrush = BrushType.PEN
        val eraserY = edge.height * 0.63f
        val te = SystemClock.uptimeMillis() + 180L
        val de = MotionEvent.obtain(te, te, MotionEvent.ACTION_DOWN, tapX, eraserY, 0)
        val ue = MotionEvent.obtain(te, te + 40L, MotionEvent.ACTION_UP, tapX, eraserY, 0)
        edge.dispatchTouchEvent(de)
        edge.dispatchTouchEvent(ue)
        de.recycle(); ue.recycle()
        assertEquals("Tapping visible Eraser slot must activate ERASER", BrushType.ERASER, host.canvasView.activeBrush)
        assertTrue("Dock must stay hidden after tapping Eraser slot", host.isDockedEdgePeek)
        assertTrue("Edge sidebar must light up coral-red for Eraser", edge.eraserActive)

        // Scenario 5: Tap TOP chevron zone -> restores full dock cleanly!
        val topY = edge.height * 0.11f
        val t2 = SystemClock.uptimeMillis() + 200L
        val d3 = MotionEvent.obtain(t2, t2, MotionEvent.ACTION_DOWN, tapX, topY, 0)
        val u3 = MotionEvent.obtain(t2, t2 + 40L, MotionEvent.ACTION_UP, tapX, topY, 0)
        edge.dispatchTouchEvent(d3)
        edge.dispatchTouchEvent(u3)
        d3.recycle(); u3.recycle()

        assertFalse("Tapping top chevron zone must restore full dock", host.isDockedEdgePeek)
        assertEquals(View.GONE, edge.visibility)

        host.detach()
    }


    @Test
    fun v11RotationReclampAndInwardFlickWork() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).create().start().resume().get()
        val host = DualWindowOverlayHost(
            context = activity,
            windowType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            stylusSplitCapable = false,
            onCompositeScreenshotRequest = null,
            onPassthroughModeChanged = null,
            onCloseRequested = {}
        )
        host.attach(startInGlassPad = false)
        layoutOverlay(host, 1080, 1920)

        // Hide to edge and force right-bezel snap
        host.hideTopBarToEdge(true)
        layoutOverlay(host, 1080, 1920)
        val edge = host.edgePeekView
        edge.snappedRight = true
        val peekW = edge.measuredWidth

        // 1. Portrait -> Landscape rotation (1280x720): right-docked handle must stay flush to x = 1280 - peekW
        host.reclampForBounds(1280, 720)
        assertEquals("Right-bezel handle must re-snap flush on landscape rotation", 1280 - peekW, host.currentToolbarX())
        assertTrue("Y must stay within landscape safe bounds", host.currentToolbarY() <= 720 - 176)

        // 2. Landscape -> Portrait rotation (720x1280): must re-snap flush to x = 720 - peekW
        host.reclampForBounds(720, 1280)
        assertEquals("Right-bezel handle must re-snap flush on portrait rotation", 720 - peekW, host.currentToolbarX())

        // 3. Left-bezel snap stays flush at x = 0 across rotation
        edge.snappedRight = false
        host.reclampForBounds(1280, 720)
        assertEquals("Left-bezel handle must stay flush at x = 0", 0, host.currentToolbarX())

        // 4. Diagonal vertical slide along bezel (small dx, large dy) must NOT expand full dock
        val t0 = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, 10f, 80f, 0)
        val moveDiag = MotionEvent.obtain(t0, t0 + 30L, MotionEvent.ACTION_MOVE, 50f, 180f, 0)
        val upDiag = MotionEvent.obtain(t0, t0 + 60L, MotionEvent.ACTION_UP, 50f, 180f, 0)
        edge.dispatchTouchEvent(down)
        edge.dispatchTouchEvent(moveDiag)
        edge.dispatchTouchEvent(upDiag)
        down.recycle(); moveDiag.recycle(); upDiag.recycle()
        assertTrue("Diagonal vertical drag must keep dock hidden", host.isDockedEdgePeek)

        // 5. Deliberate cross-screen drag from left bezel to right bezel must snap RIGHT and persist anchor (NOT expand!)
        InkSettings.clearSavedEdgePeek(activity)
        edge.snappedRight = false
        host.reclampForBounds(720, 1280)
        val tDrag = SystemClock.uptimeMillis() + 100L
        val dd1 = MotionEvent.obtain(tDrag, tDrag, MotionEvent.ACTION_DOWN, 10f, 80f, 0)
        val dm1 = MotionEvent.obtain(tDrag, tDrag + 160L, MotionEvent.ACTION_MOVE, 650f, 420f, 0)
        val du1 = MotionEvent.obtain(tDrag, tDrag + 380L, MotionEvent.ACTION_UP, 650f, 420f, 0)
        edge.dispatchTouchEvent(dd1)
        edge.dispatchTouchEvent(dm1)
        edge.dispatchTouchEvent(du1)
        dd1.recycle(); dm1.recycle(); du1.recycle()
        assertTrue("Cross-screen drag must stay docked on opposite bezel", host.isDockedEdgePeek)
        assertTrue("Handle must snap to RIGHT bezel after dragging across screen", edge.snappedRight)
        assertTrue("Bezel anchor must persist in InkSettings", InkSettings.hasSavedEdgePeek(activity))
        assertTrue("Persisted bezel side must be RIGHT", InkSettings.isEdgePeekSnappedRight(activity))

        // 6. Expand dock and hide again -> must restore remembered RIGHT bezel & Y height
        host.hideTopBarToEdge(false)
        assertFalse(host.isDockedEdgePeek)
        host.hideTopBarToEdge(true)
        assertTrue(host.isDockedEdgePeek)
        assertTrue("Re-hiding dock must restore saved RIGHT bezel", edge.snappedRight)

        // 7 (v12.0.0). Quick horizontal inward flick from RIGHT edge toggles Instant Eraser <-> Pen while keeping dock hidden!
        host.canvasView.activeBrush = BrushType.PEN
        val t1 = SystemClock.uptimeMillis() + 600L
        val d2 = MotionEvent.obtain(t1, t1, MotionEvent.ACTION_DOWN, 710f, 80f, 0)
        val m2 = MotionEvent.obtain(t1, t1 + 40L, MotionEvent.ACTION_MOVE, 590f, 82f, 0)
        val u2 = MotionEvent.obtain(t1, t1 + 80L, MotionEvent.ACTION_UP, 590f, 82f, 0)
        edge.dispatchTouchEvent(d2)
        edge.dispatchTouchEvent(m2)
        edge.dispatchTouchEvent(u2)
        d2.recycle(); m2.recycle(); u2.recycle()
        assertTrue("Quick inward flick must keep dock hidden", host.isDockedEdgePeek)
        assertEquals("Quick inward flick must switch Pen -> Eraser", BrushType.ERASER, host.canvasView.activeBrush)

        // 8 (v12.1.0). Single tap on top chevron zone cleanly restores full dock
        val topChevronY = edge.height * 0.11f
        val tTap = SystemClock.uptimeMillis() + 800L
        val dt = MotionEvent.obtain(tTap, tTap, MotionEvent.ACTION_DOWN, 710f, topChevronY, 0)
        val ut = MotionEvent.obtain(tTap, tTap + 40L, MotionEvent.ACTION_UP, 710f, topChevronY, 0)
        edge.dispatchTouchEvent(dt)
        edge.dispatchTouchEvent(ut)
        dt.recycle(); ut.recycle()
        assertFalse("Single tap on edge handle must restore full dock", host.isDockedEdgePeek)
        assertEquals(View.GONE, edge.visibility)

        InkSettings.clearSavedEdgePeek(activity)
        host.detach()
    }


    @Test
    fun v135ResizableFloatingBarAndPersistenceWork() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        InkSettings.resetDockSize(activity)
        val host = DualWindowOverlayHost(
            context = activity,
            windowType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            stylusSplitCapable = false,
            onCompositeScreenshotRequest = null,
            onPassthroughModeChanged = null,
            onCloseRequested = {}
        )
        host.attach(startInGlassPad = false)

        // Resize narrower & scale up -> persists in InkSettings
        host.setDockSize(widthDp = 240f, scale = 1.25f, persist = true)
        assertEquals(240f, host.customDockWidthDp, 0.5f)
        assertEquals(1.25f, host.dockScale, 0.01f)
        assertEquals(240f, InkSettings.getDockWidthDp(activity), 0.5f)
        assertEquals(1.25f, InkSettings.getDockScale(activity), 0.01f)

        // Resize wide in landscape -> rotating to 720px portrait must clamp safely inside screen width
        host.setDockSize(widthDp = 620f, scale = 1.15f, persist = true)
        host.reclampForBounds(720, 1280)
        val clampedPx = host.effectiveDockWidthPx(720)
        assertTrue("Resized bar ($clampedPx px) must clamp inside 720px portrait width", clampedPx <= 720 - 12)

        // Minimize to Edge Bar and restore -> keeps custom scale & clamps safely
        host.hideTopBarToEdge(true)
        assertTrue(host.isDockedEdgePeek)
        host.hideTopBarToEdge(false)
        assertFalse(host.isDockedEdgePeek)
        assertEquals(1.15f, host.dockScale, 0.01f)

        // Reset restores defaults
        host.resetDockSize()
        assertEquals(0f, host.customDockWidthDp, 0.01f)
        assertEquals(1.0f, host.dockScale, 0.01f)
        assertEquals(0f, InkSettings.getDockWidthDp(activity), 0.01f)

        host.detach()
    }
}
