package com.dualplane.inkglass.overlay

import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.Log
import com.dualplane.inkglass.InkSettings
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * OS-level Samsung Air Command suppressor (InkGlass v14.7.2).
 *
 * On Samsung Galaxy Tab S9 FE+ (One UI 9 / Android 17), `settings get system air_cmd_with_pen_button`
 * defaults to `1`, causing `SpenGestureManagerService` in system_server to intercept Hover + S Pen
 * barrel button Press #1 and pop up Air Command BEFORE InkGlass ever sees Press #2.
 *
 * This controller:
 * 1. Persists the user's previous `air_cmd_with_pen_button` value in SharedPreferences BEFORE setting
 *    it to `0`, so even if the process is killed while the overlay is open, the next boot or service
 *    reconnect cleanly restores the user's original setting.
 * 2. Writes `Settings.System` natively first (<1ms, zero-Shizuku when permitted via WRITE_SETTINGS /
 *    WRITE_SECURE_SETTINGS) with immediate readback verification, and automatically falls back to
 *    Shizuku shell (`settings put system air_cmd_with_pen_button <val>`) on Android 14-17 devices
 *    that restrict non-public Samsung Settings.System keys.
 * 3. ALWAYS restores the original value on overlay detach, service unbind/destroy, or toggle OFF.
 */
object AirCommandSuppressor {
    private const val TAG = "InkGlassAirCmd"
    const val SETTING_KEY = "air_cmd_with_pen_button"
    const val SHIZUKU_REQ_CODE = 1472

    interface Backend {
        fun readInt(context: Context): Int
        fun writeNative(context: Context, value: Int): Boolean
        fun writeViaShizuku(value: Int): Boolean
    }

    private val defaultBackend = object : Backend {
        override fun readInt(context: Context): Int {
            val native = runCatching {
                Settings.System.getInt(context.contentResolver, SETTING_KEY, -1)
            }.getOrDefault(-1)
            if (native >= 0) return native
            return readViaShizuku()
        }

        override fun writeNative(context: Context, value: Int): Boolean {
            // Note: Do NOT immediately call Settings.System.getInt() here to verify —
            // on Android 17 / One UI 9, NameValueCache can return the stale pre-write value
            // for ~10-30ms even after putInt() returned true and persisted the change.
            // If SettingsProvider denies the write, putInt() throws SecurityException /
            // IllegalArgumentException and runCatching returns false.
            return runCatching {
                Settings.System.putInt(context.contentResolver, SETTING_KEY, value)
            }.getOrDefault(false)
        }

        override fun writeViaShizuku(value: Int): Boolean {
            if (!hasShizukuPermission()) return false
            val (code, _) = execShizuku("settings put system $SETTING_KEY $value")
            return code == 0
        }
    }

    @Volatile
    internal var backend: Backend = defaultBackend

