package com.dualplane.inkglass.overlay

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Rect
import android.provider.Settings
import android.view.WindowManager
import android.view.accessibility.AccessibilityWindowInfo

/**
 * DualPlane Overlay Coexistence Protocol (v1.0 ? InkGlass v12.9.0).
 *
 * Enforces a deterministic two-tier SurfaceFlinger Z-order contract so persistent
 * Accessibility assistants & HUDs (Burble `dev.silver.burble`, DualPlaneRobinHUD
 * `com.dualplane.gemini`, etc.) ALWAYS stay visible and touch-first above InkGlass:
 *
 *  - Tier 1 (TYPE_ACCESSIBILITY_OVERLAY): System-wide voice/assistant HUDs (Burble, RobinHUD).
 *  - Tier 2 (TYPE_APPLICATION_OVERLAY): InkGlass canvas, dock, frosted glass, AI sheet,
 *    ZoomBox, and Pop-Up Launcher whenever SYSTEM_ALERT_WINDOW is granted ? even while
 *    InkAccessibilityService remains bound for takeScreenshot(), Vol-chord, S-Pen split,
 *    and 2-finger scroll gestures.
 *
 * Also handles:
 *  - Android 12?17 untrusted-touch passthrough alpha compliance (0.78f < 0.80f cap)
 *  - S-Pen Split Mode peer-overlay touch yield so stylus taps on Burble/RobinHUD never draw dots
 */
object OverlayCoexistenceProtocol {

    const val PASSTHROUGH_SAFE_ALPHA: Float = 0.78f
    const val PEER_OVERLAY_HALO_DP: Float = 10f
    const val FULLSCREEN_COVERAGE_THRESHOLD: Float = 0.75f

    private val SENSITIVE_PACKAGES = setOf(
        "com.google.android.providers.media.module",
        "com.android.providers.media",
        "com.android.providers.media.module",
        "com.google.android.packageinstaller",
        "com.android.packageinstaller",
        "com.samsung.android.packageinstaller",
        "com.google.android.permissioncontroller",
        "com.android.permissioncontroller",
        "com.samsung.android.biometrics.app.setting",
        "com.android.credentialmanager"
    )

    /** Samsung native S Pen / Air Command surfaces that InkGlass must auto-yield stylus interception to. */
    private val NATIVE_SPEN_SYSTEM_PACKAGES = setOf(
        "com.samsung.android.service.aircommand",
        "xyz.inspoapps.spenpro"
    )

    /** DRM/FLAG_SECURE learning apps whose video players drop bare-finger touches flagged FLAG_WINDOW_IS_PARTIALLY_OBSCURED. */
    private val TRUSTED_PASSTHROUGH_PACKAGES = setOf(
        "com.vedantu.app"
    )

    fun needsTrustedPassthrough(pkgName: String?): Boolean {
        val pkg = pkgName?.trim()?.lowercase().orEmpty()
        return pkg.isNotEmpty() && pkg in TRUSTED_PASSTHROUGH_PACKAGES
    }

    fun isNativeSpenSystemWindow(pkgName: String?): Boolean {
        val pkg = pkgName?.trim()?.lowercase().orEmpty()
        return pkg.isNotEmpty() && pkg in NATIVE_SPEN_SYSTEM_PACKAGES
    }

    /**
     * Pure predicate (JVM unit-testable) for Android 14-17 tapjacking protection:
     * When sensitive system surfaces (Media Picker / PhotoPicker, PackageInstaller,
     * PermissionController, Biometric/Credential prompts, or Play Store install dialogs)
     * appear in the foreground, InkGlass automatically yields its TYPE_APPLICATION_OVERLAY
     * layers (View.GONE) so Android's InputDispatcher never blocks user taps with
     * "Media picker blocked" or tapjacking rejections, then seamlessly restores ink when
     * returning to normal apps.
     */
    fun isSensitiveSystemWindow(pkgName: String?, className: String? = null): Boolean {
        val pkg = pkgName?.trim()?.lowercase().orEmpty()
        if (pkg.isEmpty()) return false
        if (pkg in SENSITIVE_PACKAGES) return true

        val cls = className?.trim()?.lowercase().orEmpty()
        if (cls.isNotEmpty()) {
            if (cls.contains("photopicker") ||
                cls.contains("mediapicker") ||
                cls.contains("grantpermissions") ||
                cls.contains("packageinstaller") ||
                cls.contains("installstaging") ||
                cls.contains("uninstalleractivity") ||
                cls.contains("biometricprompt") ||
                cls.contains("credentialselector")
            ) {
                return true
            }
            if (pkg == "com.android.vending" && (
                    cls.contains("install") ||
                    cls.contains("protect") ||
                    cls.contains("verify") ||
                    cls.contains("purchase") ||
                    cls.contains("billing")
                )
            ) {
                return true
            }
        }
        return false
    }

