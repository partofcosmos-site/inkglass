package com.dualplane.inkglass.overlay

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import android.widget.Toast
import org.lsposed.hiddenapibypass.HiddenApiBypass

/**
 * God-Tier Native Circle to Search Trigger Engine (InkGlass v13.1.0).
 *
 * Fires real Google Circle to Search directly over ANY foreground app without needing
 * the accidental bottom nav-bar long-press gesture:
 *   - Tier 1 (Primary): MiCTS IVoiceInteractionManagerService.showSessionFromSession
 *     with omni.entry_point=1 (synchronous boolean return; works on Android 12-17 without
 *     privileged ACCESS_CONTEXTUAL_SEARCH permission).
 *   - Tier 2 (Privileged): Android 15-17 ContextualSearchManager.startContextualSearch(1)
 *     guarded strictly by ACCESS_CONTEXTUAL_SEARCH permission check (since IContextualSearchManager
 *     is oneway and would otherwise drop silently on SecurityException).
 *   - Tier 3 (Fallback): ACTION_ASSIST + omni.entry_point=1.
 *
 * Automatically hides InkGlass overlay for 65ms if currently visible so Google captures
 * the clean underlying screen rather than InkGlass chrome.
 */
object CircleToSearchTrigger {

    private const val TAG = "InkCTS"
    private const val PERM_ACCESS_CONTEXTUAL_SEARCH = "android.permission.ACCESS_CONTEXTUAL_SEARCH"
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var hiddenApiUnlocked = false

    enum class Tier {
        VOICE_INTERACTION_SESSION,
        CONTEXTUAL_SEARCH_MANAGER,
        ACTION_ASSIST_FALLBACK,
        NONE
    }

    fun ensureHiddenApiUnlocked(): Boolean {
        if (hiddenApiUnlocked) return true
        if (Build.VERSION.SDK_INT < 28) {
            hiddenApiUnlocked = true
            return true
        }
        val ok = runCatching {
            HiddenApiBypass.addHiddenApiExemptions(
                "Landroid/app/ActivityOptions;",
                "Landroid/os/ServiceManager",
                "Landroid/app/contextualsearch/",
                "Lcom/android/internal/app/"
            )
            true
        }.getOrDefault(false)
        if (ok) hiddenApiUnlocked = true
        return ok
    }

