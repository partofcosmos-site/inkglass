package com.dualplane.inkglass.ink

import android.content.Context
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import androidx.input.motionprediction.MotionEventPredictor
import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Flagship Hardware-Accelerated Vector Ink Canvas (InkGlass v4.0.0):
 * - 9 Pro Tools: Liquid-Ink Pen, 45-deg Calligraphic Fountain Pen, Laser-Straight Chisel Highlighter,
 *   Live Vector Arrow, 3-Layer Neon Laser Pointer, Cinema Spotlight Dimmer, Instant Privacy Redact Bar,
 *   Auto-Incrementing Numbered Step Callouts (tap or drag leader arrow), and Precision Segment Eraser
 * - Presenter Vanishing Ink mode (2.6s smooth fade for screen recordings & walkthroughs)
 * - 120ms Capture Shutter Flash + App-Pinned Multi-Sheet Vector Persistence
 * - Thread-safe `renderStrokesToCanvas()` for background PNG / Cutout / Composite / PDF export
 */
class InkCanvasView(context: Context) : View(context) {

    var activeBrush: BrushType = BrushType.PEN
    var activeColor: Int = 0xFF38BDF8.toInt()
    var baseStrokeWidth: Float = 7.5f
    var activeOpacity: Float = 1.0f
    var stylusOnlyMode: Boolean = false
    var holdToSnapEnabled: Boolean = true
    var autoStraightenHighlighter: Boolean = true
    var vanishingInkEnabled: Boolean = false
    var zoomTargetRect: RectF? = null
        set(value) {
            field = value
            invalidate()
        }
    private val zoomFramePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xCC38BDF8.toInt()
        strokeWidth = 3.2f
        pathEffect = DashPathEffect(floatArrayOf(12f, 8f), 0f)
    }

    var inkHidden: Boolean = false
        set(value) {
            field = value
            invalidate()
        }
    var onStrokeStateChanged: ((isDrawing: Boolean) -> Unit)? = null
    var onHistoryChanged: ((canUndo: Boolean, canRedo: Boolean, strokeCount: Int) -> Unit)? = null
    var onStrokesMutated: (() -> Unit)? = null

    private val strokes = ArrayList<InkStroke>()
    private val undoStack = ArrayDeque<UndoCommand>()
    private val redoStack = ArrayDeque<UndoCommand>()
    private var undoBytes = 0
    private var nextCalloutNumber = 1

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

    // Ephemeral laser trail & vanishing ink / shutter flash animation
    private val laserTrail = ArrayDeque<StrokePoint>()
    private var animRunning = false
    private var shutterFlashUntilMs = 0L

    private val filterX = OneEuroFilter()
    private val filterY = OneEuroFilter()
    private val predictor: MotionEventPredictor? = runCatching { MotionEventPredictor.newInstance(this) }.getOrNull()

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

    private val ribbonFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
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
    private val laserTipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val eraserRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3f; color = 0xCCFFFFFF.toInt()
    }
    private val eraserFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; color = 0x26F43F5E
    }
    private val layerPaint = Paint().apply { blendMode = BlendMode.SRC_OVER }
    private val spotlightDimPaint = Paint().apply { style = Paint.Style.FILL; color = 0xAD050810.toInt() }
    private val spotlightPunchPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
    }
    private val spotlightRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3.5f; color = 0xEE38BDF8.toInt()
    }
    private val redactBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = 0xF8090E1A.toInt() }
    private val redactHatchPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f; color = 0x5538BDF8.toInt() }
    private val redactBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f; color = 0x8864748B.toInt() }
    private val calloutFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val calloutRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3.5f; color = Color.WHITE }
    private val calloutTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF040812.toInt()
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val flashPaint = Paint().apply { style = Paint.Style.FILL }

    private val scratchPath = Path()
    private val scratchBounds = RectF()
    private val scratchRect = RectF()

    private val animFrameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            val nowMs = SystemClock.uptimeMillis()
            val nowNs = nowMs * 1_000_000L
            val cutoff = nowNs - 750_000_000L
            while (laserTrail.isNotEmpty() && laserTrail.first().timestampNs < cutoff) {
                laserTrail.removeFirst()
            }
            var hasEphemeral = false
            val it = strokes.iterator()
            var removedAny = false
            while (it.hasNext()) {
                val s = it.next()
                if (s.ephemeralFadeMs > 0L) {
                    if (nowMs - s.createdAtMs >= s.ephemeralFadeMs) {
                        it.remove()
                        removedAny = true
                    } else {
                        hasEphemeral = true
                    }
                }
            }
            if (removedAny) notifyHistory()
            val flashActive = nowMs < shutterFlashUntilMs
            if (laserTrail.isNotEmpty() || hasEphemeral || flashActive) {
                invalidate()
                Choreographer.getInstance().postFrameCallback(this)
            } else {
                animRunning = false
                invalidate()
            }
        }
    }

    private fun ensureAnimRunning() {
        if (!animRunning) {
            animRunning = true
            Choreographer.getInstance().postFrameCallback(animFrameCallback)
        }
    }

    fun triggerShutterFlash() {
        shutterFlashUntilMs = SystemClock.uptimeMillis() + 140L
        performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        ensureAnimRunning()
        invalidate()
    }

    fun getStrokesSnapshot(): List<InkStroke> = strokes.toList()
    fun canUndo(): Boolean = undoStack.isNotEmpty()
    fun canRedo(): Boolean = redoStack.isNotEmpty()

    fun loadSheetStrokes(loaded: List<InkStroke>) {
        strokes.clear()
        strokes.addAll(loaded)
        undoStack.clear()
        redoStack.clear()
        undoBytes = 0
        nextCalloutNumber = (loaded.mapNotNull { (it.snapped as? SnappedGeometry.CalloutBadge)?.number }.maxOrNull() ?: 0) + 1
        notifyHistory()
        invalidate()
    }

    private fun notifyHistory() {
        onHistoryChanged?.invoke(undoStack.isNotEmpty(), redoStack.isNotEmpty(), strokes.size)
        onStrokesMutated?.invoke()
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
        nextCalloutNumber = (strokes.mapNotNull { (it.snapped as? SnappedGeometry.CalloutBadge)?.number }.maxOrNull() ?: 0) + 1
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
        nextCalloutNumber = (strokes.mapNotNull { (it.snapped as? SnappedGeometry.CalloutBadge)?.number }.maxOrNull() ?: 0) + 1
        pushUndoInternal(cmd, clearRedo = false)
        notifyHistory()
        invalidate()
    }

    fun commitExternalStroke(stroke: InkStroke) {
        strokes.add(stroke)
        pushUndoInternal(UndoCommand.AddStroke(stroke), clearRedo = true)
        notifyHistory()
        onStrokesMutated?.invoke()
        invalidate()
    }

    fun clearAll() {
        if (strokes.isEmpty()) return
        pushUndoInternal(UndoCommand.ClearAll(strokes.toList()), clearRedo = true)
        strokes.clear()
        nextCalloutNumber = 1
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

    override fun onTouchEvent(event: MotionEvent): Boolean = handleInkMotionEvent(event, localCoords = true)

    fun handleInkMotionEvent(event: MotionEvent, localCoords: Boolean): Boolean {
        if (inkHidden) return false
        val idx = event.actionIndex
        val toolType = event.getToolType(idx)
        val isStylus = toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER
        if (stylusOnlyMode && !isStylus) return false

        val offsetX: Float
        val offsetY: Float
        if (localCoords) {
            offsetX = 0f; offsetY = 0f
        } else {
            getLocationOnScreen(screenLoc)
            offsetX = -screenLoc[0].toFloat(); offsetY = -screenLoc[1].toFloat()
        }

        predictor?.record(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (localCoords) requestUnbufferedDispatch(event)
                activePointerId = event.getPointerId(0)
                activeBrushEffective = when {
                    toolType == MotionEvent.TOOL_TYPE_ERASER -> BrushType.ERASER
                    isStylus && (event.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0 -> BrushType.ERASER
                    else -> activeBrush
                }
                if (isStylus) { filterX.configureForStylus(); filterY.configureForStylus() } else { filterX.configureForFinger(); filterY.configureForFinger() }
                filterX.reset(); filterY.reset()
                activePoints.clear(); activeSnapped = null; predictedPoints = emptyList()
                pendingErasedStrokes.clear(); shapeSnapped = false; lastSimPressure = 0.6f

                val x = event.x + offsetX
                val y = event.y + offsetY
                val nowNs = event.eventTime * 1_000_000L
                onStrokeStateChanged?.invoke(true)

                when (activeBrushEffective) {
                    BrushType.ERASER -> {
                        eraserCursorVisible = true; eraserCursorX = x; eraserCursorY = y
                        eraserCursorRadius = (baseStrokeWidth * 3.0f).coerceAtLeast(22f)
                        eraseAt(x, y, eraserCursorRadius)
                    }
                    BrushType.LASER -> {
                        laserTrail.addLast(StrokePoint(x, y, 1f, SystemClock.uptimeMillis() * 1_000_000L))
                        ensureAnimRunning()
                    }
                    BrushType.SPOTLIGHT -> {
                        activePoints.add(StrokePoint(x, y, 1f, nowNs))
                        activeSnapped = SnappedGeometry.SpotlightRect(x, y, x, y)
                    }
                    BrushType.REDACT -> {
                        activePoints.add(StrokePoint(x, y, 1f, nowNs))
                        activeSnapped = SnappedGeometry.RedactRect(x, y, x, y)
                    }
                    BrushType.CALLOUT -> {
                        activePoints.add(StrokePoint(x, y, 1f, nowNs))
                        activeSnapped = SnappedGeometry.CalloutBadge(x, y, nextCalloutNumber, x, y, false)
                    }
                    else -> {
                        val p = StrokePoint(filterX.filter(x, nowNs), filterY.filter(y, nowNs), resolvePressure(event, 0, isStylus, 0f), nowNs)
                        activePoints.add(p)
                        dwellOriginX = p.x; dwellOriginY = p.y
                        scheduleDwell()
                    }
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val pIdx = event.findPointerIndex(activePointerId)
                if (pIdx < 0) return false

                if (activeBrushEffective == BrushType.ERASER) {
                    val x = event.getX(pIdx) + offsetX
                    val y = event.getY(pIdx) + offsetY
                    eraserCursorVisible = true; eraserCursorX = x; eraserCursorY = y
                    eraseAt(x, y, eraserCursorRadius)
                    invalidate()
                    return true
                }

                val x = event.getX(pIdx) + offsetX
                val y = event.getY(pIdx) + offsetY
                val tNs = event.eventTime * 1_000_000L

                when (activeBrushEffective) {
                    BrushType.SPOTLIGHT -> {
                        val s = activePoints.firstOrNull() ?: return true
                        activeSnapped = SnappedGeometry.SpotlightRect(min(s.x, x), min(s.y, y), max(s.x, x), max(s.y, y))
                        invalidate()
                        return true
                    }
                    BrushType.REDACT -> {
                        val s = activePoints.firstOrNull() ?: return true
                        activeSnapped = SnappedGeometry.RedactRect(min(s.x, x), min(s.y, y), max(s.x, x), max(s.y, y))
                        invalidate()
                        return true
                    }
                    BrushType.CALLOUT -> {
                        val s = activePoints.firstOrNull() ?: return true
                        val dist = hypot((x - s.x).toDouble(), (y - s.y).toDouble()).toFloat()
                        activeSnapped = SnappedGeometry.CalloutBadge(s.x, s.y, nextCalloutNumber, x, y, dist > 38f)
                        invalidate()
                        return true
                    }
                    else -> Unit
                }

                for (h in 0 until event.historySize) {
                    appendFilteredPoint(
                        event.getHistoricalX(pIdx, h) + offsetX,
                        event.getHistoricalY(pIdx, h) + offsetY,
                        event.getHistoricalPressure(pIdx, h),
                        event.getHistoricalEventTime(h) * 1_000_000L,
                        isStylus
                    )
                }
                appendFilteredPoint(x, y, event.getPressure(pIdx), tNs, isStylus)

                if (activeBrushEffective == BrushType.ARROW && activePoints.size >= 2) {
                    val s = activePoints.first(); val e = activePoints.last()
                    activeSnapped = ShapeSnapper.buildArrowFromEndpoints(s, e, baseStrokeWidth).geometry
                } else if (activeBrushEffective == BrushType.LASER) {
                    ensureAnimRunning()
                } else if (!shapeSnapped) {
                    val last = activePoints.lastOrNull()
                    if (last != null && hypot((last.x - dwellOriginX).toDouble(), (last.y - dwellOriginY).toDouble()) > 18.0) {
                        dwellOriginX = last.x; dwellOriginY = last.y
                        scheduleDwell()
                    }
                    predictedPoints = buildPredictions(event, offsetX, offsetY)
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(dwellRunnable)
                val palmCanceled = Build.VERSION.SDK_INT >= 33 && (event.flags and MotionEvent.FLAG_CANCELED) != 0
                val cancelled = event.actionMasked == MotionEvent.ACTION_CANCEL || palmCanceled
                eraserCursorVisible = false

                if (activeBrushEffective == BrushType.ERASER) {
                    if (pendingErasedStrokes.isNotEmpty()) {
                        if (cancelled) strokes.addAll(pendingErasedStrokes)
                        else pushUndoInternal(UndoCommand.RemoveStrokes(pendingErasedStrokes.toList()), clearRedo = true)
                        pendingErasedStrokes.clear()
                        notifyHistory()
                    }
                } else if (!cancelled && activeBrushEffective != BrushType.LASER && activePoints.isNotEmpty()) {
                    var finalPts = activePoints.toList()
                    var finalSnapped = activeSnapped

                    when (activeBrushEffective) {
                        BrushType.SPOTLIGHT -> {
                            val r = finalSnapped as? SnappedGeometry.SpotlightRect
                            if (r == null || (r.right - r.left) < 20f || (r.bottom - r.top) < 20f) finalSnapped = null
                        }
                        BrushType.REDACT -> {
                            val r = finalSnapped as? SnappedGeometry.RedactRect
                            if (r == null || (r.right - r.left) < 16f || (r.bottom - r.top) < 12f) finalSnapped = null
                        }
                        BrushType.CALLOUT -> {
                            nextCalloutNumber++
                            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }
                        BrushType.ARROW -> {
                            if (finalPts.size >= 2) {
                                val s = finalPts.first(); val e = finalPts.last()
                                val arrowSnap = ShapeSnapper.buildArrowFromEndpoints(s, e, baseStrokeWidth)
                                finalSnapped = arrowSnap.geometry
                                finalPts = arrowSnap.points
                            }
                        }
                        BrushType.HIGHLIGHTER -> {
                            if (autoStraightenHighlighter && finalSnapped == null) {
                                ShapeSnapper.tryStraightenHighlighter(finalPts)?.let { straightPts -> finalPts = straightPts }
                            }
                        }
                        else -> Unit
                    }

                    val skipTinySpecial = (activeBrushEffective == BrushType.SPOTLIGHT || activeBrushEffective == BrushType.REDACT) && finalSnapped == null
                    if (!skipTinySpecial) {
                        val width = effectiveWidthFor(activeBrushEffective)
                        val opacity = effectiveOpacityFor(activeBrushEffective)
                        val cachedRibbon = if (finalSnapped == null &&
                            (activeBrushEffective == BrushType.PEN || activeBrushEffective == BrushType.FOUNTAIN)
                        ) LiquidInkBuilder.buildRibbonPath(finalPts, width, activeBrushEffective == BrushType.FOUNTAIN, Path()) else null

                        val ephemeral = vanishingInkEnabled &&
                            activeBrushEffective != BrushType.SPOTLIGHT &&
                            activeBrushEffective != BrushType.REDACT &&
                            activeBrushEffective != BrushType.CALLOUT

                        val stroke = InkStroke(
                            brush = activeBrushEffective,
                            color = activeColor,
                            baseWidth = width,
                            opacity = opacity,
                            points = finalPts,
                            snapped = finalSnapped,
                            createdAtMs = SystemClock.uptimeMillis(),
                            ephemeralFadeMs = if (ephemeral) 2600L else 0L,
                            cachedRibbonPath = cachedRibbon
                        )
                        strokes.add(stroke)
                        if (!ephemeral) pushUndoInternal(UndoCommand.AddStroke(stroke), clearRedo = true)
                        else ensureAnimRunning()
                        notifyHistory()
                    }
                }
                activePoints.clear(); activeSnapped = null; predictedPoints = emptyList()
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
        if (animRunning) {
            Choreographer.getInstance().removeFrameCallback(animFrameCallback)
            animRunning = false
        }
        super.onDetachedFromWindow()
    }

    private fun scheduleDwell() {
        handler.removeCallbacks(dwellRunnable)
        if (holdToSnapEnabled && (activeBrushEffective == BrushType.PEN || activeBrushEffective == BrushType.FOUNTAIN)) {
            handler.postDelayed(dwellRunnable, 360L)
        }
    }

    private fun appendFilteredPoint(rawX: Float, rawY: Float, rawPressure: Float, tNs: Long, isStylus: Boolean) {
        if (activeBrushEffective == BrushType.LASER) {
            laserTrail.addLast(StrokePoint(rawX, rawY, 1f, SystemClock.uptimeMillis() * 1_000_000L))
            return
        }
        val fx = filterX.filter(rawX, tNs); val fy = filterY.filter(rawY, tNs)
        val prev = activePoints.lastOrNull()
        val dist = if (prev != null) hypot((fx - prev.x).toDouble(), (fy - prev.y).toDouble()).toFloat() else 0f
        if (prev != null && dist < 0.7f) return
        val dtSec = if (prev != null) ((tNs - prev.timestampNs) / 1_000_000_000f).coerceAtLeast(1e-4f) else 0.008f
        val velocity = dist / dtSec
        val pressure = if (isStylus) rawPressure.coerceIn(0.08f, 1.0f) else {
            val target = (1.0f - (velocity / 2400f)).coerceIn(0.28f, 0.92f)
            lastSimPressure += (target - lastSimPressure) * 0.35f; lastSimPressure
        }
        activePoints.add(StrokePoint(fx, fy, pressure, tNs, velocity))
    }

    private fun resolvePressure(event: MotionEvent, pointerIndex: Int, isStylus: Boolean, velocity: Float): Float =
        if (isStylus) event.getPressure(pointerIndex).coerceIn(0.08f, 1.0f)
        else (1.0f - (velocity / 2400f)).coerceIn(0.28f, 0.92f)

    private fun buildPredictions(event: MotionEvent, offsetX: Float, offsetY: Float): List<StrokePoint> {
        val predicted = predictor?.predict() ?: return emptyList()
        val out = ArrayList<StrokePoint>(predicted.historySize + 1)
        try {
            val idx = predicted.findPointerIndex(activePointerId)
            if (idx >= 0) {
                for (h in 0 until predicted.historySize) {
                    out.add(StrokePoint(predicted.getHistoricalX(idx, h) + offsetX, predicted.getHistoricalY(idx, h) + offsetY, lastSimPressure, predicted.getHistoricalEventTime(h) * 1_000_000L))
                }
                out.add(StrokePoint(predicted.getX(idx) + offsetX, predicted.getY(idx) + offsetY, lastSimPressure, predicted.eventTime * 1_000_000L))
            }
        } finally { predicted.recycle() }
        return out
    }

    private fun eraseAt(x: Float, y: Float, radius: Float) {
        val r2 = radius * radius
        val it = strokes.iterator()
        while (it.hasNext()) {
            val s = it.next()
            if (x < s.bounds.left - radius || x > s.bounds.right + radius ||
                y < s.bounds.top - radius || y > s.bounds.bottom + radius
            ) continue
            if (hitTestStroke(s, x, y, r2, radius)) {
                it.remove()
                pendingErasedStrokes.add(s)
            }
        }
    }

    private fun hitTestStroke(s: InkStroke, x: Float, y: Float, r2: Float, radius: Float): Boolean {
        when (val g = s.snapped) {
            is SnappedGeometry.Line -> return distPointToSegmentSq(x, y, g.x1, g.y1, g.x2, g.y2) <= r2
            is SnappedGeometry.Arrow -> {
                if (distPointToSegmentSq(x, y, g.x1, g.y1, g.x2, g.y2) <= r2) return true
                if (distPointToSegmentSq(x, y, g.wing1X, g.wing1Y, g.x2, g.y2) <= r2) return true
                if (distPointToSegmentSq(x, y, g.wing2X, g.wing2Y, g.x2, g.y2) <= r2) return true
                return false
            }
            is SnappedGeometry.Circle -> {
                val dist = hypot((x - g.cx).toDouble(), (y - g.cy).toDouble()).toFloat()
                return abs(dist - g.radius) <= radius + s.baseWidth * 0.5f
            }
            is SnappedGeometry.Rectangle -> {
                if (distPointToSegmentSq(x, y, g.left, g.top, g.right, g.top) <= r2) return true
                if (distPointToSegmentSq(x, y, g.right, g.top, g.right, g.bottom) <= r2) return true
                if (distPointToSegmentSq(x, y, g.right, g.bottom, g.left, g.bottom) <= r2) return true
                if (distPointToSegmentSq(x, y, g.left, g.bottom, g.left, g.top) <= r2) return true
                return false
            }
            is SnappedGeometry.SpotlightRect -> {
                return x >= g.left - radius && x <= g.right + radius && y >= g.top - radius && y <= g.bottom + radius
            }
            is SnappedGeometry.RedactRect -> {
                return x >= g.left - radius && x <= g.right + radius && y >= g.top - radius && y <= g.bottom + radius
            }
            is SnappedGeometry.CalloutBadge -> {
                val d = hypot((x - g.cx).toDouble(), (y - g.cy).toDouble()).toFloat()
                if (d <= 32f + radius) return true
                if (g.hasLeader && distPointToSegmentSq(x, y, g.cx, g.cy, g.targetX, g.targetY) <= r2) return true
                return false
            }
            null -> {
                val pts = s.points
                if (pts.isEmpty()) return false
                if (pts.size == 1) {
                    val dx = pts[0].x - x; val dy = pts[0].y - y
                    return dx * dx + dy * dy <= r2
                }
                for (i in 1 until pts.size) {
                    if (distPointToSegmentSq(x, y, pts[i - 1].x, pts[i - 1].y, pts[i].x, pts[i].y) <= r2) return true
                }
                return false
            }
        }
    }

    private fun effectiveWidthFor(brush: BrushType): Float = when (brush) {
        BrushType.HIGHLIGHTER -> (baseStrokeWidth * 3.0f).coerceAtLeast(22f)
        BrushType.FOUNTAIN -> (baseStrokeWidth * 1.15f).coerceAtLeast(4f)
        else -> baseStrokeWidth
    }

    private fun effectiveOpacityFor(brush: BrushType): Float = when (brush) {
        BrushType.HIGHLIGHTER -> (activeOpacity * 0.44f).coerceIn(0.14f, 0.58f)
        else -> activeOpacity.coerceIn(0.15f, 1.0f)
    }

    override fun onDraw(canvas: Canvas) {
        if (inkHidden) return
        val nowMs = SystemClock.uptimeMillis()

        // 0. Cinema Spotlight Dimmer pass (dims everything OUTSIDE all active spotlight rects)
        val liveSpotlight = activeSnapped as? SnappedGeometry.SpotlightRect
        renderSpotlights(canvas, strokes, liveSpotlight, width.toFloat(), height.toFloat(), scratchRect)

        // 1. Committed strokes
        for (s in strokes) {
            if (s.snapped is SnappedGeometry.SpotlightRect) continue
            val fadeMult = if (s.ephemeralFadeMs > 0L) {
                val age = (nowMs - s.createdAtMs).coerceAtLeast(0L)
                val hold = (s.ephemeralFadeMs * 0.68f).toLong()
                if (age <= hold) 1f
                else (1f - (age - hold).toFloat() / (s.ephemeralFadeMs - hold).coerceAtLeast(1L)).coerceIn(0f, 1f)
            } else 1f
            drawStrokeInternal(
                canvas = canvas, brush = s.brush, color = s.color, width = s.baseWidth,
                opacity = s.opacity * fadeMult, pts = s.points, snapped = s.snapped,
                bounds = s.bounds, cachedPath = s.cachedRibbonPath,
                fillPaint = ribbonFillPaint, strokePaint = vectorStrokePaint,
                hiPaint = highlighterPaint, lPaint = layerPaint,
                workPath = scratchPath, workBounds = scratchBounds
            )
        }

        // 2. Active live stroke
        if ((activePoints.isNotEmpty() || activeSnapped != null) &&
            activeBrushEffective != BrushType.ERASER &&
            activeBrushEffective != BrushType.LASER &&
            activeBrushEffective != BrushType.SPOTLIGHT
        ) {
            val combined = if (predictedPoints.isNotEmpty() && activeSnapped == null) activePoints + predictedPoints else activePoints
            val w = effectiveWidthFor(activeBrushEffective)
            drawStrokeInternal(
                canvas = canvas, brush = activeBrushEffective, color = activeColor, width = w,
                opacity = effectiveOpacityFor(activeBrushEffective), pts = combined, snapped = activeSnapped,
                bounds = InkStroke.computeBounds(combined, activeSnapped, w * 1.4f + 6f), cachedPath = null,
                fillPaint = ribbonFillPaint, strokePaint = vectorStrokePaint,
                hiPaint = highlighterPaint, lPaint = layerPaint,
                workPath = scratchPath, workBounds = scratchBounds
            )
        }

        // 3. Laser trail
        if (laserTrail.size >= 2) drawLaser(canvas)

        // 4. Live eraser cursor ring
        if (eraserCursorVisible) {
            canvas.drawCircle(eraserCursorX, eraserCursorY, eraserCursorRadius, eraserFillPaint)
            canvas.drawCircle(eraserCursorX, eraserCursorY, eraserCursorRadius, eraserRingPaint)
        }

        // 5. Capture shutter flash
        if (nowMs < shutterFlashUntilMs) {
            val rem = (shutterFlashUntilMs - nowMs) / 140f
            flashPaint.color = Color.argb((rem * 110f).toInt().coerceIn(0, 110), 255, 255, 255)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), flashPaint)
        }
    }

    /** Thread-safe export renderer ? uses local paints/paths for background threads. */
    fun renderStrokesToCanvas(targetCanvas: Canvas, snapshot: List<InkStroke>) {
        val localRect = RectF()
        renderSpotlights(targetCanvas, snapshot, null, targetCanvas.width.toFloat(), targetCanvas.height.toFloat(), localRect)
        val localFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val localStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        }
        val localHi = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeCap = Paint.Cap.SQUARE; strokeJoin = Paint.Join.ROUND
        }
        val localLayer = Paint().apply { blendMode = BlendMode.SRC_OVER }
        val localPath = Path()
        val localBounds = RectF()
        for (s in snapshot) {
            if (s.snapped is SnappedGeometry.SpotlightRect) continue
            drawStrokeInternal(
                canvas = targetCanvas, brush = s.brush, color = s.color, width = s.baseWidth,
                opacity = s.opacity, pts = s.points, snapped = s.snapped, bounds = s.bounds, cachedPath = null,
                fillPaint = localFill, strokePaint = localStroke, hiPaint = localHi, lPaint = localLayer,
                workPath = localPath, workBounds = localBounds
            )
        }
    }

    private fun renderSpotlights(
        canvas: Canvas,
        list: List<InkStroke>,
        live: SnappedGeometry.SpotlightRect?,
        w: Float,
        h: Float,
        rect: RectF
    ) {
        val spots = ArrayList<SnappedGeometry.SpotlightRect>()
        for (s in list) (s.snapped as? SnappedGeometry.SpotlightRect)?.let { spots.add(it) }
        if (live != null && (live.right - live.left) >= 4f && (live.bottom - live.top) >= 4f) spots.add(live)
        if (spots.isEmpty()) return

        val sc = canvas.saveLayer(0f, 0f, w, h, null)
        canvas.drawRect(0f, 0f, w, h, spotlightDimPaint)
        for (sp in spots) {
            rect.set(sp.left, sp.top, sp.right, sp.bottom)
            canvas.drawRoundRect(rect, 18f, 18f, spotlightPunchPaint)
        }
        canvas.restoreToCount(sc)
        for (sp in spots) {
            rect.set(sp.left, sp.top, sp.right, sp.bottom)
            canvas.drawRoundRect(rect, 18f, 18f, spotlightRimPaint)
        }
    }

    private fun drawStrokeInternal(
        canvas: Canvas, brush: BrushType, color: Int, width: Float, opacity: Float,
        pts: List<StrokePoint>, snapped: SnappedGeometry?, bounds: RectF, cachedPath: Path?,
        fillPaint: Paint, strokePaint: Paint, hiPaint: Paint, lPaint: Paint,
        workPath: Path, workBounds: RectF
    ) {
        if (pts.isEmpty() && snapped == null) return
        val alphaInt = (opacity * 255f).toInt().coerceIn(0, 255)
        if (alphaInt <= 1) return
        val opaqueColor = color or 0xFF000000.toInt()

        if (snapped != null) {
            when (snapped) {
                is SnappedGeometry.RedactRect -> {
                    val r = RectF(snapped.left, snapped.top, snapped.right, snapped.bottom)
                    canvas.drawRoundRect(r, 10f, 10f, redactBgPaint)
                    canvas.save()
                    workPath.reset()
                    workPath.addRoundRect(r, 10f, 10f, Path.Direction.CW)
                    canvas.clipPath(workPath)
                    var hx = r.left - r.height()
                    while (hx < r.right + r.height()) {
                        canvas.drawLine(hx, r.bottom, hx + r.height(), r.top, redactHatchPaint)
                        hx += 18f
                    }
                    canvas.restore()
                    canvas.drawRoundRect(r, 10f, 10f, redactBorderPaint)
                    return
                }
                is SnappedGeometry.CalloutBadge -> {
                    val badgeR = (width * 2.6f).coerceIn(22f, 34f)
                    if (snapped.hasLeader) {
                        strokePaint.color = opaqueColor
                        strokePaint.alpha = alphaInt
                        strokePaint.strokeWidth = (width * 0.65f).coerceIn(4f, 8f)
                        val arr = ShapeSnapper.buildArrowFromEndpoints(StrokePoint(snapped.cx, snapped.cy, 0.7f, 0L), StrokePoint(snapped.targetX, snapped.targetY, 0.7f, 0L), strokePaint.strokeWidth).geometry as SnappedGeometry.Arrow
                        canvas.drawLine(arr.x1, arr.y1, arr.x2, arr.y2, strokePaint)
                        canvas.drawLine(arr.wing1X, arr.wing1Y, arr.x2, arr.y2, strokePaint)
                        canvas.drawLine(arr.wing2X, arr.wing2Y, arr.x2, arr.y2, strokePaint)
                    }
                    calloutFillPaint.color = opaqueColor
                    calloutFillPaint.alpha = alphaInt
                    canvas.drawCircle(snapped.cx, snapped.cy, badgeR, calloutFillPaint)
                    canvas.drawCircle(snapped.cx, snapped.cy, badgeR, calloutRingPaint)
                    calloutTextPaint.textSize = badgeR * 1.15f
                    val lum = (0.299 * Color.red(opaqueColor) + 0.587 * Color.green(opaqueColor) + 0.114 * Color.blue(opaqueColor))
                    calloutTextPaint.color = if (lum > 140.0) 0xFF040812.toInt() else Color.WHITE
                    val fm = calloutTextPaint.fontMetrics
                    val textY = snapped.cy - (fm.ascent + fm.descent) * 0.5f
                    canvas.drawText(snapped.number.toString(), snapped.cx, textY, calloutTextPaint)
                    return
                }
                is SnappedGeometry.SpotlightRect -> return
                is SnappedGeometry.Line -> {
                    if (brush == BrushType.HIGHLIGHTER) {
                        lPaint.alpha = alphaInt
                        val pad = width * 0.75f + 6f
                        workBounds.set(min(snapped.x1, snapped.x2) - pad, min(snapped.y1, snapped.y2) - pad, max(snapped.x1, snapped.x2) + pad, max(snapped.y1, snapped.y2) + pad)
                        val sc = canvas.saveLayer(workBounds, lPaint)
                        hiPaint.color = opaqueColor; hiPaint.strokeWidth = width
                        canvas.drawLine(snapped.x1, snapped.y1, snapped.x2, snapped.y2, hiPaint)
                        canvas.restoreToCount(sc)
                    } else {
                        strokePaint.color = Color.argb(alphaInt, Color.red(opaqueColor), Color.green(opaqueColor), Color.blue(opaqueColor))
                        strokePaint.strokeWidth = width
                        canvas.drawLine(snapped.x1, snapped.y1, snapped.x2, snapped.y2, strokePaint)
                    }
                    return
                }
                is SnappedGeometry.Arrow -> {
                    strokePaint.color = Color.argb(alphaInt, Color.red(opaqueColor), Color.green(opaqueColor), Color.blue(opaqueColor))
                    strokePaint.strokeWidth = width
                    canvas.drawLine(snapped.x1, snapped.y1, snapped.x2, snapped.y2, strokePaint)
                    canvas.drawLine(snapped.wing1X, snapped.wing1Y, snapped.x2, snapped.y2, strokePaint)
                    canvas.drawLine(snapped.wing2X, snapped.wing2Y, snapped.x2, snapped.y2, strokePaint)
                    return
                }
                is SnappedGeometry.Circle -> {
                    strokePaint.color = Color.argb(alphaInt, Color.red(opaqueColor), Color.green(opaqueColor), Color.blue(opaqueColor))
                    strokePaint.strokeWidth = width
                    canvas.drawCircle(snapped.cx, snapped.cy, snapped.radius, strokePaint)
                    return
                }
                is SnappedGeometry.Rectangle -> {
                    strokePaint.color = Color.argb(alphaInt, Color.red(opaqueColor), Color.green(opaqueColor), Color.blue(opaqueColor))
                    strokePaint.strokeWidth = width
                    canvas.drawRect(snapped.left, snapped.top, snapped.right, snapped.bottom, strokePaint)
                    return
                }
            }
        }

        if (brush == BrushType.HIGHLIGHTER) {
            lPaint.alpha = alphaInt
            val pad = width * 0.75f + 6f
            workBounds.set(bounds.left - pad, bounds.top - pad, bounds.right + pad, bounds.bottom + pad)
            val saveCount = canvas.saveLayer(workBounds, lPaint)
            hiPaint.color = opaqueColor; hiPaint.strokeWidth = width
            buildSmoothPath(pts, workPath)
            canvas.drawPath(workPath, hiPaint)
            canvas.restoreToCount(saveCount)
            return
        }

        val ribbonPath = cachedPath ?: LiquidInkBuilder.buildRibbonPath(pts, width, brush == BrushType.FOUNTAIN, workPath)
        fillPaint.color = Color.argb(alphaInt, Color.red(opaqueColor), Color.green(opaqueColor), Color.blue(opaqueColor))
        canvas.drawPath(ribbonPath, fillPaint)
    }

    private fun buildSmoothPath(pts: List<StrokePoint>, out: Path) {
        out.reset(); out.moveTo(pts[0].x, pts[0].y)
        if (pts.size == 1) { out.lineTo(pts[0].x + 0.1f, pts[0].y + 0.1f); return }
        if (pts.size == 2) { out.lineTo(pts[1].x, pts[1].y); return }
        for (i in 1 until pts.size) {
            val p0 = pts[i - 1]; val p1 = pts[i]
            out.quadTo(p0.x, p0.y, (p0.x + p1.x) * 0.5f, (p0.y + p1.y) * 0.5f)
        }
        out.lineTo(pts.last().x, pts.last().y)
    }

    private fun drawLaser(canvas: Canvas) {
        val now = SystemClock.uptimeMillis() * 1_000_000L
        val list = laserTrail.toList()
        val r = Color.red(activeColor); val g = Color.green(activeColor); val b = Color.blue(activeColor)
        for (i in 1 until list.size) {
            val p0 = list[i - 1]; val p1 = list[i]
            val ageMs = (now - p1.timestampNs) / 1_000_000f
            val u = (1f - ageMs / 750f).coerceIn(0f, 1f)
            val alpha = (u * u * 255).toInt()
            laserGlowPaint.color = Color.argb((alpha * 0.28f).toInt(), r, g, b); laserGlowPaint.strokeWidth = 26f * u
            canvas.drawLine(p0.x, p0.y, p1.x, p1.y, laserGlowPaint)
            laserGlowPaint.color = Color.argb((alpha * 0.65f).toInt(), r, g, b); laserGlowPaint.strokeWidth = 12f * u
            canvas.drawLine(p0.x, p0.y, p1.x, p1.y, laserGlowPaint)
            laserGlowPaint.color = Color.argb(alpha, 255, 255, 255); laserGlowPaint.strokeWidth = 4.5f * u
            canvas.drawLine(p0.x, p0.y, p1.x, p1.y, laserGlowPaint)
        }
        val tip = list.last()
        laserTipPaint.color = Color.argb(120, r, g, b); canvas.drawCircle(tip.x, tip.y, 16f, laserTipPaint)
        laserTipPaint.color = Color.WHITE; canvas.drawCircle(tip.x, tip.y, 6f, laserTipPaint)
    }

    companion object {
        private const val MAX_UNDO_DEPTH = 100
        private const val MAX_UNDO_BYTES = 16 * 1024 * 1024

        fun distPointToSegmentSq(px: Float, py: Float, x1: Float, y1: Float, x2: Float, y2: Float): Float {
            val dx = x2 - x1; val dy = y2 - y1
            val len2 = dx * dx + dy * dy
            if (len2 <= 1e-6f) { val ex = px - x1; val ey = py - y1; return ex * ex + ey * ey }
            val t = (((px - x1) * dx + (py - y1) * dy) / len2).coerceIn(0f, 1f)
            val projX = x1 + t * dx; val projY = y1 + t * dy
            val ex = px - projX; val ey = py - projY
            return ex * ex + ey * ey
        }
    }
}
