package com.dualplane.inkglass.overlay

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import com.dualplane.inkglass.InkSettings
import com.dualplane.inkglass.export.ExportResult
import com.dualplane.inkglass.export.InkExporter
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Optional AccessibilityService (InkGlass v6.0.0) unlocking:
 * 1. Android 14-17 simultaneous S Pen writing + finger passthrough via setMotionEventSources(SOURCE_STYLUS)
 * 2. Trusted TYPE_ACCESSIBILITY_OVERLAY (no 0.8f opacity cap for frosted glass)
 * 3. Zero-dialog composite screenshots via takeScreenshot() + Native Capture HUD + Circle-to-Solve AI
 * 4. Zero-Clutter Hardware Triggers (ZERO floating buttons when inactive):
 *    - Simultaneous Vol Up + Vol Down quick chord (<140ms) with transparent single-tap volume replay
 *    - Samsung S-Pen detach/insert broadcast (com.samsung.pen.INSERT, RECEIVER_EXPORTED)
 *    - Optional 16x16dp invisible corner TOOL_TYPE_STYLUS hover-wake on Tab S9 FE+
 */
class InkAccessibilityService : AccessibilityService() {

    enum class BindState { BOUND, ENABLED_NOT_BOUND, DISABLED }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var host: DualWindowOverlayHost? = null
    private var stylusCapturedByToolbar = false
    private var stylusYieldedToPeerOverlay = false
    private var lastForegroundPkg: String? = null
    @Volatile private var cachedSaliencyGrid: com.dualplane.inkglass.ink.ScreenSaliencyLayoutEngine.OccupancyGrid? = null
    @Volatile private var lastSaliencyCaptureMs: Long = 0L
    @Volatile private var saliencyCaptureInFlight: Boolean = false
    private val saliencyExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()

    // Simultaneous Vol Up + Vol Down Dual-Action Chord:
    //   - Quick tap (<420ms)  -> toggle InkGlass overlay
    //   - Hold (>=420ms)      -> fire God-Tier Native Circle to Search (zero misfire!)
    private var volUpDownMs = 0L
    private var volDownDownMs = 0L
    private var chordConsumed = false
    private var chordHoldFired = false
    private var chordHoldRunnable: Runnable? = null
    private var pendingReplayKey = 0
    private var pendingReplayRunnable: Runnable? = null
    private var volDownEraserArmed = false
    private var volDownArmRunnable: Runnable? = null

    // Optional 16x16dp invisible stylus hover-wake corner
    private var hoverCornerView: View? = null
    private var lastHoverWakeMs = 0L

