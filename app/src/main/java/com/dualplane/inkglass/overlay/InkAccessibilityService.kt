package com.dualplane.inkglass.overlay

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.provider.Settings
import android.view.Display
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import com.dualplane.inkglass.export.ExportResult
import com.dualplane.inkglass.export.InkExporter
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Optional AccessibilityService (InkGlass v4.0.0) unlocking:
 * 1. Android 14-17 simultaneous S Pen writing + finger passthrough via setMotionEventSources(SOURCE_STYLUS)
 * 2. Trusted TYPE_ACCESSIBILITY_OVERLAY (no 0.8f opacity cap for frosted glass)
 * 3. Zero-dialog composite screenshots via takeScreenshot() + Native In-Overlay Capture HUD
 * 4. App-Pinned Per-App Vector Sheets via lightweight foreground package tracking
 */
class InkAccessibilityService : AccessibilityService() {

    enum class BindState { BOUND, ENABLED_NOT_BOUND, DISABLED }

    private var host: DualWindowOverlayHost? = null
    private var stylusCapturedByToolbar = false
    private var lastForegroundPkg: String? = null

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
        instance = this
        isRunning = true
        notifyBindListeners()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString()?.takeIf { it.isNotBlank() } ?: return
        if (pkg == packageName || pkg == "com.android.systemui" || pkg.contains("inputmethod")) return
        if (pkg != lastForegroundPkg) {
            lastForegroundPkg = pkg
            host?.onForegroundAppChanged(pkg)
        }
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        hideOverlay()
        isRunning = false
        instance = null
        notifyBindListeners()
        return super.onUnbind(intent)
    }

    fun showOverlay(glassPad: Boolean) {
        if (host != null) {
            hideOverlay()
            return
        }
        runCatching { stopService(Intent(this, InkOverlayService::class.java)) }
        val stylusSplitCapable = Build.VERSION.SDK_INT >= 34 && hasHardwareStylus()
        host = DualWindowOverlayHost(
            context = this,
            windowType = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            stylusSplitCapable = stylusSplitCapable,
            onCompositeScreenshotRequest = { captureCompositeScreenshot() },
            onPassthroughModeChanged = { passthrough, inGlassPad ->
                updateStylusInterception(enableStylusSplit = passthrough && !inGlassPad && stylusSplitCapable)
            },
            onCloseRequested = { hideOverlay() }
        ).also { h ->
            h.attach(glassPad)
            lastForegroundPkg?.let { h.onForegroundAppChanged(it) }
            isOverlayVisible = true
            if (!glassPad && stylusSplitCapable) {
                h.setCanvasTouchable(false)
            }
        }
    }

    fun hideOverlay() {
        updateStylusInterception(enableStylusSplit = false)
        stylusCapturedByToolbar = false
        host?.detach()
        host = null
        isOverlayVisible = false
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
                stylusCapturedByToolbar = h.isPointInsideToolbar(event.rawX, event.rawY)
                if (stylusCapturedByToolbar) h.dispatchStylusToToolbar(event)
                else h.canvasView.handleInkMotionEvent(event, localCoords = false)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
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
                if (stylusCapturedByToolbar) h.dispatchStylusToToolbar(event)
                else h.canvasView.handleInkMotionEvent(event, localCoords = false)
            }
        }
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
                        // Keep a clean background copy for optional 1-tap Cropped Shot from HUD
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

    override fun onDestroy() {
        hideOverlay()
        isRunning = false
        instance = null
        notifyBindListeners()
        super.onDestroy()
    }

    companion object {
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
