package com.dualplane.inkglass.overlay

import com.dualplane.inkglass.InkSettings
import com.dualplane.inkglass.ai.GeminiAppHandoff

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
import android.os.SystemClock
import android.view.Display
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.dualplane.inkglass.beam.InkBeamClient
import com.dualplane.inkglass.export.ExportResult
import com.dualplane.inkglass.export.InkExporter
import com.dualplane.inkglass.export.LecturePdfStore
import com.dualplane.inkglass.ink.BrushType
import com.dualplane.inkglass.ink.InkCanvasView
import com.dualplane.inkglass.ink.InkSheetStore
import com.dualplane.inkglass.ink.InkStroke
import java.util.concurrent.Executors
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
    private val onStylusStandbyChanged: ((Boolean) -> Unit)? = null,
    private val onWindowVisibilityChangedCallback: ((Boolean) -> Unit)? = null,
    private val onAiCaptureRequest: ((onCaptured: (Bitmap) -> Unit) -> Unit)? = null,
    private val onTwoFingerScrollRequest: ((x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long) -> Unit)? = null,
    private val targetDisplayId: Int = -1,
    private val onRawScreenCaptureRequest: ((onCaptured: (Bitmap?) -> Unit) -> Unit)? = null
) {
    private val uiContext: Context = runCatching {
        val baseCtx = if (windowType == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY) {
            context.applicationContext
        } else {
            context
        }
        val dm = baseCtx.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        val display = dm?.getDisplay(if (targetDisplayId >= 0) targetDisplayId else Display.DEFAULT_DISPLAY)
        if (display != null) {
            if (Build.VERSION.SDK_INT >= 31) {
                runCatching { baseCtx.createWindowContext(display, windowType, null) }
                    .getOrElse { baseCtx.createDisplayContext(display) }
            } else {
                baseCtx.createDisplayContext(display)
            }
        } else {
            baseCtx
        }
    }.getOrElse { context }

    private val wm = uiContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val a11yWm: WindowManager? =
        if (context is android.accessibilityservice.AccessibilityService) {
            context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        } else null
    private var activeCanvasWm: WindowManager = wm
    private var canvasUsingTrustedA11yType = false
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
    private lateinit var row1Scroll: HorizontalScrollView
    private lateinit var row2Scroll: HorizontalScrollView
    private lateinit var dockResizeHandle: IconChipView
    private lateinit var barScaleSlider: InkSliderView
    private lateinit var barScaleValueLabel: TextView
    private val scalableRow1Chips = ArrayList<Pair<IconChipView, Float>>()
    private val scalableRow2Chips = ArrayList<Pair<IconChipView, Float>>()
    private val scalableMiniPills = ArrayList<Pair<TextView, Boolean>>()
    var dockScale: Float = 1.0f
        private set
    var customDockWidthDp: Float = 0f
        private set
    private var isResizingDock = false
    private lateinit var popoverContainer: LinearLayout
    private lateinit var pageManagerContainer: LinearLayout
    private lateinit var pageManagerList: LinearLayout
    private var pageManagerOpen = false
    private lateinit var miniOrbView: IconChipView
    lateinit var edgePeekView: EdgePeekHandleView
        private set
    var isDockedEdgePeek = false
        private set
    private var savedDockX = 0
    private var savedDockY = 0
    private lateinit var toolbarParams: WindowManager.LayoutParams

    var isAttached = false
        private set
    private var sensitiveYieldActive = false
    var isPassthrough = false
        private set
    var spenStandby = false
        private set
    private var zoomTargetBoxView: ZoomTargetBoxView? = null
    private var zoomTargetParams: WindowManager.LayoutParams? = null
    private var displayListener: DisplayManager.DisplayListener? = null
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
    private val loadedNotebook = InkSheetStore.loadNotebookSync(context)
    private val scopePageCounts = LinkedHashMap<String, Int>(loadedNotebook.pageCounts)
    private val sheets: MutableMap<String, MutableList<InkStroke>> = loadedNotebook.sheets

    // 1-tap Undo buffer for deleted pages
    private var lastDeletedScope: String? = null
    private var lastDeletedIndex: Int = -1
    private var lastDeletedStrokes: List<InkStroke> = emptyList()
    private var lastDeletedWasClearOnly: Boolean = false

    private var captureHudView: LinearLayout? = null
    private var zoomBoxView: ZoomBoxStripView? = null
    private var aiSheetView: AiResultSheetView? = null
    private var beamSheetView: BeamStudioSheetView? = null
    @Volatile private var lastBeamConnected: Boolean? = null
    @Volatile private var aiCaptureInFlight = false
    private lateinit var zoomPillBtn: TextView
    private lateinit var aiPillBtn: TextView
    private lateinit var beamPillBtn: TextView
    private val beamIo = Executors.newSingleThreadExecutor()
    @Volatile private var lastLoadedBeamId: String = ""
    @Volatile private var overlayAttachedAtMs: Long = 0L
    @Volatile private var beamBusy: Boolean = false
    @Volatile private var consecutiveBeamFailures: Int = 0
    @Volatile private var lastBeamTransport: String = ""
    private val beamPollRunnable = object : Runnable {
        override fun run() {
            if (!isAttached) return
            val autoRx = InkSettings.isBeamAutoReceiveEnabled(uiContext)
            if ((autoRx || beamSheetView != null) && !beamBusy) {
                pollBeamMetaAsync(allowAutoReceive = autoRx)
            }
            val nextDelayMs = when {
                consecutiveBeamFailures == 0 -> 3000L
                consecutiveBeamFailures <= 2 -> 4000L
                else -> 6000L
            }
            handler.postDelayed(this, nextDelayMs)
        }
    }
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
    private lateinit var eyedropperChip: IconChipView
    private lateinit var proColorStudio: ProColorStudioView
    private var eyedropperOverlay: ScreenEyedropperOverlay? = null
    private var lastEyedropperBgColor: Int? = null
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
    private lateinit var delPageRowBtn: TextView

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
        val count = getPageCount()
        val newIdx = count
        scopePageCounts[currentScope] = count + 1
        currentPageIndex = newIdx
        sheets[activePageKey()] = mutableListOf()
        canvasView.loadSheetStrokes(emptyList())
        if (canvasView.inkHidden) setInkHidden(false)
        InkSheetStore.saveSheetsAsync(uiContext, sheets, scopePageCounts)
        syncPageBar()
        if (pageManagerOpen) rebuildPageManagerRows()
        showStatusBanner("Page ${currentPageIndex + 1} / ${getPageCount()}", "Previous page saved in background")
    }

    fun duplicatePageAt(idx: Int) {
        saveCurrentPageToMemory()
        val count = getPageCount()
        val srcIdx = idx.coerceIn(0, count - 1)
        val insertIdx = srcIdx + 1
        for (i in count downTo insertIdx + 1) {
            sheets[pageKey(currentScope, i)] = sheets[pageKey(currentScope, i - 1)] ?: mutableListOf()
        }
        val cloned = sheets[pageKey(currentScope, srcIdx)].orEmpty().map { it.copy() }.toMutableList()
        sheets[pageKey(currentScope, insertIdx)] = cloned
        scopePageCounts[currentScope] = count + 1
        currentPageIndex = insertIdx
        canvasView.loadSheetStrokes(cloned)
        if (canvasView.inkHidden) setInkHidden(false)
        InkSheetStore.saveSheetsAsync(uiContext, sheets, scopePageCounts)
        syncPageBar()
        if (pageManagerOpen) rebuildPageManagerRows()
        showStatusBanner("Duplicated Page ${srcIdx + 1}", "Now on Page ${currentPageIndex + 1} / ${getPageCount()}")
    }

    fun switchToPage(targetIdx: Int) {
        val count = getPageCount()
        val clamped = targetIdx.coerceIn(0, count - 1)
        if (clamped == currentPageIndex) return
        saveCurrentPageToMemory()
        InkSheetStore.saveSheetsAsync(uiContext, sheets, scopePageCounts)
        currentPageIndex = clamped
        canvasView.loadSheetStrokes(sheets[activePageKey()].orEmpty())
        if (canvasView.inkHidden) setInkHidden(false)
        syncPageBar()
        if (pageManagerOpen) rebuildPageManagerRows()
    }

    fun prevPage() {
        if (currentPageIndex > 0) switchToPage(currentPageIndex - 1)
    }

    fun nextPage() {
        if (currentPageIndex < getPageCount() - 1) switchToPage(currentPageIndex + 1)
    }

    fun deleteCurrentPage() {
        deletePageAt(currentPageIndex)
    }

    fun deletePageAt(targetIdx: Int) {
        saveCurrentPageToMemory()
        val count = getPageCount()
        val idx = targetIdx.coerceIn(0, count - 1)
        val removedStrokes = sheets[pageKey(currentScope, idx)].orEmpty().toList()
        lastDeletedScope = currentScope
        lastDeletedIndex = idx
        lastDeletedStrokes = removedStrokes

        if (count <= 1) {
            lastDeletedWasClearOnly = true
            canvasView.clearAll()
            sheets[pageKey(currentScope, 0)] = mutableListOf()
            InkSheetStore.saveSheetsAsync(uiContext, sheets, scopePageCounts)
            syncPageBar()
            if (pageManagerOpen) rebuildPageManagerRows()
            showStatusBannerWithUndo("Page 1 cleared", "Only 1 page left • Tap Undo to restore") {
                undoLastDeletedPage()
            }
            return
        }

        lastDeletedWasClearOnly = false
        for (i in idx until count - 1) {
            sheets[pageKey(currentScope, i)] = sheets[pageKey(currentScope, i + 1)] ?: mutableListOf()
        }
        sheets.remove(pageKey(currentScope, count - 1))
        scopePageCounts[currentScope] = count - 1
        currentPageIndex = when {
            idx < currentPageIndex -> (currentPageIndex - 1).coerceAtLeast(0)
            else -> currentPageIndex.coerceAtMost(count - 2)
        }
        canvasView.loadSheetStrokes(sheets[activePageKey()].orEmpty())
        InkSheetStore.saveSheetsAsync(uiContext, sheets, scopePageCounts)
        syncPageBar()
        if (pageManagerOpen) rebuildPageManagerRows()
        showStatusBannerWithUndo(
            "Deleted Page ${idx + 1}",
            "Now on Page ${currentPageIndex + 1} / ${getPageCount()}"
        ) {
            undoLastDeletedPage()
        }
    }

    fun undoLastDeletedPage() {
        val scope = lastDeletedScope ?: return
        val idx = lastDeletedIndex
        if (idx < 0) return
        val strokesToRestore = lastDeletedStrokes
        val wasClearOnly = lastDeletedWasClearOnly
        lastDeletedScope = null
        lastDeletedIndex = -1
        lastDeletedStrokes = emptyList()

        if (scope != currentScope) switchScopeTo(scope)
        saveCurrentPageToMemory()

        if (wasClearOnly) {
            sheets[pageKey(currentScope, 0)] = strokesToRestore.toMutableList()
            currentPageIndex = 0
            canvasView.loadSheetStrokes(strokesToRestore)
        } else {
            val count = getPageCount()
            val insertAt = idx.coerceIn(0, count)
            for (i in count downTo insertAt + 1) {
                sheets[pageKey(currentScope, i)] = sheets[pageKey(currentScope, i - 1)] ?: mutableListOf()
            }
            sheets[pageKey(currentScope, insertAt)] = strokesToRestore.toMutableList()
            scopePageCounts[currentScope] = count + 1
            currentPageIndex = insertAt
            canvasView.loadSheetStrokes(strokesToRestore)
        }
        InkSheetStore.saveSheetsAsync(uiContext, sheets, scopePageCounts)
        syncPageBar()
        if (pageManagerOpen) rebuildPageManagerRows()
        showStatusBanner("Page restored", "Back on Page ${currentPageIndex + 1} / ${getPageCount()}")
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

        canvasContainer = object : FrameLayout(uiContext) {
            override fun onWindowVisibilityChanged(visibility: Int) {
                super.onWindowVisibilityChanged(visibility)
                if (isAttached) {
                    onWindowVisibilityChangedCallback?.invoke(visibility == View.VISIBLE)
                }
            }
        }.apply {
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
        toolbarView.setOnGenericMotionListener { _, ev ->
            if (spenStandby && stylusSplitCapable && !isGlassPad &&
                (ev.isFromSource(android.view.InputDevice.SOURCE_STYLUS) ||
                    ev.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS)
            ) {
                val barrelHeld = (ev.buttonState and (MotionEvent.BUTTON_STYLUS_PRIMARY or MotionEvent.BUTTON_STYLUS_SECONDARY)) != 0
                InkAccessibilityService.instance?.onToolbarStandbyHoverButton(barrelHeld)
            }
            false
        }
        toolbarParams = buildToolbarParams()

        canvasView.onStrokeStateChanged = { drawing ->
            if (drawing && popoverOpen) {
                setPopoverVisible(false)
            }
            if (drawing && pageManagerOpen) {
                setPageManagerVisible(false)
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
            if (::edgePeekView.isInitialized) edgePeekView.canUndo = canUndo
        }
        canvasView.onTwoFingerScrollRequested = { x1, y1, x2, y2, dur ->
            onTwoFingerScrollRequest?.invoke(x1, y1, x2, y2, dur)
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
        canvasView.scribbleToEraseEnabled = false
        canvasView.spenButtonEraserEnabled = InkSettings.isSpenButtonEraserEnabled(context)
        canvasView.dynamicInkVariationEnabled = InkSettings.isDynamicInkVariationEnabled(context)
        canvasView.screenSaliencyProvider = {
            InkAccessibilityService.instance?.getCachedSaliencyGrid()
        }
        undoChip.isToolEnabled = false
        redoChip.isToolEnabled = false

        activeCanvasWm = wm
        canvasUsingTrustedA11yType = false
        activeCanvasWm.addView(canvasContainer, canvasParams)
        wm.addView(toolbarView, toolbarParams)
        isAttached = true
        registerDisplayTeardownGuard()
        syncToolStates()
        syncModePill()
        syncPageBar()
        updateGlassBackground()
        onPassthroughModeChanged?.invoke(isPassthrough, isGlassPad)
        overlayAttachedAtMs = System.currentTimeMillis()
        lastLoadedBeamId = InkSettings.getLastLoadedBeamId(uiContext)
        handler.removeCallbacks(beamPollRunnable)
        if (InkSettings.isBeamAutoReceiveEnabled(uiContext)) {
            handler.postDelayed(beamPollRunnable, 2200L)
        }
    }

    private fun registerDisplayTeardownGuard() {
        if (displayListener != null) return
        val dm = uiContext.getSystemService(DisplayManager::class.java) ?: return
        val watchedId = if (targetDisplayId >= 0) targetDisplayId else (uiContext.display?.displayId ?: 0)
        if (watchedId <= 0) return
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) {
                if (displayId == watchedId) {
                    handler.post {
                        detach()
                        onCloseRequested()
                    }
                }
            }
        }
        runCatching {
            dm.registerDisplayListener(listener, handler)
            displayListener = listener
        }
    }

    private fun unregisterDisplayTeardownGuard() {
        val listener = displayListener ?: return
        displayListener = null
        runCatching {
            uiContext.getSystemService(DisplayManager::class.java)?.unregisterDisplayListener(listener)
        }
    }

    fun detach() {
        if (!isAttached) return
        unregisterDisplayTeardownGuard()
        aiCaptureInFlight = false
        handler.removeCallbacks(beamPollRunnable)
        saveCurrentPageToMemory()
        InkSheetStore.saveSheetsAsync(uiContext, sheets, scopePageCounts)
        hideCaptureHud()
        hideZoomBox()
        hideAiSheet()
        hideBeamSheet()
        eyedropperOverlay?.dismiss()
        eyedropperOverlay = null
        runCatching { beamIo.shutdownNow() }
        runCatching { wm.removeViewImmediate(toolbarView) }
        runCatching { activeCanvasWm.removeViewImmediate(canvasContainer) }
        activeCanvasWm = wm
        canvasUsingTrustedA11yType = false
        isAttached = false
    }

    private fun applyPickedColor(color: Int, recordRecent: Boolean, returnToDraw: Boolean) {
        val opaque = com.dualplane.inkglass.ink.ColorVariationEngine.opaque(color)
        canvasView.activeColor = opaque
        if (recordRecent) {
            InkSettings.pushRecentColor(context, opaque)
        }
        if (canvasView.activeBrush == BrushType.ERASER || canvasView.activeBrush == BrushType.LASSO) {
            canvasView.activeBrush = BrushType.PEN
        }
        if (returnToDraw) {
            if (canvasView.inkHidden) setInkHidden(false)
            if (isPassthrough && !stylusSplitCapable) setCanvasTouchable(true)
        }
        syncToolStates()
    }

    fun launchLiveScreenEyedropper() {
        if (!isAttached) return
        eyedropperOverlay?.dismiss()
        eyedropperOverlay = null
        if (popoverOpen) setPopoverVisible(false)
        if (pageManagerOpen) setPageManagerVisible(false)
        hideCaptureHud()

        val dm = uiContext.resources.displayMetrics
        val startX = dm.widthPixels * 0.5f
        val startY = dm.heightPixels * 0.45f

        val openLoupe: (Bitmap?) -> Unit = { bmp ->
            if (!isAttached) {
                bmp?.recycle()
            } else if (bmp == null) {
                showStatusBanner("Screen sample unavailable", "Protected screen or capture cancelled", durationMs = 1800L)
            } else {
                val overlay = ScreenEyedropperOverlay(
                    context = uiContext,
                    wm = wm,
                    windowType = windowType,
                    screenBitmap = bmp,
                    initialX = startX,
                    initialY = startY,
                    onColorPicked = { picked, surroundingBg ->
                        eyedropperOverlay = null
                        lastEyedropperBgColor = surroundingBg
                        applyPickedColor(picked, recordRecent = true, returnToDraw = true)
                        val hex = com.dualplane.inkglass.ink.ColorVariationEngine.toHex(picked)
                        showStatusBanner("Picked $hex", "Ready to draw • Auto-variations updated", durationMs = 1500L)
                    },
                    onCancelled = {
                        eyedropperOverlay = null
                    }
                )
                eyedropperOverlay = overlay
                overlay.show()
            }
        }

        val rawCapture = onRawScreenCaptureRequest
        if (rawCapture != null) {
            rawCapture(openLoupe)
        } else {
            // 100% standalone Android 12-17 MediaProjection fallback (no AccessibilityService required)
            toolbarView.visibility = View.INVISIBLE
            canvasContainer.visibility = View.INVISIBLE
            EyedropperProjectionActivity.requestSingleFrame(uiContext) { bmp ->
                if (isAttached) {
                    canvasContainer.visibility = View.VISIBLE
                    toolbarView.visibility = View.VISIBLE
                }
                openLoupe(bmp)
            }
        }
    }

    fun setPopoverVisible(open: Boolean) {
        if (open && pageManagerOpen) setPageManagerVisible(false)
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
        canvasParams.alpha = OverlayCoexistenceProtocol.passthroughAlphaFor(canvasParams.type, touchable)
        activeCanvasWm.updateViewLayout(canvasContainer, canvasParams)
        syncModePill()
        onPassthroughModeChanged?.invoke(isPassthrough, isGlassPad)
    }

    fun showNativeSpenYieldBanner(seconds: Float) {
        val secLabel = if (seconds == seconds.toInt().toFloat()) "${seconds.toInt()}s" else String.format("%.1fs", seconds)
        showStatusBanner("Native S Pen Ready ($secLabel)", "Click S Pen for Air Command / Quick Note", durationMs = 2200L)
    }

    fun setStylusStandby(standby: Boolean) {
        if (!isAttached || !stylusSplitCapable || isGlassPad) return
        spenStandby = standby
        if (!isPassthrough) {
            setCanvasTouchable(false)
        } else {
            syncModePill()
        }
        onStylusStandbyChanged?.invoke(spenStandby)
    }

    fun togglePrimaryMode() {
        if (stylusSplitCapable && !isGlassPad) {
            // Tablet 2-Mode: S Pen (S Pen draws, bare hand touches/scrolls) <-> Standby (everything passes through)
            if (spenStandby && canvasView.inkHidden) {
                passthroughBeforeHide = null
                setInkHidden(false)
            }
            setStylusStandby(!spenStandby)
            if (spenStandby) {
                showStatusBanner("Mode: Standby", "S Pen & finger pass through to apps", durationMs = 1400L)
            } else {
                showStatusBanner("Mode: S Pen", "S Pen draws • Bare hand scrolls & taps", durationMs = 1400L)
            }
        } else {
            val switchingToDraw = isPassthrough
            if (switchingToDraw && canvasView.inkHidden) {
                passthroughBeforeHide = null
                setInkHidden(false)
            }
            setCanvasTouchable(switchingToDraw)
            val title = if (isPassthrough) "Mode: ${modePill.mode.label}" else "Mode: DRAW"
            val sub = if (!isPassthrough) "2-finger drag scrolls • Edge flick inward = Eraser" else "Tap pill or flick edge to Draw"
            showStatusBanner(title, sub, durationMs = 1400L)
        }
    }

    private fun syncModePill() {
        modePill.mode = when {
            stylusSplitCapable && !isGlassPad && spenStandby -> ScrollDrawPillView.Mode.STANDBY
            isPassthrough && stylusSplitCapable && !isGlassPad -> ScrollDrawPillView.Mode.SPEN_SPLIT
            isPassthrough -> ScrollDrawPillView.Mode.SCROLL
            else -> ScrollDrawPillView.Mode.DRAW
        }
        miniOrbView.accentColor = if (isPassthrough) modePill.mode.color else canvasView.activeColor
        miniOrbView.invalidate()
        if (::edgePeekView.isInitialized) {
            edgePeekView.mode = modePill.mode
            edgePeekView.inkColor = canvasView.activeColor
            edgePeekView.eraserActive = canvasView.hardwareEraserHeld || canvasView.activeBrush == BrushType.ERASER
            edgePeekView.canUndo = canvasView.canUndo()
        }
    }

    private var brushBeforeQuickEraser: BrushType = BrushType.PEN

    fun setHardwareEraserHeld(held: Boolean) {
        canvasView.hardwareEraserHeld = held
        if (held) {
            if (isPassthrough && !stylusSplitCapable) setCanvasTouchable(true)
            showStatusBanner("Eraser (Vol Down)", "Release Vol Down to return to pen", durationMs = 1200L)
        }
        if (::eraserChip.isInitialized) {
            eraserChip.isToolActive = held || canvasView.activeBrush == BrushType.ERASER
        }
        if (::edgePeekView.isInitialized) {
            edgePeekView.eraserActive = held || canvasView.activeBrush == BrushType.ERASER
        }
    }

    fun setTemporaryPassthroughForGesture(passthrough: Boolean) {
        if (!isAttached || !::canvasParams.isInitialized) return
        if (passthrough) {
            canvasParams.flags = canvasParams.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else if (!isPassthrough) {
            canvasParams.flags = canvasParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        }
        runCatching { activeCanvasWm.updateViewLayout(canvasContainer, canvasParams) }
    }

    fun toggleQuickEraserFromEdge() {
        if (canvasView.activeBrush == BrushType.ERASER) {
            selectBrush(brushBeforeQuickEraser)
            showStatusBanner("Pen Active", "Edge flick inward to toggle Eraser", durationMs = 1100L)
        } else {
            brushBeforeQuickEraser = canvasView.activeBrush
            selectBrush(BrushType.ERASER)
            showStatusBanner("Eraser Active", "Edge flick inward to return to Pen", durationMs = 1100L)
        }
    }

    fun toggleModeFromEdgePeek() {
        togglePrimaryMode()
    }

    fun currentToolbarX(): Int = if (::toolbarParams.isInitialized) toolbarParams.x else 0
    fun currentToolbarY(): Int = if (::toolbarParams.isInitialized) toolbarParams.y else 0

    fun reclampForDisplayChange() {
        if (!isAttached) return
        val b = wm.currentWindowMetrics.bounds
        reclampForBounds(b.width(), b.height())
    }

    internal fun effectiveDockWidthPx(boundsW: Int): Int {
        val safeBoundsW = if (boundsW > 0) boundsW else wm.currentWindowMetrics.bounds.width().coerceAtLeast((320 * dp).roundToInt())
        val maxW = (safeBoundsW - (12 * dp).roundToInt()).coerceAtLeast((200 * dp).roundToInt())
        val minW = (200 * dp).roundToInt().coerceAtMost(maxW)
        return if (customDockWidthDp > 0f) {
            (customDockWidthDp * dp).roundToInt().coerceIn(minW, maxW)
        } else {
            val autoW = (540f * dp * dockScale).roundToInt()
            autoW.coerceIn(minW, maxW)
        }
    }

    fun setDockSize(widthDp: Float, scale: Float, persist: Boolean = true) {
        customDockWidthDp = if (widthDp <= 0f) 0f else widthDp.coerceIn(200f, 1200f)
        dockScale = scale.coerceIn(0.75f, 1.40f)
        applyDockScaleAndWidth()
        if (persist) {
            InkSettings.setDockWidthDp(context, customDockWidthDp)
            InkSettings.setDockScale(context, dockScale)
        }
    }

    fun resetDockSize() {
        customDockWidthDp = 0f
        dockScale = 1.0f
        InkSettings.resetDockSize(context)
        applyDockScaleAndWidth()
    }

    private fun applyDockScaleAndWidth(boundsWOverride: Int = -1) {
        if (!::fullDockLayout.isInitialized) return
        val b = wm.currentWindowMetrics.bounds
        val boundsW = if (boundsWOverride > 0) boundsWOverride else b.width()
        val s = dockScale

        val padH = (7f * dp * s).roundToInt().coerceIn((4 * dp).toInt(), (12 * dp).toInt())
        val padV = (6f * dp * s).roundToInt().coerceIn((4 * dp).toInt(), (10 * dp).toInt())
        fullDockLayout.setPadding(padH, padV, padH, padV)

        val targetW = effectiveDockWidthPx(boundsW)
        val lp = (fullDockLayout.layoutParams as? FrameLayout.LayoutParams)
            ?: FrameLayout.LayoutParams(targetW, FrameLayout.LayoutParams.WRAP_CONTENT)
        if (lp.width != targetW) {
            lp.width = targetW
            fullDockLayout.layoutParams = lp
        }

        if (::modePill.isInitialized) {
            modePill.uiScale = s
        }
        for ((chip, baseDp) in scalableRow1Chips) {
            chip.chipDp = baseDp * s
        }
        for ((chip, baseDp) in scalableRow2Chips) {
            chip.chipDp = baseDp * s
        }
        for ((pill, compact) in scalableMiniPills) {
            val baseText = if (compact) 9.4f else 10.5f
            val basePad = if (compact) 4.4f else 7f
            val baseH = (24f * dp * s).roundToInt().coerceIn((20 * dp).toInt(), (36 * dp).toInt())
            pill.textSize = (baseText * s).coerceIn(8.2f, 14.5f)
            val hPad = (basePad * dp * s).roundToInt().coerceAtLeast((3 * dp).toInt())
            val vPad = (3f * dp * s).roundToInt().coerceAtLeast((2 * dp).toInt())
            pill.setPadding(hPad, vPad, hPad, vPad)
            val plp = pill.layoutParams
            if (plp != null && plp.height != baseH) {
                plp.height = baseH
                pill.layoutParams = plp
            }
        }
        if (::barScaleSlider.isInitialized) {
            barScaleSlider.value = s
        }
        if (::barScaleValueLabel.isInitialized) {
            barScaleValueLabel.text = "${(s * 100f).roundToInt()}%"
        }
        fullDockLayout.requestLayout()

        if (isAttached && !isDockedEdgePeek && !isCollapsedToOrb) {
            val maxX = (boundsW - targetW).coerceAtLeast(0)
            toolbarParams.x = toolbarParams.x.coerceIn(0, maxX)
            runCatching { wm.updateViewLayout(toolbarView, toolbarParams) }
        }
    }

    internal fun reclampForBounds(boundsW: Int, boundsH: Int) {
        if (!isAttached || boundsW <= 0 || boundsH <= 0) return
        when {
            isDockedEdgePeek -> {
                val peekW = (EdgePeekHandleView.WIDTH_DP * dp).roundToInt()
                val minY = (48 * dp).toInt()
                val maxY = (boundsH - ((EdgePeekHandleView.HEIGHT_DP + 16f) * dp).roundToInt()).coerceAtLeast(minY)
                toolbarParams.x = if (edgePeekView.snappedRight) (boundsW - peekW).coerceAtLeast(0) else 0
                toolbarParams.y = toolbarParams.y.coerceIn(minY, maxY)
            }
            isCollapsedToOrb -> {
                val orbPx = (46 * dp).toInt()
                val padX = (8 * dp).toInt()
                val minY = (48 * dp).toInt()
                val maxY = (boundsH - orbPx - (48 * dp).toInt()).coerceAtLeast(minY)
                val snapRight = (toolbarParams.x + orbPx / 2) >= boundsW / 2
                toolbarParams.x = if (snapRight) (boundsW - orbPx - padX).coerceAtLeast(0) else padX
                toolbarParams.y = toolbarParams.y.coerceIn(minY, maxY)
            }
            else -> {
                applyDockScaleAndWidth(boundsWOverride = boundsW)
                val dockW = effectiveDockWidthPx(boundsW)
                val dockH = if (toolbarView.height > 0) toolbarView.height else (72 * dp).toInt()
                val maxX = (boundsW - dockW).coerceAtLeast(0)
                val minY = (24 * dp).toInt()
                val maxY = (boundsH - dockH - (24 * dp).toInt()).coerceAtLeast(minY)
                toolbarParams.x = toolbarParams.x.coerceIn(0, maxX)
                toolbarParams.y = toolbarParams.y.coerceIn(minY, maxY)
            }
        }
        runCatching { wm.updateViewLayout(toolbarView, toolbarParams) }

        if (isGlassPad) {
            val minW = (220 * dp).toInt().coerceAtMost(boundsW)
            val minH = (160 * dp).toInt().coerceAtMost(boundsH)
            canvasParams.width = canvasParams.width.coerceIn(minW, boundsW)
            canvasParams.height = canvasParams.height.coerceIn(minH, boundsH)
            canvasParams.x = canvasParams.x.coerceIn(0, (boundsW - canvasParams.width).coerceAtLeast(0))
            canvasParams.y = canvasParams.y.coerceIn(0, (boundsH - canvasParams.height).coerceAtLeast(0))
            runCatching { activeCanvasWm.updateViewLayout(canvasContainer, canvasParams) }
        }
    }

    fun hideTopBarToEdge(hide: Boolean) {
        isDockedEdgePeek = hide
        isCollapsedToOrb = false
        if (hide && popoverOpen) setPopoverVisible(false)
        if (hide && pageManagerOpen) setPageManagerVisible(false)
        val b = wm.currentWindowMetrics.bounds
        if (hide) {
            savedDockX = toolbarParams.x
            savedDockY = toolbarParams.y
            fullDockLayout.visibility = View.GONE
            miniOrbView.visibility = View.GONE
            edgePeekView.visibility = View.VISIBLE
            val peekW = (EdgePeekHandleView.WIDTH_DP * dp).roundToInt()
            val minY = (48 * dp).toInt()
            val maxY = (b.height() - ((EdgePeekHandleView.HEIGHT_DP + 16f) * dp).roundToInt()).coerceAtLeast(minY)
            val hasSaved = InkSettings.hasSavedEdgePeek(context)
            val snapRight = if (hasSaved) {
                InkSettings.isEdgePeekSnappedRight(context)
            } else {
                val dockW = if (fullDockLayout.width > 0) fullDockLayout.width else effectiveDockWidthPx(b.width())
                (toolbarParams.x + dockW / 2) >= (b.width() * 0.45f).roundToInt()
            }
            val targetY = if (hasSaved) {
                (InkSettings.getEdgePeekYFrac(context) * b.height()).roundToInt()
            } else {
                toolbarParams.y
            }
            edgePeekView.snappedRight = snapRight
            edgePeekView.pressedZone = EdgePeekHandleView.PressedZone.NONE
            syncModePill()
            toolbarParams.x = if (snapRight) (b.width() - peekW).coerceAtLeast(0) else 0
            toolbarParams.y = targetY.coerceIn(minY, maxY)
            if (isAttached) {
                wm.updateViewLayout(toolbarView, toolbarParams)
                showStatusBanner("Toolbar Minimized", "Tap \u2039 on edge to restore \u2022 Long-press Min for Orb", durationMs = 1700L)
            }
        } else {
            edgePeekView.visibility = View.GONE
            miniOrbView.visibility = View.GONE
            fullDockLayout.visibility = View.VISIBLE
            applyDockScaleAndWidth(boundsWOverride = b.width())
            val dockW = effectiveDockWidthPx(b.width())
            val maxX = (b.width() - dockW).coerceAtLeast(0)
            val minX = (6 * dp).toInt().coerceAtMost(maxX)
            toolbarParams.x = savedDockX.coerceIn(minX, maxX)
            toolbarParams.y = savedDockY.coerceIn((24 * dp).toInt(), (b.height() - (120 * dp).toInt()).coerceAtLeast((24 * dp).toInt()))
            if (isAttached) wm.updateViewLayout(toolbarView, toolbarParams)
        }
    }

    fun toggleCollapseToOrb(collapse: Boolean) {
        isDockedEdgePeek = false
        isCollapsedToOrb = collapse
        if (collapse && popoverOpen) setPopoverVisible(false)
        if (collapse && pageManagerOpen) setPageManagerVisible(false)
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
            if (isAttached) {
                wm.updateViewLayout(toolbarView, toolbarParams)
                showStatusBanner("Minimized to Orb", "Tap orb to expand • Long-press = Draw/Scroll", durationMs = 1500L)
            }
        } else {
            applyDockScaleAndWidth(boundsWOverride = b.width())
            val dockW = effectiveDockWidthPx(b.width())
            val maxX = (b.width() - dockW).coerceAtLeast(0)
            val minX = (6 * dp).toInt().coerceAtMost(maxX)
            toolbarParams.x = savedDockX.coerceIn(minX, maxX)
            if (isAttached) wm.updateViewLayout(toolbarView, toolbarParams)
        }
    }

    /**
     * v14.5.2: Top-down Z-ordered list of ALL interactive InkGlass floating windows
     * (secondary popups, sheets, eyedropper, zoom box, capture HUD, and primary toolbar).
     * Because Android 14-17 AccessibilityService.setMotionEventSources(SOURCE_STYLUS) intercepts
     * S Pen events system-wide before WindowManager delivers them, every interactive overlay
     * MUST be hit-tested and dispatched here so S Pen clicks & drags work on ALL popups.
     */
    private fun interactiveOverlayWindowsTopDown(): List<View> = buildList(8) {
        eyedropperOverlay?.overlayView?.let { add(it) }
        PopUpLauncherOverlay.getActiveRootView()?.let { add(it) }
        aiSheetView?.let { add(it) }
        beamSheetView?.let { add(it) }
        zoomBoxView?.let { add(it) }
        zoomTargetBoxView?.let { add(it) }
        captureHudView?.let { add(it) }
        if (isAttached) add(toolbarView)
    }

    fun findInteractiveOverlayAt(rawX: Float, rawY: Float): View? {
        val x = rawX.toInt()
        val y = rawY.toInt()
        for (v in interactiveOverlayWindowsTopDown()) {
            if (!v.isAttachedToWindow || v.visibility != View.VISIBLE) continue
            if (v.width <= 0 || v.height <= 0) continue
            v.getLocationOnScreen(screenLoc)
            val left = screenLoc[0]
            val top = screenLoc[1]
            if (x >= left && x < left + v.width && y >= top && y < top + v.height) {
                return v
            }
        }
        return null
    }

    fun dispatchStylusToOverlay(target: View, rawEvent: MotionEvent) {
        if (!target.isAttachedToWindow) return
        target.getLocationOnScreen(screenLoc)
        val copy = MotionEvent.obtain(rawEvent)
        copy.offsetLocation(-screenLoc[0].toFloat(), -screenLoc[1].toFloat())
        activeStylusRawX = rawEvent.rawX
        activeStylusRawY = rawEvent.rawY
        activeStylusDispatching = true
        try {
            target.dispatchTouchEvent(copy)
        } finally {
            activeStylusDispatching = false
            copy.recycle()
        }
    }

    fun dispatchStylusHoverToOverlay(rawEvent: MotionEvent): Boolean {
        val target = findInteractiveOverlayAt(rawEvent.rawX, rawEvent.rawY) ?: return false
        target.getLocationOnScreen(screenLoc)
        val copy = MotionEvent.obtain(rawEvent)
        copy.offsetLocation(-screenLoc[0].toFloat(), -screenLoc[1].toFloat())
        target.dispatchGenericMotionEvent(copy)
        copy.recycle()
        return true
    }

    fun isPointInsideToolbar(rawX: Float, rawY: Float): Boolean {
        return findInteractiveOverlayAt(rawX, rawY) != null
    }

    fun dispatchStylusToToolbar(rawEvent: MotionEvent) {
        val target = findInteractiveOverlayAt(rawEvent.rawX, rawEvent.rawY) ?: toolbarView
        dispatchStylusToOverlay(target, rawEvent)
    }

    fun dispatchStylusHoverToToolbar(rawEvent: MotionEvent) {
        dispatchStylusHoverToOverlay(rawEvent)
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
        eraserChip.isToolActive = (b == BrushType.ERASER) || canvasView.hardwareEraserHeld
        if (::edgePeekView.isInitialized) {
            edgePeekView.eraserActive = (b == BrushType.ERASER) || canvasView.hardwareEraserHeld
        }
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
        if (::eyedropperChip.isInitialized) {
            eyedropperChip.accentColor = canvasView.activeColor
            eyedropperChip.invalidate()
        }
        if (::proColorStudio.isInitialized) {
            proColorStudio.syncState(canvasView.activeColor, lastEyedropperBgColor)
        }
        miniOrbView.accentColor = if (isPassthrough) modePill.mode.color else canvasView.activeColor
        miniOrbView.invalidate()
        if (::edgePeekView.isInitialized) {
            edgePeekView.inkColor = canvasView.activeColor
        }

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
                        downX = effectiveRawX(ev); downY = effectiveRawY(ev)
                        startX = canvasParams.x; startY = canvasParams.y
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val b = wm.currentWindowMetrics.bounds
                        canvasParams.x = (startX + (ev.rawX - downX).toInt()).coerceIn(0, (b.width() - canvasParams.width).coerceAtLeast(0))
                        canvasParams.y = (startY + (ev.rawY - downY).toInt()).coerceIn(0, (b.height() - canvasParams.height).coerceAtLeast(0))
                        activeCanvasWm.updateViewLayout(canvasContainer, canvasParams)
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
                        downX = effectiveRawX(ev); downY = effectiveRawY(ev)
                        startW = canvasParams.width; startH = canvasParams.height
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val b = wm.currentWindowMetrics.bounds
                        val minW = (220 * dp).toInt()
                        val minH = (160 * dp).toInt()
                        canvasParams.width = (startW + (ev.rawX - downX).toInt()).coerceIn(minW, b.width())
                        canvasParams.height = (startH + (ev.rawY - downY).toInt()).coerceIn(minH, b.height())
                        activeCanvasWm.updateViewLayout(canvasContainer, canvasParams)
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
            alpha = OverlayCoexistenceProtocol.passthroughAlphaFor(windowType, touchable = !passthrough)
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

        private fun isTouchInsideView(v: View, rawX: Float, rawY: Float, padPx: Float = 0f): Boolean {
            if (v.visibility != View.VISIBLE || v.width <= 0 || v.height <= 0) return false
            val loc = IntArray(2)
            v.getLocationOnScreen(loc)
            return rawX >= loc[0] - padPx && rawX <= loc[0] + v.width + padPx &&
                rawY >= loc[1] - padPx && rawY <= loc[1] + v.height + padPx
        }

        private fun isTouchInsideSlidersOrResize(rawX: Float, rawY: Float): Boolean {
            if (isResizingDock) return true
            if (::dockResizeHandle.isInitialized && isTouchInsideView(dockResizeHandle, rawX, rawY, 6f * dp)) {
                return true
            }
            if (!popoverOpen) return false
            val sliders = buildList {
                add(widthSlider)
                add(opacitySlider)
                if (::barScaleSlider.isInitialized) add(barScaleSlider)
            }
            for (slider in sliders) {
                if (isTouchInsideView(slider, rawX, rawY, 8f * dp)) return true
            }
            return false
        }

        private fun canScrollStripHorizontallyAt(rawX: Float, rawY: Float): Boolean {
            if (::row1Scroll.isInitialized && isTouchInsideView(row1Scroll, rawX, rawY) &&
                (row1Scroll.canScrollHorizontally(-1) || row1Scroll.canScrollHorizontally(1))
            ) return true
            if (::row2Scroll.isInitialized && isTouchInsideView(row2Scroll, rawX, rawY) &&
                (row2Scroll.canScrollHorizontally(-1) || row2Scroll.canScrollHorizontally(1))
            ) return true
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
                    if (isTouchInsideSlidersOrResize(downRawX, downRawY)) return false
                    val dx = effectiveRawX(ev) - downRawX
                    val dy = effectiveRawY(ev) - downRawY
                    val dist = hypot(dx.toDouble(), dy.toDouble())
                    if (dist > slopPx) {
                        if (abs(dx) > abs(dy) * 1.25f && canScrollStripHorizontallyAt(downRawX, downRawY)) {
                            return false
                        }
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
        val slopPx = 10f * dp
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
                    downX = effectiveRawX(ev); downY = effectiveRawY(ev)
                    startX = toolbarParams.x; startY = toolbarParams.y
                    moved = false; longFired = false
                    handler.postDelayed(lpRunnable, 380L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = effectiveRawX(ev) - downX
                    val dy = effectiveRawY(ev) - downY
                    if (!moved && hypot(dx.toDouble(), dy.toDouble()) > slopPx) {
                        moved = true
                        handler.removeCallbacks(lpRunnable)
                    }
                    if (moved) {
                        moveToolbarBy(startX, startY, dx.toInt(), dy.toInt())
                    }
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

    private fun attachEdgePeekListener(handle: EdgePeekHandleView) {
        var downRawX = 0f; var downRawY = 0f; var downLocalY = 0f
        var downTimeMs = 0L
        var startX = 0; var startY = 0
        var moved = false; var longFired = false
        val slopPx = 10f * dp
        val inwardFlickMinPx = 36f * dp
        val lpRunnable = Runnable {
            if (!moved) {
                longFired = true
                handle.pressedZone = EdgePeekHandleView.PressedZone.NONE
                handle.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                toggleQuickEraserFromEdge()
            }
        }
        handle.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = effectiveRawX(ev); downRawY = effectiveRawY(ev); downLocalY = ev.y
                    downTimeMs = ev.eventTime.takeIf { it > 0L } ?: SystemClock.uptimeMillis()
                    startX = toolbarParams.x; startY = toolbarParams.y
                    moved = false; longFired = false
                    handle.pressedZone = handle.zoneForY(ev.y)
                    handler.postDelayed(lpRunnable, 360L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = effectiveRawX(ev) - downRawX
                    val dy = effectiveRawY(ev) - downRawY
                    if (!moved && hypot(dx.toDouble(), dy.toDouble()) > slopPx) {
                        moved = true
                        handler.removeCallbacks(lpRunnable)
                        handle.pressedZone = EdgePeekHandleView.PressedZone.NONE
                    }
                    if (moved && !longFired) {
                        moveToolbarBy(startX, startY, dx.toInt(), dy.toInt())
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(lpRunnable)
                    handle.pressedZone = EdgePeekHandleView.PressedZone.NONE
                    if (!longFired) {
                        if (moved) {
                            val b = wm.currentWindowMetrics.bounds
                            val peekW = (EdgePeekHandleView.WIDTH_DP * dp).roundToInt()
                            val dx = ev.rawX - downRawX
                            val dy = ev.rawY - downRawY
                            val upTimeMs = ev.eventTime.takeIf { it > 0L } ?: SystemClock.uptimeMillis()
                            val elapsedMs = (upTimeMs - downTimeMs).coerceAtLeast(0L)
                            val inwardDx = if (handle.snappedRight) -dx else dx
                            val maxFlickPx = (b.width() * 0.42f).coerceAtLeast(inwardFlickMinPx + 20f * dp)
                            val crossedMidpoint = ((toolbarParams.x + peekW / 2) >= b.width() / 2) != handle.snappedRight

                            val verticalFlickMinPx = 34f * dp
                            val isQuickInwardFlick = !crossedMidpoint &&
                                inwardDx >= inwardFlickMinPx &&
                                inwardDx <= maxFlickPx &&
                                abs(dx) > abs(dy) * 1.6f &&
                                elapsedMs <= 340L
                            val isQuickUpFlick = !crossedMidpoint &&
                                dy <= -verticalFlickMinPx &&
                                abs(dy) > abs(dx) * 1.6f &&
                                elapsedMs <= 320L
                            val isQuickDownFlick = !crossedMidpoint &&
                                dy >= verticalFlickMinPx &&
                                abs(dy) > abs(dx) * 1.6f &&
                                elapsedMs <= 320L

                            if (isQuickInwardFlick) {
                                // Snap handle back to bezel and toggle Quick Eraser <-> Pen without opening dock!
                                toolbarParams.x = startX; toolbarParams.y = startY
                                if (isAttached) wm.updateViewLayout(toolbarView, toolbarParams)
                                handle.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                                toggleQuickEraserFromEdge()
                            } else if (isQuickUpFlick) {
                                toolbarParams.x = startX; toolbarParams.y = startY
                                if (isAttached) wm.updateViewLayout(toolbarView, toolbarParams)
                                if (canvasView.canUndo()) {
                                    canvasView.undo()
                                    handle.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    showStatusBanner("Undo", "Edge flick up", durationMs = 1000L)
                                }
                            } else if (isQuickDownFlick) {
                                toolbarParams.x = startX; toolbarParams.y = startY
                                if (isAttached) wm.updateViewLayout(toolbarView, toolbarParams)
                                handle.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                toggleModeFromEdgePeek()
                            } else {
                                val snapRight = (toolbarParams.x + peekW / 2) >= b.width() / 2
                                handle.snappedRight = snapRight
                                toolbarParams.x = if (snapRight) (b.width() - peekW).coerceAtLeast(0) else 0
                                val minY = (48 * dp).toInt()
                                val maxY = (b.height() - ((EdgePeekHandleView.HEIGHT_DP + 16f) * dp).roundToInt()).coerceAtLeast(minY)
                                toolbarParams.y = toolbarParams.y.coerceIn(minY, maxY)
                                if (isAttached) wm.updateViewLayout(toolbarView, toolbarParams)
                                val yFrac = if (b.height() > 0) toolbarParams.y.toFloat() / b.height().toFloat() else 0.35f
                                InkSettings.saveEdgePeekAnchor(context, snapRight, yFrac)
                            }
                        } else {
                            handle.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            when (handle.zoneForY(downLocalY)) {
                                EdgePeekHandleView.PressedZone.EXPAND -> hideTopBarToEdge(false)
                                EdgePeekHandleView.PressedZone.TOGGLE -> toggleModeFromEdgePeek()
                                EdgePeekHandleView.PressedZone.ERASER -> toggleQuickEraserFromEdge()
                                EdgePeekHandleView.PressedZone.UNDO -> {
                                    if (canvasView.canUndo()) {
                                        canvasView.undo()
                                        showStatusBanner("Undo", "1-tap sidebar", durationMs = 900L)
                                    }
                                }
                                EdgePeekHandleView.PressedZone.NONE -> hideTopBarToEdge(false)
                            }
                        }
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(lpRunnable)
                    handle.pressedZone = EdgePeekHandleView.PressedZone.NONE
                    true
                }
                else -> false
            }
        }
    }

    private fun attachDockResizeListener(handle: IconChipView) {
        var downRawX = 0f
        var downRawY = 0f
        var startW = 0
        var startScale = 1.0f
        var dragged = false
        var lastTapMs = 0L
        val slopPx = 6f * dp

        handle.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    isResizingDock = true
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    val b = wm.currentWindowMetrics.bounds
                    startW = if (fullDockLayout.width > 0) fullDockLayout.width else effectiveDockWidthPx(b.width())
                    startScale = dockScale
                    dragged = false
                    v.isPressed = true
                    handle.isToolActive = true
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = effectiveRawX(ev) - downRawX
                    val dy = effectiveRawY(ev) - downRawY
                    if (!dragged && hypot(dx.toDouble(), dy.toDouble()) > slopPx) {
                        dragged = true
                        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                    if (dragged) {
                        val b = wm.currentWindowMetrics.bounds
                        val maxW = (b.width() - (12 * dp).roundToInt()).coerceAtLeast((200 * dp).roundToInt())
                        val minW = (200 * dp).roundToInt().coerceAtMost(maxW)
                        val targetW = (startW + dx.roundToInt()).coerceIn(minW, maxW)
                        val targetScale = (startScale + (dy / (180f * dp))).coerceIn(0.75f, 1.40f)
                        setDockSize(targetW / dp, targetScale, persist = false)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    isResizingDock = false
                    v.isPressed = false
                    handle.isToolActive = false
                    if (dragged) {
                        InkSettings.setDockWidthDp(context, customDockWidthDp)
                        InkSettings.setDockScale(context, dockScale)
                        val b = wm.currentWindowMetrics.bounds
                        val finalDp = (effectiveDockWidthPx(b.width()) / dp).roundToInt()
                        showStatusBanner(
                            "Bar resized (${finalDp}dp • ${(dockScale * 100f).roundToInt()}%)",
                            "Drag ⤢ anytime • Double-tap grip to reset",
                            durationMs = 1500L
                        )
                    } else if (ev.actionMasked == MotionEvent.ACTION_UP) {
                        val now = SystemClock.uptimeMillis()
                        if (now - lastTapMs <= 320L) {
                            lastTapMs = 0L
                            v.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                            resetDockSize()
                            showStatusBanner("Bar size reset", "Auto-fit width • 100% scale", durationMs = 1200L)
                        } else {
                            lastTapMs = now
                            showStatusBanner("Drag corner grip to resize bar", "Horizontal = width • Vertical = scale • Double-tap = reset", durationMs = 1600L)
                        }
                    }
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
        compact: Boolean = false,
        onClick: () -> Unit
    ): TextView {
        val hPad = ((if (compact) 4.2f else 7f) * dp).toInt()
        val hMargin = ((if (compact) 1f else 2f) * dp).toInt()
        return TextView(uiContext).apply {
            text = label
            textSize = if (compact) 9.4f else 10.5f
            paint.isFakeBoldText = true
            gravity = Gravity.CENTER
            setTextColor(textColorHex)
            setPadding(hPad, (3 * dp).toInt(), hPad, (3 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(bgColorHex)
                cornerRadius = 10 * dp
                setStroke((1 * dp).toInt(), strokeColorHex)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                (24 * dp).toInt()
            ).apply {
                marginStart = hMargin
                marginEnd = hMargin
            }
            setOnClickListener { onClick() }
        }
    }

    private fun buildToolbar(): FrameLayout {
        val wrapper = FrameLayout(uiContext)
        scalableRow1Chips.clear()
        scalableRow2Chips.clear()
        scalableMiniPills.clear()
        customDockWidthDp = InkSettings.getDockWidthDp(context)
        dockScale = InkSettings.getDockScale(context)
        val screenBounds = wm.currentWindowMetrics.bounds
        val screenWidthDp = screenBounds.width() / dp
        val compactDock = screenWidthDp < 420f
        val chipSizeDp = if (compactDock) 25.5f else 29f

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

        // 1b. Zero-Footprint Split-Bezel Edge Handle (InkGlass v11.1.0):
        // Bottom zone 1-tap = instant DRAW <-> SCROLL toggle WITHOUT expanding dock!
        // Top chevron 1-tap or inward flick = restore full dock | Vertical drag = slide along bezel
        edgePeekView = EdgePeekHandleView(uiContext).apply {
            visibility = View.GONE
            elevation = 14 * dp
            layoutParams = FrameLayout.LayoutParams(
                (EdgePeekHandleView.WIDTH_DP * dp).roundToInt(),
                (EdgePeekHandleView.HEIGHT_DP * dp).roundToInt()
            )
        }
        attachEdgePeekListener(edgePeekView)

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

        fun regRow1Chip(chip: IconChipView, baseDp: Float): IconChipView {
            scalableRow1Chips.add(chip to baseDp)
            return chip
        }
        fun regRow2Chip(chip: IconChipView, baseDp: Float): IconChipView {
            scalableRow2Chips.add(chip to baseDp)
            return chip
        }
        fun regPill(pill: TextView, compact: Boolean): TextView {
            scalableMiniPills.add(pill to compact)
            return pill
        }
        fun makePinnedDivider(): View = View(uiContext).apply {
            setBackgroundColor(0x2E94A3B8)
            layoutParams = LinearLayout.LayoutParams((1 * dp).toInt().coerceAtLeast(1), (18 * dp).toInt()).apply {
                marginStart = (3 * dp).toInt()
                marginEnd = (3 * dp).toInt()
            }
        }

        // ROW 1: Horizontally scrollable core brushes + ALWAYS-PINNED Minimize & Close on the right
        val row1 = LinearLayout(uiContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val row1Content = LinearLayout(uiContext).apply {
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
            setOnClickListener { togglePrimaryMode() }
        }
        row1Content.addView(modePill)

        val restTint = 0xFFD1D5DB.toInt()
        val mutedTint = 0xFF94A3B8.toInt()

        penChip = regRow1Chip(IconChipView(uiContext, IconChipView.IconType.PEN, restTint, 0xFF38BDF8.toInt(), chipDp = chipSizeDp).apply {
            setOnClickListener { selectBrush(BrushType.PEN) }
        }, chipSizeDp)
        row1Content.addView(penChip)

        hiChip = regRow1Chip(IconChipView(uiContext, IconChipView.IconType.HIGHLIGHTER, restTint, 0xFFFACC15.toInt(), chipDp = chipSizeDp).apply {
            setOnClickListener { selectBrush(BrushType.HIGHLIGHTER) }
        }, chipSizeDp)
        row1Content.addView(hiChip)

        arrowChip = regRow1Chip(IconChipView(uiContext, IconChipView.IconType.ARROW, restTint, 0xFF38BDF8.toInt(), chipDp = chipSizeDp).apply {
            setOnClickListener { selectBrush(BrushType.ARROW) }
        }, chipSizeDp)
        row1Content.addView(arrowChip)

        eraserChip = regRow1Chip(IconChipView(uiContext, IconChipView.IconType.ERASER, restTint, 0xFFFB7185.toInt(), chipDp = chipSizeDp).apply {
            setOnClickListener { selectBrush(BrushType.ERASER) }
        }, chipSizeDp)
        row1Content.addView(eraserChip)

        lassoChip = regRow1Chip(IconChipView(uiContext, IconChipView.IconType.LASSO, restTint, 0xFFA78BFA.toInt(), chipDp = chipSizeDp).apply {
            setOnClickListener { selectBrush(BrushType.LASSO) }
        }, chipSizeDp)
        row1Content.addView(lassoChip)

        pasteChip = regRow1Chip(IconChipView(uiContext, IconChipView.IconType.PASTE, restTint, 0xFF34D399.toInt(), chipDp = chipSizeDp).apply {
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
        }, chipSizeDp)
        row1Content.addView(pasteChip)

        colorChip = regRow1Chip(IconChipView(uiContext, IconChipView.IconType.COLOR_DOT, canvasView.activeColor, chipDp = chipSizeDp).apply {
            setOnClickListener { setPopoverVisible(!popoverOpen) }
        }, chipSizeDp)
        row1Content.addView(colorChip)

        eyedropperChip = regRow1Chip(IconChipView(uiContext, IconChipView.IconType.EYEDROPPER, restTint, canvasView.activeColor, chipDp = chipSizeDp).apply {
            contentDescription = "Pick any color on screen"
            setOnClickListener { launchLiveScreenEyedropper() }
        }, chipSizeDp)
        row1Content.addView(eyedropperChip)

        // Promoted EYE (Hide/Show Writing) directly onto Row 1
        eyeChip = regRow1Chip(IconChipView(uiContext, IconChipView.IconType.EYE_VISIBLE, restTint, 0xFFFACC15.toInt(), chipDp = chipSizeDp).apply {
            setOnClickListener { setInkHidden(!canvasView.inkHidden) }
        }, chipSizeDp)
        row1Content.addView(eyeChip)

        // Promoted 1-Tap SAVE (Tap = Composite Shot, Long-press = Export All Pages PDF)
        primarySaveChip = regRow1Chip(IconChipView(uiContext, IconChipView.IconType.COMPOSITE_SHOT, restTint, 0xFF34D399.toInt(), chipDp = chipSizeDp).apply {
            setOnClickListener { triggerPrimarySave() }
            setOnLongClickListener {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                triggerExportAllPagesPdf()
                true
            }
        }, chipSizeDp)
        row1Content.addView(primarySaveChip)

        row1Scroll = HorizontalScrollView(uiContext).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            addView(row1Content)
        }
        row1.addView(row1Scroll)
        row1.addView(makePinnedDivider())

        // ALWAYS-PINNED Labeled Minimize pill (v14.2.0): unmistakable 1-tap Edge Sidebar, Long-press = Mini-Orb
        val minimizeBtn = regPill(makeMiniPillBtn(
            label = if (compactDock) "\u2014" else "\u2014 Min",
            textColorHex = 0xFFBAE6FD.toInt(),
            bgColorHex = 0x2938BDF8.toInt(),
            strokeColorHex = 0x7738BDF8.toInt(),
            compact = compactDock
        ) {
            hideTopBarToEdge(true)
        }.apply {
            contentDescription = "Minimize toolbar to edge (long-press for mini-orb)"
            setOnLongClickListener {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                toggleCollapseToOrb(true)
                true
            }
        }, compactDock)
        row1.addView(minimizeBtn)

        val closeBtn = regRow1Chip(IconChipView(uiContext, IconChipView.IconType.CLOSE_X, mutedTint, 0xFFFB7185.toInt(), chipDp = chipSizeDp - 0.5f).apply {
            contentDescription = "Close InkGlass"
            setOnClickListener { onCloseRequested() }
        }, chipSizeDp - 0.5f)
        row1.addView(closeBtn)

        // ROW 2: Horizontally scrollable notebook/AI/utility strip + ALWAYS-PINNED Resize Handle
        val row2 = LinearLayout(uiContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((2 * dp).toInt(), (4 * dp).toInt(), (2 * dp).toInt(), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val row2Content = LinearLayout(uiContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        prevPageBtn = regPill(makeMiniPillBtn("‹", restTint, ObsidianGlass.BG_SURFACE, ObsidianGlass.BORDER_SUBTLE, compact = compactDock) { prevPage() }, compactDock)
        pageCounterBtn = regPill(makeMiniPillBtn("1/1", ObsidianGlass.TEXT_PRIMARY, ObsidianGlass.BG_SURFACE, ObsidianGlass.BORDER_SUBTLE, compact = compactDock) {
            setPageManagerVisible(!pageManagerOpen)
        }, compactDock)
        nextPageBtn = regPill(makeMiniPillBtn("›", restTint, ObsidianGlass.BG_SURFACE, ObsidianGlass.BORDER_SUBTLE, compact = compactDock) { nextPage() }, compactDock)
        newPageBtn = regPill(makeMiniPillBtn("+Pg", ObsidianGlass.TEXT_PRIMARY, ObsidianGlass.BG_SURFACE, ObsidianGlass.BORDER_SUBTLE, compact = compactDock) {
            addNewPage()
        }, compactDock)
        delPageRowBtn = regPill(makeMiniPillBtn("−Pg", 0xFFFCA5A5.toInt(), ObsidianGlass.BG_SURFACE, ObsidianGlass.BORDER_SUBTLE, compact = compactDock) {
            deleteCurrentPage()
        }, compactDock)

        row2Content.addView(prevPageBtn)
        row2Content.addView(pageCounterBtn)
        row2Content.addView(nextPageBtn)
        row2Content.addView(newPageBtn)
        row2Content.addView(delPageRowBtn)

        val row2ChipDp = if (compactDock) 22.5f else 24.5f
        undoChip = regRow2Chip(IconChipView(uiContext, IconChipView.IconType.UNDO, restTint, chipDp = row2ChipDp).apply {
            setOnClickListener { canvasView.undo() }
        }, row2ChipDp)
        row2Content.addView(undoChip)

        redoChip = regRow2Chip(IconChipView(uiContext, IconChipView.IconType.REDO, mutedTint, chipDp = row2ChipDp).apply {
            setOnClickListener { canvasView.redo() }
        }, row2ChipDp)
        row2Content.addView(redoChip)

        val clearChip = regRow2Chip(IconChipView(uiContext, IconChipView.IconType.CLEAR_TRASH, mutedTint, 0xFFFB7185.toInt(), chipDp = row2ChipDp).apply {
            setOnClickListener { canvasView.clearAll() }
        }, row2ChipDp)
        row2Content.addView(clearChip)

        zoomPillBtn = regPill(makeMiniPillBtn("Zoom", restTint, ObsidianGlass.BG_SURFACE, ObsidianGlass.BORDER_SUBTLE, compact = compactDock) {
            toggleZoomBox()
        }, compactDock)
        canvasView.autoCompactEnabled = InkSettings.isAutoCompactEnabled(uiContext)
        lateinit var fitPillBtn: TextView
        fun refreshFitPillStyle() {
            val on = canvasView.autoCompactEnabled
            fitPillBtn.setTextColor(if (on) 0xFF6EE7B7.toInt() else restTint)
            fitPillBtn.background = ObsidianGlass.surface(
                dp,
                fill = if (on) 0x2610B981.toInt() else ObsidianGlass.BG_SURFACE,
                border = if (on) 0x8034D399.toInt() else ObsidianGlass.BORDER_SUBTLE,
                radiusDp = 14f
            )
        }
        fitPillBtn = regPill(makeMiniPillBtn("Fit", restTint, ObsidianGlass.BG_SURFACE, ObsidianGlass.BORDER_SUBTLE, compact = compactDock) {
            val next = !canvasView.autoCompactEnabled
            canvasView.autoCompactEnabled = next
            InkSettings.setAutoCompactEnabled(uiContext, next)
            refreshFitPillStyle()
            android.widget.Toast.makeText(
                uiContext,
                if (next) "Auto-Fit ON: write big (>78dp), compacts after 1.5s" else "Auto-Fit OFF (long-press Fit to compact now)",
                android.widget.Toast.LENGTH_SHORT
            ).show()
        }.apply {
            setOnLongClickListener {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                val ok = canvasView.compactRecentClusterNow()
                if (!ok) {
                    android.widget.Toast.makeText(uiContext, "Nothing large enough to compact", android.widget.Toast.LENGTH_SHORT).show()
                }
                true
            }
        }, compactDock)
        refreshFitPillStyle()
        aiPillBtn = regPill(makeMiniPillBtn("AI", ObsidianGlass.BG_DEEP, ObsidianGlass.TEXT_PRIMARY, ObsidianGlass.TEXT_PRIMARY, compact = compactDock) {
            launchCircleToSolveAi()
        }.apply {
            setOnLongClickListener {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                launchDirectGeminiAppHandoff()
                true
            }
        }, compactDock)
        beamPillBtn = regPill(makeMiniPillBtn("Beam", ObsidianGlass.TEXT_PRIMARY, ObsidianGlass.BG_SURFACE, ObsidianGlass.BORDER_SUBTLE, compact = compactDock) {
            onBeamPillTap()
        }.apply {
            setOnLongClickListener {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                beamCurrentScreenOut()
                true
            }
        }, compactDock)
        val popUpPillBtn = regPill(makeMiniPillBtn("Pop", ObsidianGlass.TEXT_SECONDARY, ObsidianGlass.BG_SURFACE, ObsidianGlass.BORDER_SUBTLE, compact = compactDock) {
            PopUpLauncherOverlay.show(uiContext)
        }, compactDock)
        val ctsPillBtn = regPill(makeMiniPillBtn("CTS", ObsidianGlass.TEXT_PRIMARY, ObsidianGlass.BG_SURFACE, ObsidianGlass.BORDER_SUBTLE, compact = compactDock) {
            setPopoverVisible(false)
            setPageManagerVisible(false)
            CircleToSearchTrigger.launch(uiContext)
        }, compactDock)
        row2Content.addView(zoomPillBtn)
        row2Content.addView(fitPillBtn)
        row2Content.addView(aiPillBtn)
        row2Content.addView(ctsPillBtn)
        row2Content.addView(beamPillBtn)
        row2Content.addView(popUpPillBtn)

        row2Scroll = HorizontalScrollView(uiContext).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            addView(row2Content)
        }
        row2.addView(row2Scroll)
        row2.addView(makePinnedDivider())

        // ALWAYS-PINNED Free-Form Resize Handle: drag horizontally = width, vertically = scale, double-tap = reset
        dockResizeHandle = regRow2Chip(IconChipView(uiContext, IconChipView.IconType.RESIZE_HANDLE, ObsidianGlass.TEXT_SECONDARY, ObsidianGlass.TEXT_PRIMARY, chipDp = row2ChipDp).apply {
            contentDescription = "Resize floating bar (drag to resize, double-tap to reset)"
        }, row2ChipDp)
        attachDockResizeListener(dockResizeHandle)
        row2.addView(dockResizeHandle)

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
                    applyPickedColor(col, recordRecent = true, returnToDraw = false)
                }
            }
            swatchViews.add(sw)
            swatchRow.addView(sw)
        }
        popoverContainer.addView(swatchRow)

        // Pro Color Studio (v14.5.0): Live Screen Eyedropper + Variations + HSL/HEX + Pinned/Recent + Dynamic Ink
        proColorStudio = ProColorStudioView(
            uiContext = uiContext,
            appContext = context.applicationContext,
            onPickScreenRequested = { launchLiveScreenEyedropper() },
            onColorSelected = { col, recordRecent ->
                applyPickedColor(col, recordRecent = recordRecent, returnToDraw = false)
            },
            onDynamicInkToggled = { enabled ->
                canvasView.dynamicInkVariationEnabled = enabled
            },
            onToastBanner = { title, subtitle ->
                showStatusBanner(title, subtitle, durationMs = 1500L)
            }
        )
        popoverContainer.addView(proColorStudio)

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

        barScaleValueLabel = makeSliderValueLabel().apply {
            text = "${(dockScale * 100f).roundToInt()}%"
        }
        barScaleSlider = InkSliderView(uiContext, 0.75f, 1.40f, dockScale, ObsidianGlass.ACCENT_ICE) { v ->
            setDockSize(customDockWidthDp, v, persist = true)
        }
        val barSizeRow = makeSliderRow("BAR", barScaleSlider, barScaleValueLabel).apply {
            addView(makeMiniPillBtn("Reset", 0xFFBAE6FD.toInt(), 0x1F38BDF8.toInt(), 0x4438BDF8.toInt(), compact = true) {
                resetDockSize()
                showStatusBanner("Bar size reset", "Auto-fit width \u2022 100% scale", durationMs = 1200L)
            })
        }
        popoverContainer.addView(barSizeRow)

        // Writing & Eraser Safety Strip (v14.4.0): 1-tap control over S Pen barrel-button eraser (Scribble-to-Erase removed)
        if (stylusSplitCapable) {
            val safetyRow = LinearLayout(uiContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(0, (4 * dp).toInt(), 0, (4 * dp).toInt())
            }
            lateinit var spenBtnSafetyPill: TextView
            fun syncSpenBtnPill() {
                val btnOn = canvasView.spenButtonEraserEnabled
                spenBtnSafetyPill.text = if (btnOn) "S Pen Btn: ON" else "S Pen Btn: OFF"
                spenBtnSafetyPill.setTextColor(if (btnOn) 0xFFBAE6FD.toInt() else ObsidianGlass.TEXT_SECONDARY)
                (spenBtnSafetyPill.background as? GradientDrawable)?.apply {
                    setColor(if (btnOn) 0x2638BDF8.toInt() else ObsidianGlass.BG_SURFACE)
                    setStroke((0.8f * dp).toInt().coerceAtLeast(1), if (btnOn) 0x7738BDF8.toInt() else ObsidianGlass.BORDER_SUBTLE)
                }
            }
            spenBtnSafetyPill = makeMiniPillBtn("S Pen Btn: ON", 0xFFBAE6FD.toInt(), 0x2638BDF8.toInt(), 0x7738BDF8.toInt(), compact = true) {
                val next = !canvasView.spenButtonEraserEnabled
                canvasView.spenButtonEraserEnabled = next
                InkSettings.setSpenButtonEraserEnabled(context, next)
                syncSpenBtnPill()
                showStatusBanner(
                    if (next) "S Pen Button Eraser ON" else "S Pen Button Eraser OFF",
                    if (next) "Hold barrel button to erase (grip-slip guarded)" else "Barrel button ignored while writing",
                    durationMs = 1500L
                )
            }
            syncSpenBtnPill()
            safetyRow.addView(spenBtnSafetyPill)
            popoverContainer.addView(safetyRow)
        }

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

        val pdfAllBtn = makeMiniPillBtn("Export PDF", ObsidianGlass.BG_DEEP, ObsidianGlass.TEXT_PRIMARY, ObsidianGlass.TEXT_PRIMARY) {
            setPopoverVisible(false)
            triggerExportAllPagesPdf()
        }
        utilRow.addView(pdfAllBtn)

        val delPageBtn = makeMiniPillBtn("Delete page", 0xFFFCA5A5.toInt(), ObsidianGlass.BG_ELEVATED, 0x33EF4444) {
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

        // 4. Visual Page Manager Drawer (tap P1/N to manage, jump, duplicate, or delete any page)
        pageManagerContainer = LinearLayout(uiContext).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding((4 * dp).toInt(), (6 * dp).toInt(), (4 * dp).toInt(), (2 * dp).toInt())
        }
        pageManagerContainer.addView(View(uiContext).apply {
            setBackgroundColor(0x2A94A3B8)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (1 * dp).toInt()
            ).apply { bottomMargin = (6 * dp).toInt() }
        })
        val pmHeader = LinearLayout(uiContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((2 * dp).toInt(), 0, (2 * dp).toInt(), (5 * dp).toInt())
        }
        pmHeader.addView(TextView(uiContext).apply {
            text = "Pages"
            textSize = 11f
            paint.isFakeBoldText = true
            setTextColor(ObsidianGlass.TEXT_SECONDARY)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        pmHeader.addView(makeMiniPillBtn("+ New page", ObsidianGlass.TEXT_PRIMARY, ObsidianGlass.BG_ELEVATED, ObsidianGlass.BORDER_SUBTLE) {
            addNewPage()
        })
        pmHeader.addView(makeMiniPillBtn("Done", 0xFFE2E8F0.toInt(), ObsidianGlass.BG_SURFACE, ObsidianGlass.BORDER_SUBTLE) {
            setPageManagerVisible(false)
        })
        pageManagerContainer.addView(pmHeader)

        pageManagerList = LinearLayout(uiContext).apply {
            orientation = LinearLayout.VERTICAL
        }
        val pmScroll = ScrollView(uiContext).apply {
            isVerticalScrollBarEnabled = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            addView(pageManagerList)
        }
        pageManagerContainer.addView(pmScroll)

        fullDockLayout.addView(row1)
        fullDockLayout.addView(row2)
        fullDockLayout.addView(popoverContainer)
        fullDockLayout.addView(pageManagerContainer)

        wrapper.addView(
            fullDockLayout,
            FrameLayout.LayoutParams(
                effectiveDockWidthPx(screenBounds.width()),
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )
        wrapper.addView(miniOrbView)
        wrapper.addView(edgePeekView)
        applyDockScaleAndWidth(boundsWOverride = screenBounds.width())
        return wrapper
    }

    fun setPageManagerVisible(open: Boolean) {
        if (open && popoverOpen) setPopoverVisible(false)
        pageManagerOpen = open
        pageManagerContainer.visibility = if (open) View.VISIBLE else View.GONE
        if (open) rebuildPageManagerRows()
        if (isAttached) wm.updateViewLayout(toolbarView, toolbarParams)
    }

    private fun rebuildPageManagerRows() {
        if (!::pageManagerList.isInitialized) return
        saveCurrentPageToMemory()
        pageManagerList.removeAllViews()
        val count = getPageCount()
        for (i in 0 until count) {
            val isActive = (i == currentPageIndex)
            val strokeCnt = sheets[pageKey(currentScope, i)]?.size ?: 0
            val row = LinearLayout(uiContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((8 * dp).toInt(), (5 * dp).toInt(), (6 * dp).toInt(), (5 * dp).toInt())
                background = GradientDrawable().apply {
                    setColor(if (isActive) 0x2638BDF8.toInt() else ObsidianGlass.BG_SURFACE)
                    cornerRadius = 10 * dp
                    setStroke((1 * dp).toInt(), if (isActive) 0x8838BDF8.toInt() else ObsidianGlass.BORDER_SUBTLE)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (4 * dp).toInt() }
                setOnClickListener {
                    switchToPage(i)
                    setPageManagerVisible(false)
                }
            }
            val meta = if (strokeCnt == 0) "Blank" else "$strokeCnt stroke${if (strokeCnt == 1) "" else "s"}"
            row.addView(TextView(uiContext).apply {
                text = "Page ${i + 1}  •  $meta" + if (isActive) "  (Active)" else ""
                textSize = 11.5f
                paint.isFakeBoldText = isActive
                setTextColor(if (isActive) 0xFFF8FAFC.toInt() else 0xFFCBD5E1.toInt())
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(makeMiniPillBtn("Dup", 0xFFBAE6FD.toInt(), 0x1F38BDF8.toInt(), 0x4438BDF8.toInt()) {
                duplicatePageAt(i)
            })
            row.addView(makeMiniPillBtn("Del", 0xFFFCA5A5.toInt(), 0x29FB7185.toInt(), 0x66FB7185.toInt()) {
                deletePageAt(i)
            })
            pageManagerList.addView(row)
        }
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
        canvasParams.alpha = OverlayCoexistenceProtocol.passthroughAlphaFor(canvasParams.type, touchable = !isPassthrough)
        activeCanvasWm.updateViewLayout(canvasContainer, canvasParams)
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
            if (isAttached) activeCanvasWm.updateViewLayout(canvasContainer, canvasParams)
        }
    }

    /**
     * Temporarily hides all InkGlass overlay layers (View.GONE) when a sensitive system window
     * (Media Picker, PackageInstaller, PermissionController, Play Protect) enters foreground so
     * Android 17's tapjacking InputDispatcher never blocks taps, while preserving all strokes in memory.
     */
    fun setSensitiveYield(yielded: Boolean) {
        if (!isAttached || sensitiveYieldActive == yielded) return
        sensitiveYieldActive = yielded
        handler.post {
            if (!isAttached) return@post
            val vis = if (yielded) View.GONE else View.VISIBLE
            if (::canvasContainer.isInitialized) canvasContainer.visibility = vis
            if (::toolbarView.isInitialized) toolbarView.visibility = vis
            if (yielded) {
                setPopoverVisible(false)
                setPageManagerVisible(false)
            }
        }
    }

    private fun syncCanvasWindowTypeForForegroundApp(pkg: String) {
        if (!isAttached || isGlassPad || a11yWm == null) return
        if (windowType != WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY) return
        val wantTrusted = OverlayCoexistenceProtocol.needsTrustedPassthrough(pkg)
        if (wantTrusted == canvasUsingTrustedA11yType) return
        handler.post {
            if (!isAttached || isGlassPad || wantTrusted == canvasUsingTrustedA11yType) return@post
            val targetType = if (wantTrusted) WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY else windowType
            val targetWm = if (wantTrusted) a11yWm else wm
            val prevWm = activeCanvasWm
            val prevType = canvasParams.type
            runCatching { prevWm.removeViewImmediate(canvasContainer) }
            canvasParams.type = targetType
            canvasParams.alpha = OverlayCoexistenceProtocol.passthroughAlphaFor(targetType, touchable = !isPassthrough)
            val reattached = runCatching {
                targetWm.addView(canvasContainer, canvasParams)
                true
            }.getOrDefault(false)
            if (reattached) {
                activeCanvasWm = targetWm
                canvasUsingTrustedA11yType = wantTrusted
            } else {
                canvasParams.type = prevType
                canvasParams.alpha = OverlayCoexistenceProtocol.passthroughAlphaFor(prevType, touchable = !isPassthrough)
                runCatching { prevWm.addView(canvasContainer, canvasParams) }
            }
        }
    }

    fun onForegroundAppChanged(pkg: String) {
        currentForegroundPkg = pkg
        syncCanvasWindowTypeForForegroundApp(pkg)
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
        InkSheetStore.saveSheetsAsync(uiContext, sheets, scopePageCounts)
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
        val lectureCount = LecturePdfStore.pageCount(uiContext)
        if (lectureCount > 0) {
            canvasView.triggerShutterFlash()
            LecturePdfStore.exportLecturePdfAsync(uiContext, clearAfterExport = false) { res ->
                showCaptureHud(res)
            }
            return
        }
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

    private fun showStatusBanner(title: String, subtitle: String = "InkGlass", durationMs: Long? = null) {
        showCaptureHud(
            result = ExportResult(ok = true, title = title, subtitle = subtitle, contentUri = null),
            durationMs = durationMs
        )
    }

    private fun showStatusBannerWithUndo(title: String, subtitle: String, onUndo: () -> Unit) {
        showCaptureHud(
            result = ExportResult(ok = true, title = title, subtitle = subtitle, contentUri = null),
            cutoutBg = null,
            undoAction = onUndo
        )
    }

    fun showCaptureHud(
        result: ExportResult,
        cutoutBg: Bitmap? = null,
        undoAction: (() -> Unit)? = null,
        durationMs: Long? = null
    ) {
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
                if (result.mimeType.startsWith("image/")) {
                    val snapCount = LecturePdfStore.pageCount(uiContext)
                    val pdfLabel = if (snapCount > 0) "+ PDF ($snapCount)" else "+ PDF"
                    addHudBtn(pdfLabel, 0xFF10B981.toInt(), 0xFF040812.toInt()) {
                        hideCaptureHud()
                        LecturePdfStore.appendUriPageAsync(uiContext, uri) { ok, total, err ->
                            if (ok) {
                                showStatusBanner(
                                    "Added to Lecture PDF ($total p)",
                                    "Long-press Save when ready to build PDF",
                                    durationMs = 2600L
                                )
                            } else {
                                showCaptureHud(ExportResult(false, "Could not add page", err ?: "Append failed"))
                            }
                        }
                    }
                }
                if (InkExporter.isSamsungNotesInstalled(uiContext)) {
                    addHudBtn("+ NOTES", 0xFFF59E0B.toInt(), 0xFF040812.toInt()) {
                        hideCaptureHud()
                        InkExporter.sendToSamsungNotes(uiContext, uri, result.mimeType)
                    }
                }
                addHudBtn("SHARE", 0xFF38BDF8.toInt(), 0xFF040812.toInt()) {
                    hideCaptureHud()
                    InkExporter.shareUri(uiContext, uri, result.mimeType)
                }
                addHudBtn("OPEN", 0xFF1E293B.toInt(), 0xFFF8FAFC.toInt()) {
                    hideCaptureHud()
                    InkExporter.openUri(uiContext, uri, result.mimeType)
                }
            }
            if (undoAction != null) {
                addHudBtn("UNDO", 0xFFFACC15.toInt(), 0xFF040812.toInt()) {
                    hideCaptureHud()
                    undoAction.invoke()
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
                handler.postDelayed(dismissHudRunnable, durationMs ?: if (result.contentUri != null || undoAction != null) 5000L else 2400L)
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
        if (stylusSplitCapable && !isGlassPad && spenStandby) {
            setStylusStandby(false)
        } else if (!stylusSplitCapable && isPassthrough) {
            setCanvasTouchable(true)
        }
        if (canvasView.inkHidden) setInkHidden(false)
        val b = wm.currentWindowMetrics.bounds
        var targetBoxRef: ZoomTargetBoxView? = null
        var targetLpRef: WindowManager.LayoutParams? = null
        val zb = ZoomBoxStripView(
            context = uiContext,
            canvasView = canvasView,
            onTargetChanged = { rect ->
                canvasView.zoomTargetRect = rect
                val tb = targetBoxRef
                val tlp = targetLpRef
                if (rect != null && tb != null && tlp != null) {
                    tlp.x = rect.left.roundToInt()
                    tlp.y = rect.top.roundToInt()
                    tlp.width = rect.width().roundToInt().coerceAtLeast((80 * dp).roundToInt())
                    tlp.height = rect.height().roundToInt().coerceAtLeast((36 * dp).roundToInt())
                    runCatching { wm.updateViewLayout(tb, tlp) }
                }
            },
            onClose = { hideZoomBox() }
        )
        zb.initializeForCanvas(b.width(), b.height())

        val tb = ZoomTargetBoxView(
            context = uiContext,
            getBounds = { zb.targetRect },
            getMaxCanvas = { Pair(b.width().toFloat(), b.height().toFloat()) },
            onRectMovedOrResized = { newRect -> zb.setTargetRectFromUser(newRect) }
        )
        val tlp = WindowManager.LayoutParams(
            zb.targetRect.width().roundToInt().coerceAtLeast((80 * dp).roundToInt()),
            zb.targetRect.height().roundToInt().coerceAtLeast((36 * dp).roundToInt()),
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = zb.targetRect.left.roundToInt()
            y = zb.targetRect.top.roundToInt()
        }
        targetBoxRef = tb
        targetLpRef = tlp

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
            wm.addView(tb, tlp)
            zoomTargetBoxView = tb
            zoomTargetParams = tlp
            wm.addView(zb, lp)
            zoomBoxView = zb
            showStatusBanner("Zoom Box Ready", "Drag blue box anywhere to choose where to write", durationMs = 1800L)
        }
    }

    fun hideZoomBox() {
        canvasView.zoomTargetRect = null
        zoomTargetBoxView?.let { v ->
            runCatching { wm.removeViewImmediate(v) }
            zoomTargetBoxView = null
            zoomTargetParams = null
        }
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

    fun launchDirectGeminiAppHandoff() {
        if (aiCaptureInFlight) return
        aiCaptureInFlight = true
        setPopoverVisible(false)
        setPageManagerVisible(false)
        val sendBmp: (Bitmap) -> Unit = { bmp ->
            aiCaptureInFlight = false
            GeminiAppHandoff.sendToGeminiApp(
                uiContext,
                bmp,
                "Look at what is circled or written on my screen and help me with it."
            )
            runCatching { if (!bmp.isRecycled) bmp.recycle() }
        }
        val cap = onAiCaptureRequest
        if (cap != null) {
            cap.invoke { bmp -> sendBmp(bmp) }
        } else {
            sendBmp(renderInkOnlyBitmap())
        }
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
        if (aiCaptureInFlight) return
        aiCaptureInFlight = true
        setPopoverVisible(false)
        setPageManagerVisible(false)

        val showSheet: (Bitmap) -> Unit = { bmp ->
            aiCaptureInFlight = false
            if (!isAttached) {
                runCatching { if (!bmp.isRecycled) bmp.recycle() }
            } else {
                // Singleton guard: never stack a second sheet over an existing one
                hideAiSheet()
                val b = wm.currentWindowMetrics.bounds
                val fullW = (b.width() * 0.94f).toInt().coerceAtMost((560 * dp).toInt())
                val minTopY = (56 * dp).toInt()
                val maxTopY = (b.height() - (320 * dp).toInt()).coerceAtLeast(minTopY)
                val maxLeftX = (b.width() - fullW).coerceAtLeast(0)
                val initX = if (InkSettings.hasSavedAiSheetPosition(uiContext)) {
                    (InkSettings.getAiSheetXFrac(uiContext) * maxLeftX).toInt().coerceIn(0, maxLeftX)
                } else {
                    (maxLeftX / 2).coerceAtLeast(0)
                }
                val initY = if (InkSettings.hasSavedAiSheetPosition(uiContext)) {
                    (minTopY + InkSettings.getAiSheetYFrac(uiContext) * (maxTopY - minTopY)).toInt().coerceIn(minTopY, maxTopY)
                } else {
                    (b.height() * 0.14f).toInt().coerceIn(minTopY, maxTopY)
                }
                val lp = WindowManager.LayoutParams(
                    fullW,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    windowType,
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    x = initX
                    y = initY
                    softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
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
                        var restored = false
                        val safetyRestore = Runnable {
                            if (!restored && aiSheetView === sheet) {
                                restored = true
                                sheet.visibility = View.VISIBLE
                            }
                        }
                        handler.postDelayed(safetyRestore, 2500L)
                        sheet.postDelayed({
                            val capNow = onAiCaptureRequest
                            if (capNow != null) {
                                capNow.invoke { freshBmp ->
                                    handler.removeCallbacks(safetyRestore)
                                    restored = true
                                    if (aiSheetView === sheet) {
                                        sheet.visibility = View.VISIBLE
                                        deliverFresh(freshBmp)
                                    }
                                }
                            } else {
                                handler.removeCallbacks(safetyRestore)
                                restored = true
                                if (aiSheetView === sheet) {
                                    sheet.visibility = View.VISIBLE
                                    deliverFresh(renderInkOnlyBitmap())
                                }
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
                                lp.y = savedOrbY.coerceIn((44 * dp).toInt(), (boundsNow.height() - (80 * dp).toInt()).coerceAtLeast((44 * dp).toInt()))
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
                                lp.y = savedFullY.coerceIn((56 * dp).toInt(), (boundsNow.height() - (220 * dp).toInt()).coerceAtLeast((56 * dp).toInt()))
                            }
                        }
                        if (aiSheetView === sheet) {
                            runCatching { wm.updateViewLayout(sheet, lp) }
                        }
                    },
                    onDragBy = { dx, dy ->
                        val boundsNow = wm.currentWindowMetrics.bounds
                        val maxX = (boundsNow.width() - (sheet.width.coerceAtLeast((48 * dp).toInt()))).coerceAtLeast(0)
                        val minY = (44 * dp).toInt()
                        val maxY = (boundsNow.height() - (110 * dp).toInt()).coerceAtLeast(minY)
                        lp.x = (lp.x + dx).coerceIn(0, maxX)
                        lp.y = (lp.y + dy).coerceIn(minY, maxY)
                        if (aiSheetView === sheet) {
                            runCatching { wm.updateViewLayout(sheet, lp) }
                        }
                    },
                    onDragStart = { lp.x to lp.y },
                    onDragMove = { startX, startY, totalDx, totalDy ->
                        val boundsNow = wm.currentWindowMetrics.bounds
                        val maxX = (boundsNow.width() - (sheet.width.coerceAtLeast((48 * dp).toInt()))).coerceAtLeast(0)
                        val minY = (44 * dp).toInt()
                        val maxY = (boundsNow.height() - (110 * dp).toInt()).coerceAtLeast(minY)
                        lp.x = (startX + totalDx).coerceIn(0, maxX)
                        lp.y = (startY + totalDy).coerceIn(minY, maxY)
                        if (aiSheetView === sheet) {
                            runCatching { wm.updateViewLayout(sheet, lp) }
                        }
                    },
                    onDragEnd = {
                        if (currentState == AiResultSheetView.SheetState.FULL) {
                            val boundsNow = wm.currentWindowMetrics.bounds
                            val maxX = (boundsNow.width() - (sheet.width.coerceAtLeast((48 * dp).toInt()))).coerceAtLeast(1)
                            val minY = (44 * dp).toInt()
                            val maxY = (boundsNow.height() - (110 * dp).toInt()).coerceAtLeast(minY + 1)
                            savedFullX = lp.x
                            savedFullY = lp.y
                            InkSettings.saveAiSheetPosition(
                                uiContext,
                                lp.x.toFloat() / maxX.toFloat(),
                                (lp.y - minY).toFloat() / (maxY - minY).toFloat()
                            )
                        }
                    }
                )
                runCatching {
                    wm.addView(sheet, lp)
                    aiSheetView = sheet
                    sheet.post { sheet.requestFocus() }
                }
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
        aiCaptureInFlight = false
        aiSheetView?.let { v ->
            aiSheetView = null
            v.dispose()
            runCatching { wm.removeViewImmediate(v) }
        }
    }


    fun hideBeamSheet() {
        beamSheetView?.let { v ->
            beamSheetView = null
            runCatching { wm.removeViewImmediate(v) }
        }
    }

    private fun pollBeamMetaAsync(allowAutoReceive: Boolean = InkSettings.isBeamAutoReceiveEnabled(uiContext)) {
        beamIo.execute {
            val wasConnected = (lastBeamConnected == true)
            val probe = InkBeamClient.probeStatus(uiContext)
            val nowConnected = (probe.state == InkBeamClient.ConnState.CONNECTED)
            lastBeamConnected = nowConnected
            if (nowConnected) {
                consecutiveBeamFailures = 0
                val reconnected = !wasConnected && lastBeamTransport.isNotBlank()
                lastBeamTransport = probe.transportLabel
                handler.post {
                    if (isAttached) {
                        updateBeamPillAppearance(hasPhoto = canvasView.hasBackdropPhoto())
                        beamSheetView?.applyProbeResult(probe)
                        if (reconnected && beamSheetView != null) {
                            showStatusBanner("Beam Reconnected", "Live via ${probe.transportLabel} (${probe.latencyMs}ms)", durationMs = 1500L)
                        }
                    }
                }
            } else {
                consecutiveBeamFailures = (consecutiveBeamFailures + 1).coerceAtMost(10)
                handler.post {
                    if (isAttached) {
                        updateBeamPillAppearance(hasPhoto = canvasView.hasBackdropPhoto())
                        beamSheetView?.applyProbeResult(probe)
                    }
                }
            }
            if (!allowAutoReceive) return@execute
            val meta = probe.meta ?: return@execute
            if (!shouldAutoReceiveBeam(
                    metaId = meta.id,
                    lastLoadedId = lastLoadedBeamId,
                    metaTsMs = meta.ts,
                    attachedAtMs = overlayAttachedAtMs,
                    metaSizeBytes = meta.size.toLong(),
                    metaDevice = meta.device,
                    localDevice = InkBeamClient.deviceLabel()
                )
            ) {
                if (meta.id.isNotBlank() && meta.id != lastLoadedBeamId) {
                    lastLoadedBeamId = meta.id
                    InkSettings.setLastLoadedBeamId(uiContext, meta.id)
                }
                return@execute
            }
            val fetched = InkBeamClient.fetchLatestBitmapDetailed(uiContext)
            if (!fetched.ok || fetched.bitmap == null || fetched.meta == null) return@execute
            if (fetched.bitmap.width < 64 || fetched.bitmap.height < 64) {
                fetched.bitmap.recycle()
                lastLoadedBeamId = fetched.meta.id
                InkSettings.setLastLoadedBeamId(uiContext, fetched.meta.id)
                return@execute
            }
            lastLoadedBeamId = fetched.meta.id
            InkSettings.setLastLoadedBeamId(uiContext, fetched.meta.id)
            handler.post {
                if (!isAttached) {
                    fetched.bitmap.recycle()
                    return@post
                }
                canvasView.setBackdropPhoto(fetched.bitmap, fetched.meta.device)
                if (canvasView.inkHidden) setInkHidden(false)
                updateBeamPillAppearance(hasPhoto = true)
                beamSheetView?.showActionResult(
                    ok = true,
                    badge = "Received · ${fetched.transportLabel}",
                    detail = "Photo from ${fetched.meta.device} loaded on canvas"
                )
                showStatusBanner("⚡ Photo received", "From ${fetched.meta.device} via ${fetched.transportLabel}")
            }
        }
    }

    private fun onBeamPillTap() {
        if (beamSheetView != null) {
            hideBeamSheet()
            return
        }
        if (!isAttached) return
        setPopoverVisible(false)
        setPageManagerVisible(false)

        val b = wm.currentWindowMetrics.bounds
        val panelW = (b.width() * 0.90f).toInt().coerceAtMost((440 * dp).toInt())
        val minY = (56 * dp).toInt()
        val maxY = (b.height() - (220 * dp).toInt()).coerceAtLeast(minY)
        val lp = WindowManager.LayoutParams(
            panelW,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = ((b.width() - panelW) / 2).coerceAtLeast(0)
            y = (b.height() * 0.18f).toInt().coerceIn(minY, maxY)
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }

        lateinit var panel: BeamStudioSheetView
        panel = BeamStudioSheetView(
            context = uiContext,
            hasBackdropPhoto = { canvasView.hasBackdropPhoto() },
            onSendScreen = { beamCurrentScreenOut() },
            onReceivePhoto = { receiveLatestBeamIntoCanvas() },
            onClearPhoto = { clearBeamedBackdrop() },
            onProbeRelay = { probeBeamRelayAsync() },
            onAutoReceiveToggled = { enabled ->
                showStatusBanner(
                    if (enabled) "Auto-Receive ON" else "Auto-Receive OFF",
                    if (enabled) "Incoming peer photos appear automatically" else "Tap Receive manually to pull photos"
                )
            },
            onRelayUrlSaved = { saved ->
                showStatusBanner(
                    "Beam Relay Saved",
                    if (saved.isBlank()) "Using auto-discovery (ADB / LAN / Tailscale)" else saved
                )
                probeBeamRelayAsync()
            },
            onClose = { hideBeamSheet() },
            onDragStart = { lp.x to lp.y },
            onDragMove = { startX, startY, totalDx, totalDy ->
                val boundsNow = wm.currentWindowMetrics.bounds
                val maxX = (boundsNow.width() - (panel.width.coerceAtLeast((80 * dp).toInt()))).coerceAtLeast(0)
                val minTop = (44 * dp).toInt()
                val maxTop = (boundsNow.height() - (110 * dp).toInt()).coerceAtLeast(minTop)
                lp.x = (startX + totalDx).coerceIn(0, maxX)
                lp.y = (startY + totalDy).coerceIn(minTop, maxTop)
                if (beamSheetView === panel) {
                    runCatching { wm.updateViewLayout(panel, lp) }
                }
            }
        )
        runCatching {
            wm.addView(panel, lp)
            beamSheetView = panel
            panel.post { panel.requestFocus() }
        }
        probeBeamRelayAsync()
    }

    private fun probeBeamRelayAsync() {
        beamSheetView?.setSearching("Checking ADB Tunnel, LAN Wi-Fi & Tailscale (:18802)…")
        beamIo.execute {
            val probe = InkBeamClient.probeStatus(uiContext)
            lastBeamConnected = (probe.state == InkBeamClient.ConnState.CONNECTED)
            handler.post {
                if (!isAttached) return@post
                updateBeamPillAppearance(hasPhoto = canvasView.hasBackdropPhoto())
                beamSheetView?.applyProbeResult(probe)
            }
        }
    }

    private fun clearBeamedBackdrop() {
        canvasView.clearBackdropPhoto()
        updateBeamPillAppearance(hasPhoto = false)
        beamSheetView?.showActionResult(
            ok = true,
            badge = "Photo Cleared",
            detail = "Canvas backdrop cleared — ready to draw or receive a new photo"
        )
        showStatusBanner("Photo cleared", "Canvas backdrop removed")
    }

    private fun receiveLatestBeamIntoCanvas() {
        if (beamBusy) return
        beamBusy = true
        beamSheetView?.setBusyAction("Receiving…", "Fetching latest beamed photo from relay…")
        showStatusBanner("⚡ Checking InkBeam…", "Fetching latest photo")
        beamIo.execute {
            val res = InkBeamClient.fetchLatestBitmapDetailed(uiContext)
            lastBeamConnected = res.ok || res.baseUrl.isNotBlank()
            beamBusy = false
            handler.post {
                if (!isAttached) {
                    res.bitmap?.recycle()
                    return@post
                }
                if (res.ok && res.bitmap != null && res.meta != null) {
                    lastLoadedBeamId = res.meta.id
                    canvasView.setBackdropPhoto(res.bitmap, res.meta.device)
                    if (canvasView.inkHidden) setInkHidden(false)
                    updateBeamPillAppearance(hasPhoto = true)
                    val kb = (res.meta.size + 512) / 1024
                    beamSheetView?.showActionResult(
                        ok = true,
                        badge = "Loaded · ${res.transportLabel}",
                        detail = "Loaded ${kb} KB photo from ${res.meta.device} onto canvas"
                    )
                    showStatusBanner("⚡ Photo loaded", "From ${res.meta.device} (${kb} KB)")
                } else {
                    updateBeamPillAppearance(hasPhoto = canvasView.hasBackdropPhoto())
                    beamSheetView?.showActionResult(
                        ok = false,
                        badge = if (res.baseUrl.isNotBlank()) "Connected · Empty" else "Error",
                        detail = res.errorReason
                    )
                    showStatusBanner("InkBeam", res.errorReason)
                }
            }
        }
    }

    private fun beamCurrentScreenOut() {
        if (beamBusy) return
        beamBusy = true
        beamSheetView?.setBusyAction("Beaming…", "Capturing screen + ink and sending to peer devices…")
        showStatusBanner("⚡ Beaming screen…", "Sending to peer InkGlass")
        val pushBmp: (Bitmap) -> Unit = { bmp ->
            beamIo.execute {
                val bytes = InkBeamClient.compressBitmapToJpeg(bmp, maxDim = 1920, quality = 85)
                runCatching { if (!bmp.isRecycled) bmp.recycle() }
                val res = InkBeamClient.pushBytesDetailed(uiContext, bytes)
                if (res.ok && res.meta != null) lastLoadedBeamId = res.meta.id
                lastBeamConnected = res.ok
                beamBusy = false
                handler.post {
                    if (!isAttached) return@post
                    updateBeamPillAppearance(hasPhoto = canvasView.hasBackdropPhoto())
                    val kb = (bytes.size + 512) / 1024
                    if (res.ok) {
                        beamSheetView?.showActionResult(
                            ok = true,
                            badge = "Beamed · ${res.transportLabel}",
                            detail = "Sent ${kb} KB to ${res.baseUrl} — ready on your other InkGlass device"
                        )
                        showStatusBanner("⚡ Beamed (${kb} KB)", "Sent via ${res.transportLabel}")
                    } else {
                        beamSheetView?.showActionResult(
                            ok = false,
                            badge = "Error · Send Failed",
                            detail = res.errorReason
                        )
                        showStatusBanner("InkBeam Error", res.errorReason)
                    }
                }
            }
        }
        val captureFn = onAiCaptureRequest
        if (captureFn != null) {
            toolbarView.visibility = View.INVISIBLE
            beamSheetView?.visibility = View.INVISIBLE
            val restoreUi = Runnable {
                if (isAttached && !sensitiveYieldActive) toolbarView.visibility = View.VISIBLE
                beamSheetView?.visibility = View.VISIBLE
            }
            handler.postDelayed(restoreUi, 2500L)
            handler.postDelayed({
                captureFn.invoke { captured ->
                    handler.removeCallbacks(restoreUi)
                    handler.post(restoreUi)
                    val composed = captured.copy(Bitmap.Config.ARGB_8888, true)
                    val c = Canvas(composed)
                    canvasView.renderStrokesToCanvas(c, canvasView.getStrokesSnapshot())
                    pushBmp(composed)
                }
            }, 60L)
        } else {
            val w = canvasView.width.coerceAtLeast(1)
            val h = canvasView.height.coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.drawColor(0xFF0E1117.toInt())
            canvasView.renderStrokesToCanvas(c, canvasView.getStrokesSnapshot())
            pushBmp(bmp)
        }
    }

    private fun updateBeamPillAppearance(hasPhoto: Boolean) {
        if (!::beamPillBtn.isInitialized) return
        val connected = lastBeamConnected
        beamPillBtn.text = when {
            hasPhoto -> "Beam ⬇"
            connected == true -> "Beam ●"
            connected == false -> "Beam !"
            else -> "Beam"
        }
        val strokeColor = when {
            hasPhoto -> 0xFF38BDF8.toInt()
            connected == true -> 0xFF22C55E.toInt()
            connected == false -> 0xFFFB7185.toInt()
            else -> ObsidianGlass.BORDER_SUBTLE
        }
        val fillColor = when {
            hasPhoto -> 0x2938BDF8.toInt()
            connected == true -> 0x1F22C55E.toInt()
            connected == false -> 0x22FB7185.toInt()
            else -> ObsidianGlass.BG_SURFACE
        }
        beamPillBtn.background = ObsidianGlass.surface(
            dp = dp,
            fill = fillColor,
            border = strokeColor,
            radiusDp = 999f
        )
    }


    companion object {
        @Volatile private var activeStylusDispatching = false
        @Volatile private var activeStylusRawX = 0f
        @Volatile private var activeStylusRawY = 0f

        fun effectiveRawX(ev: MotionEvent): Float = if (activeStylusDispatching) activeStylusRawX else ev.rawX
        fun effectiveRawY(ev: MotionEvent): Float = if (activeStylusDispatching) activeStylusRawY else ev.rawY

        const val BEAM_AUTO_RECEIVE_FRESH_WINDOW_MS = 10_000L
        const val BEAM_AUTO_RECEIVE_MIN_BYTES = 1024L

        /**
         * Pure-Kotlin guard preventing stale, already-loaded, self-sent, or tiny test-probe
         * relay images from hijacking InkGlass when the overlay opens (e.g. via Volume Up+Down).
         */
        fun shouldAutoReceiveBeam(
            metaId: String,
            lastLoadedId: String,
            metaTsMs: Long,
            attachedAtMs: Long,
            metaSizeBytes: Long,
            metaDevice: String,
            localDevice: String
        ): Boolean {
            if (metaId.isBlank() || metaId == lastLoadedId) return false
            if (metaDevice.equals(localDevice, ignoreCase = true)) return false
            if (metaSizeBytes in 1L until BEAM_AUTO_RECEIVE_MIN_BYTES) return false
            if (metaTsMs > 0L && attachedAtMs > 0L && metaTsMs < attachedAtMs - BEAM_AUTO_RECEIVE_FRESH_WINDOW_MS) {
                return false
            }
            return true
        }
    }
}