    private val spenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != "com.samsung.pen.INSERT") return
            if (!InkSettings.isSpenDetachEnabled(this@InkAccessibilityService)) return
            val penInserted = intent.getBooleanExtra("penInsert", true)
            mainHandler.post {
                if (!penInserted && host == null) {
                    showOverlay(glassPad = false)
                } else if (penInserted && host != null) {
                    hideOverlay()
                }
            }
        }
    }
    private var spenReceiverRegistered = false

    private val ctsReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != CircleToSearchTrigger.ACTION_TRIGGER_CTS) return
            val delayMs = intent.getLongExtra(CircleToSearchLaunchActivity.EXTRA_DELAY_MS, 0L).coerceIn(0L, 1200L)
            val withHaptic = intent.getBooleanExtra("with_haptic", true)
            mainHandler.post {
                CircleToSearchTrigger.launch(applicationContext, delayMs = delayMs, withHaptic = withHaptic)
            }
        }
    }
    private var ctsReceiverRegistered = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        if (Build.VERSION.SDK_INT >= 34) {
            runCatching {
                serviceInfo?.let { info ->
                    if (info.motionEventSources != 0) {
                        info.motionEventSources = 0
                        serviceInfo = info
                    }
                }
            }
        }
        registerSpenReceiver()
        registerCtsReceiver()
        syncStylusHoverCorner()
        instance = this
        isRunning = true
        notifyBindListeners()
        OverlayTileService.requestSync(this)
    }

    private fun registerSpenReceiver() {
        if (spenReceiverRegistered) return
        val filter = IntentFilter("com.samsung.pen.INSERT")
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(spenReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(spenReceiver, filter)
            }
            spenReceiverRegistered = true
        }
    }

    private fun registerCtsReceiver() {
        if (ctsReceiverRegistered) return
        val filter = IntentFilter(CircleToSearchTrigger.ACTION_TRIGGER_CTS)
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(ctsReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(ctsReceiver, filter)
            }
            ctsReceiverRegistered = true
        }
    }

    fun syncStylusHoverCorner() {
        val shouldAttach = hasHardwareStylus() && InkSettings.isStylusHoverWakeEnabled(this) && host == null
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        if (shouldAttach && hoverCornerView == null) {
            val dp = resources.displayMetrics.density
            val sizePx = (18 * dp).toInt()
            val v = View(this).apply {
                setOnHoverListener { _, ev ->
                    val isStylus = ev.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS
                    if (isStylus && ev.actionMasked == MotionEvent.ACTION_HOVER_ENTER) {
                        val now = SystemClock.uptimeMillis()
                        if (now - lastHoverWakeMs > 1200L) {
                            lastHoverWakeMs = now
                            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            showOverlay(glassPad = false)
                        }
                        true
                    } else false
                }
            }
            val lp = WindowManager.LayoutParams(
                sizePx,
                sizePx,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.END
                y = (42 * dp).toInt()
            }
            runCatching {
                wm.addView(v, lp)
                hoverCornerView = v
            }
        } else if (!shouldAttach && hoverCornerView != null) {
            runCatching { wm.removeViewImmediate(hoverCornerView) }
            hoverCornerView = null
        }
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code != KeyEvent.KEYCODE_VOLUME_UP && code != KeyEvent.KEYCODE_VOLUME_DOWN) {
            return super.onKeyEvent(event)
        }
        if (!InkSettings.isVolChordEnabled(this)) {
            return super.onKeyEvent(event)
        }

        val now = SystemClock.uptimeMillis()
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (chordConsumed) {
                    // Suppress key repeats while holding Vol Up + Vol Down chord for Circle to Search
                    return true
                }
                if (code == KeyEvent.KEYCODE_VOLUME_DOWN && volDownEraserArmed) {
                    return true
                }
                if (event.repeatCount > 0) {
                    // If overlay is visible and Volume Down is held, engage hardware barrel-button eraser!
                    if (code == KeyEvent.KEYCODE_VOLUME_DOWN && isOverlayVisible && host != null) {
                        cancelPendingReplay()
                        engageVolDownEraser()
                        return true
                    }
                    // Long-hold Volume Up or overlay hidden: normal volume adjust
                    cancelPendingReplay()
                    replayVolumeStep(code)
                    return true
                }
                if (code == KeyEvent.KEYCODE_VOLUME_UP) volUpDownMs = now else volDownDownMs = now
                val otherMs = if (code == KeyEvent.KEYCODE_VOLUME_UP) volDownDownMs else volUpDownMs
                if (otherMs > 0L && kotlin.math.abs(now - otherMs) <= VOL_CHORD_WINDOW_MS) {
                    chordConsumed = true
                    chordHoldFired = false
                    cancelPendingReplay()
                    disengageVolDownEraser()
                    scheduleChordHoldCts()
                    return true
                }
                chordConsumed = false
                // Phone-first Barrel Button Eraser: while overlay is visible, holding Vol Down switches to Eraser
                if (code == KeyEvent.KEYCODE_VOLUME_DOWN && isOverlayVisible && host != null) {
                    if (host?.canvasView?.isActivelyTouching == true) {
                        engageVolDownEraser()
                    } else {
                        scheduleVolDownEraserArm()
                    }
                    return true
                }
                // Wait briefly (145ms) for the second key; if not pressed, replay normal volume step cleanly
                scheduleReplay(code)
                return true
            }
            KeyEvent.ACTION_UP -> {
                if (code == KeyEvent.KEYCODE_VOLUME_UP) volUpDownMs = 0L else volDownDownMs = 0L
                if (chordConsumed) {
                    cancelChordHoldCts()
                    if (!chordHoldFired) {
                        chordHoldFired = true
                        mainHandler.post { toggleOverlay(glassPad = false) }
                    }
                    if (volUpDownMs == 0L && volDownDownMs == 0L) {
                        chordConsumed = false
                        chordHoldFired = false
                    }
                    return true
                }
                if (code == KeyEvent.KEYCODE_VOLUME_DOWN) {
                    if (volDownEraserArmed) {
                        disengageVolDownEraser()
                        return true
                    }
                    if (volDownArmRunnable != null) {
                        cancelVolDownEraserArm()
                        // Quick tap -> normal volume down step
                        replayVolumeStep(code)
                        return true
                    }
                }
                if (pendingReplayKey == code) {
                    cancelPendingReplay()
                    replayVolumeStep(code)
                }
                return true
            }
        }
        return super.onKeyEvent(event)
    }

    private fun scheduleReplay(keyCode: Int) {
        cancelPendingReplay()
        pendingReplayKey = keyCode
        val r = Runnable {
            if (!chordConsumed && pendingReplayKey == keyCode) {
                pendingReplayKey = 0
                replayVolumeStep(keyCode)
            }
        }
        pendingReplayRunnable = r
        mainHandler.postDelayed(r, VOL_CHORD_WINDOW_MS + 10L)
    }

    private fun cancelPendingReplay() {
        pendingReplayRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingReplayRunnable = null
        pendingReplayKey = 0
    }

    private fun scheduleChordHoldCts() {
        cancelChordHoldCts()
        val r = Runnable {
            chordHoldRunnable = null
            if (chordConsumed && !chordHoldFired && volUpDownMs > 0L && volDownDownMs > 0L) {
                chordHoldFired = true
                CircleToSearchTrigger.launch(this@InkAccessibilityService, delayMs = 0L, withHaptic = true)
            }
        }
        chordHoldRunnable = r
        mainHandler.postDelayed(r, VOL_CHORD_HOLD_CTS_MS)
    }

    private fun cancelChordHoldCts() {
        chordHoldRunnable?.let { mainHandler.removeCallbacks(it) }
        chordHoldRunnable = null
    }

    private fun scheduleVolDownEraserArm() {
        cancelVolDownEraserArm()
        val r = Runnable {
            volDownArmRunnable = null
            if (!chordConsumed && volDownDownMs > 0L && isOverlayVisible && host != null) {
                engageVolDownEraser()
            }
        }
        volDownArmRunnable = r
        mainHandler.postDelayed(r, 155L)
    }

    private fun cancelVolDownEraserArm() {
        volDownArmRunnable?.let { mainHandler.removeCallbacks(it) }
        volDownArmRunnable = null
    }

    private fun engageVolDownEraser() {
        cancelVolDownEraserArm()
        if (volDownEraserArmed) return
        volDownEraserArmed = true
        mainHandler.post { host?.setHardwareEraserHeld(true) }
    }

    private fun disengageVolDownEraser() {
        cancelVolDownEraserArm()
        if (!volDownEraserArmed) return
        volDownEraserArmed = false
        mainHandler.post { host?.setHardwareEraserHeld(false) }
    }

    private fun performUnderlyingScroll(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long) {
        val h = host ?: return
        val canGesture = (serviceInfo?.capabilities ?: 0) and AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES != 0
        if (!canGesture) {
            // Android restricted gesture capability on this service -> switch immediately to live 120Hz SCROLL mode!
            if (!h.isPassthrough) {
                h.toggleModeFromEdgePeek()
            }
            return
        }
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(70L, 320L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        h.setTemporaryPassthroughForGesture(true)
        mainHandler.postDelayed({
            val dispatched = runCatching {
                dispatchGesture(gesture, object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        mainHandler.post { host?.setTemporaryPassthroughForGesture(false) }
                    }
                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        mainHandler.post { host?.setTemporaryPassthroughForGesture(false) }
                    }
                }, null)
            }.getOrDefault(false)
            if (!dispatched) {
                h.setTemporaryPassthroughForGesture(false)
                if (!h.isPassthrough) {
                    h.toggleModeFromEdgePeek()
                }
            }
        }, 16L)
    }

    private fun replayVolumeStep(keyCode: Int) {
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val dir = if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
        runCatching {
            am.adjustSuggestedStreamVolume(dir, AudioManager.USE_DEFAULT_STREAM_TYPE, AudioManager.FLAG_SHOW_UI)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString()?.takeIf { it.isNotBlank() } ?: return
        val cls = event.className?.toString()
        if (pkg == packageName || pkg.contains("inputmethod")) return

        // Android 17 Tapjacking Auto-Yield: hide overlay instantly on Media Picker, PackageInstaller, Permissions
        if (OverlayCoexistenceProtocol.isSensitiveSystemWindow(pkg, cls)) {
            host?.setSensitiveYield(true)
            return
        }
        if (pkg == "com.android.systemui") return

        // Normal foreground app resumed -> restore overlay seamlessly & refresh saliency map silently
        host?.setSensitiveYield(false)
        if (pkg != lastForegroundPkg) {
            lastForegroundPkg = pkg
            host?.onForegroundAppChanged(pkg)
            cachedSaliencyGrid = null
            if (host?.isAttached == true) {
                mainHandler.postDelayed({ refreshSaliencyGridSilently(force = false) }, 320L)
            }
        }
    }

    /**
     * Returns the latest cached <15ms screen-saliency occupancy grid and triggers a silent
     * background refresh if stale (>4s) so Auto-Fit never blocks or flickers the UI.
     */
    fun getCachedSaliencyGrid(): com.dualplane.inkglass.ink.ScreenSaliencyLayoutEngine.OccupancyGrid? {
        val now = System.currentTimeMillis()
        val current = cachedSaliencyGrid
        if (current == null || (now - lastSaliencyCaptureMs) > 4000L) {
            refreshSaliencyGridSilently(force = false)
        }
        return current
    }

    fun refreshSaliencyGridSilently(force: Boolean = false) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val now = System.currentTimeMillis()
        if (!force && (now - lastSaliencyCaptureMs) < 3000L) return
        if (saliencyCaptureInFlight) return
        saliencyCaptureInFlight = true
        lastSaliencyCaptureMs = now
        val dm = resources.displayMetrics
        val sw = dm.widthPixels
        val sh = dm.heightPixels
        runCatching {
            takeScreenshot(Display.DEFAULT_DISPLAY, saliencyExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    runCatching {
                        screenshot.hardwareBuffer.use { hb ->
                            val hwBmp = Bitmap.wrapHardwareBuffer(hb, screenshot.colorSpace)
                            val soft = hwBmp?.copy(Bitmap.Config.ARGB_8888, false)
                            hwBmp?.recycle()
                            if (soft != null) {
                                cachedSaliencyGrid = com.dualplane.inkglass.ink.ScreenSaliencyLayoutEngine
                                    .fromBitmap(soft, sw, sh, System.currentTimeMillis())
                                soft.recycle()
                            }
                        }
                    }
                    saliencyCaptureInFlight = false
                }

                override fun onFailure(errorCode: Int) {
                    saliencyCaptureInFlight = false
                }
            })
        }.onFailure {
            saliencyCaptureInFlight = false
        }
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        hideOverlay()
        cleanupTriggers()
        isRunning = false
        instance = null
        notifyBindListeners()
        OverlayTileService.requestSync(this)
        return super.onUnbind(intent)
    }

    fun toggleOverlay(glassPad: Boolean = false) {
        if (host != null) {
            hideOverlay()
        } else {
            showOverlay(glassPad = glassPad)
        }
    }

    fun showOverlay(glassPad: Boolean) {
        if (host != null) {
            hideOverlay()
            return
        }
        runCatching { stopService(Intent(this, InkOverlayService::class.java)) }
        val stylusSplitCapable = Build.VERSION.SDK_INT >= 34 && hasHardwareStylus()
        val coexistentType = OverlayCoexistenceProtocol.resolveCoexistentWindowType(
            context = this,
            a11yAvailable = true
        )
        host = DualWindowOverlayHost(
            context = this,
            windowType = coexistentType,
            stylusSplitCapable = stylusSplitCapable,
            onCompositeScreenshotRequest = { captureCompositeScreenshot() },
            onAiCaptureRequest = { onCaptured -> captureCompositeBitmapForAi(onCaptured) },
            onPassthroughModeChanged = { passthrough, inGlassPad ->
                updateStylusInterception(enableStylusSplit = passthrough && !inGlassPad && stylusSplitCapable)
            },
            onCloseRequested = { hideOverlay() },
            onTwoFingerScrollRequest = { x1, y1, x2, y2, dur ->
                performUnderlyingScroll(x1, y1, x2, y2, dur)
            }
        ).also { h ->
            h.attach(glassPad)
            mainHandler.postDelayed({ refreshSaliencyGridSilently(force = true) }, 260L)
            lastForegroundPkg?.let { h.onForegroundAppChanged(it) }
            isOverlayVisible = true
            if (!glassPad && stylusSplitCapable) {
                h.setCanvasTouchable(false)
            }
        }
        syncStylusHoverCorner()
        OverlayTileService.requestSync(this)
    }

    fun hideOverlay() {
        disengageVolDownEraser()
        updateStylusInterception(enableStylusSplit = false)
        stylusCapturedByToolbar = false
        stylusYieldedToPeerOverlay = false
        host?.detach()
        host = null
        isOverlayVisible = false
        syncStylusHoverCorner()
        OverlayTileService.requestSync(this)
    }

    private fun hasHardwareStylus(): Boolean {
        return InputDevice.getDeviceIds().any { id ->
            val dev = InputDevice.getDevice(id) ?: return@any false
            dev.supportsSource(InputDevice.SOURCE_STYLUS) && !dev.isVirtual
        }
    }

    private fun updateStylusInterception(enableStylusSplit: Boolean) {
        if (Build.VERSION.SDK_INT < 34) return
        val info: AccessibilityServiceInfo = serviceInfo ?: return
        if (!enableStylusSplit) {
            if (info.motionEventSources != 0) {
                info.motionEventSources = 0
                runCatching { serviceInfo = info }
            }
            return
        }
        val sources = InputDevice.SOURCE_STYLUS
        if (info.motionEventSources != sources) {
            info.motionEventSources = sources
            val applied = runCatching { serviceInfo = info; true }.getOrDefault(false)
            if (!applied) {
                host?.setCanvasTouchable(true)
            }
        }
    }

    override fun onMotionEvent(event: MotionEvent) {
        val h = host ?: return
        if (!h.isPassthrough || h.isGlassPad) return
        val isStylus = event.isFromSource(InputDevice.SOURCE_STYLUS) ||
            event.getToolType(event.actionIndex) == MotionEvent.TOOL_TYPE_STYLUS ||
            event.getToolType(event.actionIndex) == MotionEvent.TOOL_TYPE_ERASER
        if (!isStylus) return

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stylusYieldedToPeerOverlay = OverlayCoexistenceProtocol.isPointInsidePeerOverlay(this, event.rawX, event.rawY)
                if (stylusYieldedToPeerOverlay) {
                    stylusCapturedByToolbar = false
                    return
                }
                stylusCapturedByToolbar = h.isPointInsideToolbar(event.rawX, event.rawY)
                if (stylusCapturedByToolbar) h.dispatchStylusToToolbar(event)
                else h.canvasView.handleInkMotionEvent(event, localCoords = false)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (stylusYieldedToPeerOverlay) {
                    stylusYieldedToPeerOverlay = false
                    return
                }
                if (stylusCapturedByToolbar) {
                    h.dispatchStylusToToolbar(event)
                    stylusCapturedByToolbar = false
                } else {
                    h.canvasView.handleInkMotionEvent(event, localCoords = false)
                }
            }
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_HOVER_EXIT -> {
                if (h.isPointInsideToolbar(event.rawX, event.rawY)) {
                    h.dispatchStylusHoverToToolbar(event)
                }
            }
            else -> {
                if (stylusYieldedToPeerOverlay) return
                if (stylusCapturedByToolbar) h.dispatchStylusToToolbar(event)
                else h.canvasView.handleInkMotionEvent(event, localCoords = false)
            }
        }
    }

    private fun captureCompositeBitmapForAi(onCaptured: (Bitmap) -> Unit) {
        val h = host ?: return
        h.hideCaptureHud()
        h.toolbarView.visibility = View.INVISIBLE
        h.canvasContainer.visibility = View.INVISIBLE
        h.toolbarView.postDelayed({
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    val softCopy = runCatching {
                        screenshot.hardwareBuffer.use { hb ->
                            val hwBmp = Bitmap.wrapHardwareBuffer(hb, screenshot.colorSpace)
                            hwBmp?.copy(Bitmap.Config.ARGB_8888, true).also { hwBmp?.recycle() }
                        }
                    }.getOrNull()
                    h.canvasContainer.visibility = View.VISIBLE
                    h.toolbarView.visibility = View.VISIBLE
                    if (softCopy != null) {
                        val c = Canvas(softCopy)
                        h.canvasView.renderStrokesToCanvas(c, h.canvasView.getStrokesSnapshot())
                        onCaptured(softCopy)
                    } else {
                        onCaptured(h.renderInkOnlyBitmap())
                    }
                }

                override fun onFailure(errorCode: Int) {
                    h.canvasContainer.visibility = View.VISIBLE
                    h.toolbarView.visibility = View.VISIBLE
                    onCaptured(h.renderInkOnlyBitmap())
                }
            })
        }, 65L)
    }

    private fun captureCompositeScreenshot() {
        val h = host ?: return
        h.hideCaptureHud()
        h.toolbarView.visibility = View.INVISIBLE
        h.canvasContainer.visibility = View.INVISIBLE
        h.toolbarView.postDelayed({
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    val softCopy = runCatching {
                        screenshot.hardwareBuffer.use { hb ->
                            val hwBmp = Bitmap.wrapHardwareBuffer(hb, screenshot.colorSpace)
                            hwBmp?.copy(Bitmap.Config.ARGB_8888, true).also { hwBmp?.recycle() }
                        }
                    }.getOrNull()
                    h.canvasContainer.visibility = View.VISIBLE
                    h.toolbarView.visibility = View.VISIBLE
                    if (softCopy != null) {
                        h.canvasView.triggerShutterFlash()
                        val cutoutBg = runCatching { softCopy.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
                        InkExporter.exportCompositeAsync(this@InkAccessibilityService, softCopy, h.canvasView, copyToClipboard = true) { result ->
                            h.showCaptureHud(result, cutoutBg)
                        }
                    } else {
                        h.showCaptureHud(ExportResult(false, "Capture failed", "Could not copy screen buffer", errorMessage = "HardwareBuffer copy null"))
                    }
                }

                override fun onFailure(errorCode: Int) {
                    h.canvasContainer.visibility = View.VISIBLE
                    h.toolbarView.visibility = View.VISIBLE
                    h.canvasView.triggerShutterFlash()
                    InkExporter.exportTransparentPngAsync(this@InkAccessibilityService, h.canvasView, copyToClipboard = true) { res ->
                        val fallbackRes = if (res.ok) {
                            res.copy(title = "Saved Transparent PNG", subtitle = "Screen blocked (code $errorCode) \u2022 ${res.subtitle}")
                        } else res
                        h.showCaptureHud(fallbackRes)
                    }
                }
            })
        }, 65L)
    }

    private fun cleanupTriggers() {
        cancelPendingReplay()
        if (spenReceiverRegistered) {
            runCatching { unregisterReceiver(spenReceiver) }
            spenReceiverRegistered = false
        }
        if (ctsReceiverRegistered) {
            runCatching { unregisterReceiver(ctsReceiver) }
            ctsReceiverRegistered = false
        }
        hoverCornerView?.let { v ->
            val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            runCatching { wm?.removeViewImmediate(v) }
            hoverCornerView = null
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        mainHandler.post { host?.reclampForDisplayChange() }
    }

    override fun onDestroy() {
        hideOverlay()
        cleanupTriggers()
        isRunning = false
        instance = null
        notifyBindListeners()
        OverlayTileService.requestSync(this)
        super.onDestroy()
    }

    companion object {
        private const val VOL_CHORD_HOLD_CTS_MS = 320L
        private const val VOL_CHORD_WINDOW_MS = 280L

        @Volatile var isRunning: Boolean = false
        @Volatile var isOverlayVisible: Boolean = false
        @Volatile var instance: InkAccessibilityService? = null

        private val bindListeners = CopyOnWriteArraySet<() -> Unit>()

        fun addBindListener(listener: () -> Unit) { bindListeners.add(listener) }
        fun removeBindListener(listener: () -> Unit) { bindListeners.remove(listener) }
        private fun notifyBindListeners() { bindListeners.forEach { runCatching { it.invoke() } } }

        fun getBindState(context: Context): BindState {
            if (isRunning && instance != null) return BindState.BOUND
            val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
            val expectedFlat = ComponentName(context, InkAccessibilityService::class.java).flattenToString()
            val expectedShort = ComponentName(context, InkAccessibilityService::class.java).flattenToShortString()
            val boundInManager = runCatching {
                am?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                    ?.any { it.id == expectedFlat || it.id == expectedShort || it.resolveInfo?.serviceInfo?.name == InkAccessibilityService::class.java.name }
                    ?: false
            }.getOrDefault(false)
            if (boundInManager) return BindState.BOUND

            val enabledSetting = runCatching {
                Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            }.getOrNull().orEmpty()
            val enabledInSettings = enabledSetting.split(':').any { token ->
                token.equals(expectedFlat, ignoreCase = true) ||
                    token.equals(expectedShort, ignoreCase = true) ||
                    token.endsWith("/.${InkAccessibilityService::class.java.simpleName}", ignoreCase = true)
            }
            return if (enabledInSettings) BindState.ENABLED_NOT_BOUND else BindState.DISABLED
        }

        fun queryBindState(context: Context): BindState {
            if (instance != null && isRunning) return BindState.BOUND
            val expected = ComponentName(context.packageName, InkAccessibilityService::class.java.name)
            val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
            val enabledInManager = runCatching {
                am?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                    ?.any { info ->
                        val si = info.resolveInfo?.serviceInfo
                        si != null && si.packageName == expected.packageName && si.name == expected.className
                    } == true
            }.getOrDefault(false)
            val enabledInSettings = runCatching {
                val raw = Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                ) ?: return@runCatching false
                raw.split(':').any { token ->
                    val cn = ComponentName.unflattenFromString(token.trim())
                    cn != null && cn.packageName == expected.packageName && cn.className == expected.className
                }
            }.getOrDefault(false)
            return if (enabledInManager || enabledInSettings) BindState.ENABLED_NOT_BOUND else BindState.DISABLED
        }
    }
}
