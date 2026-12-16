package com.dualplane.inkglass.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.graphics.Bitmap
import android.widget.ImageView
import android.widget.Toast
import com.dualplane.inkglass.export.ExportResult
import com.dualplane.inkglass.ink.InkSheetStore
import com.dualplane.inkglass.ink.InkStroke
import com.dualplane.inkglass.export.InkExporter
import com.dualplane.inkglass.ink.BrushType
import com.dualplane.inkglass.ink.InkCanvasView
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * InkGlass v3.0.0 — Flagship Liquid-Glass Single-Bar Dock & Dual-Window Split Overlay Host:
 * - Window 1: Transparent Ink Canvas (Full-Screen or Draggable/Resizable Glass Pad)
 * - Window 2: Sleek Single-Bar Translucent Obsidian Dock with:
 *   1. Unmistakable 1-tap DRAW / SCROLL / S PEN mode pill always visible on Row 1
 *   2. 6 Pro Tools (Pen, Fountain, Highlighter, Arrow, Eraser, + Laser in Studio Popover)
 *   3. On-demand Style & Studio Popover (8 swatches, continuous Width & Opacity sliders, live preview,
 *      auto-dismisses the instant you start drawing!)
 *   4. Magnetic Edge-Snap Mini-Orb (tap to expand, long-press to toggle Draw/Scroll without expanding!)
 *   5. Glass Pad auto-touchable fix + FLAG_LAYOUT_IN_SCREEN hit-test alignment
 */