    fun performTriggerHaptic(context: Context) {
        runCatching {
            val vib = if (Build.VERSION.SDK_INT >= 31) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return
            if (!vib.hasVibrator()) return
            if (Build.VERSION.SDK_INT >= 29) {
                vib.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_DOUBLE_CLICK))
            } else {
                vib.vibrate(VibrationEffect.createWaveform(longArrayOf(0L, 18L, 38L, 26L), -1))
            }
        }
    }

    fun launch(context: Context, delayMs: Long = 0L, withHaptic: Boolean = true) {
        val appCtx = context.applicationContext
        if (withHaptic) performTriggerHaptic(appCtx)

        if (PopUpLauncherOverlay.isShowing()) {
            PopUpLauncherOverlay.dismiss()
        }

        val a11y = InkAccessibilityService.instance
        val hadOverlay = InkAccessibilityService.isOverlayVisible
        if (hadOverlay) {
            mainHandler.post { a11y?.hideOverlay() }
        }
        val effectiveDelay = maxOf(delayMs, if (hadOverlay) 65L else 0L)

        if (effectiveDelay > 0L) {
            mainHandler.postDelayed({ launchImmediate(appCtx) }, effectiveDelay)
        } else {
            launchImmediate(appCtx)
        }
    }

    fun launchImmediate(context: Context): Tier {
        val appCtx = context.applicationContext
        ensureHiddenApiUnlocked()

        // Tier 1 (Primary): MiCTS IVoiceInteractionManagerService.showSessionFromSession
        val vimsResult = runCatching {
            val smClass = Class.forName("android.os.ServiceManager")
            val getService = smClass.getMethod("getService", String::class.java)
            val binder = getService.invoke(null, "voiceinteraction") as? IBinder ?: return@runCatching false
            val stubClass = Class.forName("com.android.internal.app.IVoiceInteractionManagerService\$Stub")
            val vims = stubClass.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
                ?: return@runCatching false

            val args = Bundle().apply {
                putInt("omni.entry_point", 1)
                putInt("invocation_type", 1)
                putLong("invocation_time_ms", SystemClock.elapsedRealtime())
                putBoolean("omni.is_triggered_from_gesture", true)
            }
            val attrTag = if (Build.VERSION.SDK_INT >= 30) appCtx.attributionTag else null
            val showMethod4 = vims.javaClass.methods.firstOrNull {
                it.name == "showSessionFromSession" && it.parameterTypes.size == 4
            }
            val showMethod3 = vims.javaClass.methods.firstOrNull {
                it.name == "showSessionFromSession" && it.parameterTypes.size == 3
            }

            // Try flags=7 (SHOW_WITH_ASSIST | SHOW_WITH_SCREENSHOT | SHOW_SOURCE_ASSIST_GESTURE), then 5
            for (flags in intArrayOf(7, 5)) {
                val ok = runCatching {
                    val res = when {
                        showMethod4 != null -> showMethod4.invoke(vims, null, args, flags, attrTag)
                        showMethod3 != null -> showMethod3.invoke(vims, null, args, flags)
                        else -> false
                    }
                    (res as? Boolean) ?: true
                }.onFailure {
                    Log.w(TAG, "Tier 1 flags=$flags failed: ${it.javaClass.simpleName}: ${it.cause?.message ?: it.message}")
                }.getOrDefault(false)
                if (ok) {
                    Log.i(TAG, "CTS fired via Tier 1 (IVoiceInteractionManagerService flags=$flags)")
                    return@runCatching true
                }
            }
            false
        }
        if (vimsResult.getOrDefault(false)) {
            return Tier.VOICE_INTERACTION_SESSION
        } else {
            vimsResult.exceptionOrNull()?.let {
                Log.w(TAG, "Tier 1 failed: ${it.javaClass.simpleName}: ${it.cause?.message ?: it.message}")
            }
        }

        // Tier 2 (Privileged): ContextualSearchManager only when ACCESS_CONTEXTUAL_SEARCH is granted
        if (appCtx.checkSelfPermission(PERM_ACCESS_CONTEXTUAL_SEARCH) == PackageManager.PERMISSION_GRANTED) {
            val csmResult = runCatching {
                val csm = appCtx.getSystemService("contextual_search") ?: return@runCatching false
                val method = csm.javaClass.getMethod("startContextualSearch", Int::class.javaPrimitiveType)
                method.invoke(csm, 1)
                true
            }
            if (csmResult.getOrDefault(false)) {
                Log.i(TAG, "CTS fired via Tier 2 (ContextualSearchManager)")
                return Tier.CONTEXTUAL_SEARCH_MANAGER
            }
        }

        // Tier 3 (Fallback): ACTION_ASSIST + omni.entry_point=1
        val assistOk = runCatching {
            val intent = Intent(Intent.ACTION_ASSIST).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra("omni.entry_point", 1)
                putExtra("invocation_time_ms", SystemClock.elapsedRealtime())
            }
            appCtx.startActivity(intent)
            true
        }.getOrDefault(false)
        if (assistOk) {
            Log.i(TAG, "CTS fired via Tier 3 (ACTION_ASSIST fallback)")
            return Tier.ACTION_ASSIST_FALLBACK
        }

        mainHandler.post {
            Toast.makeText(appCtx, "Circle to Search unavailable - check Google Assistant setting", Toast.LENGTH_SHORT).show()
        }
        Log.e(TAG, "All CTS tiers failed")
        return Tier.NONE
    }
}
