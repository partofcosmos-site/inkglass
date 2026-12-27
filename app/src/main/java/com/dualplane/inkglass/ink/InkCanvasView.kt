package com.dualplane.inkglass.ink

import com.dualplane.inkglass.InkSettings

import android.content.Context
import android.graphics.BlendMode
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.RenderNode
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
    var autoCompactEnabled: Boolean = false
    var screenSaliencyProvider: (() -> ScreenSaliencyLayoutEngine.OccupancyGrid?)? = null
    private val pendingCompactIds = LinkedHashSet<Long>()
    private var compactAnimator: android.animation.ValueAnimator? = null
    private var activeGlideTargetRect: RectF? = null
    private var activeGlideAlpha: Float = 0f
    private val glideTargetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
        color = Color.parseColor("#38BDF8")
        pathEffect = DashPathEffect(floatArrayOf(12f, 8f), 0f)
    }
    private val autoCompactRunnable = Runnable { runAutoCompactCluster(manual = false) }

    private fun cancelPendingAutoCompact(clearPending: Boolean = false) {
        handler.removeCallbacks(autoCompactRunnable)
        if (clearPending) pendingCompactIds.clear()
    }

    private fun scheduleAutoCompactIfEligible(stroke: InkStroke) {
        if (stroke.snapped != null || stroke.ephemeralFadeMs > 0L) return
        if (stroke.brush != BrushType.PEN && stroke.brush != BrushType.FOUNTAIN) return
        pendingCompactIds.add(stroke.id)
        if (!autoCompactEnabled) return
        handler.removeCallbacks(autoCompactRunnable)
        handler.postDelayed(autoCompactRunnable, 1450L)
    }

    /** Manually compacts the most recent handwriting cluster on demand (long-press Fit). */
    fun compactRecentClusterNow(): Boolean {
        handler.removeCallbacks(autoCompactRunnable)
        if (activePointerId != MotionEvent.INVALID_POINTER_ID) return false
        val targetIds = if (pendingCompactIds.isNotEmpty()) {
            pendingCompactIds.toSet().also { pendingCompactIds.clear() }
        } else {
            // Fall back to the last contiguous temporal burst (<= 4s gap) of pen strokes
            val recent = ArrayList<InkStroke>()
            for (i in strokes.indices.reversed()) {
                val st = strokes[i]
                if (st.snapped != null || (st.brush != BrushType.PEN && st.brush != BrushType.FOUNTAIN)) break
                if (recent.isNotEmpty() && (recent.last().createdAtMs - st.createdAtMs) > 4000L) break
                recent.add(st)
                if (recent.size >= 18) break
            }
            recent.map { it.id }.toSet()
        }
        if (targetIds.isEmpty()) return false
        return executeCompactForIds(targetIds, manual = true)
    }

    private fun runAutoCompactCluster(manual: Boolean = false) {
        if (!manual && !autoCompactEnabled) return
        if (pendingCompactIds.isEmpty()) return
        if (activePointerId != MotionEvent.INVALID_POINTER_ID) return
        val ids = pendingCompactIds.toSet()
        pendingCompactIds.clear()
        executeCompactForIds(ids, manual = manual)
    }

    private fun executeCompactForIds(ids: Set<Long>, manual: Boolean): Boolean {
        val cluster = strokes.filter { it.id in ids }
        val existing = strokes.filter { it.id !in ids }
        val plan = SmartCompactEngine.buildPlan(
            cluster = cluster,
            density = resources.displayMetrics.density,
            existingStrokes = existing,
            manualTrigger = manual,
            saliencyGrid = screenSaliencyProvider?.invoke()
        ) ?: return false

        compactAnimator?.cancel()
        var wasCancelled = false
        activeGlideTargetRect = if (plan.movedToWhitespace) {
            RectF(plan.targetLeft - 8f, plan.targetTop - 8f, plan.targetRight + 8f, plan.targetBottom + 8f)
        } else null
        activeGlideAlpha = if (plan.movedToWhitespace) 1f else 0f

        val anim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (plan.movedToWhitespace) 280L else 220L
            addUpdateListener { va ->
                if (wasCancelled) return@addUpdateListener
                val frac = va.animatedValue as Float
                if (plan.movedToWhitespace) {
                    activeGlideAlpha = (1f - frac).coerceIn(0f, 1f)
                }
                val frame = SmartCompactEngine.interpolate(plan, frac).associateBy { it.id }
                for (i in strokes.indices) {
                    frame[strokes[i].id]?.let { strokes[i] = it }
                }
                invalidateDryCache()
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: android.animation.Animator) {
                    wasCancelled = true
                    activeGlideTargetRect = null
                    activeGlideAlpha = 0f
                }
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    activeGlideTargetRect = null
                    activeGlideAlpha = 0f
                    if (wasCancelled) return
                    val finalMap = plan.after.associateBy { it.id }
                    for (i in strokes.indices) {
                        finalMap[strokes[i].id]?.let { strokes[i] = it }
                    }
                    pushUndoInternal(UndoCommand.ReplaceStrokes(plan.before, plan.after), clearRedo = true)
                    invalidateDryCache()
                    notifyHistory()
                    onStrokesMutated?.invoke()
                    invalidate()
                    // Quiet micro-haptic instead of blocking bottom banner spam
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
            })
        }
        compactAnimator = anim
        anim.start()
        return true
    }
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

    // InkBeam v12.3.0 cross-device photo/screenshot backdrop layer (rendered beneath ink & included in AI/Export)
    @Volatile
    var backdropBitmap: Bitmap? = null
        private set
    @Volatile
    var backdropLabel: String? = null
        private set
    private val backdropMattePaint = Paint().apply {
        color = 0xEC0B0D12.toInt()
        style = Paint.Style.FILL
    }
    private val backdropFramePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x4D94A3B8.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    private val backdropBmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val backdropDstRect = RectF()

    fun setBackdropPhoto(bmp: Bitmap?, label: String? = null) {
        val prev = backdropBitmap
        backdropBitmap = bmp
        backdropLabel = label
        if (prev != null && prev !== bmp && !prev.isRecycled) {
            prev.recycle()
        }
        invalidate()
    }

    fun clearBackdropPhoto() {
        setBackdropPhoto(null, null)
    }

    fun hasBackdropPhoto(): Boolean = backdropBitmap?.let { !it.isRecycled } == true

    private fun drawBackdropInternal(canvas: Canvas, w: Float, h: Float, outRect: RectF) {
        val bmp = backdropBitmap ?: return
        if (bmp.isRecycled || w <= 0f || h <= 0f || bmp.width <= 0 || bmp.height <= 0) return
        canvas.drawRect(0f, 0f, w, h, backdropMattePaint)
        val pad = minOf(w, h) * 0.03f
        val availW = (w - pad * 2f).coerceAtLeast(1f)
        val availH = (h - pad * 2f).coerceAtLeast(1f)
        val scale = minOf(availW / bmp.width.toFloat(), availH / bmp.height.toFloat())
        val dw = bmp.width * scale
        val dh = bmp.height * scale
        val left = (w - dw) * 0.5f
        val top = (h - dh) * 0.5f
        outRect.set(left, top, left + dw, top + dh)
        canvas.drawBitmap(bmp, null, outRect, backdropBmpPaint)
        canvas.drawRect(outRect, backdropFramePaint)
    }

    var inkHidden: Boolean = false
        set(value) {
            field = value
            invalidate()
        }
    var onStrokeStateChanged: ((isDrawing: Boolean) -> Unit)? = null
    var onHistoryChanged: ((canUndo: Boolean, canRedo: Boolean, strokeCount: Int) -> Unit)? = null
    var onStrokesMutated: (() -> Unit)? = null
    var onClipboardChanged: ((count: Int) -> Unit)? = null
    var onSelectionFeedback: ((title: String, subtitle: String) -> Unit)? = null
    var onTwoFingerScrollRequested: ((x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long) -> Unit)? = null
    var scribbleToEraseEnabled: Boolean = true
    var spenButtonEraserEnabled: Boolean = true
    private var lastStylusInkUpTimeMs: Long = 0L
    var multiFingerGesturesEnabled: Boolean = true

    // Phone hardware barrel-button eraser (hold Volume Down while overlay is visible)
    var hardwareEraserHeld: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            if (value) {
                if (activePointerId != MotionEvent.INVALID_POINTER_ID && activeBrushEffective != BrushType.ERASER) {
                    activePoints.clear()
                    activeSnapped = null
                    predictedPoints = emptyList()
                    handler.removeCallbacks(dwellRunnable)
                    activeBrushEffective = BrushType.ERASER
                    eraserCursorRadius = (baseStrokeWidth * 3.0f).coerceAtLeast(24f)
                    eraserCursorVisible = true
                }
            } else {
                if (activePointerId != MotionEvent.INVALID_POINTER_ID && activeBrushEffective == BrushType.ERASER && activeBrush != BrushType.ERASER) {
                    if (pendingErasedStrokes.isNotEmpty()) {
                        pushUndoInternal(UndoCommand.RemoveStrokes(pendingErasedStrokes.toList()), clearRedo = true)
                        pendingErasedStrokes.clear()
                        invalidateDryCache()
                        notifyHistory()
                    }
                    eraserCursorVisible = false
                    activeBrushEffective = activeBrush
                }
            }
            invalidate()
        }

    val isActivelyTouching: Boolean
        get() = activePointerId != MotionEvent.INVALID_POINTER_ID

    // Zero-Toggle Multi-Finger Gesture state (2-finger scroll passthrough, 2-finger tap undo, 3-finger tap redo)
    private var multiTouchActive = false
    private var multiTouchMaxPointers = 0
    private var multiTouchDownMs = 0L
    private var multiTouchStartX = 0f
    private var multiTouchStartY = 0f
    private var multiTouchLastX = 0f
    private var multiTouchLastY = 0f
    private var multiTouchMoved = false
    private var strokeDownTimeMs = 0L

    // Hardware RenderNode dry-ink cache (eliminates periodic 120Hz frame glitches during active writing)
    private val dryCacheNode = RenderNode("InkGlassDryCache")
    private var dryCacheDirty = true
    private var dryCacheW = 0
    private var dryCacheH = 0

    // Samsung-Notes-grade Freehand Lasso Selection state
    private enum class LassoDragMode { NONE, DRAW_LASSO, MOVE, RESIZE_BR }
    private val selectedStrokeIds = LinkedHashSet<Long>()
    private val selectionBounds = RectF()
    private val lassoPoints = ArrayList<Pair<Float, Float>>(128)
    private val lassoPath = Path()
    private var lassoDragMode = LassoDragMode.NONE
    private var lassoDownX = 0f
    private var lassoDownY = 0f
    private var dragDeltaX = 0f
    private var dragDeltaY = 0f
    private var resizeScale = 1f
    private var resizePivotX = 0f
    private var resizePivotY = 0f
    private var resizeStartDist = 1f
    private val dragOriginalStrokes = ArrayList<InkStroke>()
    private val lassoActionRects = Array(5) { RectF() }
    private val lassoActionLabels = arrayOf("COPY", "DUP", "CLR", "DEL", "OK")
    private val lassoRecolorCycle = intArrayOf(
        0xFF38BDF8.toInt(), 0xFFFB7185.toInt(), 0xFFFACC15.toInt(),
        0xFF34D399.toInt(), 0xFFA78BFA.toInt(), 0xFFFFFFFF.toInt()
    )
    private val lassoStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFFA78BFA.toInt()
        strokeWidth = 3.5f
        pathEffect = DashPathEffect(floatArrayOf(14f, 10f), 0f)
    }
    private val lassoFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x22A78BFA
    }
    private val selBoxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xEE38BDF8.toInt()
        strokeWidth = 3.0f
        pathEffect = DashPathEffect(floatArrayOf(12f, 8f), 0f)
    }
    private val selBoxFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x1638BDF8
    }
    private val selHandleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFF38BDF8.toInt()
    }
    private val selHandleRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
        strokeWidth = 3.2f
    }
    private val selBarBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xF00B1220.toInt()
    }
    private val selBarBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x8838BDF8.toInt()
        strokeWidth = 2.2f
    }
    private val selBarTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF8FAFC.toInt()
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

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
    private var scribbleEraseFlashUntilMs = 0L
    private val scribbleEraseFlashRect = RectF()
    private val scribbleFlashFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val scribbleFlashRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f }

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
            if (removedAny) { invalidateDryCache(); notifyHistory() }
            val flashActive = nowMs < shutterFlashUntilMs || nowMs < scribbleEraseFlashUntilMs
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

    private fun invalidateDryCache() {
        dryCacheDirty = true
    }

    fun hasClipboardStrokes(): Boolean = sharedClipboard.isNotEmpty()

    fun clearSelection() {
        if (selectedStrokeIds.isNotEmpty() || lassoPoints.isNotEmpty()) {
            selectedStrokeIds.clear()
            lassoPoints.clear()
            lassoPath.reset()
            lassoDragMode = LassoDragMode.NONE
            dragDeltaX = 0f; dragDeltaY = 0f; resizeScale = 1f
            dragOriginalStrokes.clear()
            invalidateDryCache()
            invalidate()
        }
    }

    fun pasteClipboardStrokes(): Boolean {
        if (sharedClipboard.isEmpty()) return false
        val srcBounds = LassoSelectionHelper.unionBounds(sharedClipboard) ?: return false
        val targetCx = (if (width > 0) width * 0.5f else srcBounds.centerX()) + pasteCascadeOffset * 28f
        val targetCy = (if (height > 0) height * 0.45f else srcBounds.centerY()) + pasteCascadeOffset * 28f
        pasteCascadeOffset = (pasteCascadeOffset + 1) % 5
        val dx = targetCx - srcBounds.centerX()
        val dy = targetCy - srcBounds.centerY()
        val pasted = sharedClipboard.map { it.translated(dx, dy, freshId = true) }
        strokes.addAll(pasted)
        pushUndoInternal(UndoCommand.AddStrokes(pasted), clearRedo = true)
        activeBrush = BrushType.LASSO
        selectedStrokeIds.clear()
        pasted.forEach { selectedStrokeIds.add(it.id) }
        recomputeSelectionBounds()
        invalidateDryCache()
        notifyHistory()
        performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        onSelectionFeedback?.invoke("Pasted ${pasted.size} strokes", "Drag to reposition or corner handle to resize")
        invalidate()
        return true
    }

    private fun recomputeSelectionBounds() {
        val sel = strokes.filter { it.id in selectedStrokeIds }
        val u = LassoSelectionHelper.unionBounds(sel)
        if (u != null) {
            selectionBounds.set(u)
            selectionBounds.inset(-16f, -16f)
        } else {
            selectedStrokeIds.clear()
            selectionBounds.setEmpty()
        }
    }

    private fun handleLassoActionTap(x: Float, y: Float): Boolean {
        if (selectedStrokeIds.isEmpty()) return false
        for (i in lassoActionRects.indices) {
            if (lassoActionRects[i].contains(x, y)) {
                val sel = strokes.filter { it.id in selectedStrokeIds }
                if (sel.isEmpty()) return true
                when (i) {
                    0 -> { // COPY (vector clipboard + system ClipboardManager transparent PNG)
                        sharedClipboard.clear()
                        sharedClipboard.addAll(sel.map { it.translated(0f, 0f, freshId = false) })
                        pasteCascadeOffset = 0
                        onClipboardChanged?.invoke(sharedClipboard.size)
                        val copiedPng = LassoSelectionHelper.copySelectionPngToSystemClipboard(context, this, sel)
                        performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                        onSelectionFeedback?.invoke(
                            "Copied ${sel.size} strokes",
                            if (copiedPng) "Tap PASTE here or paste PNG in Samsung Notes / WhatsApp" else "Tap PASTE on dock to stamp anywhere"
                        )
                    }
                    1 -> { // DUPLICATE
                        val d = 38f
                        val dupes = sel.map { it.translated(d, d, freshId = true) }
                        strokes.addAll(dupes)
                        pushUndoInternal(UndoCommand.AddStrokes(dupes), clearRedo = true)
                        selectedStrokeIds.clear()
                        dupes.forEach { selectedStrokeIds.add(it.id) }
                        recomputeSelectionBounds()
                        invalidateDryCache()
                        notifyHistory()
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        onSelectionFeedback?.invoke("Duplicated ${dupes.size} strokes", "Drag to place")
                    }
                    2 -> { // RECOLOR
                        val curColor = sel.first().color
                        val nextColor = if (curColor != activeColor) activeColor else {
                            val idx = lassoRecolorCycle.indexOf(curColor)
                            lassoRecolorCycle[(idx + 1) % lassoRecolorCycle.size]
                        }
                        val before = ArrayList<InkStroke>(sel.size)
                        val after = ArrayList<InkStroke>(sel.size)
                        for (idx in strokes.indices) {
                            val s = strokes[idx]
                            if (s.id in selectedStrokeIds) {
                                before.add(s)
                                val updated = s.copy(color = nextColor)
                                strokes[idx] = updated
                                after.add(updated)
                            }
                        }
                        pushUndoInternal(UndoCommand.ReplaceStrokes(before, after), clearRedo = true)
                        invalidateDryCache()
                        notifyHistory()
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                    3 -> { // DELETE
                        val removed = strokes.filter { it.id in selectedStrokeIds }
                        strokes.removeAll { it.id in selectedStrokeIds }
                        pushUndoInternal(UndoCommand.RemoveStrokes(removed), clearRedo = true)
                        selectedStrokeIds.clear()
                        selectionBounds.setEmpty()
                        invalidateDryCache()
                        notifyHistory()
                        performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                    }
                    4 -> { // DONE
                        clearSelection()
                    }
                }
                invalidate()
                return true
            }
        }
        return false
    }

    private fun handleLassoMotionEvent(event: MotionEvent, offsetX: Float, offsetY: Float): Boolean {
        val x = event.x + offsetX
        val y = event.y + offsetY
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelPendingAutoCompact()
                activePointerId = event.getPointerId(0)
                lassoDownX = x; lassoDownY = y
                dragDeltaX = 0f; dragDeltaY = 0f; resizeScale = 1f

                // 1. Check floating action bar buttons first
                if (handleLassoActionTap(x, y)) {
                    lassoDragMode = LassoDragMode.NONE
                    return true
                }

                // 2. Check bottom-right resize handle
                if (selectedStrokeIds.isNotEmpty()) {
                    val hDist = hypot((x - selectionBounds.right).toDouble(), (y - selectionBounds.bottom).toDouble()).toFloat()
                    if (hDist <= 38f * resources.displayMetrics.density / 2f + 16f) {
                        lassoDragMode = LassoDragMode.RESIZE_BR
                        resizePivotX = selectionBounds.left
                        resizePivotY = selectionBounds.top
                        resizeStartDist = hypot(
                            (selectionBounds.right - resizePivotX).toDouble(),
                            (selectionBounds.bottom - resizePivotY).toDouble()
                        ).toFloat().coerceAtLeast(24f)
                        dragOriginalStrokes.clear()
                        dragOriginalStrokes.addAll(strokes.filter { it.id in selectedStrokeIds })
                        onStrokeStateChanged?.invoke(true)
                        return true
                    }

                    // 3. Check drag inside selection box -> MOVE
                    if (selectionBounds.contains(x, y)) {
                        lassoDragMode = LassoDragMode.MOVE
                        dragOriginalStrokes.clear()
                        dragOriginalStrokes.addAll(strokes.filter { it.id in selectedStrokeIds })
                        onStrokeStateChanged?.invoke(true)
                        return true
                    }
                }

                // 4. Otherwise start a fresh freehand lasso loop
                selectedStrokeIds.clear()
                selectionBounds.setEmpty()
                lassoPoints.clear()
                lassoPath.reset()
                lassoPoints.add(x to y)
                lassoPath.moveTo(x, y)
                lassoDragMode = LassoDragMode.DRAW_LASSO
                onStrokeStateChanged?.invoke(true)
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val pIdx = event.findPointerIndex(activePointerId)
                if (pIdx < 0) return false
                val mx = event.getX(pIdx) + offsetX
                val my = event.getY(pIdx) + offsetY
                when (lassoDragMode) {
                    LassoDragMode.DRAW_LASSO -> {
                        val last = lassoPoints.lastOrNull()
                        if (last == null || hypot((mx - last.first).toDouble(), (my - last.second).toDouble()) >= 6.0) {
                            lassoPoints.add(mx to my)
                            lassoPath.lineTo(mx, my)
                            invalidate()
                        }
                    }
                    LassoDragMode.MOVE -> {
                        dragDeltaX = mx - lassoDownX
                        dragDeltaY = my - lassoDownY
                        invalidate()
                    }
                    LassoDragMode.RESIZE_BR -> {
                        val curDist = hypot((mx - resizePivotX).toDouble(), (my - resizePivotY).toDouble()).toFloat()
                        resizeScale = (curDist / resizeStartDist).coerceIn(0.25f, 4.0f)
                        invalidate()
                    }
                    LassoDragMode.NONE -> Unit
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val cancelled = event.actionMasked == MotionEvent.ACTION_CANCEL
                when (lassoDragMode) {
                    LassoDragMode.DRAW_LASSO -> {
                        if (!cancelled) {
                            if (lassoPoints.size >= 4) {
                                val hits = LassoSelectionHelper.findStrokesInLasso(strokes, lassoPoints)
                                selectedStrokeIds.clear()
                                selectedStrokeIds.addAll(hits)
                            }
                            // Single-tap fallback: select stroke directly under tap!
                            if (selectedStrokeIds.isEmpty()) {
                                val tapR = 28f
                                val hitStroke = strokes.lastOrNull { s ->
                                    s.snapped !is SnappedGeometry.SpotlightRect && hitTestStroke(s, lassoDownX, lassoDownY, tapR * tapR, tapR)
                                }
                                if (hitStroke != null) selectedStrokeIds.add(hitStroke.id)
                            }
                            if (selectedStrokeIds.isNotEmpty()) {
                                recomputeSelectionBounds()
                                performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                            }
                        }
                        lassoPoints.clear()
                        lassoPath.reset()
                    }
                    LassoDragMode.MOVE -> {
                        if (!cancelled && (abs(dragDeltaX) > 2f || abs(dragDeltaY) > 2f) && dragOriginalStrokes.isNotEmpty()) {
                            val byId = dragOriginalStrokes.associateBy { it.id }
                            val after = ArrayList<InkStroke>(dragOriginalStrokes.size)
                            for (i in strokes.indices) {
                                val orig = byId[strokes[i].id] ?: continue
                                val moved = orig.translated(dragDeltaX, dragDeltaY, freshId = false)
                                strokes[i] = moved
                                after.add(moved)
                            }
                            pushUndoInternal(UndoCommand.ReplaceStrokes(dragOriginalStrokes.toList(), after), clearRedo = true)
                            recomputeSelectionBounds()
                            invalidateDryCache()
                            notifyHistory()
                        }
                        dragDeltaX = 0f; dragDeltaY = 0f
                        dragOriginalStrokes.clear()
                    }
                    LassoDragMode.RESIZE_BR -> {
                        if (!cancelled && abs(resizeScale - 1f) > 0.02f && dragOriginalStrokes.isNotEmpty()) {
                            val byId = dragOriginalStrokes.associateBy { it.id }
                            val after = ArrayList<InkStroke>(dragOriginalStrokes.size)
                            for (i in strokes.indices) {
                                val orig = byId[strokes[i].id] ?: continue
                                val scaled = orig.scaled(resizePivotX, resizePivotY, resizeScale, freshId = false)
                                strokes[i] = scaled
                                after.add(scaled)
                            }
                            pushUndoInternal(UndoCommand.ReplaceStrokes(dragOriginalStrokes.toList(), after), clearRedo = true)
                            recomputeSelectionBounds()
                            invalidateDryCache()
                            notifyHistory()
                        }
                        resizeScale = 1f
                        dragOriginalStrokes.clear()
                    }
                    LassoDragMode.NONE -> Unit
                }
                lassoDragMode = LassoDragMode.NONE
                activePointerId = MotionEvent.INVALID_POINTER_ID
                onStrokeStateChanged?.invoke(false)
                invalidate()
                return true
            }
        }
        return false
    }

    private fun drawLassoOverlay(canvas: Canvas) {
        if (lassoDragMode == LassoDragMode.DRAW_LASSO && lassoPoints.size >= 2) {
            canvas.drawPath(lassoPath, lassoFillPaint)
            canvas.drawPath(lassoPath, lassoStrokePaint)
        }
        if (selectedStrokeIds.isEmpty()) return

        // Compute live transformed selection bounds
        val box = RectF(selectionBounds)
        if (lassoDragMode == LassoDragMode.MOVE) {
            box.offset(dragDeltaX, dragDeltaY)
        } else if (lassoDragMode == LassoDragMode.RESIZE_BR) {
            box.set(
                resizePivotX + (box.left - resizePivotX) * resizeScale,
                resizePivotY + (box.top - resizePivotY) * resizeScale,
                resizePivotX + (box.right - resizePivotX) * resizeScale,
                resizePivotY + (box.bottom - resizePivotY) * resizeScale
            )
        }

        canvas.drawRoundRect(box, 14f, 14f, selBoxFillPaint)
        canvas.drawRoundRect(box, 14f, 14f, selBoxPaint)

        // Bottom-right resize handle knob
        val dp = resources.displayMetrics.density
        canvas.drawCircle(box.right, box.bottom, 10.5f * dp, selHandleFillPaint)
        canvas.drawCircle(box.right, box.bottom, 10.5f * dp, selHandleRingPaint)

        // Floating action pill bar (hidden while actively dragging/resizing)
        if (lassoDragMode == LassoDragMode.NONE) {
            val btnW = 50f * dp
            val btnH = 34f * dp
            val gap = 4f * dp
            val totalW = btnW * 5 + gap * 4 + 14f * dp
            val barH = btnH + 10f * dp
            val barLeft = (box.centerX() - totalW / 2f).coerceIn(10f * dp, (width - totalW - 10f * dp).coerceAtLeast(10f * dp))
            val aboveTop = box.top - barH - 12f * dp
            val barTop = if (aboveTop >= 12f * dp) aboveTop else (box.bottom + 14f * dp).coerceAtMost((height - barH - 12f * dp).coerceAtLeast(12f * dp))
            val barRect = RectF(barLeft, barTop, barLeft + totalW, barTop + barH)

            canvas.drawRoundRect(barRect, barH / 2f, barH / 2f, selBarBgPaint)
            canvas.drawRoundRect(barRect, barH / 2f, barH / 2f, selBarBorderPaint)

            selBarTextPaint.textSize = 11.5f * dp
            val fm = selBarTextPaint.fontMetrics
            val textOffsetY = -(fm.ascent + fm.descent) / 2f
            var curX = barLeft + 7f * dp
            for (i in lassoActionLabels.indices) {
                val r = lassoActionRects[i]
                r.set(curX, barTop + 5f * dp, curX + btnW, barTop + 5f * dp + btnH)
                selBarTextPaint.color = when (i) {
                    0 -> 0xFF38BDF8.toInt() // COPY cyan
                    1 -> 0xFFA78BFA.toInt() // DUP violet
                    2 -> 0xFFFACC15.toInt() // CLR amber
                    3 -> 0xFFFB7185.toInt() // DEL rose
                    else -> 0xFF34D399.toInt() // OK emerald
                }
                canvas.drawText(lassoActionLabels[i], r.centerX(), r.centerY() + textOffsetY, selBarTextPaint)
                curX += btnW + gap
            }
        }
    }

    fun loadSheetStrokes(loaded: List<InkStroke>) {
        strokes.clear()
        strokes.addAll(loaded)
        selectedStrokeIds.clear()
        selectionBounds.setEmpty()
        undoStack.clear()
        redoStack.clear()
        undoBytes = 0
        nextCalloutNumber = (loaded.mapNotNull { (it.snapped as? SnappedGeometry.CalloutBadge)?.number }.maxOrNull() ?: 0) + 1
        invalidateDryCache()
        notifyHistory()
        invalidate()
    }

    private fun notifyHistory() {
        onHistoryChanged?.invoke(undoStack.isNotEmpty(), redoStack.isNotEmpty(), strokes.size)
        onStrokesMutated?.invoke()
    }

    fun undo() {
        cancelPendingAutoCompact(clearPending = true)
        val cmd = undoStack.pollLast() ?: return
        undoBytes -= cmd.estimatedBytes()
        when (cmd) {
            is UndoCommand.AddStroke -> strokes.removeAll { it.id == cmd.stroke.id }
            is UndoCommand.AddStrokes -> {
                val ids = cmd.added.map { it.id }.toSet()
                strokes.removeAll { it.id in ids }
            }
            is UndoCommand.RemoveStrokes -> strokes.addAll(cmd.removed)
            is UndoCommand.ReplaceStrokes -> {
                val map = cmd.before.associateBy { it.id }
                for (i in strokes.indices) { map[strokes[i].id]?.let { strokes[i] = it } }
            }
            is UndoCommand.ClearAll -> {
                strokes.clear()
                strokes.addAll(cmd.previous)
            }
        }
        selectedStrokeIds.clear(); selectionBounds.setEmpty()
        invalidateDryCache()
        nextCalloutNumber = (strokes.mapNotNull { (it.snapped as? SnappedGeometry.CalloutBadge)?.number }.maxOrNull() ?: 0) + 1
        redoStack.addLast(cmd)
        notifyHistory()
        invalidate()
    }

    fun redo() {
        val cmd = redoStack.pollLast() ?: return
        when (cmd) {
            is UndoCommand.AddStroke -> strokes.add(cmd.stroke)
            is UndoCommand.AddStrokes -> strokes.addAll(cmd.added)
            is UndoCommand.RemoveStrokes -> {
                val ids = cmd.removed.map { it.id }.toSet()
                strokes.removeAll { it.id in ids }
            }
            is UndoCommand.ReplaceStrokes -> {
                val map = cmd.after.associateBy { it.id }
                for (i in strokes.indices) { map[strokes[i].id]?.let { strokes[i] = it } }
            }
            is UndoCommand.ClearAll -> strokes.clear()
        }
        selectedStrokeIds.clear(); selectionBounds.setEmpty()
        invalidateDryCache()
        nextCalloutNumber = (strokes.mapNotNull { (it.snapped as? SnappedGeometry.CalloutBadge)?.number }.maxOrNull() ?: 0) + 1
        pushUndoInternal(cmd, clearRedo = false)
        notifyHistory()
        invalidate()
    }

    fun commitExternalStroke(stroke: InkStroke) {
        strokes.add(stroke)
        pushUndoInternal(UndoCommand.AddStroke(stroke), clearRedo = true)
        invalidateDryCache()
        notifyHistory()
        onStrokesMutated?.invoke()
        invalidate()
    }

    fun clearAll() {
        cancelPendingAutoCompact(clearPending = true)
        if (strokes.isEmpty()) return
        pushUndoInternal(UndoCommand.ClearAll(strokes.toList()), clearRedo = true)
        strokes.clear()
        selectedStrokeIds.clear(); selectionBounds.setEmpty()
        nextCalloutNumber = 1
        invalidateDryCache()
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

        val capPenMode = !isStylus && InkSettings.isCapacitivePenModeEnabled(context)
        val capDensity = resources.displayMetrics.density
        val capOffsetX = if (capPenMode) InkSettings.getCapacitiveOffsetXdp(context) * capDensity else 0f
        val capOffsetY = if (capPenMode) InkSettings.getCapacitiveOffsetYdp(context) * capDensity else 0f
        val capPalmMaxMajor = if (capPenMode) InkSettings.getCapacitivePalmMaxMajorPx(context) else 0f

        val offsetX: Float
        val offsetY: Float
        if (localCoords) {
            offsetX = capOffsetX; offsetY = capOffsetY
        } else {
            getLocationOnScreen(screenLoc)
            offsetX = -screenLoc[0].toFloat() + capOffsetX; offsetY = -screenLoc[1].toFloat() + capOffsetY
        }

        val barrelEraserPressed = isStylus && spenButtonEraserEnabled &&
            (event.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0
        val isLassoTouch = activeBrush == BrushType.LASSO &&
            toolType != MotionEvent.TOOL_TYPE_ERASER &&
            !barrelEraserPressed
        if (isLassoTouch) {
            return handleLassoMotionEvent(event, offsetX, offsetY)
        }

        predictor?.record(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (capPenMode && capPalmMaxMajor > 0f) {
                    val major = event.getTouchMajor(0)
                    if (major > capPalmMaxMajor) return false
                }
                cancelPendingAutoCompact(clearPending = false)
                if (localCoords) requestUnbufferedDispatch(event)
                multiTouchActive = false
                multiTouchMaxPointers = 1
                multiTouchMoved = false
                strokeDownTimeMs = event.eventTime
                activePointerId = event.getPointerId(0)
                val rapidGripSlip = lastStylusInkUpTimeMs > 0L &&
                    (event.eventTime - lastStylusInkUpTimeMs) in 1L..220L
                activeBrushEffective = when {
                    toolType == MotionEvent.TOOL_TYPE_ERASER -> BrushType.ERASER
                    hardwareEraserHeld -> BrushType.ERASER
                    barrelEraserPressed && !rapidGripSlip -> BrushType.ERASER
                    else -> activeBrush
                }
                when {
                    isStylus -> { filterX.configureForStylus(); filterY.configureForStylus() }
                    capPenMode -> { filterX.configureForCapacitivePen(); filterY.configureForCapacitivePen() }
                    else -> { filterX.configureForFinger(); filterY.configureForFinger() }
                }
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

            MotionEvent.ACTION_POINTER_DOWN -> {
                if (multiFingerGesturesEnabled && !isStylus && event.pointerCount >= 2) {
                    val elapsed = (event.eventTime - strokeDownTimeMs).coerceAtLeast(0L)
                    if (multiTouchActive || elapsed <= 260L) {
                        if (!multiTouchActive) {
                            // Cancel tiny accidental ink start before 2nd finger landed
                            handler.removeCallbacks(dwellRunnable)
                            activePoints.clear()
                            activeSnapped = null
                            predictedPoints = emptyList()
                            eraserCursorVisible = false
                            if (pendingErasedStrokes.isNotEmpty()) {
                                strokes.addAll(pendingErasedStrokes)
                                pendingErasedStrokes.clear()
                                invalidateDryCache()
                            }
                            multiTouchActive = true
                            multiTouchDownMs = event.eventTime
                            multiTouchMoved = false
                            onStrokeStateChanged?.invoke(false)
                            var sx = 0f; var sy = 0f
                            for (i in 0 until event.pointerCount) {
                                sx += event.getX(i) + offsetX
                                sy += event.getY(i) + offsetY
                            }
                            multiTouchStartX = sx / event.pointerCount
                            multiTouchStartY = sy / event.pointerCount
                            multiTouchLastX = multiTouchStartX
                            multiTouchLastY = multiTouchStartY
                            invalidate()
                        }
                        multiTouchMaxPointers = max(multiTouchMaxPointers, event.pointerCount)
                        return true
                    }
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (multiTouchActive) {
                    if (event.pointerCount >= 2) {
                        var cx = 0f; var cy = 0f
                        for (i in 0 until event.pointerCount) {
                            cx += event.getX(i) + offsetX
                            cy += event.getY(i) + offsetY
                        }
                        cx /= event.pointerCount
                        cy /= event.pointerCount
                        multiTouchLastX = cx
                        multiTouchLastY = cy
                        val dist = hypot((cx - multiTouchStartX).toDouble(), (cy - multiTouchStartY).toDouble()).toFloat()
                        if (dist > 18f * resources.displayMetrics.density) {
                            multiTouchMoved = true
                        }
                    }
                    return true
                }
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
                if (capPenMode && capPalmMaxMajor > 0f && event.getTouchMajor(pIdx) > capPalmMaxMajor) {
                    handler.removeCallbacks(dwellRunnable)
                    activePoints.clear(); activeSnapped = null; predictedPoints = emptyList()
                    eraserCursorVisible = false
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    onStrokeStateChanged?.invoke(false)
                    invalidate()
                    return true
                }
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

            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (multiTouchActive) {
                    if (event.actionMasked == MotionEvent.ACTION_POINTER_UP) {
                        return true
                    }
                    val cancelled = event.actionMasked == MotionEvent.ACTION_CANCEL
                    val dur = (event.eventTime - multiTouchDownMs).coerceIn(40L, 650L)
                    val dx = multiTouchLastX - multiTouchStartX
                    val dy = multiTouchLastY - multiTouchStartY
                    val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                    val dpLocal = resources.displayMetrics.density
                    val maxPtrs = multiTouchMaxPointers
                    val wasMoved = multiTouchMoved
                    multiTouchActive = false
                    multiTouchMaxPointers = 0
                    multiTouchMoved = false
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    onStrokeStateChanged?.invoke(false)
                    if (!cancelled) {
                        if (wasMoved && dist >= 24f * dpLocal && maxPtrs == 2) {
                            getLocationOnScreen(screenLoc)
                            val sx1 = multiTouchStartX + screenLoc[0]
                            val sy1 = multiTouchStartY + screenLoc[1]
                            val sx2 = multiTouchLastX + screenLoc[0]
                            val sy2 = multiTouchLastY + screenLoc[1]
                            onTwoFingerScrollRequested?.invoke(sx1, sy1, sx2, sy2, dur.coerceIn(85L, 280L))
                        } else if (!wasMoved && dist < 14f * dpLocal && dur <= 240L) {
                            if (maxPtrs == 2 && canUndo()) {
                                undo()
                                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                onSelectionFeedback?.invoke("Undo", "2-finger tap")
                            } else if (maxPtrs >= 3 && canRedo()) {
                                redo()
                                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                onSelectionFeedback?.invoke("Redo", "3-finger tap")
                            }
                        }
                    }
                    invalidate()
                    return true
                }
                if (event.actionMasked == MotionEvent.ACTION_POINTER_UP &&
                    event.getPointerId(event.actionIndex) != activePointerId
                ) {
                    // Ignore non-active palm/finger lift while S Pen is still drawing
                    return true
                }
                handler.removeCallbacks(dwellRunnable)
                val palmCanceled = Build.VERSION.SDK_INT >= 33 && (event.flags and MotionEvent.FLAG_CANCELED) != 0
                val cancelled = event.actionMasked == MotionEvent.ACTION_CANCEL || palmCanceled
                eraserCursorVisible = false

                if (activeBrushEffective == BrushType.ERASER) {
                    if (pendingErasedStrokes.isNotEmpty()) {
                        if (cancelled) strokes.addAll(pendingErasedStrokes)
                        else pushUndoInternal(UndoCommand.RemoveStrokes(pendingErasedStrokes.toList()), clearRedo = true)
                        pendingErasedStrokes.clear()
                        invalidateDryCache()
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

                    // Context-Aware Scribble-to-Erase (v14.3.0): true 2D segment-intersection across existing strokes
                    var consumedByScribble = false
                    val densityLocal = resources.displayMetrics.density
                    if (scribbleToEraseEnabled && finalSnapped == null &&
                        (activeBrushEffective == BrushType.PEN || activeBrushEffective == BrushType.FOUNTAIN) &&
                        strokes.isNotEmpty()
                    ) {
                        val hitMargin = (baseStrokeWidth * 2.0f).coerceAtLeast(14f * densityLocal)
                        val nowUptimeMs = SystemClock.uptimeMillis()
                        val scratchResult = ScribbleEraserDetector.evaluateScratchOut(
                            scribblePoints = finalPts,
                            existingStrokes = strokes,
                            density = densityLocal,
                            nowUptimeMs = nowUptimeMs,
                            hitMarginPx = hitMargin
                        )
                        if (scratchResult != null && scratchResult.erasedStrokes.isNotEmpty()) {
                            val hitStrokes = scratchResult.erasedStrokes
                            val hitIds = hitStrokes.map { it.id }.toSet()
                            strokes.removeAll { it.id in hitIds }
                            pushUndoInternal(UndoCommand.RemoveStrokes(hitStrokes), clearRedo = true)
                            scribbleEraseFlashRect.set(scratchResult.left, scratchResult.top, scratchResult.right, scratchResult.bottom)
                            scribbleEraseFlashRect.inset(-10f * densityLocal, -10f * densityLocal)
                            scribbleEraseFlashUntilMs = nowUptimeMs + 260L
                            ensureAnimRunning()
                            invalidateDryCache()
                            notifyHistory()
                            performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                            onSelectionFeedback?.invoke(
                                "Scratched out ${hitStrokes.size} stroke${if (hitStrokes.size == 1) "" else "s"}",
                                "Smart Scribble-to-Erase • Tap Undo to restore"
                            )
                            consumedByScribble = true
                        }
                    }
                    val skipTinySpecial = consumedByScribble || ((activeBrushEffective == BrushType.SPOTLIGHT || activeBrushEffective == BrushType.REDACT) && finalSnapped == null)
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
                        if (isStylus) {
                            lastStylusInkUpTimeMs = event.eventTime
                        }
                        strokes.add(stroke)
                        if (!ephemeral) {
                            pushUndoInternal(UndoCommand.AddStroke(stroke), clearRedo = true)
                            scheduleAutoCompactIfEligible(stroke)
                        }
                        else ensureAnimRunning()
                        invalidateDryCache()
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
        val pressure = if (isStylus) {
            val rawP = rawPressure.coerceIn(0.10f, 1.0f)
            lastSimPressure += (rawP - lastSimPressure) * 0.68f
            lastSimPressure
        } else {
            val target = (1.0f - (velocity / 2400f)).coerceIn(0.28f, 0.92f)
            lastSimPressure += (target - lastSimPressure) * 0.35f; lastSimPressure
        }
        activePoints.add(StrokePoint(fx, fy, pressure, tNs, velocity))
    }

    private fun resolvePressure(event: MotionEvent, pointerIndex: Int, isStylus: Boolean, velocity: Float): Float {
        val p = if (isStylus) event.getPressure(pointerIndex).coerceIn(0.10f, 1.0f)
        else (1.0f - (velocity / 2400f)).coerceIn(0.28f, 0.92f)
        lastSimPressure = p
        return p
    }

    private fun buildPredictions(event: MotionEvent, offsetX: Float, offsetY: Float): List<StrokePoint> {
        val anchor = activePoints.lastOrNull() ?: return emptyList()
        val predicted = predictor?.predict() ?: return emptyList()
        val out = ArrayList<StrokePoint>(predicted.historySize + 1)
        try {
            val idx = predicted.findPointerIndex(activePointerId)
            if (idx >= 0) {
                var prevX = anchor.x
                var prevY = anchor.y
                for (h in 0 until predicted.historySize) {
                    val px = predicted.getHistoricalX(idx, h) + offsetX
                    val py = predicted.getHistoricalY(idx, h) + offsetY
                    if (hypot((px - prevX).toDouble(), (py - prevY).toDouble()) > 26.0) break
                    val pp = predicted.getHistoricalPressure(idx, h).takeIf { it > 0.06f } ?: lastSimPressure
                    out.add(StrokePoint(px, py, pp, predicted.getHistoricalEventTime(h) * 1_000_000L))
                    prevX = px; prevY = py
                }
                val px = predicted.getX(idx) + offsetX
                val py = predicted.getY(idx) + offsetY
                if (hypot((px - prevX).toDouble(), (py - prevY).toDouble()) <= 26.0) {
                    val pp = predicted.getPressure(idx).takeIf { it > 0.06f } ?: lastSimPressure
                    out.add(StrokePoint(px, py, pp, predicted.eventTime * 1_000_000L))
                }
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
                invalidateDryCache()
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

        // -1. InkBeam photo/screenshot backdrop layer (rendered beneath all strokes)
        drawBackdropInternal(canvas, width.toFloat(), height.toFloat(), backdropDstRect)

        // -0.5. Vision-Saliency Auto-Fit landing slot preview pulse (280ms)
        val glideRect = activeGlideTargetRect
        if (glideRect != null && activeGlideAlpha > 0.02f) {
            glideTargetPaint.alpha = (activeGlideAlpha * 210f).toInt().coerceIn(0, 255)
            canvas.drawRoundRect(glideRect, 14f, 14f, glideTargetPaint)
        }

        // 0. Cinema Spotlight Dimmer pass (dims everything OUTSIDE all active spotlight rects)
        val liveSpotlight = activeSnapped as? SnappedGeometry.SpotlightRect
        renderSpotlights(canvas, strokes, liveSpotlight, width.toFloat(), height.toFloat(), scratchRect)

        // 1. Committed strokes (GPU RenderNode dry-ink cache when static -> eliminates 120Hz frame glitches)
        val hasEphemeral = strokes.any { it.ephemeralFadeMs > 0L }
        val useDryCache = canvas.isHardwareAccelerated && !hasEphemeral && selectedStrokeIds.isEmpty() && width > 0 && height > 0
        if (useDryCache) {
            if (dryCacheDirty || dryCacheW != width || dryCacheH != height || !dryCacheNode.hasDisplayList()) {
                dryCacheW = width; dryCacheH = height
                dryCacheNode.setPosition(0, 0, width, height)
                val rc = dryCacheNode.beginRecording(width, height)
                try {
                    for (s in strokes) {
                        if (s.snapped is SnappedGeometry.SpotlightRect) continue
                        drawStrokeInternal(
                            canvas = rc, brush = s.brush, color = s.color, width = s.baseWidth,
                            opacity = s.opacity, pts = s.points, snapped = s.snapped,
                            bounds = s.bounds, cachedPath = s.cachedRibbonPath,
                            fillPaint = ribbonFillPaint, strokePaint = vectorStrokePaint,
                            hiPaint = highlighterPaint, lPaint = layerPaint,
                            workPath = scratchPath, workBounds = scratchBounds
                        )
                    }
                } finally {
                    dryCacheNode.endRecording()
                }
                dryCacheDirty = false
            }
            canvas.drawRenderNode(dryCacheNode)
        } else {
            for (s in strokes) {
                if (s.snapped is SnappedGeometry.SpotlightRect) continue
                val fadeMult = if (s.ephemeralFadeMs > 0L) {
                    val age = (nowMs - s.createdAtMs).coerceAtLeast(0L)
                    val hold = (s.ephemeralFadeMs * 0.68f).toLong()
                    if (age <= hold) 1f
                    else (1f - (age - hold).toFloat() / (s.ephemeralFadeMs - hold).coerceAtLeast(1L)).coerceIn(0f, 1f)
                } else 1f
                val isSelected = s.id in selectedStrokeIds
                if (isSelected && (lassoDragMode == LassoDragMode.MOVE || lassoDragMode == LassoDragMode.RESIZE_BR)) {
                    canvas.save()
                    if (lassoDragMode == LassoDragMode.MOVE) {
                        canvas.translate(dragDeltaX, dragDeltaY)
                    } else {
                        canvas.scale(resizeScale, resizeScale, resizePivotX, resizePivotY)
                    }
                }
                drawStrokeInternal(
                    canvas = canvas, brush = s.brush, color = s.color, width = s.baseWidth,
                    opacity = s.opacity * fadeMult, pts = s.points, snapped = s.snapped,
                    bounds = s.bounds, cachedPath = s.cachedRibbonPath,
                    fillPaint = ribbonFillPaint, strokePaint = vectorStrokePaint,
                    hiPaint = highlighterPaint, lPaint = layerPaint,
                    workPath = scratchPath, workBounds = scratchBounds
                )
                if (isSelected && (lassoDragMode == LassoDragMode.MOVE || lassoDragMode == LassoDragMode.RESIZE_BR)) {
                    canvas.restore()
                }
            }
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

        // 4.5 Lasso loop, selection box, resize knob & floating action pill
        drawLassoOverlay(canvas)

        // 4.8 Smart Scribble-to-Erase dissolve ripple
        if (nowMs < scribbleEraseFlashUntilMs) {
            val rem = ((scribbleEraseFlashUntilMs - nowMs) / 260f).coerceIn(0f, 1f)
            val expand = (1f - rem) * 14f * resources.displayMetrics.density
            scratchRect.set(
                scribbleEraseFlashRect.left - expand,
                scribbleEraseFlashRect.top - expand,
                scribbleEraseFlashRect.right + expand,
                scribbleEraseFlashRect.bottom + expand
            )
            val corner = 14f * resources.displayMetrics.density
            scribbleFlashFillPaint.color = Color.argb((rem * 68f).toInt().coerceIn(0, 68), 244, 63, 94)
            scribbleFlashRingPaint.color = Color.argb((rem * 210f).toInt().coerceIn(0, 210), 251, 113, 133)
            canvas.drawRoundRect(scratchRect, corner, corner, scribbleFlashFillPaint)
            canvas.drawRoundRect(scratchRect, corner, corner, scribbleFlashRingPaint)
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
        drawBackdropInternal(targetCanvas, targetCanvas.width.toFloat(), targetCanvas.height.toFloat(), localRect)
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
        private val sharedClipboard = ArrayList<InkStroke>()
        private var pasteCascadeOffset = 0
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