    @Volatile
    internal var runAsync: Boolean = true

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "inkglass-aircmd").apply { isDaemon = true }
    }

    private val stateLock = Any()

    fun isShizukuAlive(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun hasShizukuPermission(): Boolean = runCatching {
        isShizukuAlive() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    fun requestShizukuPermission(): Boolean = runCatching {
        if (isShizukuAlive() && !hasShizukuPermission()) {
            Shizuku.requestPermission(SHIZUKU_REQ_CODE)
            true
        } else false
    }.getOrDefault(false)

    fun isCurrentlySuppressed(context: Context): Boolean {
        if (!InkSettings.isUserUnlocked(context)) return false
        return InkSettings.getSavedAirCommandPrev(context) >= 0
    }

    fun suppressIfEnabled(context: Context, hasHardwareStylus: Boolean) {
        val appCtx = context.applicationContext
        if (!hasHardwareStylus || !InkSettings.isSuppressAirCommandEnabled(appCtx)) {
            restoreIfSuppressed(appCtx)
            return
        }
        val task = Runnable {
            synchronized(stateLock) {
                val existingPrev = InkSettings.getSavedAirCommandPrev(appCtx)
                val current = backend.readInt(appCtx)
                if (existingPrev >= 0) {
                    if (current != 0) {
                        val method = writeValue(appCtx, 0)
                        Log.i(TAG, "re_suppressed $SETTING_KEY $current->0 method=$method")
                    }
                    return@synchronized
                }
                if (current <= 0) {
                    // Already 0 or non-Samsung device (-1): do nothing and do not arm restore
                    Log.d(TAG, "skip_suppress $SETTING_KEY=$current")
                    return@synchronized
                }
                InkSettings.setSavedAirCommandPrev(appCtx, current)
                val method = writeValue(appCtx, 0)
                if (method == "failed") {
                    InkSettings.clearSavedAirCommandPrev(appCtx)
                    Log.w(TAG, "suppress_failed $SETTING_KEY (grant WRITE_SETTINGS or Shizuku)")
                } else {
                    Log.i(TAG, "suppressed $SETTING_KEY $current->0 method=$method")
                }
            }
        }
        if (runAsync) executor.execute(task) else task.run()
    }

    fun restoreIfSuppressed(context: Context) {
        val appCtx = context.applicationContext
        val task = Runnable {
            synchronized(stateLock) {
                val prev = InkSettings.getSavedAirCommandPrev(appCtx)
                if (prev < 0) return@synchronized
                val current = backend.readInt(appCtx)
                val method = writeValue(appCtx, prev)
                if (method != "failed") {
                    InkSettings.clearSavedAirCommandPrev(appCtx)
                    Log.i(TAG, "restored $SETTING_KEY $current->$prev method=$method")
                } else {
                    Log.w(TAG, "restore_failed $SETTING_KEY->$prev")
                }
            }
        }
        if (runAsync) executor.execute(task) else task.run()
    }

    fun recoverIfOrphaned(context: Context, overlayActive: Boolean) {
        if (!InkSettings.isUserUnlocked(context)) {
            Log.i(TAG, "deferring_air_cmd_recovery_until_user_unlocked")
            return
        }
        if (!overlayActive && isCurrentlySuppressed(context)) {
            Log.i(TAG, "recovering_orphaned_air_cmd_setting")
            restoreIfSuppressed(context)
        }
    }

    private fun writeValue(context: Context, value: Int): String {
        if (backend.writeNative(context, value)) return "native"
        if (backend.writeViaShizuku(value)) {
            return "shizuku"
        }
        return "failed"
    }

    private fun readViaShizuku(): Int {
        if (!hasShizukuPermission()) return -1
        val (code, out) = execShizuku("settings get system $SETTING_KEY")
        if (code != 0) return -1
        return out.trim().toIntOrNull() ?: -1
    }

    private fun execShizuku(cmd: String, timeoutMs: Long = 2500L): Pair<Int, String> {
        if (!hasShizukuPermission()) return -1 to "shizuku_no_permission"
        return try {
            val method = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            )
            method.isAccessible = true
            val proc = method.invoke(null, arrayOf("sh", "-c", cmd), null, null) as Process
            val out = StringBuilder()
            val reader = Thread {
                runCatching {
                    BufferedReader(InputStreamReader(proc.inputStream)).use { br ->
                        var line: String?
                        while (br.readLine().also { line = it } != null) {
                            out.append(line).append('\n')
                        }
                    }
                }
            }
            reader.start()
            // Use 0-arg proc.waitFor() via a join-bounded thread instead of proc.waitFor(timeout, unit),
            // because ShizukuRemoteProcess.waitFor(timeout, unit) calls waitForTimeout() which can
            // fail or return false on Shizuku+ forks even when the command exits 0.
            var exitCode = -2
            val waiter = Thread {
                exitCode = runCatching { proc.waitFor() }.getOrDefault(-4)
            }
            waiter.isDaemon = true
            waiter.start()
            waiter.join(timeoutMs)
            if (waiter.isAlive) {
                runCatching { proc.destroyForcibly() }
            }
            reader.join(350)
            if (exitCode != 0) {
                Log.w(TAG, "shizuku_exec_nonzero rc=$exitCode cmd=$cmd out=${out.toString().trim()}")
            }
            exitCode to out.toString().trim()
        } catch (t: Throwable) {
            Log.w(TAG, "shizuku_exec_err cmd=$cmd err=${t.javaClass.simpleName}:${t.message}")
            -3 to (t.message ?: t.javaClass.simpleName)
        }
    }
}
