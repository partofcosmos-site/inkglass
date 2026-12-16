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
import android.widget.Toast
import com.dualplane.inkglass.export.InkExporter
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Optional AccessibilityService (InkGlass v3.0.0) unlocking:
 * 1. Android 14-17 simultaneous S Pen writing + finger passthrough via setMotionEventSources(SOURCE_STYLUS)
 * 2. Trusted TYPE_ACCESSIBILITY_OVERLAY (no 0.8f opacity cap for frosted glass)
 * 3. Zero-dialog composite screenshots via takeScreenshot() (coexists 100% with Samsung Screen Recorder)
 * 4. Tri-state bind detection (BOUND / ENABLED_NOT_BOUND / DISABLED) with live listeners
 */
class InkAccessibilityService : AccessibilityService() {

    enum class BindState {
        BOUND,
        ENABLED_NOT_BOUND,
        DISABLED
    }

    private var host: DualWindowOverlayHost? = null
    private var stylusCapturedByToolbar = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        // Normalize motionEventSources to 0 on connect so no stale interception survives a restart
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

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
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
        // Prevent dual-overlay stacking if fallback InkOverlayService was running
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
            isOverlayVisible = true
            // Auto-enable simultaneous S Pen + finger scroll ONLY on hardware-stylus devices (e.g., Tab S9 FE+)
            // in Full-Screen mode, keeping Galaxy M56 (finger-only) immediately drawable on launch.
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
        // Try EMR + Bluetooth S Pen first; fall back cleanly to SOURCE_STYLUS alone if OEM rejects combined mask
        val primaryMask = InputDevice.SOURCE_STYLUS or InputDevice.SOURCE_BLUETOOTH_STYLUS
        info.motionEventSources = primaryMask
        val ok = runCatching { serviceInfo = info }.isSuccess
        if (!ok) {
            info.motionEventSources = InputDevice.SOURCE_STYLUS
            runCatching { serviceInfo = info }
        }
    }

    override fun onMotionEvent(event: MotionEvent) {
        val h = host ?: return
        // Strict guard: only intercept stylus events; never hijack finger touches
        if (!event.isFromSource(InputDevice.SOURCE_STYLUS) &&
            !event.isFromSource(InputDevice.SOURCE_BLUETOOTH_STYLUS)
        ) {
            return
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stylusCapturedByToolbar = h.isPointInsideToolbar(event.rawX, event.rawY)
            }
            MotionEvent.ACTION_HOVER_ENTER,
            MotionEvent.ACTION_HOVER_MOVE,
            MotionEvent.ACTION_HOVER_EXIT -> {
                if (h.isPointInsideToolbar(event.rawX, event.rawY)) {
                    h.dispatchStylusHoverToToolbar(event)
                }
                return
            }
        }

        if (stylusCapturedByToolbar) {
            h.dispatchStylusToToolbar(event)
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                stylusCapturedByToolbar = false
            }
            return
        }

        h.canvasView.handleInkMotionEvent(event, localCoords = false)
    }

    private fun captureCompositeScreenshot() {
        val h = host ?: return
        h.toolbarView.visibility = View.INVISIBLE
        h.canvasContainer.visibility = View.INVISIBLE
        h.toolbarView.postDelayed({
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(result: ScreenshotResult) {
                    h.canvasContainer.visibility = View.VISIBLE
                    h.toolbarView.visibility = View.VISIBLE
                    val hwBuf = result.hardwareBuffer
                    val hwBmp = Bitmap.wrapHardwareBuffer(hwBuf, result.colorSpace)
                    val cpuCopy = hwBmp?.copy(Bitmap.Config.ARGB_8888, true)
                    hwBuf.close()
                    if (cpuCopy != null) {
                        InkExporter.exportCompositePngAsync(this@InkAccessibilityService, cpuCopy, h.canvasView) { ok ->
                            Toast.makeText(
                                this@InkAccessibilityService,
                                if (ok) "Composite screenshot saved + copied" else "Composite export failed",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    } else {
                        Toast.makeText(this@InkAccessibilityService, "Failed to copy screen buffer", Toast.LENGTH_SHORT).show()
                    }
                }

                override fun onFailure(errorCode: Int) {
                    h.canvasContainer.visibility = View.VISIBLE
                    h.toolbarView.visibility = View.VISIBLE
                    InkExporter.exportTransparentPngAsync(this@InkAccessibilityService, h.canvasView) {
                        Toast.makeText(
                            this@InkAccessibilityService,
                            "Screen capture blocked (error $errorCode); saved transparent PNG",
                            Toast.LENGTH_SHORT
                        ).show()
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

        fun addBindListener(listener: () -> Unit) {
            bindListeners.add(listener)
        }

        fun removeBindListener(listener: () -> Unit) {
            bindListeners.remove(listener)
        }

        private fun notifyBindListeners() {
            for (l in bindListeners) {
                runCatching { l.invoke() }
            }
        }

        /**
         * Authoritative tri-state Accessibility check across:
         * 1. Live in-process bound instance
         * 2. AccessibilityManager.getEnabledAccessibilityServiceList()
         * 3. Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES exact ComponentName match
         */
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

            return if (enabledInManager || enabledInSettings) {
                BindState.ENABLED_NOT_BOUND
            } else {
                BindState.DISABLED
            }
        }
    }
}
