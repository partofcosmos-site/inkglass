package com.dualplane.inkglass.ink

import android.content.Context
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import androidx.input.motionprediction.MotionEventPredictor
import java.util.ArrayDeque
import kotlin.math.hypot
import kotlin.math.min

/**
 * Flagship Hardware-Accelerated Vector Ink Canvas (InkGlass v3.0.0):
 * - 6 Pro Brushes: Liquid-Ink Pen, 45-deg Calligraphic Fountain Pen, Laser-Straight Chisel Highlighter,
 *   Live Vector Arrow, 3-Layer Neon Laser Pointer, and Precision Segment Eraser with live cursor ring
 * - True single-pass filled Catmull-Rom ribbons (zero bead bumps, zero alpha-joint stacking, cached Path)
 * - Continuous stroke width + continuous opacity (0.15f..1.0f)
 * - Unbuffered dispatch + resilient MotionEventPredictor lookahead
 * - Hardware MotionEvent timestamps feeding speed-adaptive 1-Euro filter (EMR stylus vs finger)
 * - Dwell Hold-to-Snap (Arrow, Axis-Locked Line, Centroid Circle, Rectangle) + auto-straighten Highlighter
 * - Thread-safe `renderStrokesToCanvas()` for background PNG/PDF export
 */
class InkCanvasView(context: Context) : View(context) {

    var activeBrush: BrushType = BrushType.PEN
    var activeColor: Int = 0xFF38BDF8.toInt()
    var baseStrokeWidth: Float = 7.5f
    var activeOpacity: Float = 1.0f
    var stylusOnlyMode: Boolean = false
    var holdToSnapEnabled: Boolean = true
    var autoStraightenHighlighter: Boolean = true
    var inkHidden: Boolean = false
        set(value) {
            field = value
            invalidate()
        }
    var onStrokeStateChanged: ((isDrawing: Boolean) -> Unit)? = null
    var onHistoryChanged: ((canUndo: Boolean, canRedo: Boolean, strokeCount: Int) -> Unit)? = null

    private val strokes = ArrayList<InkStroke>()
    private val undoStack = ArrayDeque<UndoCommand>()
    private val redoStack = ArrayDeque<UndoCommand>()
    private var undoBytes = 0

    private val activePoints = ArrayList<StrokePoint>(256)
    private var activeSnapped: SnappedGeometry? = null
    private var predictedPoints = emptyList<StrokePoint>()
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var activeBrushEffective = BrushType.PEN
    private var lastSimPressure = 0.6f
    private val pendingErasedStrokes = ArrayList<InkStroke>()
    private val screenLoc = IntArray(2)

    // Live eraser cursor ring
    private var eraserCursorVisible = false
    private var eraserCursorX = 0f
    private var eraserCursorY = 0f
    private var eraserCursorRadius = 24f

    // Ephemeral laser trail (auto-fades & stops Choreographer when empty)
    private val laserTrail = ArrayDeque<StrokePoint>()
    private var laserRunning = false

    private val filterX = OneEuroFilter()
    private val filterY = OneEuroFilter()
    private val predictor: MotionEventPredictor? = runCatching { MotionEventPredictor.newInstance(this) }.getOrNull()

    // Hold-to-snap dwell detector
    private val handler = Handler(Looper.getMainLooper())
    private var dwellOriginX = 0f
    private var dwellOriginY = 0f
    private var shapeSnapped = false
    private val dwellRunnable = Runnable {
        if (holdToSnapEnabled && activePoints.size >= 8 &&
            (activeBrushEffective == BrushType.PEN || activeBrushEffective == BrushType.FOUNTAIN) &&
            !shapeSnapped
        ) {
            val snap = ShapeSnapper.trySnapGeometry(activePoints, baseStrokeWidth)
            if (snap != null) {
                activePoints.clear()
                activePoints.addAll(snap.points)
                activeSnapped = snap.geometry
                shapeSnapped = true
                performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                invalidate()
            }
        }
    }

