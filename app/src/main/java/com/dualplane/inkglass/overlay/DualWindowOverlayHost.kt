package com.dualplane.inkglass.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.dualplane.inkglass.export.ExportResult
import com.dualplane.inkglass.export.InkExporter
import com.dualplane.inkglass.ink.BrushType
import com.dualplane.inkglass.ink.InkCanvasView
import com.dualplane.inkglass.ink.InkSheetStore
import com.dualplane.inkglass.ink.InkStroke
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * InkGlass v5.0.0 — Multi-Page Notebook + Drag-Anywhere Liquid-Glass Dock + Instant Hide/Show Eye:
 * - Multi-Page Background Sheets (Prev / Page N/M / Next / + Page) persisted automatically as vectors
 * - Row-1 Eye toggle hides writing instantly + auto-enables scroll passthrough underneath
 * - Drag ANYWHERE on the dock (>10dp) to reposition smoothly without fighting buttons or sliders
 * - Never saves blank transparent PNGs; 1-tap Composite Shot + Long-press All-Pages PDF + Native Capture HUD
 * - Full Studio Popover with Edge Tools (Fountain, Spotlight, Redact, Step Callouts, Fade 2.6s, App-Pin, Cutout)
 */
class DualWindowOverlayHost(
    private val context: Context,
    private val windowType: Int,
    private val stylusSplitCapable: Boolean = false,
    private val onCompositeScreenshotRequest: (() -> Unit)?,
    private val onPassthroughModeChanged: ((passthrough: Boolean, glassPad: Boolean) -> Unit)?,
    private val onCloseRequested: () -> Unit,
    private val onAiCaptureRequest: ((onCaptured: (Bitmap) -> Unit) -> Unit)? = null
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
    private lateinit var fullDockLayout: DraggableDockLayout
    private lateinit var popoverContainer: LinearLayout
    private lateinit var miniOrbView: IconChipView
    private lateinit var edgePeekView: TextView
    private var isDockedEdgePeek = false
    private var savedDockX = 0
    private var savedDockY = 0
    private lateinit var toolbarParams: WindowManager.LayoutParams

    private var isAttached = false
    var isPassthrough = false
        private set
    private var passthroughBeforeHide: Boolean? = null
    var isGlassPad = false
        private set
    private var frostedLevel = 0
    var popoverOpen = false
        private set
    private var isCollapsedToOrb = false

    // Multi-page + App-Pin persistent vector notebook state
    private var appPinEnabled = false
    private var currentScope: String = InkSheetStore.GLOBAL_SHEET
    private var currentForegroundPkg: String? = null
    var currentPageIndex: Int = 0
        private set
    private val scopePageCounts = LinkedHashMap<String, Int>()
    private val sheets: MutableMap<String, MutableList<InkStroke>> = InkSheetStore.loadSheetsSync(context)

    private var captureHudView: LinearLayout? = null
    private var zoomBoxView: ZoomBoxStripView? = null
    private var aiSheetView: AiResultSheetView? = null
    private lateinit var zoomPillBtn: TextView
    private lateinit var aiPillBtn: TextView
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
    private lateinit var cutoutChip: IconChipView
    private lateinit var appPinLabel: TextView
    private lateinit var primarySaveChip: IconChipView
    private lateinit var eraserChip: IconChipView
    private lateinit var lassoChip: IconChipView
    private lateinit var pasteChip: IconChipView
    private lateinit var colorChip: IconChipView
    private lateinit var undoChip: IconChipView
    private lateinit var redoChip: IconChipView
    private lateinit var eyeChip: IconChipView
    private lateinit var padChip: IconChipView
    private lateinit var blurChip: IconChipView

    // Multi-page dock controls
    private lateinit var prevPageBtn: TextView
    private lateinit var pageCounterBtn: TextView
    private lateinit var nextPageBtn: TextView
    private lateinit var newPageBtn: TextView

    private lateinit var livePreview: LiveStrokePreviewView
    private lateinit var widthValueLabel: TextView
    private lateinit var opacityValueLabel: TextView
    private lateinit var widthSlider: InkSliderView
    private lateinit var opacitySlider: InkSliderView

    private val swatchViews = ArrayList<View>()

    init {
        migrateLegacySheetsToPages()
    }

    private fun pageKey(scope: String, idx: Int): String = "${scope}::p${idx}"

    private fun migrateLegacySheetsToPages() {
        val legacyKeys = sheets.keys.filter { !it.contains("::p") }.toList()
        for (k in legacyKeys) {
            val strokes = sheets.remove(k) ?: continue
            val p0 = pageKey(k, 0)
            if (!sheets.containsKey(p0)) {
                sheets[p0] = strokes
            }
        }
        rebuildPageCounts()
    }

    private fun rebuildPageCounts() {
        scopePageCounts.clear()
        for (k in sheets.keys) {
            val sep = k.lastIndexOf("::p")
            if (sep > 0) {
                val scope = k.substring(0, sep)
                val idx = k.substring(sep + 3).toIntOrNull() ?: 0
                val cur = scopePageCounts[scope] ?: 1
                if (idx + 1 > cur) scopePageCounts[scope] = idx + 1
            }
        }
        if ((scopePageCounts[currentScope] ?: 0) < 1) {
            scopePageCounts[currentScope] = 1
        }
    }

    fun getPageCount(): Int = (scopePageCounts[currentScope] ?: 1).coerceAtLeast(1)

    private fun activePageKey(): String = pageKey(currentScope, currentPageIndex)

    private fun saveCurrentPageToMemory() {
        sheets[activePageKey()] = canvasView.getStrokesSnapshot().toMutableList()
    }

    fun addNewPage() {
        saveCurrentPageToMemory()
        InkSheetStore.saveSheetsAsync(uiContext, sheets)
        val count = getPageCount()
        val newIdx = count
        scopePageCounts[currentScope] = count + 1
        currentPageIndex = newIdx
        sheets[activePageKey()] = mutableListOf()
        canvasView.loadSheetStrokes(emptyList())
        if (canvasView.inkHidden) setInkHidden(false)
        syncPageBar()
        showStatusBanner("Page ${currentPageIndex + 1} / ${getPageCount()}", "Previous page saved in background")
    }

    fun switchToPage(targetIdx: Int) {
        val count = getPageCount()
        val clamped = targetIdx.coerceIn(0, count - 1)
        if (clamped == currentPageIndex) return
        saveCurrentPageToMemory()
        InkSheetStore.saveSheetsAsync(uiContext, sheets)
        currentPageIndex = clamped
        canvasView.loadSheetStrokes(sheets[activePageKey()].orEmpty())
        if (canvasView.inkHidden) setInkHidden(false)
        syncPageBar()
    }

    fun prevPage() {
        if (currentPageIndex > 0) switchToPage(currentPageIndex - 1)
    }

    fun nextPage() {
        if (currentPageIndex < getPageCount() - 1) switchToPage(currentPageIndex + 1)
    }

    fun deleteCurrentPage() {
        val count = getPageCount()
        if (count <= 1) {
            canvasView.clearAll()
            saveCurrentPageToMemory()
            InkSheetStore.saveSheetsAsync(uiContext, sheets)
            syncPageBar()
            showStatusBanner("Page 1 cleared", "Undo anytime if needed")
            return
        }
        // Shift subsequent pages down
        for (i in currentPageIndex until count - 1) {
            sheets[pageKey(currentScope, i)] = sheets[pageKey(currentScope, i + 1)] ?: mutableListOf()
        }
        sheets.remove(pageKey(currentScope, count - 1))
        scopePageCounts[currentScope] = count - 1
        currentPageIndex = currentPageIndex.coerceAtMost(count - 2)
        canvasView.loadSheetStrokes(sheets[activePageKey()].orEmpty())
        InkSheetStore.saveSheetsAsync(uiContext, sheets)
        syncPageBar()
        showStatusBanner("Page removed", "Now on Page ${currentPageIndex + 1} / ${getPageCount()}")
    }

    private fun getAllPagesForCurrentScope(): List<List<InkStroke>> {
        saveCurrentPageToMemory()
        val count = getPageCount()
        return (0 until count).map { idx -> sheets[pageKey(currentScope, idx)].orEmpty() }
    }

    private fun syncPageBar() {
        if (!::pageCounterBtn.isInitialized) return
        val count = getPageCount()
        pageCounterBtn.text = "P${currentPageIndex + 1}/$count"
        prevPageBtn.alpha = if (currentPageIndex > 0) 1.0f else 0.32f
        nextPageBtn.alpha = if (currentPageIndex < count - 1) 1.0f else 0.32f
        updateAppPinLabel()
    }

    fun setInkHidden(hidden: Boolean) {
        if (canvasView.inkHidden == hidden) return
        canvasView.inkHidden = hidden
        if (::eyeChip.isInitialized) {
            eyeChip.icon = if (hidden) IconChipView.IconType.EYE_HIDDEN else IconChipView.IconType.EYE_VISIBLE
            eyeChip.isToolActive = hidden
        }
        if (hidden) {
            // Auto-passthrough while writing is hidden so you can read & scroll freely underneath
            passthroughBeforeHide = isPassthrough
            if (!isPassthrough) setCanvasTouchable(false)
            showStatusBanner("Writing hidden", "Tap Eye again to bring Page ${currentPageIndex + 1} back")
        } else {
            val prev = passthroughBeforeHide
            passthroughBeforeHide = null
            if (prev != null && prev != isPassthrough) {
                setCanvasTouchable(!prev)
            }
        }
    }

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
                    (104 * dp).toInt(),
                    (28 * dp).toInt(),
                    Gravity.TOP or Gravity.CENTER_HORIZONTAL
                ).apply { topMargin = (8 * dp).toInt() }
            )
            addView(
                glassResizeHandle,
                FrameLayout.LayoutParams(
                    (40 * dp).toInt(),
                    (40 * dp).toInt(),
                    Gravity.BOTTOM or Gravity.END
                ).apply {
                    marginEnd = (6 * dp).toInt()
                    bottomMargin = (6 * dp).toInt()
                }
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

        // Restore persisted strokes for current page
        sheets[activePageKey()]?.let { if (it.isNotEmpty()) canvasView.loadSheetStrokes(it) }
        canvasView.onStrokesMutated = {
            saveCurrentPageToMemory()
            updateAppPinLabel()
        }
        canvasView.onHistoryChanged = { canUndo, canRedo, _ ->
            undoChip.isToolEnabled = canUndo
            redoChip.isToolEnabled = canRedo
        }
        canvasView.onClipboardChanged = { count ->
            if (::pasteChip.isInitialized) {
                pasteChip.isToolEnabled = count > 0
                pasteChip.isToolActive = count > 0
                pasteChip.invalidate()
            }
        }
        canvasView.onSelectionFeedback = { title, subtitle ->
            showStatusBanner(title, subtitle)
        }
        undoChip.isToolEnabled = false
        redoChip.isToolEnabled = false

        wm.addView(canvasContainer, canvasParams)
        wm.addView(toolbarView, toolbarParams)
        isAttached = true
        syncToolStates()
        syncModePill()
        syncPageBar()
        updateGlassBackground()
        onPassthroughModeChanged?.invoke(isPassthrough, isGlassPad)
    }

    fun detach() {
        if (!isAttached) return
        saveCurrentPageToMemory()
        InkSheetStore.saveSheetsAsync(uiContext, sheets)
        hideCaptureHud()
        hideZoomBox()
        hideAiSheet()
        runCatching { wm.removeViewImmediate(toolbarView) }
        runCatching { wm.removeViewImmediate(canvasContainer) }
        isAttached = false
    }

    fun setPopoverVisible(open: Boolean) {
        popoverOpen = open
        popoverContainer.visibility = if (open) View.VISIBLE else View.GONE
        if (open) {
            updatePreviewAndSliders()
            updateAppPinLabel()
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
        if (::edgePeekView.isInitialized) {
            val accent = if (isPassthrough) modePill.mode.color else canvasView.activeColor
            edgePeekView.background = GradientDrawable().apply {
                setColor(0xE60B0D12.toInt())
                cornerRadius = 10 * dp
                setStroke((1.6f * dp).toInt(), accent)
            }
            edgePeekView.setTextColor(accent)
        }
    }

    fun hideTopBarToEdge(hide: Boolean) {
        isDockedEdgePeek = hide
        isCollapsedToOrb = false
        if (hide && popoverOpen) setPopoverVisible(false)
        val b = wm.currentWindowMetrics.bounds
        if (hide) {
            savedDockX = toolbarParams.x
            savedDockY = toolbarParams.y
            fullDockLayout.visibility = View.GONE
            miniOrbView.visibility = View.GONE
            edgePeekView.visibility = View.VISIBLE
            val peekW = (18 * dp).toInt()
            val snapRight = (toolbarParams.x + fullDockLayout.width / 2) >= b.width() / 2
            toolbarParams.x = if (snapRight) (b.width() - peekW).coerceAtLeast(0) else 0
            toolbarParams.y = toolbarParams.y.coerceIn((64 * dp).toInt(), (b.height() - (120 * dp).toInt()).coerceAtLeast((64 * dp).toInt()))
        } else {
            edgePeekView.visibility = View.GONE
            miniOrbView.visibility = View.GONE
            fullDockLayout.visibility = View.VISIBLE
            val maxX = (b.width() - (348 * dp).toInt()).coerceAtLeast(0)
            toolbarParams.x = savedDockX.coerceIn((8 * dp).toInt(), maxX)
            toolbarParams.y = savedDockY.coerceIn((24 * dp).toInt(), (b.height() - (120 * dp).toInt()).coerceAtLeast((24 * dp).toInt()))
        }
        if (isAttached) wm.updateViewLayout(toolbarView, toolbarParams)
    }

    fun toggleCollapseToOrb(collapse: Boolean) {
        isDockedEdgePeek = false
        isCollapsedToOrb = collapse
        if (collapse && popoverOpen) setPopoverVisible(false)
        edgePeekView.visibility = View.GONE
        fullDockLayout.visibility = if (collapse) View.GONE else View.VISIBLE
        miniOrbView.visibility = if (collapse) View.VISIBLE else View.GONE
        val b = wm.currentWindowMetrics.bounds
        if (collapse) {
            savedDockX = toolbarParams.x
            savedDockY = toolbarParams.y
            val orbPx = (46 * dp).toInt()
            toolbarParams.x = if (toolbarParams.x < b.width() / 2) {
                (8 * dp).toInt()
            } else {
                (b.width() - orbPx - (8 * dp).toInt()).coerceAtLeast(0)
            }
        } else {
            val maxX = (b.width() - (348 * dp).toInt()).coerceAtLeast(0)
            toolbarParams.x = savedDockX.coerceIn((8 * dp).toInt(), maxX)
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
        spotlightChip.isToolActive = (b == BrushType.SPOTLIGHT)
        redactChip.isToolActive = (b == BrushType.REDACT)
        calloutChip.isToolActive = (b == BrushType.CALLOUT)
        eraserChip.isToolActive = (b == BrushType.ERASER)
        if (::lassoChip.isInitialized) lassoChip.isToolActive = (b == BrushType.LASSO)
        if (::pasteChip.isInitialized) {
            val hasClip = canvasView.hasClipboardStrokes()
            pasteChip.isToolEnabled = hasClip
            pasteChip.isToolActive = hasClip
        }
        fadeChip.isToolActive = canvasView.vanishingInkEnabled
        appPinChip.isToolActive = appPinEnabled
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
            text = "\u2261 MOVE PAD"
            textSize = 9.5f
            gravity = Gravity.CENTER
            visibility = View.GONE
            setTextColor(0xFFE2E8F0.toInt())
            background = GradientDrawable().apply {
                setColor(ObsidianGlass.BG_GLASS_PANEL)
                cornerRadius = 14 * dp
                setStroke((1f * dp).toInt(), ObsidianGlass.BORDER_SUBTLE)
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
            text = "\u2922"
            textSize = 14f
            gravity = Gravity.CENTER
            visibility = View.GONE
            setTextColor(0xFF38BDF8.toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(ObsidianGlass.BG_GLASS_PANEL)
                setStroke((1f * dp).toInt(), ObsidianGlass.BORDER_SUBTLE)
            }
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
            x = (10 * dp).toInt()
            y = (76 * dp).toInt()
            if (blurOk && Build.VERSION.SDK_INT >= 31) {
                blurBehindRadius = 28
            }
        }
    }

    private fun moveToolbarBy(startX: Int, startY: Int, dx: Int, dy: Int) {
        val b = wm.currentWindowMetrics.bounds
        val maxX = (b.width() - toolbarView.width).coerceAtLeast(0)
        val maxY = (b.height() - toolbarView.height).coerceAtLeast(0)
        toolbarParams.x = (startX + dx).coerceIn(0, maxX)
        toolbarParams.y = (startY + dy).coerceIn(0, maxY)
        if (isAttached) wm.updateViewLayout(toolbarView, toolbarParams)
    }

    /**
     * Drag-anywhere container: dragging > 10dp anywhere on the dock (outside continuous sliders)
     * smoothly repositions the floating dock without needing to hunt for a tiny grip handle.
     */
    private inner class DraggableDockLayout(ctx: Context) : LinearLayout(ctx) {
        private var downRawX = 0f
        private var downRawY = 0f
        private var startX = 0
        private var startY = 0
        private var dragging = false
        private val slopPx = 10f * dp

        private fun isTouchInsideSliders(rawX: Float, rawY: Float): Boolean {
            if (!popoverOpen) return false
            val loc = IntArray(2)
            for (slider in listOf(widthSlider, opacitySlider)) {
                slider.getLocationOnScreen(loc)
                if (rawX >= loc[0] && rawX <= loc[0] + slider.width &&
                    rawY >= loc[1] - 8 * dp && rawY <= loc[1] + slider.height + 8 * dp
                ) {
                    return true
                }
            }
            return false
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    startX = toolbarParams.x
                    startY = toolbarParams.y
                    dragging = false
                    return false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (isTouchInsideSliders(downRawX, downRawY)) return false
                    val dist = hypot((ev.rawX - downRawX).toDouble(), (ev.rawY - downRawY).toDouble())
                    if (dist > slopPx) {
                        dragging = true
                        return true
                    }
                    return false
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragging = false
                    return false
                }
            }
            return super.onInterceptTouchEvent(ev)
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    startX = toolbarParams.x
                    startY = toolbarParams.y
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    moveToolbarBy(startX, startY, (ev.rawX - downRawX).toInt(), (ev.rawY - downRawY).toInt())
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragging = false
                    return true
                }
            }
            return super.onTouchEvent(ev)
        }
    }

    private fun attachOrbDragListener(
        handle: View,
        onTap: () -> Unit,
        onLongPress: () -> Unit
    ) {
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
        var moved = false; var longFired = false
        val lpRunnable = Runnable {
            if (!moved) {
                longFired = true
                handle.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                onLongPress()
            }
        }
        handle.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX; downY = ev.rawY
                    startX = toolbarParams.x; startY = toolbarParams.y
                    moved = false; longFired = false
                    handler.postDelayed(lpRunnable, 420L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - downX).toInt()
                    val dy = (ev.rawY - downY).toInt()
                    if (abs(dx) > 8 || abs(dy) > 8) {
                        moved = true
                        handler.removeCallbacks(lpRunnable)
                    }
                    moveToolbarBy(startX, startY, dx, dy)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(lpRunnable)
                    if (!moved && !longFired) onTap()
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

    private fun makeMiniPillBtn(
        label: String,
        textColorHex: Int,
        bgColorHex: Int,
        strokeColorHex: Int = 0x3394A3B8,
        onClick: () -> Unit
    ): TextView {
        return TextView(uiContext).apply {
            text = label
            textSize = 10.5f
            paint.isFakeBoldText = true
            gravity = Gravity.CENTER
            setTextColor(textColorHex)
            setPadding((7 * dp).toInt(), (3 * dp).toInt(), (7 * dp).toInt(), (3 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(bgColorHex)
                cornerRadius = 10 * dp
                setStroke((1 * dp).toInt(), strokeColorHex)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                (24 * dp).toInt()
            ).apply {
                marginStart = (2 * dp).toInt()
                marginEnd = (2 * dp).toInt()
            }
            setOnClickListener { onClick() }
        }
    }

    private fun buildToolbar(): FrameLayout {
        val wrapper = FrameLayout(uiContext)
        val screenWidthDp = wm.currentWindowMetrics.bounds.width() / dp
        val chipSizeDp = if (screenWidthDp < 420f) 24.5f else 29f

        // 1. Magnetic Edge-Snap Mini-Orb (tap to expand, long-press to toggle DRAW / SCROLL)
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
                setColor(ObsidianGlass.BG_GLASS_DOCK)
                setStroke((1.1f * dp).toInt(), ObsidianGlass.BORDER_SPECULAR)
            }
            elevation = 14 * dp
            layoutParams = FrameLayout.LayoutParams((46 * dp).toInt(), (46 * dp).toInt())
        }
        attachOrbDragListener(
            handle = miniOrbView,
            onTap = { toggleCollapseToOrb(false) },
            onLongPress = { setCanvasTouchable(isPassthrough) }
        )

        // 1b. Whisper-Thin Edge Peek Tab (1-tap hides entire top bar cleanly to screen edge!)
        // Tap = restore top bar | Long-press = toggle DRAW <-> SCROLL without opening bar | Drag = slide along edge
        edgePeekView = TextView(uiContext).apply {
            text = "\u22EE"
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(ObsidianGlass.TEXT_SECONDARY)
            visibility = View.GONE
            background = GradientDrawable().apply {
                setColor(ObsidianGlass.BG_GLASS_DOCK)
                cornerRadius = 12 * dp
                setStroke((1f * dp).toInt(), ObsidianGlass.BORDER_SPECULAR)
            }
            elevation = 14 * dp
            layoutParams = FrameLayout.LayoutParams((18 * dp).toInt(), (72 * dp).toInt())
        }
        attachOrbDragListener(
            handle = edgePeekView,
            onTap = { hideTopBarToEdge(false) },
            onLongPress = {
                setCanvasTouchable(isPassthrough)
                showStatusBanner(
                    if (isPassthrough) "Mode: ${modePill.mode.label}" else "Mode: DRAW",
                    "Tap edge handle to restore top bar"
                )
            }
        )

        // 2. Drag-Anywhere Studio-Lit Obsidian Glass Dock (v9.0.0)
        fullDockLayout = DraggableDockLayout(uiContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((7 * dp).toInt(), (6 * dp).toInt(), (7 * dp).toInt(), (6 * dp).toInt())
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xF5141923.toInt(), 0xF50A0D13.toInt())
            ).apply {
                cornerRadius = 22 * dp
                setStroke((1f * dp).toInt(), ObsidianGlass.BORDER_SPECULAR)
            }
            elevation = 18 * dp
        }

        // ROW 1: Mode Pill + Core Brushes + Color + Undo + EYE (Hide Writing!) + SAVE + Orb + Close
        val row1 = LinearLayout(uiContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        modePill = ScrollDrawPillView(uiContext).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = (2 * dp).toInt()
            }
            setOnClickListener { setCanvasTouchable(isPassthrough) }
        }
        row1.addView(modePill)

        val restTint = 0xFFD1D5DB.toInt()
        val mutedTint = 0xFF94A3B8.toInt()

        penChip = IconChipView(uiContext, IconChipView.IconType.PEN, restTint, 0xFF38BDF8.toInt(), chipDp = chipSizeDp).apply {
            setOnClickListener { selectBrush(BrushType.PEN) }
        }
        row1.addView(penChip)

        hiChip = IconChipView(uiContext, IconChipView.IconType.HIGHLIGHTER, restTint, 0xFFFACC15.toInt(), chipDp = chipSizeDp).apply {
            setOnClickListener { selectBrush(BrushType.HIGHLIGHTER) }
        }
        row1.addView(hiChip)

        arrowChip = IconChipView(uiContext, IconChipView.IconType.ARROW, restTint, 0xFF38BDF8.toInt(), chipDp = chipSizeDp).apply {
            setOnClickListener { selectBrush(BrushType.ARROW) }
        }
        row1.addView(arrowChip)

        eraserChip = IconChipView(uiContext, IconChipView.IconType.ERASER, restTint, 0xFFFB7185.toInt(), chipDp = chipSizeDp).apply {
            setOnClickListener { selectBrush(BrushType.ERASER) }
        }
        row1.addView(eraserChip)

        lassoChip = IconChipView(uiContext, IconChipView.IconType.LASSO, restTint, 0xFFA78BFA.toInt(), chipDp = chipSizeDp).apply {
            setOnClickListener { selectBrush(BrushType.LASSO) }
        }
        row1.addView(lassoChip)

        pasteChip = IconChipView(uiContext, IconChipView.IconType.PASTE, restTint, 0xFF34D399.toInt(), chipDp = chipSizeDp).apply {
            isToolEnabled = canvasView.hasClipboardStrokes()
            setOnClickListener {
                if (canvasView.inkHidden) setInkHidden(false)
                if (isPassthrough && !stylusSplitCapable) setCanvasTouchable(true)
                if (canvasView.pasteClipboardStrokes()) {
                    syncToolStates()
                } else {
                    showStatusBanner("Clipboard empty", "Circle strokes with Lasso, then tap COPY")
                }
            }
        }
        row1.addView(pasteChip)

        colorChip = IconChipView(uiContext, IconChipView.IconType.COLOR_DOT, canvasView.activeColor, chipDp = chipSizeDp).apply {
            setOnClickListener { setPopoverVisible(!popoverOpen) }
        }
        row1.addView(colorChip)

        // Promoted EYE (Hide/Show Writing) directly onto Row 1 ? monochrome at rest
        eyeChip = IconChipView(uiContext, IconChipView.IconType.EYE_VISIBLE, restTint, 0xFFFACC15.toInt(), chipDp = chipSizeDp).apply {
            setOnClickListener { setInkHidden(!canvasView.inkHidden) }
        }
        row1.addView(eyeChip)

        // Promoted 1-Tap SAVE (Tap = Composite Shot, Long-press = Export All Pages PDF)
        primarySaveChip = IconChipView(uiContext, IconChipView.IconType.COMPOSITE_SHOT, restTint, 0xFF34D399.toInt(), chipDp = chipSizeDp).apply {
            setOnClickListener { triggerPrimarySave() }
            setOnLongClickListener {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                triggerExportAllPagesPdf()
                true
            }
        }
        row1.addView(primarySaveChip)

        val orbBtn = IconChipView(uiContext, IconChipView.IconType.COLLAPSE_ORB, mutedTint, 0xFF38BDF8.toInt(), chipDp = chipSizeDp - 1f).apply {
            setOnClickListener { hideTopBarToEdge(true) }
            setOnLongClickListener {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                toggleCollapseToOrb(true)
                true
            }
        }
        row1.addView(orbBtn)

        val closeBtn = IconChipView(uiContext, IconChipView.IconType.CLOSE_X, mutedTint, 0xFFFB7185.toInt(), chipDp = chipSizeDp - 1f).apply {
            setOnClickListener { onCloseRequested() }
        }
        row1.addView(closeBtn)

        // ROW 2: Slim Multi-Page Notebook Strip (Prev / Page N/M / Next / + Page | Redo | Clear | Drag)
        val row2 = LinearLayout(uiContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((2 * dp).toInt(), (4 * dp).toInt(), (2 * dp).toInt(), 0)
        }

        prevPageBtn = makeMiniPillBtn("\u2039", restTint, ObsidianGlass.BG_SURFACE, ObsidianGlass.BORDER_SUBTLE) { prevPage() }
        pageCounterBtn = makeMiniPillBtn("1/1", ObsidianGlass.TEXT_PRIMARY, ObsidianGlass.BG_SURFACE, ObsidianGlass.BORDER_SUBTLE) {
            setPopoverVisible(!popoverOpen)
        }
        nextPageBtn = makeMiniPillBtn("\u203A", restTint, ObsidianGlass.BG_SURFACE, ObsidianGlass.BORDER_SUBTLE) { nextPage() }
        newPageBtn = makeMiniPillBtn("+ Page", 0xFF34D399.toInt(), 0x1F34D399.toInt(), 0x4D34D399.toInt()) {
            addNewPage()
        }

        row2.addView(prevPageBtn)
        row2.addView(pageCounterBtn)
        row2.addView(nextPageBtn)
        row2.addView(newPageBtn)

        zoomPillBtn = makeMiniPillBtn("Zoom", restTint, ObsidianGlass.BG_SURFACE, ObsidianGlass.BORDER_SUBTLE) {
            toggleZoomBox()
        }
        aiPillBtn = makeMiniPillBtn("\u2726 AI", 0xFFE0E7FF.toInt(), 0x296366F1.toInt(), 0x66818CF8.toInt()) {
            launchCircleToSolveAi()
        }
        row2.addView(zoomPillBtn)
        row2.addView(aiPillBtn)

        // Flexible spacer
        row2.addView(View(uiContext).apply {
            layoutParams = LinearLayout.LayoutParams((8 * dp).toInt(), 1)
        })

        undoChip = IconChipView(uiContext, IconChipView.IconType.UNDO, restTint, chipDp = 24f).apply {
            setOnClickListener { canvasView.undo() }
        }
        row2.addView(undoChip)

        redoChip = IconChipView(uiContext, IconChipView.IconType.REDO, mutedTint, chipDp = 24f).apply {
            setOnClickListener { canvasView.redo() }
        }
        row2.addView(redoChip)

        val clearChip = IconChipView(uiContext, IconChipView.IconType.CLEAR_TRASH, mutedTint, 0xFFFB7185.toInt(), chipDp = 24f).apply {
            setOnClickListener { canvasView.clearAll() }
        }
        row2.addView(clearChip)

        val hideBarBtn = makeMiniPillBtn("Hide", mutedTint, ObsidianGlass.BG_SURFACE, ObsidianGlass.BORDER_SUBTLE) {
            hideTopBarToEdge(true)
        }
        row2.addView(hideBarBtn)

        val dragHint = TextView(uiContext).apply {
            text = "\u2261"
            textSize = 13f
            setTextColor(0xFF64748B.toInt())
            setPadding((4 * dp).toInt(), 0, (2 * dp).toInt(), 0)
        }
        row2.addView(dragHint)

        // 3. On-Demand Style & Edge Studio Popover
        popoverContainer = LinearLayout(uiContext).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding((4 * dp).toInt(), (6 * dp).toInt(), (4 * dp).toInt(), (2 * dp).toInt())
        }

        popoverContainer.addView(View(uiContext).apply {
            setBackgroundColor(0x2A94A3B8)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (1 * dp).toInt()
            ).apply { bottomMargin = (8 * dp).toInt() }
        })

        livePreview = LiveStrokePreviewView(uiContext).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (34 * dp).toInt()
            ).apply { bottomMargin = (6 * dp).toInt() }
        }
        popoverContainer.addView(livePreview)

        // 8 Curated Swatches
        val swatchRow = LinearLayout(uiContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, (2 * dp).toInt(), 0, (6 * dp).toInt())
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

        // Continuous Sliders
        widthValueLabel = makeSliderValueLabel()
        widthSlider = InkSliderView(uiContext, 1.5f, 32f, canvasView.baseStrokeWidth, canvasView.activeColor) { v ->
            canvasView.baseStrokeWidth = v
            widthValueLabel.text = "${v.roundToInt()}px"
            livePreview.previewWidth = v
            livePreview.invalidate()
        }
        popoverContainer.addView(makeSliderRow("SIZE", widthSlider, widthValueLabel))

        opacityValueLabel = makeSliderValueLabel()
        opacitySlider = InkSliderView(uiContext, 0.15f, 1.0f, canvasView.activeOpacity, canvasView.activeColor) { v ->
            canvasView.activeOpacity = v
            opacityValueLabel.text = "${(v * 100f).roundToInt()}%"
            livePreview.previewOpacity = v
            livePreview.invalidate()
        }
        popoverContainer.addView(makeSliderRow("OPACITY", opacitySlider, opacityValueLabel))

        // Edge Tools Row (Fountain, Laser, Spotlight, Redact, Step Callout, Fade 2.6s, App-Pin, Cutout)
        val edgeRow = LinearLayout(uiContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, (4 * dp).toInt(), 0, (2 * dp).toInt())
        }

        fountainChip = IconChipView(uiContext, IconChipView.IconType.FOUNTAIN, 0xFFE2E8F0.toInt(), 0xFF38BDF8.toInt(), chipDp = 27f).apply {
            setOnClickListener { selectBrush(BrushType.FOUNTAIN); setPopoverVisible(false) }
        }
        laserChip = IconChipView(uiContext, IconChipView.IconType.LASER, 0xFFFB7185.toInt(), 0xFFFB7185.toInt(), chipDp = 27f).apply {
            setOnClickListener { selectBrush(BrushType.LASER); setPopoverVisible(false) }
        }
        spotlightChip = IconChipView(uiContext, IconChipView.IconType.SPOTLIGHT, 0xFF38BDF8.toInt(), 0xFF38BDF8.toInt(), chipDp = 27f).apply {
            setOnClickListener { selectBrush(BrushType.SPOTLIGHT); setPopoverVisible(false) }
        }
        redactChip = IconChipView(uiContext, IconChipView.IconType.REDACT, 0xFFF43F5E.toInt(), 0xFFF43F5E.toInt(), chipDp = 27f).apply {
            setOnClickListener { selectBrush(BrushType.REDACT); setPopoverVisible(false) }
        }
        calloutChip = IconChipView(uiContext, IconChipView.IconType.CALLOUT, 0xFFA78BFA.toInt(), 0xFFA78BFA.toInt(), chipDp = 27f).apply {
            setOnClickListener { selectBrush(BrushType.CALLOUT); setPopoverVisible(false) }
        }
        fadeChip = IconChipView(uiContext, IconChipView.IconType.FADE_INK, 0xFFFACC15.toInt(), 0xFFFACC15.toInt(), chipDp = 27f).apply {
            setOnClickListener {
                canvasView.vanishingInkEnabled = !canvasView.vanishingInkEnabled
                isToolActive = canvasView.vanishingInkEnabled
                showStatusBanner(
                    if (canvasView.vanishingInkEnabled) "Vanishing Ink ON" else "Vanishing Ink OFF",
                    if (canvasView.vanishingInkEnabled) "Strokes dissolve after 2.6s" else "Strokes stay on page"
                )
            }
        }
        appPinChip = IconChipView(uiContext, IconChipView.IconType.APP_PIN, 0xFF34D399.toInt(), 0xFF34D399.toInt(), chipDp = 27f).apply {
            setOnClickListener { toggleAppPin() }
        }
        cutoutChip = IconChipView(uiContext, IconChipView.IconType.CUTOUT_CROP, 0xFF38BDF8.toInt(), 0xFF38BDF8.toInt(), chipDp = 27f).apply {
            setOnClickListener {
                setPopoverVisible(false)
                triggerTightCutout(null)
            }
        }

        edgeRow.addView(fountainChip)
        edgeRow.addView(laserChip)
        edgeRow.addView(spotlightChip)
        edgeRow.addView(redactChip)
        edgeRow.addView(calloutChip)
        edgeRow.addView(fadeChip)
        edgeRow.addView(appPinChip)
        edgeRow.addView(cutoutChip)
        popoverContainer.addView(edgeRow)

        // Utility & Notebook Actions Row (Glass Pad, Blur, Ink PNG, Export All PDF, Del Page)
        val utilRow = LinearLayout(uiContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, (4 * dp).toInt(), 0, (2 * dp).toInt())
        }

        padChip = IconChipView(
            uiContext,
            if (isGlassPad) IconChipView.IconType.GLASS_PAD else IconChipView.IconType.FULL_SCREEN,
            0xFFCBD5E1.toInt(),
            0xFF38BDF8.toInt(),
            chipDp = 27f
        ).apply {
            isToolActive = isGlassPad
            setOnClickListener { toggleGlassPadMode() }
        }
        utilRow.addView(padChip)

        blurChip = IconChipView(uiContext, IconChipView.IconType.FROSTED_BLUR, 0xFFCBD5E1.toInt(), 0xFFA78BFA.toInt(), chipDp = 27f).apply {
            setOnClickListener {
                frostedLevel = (frostedLevel + 1) % 3
                isToolActive = frostedLevel > 0
                updateGlassBackground()
            }
        }
        utilRow.addView(blurChip)

        val pngChip = IconChipView(uiContext, IconChipView.IconType.EXPORT_PNG, 0xFF38BDF8.toInt(), chipDp = 27f).apply {
            setOnClickListener {
                setPopoverVisible(false)
                if (canvasView.getStrokesSnapshot().isEmpty()) {
                    showCaptureHud(ExportResult(false, "Page is blank", "Write something before saving ink PNG"))
                } else {
                    canvasView.triggerShutterFlash()
                    InkExporter.exportTransparentPngAsync(uiContext, canvasView, copyToClipboard = true) { res ->
                        showCaptureHud(res)
                    }
                }
            }
            setOnLongClickListener {
                setPopoverVisible(false)
                InkExporter.exportSvgAsync(uiContext, canvasView) { res -> showCaptureHud(res) }
                true
            }
        }
        utilRow.addView(pngChip)

        val pdfAllBtn = makeMiniPillBtn("PDF ALL", 0xFF040812.toInt(), 0xFF38BDF8.toInt(), 0xFF38BDF8.toInt()) {
            setPopoverVisible(false)
            triggerExportAllPagesPdf()
        }
        utilRow.addView(pdfAllBtn)

        val delPageBtn = makeMiniPillBtn("DEL PAGE", 0xFFFCA5A5.toInt(), 0xFF1E293B.toInt(), 0x55FB7185.toInt()) {
            deleteCurrentPage()
        }
        utilRow.addView(delPageBtn)

        popoverContainer.addView(utilRow)

        // Status / Layer Footer
        appPinLabel = TextView(uiContext).apply {
            textSize = 9.5f
            gravity = Gravity.CENTER
            setTextColor(0xFF94A3B8.toInt())
            setPadding(0, (4 * dp).toInt(), 0, (1 * dp).toInt())
        }
        popoverContainer.addView(appPinLabel)

        fullDockLayout.addView(row1)
        fullDockLayout.addView(row2)
        fullDockLayout.addView(popoverContainer)

        wrapper.addView(fullDockLayout)
        wrapper.addView(miniOrbView)
        wrapper.addView(edgePeekView)
        return wrapper
    }

    private fun selectBrush(brush: BrushType) {
        if (brush != BrushType.LASSO) canvasView.clearSelection()
        canvasView.activeBrush = brush
        if (canvasView.inkHidden) setInkHidden(false)
        if (isPassthrough && !stylusSplitCapable) {
            setCanvasTouchable(true)
        }
        syncToolStates()
    }

    private fun toggleGlassPadMode() {
        isGlassPad = !isGlassPad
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
            addView(slider, LinearLayout.LayoutParams(0, (24 * dp).toInt(), 1f))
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
                setStroke((1.1f * dp).toInt(), ObsidianGlass.BORDER_SPECULAR)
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
        handler.post { switchScopeTo(pkg) }
    }

    private fun toggleAppPin() {
        appPinEnabled = !appPinEnabled
        appPinChip.isToolActive = appPinEnabled
        val target = if (appPinEnabled && !currentForegroundPkg.isNullOrBlank()) currentForegroundPkg!! else InkSheetStore.GLOBAL_SHEET
        switchScopeTo(target)
        showStatusBanner(
            if (appPinEnabled) "App-Pin ON \u2022 ${shortAppName(target)}" else "App-Pin OFF \u2022 Global Notebook",
            "Separate multi-page deck per app"
        )
    }

    private fun switchScopeTo(newScope: String) {
        if (newScope == currentScope) {
            syncPageBar()
            return
        }
        saveCurrentPageToMemory()
        InkSheetStore.saveSheetsAsync(uiContext, sheets)
        currentScope = newScope
        if ((scopePageCounts[currentScope] ?: 0) < 1) scopePageCounts[currentScope] = 1
        currentPageIndex = 0
        canvasView.loadSheetStrokes(sheets[activePageKey()].orEmpty())
        syncPageBar()
    }

    private fun updateAppPinLabel() {
        if (!::appPinLabel.isInitialized) return
        val strokeCount = canvasView.getStrokesSnapshot().size
        val scopeLabel = if (appPinEnabled && currentScope != InkSheetStore.GLOBAL_SHEET) {
            "Pinned: ${shortAppName(currentScope)}"
        } else {
            "Notebook: Global"
        }
        appPinLabel.text = "$scopeLabel \u2022 Page ${currentPageIndex + 1}/${getPageCount()} ($strokeCount strokes) \u2022 Auto-saved"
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
            if (canvasView.getStrokesSnapshot().isEmpty()) {
                showCaptureHud(ExportResult(false, "Nothing to save", "Write on the page first (or enable Accessibility for full screen shots)"))
                return
            }
            canvasView.triggerShutterFlash()
            InkExporter.exportTransparentPngAsync(uiContext, canvasView, copyToClipboard = true) { res ->
                showCaptureHud(res)
            }
        }
    }

    private fun triggerExportAllPagesPdf() {
        val pages = getAllPagesForCurrentScope()
        if (pages.all { it.isEmpty() }) {
            showCaptureHud(ExportResult(false, "All pages are blank", "Write on at least one page first"))
            return
        }
        canvasView.triggerShutterFlash()
        InkExporter.exportAllPagesPdfAsync(uiContext, canvasView, pages) { res ->
            showCaptureHud(res)
        }
    }

    private fun triggerTightCutout(bg: Bitmap?) {
        if (canvasView.getStrokesSnapshot().isEmpty()) {
            showCaptureHud(ExportResult(false, "Page is blank", "Draw something first to crop a cutout"))
            return
        }
        canvasView.triggerShutterFlash()
        InkExporter.exportTightCutoutPngAsync(uiContext, canvasView, backgroundBitmap = bg, copyToClipboard = true) { res ->
            showCaptureHud(res)
        }
    }

    private fun showStatusBanner(title: String, subtitle: String = "InkGlass v5.0") {
        showCaptureHud(ExportResult(ok = true, title = title, subtitle = subtitle, contentUri = null))
    }

    fun showCaptureHud(result: ExportResult, cutoutBg: Bitmap? = null) {
        handler.post {
            hideCaptureHud()
            lastCutoutBg = cutoutBg
            val card = LinearLayout(uiContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((12 * dp).toInt(), (9 * dp).toInt(), (12 * dp).toInt(), (9 * dp).toInt())
                background = GradientDrawable().apply {
                    setColor(0xF5070D1A.toInt())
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
                    layoutParams = LinearLayout.LayoutParams((42 * dp).toInt(), (42 * dp).toInt()).apply {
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
                val prefix = if (result.ok) "\u2713" else "\u2715"
                text = "$prefix ${result.title}"
                setTextColor(if (result.ok) 0xFF34D399.toInt() else 0xFFFB7185.toInt())
                textSize = 12f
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
                    textSize = 10.5f
                    paint.isFakeBoldText = true
                    setPadding((9 * dp).toInt(), (6 * dp).toInt(), (9 * dp).toInt(), (6 * dp).toInt())
                    background = GradientDrawable().apply {
                        setColor(bgHex)
                        cornerRadius = 10 * dp
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = (6 * dp).toInt() }
                    setOnClickListener { onClick() }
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
                handler.postDelayed(dismissHudRunnable, if (result.contentUri != null) 5000L else 2400L)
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

    // --- InkGlass v6.0.0: Mobile STEM Zoom-Box + Free-Tier Circle-to-Solve AI ---

    fun toggleZoomBox() {
        if (zoomBoxView != null) {
            hideZoomBox()
            return
        }
        if (isPassthrough) setCanvasTouchable(true)
        if (canvasView.inkHidden) setInkHidden(false)
        val zb = ZoomBoxStripView(
            context = uiContext,
            canvasView = canvasView,
            onTargetChanged = { rect -> canvasView.zoomTargetRect = rect },
            onClose = { hideZoomBox() }
        )
        val b = wm.currentWindowMetrics.bounds
        zb.initializeForCanvas(b.width(), b.height())
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        }
        runCatching {
            wm.addView(zb, lp)
            zoomBoxView = zb
        }
    }

    fun hideZoomBox() {
        canvasView.zoomTargetRect = null
        zoomBoxView?.let { v ->
            runCatching { wm.removeViewImmediate(v) }
            zoomBoxView = null
        }
    }

    fun renderInkOnlyBitmap(): Bitmap {
        val w = canvasView.width.coerceAtLeast(720)
        val h = canvasView.height.coerceAtLeast(1280)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(0xFF0B1220.toInt())
        canvasView.renderStrokesToCanvas(c, canvasView.getStrokesSnapshot())
        return bmp
    }

    fun launchCircleToSolveAi() {
        val existing = aiSheetView
        if (existing != null) {
            if (existing.getCurrentState() == AiResultSheetView.SheetState.MINIMIZED) {
                existing.setState(AiResultSheetView.SheetState.FULL)
            } else {
                hideAiSheet()
            }
            return
        }
        setPopoverVisible(false)
        val showSheet: (Bitmap) -> Unit = { bmp ->
            val b = wm.currentWindowMetrics.bounds
            val fullW = (b.width() * 0.94f).toInt().coerceAtMost((560 * dp).toInt())
            val lp = WindowManager.LayoutParams(
                fullW,
                WindowManager.LayoutParams.WRAP_CONTENT,
                windowType,
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = ((b.width() - fullW) / 2).coerceAtLeast(0)
                y = (b.height() * 0.14f).toInt().coerceIn((42 * dp).toInt(), (b.height() - (340 * dp).toInt()).coerceAtLeast((42 * dp).toInt()))
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
            }
            var savedFullX = lp.x
            var savedFullY = lp.y
            var savedOrbX = (b.width() - (62 * dp).toInt()).coerceAtLeast(0)
            var savedOrbY = (b.height() / 3).coerceAtLeast((80 * dp).toInt())
            var currentState = AiResultSheetView.SheetState.FULL

            lateinit var sheet: AiResultSheetView
            sheet = AiResultSheetView(
                context = uiContext,
                capturedBitmap = bmp,
                onClose = { hideAiSheet() },
                onRecapture = { deliverFresh ->
                    sheet.visibility = View.INVISIBLE
                    sheet.postDelayed({
                        val capNow = onAiCaptureRequest
                        if (capNow != null) {
                            capNow.invoke { freshBmp ->
                                sheet.visibility = View.VISIBLE
                                deliverFresh(freshBmp)
                            }
                        } else {
                            sheet.visibility = View.VISIBLE
                            deliverFresh(renderInkOnlyBitmap())
                        }
                    }, 70L)
                },
                onStateChange = { newState ->
                    val boundsNow = wm.currentWindowMetrics.bounds
                    if (currentState == AiResultSheetView.SheetState.FULL) {
                        savedFullX = lp.x
                        savedFullY = lp.y
                    } else if (currentState == AiResultSheetView.SheetState.MINIMIZED) {
                        savedOrbX = lp.x
                        savedOrbY = lp.y
                    }
                    currentState = newState
                    when (newState) {
                        AiResultSheetView.SheetState.MINIMIZED -> {
                            lp.width = WindowManager.LayoutParams.WRAP_CONTENT
                            lp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            lp.x = savedOrbX.coerceIn(0, (boundsNow.width() - (52 * dp).toInt()).coerceAtLeast(0))
                            lp.y = savedOrbY.coerceIn((32 * dp).toInt(), (boundsNow.height() - (80 * dp).toInt()).coerceAtLeast((32 * dp).toInt()))
                        }
                        AiResultSheetView.SheetState.PINNED -> {
                            val pinW = (275 * dp).toInt().coerceAtMost((boundsNow.width() * 0.72f).toInt())
                            lp.width = pinW
                            lp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            lp.x = (boundsNow.width() - pinW - (14 * dp).toInt()).coerceAtLeast(0)
                            lp.y = (56 * dp).toInt()
                        }
                        AiResultSheetView.SheetState.FULL -> {
                            val fW = (boundsNow.width() * 0.94f).toInt().coerceAtMost((560 * dp).toInt())
                            lp.width = fW
                            lp.flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            lp.x = savedFullX.coerceIn(0, (boundsNow.width() - fW).coerceAtLeast(0))
                            lp.y = savedFullY.coerceIn((32 * dp).toInt(), (boundsNow.height() - (220 * dp).toInt()).coerceAtLeast((32 * dp).toInt()))
                        }
                    }
                    runCatching { wm.updateViewLayout(sheet, lp) }
                },
                onDragBy = { dx, dy ->
                    val boundsNow = wm.currentWindowMetrics.bounds
                    val maxX = (boundsNow.width() - (sheet.width.coerceAtLeast((48 * dp).toInt()))).coerceAtLeast(0)
                    val maxY = (boundsNow.height() - (64 * dp).toInt()).coerceAtLeast((32 * dp).toInt())
                    lp.x = (lp.x + dx).coerceIn(0, maxX)
                    lp.y = (lp.y + dy).coerceIn((24 * dp).toInt(), maxY)
                    runCatching { wm.updateViewLayout(sheet, lp) }
                }
            )
            runCatching {
                wm.addView(sheet, lp)
                aiSheetView = sheet
            }
        }
        val cap = onAiCaptureRequest
        if (cap != null) {
            cap.invoke(showSheet)
        } else {
            showSheet(renderInkOnlyBitmap())
        }
    }

    fun hideAiSheet() {
        aiSheetView?.let { v ->
            v.dispose()
            runCatching { wm.removeViewImmediate(v) }
            aiSheetView = null
        }
    }

}