    /**
     * Pure decision function (JVM unit-testable):
     * Prefer TYPE_APPLICATION_OVERLAY whenever SAW is granted so TYPE_ACCESSIBILITY_OVERLAY
     * peers (Burble, DualPlaneRobinHUD) are hardware-composited strictly ABOVE InkGlass.
     * Falls back to TYPE_ACCESSIBILITY_OVERLAY only when SAW is not granted.
     */
    fun resolveWindowType(canDrawOverlays: Boolean, a11yAvailable: Boolean): Int {
        return when {
            canDrawOverlays -> WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            a11yAvailable -> WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            else -> WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        }
    }

    fun resolveCoexistentWindowType(context: Context, a11yAvailable: Boolean): Int {
        val canDraw = runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
        return resolveWindowType(canDrawOverlays = canDraw, a11yAvailable = a11yAvailable)
    }

    /**
     * Android 12+ blocks touches through TYPE_APPLICATION_OVERLAY windows with alpha > 0.80f
     * when FLAG_NOT_TOUCHABLE is set. Enforce 0.78f in passthrough mode, 1.0f when drawing.
     */
    fun passthroughAlphaFor(windowType: Int, touchable: Boolean): Float {
        return if (windowType == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY && !touchable) {
            PASSTHROUGH_SAFE_ALPHA
        } else {
            1.0f
        }
    }

    /**
     * Pure geometric predicate (JVM unit-testable) to identify floating peer overlay widgets
     * (e.g., Burble bubble, DualPlaneRobinHUD pill) while ignoring fullscreen transparent
     * gesture layers (e.g., S Pen Pro fill x fill) and InkGlass's own windows.
     */
    fun isPeerFloatingOverlayHit(
        pkgName: String?,
        ownPkgName: String,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        screenW: Int,
        screenH: Int,
        rawX: Float,
        rawY: Float,
        haloPx: Float
    ): Boolean {
        if (pkgName.isNullOrBlank() || pkgName == ownPkgName) return false
        val w = (right - left).coerceAtLeast(0)
        val h = (bottom - top).coerceAtLeast(0)
        if (w <= 0 || h <= 0) return false
        // Ignore fullscreen transparent gesture layers (e.g. fill x fill S-Pen gesture services)
        if (screenW > 0 && screenH > 0) {
            val widthRatio = w.toFloat() / screenW.toFloat()
            val heightRatio = h.toFloat() / screenH.toFloat()
            if (widthRatio >= FULLSCREEN_COVERAGE_THRESHOLD && heightRatio >= FULLSCREEN_COVERAGE_THRESHOLD) {
                return false
            }
        }
        return rawX >= (left - haloPx) &&
            rawX <= (right + haloPx) &&
            rawY >= (top - haloPx) &&
            rawY <= (bottom + haloPx)
    }

    /**
     * Checks live Accessibility windows to see if a stylus tap lands on a peer floating
     * TYPE_ACCESSIBILITY_OVERLAY (such as Burble or DualPlaneRobinHUD) so S-Pen Split Mode
     * yields cleanly instead of drawing a stray ink dot.
     */
    fun isPointInsidePeerOverlay(service: AccessibilityService, rawX: Float, rawY: Float): Boolean {
        return runCatching {
            val dm = service.resources.displayMetrics
            val haloPx = PEER_OVERLAY_HALO_DP * dm.density
            val ownPkg = service.packageName
            val rect = Rect()
            val list = service.windows ?: return false
            for (win in list) {
                if (win.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue
                win.getBoundsInScreen(rect)
                val pkg = runCatching { win.root?.packageName?.toString() }.getOrNull()
                if (isPeerFloatingOverlayHit(
                        pkgName = pkg,
                        ownPkgName = ownPkg,
                        left = rect.left,
                        top = rect.top,
                        right = rect.right,
                        bottom = rect.bottom,
                        screenW = dm.widthPixels,
                        screenH = dm.heightPixels,
                        rawX = rawX,
                        rawY = rawY,
                        haloPx = haloPx
                    )
                ) {
                    return true
                }
            }
            false
        }.getOrDefault(false)
    }
}