class DualWindowOverlayHost(
    private val context: Context,
    private val windowType: Int,
    private val stylusSplitCapable: Boolean = false,
    private val onCompositeScreenshotRequest: (() -> Unit)?,
    private val onPassthroughModeChanged: ((passthrough: Boolean, glassPad: Boolean) -> Unit)?,
    private val onCloseRequested: () -> Unit
) {
    private val uiContext: Context = runCatching {
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        val display = dm?.getDisplay(Display.DEFAULT_DISPLAY)
        if (display != null) {
            if (Build.VERSION.SDK_INT >= 31) {
                runCatching { context.createWindowContext(display, windowType, null) }
                    .getOrElse { context.createDisplayContext(display) }
            } else {
                context.createDisplayContext(display)
            }
        } else {
            context
        }
    }.getOrElse { context }

    private val wm = uiContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val dp = uiContext.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private val screenLoc = IntArray(2)

    val canvasView = InkCanvasView(uiContext)
    lateinit var canvasContainer: FrameLayout
        private set
    private lateinit var canvasParams: WindowManager.LayoutParams

    private lateinit var glassMoveHandle: TextView
    private lateinit var glassResizeHandle: TextView

    lateinit var toolbarView: FrameLayout
        private set
    private lateinit var fullDockLayout: LinearLayout
    private lateinit var popoverContainer: LinearLayout
    private lateinit var miniOrbView: IconChipView
    private lateinit var toolbarParams: WindowManager.LayoutParams

    private var isAttached = false
    var isPassthrough = false
        private set
    var isGlassPad = false
        private set
    private var frostedLevel = 0
    var popoverOpen = false
        private set
    private var isCollapsedToOrb = false
    private var appPinEnabled = false
    private var currentSheetKey: String = InkSheetStore.GLOBAL_SHEET
    private var currentForegroundPkg: String? = null
    private val sheets: MutableMap<String, MutableList<InkStroke>> = InkSheetStore.loadSheetsSync(context)
    private var captureHudView: LinearLayout? = null
    private var lastCutoutBg: Bitmap? = null
    private val dismissHudRunnable = Runnable { hideCaptureHud() }

    private val palette = intArrayOf(
        0xFF38BDF8.toInt(), // Electric Cyan
        0xFFFB7185.toInt(), // Neon Rose
        0xFFFACC15.toInt(), // Solar Amber
        0xFF34D399.toInt(), // Emerald Mint
        0xFFA78BFA.toInt(), // Violet Glow
        0xFFFB923C.toInt(), // Flame Orange
        0xFFFFFFFF.toInt(), // Pure White
        0xFF0F172A.toInt()  // Obsidian Ink
    )

    private lateinit var modePill: ScrollDrawPillView
    private lateinit var penChip: IconChipView
    private lateinit var fountainChip: IconChipView
    private lateinit var hiChip: IconChipView
    private lateinit var arrowChip: IconChipView
    private lateinit var laserChip: IconChipView
    private lateinit var spotlightChip: IconChipView
    private lateinit var redactChip: IconChipView
    private lateinit var calloutChip: IconChipView
    private lateinit var fadeChip: IconChipView
    private lateinit var appPinChip: IconChipView
    private lateinit var appPinLabel: TextView
    private lateinit var primarySaveChip: IconChipView
    private lateinit var eraserChip: IconChipView
    private lateinit var colorChip: IconChipView
    private lateinit var undoChip: IconChipView
    private lateinit var redoChip: IconChipView
    private lateinit var eyeChip: IconChipView
    private lateinit var padChip: IconChipView
    private lateinit var blurChip: IconChipView

    private lateinit var livePreview: LiveStrokePreviewView
    private lateinit var widthValueLabel: TextView
    private lateinit var opacityValueLabel: TextView
    private lateinit var widthSlider: InkSliderView
    private lateinit var opacitySlider: InkSliderView

    private val swatchViews = ArrayList<View>()

    fun attach(startInGlassPad: Boolean) {
        if (isAttached) return
        isGlassPad = startInGlassPad

        glassMoveHandle = buildGlassMoveHandle()
        glassResizeHandle = buildGlassResizeHandle()

        canvasContainer = FrameLayout(uiContext).apply {
            addView(
                canvasView,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
            addView(
                glassMoveHandle,
                FrameLayout.LayoutParams(
                    (88 * dp).toInt(),
                    (28 * dp).toInt(),
                    Gravity.TOP or Gravity.CENTER_HORIZONTAL
                ).apply { topMargin = (8 * dp).toInt() }
            )
            addView(
                glassResizeHandle,
                FrameLayout.LayoutParams(
                    (44 * dp).toInt(),
                    (44 * dp).toInt(),
                    Gravity.BOTTOM or Gravity.END
                )
            )
        }

        canvasParams = buildCanvasParams(glassPad = startInGlassPad, passthrough = false)
        toolbarView = buildToolbar()
        toolbarParams = buildToolbarParams()

        canvasView.onStrokeStateChanged = { drawing ->
            if (drawing && popoverOpen) {
                setPopoverVisible(false)
            }
            toolbarView.animate().alpha(if (drawing) 0.16f else 0.98f).setDuration(110).start()
        }
        // Restore persisted strokes for current sheet
        sheets[currentSheetKey]?.let { if (it.isNotEmpty()) canvasView.loadSheetStrokes(it) }
        canvasView.onStrokesMutated = {
            sheets[currentSheetKey] = canvasView.getStrokesSnapshot().toMutableList()
        }
        canvasView.onHistoryChanged = { canUndo, canRedo, _ ->
            undoChip.isToolEnabled = canUndo
            redoChip.isToolEnabled = canRedo
        }
        undoChip.isToolEnabled = false
        redoChip.isToolEnabled = false

        wm.addView(canvasContainer, canvasParams)
        wm.addView(toolbarView, toolbarParams)
        isAttached = true
        syncToolStates()
        syncModePill()
        updateGlassBackground()
        onPassthroughModeChanged?.invoke(isPassthrough, isGlassPad)
    }

    fun detach() {
        if (!isAttached) return
        sheets[currentSheetKey] = canvasView.getStrokesSnapshot().toMutableList()
        InkSheetStore.saveSheetsAsync(uiContext, sheets)
        hideCaptureHud()
        runCatching { wm.removeViewImmediate(toolbarView) }
        runCatching { wm.removeViewImmediate(canvasContainer) }
        isAttached = false
    }

    fun setPopoverVisible(open: Boolean) {
        popoverOpen = open
        popoverContainer.visibility = if (open) View.VISIBLE else View.GONE
        if (open) {
            updatePreviewAndSliders()
        }
    }

    private fun rebuildCanvasFlags(touchable: Boolean, blurActive: Boolean): Int {
        var f = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        f = if (touchable) {
            f or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        } else {
            f or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        if (blurActive && Build.VERSION.SDK_INT >= 31) {
            f = f or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
        }
        return f
    }

    fun setCanvasTouchable(touchable: Boolean) {
        if (!isAttached) return
        isPassthrough = !touchable
        val blurEnabled = Build.VERSION.SDK_INT >= 31 && wm.isCrossWindowBlurEnabled
        canvasParams.flags = rebuildCanvasFlags(touchable = touchable, blurActive = frostedLevel > 0 && blurEnabled)
        canvasParams.alpha = if (windowType == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY && !touchable) {
            0.78f
        } else {
            1.0f
        }
        wm.updateViewLayout(canvasContainer, canvasParams)
        syncModePill()
        onPassthroughModeChanged?.invoke(isPassthrough, isGlassPad)
    }

    private fun syncModePill() {
        modePill.mode = when {
            isPassthrough && stylusSplitCapable && !isGlassPad -> ScrollDrawPillView.Mode.SPEN_SPLIT
            isPassthrough -> ScrollDrawPillView.Mode.SCROLL
            else -> ScrollDrawPillView.Mode.DRAW
        }
        miniOrbView.accentColor = if (isPassthrough) modePill.mode.color else canvasView.activeColor
        miniOrbView.invalidate()
    }

    fun toggleCollapseToOrb(collapse: Boolean) {
        isCollapsedToOrb = collapse
        if (collapse && popoverOpen) setPopoverVisible(false)
        fullDockLayout.visibility = if (collapse) View.GONE else View.VISIBLE
        miniOrbView.visibility = if (collapse) View.VISIBLE else View.GONE
        val b = wm.currentWindowMetrics.bounds
        if (collapse) {
            val orbPx = (46 * dp).toInt()
            toolbarParams.x = if (toolbarParams.x < b.width() / 2) {
                (8 * dp).toInt()
            } else {
                (b.width() - orbPx - (8 * dp).toInt()).coerceAtLeast(0)
            }
        } else {
            val maxX = (b.width() - (348 * dp).toInt()).coerceAtLeast(0)
            toolbarParams.x = toolbarParams.x.coerceIn((8 * dp).toInt(), maxX)
        }
        if (isAttached) wm.updateViewLayout(toolbarView, toolbarParams)
    }

    fun isPointInsideToolbar(rawX: Float, rawY: Float): Boolean {
        if (!isAttached || toolbarView.visibility != View.VISIBLE) return false
        toolbarView.getLocationOnScreen(screenLoc)
        val r = Rect(screenLoc[0], screenLoc[1], screenLoc[0] + toolbarView.width, screenLoc[1] + toolbarView.height)
        return r.contains(rawX.toInt(), rawY.toInt())
    }

    fun dispatchStylusToToolbar(rawEvent: MotionEvent) {
        toolbarView.getLocationOnScreen(screenLoc)
        val copy = MotionEvent.obtain(rawEvent)
        copy.offsetLocation(-screenLoc[0].toFloat(), -screenLoc[1].toFloat())
        toolbarView.dispatchTouchEvent(copy)
        copy.recycle()
    }

    fun dispatchStylusHoverToToolbar(rawEvent: MotionEvent) {
        toolbarView.getLocationOnScreen(screenLoc)
        val copy = MotionEvent.obtain(rawEvent)
        copy.offsetLocation(-screenLoc[0].toFloat(), -screenLoc[1].toFloat())
        toolbarView.dispatchGenericMotionEvent(copy)
        copy.recycle()
    }

    private fun syncToolStates() {
        val b = canvasView.activeBrush
        penChip.isToolActive = (b == BrushType.PEN)
        fountainChip.isToolActive = (b == BrushType.FOUNTAIN)
        hiChip.isToolActive = (b == BrushType.HIGHLIGHTER)
        arrowChip.isToolActive = (b == BrushType.ARROW)
        laserChip.isToolActive = (b == BrushType.LASER)
        if (::spotlightChip.isInitialized) spotlightChip.isToolActive = (b == BrushType.SPOTLIGHT)
        if (::redactChip.isInitialized) redactChip.isToolActive = (b == BrushType.REDACT)
        if (::calloutChip.isInitialized) calloutChip.isToolActive = (b == BrushType.CALLOUT)
        eraserChip.isToolActive = (b == BrushType.ERASER)
        colorChip.tintColor = canvasView.activeColor
        colorChip.invalidate()
        miniOrbView.accentColor = if (isPassthrough) modePill.mode.color else canvasView.activeColor
        miniOrbView.invalidate()

        for ((idx, sw) in swatchViews.withIndex()) {
            val selected = palette[idx] == canvasView.activeColor
            sw.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(palette[idx])
                if (selected) {
                    setStroke((2.2f * dp).toInt(), Color.WHITE)
                } else {
                    setStroke((1 * dp).toInt(), 0x44FFFFFF)
                }
            }
            sw.scaleX = if (selected) 1.18f else 1.0f
            sw.scaleY = if (selected) 1.18f else 1.0f
        }
        updatePreviewAndSliders()
    }

    private fun updatePreviewAndSliders() {
        if (!::livePreview.isInitialized) return
        livePreview.previewBrush = canvasView.activeBrush
        livePreview.previewColor = canvasView.activeColor
        livePreview.previewWidth = canvasView.baseStrokeWidth
        livePreview.previewOpacity = canvasView.activeOpacity
        livePreview.invalidate()

        widthSlider.accentColor = canvasView.activeColor
        widthSlider.value = canvasView.baseStrokeWidth
        opacitySlider.accentColor = canvasView.activeColor
        opacitySlider.value = canvasView.activeOpacity

        widthValueLabel.text = "${canvasView.baseStrokeWidth.roundToInt()}px"
        opacityValueLabel.text = "${(canvasView.activeOpacity * 100f).roundToInt()}%"
    }

    private fun buildGlassMoveHandle(): TextView {
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
        return TextView(uiContext).apply {
            text = "≡  DRAG"
            textSize = 10f
            gravity = Gravity.CENTER
            setTextColor(0xFFE2E8F0.toInt())
            background = GradientDrawable().apply {
                setColor(0xD90B1220.toInt())
                cornerRadius = 14 * dp
                setStroke((1 * dp).toInt(), 0x9938BDF8.toInt())
            }
            setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = ev.rawX; downY = ev.rawY
                        startX = canvasParams.x; startY = canvasParams.y
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val b = wm.currentWindowMetrics.bounds
                        canvasParams.x = (startX + (ev.rawX - downX).toInt()).coerceIn(0, (b.width() - canvasParams.width).coerceAtLeast(0))
                        canvasParams.y = (startY + (ev.rawY - downY).toInt()).coerceIn(0, (b.height() - canvasParams.height).coerceAtLeast(0))
                        wm.updateViewLayout(canvasContainer, canvasParams)
                        true
                    }
                    else -> false
                }
            }
        }
    }

    private fun buildGlassResizeHandle(): TextView {
        var downX = 0f; var downY = 0f; var startW = 0; var startH = 0
        return TextView(uiContext).apply {
            text = "◢"
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(0xFF38BDF8.toInt())
            setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = ev.rawX; downY = ev.rawY
                        startW = canvasParams.width; startH = canvasParams.height
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val b = wm.currentWindowMetrics.bounds
                        val minW = (220 * dp).toInt()
                        val minH = (160 * dp).toInt()
                        canvasParams.width = (startW + (ev.rawX - downX).toInt()).coerceIn(minW, b.width())
                        canvasParams.height = (startH + (ev.rawY - downY).toInt()).coerceIn(minH, b.height())
                        wm.updateViewLayout(canvasContainer, canvasParams)
                        true
                    }
                    else -> false
                }
            }
        }
    }

    private fun buildCanvasParams(glassPad: Boolean, passthrough: Boolean): WindowManager.LayoutParams {
        val metrics = wm.currentWindowMetrics.bounds
        val w = if (glassPad) (metrics.width() * 0.84f).toInt() else WindowManager.LayoutParams.MATCH_PARENT
        val h = if (glassPad) (metrics.height() * 0.48f).toInt() else WindowManager.LayoutParams.MATCH_PARENT
        val flags = rebuildCanvasFlags(touchable = !passthrough, blurActive = false)

        return WindowManager.LayoutParams(w, h, windowType, flags, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (glassPad) (metrics.width() - w) / 2 else 0
            y = if (glassPad) (metrics.height() - h) / 2 else 0
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
    }

    private fun buildToolbarParams(): WindowManager.LayoutParams {
        val blurOk = Build.VERSION.SDK_INT >= 31 && wm.isCrossWindowBlurEnabled
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        if (blurOk) {
            flags = flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
        }
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (12 * dp).toInt()
            y = (78 * dp).toInt()
            if (blurOk && Build.VERSION.SDK_INT >= 31) {
                blurBehindRadius = 28
            }
        }
    }

    private fun attachDragListener(
        handle: View,
        onTap: (() -> Unit)? = null,
        onLongPress: (() -> Unit)? = null
    ) {
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
        var moved = false; var longFired = false
        val lpRunnable = Runnable {
            if (!moved) {
                longFired = true
                handle.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                onLongPress?.invoke()
            }
        }
        handle.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX; downY = ev.rawY
                    startX = toolbarParams.x; startY = toolbarParams.y
                    moved = false
                    longFired = false
                    if (onLongPress != null) handler.postDelayed(lpRunnable, 420L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - downX).toInt()
                    val dy = (ev.rawY - downY).toInt()
                    if (abs(dx) > 6 || abs(dy) > 6) {
                        moved = true
                        handler.removeCallbacks(lpRunnable)
                    }
                    val b = wm.currentWindowMetrics.bounds
                    val maxX = (b.width() - toolbarView.width).coerceAtLeast(0)
                    val maxY = (b.height() - toolbarView.height).coerceAtLeast(0)
                    toolbarParams.x = (startX + dx).coerceIn(0, maxX)
                    toolbarParams.y = (startY + dy).coerceIn(0, maxY)
                    wm.updateViewLayout(toolbarView, toolbarParams)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(lpRunnable)
                    if (!moved && !longFired) onTap?.invoke()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(lpRunnable)
                    true
                }
                else -> false
            }
        }
    }

    private fun buildToolbar(): FrameLayout {
        val wrapper = FrameLayout(uiContext)
        val screenWidthDp = wm.currentWindowMetrics.bounds.width() / dp
        val chipSizeDp = if (screenWidthDp < 420f) 27.5f else 31f

        // 1. Magnetic Edge-Snap Mini-Orb (tap to expand, long-press to toggle DRAW / SCROLL!)
        miniOrbView = IconChipView(
            uiContext,
            IconChipView.IconType.PEN,
            0xFFFFFFFF.toInt(),
            canvasView.activeColor,
            chipDp = 44f
        ).apply {
            isToolActive = true
            visibility = View.GONE
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xE8070D1A.toInt())
                setStroke((1.8f * dp).toInt(), 0xCC38BDF8.toInt())
            }
            elevation = 14 * dp
            layoutParams = FrameLayout.LayoutParams((46 * dp).toInt(), (46 * dp).toInt())
        }
        attachDragListener(
            handle = miniOrbView,
            onTap = { toggleCollapseToOrb(false) },
            onLongPress = { setCanvasTouchable(isPassthrough) }
        )

        // 2. Flagship Single-Bar Liquid-Glass Dock
        fullDockLayout = LinearLayout(uiContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((6 * dp).toInt(), (5 * dp).toInt(), (6 * dp).toInt(), (5 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(0xE6070D1A.toInt())
                cornerRadius = 22 * dp
                setStroke((1.15f * dp).toInt(), 0x6638BDF8)
            }
            elevation = 16 * dp
        }

        // Row 1: Primary Bar (~344dp on phone, fits any portrait phone without clipping!)
        val row1 = LinearLayout(uiContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val dragChip = IconChipView(uiContext, IconChipView.IconType.DRAG_GRIP, 0xFF94A3B8.toInt(), chipDp = 22f)
        attachDragListener(dragChip) { setPopoverVisible(!popoverOpen) }
        row1.addView(dragChip)

        // Unmistakable 1-tap DRAW / SCROLL / S PEN mode pill right on Row 1!
        modePill = ScrollDrawPillView(uiContext).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = (2 * dp).toInt()
                marginEnd = (3 * dp).toInt()
            }
            setOnClickListener { setCanvasTouchable(isPassthrough) }
        }
        row1.addView(modePill)

        penChip = IconChipView(uiContext, IconChipView.IconType.PEN, chipDp = chipSizeDp).apply {
            setOnClickListener { selectBrush(BrushType.PEN) }
        }
        row1.addView(penChip)

        fountainChip = IconChipView(uiContext, IconChipView.IconType.FOUNTAIN, chipDp = 31f).apply {
            setOnClickListener { selectBrush(BrushType.FOUNTAIN); setPopoverVisible(false) }
        }

        hiChip = IconChipView(uiContext, IconChipView.IconType.HIGHLIGHTER, 0xFFFACC15.toInt(), 0xFFFACC15.toInt(), chipDp = chipSizeDp).apply {
            setOnClickListener { selectBrush(BrushType.HIGHLIGHTER) }
        }
        row1.addView(hiChip)

        arrowChip = IconChipView(uiContext, IconChipView.IconType.ARROW, 0xFF38BDF8.toInt(), 0xFF38BDF8.toInt(), chipDp = chipSizeDp).apply {
            setOnClickListener { selectBrush(BrushType.ARROW) }
        }
        row1.addView(arrowChip)

        eraserChip = IconChipView(uiContext, IconChipView.IconType.ERASER, 0xFFFB7185.toInt(), 0xFFFB7185.toInt(), chipDp = chipSizeDp).apply {
            setOnClickListener { selectBrush(BrushType.ERASER) }
        }
        row1.addView(eraserChip)

        colorChip = IconChipView(uiContext, IconChipView.IconType.COLOR_DOT, canvasView.activeColor, chipDp = chipSizeDp).apply {
            setOnClickListener { setPopoverVisible(!popoverOpen) }
        }
        row1.addView(colorChip)

        undoChip = IconChipView(uiContext, IconChipView.IconType.UNDO, 0xFFE2E8F0.toInt(), chipDp = chipSizeDp).apply {
            setOnClickListener { canvasView.undo() }
        }
        row1.addView(undoChip)

        primarySaveChip = IconChipView(uiContext, IconChipView.IconType.COMPOSITE_SHOT, 0xFF34D399.toInt(), 0xFF34D399.toInt(), chipDp = chipSizeDp).apply {
            setOnClickListener { triggerPrimarySave() }
            setOnLongClickListener {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                triggerTightCutout(null)
                true
            }
        }
        row1.addView(primarySaveChip)

        val orbBtn = IconChipView(uiContext, IconChipView.IconType.COLLAPSE_ORB, 0xFF38BDF8.toInt(), chipDp = chipSizeDp - 1f).apply {
            setOnClickListener { toggleCollapseToOrb(true) }
        }
        row1.addView(orbBtn)

        val closeBtn = IconChipView(uiContext, IconChipView.IconType.CLOSE_X, 0xFFFB7185.toInt(), chipDp = chipSizeDp - 1f).apply {
            setOnClickListener { onCloseRequested() }
        }
        row1.addView(closeBtn)

        // 3. On-Demand Style & Studio Popover (collapsed by default — zero screen clutter!)
        popoverContainer = LinearLayout(uiContext).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding((4 * dp).toInt(), (6 * dp).toInt(), (4 * dp).toInt(), (2 * dp).toInt())
        }

        // Hairline divider
        popoverContainer.addView(View(uiContext).apply {
            setBackgroundColor(0x2A94A3B8)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (1 * dp).toInt()
            ).apply { bottomMargin = (8 * dp).toInt() }
        })

        // Live Stroke Preview Curve
        livePreview = LiveStrokePreviewView(uiContext).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (38 * dp).toInt()
            ).apply { bottomMargin = (8 * dp).toInt() }
        }
        popoverContainer.addView(livePreview)

        // 8 Curated Swatches
        val swatchRow = LinearLayout(uiContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, (2 * dp).toInt(), 0, (8 * dp).toInt())
        }
        swatchViews.clear()
        for (col in palette) {
            val sw = View(uiContext).apply {
                layoutParams = LinearLayout.LayoutParams((22 * dp).toInt(), (22 * dp).toInt()).apply {
                    marginStart = (4 * dp).toInt()
                    marginEnd = (4 * dp).toInt()
                }
                setOnClickListener {
                    canvasView.activeColor = col
                    if (canvasView.activeBrush == BrushType.ERASER) {
                        canvasView.activeBrush = BrushType.PEN
                    }
                    syncToolStates()
                }
            }
            swatchViews.add(sw)
            swatchRow.addView(sw)
        }
        popoverContainer.addView(swatchRow)

        // Continuous Stroke Width Slider
        widthValueLabel = makeSliderValueLabel()
        widthSlider = InkSliderView(uiContext, 1.5f, 32f, canvasView.baseStrokeWidth, canvasView.activeColor) { v ->
            canvasView.baseStrokeWidth = v
            widthValueLabel.text = "${v.roundToInt()}px"
            livePreview.previewWidth = v
            livePreview.invalidate()
        }
        popoverContainer.addView(makeSliderRow("SIZE", widthSlider, widthValueLabel))

        // Continuous Opacity Slider
        opacityValueLabel = makeSliderValueLabel()
        opacitySlider = InkSliderView(uiContext, 0.15f, 1.0f, canvasView.activeOpacity, canvasView.activeColor) { v ->
            canvasView.activeOpacity = v
            opacityValueLabel.text = "${(v * 100f).roundToInt()}%"
            livePreview.previewOpacity = v
            livePreview.invalidate()
        }
        popoverContainer.addView(makeSliderRow("OPACITY", opacitySlider, opacityValueLabel))

        // Studio Utility Strip (Redo, Laser, Hide Eye, Glass Pad, Frosted Blur, Export PNG/SVG, Shot, Clear)
        val utilRow = LinearLayout(uiContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, (4 * dp).toInt(), 0, 0)
        }

        redoChip = IconChipView(uiContext, IconChipView.IconType.REDO, 0xFF94A3B8.toInt(), chipDp = 31f).apply {
            setOnClickListener { canvasView.redo() }
        }
        utilRow.addView(redoChip)

        laserChip = IconChipView(uiContext, IconChipView.IconType.LASER, 0xFFFB7185.toInt(), 0xFFFB7185.toInt(), chipDp = 31f).apply {
            setOnClickListener { selectBrush(BrushType.LASER) }
        }
        utilRow.addView(laserChip)

        eyeChip = IconChipView(uiContext, IconChipView.IconType.EYE_VISIBLE, 0xFFCBD5E1.toInt(), 0xFFFACC15.toInt(), chipDp = 31f).apply {
            setOnClickListener {
                canvasView.inkHidden = !canvasView.inkHidden
                icon = if (canvasView.inkHidden) IconChipView.IconType.EYE_HIDDEN else IconChipView.IconType.EYE_VISIBLE
                isToolActive = canvasView.inkHidden
            }
        }
        utilRow.addView(eyeChip)

        padChip = IconChipView(
            uiContext,
            if (isGlassPad) IconChipView.IconType.GLASS_PAD else IconChipView.IconType.FULL_SCREEN,
            0xFFCBD5E1.toInt(),
            0xFF38BDF8.toInt(),
            chipDp = 31f
        ).apply {
            isToolActive = isGlassPad
            setOnClickListener { toggleGlassPadMode() }
        }
        utilRow.addView(padChip)

        blurChip = IconChipView(uiContext, IconChipView.IconType.FROSTED_BLUR, 0xFFCBD5E1.toInt(), 0xFFA78BFA.toInt(), chipDp = 31f).apply {
            setOnClickListener {
                frostedLevel = (frostedLevel + 1) % 3
                isToolActive = frostedLevel > 0
                updateGlassBackground()
            }
        }
        utilRow.addView(blurChip)

        val pngChip = IconChipView(uiContext, IconChipView.IconType.EXPORT_PNG, 0xFF38BDF8.toInt(), chipDp = 31f).apply {
            setOnClickListener {
                setPopoverVisible(false)
                canvasView.triggerShutterFlash()
                InkExporter.exportTransparentPngAsync(uiContext, canvasView, copyToClipboard = true) { res ->
                    showCaptureHud(res)
                }
            }
            setOnLongClickListener {
                setPopoverVisible(false)
                InkExporter.exportSvgAsync(uiContext, canvasView) { res ->
                    showCaptureHud(res)
                }
                true
            }
        }
        utilRow.addView(pngChip)

        val shotChip = IconChipView(uiContext, IconChipView.IconType.COMPOSITE_SHOT, 0xFF34D399.toInt(), chipDp = 31f).apply {
            setOnClickListener {
                setPopoverVisible(false)
                triggerPrimarySave()
            }
            setOnLongClickListener {
                setPopoverVisible(false)
                InkExporter.exportPdfAsync(uiContext, canvasView) { res ->
                    showCaptureHud(res)
                }
                true
            }
        }
        utilRow.addView(shotChip)

        val clearChip = IconChipView(uiContext, IconChipView.IconType.CLEAR_TRASH, 0xFFFCA5A5.toInt(), chipDp = 31f).apply {
            setOnClickListener { canvasView.clearAll() }
        }
        utilRow.addView(clearChip)

        popoverContainer.addView(utilRow)

        fullDockLayout.addView(row1)
        fullDockLayout.addView(popoverContainer)

        wrapper.addView(fullDockLayout)
        wrapper.addView(miniOrbView)
        return wrapper
    }

    private fun selectBrush(brush: BrushType) {
        canvasView.activeBrush = brush
        // On finger-only devices, tapping a brush while in SCROLL mode immediately switches back to DRAW!
        if (isPassthrough && !stylusSplitCapable) {
            setCanvasTouchable(true)
        }
        syncToolStates()
    }

    private fun toggleGlassPadMode() {
        isGlassPad = !isGlassPad
        // Fix Glass Pad dead-window bug: Glass Pad must ALWAYS be touchable so you can draw, drag, and resize it.
        if (isGlassPad && isPassthrough) {
            isPassthrough = false
        } else if (!isGlassPad && stylusSplitCapable) {
            isPassthrough = true
        }
        val updated = buildCanvasParams(glassPad = isGlassPad, passthrough = isPassthrough)
        canvasParams.width = updated.width
        canvasParams.height = updated.height
        canvasParams.x = updated.x
        canvasParams.y = updated.y
        canvasParams.flags = updated.flags
        wm.updateViewLayout(canvasContainer, canvasParams)
        padChip.icon = if (isGlassPad) IconChipView.IconType.GLASS_PAD else IconChipView.IconType.FULL_SCREEN
        padChip.isToolActive = isGlassPad
        syncModePill()
        updateGlassBackground()
        onPassthroughModeChanged?.invoke(isPassthrough, isGlassPad)
    }

    private fun makeSliderValueLabel(): TextView {
        return TextView(uiContext).apply {
            textSize = 10.5f
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setTextColor(0xFFCBD5E1.toInt())
            layoutParams = LinearLayout.LayoutParams((38 * dp).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT)
        }
    }

    private fun makeSliderRow(label: String, slider: InkSliderView, valueView: TextView): LinearLayout {
        return LinearLayout(uiContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((2 * dp).toInt(), (1 * dp).toInt(), (2 * dp).toInt(), (4 * dp).toInt())
            addView(TextView(uiContext).apply {
                text = label
                textSize = 9.5f
                setTextColor(0xFF94A3B8.toInt())
                layoutParams = LinearLayout.LayoutParams((46 * dp).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT)
            })
            addView(slider, LinearLayout.LayoutParams(0, (26 * dp).toInt(), 1f))
            addView(valueView)
        }
    }

    private fun updateGlassBackground() {
        val blurEnabled = Build.VERSION.SDK_INT >= 31 && wm.isCrossWindowBlurEnabled
        val alphaBg: Int = when (frostedLevel) {
            1 -> if (blurEnabled) 0x59090F1C.toInt() else 0x80090F1C.toInt()
            2 -> if (blurEnabled) 0xBF090F1C.toInt() else 0xD9090F1C.toInt()
            else -> 0x00000000
        }
        glassMoveHandle.visibility = if (isGlassPad) View.VISIBLE else View.GONE
        glassResizeHandle.visibility = if (isGlassPad) View.VISIBLE else View.GONE

        canvasContainer.background = GradientDrawable().apply {
            setColor(alphaBg)
            if (isGlassPad) {
                cornerRadius = 20 * dp
                setStroke((1.8f * dp).toInt(), 0xCC38BDF8.toInt())
            }
        }
        if (Build.VERSION.SDK_INT >= 31) {
            val blurPx = when (frostedLevel) {
                1 -> 24
                2 -> 64
                else -> 0
            }
            canvasParams.flags = rebuildCanvasFlags(
                touchable = !isPassthrough,
                blurActive = blurPx > 0 && blurEnabled
            )
            canvasParams.blurBehindRadius = if (blurEnabled) blurPx else 0
            if (isAttached) wm.updateViewLayout(canvasContainer, canvasParams)
        }
    }

    fun onForegroundAppChanged(pkg: String) {
        currentForegroundPkg = pkg
        if (!appPinEnabled || !isAttached) return
        handler.post {
            switchSheetTo(pkg)
        }
    }

    private fun toggleAppPin() {
        appPinEnabled = !appPinEnabled
        if (::appPinChip.isInitialized) appPinChip.isToolActive = appPinEnabled
        val target = if (appPinEnabled && !currentForegroundPkg.isNullOrBlank()) currentForegroundPkg!! else InkSheetStore.GLOBAL_SHEET
        switchSheetTo(target)
        showStatusBanner(if (appPinEnabled) "App-Pin ON ? ${shortAppName(target)}" else "App-Pin OFF ? Global Sheet")
    }

    private fun switchSheetTo(newKey: String) {
        if (newKey == currentSheetKey) {
            updateAppPinLabel()
            return
        }
        sheets[currentSheetKey] = canvasView.getStrokesSnapshot().toMutableList()
        InkSheetStore.saveSheetsAsync(uiContext, sheets)
        currentSheetKey = newKey
        val nextStrokes = sheets[newKey].orEmpty()
        canvasView.loadSheetStrokes(nextStrokes)
        updateAppPinLabel()
    }

    private fun updateAppPinLabel() {
        if (!::appPinLabel.isInitialized) return
        appPinLabel.text = if (appPinEnabled && currentSheetKey != InkSheetStore.GLOBAL_SHEET) {
            "Pinned to: ${shortAppName(currentSheetKey)} (${canvasView.getStrokesSnapshot().size} strokes)"
        } else {
            "Layer: Global ? auto-saved (${canvasView.getStrokesSnapshot().size} strokes)"
        }
    }

    private fun shortAppName(pkg: String): String {
        if (pkg == InkSheetStore.GLOBAL_SHEET) return "Global"
        return pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() }
    }

    private fun triggerPrimarySave() {
        setPopoverVisible(false)
        if (onCompositeScreenshotRequest != null) {
            onCompositeScreenshotRequest.invoke()
        } else {
            canvasView.triggerShutterFlash()
            InkExporter.exportTransparentPngAsync(uiContext, canvasView, copyToClipboard = true) { res ->
                showCaptureHud(res)
            }
        }
    }

    private fun triggerTightCutout(bg: Bitmap?) {
        canvasView.triggerShutterFlash()
        InkExporter.exportTightCutoutPngAsync(uiContext, canvasView, backgroundBitmap = bg, copyToClipboard = true) { res ->
            showCaptureHud(res)
        }
    }

    private fun showStatusBanner(msg: String) {
        showCaptureHud(ExportResult(ok = true, title = msg, subtitle = "InkGlass v4.0", contentUri = null))
    }

    fun showCaptureHud(result: ExportResult, cutoutBg: Bitmap? = null) {
        handler.post {
            hideCaptureHud()
            lastCutoutBg = cutoutBg
            val card = LinearLayout(uiContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
                background = GradientDrawable().apply {
                    setColor(0xF2070D1A.toInt())
                    cornerRadius = 18 * dp
                    setStroke((1.5f * dp).toInt(), if (result.ok) 0xCC34D399.toInt() else 0xCCF43F5E.toInt())
                }
                elevation = 20 * dp
            }

            result.thumbnail?.let { bmp ->
                val iv = ImageView(uiContext).apply {
                    setImageBitmap(bmp)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    background = GradientDrawable().apply {
                        setColor(0xFF0F172A.toInt())
                        cornerRadius = 8 * dp
                    }
                    clipToOutline = true
                    layoutParams = LinearLayout.LayoutParams((44 * dp).toInt(), (44 * dp).toInt()).apply {
                        marginEnd = (10 * dp).toInt()
                    }
                }
                card.addView(iv)
            }

            val textCol = LinearLayout(uiContext).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (10 * dp).toInt() }
            }
            textCol.addView(TextView(uiContext).apply {
                text = if (result.ok) "? ${result.title}" else "? ${result.title}"
                setTextColor(if (result.ok) 0xFF34D399.toInt() else 0xFFFB7185.toInt())
                textSize = 12.5f
                paint.isFakeBoldText = true
            })
            textCol.addView(TextView(uiContext).apply {
                text = result.subtitle
                setTextColor(0xFFCBD5E1.toInt())
                textSize = 10.5f
                maxLines = 2
            })
            card.addView(textCol)

            fun addHudBtn(label: String, bgHex: Int, fgHex: Int, onClick: () -> Unit) {
                val btn = TextView(uiContext).apply {
                    text = label
                    setTextColor(fgHex)
                    textSize = 11f
                    paint.isFakeBoldText = true
                    setPadding((10 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt(), (6 * dp).toInt())
                    background = GradientDrawable().apply {
                        setColor(bgHex)
                        cornerRadius = 10 * dp
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = (6 * dp).toInt() }
                    setOnClickListener {
                        onClick()
                    }
                }
                card.addView(btn)
            }

            result.contentUri?.let { uri ->
                addHudBtn("SHARE", 0xFF38BDF8.toInt(), 0xFF040812.toInt()) {
                    hideCaptureHud()
                    InkExporter.shareUri(uiContext, uri, result.mimeType)
                }
                addHudBtn("OPEN", 0xFF1E293B.toInt(), 0xFFF8FAFC.toInt()) {
                    hideCaptureHud()
                    InkExporter.openUri(uiContext, uri, result.mimeType)
                }
            }
            if (cutoutBg != null && canvasView.getStrokesSnapshot().isNotEmpty()) {
                addHudBtn("CROP", 0xFF10B981.toInt(), 0xFF040812.toInt()) {
                    val bgToUse = lastCutoutBg
                    lastCutoutBg = null
                    hideCaptureHud()
                    triggerTightCutout(bgToUse)
                }
            }

            card.setOnClickListener { hideCaptureHud() }

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                windowType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = (42 * dp).toInt()
            }

            runCatching {
                wm.addView(card, params)
                captureHudView = card
                handler.removeCallbacks(dismissHudRunnable)
                handler.postDelayed(dismissHudRunnable, if (result.contentUri != null) 5200L else 2600L)
            }
        }
    }

    fun hideCaptureHud() {
        handler.removeCallbacks(dismissHudRunnable)
        captureHudView?.let { v ->
            runCatching { wm.removeViewImmediate(v) }
            captureHudView = null
        }
        lastCutoutBg?.let { bmp ->
            runCatching { if (!bmp.isRecycled) bmp.recycle() }
            lastCutoutBg = null
        }
    }
}
