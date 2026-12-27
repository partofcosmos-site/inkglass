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
import android.util.Log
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
    private var stylusCapturedOverlay: View? = null
    private var stylusYieldedToPeerOverlay = false
    private var stylusStandbyActive = false
    private var overlayWindowVisible = true
    private var lastForegroundPkg: String? = null
    @Volatile private var cachedSaliencyGrid: com.dualplane.inkglass.ink.ScreenSaliencyLayoutEngine.OccupancyGrid? = null
    @Volatile private var lastSaliencyCaptureMs: Long = 0L
    @Volatile private var saliencyCaptureInFlight: Boolean = false
    private val saliencyExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()

    // Simultaneous Vol Up + Vol Down Dual-Action Chord (v13.3.0 self-healing state machine):
    //   - Quick press (<700ms) -> toggle InkGlass overlay (instant on ACTION_DOWN if CTS hold is off)
    //   - Hold (>=700ms)       -> fire God-Tier Native Circle to Search (well below Android's 3s shortcut)
    private var chordHoldRunnable: Runnable? = null
    private var pendingReplayRunnable: Runnable? = null
    private var volDownArmRunnable: Runnable? = null
    private val volumeChord: VolumeChordStateMachine = VolumeChordStateMachine(object : VolumeChordStateMachine.Callbacks {
        override fun scheduleReplay(keyCode: Int, delayMs: Long) {
            cancelPendingReplay()
            val r = Runnable { volumeChord.onReplayTimeout(keyCode) }
            pendingReplayRunnable = r
            mainHandler.postDelayed(r, delayMs)
        }

        override fun cancelPendingReplay() {
            pendingReplayRunnable?.let { mainHandler.removeCallbacks(it) }
            pendingReplayRunnable = null
        }

        override fun replayVolumeStep(keyCode: Int) {
            this@InkAccessibilityService.replayVolumeStep(keyCode)
        }

        override fun scheduleChordHoldCts(delayMs: Long) {
            cancelChordHoldCts()
            val r = Runnable {
                chordHoldRunnable = null
                volumeChord.onChordHoldCtsTimeout()
            }
            chordHoldRunnable = r
            mainHandler.postDelayed(r, delayMs)
        }

        override fun cancelChordHoldCts() {
            chordHoldRunnable?.let { mainHandler.removeCallbacks(it) }
            chordHoldRunnable = null
        }

        override fun scheduleVolDownEraserArm(delayMs: Long) {
            cancelVolDownEraserArm()
            val r = Runnable {
                volDownArmRunnable = null
                volumeChord.onVolDownEraserArmTimeout(overlayVisible = isOverlayVisible && host != null)
            }
            volDownArmRunnable = r
            mainHandler.postDelayed(r, delayMs)
        }

        override fun cancelVolDownEraserArm() {
            volDownArmRunnable?.let { mainHandler.removeCallbacks(it) }
            volDownArmRunnable = null
        }

        override fun engageVolDownEraser() {
            mainHandler.post { host?.setHardwareEraserHeld(true) }
        }

        override fun disengageVolDownEraser() {
            mainHandler.post { host?.setHardwareEraserHeld(false) }
        }

        override fun toggleInkGlassOverlay() {
            mainHandler.post { toggleOverlay(glassPad = false) }
        }

        override fun launchCircleToSearch() {
            CircleToSearchTrigger.launch(this@InkAccessibilityService, delayMs = 0L, withHaptic = true)
        }

        override fun onDebugEvent(event: String) {
            Log.i("InkGlassChord", event)
        }
    })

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
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    volumeChord.resetAll()
                }
                CircleToSearchTrigger.ACTION_TRIGGER_CTS -> {
                    val delayMs = intent.getLongExtra(CircleToSearchLaunchActivity.EXTRA_DELAY_MS, 0L).coerceIn(0L, 1200L)
                    val withHaptic = intent.getBooleanExtra("with_haptic", true)
                    mainHandler.post {
                        CircleToSearchTrigger.launch(applicationContext, delayMs = delayMs, withHaptic = withHaptic)
                    }
                }
                ACTION_CHORD_DIAG -> {
                    if (intent.hasExtra("set_vol_chord")) {
                        InkSettings.setVolChordEnabled(this@InkAccessibilityService, intent.getBooleanExtra("set_vol_chord", true))
                    }
                    if (intent.hasExtra("set_cts_hold")) {
                        InkSettings.setVolChordCtsHoldEnabled(this@InkAccessibilityService, intent.getBooleanExtra("set_cts_hold", true))
                    }
                    Log.i(
                        "InkGlassChord",
                        "diag volChord=${InkSettings.isVolChordEnabled(this@InkAccessibilityService)} " +
                            "ctsHold=${InkSettings.isVolChordCtsHoldEnabled(this@InkAccessibilityService)} " +
                            "running=$isRunning overlay=$isOverlayVisible consumed=${volumeChord.chordConsumed} " +
                            "upMs=${volumeChord.volUpDownMs} downMs=${volumeChord.volDownDownMs}"
                    )
                }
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
        val filter = IntentFilter(CircleToSearchTrigger.ACTION_TRIGGER_CTS).apply {
            addAction(ACTION_CHORD_DIAG)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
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
        val chordEnabled = InkSettings.isVolChordEnabled(this)
        val ctsHoldEnabled = InkSettings.isVolChordCtsHoldEnabled(this)
        if (!chordEnabled) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                Log.i("InkGlassChord", "key_ignored_disabled code=$code")
            }
            return super.onKeyEvent(event)
        }

        val now = SystemClock.uptimeMillis()
        if (event.repeatCount == 0 && (event.action == KeyEvent.ACTION_DOWN || event.action == KeyEvent.ACTION_UP)) {
            val canceled = (event.flags and KeyEvent.FLAG_CANCELED) != 0
            Log.i("InkGlassChord", "key act=${event.action} code=$code ctsHold=$ctsHoldEnabled canceled=$canceled")
        }
        val visibleForKeys = isOverlayVisible && host != null && overlayWindowVisible
        return when (event.action) {
            KeyEvent.ACTION_DOWN -> volumeChord.onKeyDown(
                keyCode = code,
                nowMs = now,
                repeatCount = event.repeatCount,
                overlayVisible = visibleForKeys,
                isActivelyTouchingCanvas = host?.canvasView?.isActivelyTouching == true,
                ctsHoldEnabled = ctsHoldEnabled,
                allowVolDownEraser = !hasHardwareStylus()
            )
            KeyEvent.ACTION_UP -> volumeChord.onKeyUp(
                keyCode = code,
                nowMs = now,
                isCanceled = (event.flags and KeyEvent.FLAG_CANCELED) != 0
            )
            else -> super.onKeyEvent(event)
        }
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
            val stream = if (am.isMusicActive) AudioManager.STREAM_MUSIC else AudioManager.USE_DEFAULT_STREAM_TYPE
            am.adjustSuggestedStreamVolume(dir, stream, AudioManager.FLAG_SHOW_UI)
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
        stylusStandbyActive = false
        overlayWindowVisible = true
        host = DualWindowOverlayHost(
            context = this,
            windowType = coexistentType,
            stylusSplitCapable = stylusSplitCapable,
            onCompositeScreenshotRequest = { captureCompositeScreenshot() },
            onAiCaptureRequest = { onCaptured -> captureCompositeBitmapForAi(onCaptured) },
            onRawScreenCaptureRequest = { onCaptured -> captureRawScreenForEyedropper(onCaptured) },
            onPassthroughModeChanged = { passthrough, inGlassPad ->
                updateStylusInterception(
                    enableStylusSplit = passthrough && !inGlassPad && !stylusStandbyActive && overlayWindowVisible && stylusSplitCapable
                )
            },
            onStylusStandbyChanged = { standby ->
                stylusStandbyActive = standby
                val h = host
                updateStylusInterception(
                    enableStylusSplit = (h?.isPassthrough == true) && (h?.isGlassPad != true) && !standby && overlayWindowVisible && stylusSplitCapable
                )
            },
            onWindowVisibilityChangedCallback = { visible ->
                overlayWindowVisible = visible
                val h = host
                updateStylusInterception(
                    enableStylusSplit = visible && (h?.isPassthrough == true) && (h?.isGlassPad != true) && !stylusStandbyActive && stylusSplitCapable
                )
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
        volumeChord.onOverlayHidden()
        stylusStandbyActive = false
        overlayWindowVisible = true
        updateStylusInterception(enableStylusSplit = false)
        stylusCapturedOverlay = null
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
        if (!h.isPassthrough || h.isGlassPad || stylusStandbyActive || !overlayWindowVisible) return
        val isStylus = event.isFromSource(InputDevice.SOURCE_STYLUS) ||
            event.getToolType(event.actionIndex) == MotionEvent.TOOL_TYPE_STYLUS ||
            event.getToolType(event.actionIndex) == MotionEvent.TOOL_TYPE_ERASER
        if (!isStylus) return

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stylusYieldedToPeerOverlay = OverlayCoexistenceProtocol.isPointInsidePeerOverlay(this, event.rawX, event.rawY)
                if (stylusYieldedToPeerOverlay) {
                    stylusCapturedOverlay = null
                    return
                }
                val hitOverlay = h.findInteractiveOverlayAt(event.rawX, event.rawY)
                stylusCapturedOverlay = hitOverlay
                if (hitOverlay != null) h.dispatchStylusToOverlay(hitOverlay, event)
                else h.canvasView.handleInkMotionEvent(event, localCoords = false)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (stylusYieldedToPeerOverlay) {
                    stylusYieldedToPeerOverlay = false
                    return
                }
                val captured = stylusCapturedOverlay
                if (captured != null) {
                    h.dispatchStylusToOverlay(captured, event)
                    stylusCapturedOverlay = null
                } else {
                    h.canvasView.handleInkMotionEvent(event, localCoords = false)
                }
            }
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_HOVER_EXIT -> {
                h.dispatchStylusHoverToOverlay(event)
            }
            else -> {
                if (stylusYieldedToPeerOverlay) return
                val captured = stylusCapturedOverlay
                if (captured != null) h.dispatchStylusToOverlay(captured, event)
                else h.canvasView.handleInkMotionEvent(event, localCoords = false)
            }
        }
    }

    private fun captureRawScreenForEyedropper(onCaptured: (Bitmap?) -> Unit) {
        val h = host ?: run { onCaptured(null); return }
        h.hideCaptureHud()
        h.toolbarView.visibility = View.INVISIBLE
        h.canvasContainer.visibility = View.INVISIBLE
        h.toolbarView.postDelayed({
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    val softCopy = runCatching {
                        screenshot.hardwareBuffer.use { hb ->
                            val hwBmp = Bitmap.wrapHardwareBuffer(hb, screenshot.colorSpace)
                            hwBmp?.copy(Bitmap.Config.ARGB_8888, false).also { hwBmp?.recycle() }
                        }
                    }.getOrNull()
                    h.canvasContainer.visibility = View.VISIBLE
                    h.toolbarView.visibility = View.VISIBLE
                    onCaptured(softCopy)
                }

                override fun onFailure(errorCode: Int) {
                    h.canvasContainer.visibility = View.VISIBLE
                    h.toolbarView.visibility = View.VISIBLE
                    onCaptured(null)
                }
            })
        }, 55L)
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
        volumeChord.resetAll()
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
        const val ACTION_CHORD_DIAG = "com.dualplane.inkglass.ACTION_CHORD_DIAG"
        private const val VOL_CHORD_HOLD_CTS_MS = VolumeChordStateMachine.VOL_CHORD_HOLD_CTS_MS
        private const val VOL_CHORD_WINDOW_MS = VolumeChordStateMachine.VOL_CHORD_WINDOW_MS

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