    private val ribbonFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val vectorStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val highlighterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.SQUARE
        strokeJoin = Paint.Join.ROUND
    }

    private val laserGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val laserTipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val eraserRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = 0xCCFFFFFF.toInt()
    }

    private val eraserFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x26F43F5E
    }

    private val layerPaint = Paint().apply {
        blendMode = BlendMode.SRC_OVER
    }

    private val scratchPath = Path()
    private val scratchBounds = RectF()

    private val laserFrameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            val cutoff = SystemClock.uptimeMillis() * 1_000_000L - 750_000_000L
            while (laserTrail.isNotEmpty() && laserTrail.first().timestampNs < cutoff) {
                laserTrail.removeFirst()
            }
            if (laserTrail.isNotEmpty()) {
                invalidate()
                Choreographer.getInstance().postFrameCallback(this)
            } else {
                laserRunning = false
                invalidate()
            }
        }
    }

    fun getStrokesSnapshot(): List<InkStroke> = strokes.toList()
    fun canUndo(): Boolean = undoStack.isNotEmpty()
    fun canRedo(): Boolean = redoStack.isNotEmpty()

    private fun notifyHistory() {
        onHistoryChanged?.invoke(undoStack.isNotEmpty(), redoStack.isNotEmpty(), strokes.size)
    }

    fun undo() {
        val cmd = undoStack.pollLast() ?: return
        undoBytes -= cmd.estimatedBytes()
        when (cmd) {
            is UndoCommand.AddStroke -> strokes.removeAll { it.id == cmd.stroke.id }
            is UndoCommand.RemoveStrokes -> strokes.addAll(cmd.removed)
            is UndoCommand.ClearAll -> {
                strokes.clear()
                strokes.addAll(cmd.previous)
            }
        }
        redoStack.addLast(cmd)
        notifyHistory()
        invalidate()
    }

    fun redo() {
        val cmd = redoStack.pollLast() ?: return
        when (cmd) {
            is UndoCommand.AddStroke -> strokes.add(cmd.stroke)
            is UndoCommand.RemoveStrokes -> {
                val ids = cmd.removed.map { it.id }.toSet()
                strokes.removeAll { it.id in ids }
            }
            is UndoCommand.ClearAll -> strokes.clear()
        }
        pushUndoInternal(cmd, clearRedo = false)
        notifyHistory()
        invalidate()
    }

    fun clearAll() {
        if (strokes.isEmpty()) return
        pushUndoInternal(UndoCommand.ClearAll(strokes.toList()), clearRedo = true)
        strokes.clear()
        notifyHistory()
        invalidate()
    }

    private fun pushUndoInternal(cmd: UndoCommand, clearRedo: Boolean) {
        if (clearRedo) redoStack.clear()
        undoStack.addLast(cmd)
        undoBytes += cmd.estimatedBytes()
        while (undoStack.size > MAX_UNDO_DEPTH || undoBytes > MAX_UNDO_BYTES) {
            val evicted = undoStack.pollFirst() ?: break
            undoBytes -= evicted.estimatedBytes()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        return handleInkMotionEvent(event, localCoords = true)
    }

    fun handleInkMotionEvent(event: MotionEvent, localCoords: Boolean): Boolean {
        if (inkHidden) return false
        val idx = event.actionIndex
        val toolType = event.getToolType(idx)
        val isStylus = toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER

        if (stylusOnlyMode && !isStylus) return false

        val offsetX: Float
        val offsetY: Float
        if (localCoords) {
            offsetX = 0f
            offsetY = 0f
        } else {
            getLocationOnScreen(screenLoc)
            offsetX = -screenLoc[0].toFloat()
            offsetY = -screenLoc[1].toFloat()
        }

        predictor?.record(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (localCoords) requestUnbufferedDispatch(event)
                activePointerId = event.getPointerId(0)
                shapeSnapped = false
                activeSnapped = null
                pendingErasedStrokes.clear()

                val barrelPressed = (event.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0
                activeBrushEffective = when {
                    toolType == MotionEvent.TOOL_TYPE_ERASER || barrelPressed -> BrushType.ERASER
                    else -> activeBrush
                }

                filterX.reset()
                filterY.reset()
                if (isStylus) {
                    filterX.configureForStylus()
                    filterY.configureForStylus()
                } else {
                    filterX.configureForFinger()
                    filterY.configureForFinger()
                }
                lastSimPressure = 0.6f
                activePoints.clear()
                predictedPoints = emptyList()

                val x = event.x + offsetX
                val y = event.y + offsetY
                val tNs = event.eventTime * 1_000_000L
                dwellOriginX = x
                dwellOriginY = y

                onStrokeStateChanged?.invoke(true)
                processPoint(x, y, event.pressure, isStylus, tNs)
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val pIdx = event.findPointerIndex(activePointerId)
                if (pIdx < 0) return false
                val nowNs = event.eventTime * 1_000_000L

                for (h in 0 until event.historySize) {
                    val hx = event.getHistoricalX(pIdx, h) + offsetX
                    val hy = event.getHistoricalY(pIdx, h) + offsetY
                    val hp = event.getHistoricalPressure(pIdx, h)
                    val htNs = event.getHistoricalEventTime(h) * 1_000_000L
                    processPoint(hx, hy, hp, isStylus, htNs)
                }

                val cx = event.getX(pIdx) + offsetX
                val cy = event.getY(pIdx) + offsetY
                processPoint(cx, cy, event.getPressure(pIdx), isStylus, nowNs)

                if (activeBrushEffective == BrushType.ARROW && activePoints.size >= 2) {
                    val arrow = ShapeSnapper.buildArrowFromEndpoints(
                        activePoints.first(),
                        activePoints.last(),
                        baseStrokeWidth
                    )
                    activeSnapped = arrow.geometry
                }

                if (holdToSnapEnabled &&
                    (activeBrushEffective == BrushType.PEN || activeBrushEffective == BrushType.FOUNTAIN) &&
                    !shapeSnapped
                ) {
                    if (hypot(cx - dwellOriginX, cy - dwellOriginY) > 18f) {
                        dwellOriginX = cx
                        dwellOriginY = cy
                        handler.removeCallbacks(dwellRunnable)
                        handler.postDelayed(dwellRunnable, 380L)
                    }
                }

                val pred = predictor?.predict()
                if (pred != null && activeBrushEffective != BrushType.ERASER && activeBrushEffective != BrushType.ARROW) {
                    val ppIdx = pred.findPointerIndex(activePointerId)
                    if (ppIdx >= 0) {
                        val list = ArrayList<StrokePoint>(pred.historySize + 1)
                        for (h in 0 until pred.historySize) {
                            list.add(StrokePoint(pred.getHistoricalX(ppIdx, h) + offsetX, pred.getHistoricalY(ppIdx, h) + offsetY, lastSimPressure, nowNs))
                        }
                        list.add(StrokePoint(pred.getX(ppIdx) + offsetX, pred.getY(ppIdx) + offsetY, lastSimPressure, nowNs))
                        predictedPoints = list
                    }
                    pred.recycle()
                } else {
                    predictedPoints = emptyList()
                }

                invalidate()
                return true
            }

            MotionEvent.ACTION_POINTER_UP -> {
                val liftedId = event.getPointerId(idx)
                if (liftedId == activePointerId && (event.flags and MotionEvent.FLAG_CANCELED) != 0) {
                    cancelActiveStroke()
                    return true
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                cancelActiveStroke()
                return true
            }

            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(dwellRunnable)
                predictedPoints = emptyList()
                eraserCursorVisible = false
                if (activeBrushEffective == BrushType.ERASER) {
                    if (pendingErasedStrokes.isNotEmpty()) {
                        pushUndoInternal(UndoCommand.RemoveStrokes(pendingErasedStrokes.toList()), clearRedo = true)
                        pendingErasedStrokes.clear()
                        notifyHistory()
                    }
                } else if (activeBrushEffective == BrushType.PEN ||
                    activeBrushEffective == BrushType.FOUNTAIN ||
                    activeBrushEffective == BrushType.HIGHLIGHTER ||
                    activeBrushEffective == BrushType.ARROW
                ) {
                    if (activePoints.isNotEmpty()) {
                        var finalPts = activePoints.toList()
                        var finalSnapped = activeSnapped

                        if (activeBrushEffective == BrushType.HIGHLIGHTER && autoStraightenHighlighter) {
                            ShapeSnapper.tryStraightenHighlighter(finalPts)?.let { straight ->
                                finalPts = straight
                            }
                        } else if (activeBrushEffective == BrushType.ARROW && finalPts.size >= 2) {
                            val res = ShapeSnapper.buildArrowFromEndpoints(
                                finalPts.first(),
                                finalPts.last(),
                                baseStrokeWidth
                            )
                            finalPts = res.points
                            finalSnapped = res.geometry
                        }

                        val width = if (activeBrushEffective == BrushType.HIGHLIGHTER) {
                            baseStrokeWidth * 3.4f
                        } else {
                            baseStrokeWidth
                        }
                        val opacity = if (activeBrushEffective == BrushType.HIGHLIGHTER) {
                            (activeOpacity * 0.42f).coerceIn(0.14f, 0.72f)
                        } else {
                            activeOpacity.coerceIn(0.15f, 1.0f)
                        }
                        val committed = InkStroke(
                            brush = activeBrushEffective,
                            color = activeColor,
                            baseWidth = width,
                            opacity = opacity,
                            points = finalPts,
                            snapped = finalSnapped
                        )
                        // Pre-build cached filled ribbon Path for freehand Pen/Fountain strokes
                        if (finalSnapped == null && (committed.brush == BrushType.PEN || committed.brush == BrushType.FOUNTAIN)) {
                            committed.cachedPath = LiquidInkBuilder.buildRibbonPath(
                                committed.points,
                                committed.baseWidth,
                                committed.brush == BrushType.FOUNTAIN,
                                Path()
                            )
                        }
                        strokes.add(committed)
                        pushUndoInternal(UndoCommand.AddStroke(committed), clearRedo = true)
                        notifyHistory()
                    }
                }
                activePoints.clear()
                activeSnapped = null
                activePointerId = MotionEvent.INVALID_POINTER_ID
                onStrokeStateChanged?.invoke(false)
                invalidate()
                return true
            }
        }
        return false
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(dwellRunnable)
        Choreographer.getInstance().removeFrameCallback(laserFrameCallback)
        laserRunning = false
        super.onDetachedFromWindow()
    }

    private fun cancelActiveStroke() {
        handler.removeCallbacks(dwellRunnable)
        eraserCursorVisible = false
        if (pendingErasedStrokes.isNotEmpty()) {
            strokes.addAll(pendingErasedStrokes)
            pendingErasedStrokes.clear()
        }
        activePoints.clear()
        activeSnapped = null
        predictedPoints = emptyList()
        activePointerId = MotionEvent.INVALID_POINTER_ID
        onStrokeStateChanged?.invoke(false)
        invalidate()
    }

    private fun processPoint(rawX: Float, rawY: Float, rawPressure: Float, isStylus: Boolean, tNs: Long) {
        val fx = filterX.filter(rawX, tNs)
        val fy = filterY.filter(rawY, tNs)

        when (activeBrushEffective) {
            BrushType.ERASER -> {
                val r = (baseStrokeWidth * 3.4f).coerceAtLeast(22f)
                eraserCursorVisible = true
                eraserCursorX = fx
                eraserCursorY = fy
                eraserCursorRadius = r
                eraseNear(fx, fy, radius = r)
            }
            BrushType.LASER -> {
                laserTrail.addLast(StrokePoint(fx, fy, 1f, tNs))
                if (!laserRunning) {
                    laserRunning = true
                    Choreographer.getInstance().postFrameCallback(laserFrameCallback)
                }
            }
            BrushType.ARROW -> {
                if (activePoints.isEmpty()) {
                    activePoints.add(StrokePoint(fx, fy, 0.72f, tNs))
                } else if (activePoints.size == 1) {
                    activePoints.add(StrokePoint(fx, fy, 0.72f, tNs))
                } else {
                    activePoints[1] = StrokePoint(fx, fy, 0.72f, tNs)
                }
            }
            BrushType.PEN, BrushType.FOUNTAIN, BrushType.HIGHLIGHTER -> {
                val p = if (isStylus) {
                    rawPressure.coerceIn(0.15f, 1.0f)
                } else {
                    val prev = activePoints.lastOrNull()
                    if (prev != null) {
                        val dist = hypot(fx - prev.x, fy - prev.y)
                        val sp = min(1f, dist / (baseStrokeWidth * 4.5f).coerceAtLeast(18f))
                        lastSimPressure += 0.22f * ((1f - sp) - lastSimPressure)
                    }
                    lastSimPressure.coerceIn(0.25f, 1.0f)
                }
                val prev = activePoints.lastOrNull()
                if (prev == null || hypot(fx - prev.x, fy - prev.y) >= 1.4f) {
                    activePoints.add(StrokePoint(fx, fy, p, tNs))
                }
            }
        }
    }

    private fun eraseNear(x: Float, y: Float, radius: Float) {
        val hitBox = RectF(x - radius, y - radius, x + radius, y + radius)
        val iter = strokes.iterator()
        while (iter.hasNext()) {
            val s = iter.next()
            if (!RectF.intersects(s.bounds, hitBox)) continue
            if (strokeIntersectsCircle(s, x, y, radius + s.baseWidth * 0.5f)) {
                pendingErasedStrokes.add(s)
                iter.remove()
            }
        }
    }

    private fun strokeIntersectsCircle(s: InkStroke, cx: Float, cy: Float, r: Float): Boolean {
        val r2 = r * r
        val pts = s.points
        if (pts.isEmpty()) return false
        if (pts.size == 1) {
            val dx = pts[0].x - cx
            val dy = pts[0].y - cy
            return dx * dx + dy * dy <= r2
        }
        for (i in 1 until pts.size) {
            if (distPointToSegmentSq(cx, cy, pts[i - 1].x, pts[i - 1].y, pts[i].x, pts[i].y) <= r2) {
                return true
            }
        }
        return false
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (inkHidden) return

        for (s in strokes) {
            drawStrokeInternal(
                canvas = canvas,
                pts = s.points,
                brush = s.brush,
                color = s.color,
                width = s.baseWidth,
                opacity = s.opacity,
                snapped = s.snapped,
                bounds = s.bounds,
                cachedPath = s.cachedPath,
                fillPaint = ribbonFillPaint,
                strokePaint = vectorStrokePaint,
                hiPaint = highlighterPaint,
                lPaint = layerPaint,
                workPath = scratchPath,
                workBounds = scratchBounds
            )
        }
        if (activePoints.isNotEmpty() &&
            (activeBrushEffective == BrushType.PEN ||
                activeBrushEffective == BrushType.FOUNTAIN ||
                activeBrushEffective == BrushType.HIGHLIGHTER ||
                activeBrushEffective == BrushType.ARROW)
        ) {
            val combined = if (predictedPoints.isEmpty()) activePoints else activePoints + predictedPoints
            val w = if (activeBrushEffective == BrushType.HIGHLIGHTER) baseStrokeWidth * 3.4f else baseStrokeWidth
            val op = if (activeBrushEffective == BrushType.HIGHLIGHTER) {
                (activeOpacity * 0.42f).coerceIn(0.14f, 0.72f)
            } else {
                activeOpacity.coerceIn(0.15f, 1.0f)
            }
            drawStrokeInternal(
                canvas = canvas,
                pts = combined,
                brush = activeBrushEffective,
                color = activeColor,
                width = w,
                opacity = op,
                snapped = activeSnapped,
                bounds = InkStroke.computeBounds(combined, w + 6f, activeSnapped),
                cachedPath = null,
                fillPaint = ribbonFillPaint,
                strokePaint = vectorStrokePaint,
                hiPaint = highlighterPaint,
                lPaint = layerPaint,
                workPath = scratchPath,
                workBounds = scratchBounds
            )
        }
        if (laserTrail.size >= 2) {
            drawLaser(canvas)
        }
        if (eraserCursorVisible) {
            canvas.drawCircle(eraserCursorX, eraserCursorY, eraserCursorRadius, eraserFillPaint)
            canvas.drawCircle(eraserCursorX, eraserCursorY, eraserCursorRadius, eraserRingPaint)
        }
    }

    /**
     * Thread-safe off-thread renderer (used by InkExporter on ioExecutor — allocates local Paints/Path).
     */
    fun renderStrokesToCanvas(target: Canvas, snapshot: List<InkStroke>) {
        val localFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val localStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val localHi = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.SQUARE
            strokeJoin = Paint.Join.ROUND
        }
        val localLayer = Paint().apply { blendMode = BlendMode.SRC_OVER }
        val localPath = Path()
        val localRect = RectF()

        for (s in snapshot) {
            drawStrokeInternal(
                canvas = target,
                pts = s.points,
                brush = s.brush,
                color = s.color,
                width = s.baseWidth,
                opacity = s.opacity,
                snapped = s.snapped,
                bounds = s.bounds,
                cachedPath = null, // rebuild safely into localPath off UI thread
                fillPaint = localFill,
                strokePaint = localStroke,
                hiPaint = localHi,
                lPaint = localLayer,
                workPath = localPath,
                workBounds = localRect
            )
        }
    }

    fun renderAllStrokesToCanvas(target: Canvas) {
        renderStrokesToCanvas(target, strokes)
    }

    private fun drawStrokeInternal(
        canvas: Canvas,
        pts: List<StrokePoint>,
        brush: BrushType,
        color: Int,
        width: Float,
        opacity: Float,
        snapped: SnappedGeometry?,
        bounds: RectF,
        cachedPath: Path?,
        fillPaint: Paint,
        strokePaint: Paint,
        hiPaint: Paint,
        lPaint: Paint,
        workPath: Path,
        workBounds: RectF
    ) {
        if (pts.isEmpty() && snapped == null) return
        val alphaInt = (opacity.coerceIn(0.05f, 1.0f) * 255f).toInt().coerceIn(12, 255)
        val opaqueColor = color or (0xFF shl 24)

        // 1. Crisp Snapped Vector Geometry (Line, Arrow, Circle, Rectangle)
        if (snapped != null) {
            strokePaint.color = Color.argb(alphaInt, Color.red(opaqueColor), Color.green(opaqueColor), Color.blue(opaqueColor))
            strokePaint.strokeWidth = width.coerceAtLeast(1.8f)
            when (snapped) {
                is SnappedGeometry.Line -> {
                    canvas.drawLine(snapped.x1, snapped.y1, snapped.x2, snapped.y2, strokePaint)
                }
                is SnappedGeometry.Arrow -> {
                    canvas.drawLine(snapped.x1, snapped.y1, snapped.x2, snapped.y2, strokePaint)
                    canvas.drawLine(snapped.x2, snapped.y2, snapped.wing1X, snapped.wing1Y, strokePaint)
                    canvas.drawLine(snapped.x2, snapped.y2, snapped.wing2X, snapped.wing2Y, strokePaint)
                }
                is SnappedGeometry.Circle -> {
                    canvas.drawCircle(snapped.cx, snapped.cy, snapped.radius, strokePaint)
                }
                is SnappedGeometry.Rectangle -> {
                    canvas.drawRect(snapped.left, snapped.top, snapped.right, snapped.bottom, strokePaint)
                }
            }
            return
        }

        // 2. Non-stacking Chisel Highlighter (offscreen SRC_OVER layer)
        if (brush == BrushType.HIGHLIGHTER) {
            lPaint.alpha = alphaInt
            val pad = width * 0.75f + 6f
            workBounds.set(bounds.left - pad, bounds.top - pad, bounds.right + pad, bounds.bottom + pad)
            val saveCount = canvas.saveLayer(workBounds, lPaint)
            hiPaint.color = opaqueColor
            hiPaint.strokeWidth = width
            buildSmoothPath(pts, workPath)
            canvas.drawPath(workPath, hiPaint)
            canvas.restoreToCount(saveCount)
            return
        }

        // 3. True Liquid-Ink Filled Ribbon (single drawPath call — zero bead bumps, zero alpha overlap)
        val ribbonPath = cachedPath ?: LiquidInkBuilder.buildRibbonPath(
            points = pts,
            baseWidth = width,
            isFountain = (brush == BrushType.FOUNTAIN),
            outPath = workPath
        )
        fillPaint.color = Color.argb(alphaInt, Color.red(opaqueColor), Color.green(opaqueColor), Color.blue(opaqueColor))
        canvas.drawPath(ribbonPath, fillPaint)
    }

    private fun buildSmoothPath(pts: List<StrokePoint>, out: Path) {
        out.reset()
        out.moveTo(pts[0].x, pts[0].y)
        if (pts.size == 1) {
            out.lineTo(pts[0].x + 0.1f, pts[0].y + 0.1f)
            return
        }
        if (pts.size == 2) {
            out.lineTo(pts[1].x, pts[1].y)
            return
        }
        for (i in 1 until pts.size) {
            val p0 = pts[i - 1]
            val p1 = pts[i]
            out.quadTo(p0.x, p0.y, (p0.x + p1.x) * 0.5f, (p0.y + p1.y) * 0.5f)
        }
        out.lineTo(pts.last().x, pts.last().y)
    }

    private fun drawLaser(canvas: Canvas) {
        val now = SystemClock.uptimeMillis() * 1_000_000L
        val list = laserTrail.toList()
        val r = Color.red(activeColor)
        val g = Color.green(activeColor)
        val b = Color.blue(activeColor)
        for (i in 1 until list.size) {
            val p0 = list[i - 1]
            val p1 = list[i]
            val ageMs = (now - p1.timestampNs) / 1_000_000f
            val u = (1f - ageMs / 750f).coerceIn(0f, 1f)
            val alpha = (u * u * 255).toInt()
            laserGlowPaint.color = Color.argb((alpha * 0.28f).toInt(), r, g, b)
            laserGlowPaint.strokeWidth = 26f * u
            canvas.drawLine(p0.x, p0.y, p1.x, p1.y, laserGlowPaint)
            laserGlowPaint.color = Color.argb((alpha * 0.65f).toInt(), r, g, b)
            laserGlowPaint.strokeWidth = 12f * u
            canvas.drawLine(p0.x, p0.y, p1.x, p1.y, laserGlowPaint)
            laserGlowPaint.color = Color.argb(alpha, 255, 255, 255)
            laserGlowPaint.strokeWidth = 4.5f * u
            canvas.drawLine(p0.x, p0.y, p1.x, p1.y, laserGlowPaint)
        }
        val tip = list.last()
        laserTipPaint.color = Color.argb(120, r, g, b)
        canvas.drawCircle(tip.x, tip.y, 16f, laserTipPaint)
        laserTipPaint.color = Color.WHITE
        canvas.drawCircle(tip.x, tip.y, 6f, laserTipPaint)
    }

    companion object {
        private const val MAX_UNDO_DEPTH = 100
        private const val MAX_UNDO_BYTES = 16 * 1024 * 1024

        fun distPointToSegmentSq(px: Float, py: Float, x1: Float, y1: Float, x2: Float, y2: Float): Float {
            val dx = x2 - x1
            val dy = y2 - y1
            val len2 = dx * dx + dy * dy
            if (len2 <= 1e-6f) {
                val ex = px - x1
                val ey = py - y1
                return ex * ex + ey * ey
            }
            val t = (((px - x1) * dx + (py - y1) * dy) / len2).coerceIn(0f, 1f)
            val projX = x1 + t * dx
            val projY = y1 + t * dy
            val ex = px - projX
            val ey = py - projY
            return ex * ex + ey * ey
        }
    }
}
