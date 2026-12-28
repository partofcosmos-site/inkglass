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
    private var stylusSplitCapableActive = false
    private val spenGestureEngine = SpenGestureEngine()
    private var nativeSpenYieldActive = false
    private var nativeSpenWindowActive = false
    private var airCommandOpenedInGraceWindow = false
    private var suppressClickTapDot = false
    private var pendingSingleHoverClickRunnable: Runnable? = null
    private var lastSpenModeSwitchMs = 0L
    private var nativeSpenYieldReleaseRunnable: Runnable? = null
    private var lastForegroundPkg: String? = null
    private var lastLoggedHoverPressed: Boolean = false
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
                    if (intent.hasExtra("set_suppress_air_cmd")) {
                        InkSettings.setSuppressAirCommandEnabled(this@InkAccessibilityService, intent.getBooleanExtra("set_suppress_air_cmd", true))
                        mainHandler.post { syncAirCommandSuppression() }
                    }
                    if (intent.hasExtra("show_overlay")) {
                        val want = intent.getBooleanExtra("show_overlay", false)
                        mainHandler.post { if (want) { if (host == null) showOverlay(glassPad = false) } else hideOverlay() }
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
        AirCommandSuppressor.recoverIfOrphaned(this, overlayActive = host != null)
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
        if (code == KeyEvent.KEYCODE_STYLUS_BUTTON_PRIMARY || code == KeyEvent.KEYCODE_STYLUS_BUTTON_SECONDARY) {
            if (host != null && overlayWindowVisible && stylusSplitCapableActive &&
                event.repeatCount == 0 && (event.action == KeyEvent.ACTION_DOWN || event.action == KeyEvent.ACTION_UP)
            ) {
                val isDown = event.action == KeyEvent.ACTION_DOWN
                val profile = InkSettings.getSpenSwitchGesture(this)
                Log.i("InkGlassSpen", "key_stylus code=$code down=$isDown standby=$stylusStandbyActive profile=${profile.id}")
                val action = spenGestureEngine.onStylusKeyButton(
                    isDown = isDown,
                    nowMs = SystemClock.uptimeMillis(),
                    profile = profile
                )
                if (action == SpenGestureEngine.Action.TOGGLE_MODE) {
                    mainHandler.post { triggerSpenModeSwitch() }
                }
                if (AirCommandSuppressor.isCurrentlySuppressed(this)) {
                    return true
                }
            }
            return super.onKeyEvent(event)
        }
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
        // Native Samsung S Pen Coexistence: auto-yield SOURCE_STYLUS when Air Command or S Pen Pro opens,
        // EXCEPT during the 600ms hover double-click grace window so Click #2 still reaches InkGlass
        // and auto-dismisses the transient Air Command popup instead of getting swallowed by it!
        if (InkSettings.isNativeSpenCoexistenceEnabled(this) && OverlayCoexistenceProtocol.isNativeSpenSystemWindow(pkg)) {
            val nowMs = SystemClock.uptimeMillis()
            if (spenGestureEngine.isAwaitingSecondHoverClick(nowMs)) {
                airCommandOpenedInGraceWindow = true
                Log.i("InkGlassSpen", "air_cmd_deferred_for_double_click pkg=$pkg")
                return
            }
            if (!nativeSpenWindowActive) {
                nativeSpenWindowActive = true
                syncStylusInterceptionState()
            }
            return
        }
        if (pkg == "com.android.systemui") return

        // Normal foreground app resumed -> restore overlay & stylus interception seamlessly
        airCommandOpenedInGraceWindow = false
        if (nativeSpenWindowActive) {
            nativeSpenWindowActive = false
            syncStylusInterceptionState()
        }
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
        stylusSplitCapableActive = stylusSplitCapable
        nativeSpenYieldActive = false
        nativeSpenWindowActive = false
        airCommandOpenedInGraceWindow = false
        suppressClickTapDot = false
        spenGestureEngine.reset()
        host = DualWindowOverlayHost(
            context = this,
            windowType = coexistentType,
            stylusSplitCapable = stylusSplitCapable,
            onCompositeScreenshotRequest = { captureCompositeScreenshot() },
            onAiCaptureRequest = { onCaptured -> captureCompositeBitmapForAi(onCaptured) },
            onRawScreenCaptureRequest = { onCaptured -> captureRawScreenForEyedropper(onCaptured) },
            onPassthroughModeChanged = { _, _ ->
                syncStylusInterceptionState()
            },
            onStylusStandbyChanged = { standby ->
                stylusStandbyActive = standby
                syncStylusInterceptionState()
            },
            onWindowVisibilityChangedCallback = { visible ->
                overlayWindowVisible = visible
                syncStylusInterceptionState()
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
        syncAirCommandSuppression()
        if (hasHardwareStylus()) {
            ShizukuSpenEvdevMonitor.start(this) { mainHandler.post { triggerSpenModeSwitch(source = "evdev") } }
        }
        syncStylusHoverCorner()
        OverlayTileService.requestSync(this)
    }

    fun syncAirCommandSuppression() {
        if (host != null && overlayWindowVisible && !nativeSpenYieldActive) {
            AirCommandSuppressor.suppressIfEnabled(this, hasHardwareStylus())
        } else {
            AirCommandSuppressor.restoreIfSuppressed(this)
        }
    }

    fun hideOverlay() {
        ShizukuSpenEvdevMonitor.stop()
        AirCommandSuppressor.restoreIfSuppressed(this)
        volumeChord.onOverlayHidden()
        cancelPendingSingleHoverClick()
        cancelNativeSpenYieldRelease()
        stylusStandbyActive = false
        overlayWindowVisible = true
        stylusSplitCapableActive = false
        nativeSpenYieldActive = false
        nativeSpenWindowActive = false
        airCommandOpenedInGraceWindow = false
        suppressClickTapDot = false
        spenGestureEngine.reset()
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

    private fun syncStylusInterceptionState() {
        val h = host
        val shouldIntercept = h != null &&
            h.isPassthrough &&
            !h.isGlassPad &&
            !stylusStandbyActive &&
            overlayWindowVisible &&
            stylusSplitCapableActive &&
            !nativeSpenYieldActive &&
            !nativeSpenWindowActive
        updateStylusInterception(enableStylusSplit = shouldIntercept)
    }

    private fun cancelPendingSingleHoverClick() {
        pendingSingleHoverClickRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingSingleHoverClickRunnable = null
    }

    private fun cancelNativeSpenYieldRelease() {
        nativeSpenYieldReleaseRunnable?.let { mainHandler.removeCallbacks(it) }
        nativeSpenYieldReleaseRunnable = null
    }

    private fun triggerSpenModeSwitch(source: String = "ui") {
        val h = host ?: return
        val nowMs = SystemClock.uptimeMillis()
        if (nowMs - lastSpenModeSwitchMs < 650L) {
            Log.i("InkGlassSpen", "mode_switch_dedup source=$source dt=${nowMs - lastSpenModeSwitchMs}ms")
            return
        }
        lastSpenModeSwitchMs = nowMs
        Log.i("InkGlassSpen", "mode_switch source=$source prevStandby=$stylusStandbyActive")
        cancelPendingSingleHoverClick()
        cancelNativeSpenYieldRelease()
        val dismissAirCmd = airCommandOpenedInGraceWindow || nativeSpenWindowActive
        airCommandOpenedInGraceWindow = false
        nativeSpenWindowActive = false
        nativeSpenYieldActive = false
        if (dismissAirCmd) {
            Log.i("InkGlassSpen", "dismissing_transient_air_command_on_double_click")
            runCatching { performGlobalAction(GLOBAL_ACTION_BACK) }
            mainHandler.postDelayed({ syncStylusInterceptionState() }, 60L)
        }
        h.toolbarView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        h.togglePrimaryMode()
    }

    private fun triggerNativeSpenYield(durationMs: Long = 4500L) {
        val h = host ?: return
        if (!InkSettings.isNativeSpenCoexistenceEnabled(this)) return
        cancelNativeSpenYieldRelease()
        if (airCommandOpenedInGraceWindow) {
            airCommandOpenedInGraceWindow = false
            nativeSpenWindowActive = true
        }
        nativeSpenYieldActive = true
        syncStylusInterceptionState()
        h.showNativeSpenYieldBanner(durationMs / 1000f)
        val release = Runnable {
            nativeSpenYieldReleaseRunnable = null
            nativeSpenYieldActive = false
            syncStylusInterceptionState()
        }
        nativeSpenYieldReleaseRunnable = release
        mainHandler.postDelayed(release, durationMs)
    }

    private fun handleSpenGestureAction(action: SpenGestureEngine.Action) {
        if (action != SpenGestureEngine.Action.NONE) {
            Log.i("InkGlassSpen", "action=$action standby=$stylusStandbyActive yield=$nativeSpenYieldActive")
        }
        when (action) {
            SpenGestureEngine.Action.TOGGLE_MODE -> triggerSpenModeSwitch()
            SpenGestureEngine.Action.YIELD_NATIVE_SPEN -> triggerNativeSpenYield(4500L)
            SpenGestureEngine.Action.NONE -> Unit
        }
    }

    /**
     * Standby hover-button fallback called from DualWindowOverlayHost's toolbarView when
     * hovering the S Pen over the dock/orb in Standby mode.
     */
    fun onToolbarStandbyHoverButton(pressed: Boolean) {
        if (host == null || !stylusStandbyActive || !stylusSplitCapableActive) return
        val profile = InkSettings.getSpenSwitchGesture(this)
        val action = spenGestureEngine.onHoverButtonState(
            pressed = pressed,
            nowMs = SystemClock.uptimeMillis(),
            profile = profile,
            nativeCoexistence = false
        )
        if (action == SpenGestureEngine.Action.TOGGLE_MODE) {
            triggerSpenModeSwitch()
        }
    }

    override fun onMotionEvent(event: MotionEvent) {
        val h = host ?: return
        if (!h.isPassthrough || h.isGlassPad || stylusStandbyActive || !overlayWindowVisible || nativeSpenYieldActive || nativeSpenWindowActive) return
        val isStylus = event.isFromSource(InputDevice.SOURCE_STYLUS) ||
            event.getToolType(event.actionIndex) == MotionEvent.TOOL_TYPE_STYLUS ||
            event.getToolType(event.actionIndex) == MotionEvent.TOOL_TYPE_ERASER
        if (!isStylus) return

        val profile = InkSettings.getSpenSwitchGesture(this)
        val airCmdSuppressed = AirCommandSuppressor.isCurrentlySuppressed(this)
        val nativeCoex = InkSettings.isNativeSpenCoexistenceEnabled(this) && !airCmdSuppressed
        val nowMs = SystemClock.uptimeMillis()
        val actionBtnStylus = (event.actionButton == MotionEvent.BUTTON_STYLUS_PRIMARY ||
            event.actionButton == MotionEvent.BUTTON_STYLUS_SECONDARY)
        val barrelHeld = ((event.buttonState and (MotionEvent.BUTTON_STYLUS_PRIMARY or MotionEvent.BUTTON_STYLUS_SECONDARY)) != 0) ||
            (event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS && actionBtnStylus)

        when (event.actionMasked) {
            MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_BUTTON_RELEASE -> {
                if (barrelHeld) cancelPendingSingleHoverClick()
                lastLoggedHoverPressed = barrelHeld
                Log.i("InkGlassSpen", "btn act=${event.actionMasked} barrel=$barrelHeld suppressed=$airCmdSuppressed profile=${profile.id}")
                val act = spenGestureEngine.onHoverButtonState(barrelHeld, nowMs, profile, nativeCoex)
                if (act != SpenGestureEngine.Action.NONE) {
                    cancelPendingSingleHoverClick()
                    handleSpenGestureAction(act)
                } else if (spenGestureEngine.hasPendingSingleHoverClick() && pendingSingleHoverClickRunnable == null) {
                    val r = Runnable {
                        pendingSingleHoverClickRunnable = null
                        val expired = spenGestureEngine.onPendingSingleHoverClickExpired(
                            SystemClock.uptimeMillis(),
                            InkSettings.isNativeSpenCoexistenceEnabled(this) && !AirCommandSuppressor.isCurrentlySuppressed(this)
                        )
                        handleSpenGestureAction(expired)
                    }
                    pendingSingleHoverClickRunnable = r
                    mainHandler.postDelayed(r, SpenGestureEngine.DOUBLE_CLICK_WINDOW_MS + 20L)
                }
            }
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_HOVER_EXIT -> {
                if (barrelHeld) cancelPendingSingleHoverClick()
                if (barrelHeld != lastLoggedHoverPressed) {
                    lastLoggedHoverPressed = barrelHeld
                    Log.i("InkGlassSpen", "hover_btn act=${event.actionMasked} barrel=$barrelHeld suppressed=$airCmdSuppressed profile=${profile.id}")
                }
                val act = spenGestureEngine.onHoverButtonState(barrelHeld, nowMs, profile, nativeCoex)
                if (act != SpenGestureEngine.Action.NONE) {
                    cancelPendingSingleHoverClick()
                    handleSpenGestureAction(act)
                } else if (spenGestureEngine.hasPendingSingleHoverClick() && pendingSingleHoverClickRunnable == null) {
                    val r = Runnable {
                        pendingSingleHoverClickRunnable = null
                        val expired = spenGestureEngine.onPendingSingleHoverClickExpired(
                            SystemClock.uptimeMillis(),
                            InkSettings.isNativeSpenCoexistenceEnabled(this) && !AirCommandSuppressor.isCurrentlySuppressed(this)
                        )
                        handleSpenGestureAction(expired)
                    }
                    pendingSingleHoverClickRunnable = r
                    mainHandler.postDelayed(r, SpenGestureEngine.DOUBLE_CLICK_WINDOW_MS + 20L)
                }
                h.dispatchStylusHoverToOverlay(event)
            }
            MotionEvent.ACTION_DOWN -> {
                cancelPendingSingleHoverClick()
                stylusYieldedToPeerOverlay = OverlayCoexistenceProtocol.isPointInsidePeerOverlay(this, event.rawX, event.rawY)
                if (stylusYieldedToPeerOverlay) {
                    stylusCapturedOverlay = null
                    return
                }
                val hitOverlay = h.findInteractiveOverlayAt(event.rawX, event.rawY)
                stylusCapturedOverlay = hitOverlay
                if (hitOverlay != null) {
                    suppressClickTapDot = false
                    h.dispatchStylusToOverlay(hitOverlay, event)
                } else {
                    suppressClickTapDot = spenGestureEngine.onTipDown(event.rawX, event.rawY, barrelHeld, nowMs, profile)
                    if (!suppressClickTapDot) {
                        h.canvasView.handleInkMotionEvent(event, localCoords = false)
                    }
                }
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
                    val wasSuppressed = suppressClickTapDot
                    suppressClickTapDot = false
                    if (!wasSuppressed) {
                        h.canvasView.handleInkMotionEvent(event, localCoords = false)
                    }
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        val act = spenGestureEngine.onTipUp(
                            x = event.rawX,
                            y = event.rawY,
                            density = resources.displayMetrics.density,
                            barrelHeld = barrelHeld,
                            nowMs = nowMs,
                            profile = profile,
                            nativeCoexistence = nativeCoex
                        )
                        handleSpenGestureAction(act)
                    }
                }
            }
            else -> {
                if (stylusYieldedToPeerOverlay) return
                val captured = stylusCapturedOverlay
                if (captured != null) {
                    h.dispatchStylusToOverlay(captured, event)
                } else {
                    if (event.actionMasked == MotionEvent.ACTION_MOVE) {
                        spenGestureEngine.onTipMove(event.rawX, event.rawY)
                    }
                    if (!suppressClickTapDot) {
                        h.canvasView.handleInkMotionEvent(event, localCoords = false)
                    }
                }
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
        ShizukuSpenEvdevMonitor.stop()
        AirCommandSuppressor.restoreIfSuppressed(this)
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
