package com.dualplane.inkglass.overlay

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.dualplane.inkglass.InkSettings
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Zero-CPU blocking Shizuku evdev reader for Samsung S Pen hover + double-click (InkGlass v14.7.3).
 *
 * Why this exists:
 * On Samsung Galaxy Tab S9 FE+ (One UI 9 / Android 17), once InkGlass switches from Writing Mode to
 * Standby Mode (`FLAG_NOT_TOUCHABLE`), `InkCanvasView` stops receiving `ACTION_HOVER_MOVE` /
 * `ACTION_BUTTON_PRESS`, AND `PhoneWindowManager` does not forward `KEYCODE_STYLUS_BUTTON_PRIMARY`
 * to `AccessibilityService.onKeyEvent()`. However, `/dev/input/event7` (`sec_e-pen`) exposes
 * `BTN_DIGI` (hover), `BTN_TOUCH` (tip), and `BTN_STYLUS` (barrel button) directly readable by
 * `uid=2000` (Shizuku).
 *
 * This monitor:
 * 1. Auto-discovers the `/dev/input/event*` device exposing `BTN_STYLUS` (preferring `sec_e-pen` /
 *    `wacom` / `stylus` / `pen`) via `getevent -pl`.
 * 2. Streams `exec getevent -l /dev/input/eventX` on a single blocking IO thread ONLY while the
 *    InkGlass overlay is active (0.0% idle CPU — kernel read() sleep).
 * 3. Tracks `BTN_DIGI` / `BTN_TOOL_PEN` hover + `BTN_TOUCH == 0` + `BTN_STYLUS DOWN` double-click
 *    within 600ms and fires `onToggle` directly — working 100% identically in BOTH Writing and
 *    Standby modes, with zero touch blocking.
 * 4. Cleanly terminates the `getevent` process via `destroyForcibly()` whenever InkGlass closes.
 */
object ShizukuSpenEvdevMonitor {
    private const val TAG = "InkGlassEvdev"
    const val DOUBLE_CLICK_WINDOW_MS = 600L
    const val TRIGGER_COOLDOWN_MS = 650L

    data class DiscoveredDevice(val path: String, val name: String)

    /**
     * Pure-Kotlin parser for `getevent -pl` output.
     * Finds the best `/dev/input/event*` device that exposes `BTN_STYLUS` (or hex code `014b`).
     */
    fun discoverStylusEventDevice(geteventPlOutput: String): DiscoveredDevice? {
        var currentPath: String? = null
        var currentName = ""
        var inKeySection = false
        var hasBtnStylus = false
        val candidates = mutableListOf<DiscoveredDevice>()

        fun flush() {
            val p = currentPath
            if (p != null && hasBtnStylus) {
                candidates.add(DiscoveredDevice(p, currentName))
            }
        }

        for (rawLine in geteventPlOutput.lineSequence()) {
            val line = rawLine.trim()
            if (line.startsWith("add device ")) {
                flush()
                val idx = line.indexOf("/dev/input/event")
                currentPath = if (idx >= 0) line.substring(idx).trim() else null
                currentName = ""
                inKeySection = false
                hasBtnStylus = false
                continue
            }
            if (currentPath == null) continue
            if (line.startsWith("name:")) {
                currentName = line.removePrefix("name:").trim().trim('"')
                continue
            }
            if (line.startsWith("KEY (")) {
                inKeySection = true
                if (containsStylusButtonToken(line)) hasBtnStylus = true
                continue
            }
            if (line.startsWith("ABS (") || line.startsWith("REL (") || line.startsWith("SW ") ||
                line.startsWith("MSC (") || line.startsWith("LED (") || line.startsWith("FF ") ||
                line.startsWith("input props:")
            ) {
                inKeySection = false
                continue
            }
            if (inKeySection && containsStylusButtonToken(line)) {
                hasBtnStylus = true
            }
        }
        flush()

        if (candidates.isEmpty()) return null
        return candidates.maxByOrNull { scoreDeviceName(it.name) }
    }

    private fun containsStylusButtonToken(line: String): Boolean {
        val tokens = line.split(Regex("\\s+"))
        return tokens.any { it == "BTN_STYLUS" || it == "014b" }
    }

    private fun scoreDeviceName(name: String): Int {
        val lower = name.lowercase()
        return when {
            lower.contains("sec_e-pen") -> 100
            lower.contains("e-pen") || lower.contains("spen") || lower.contains("s-pen") -> 90
            lower.contains("wacom") -> 80
            lower.contains("stylus") -> 70
            lower.contains("pen") -> 60
            else -> 10
        }
    }

    /**
     * Pure-Kotlin state machine for streaming `getevent -l /dev/input/eventX` lines.
     * Thread-confined to the single evdev reader thread (or unit tests).
     */
    class EvdevSpenStateMachine {
        var inHover: Boolean = false
            private set
        var everSawHoverEvent: Boolean = false
            private set
        var tipTouching: Boolean = false
            private set
        var stylusButtonDown: Boolean = false
            private set

        private var lastHoverClickMs: Long = 0L
        private var lastTriggerMs: Long = 0L

        fun reset() {
            inHover = false
            everSawHoverEvent = false
            tipTouching = false
            stylusButtonDown = false
            lastHoverClickMs = 0L
            lastTriggerMs = 0L
        }

        /**
         * Feed one line from `getevent -l /dev/input/eventX`.
         * Returns `true` when a valid hover barrel double-click (or single-tap if configured)
         * should toggle InkGlass Writing <-> Standby mode.
         */
        fun onLine(
            rawLine: String,
            nowMs: Long,
            profile: SpenGestureEngine.ModeSwitchGesture
        ): Boolean {
            if (profile == SpenGestureEngine.ModeSwitchGesture.OFF) return false
            val line = rawLine.trim()
            if (line.isEmpty()) return false

            // Strip optional `[  123.456789]` prefix if present
            val cleaned = if (line.startsWith("[")) {
                val close = line.indexOf(']')
                if (close > 0 && close + 1 < line.length) line.substring(close + 1).trim() else line
            } else {
                line
            }

            val parts = cleaned.split(Regex("\\s+"))
            if (parts.size < 3) return false
            val evType = parts[0]
            if (evType != "EV_KEY" && evType != "0001") return false

            val code = parts[1]
            val valueStr = parts[2]
            val isDown = valueStr == "DOWN" || valueStr == "00000001" || valueStr == "1"
            val isUp = valueStr == "UP" || valueStr == "00000000" || valueStr == "0"
            if (!isDown && !isUp) return false

            when (code) {
                "BTN_DIGI", "BTN_TOOL_PEN", "BTN_TOOL_RUBBER", "0140", "0141" -> {
                    everSawHoverEvent = true
                    inHover = isDown
                    if (!isDown) {
                        tipTouching = false
                        stylusButtonDown = false
                    }
                    return false
                }
                "BTN_TOUCH", "014a" -> {
                    tipTouching = isDown
                    if (isDown) {
                        // Tip touched screen — cancel any pending hover click so erasing/writing never toggles
                        lastHoverClickMs = 0L
                    }
                    return false
                }
                "BTN_STYLUS", "BTN_STYLUS2", "014b", "014c" -> {
                    val wasDown = stylusButtonDown
                    stylusButtonDown = isDown
                    if (!isDown || wasDown) return false

                    // Must NOT be touching the screen (hover only)
                    if (tipTouching) return false
                    // If we've already observed hover bits, require inHover == true.
                    // If we attached while user was already hovering, allow it since EMR only powers BTN_STYLUS in hover.
                    if (everSawHoverEvent && !inHover) return false

                    if (nowMs - lastTriggerMs < TRIGGER_COOLDOWN_MS) {
                        return false
                    }

                    if (profile == SpenGestureEngine.ModeSwitchGesture.BUTTON_SINGLE_TAP) {
                        lastHoverClickMs = 0L
                        lastTriggerMs = nowMs
                        return true
                    }

                    // Double-click within DOUBLE_CLICK_WINDOW_MS (600ms)
                    if (lastHoverClickMs > 0L && (nowMs - lastHoverClickMs) <= DOUBLE_CLICK_WINDOW_MS) {
                        lastHoverClickMs = 0L
                        lastTriggerMs = nowMs
                        return true
                    } else {
                        lastHoverClickMs = nowMs
                        return false
                    }
                }
                else -> return false
            }
        }
    }

    private val running = AtomicBoolean(false)
    private val activeProc = AtomicReference<Process?>(null)
    private val activeRemotePid = java.util.concurrent.atomic.AtomicInteger(-1)
    private val workerThread = AtomicReference<Thread?>(null)
    @Volatile
    private var cachedDevice: DiscoveredDevice? = null

    @Volatile
    var boundDevicePath: String? = null
        private set

    fun isRunning(): Boolean = running.get()

    fun start(context: Context, onToggle: () -> Unit) {
        val appCtx = context.applicationContext
        if (!AirCommandSuppressor.hasShizukuPermission()) {
            Log.i(TAG, "skip_start shizuku_unavailable")
            return
        }
        if (!running.compareAndSet(false, true)) {
            return
        }
        val t = Thread({
            runLoop(appCtx, onToggle)
        }, "inkglass-spen-evdev").apply {
            isDaemon = true
        }
        workerThread.set(t)
        t.start()
    }

    fun stop() {
        val wasRunning = running.getAndSet(false)
        val remotePid = activeRemotePid.getAndSet(-1)
        activeProc.getAndSet(null)?.let { proc ->
            runCatching { proc.inputStream.close() }
            runCatching { proc.destroyForcibly() }
        }
        if (remotePid > 0) {
            Thread({
                runCatching {
                    spawnShizukuProcess("kill -9 $remotePid 2>/dev/null || true")?.waitFor()
                }
            }, "inkglass-evdev-reap").apply { isDaemon = true }.start()
        }
        workerThread.getAndSet(null)?.let { t ->
            runCatching { t.interrupt() }
        }
        boundDevicePath = null
        if (wasRunning) {
            Log.i(TAG, "stopped pid=$remotePid")
        }
    }

    private fun runLoop(appCtx: Context, onToggle: () -> Unit) {
        val stateMachine = EvdevSpenStateMachine()
        var retries = 0
        try {
            val device = cachedDevice ?: discoverViaShizuku()?.also { cachedDevice = it }
            if (device == null) {
                Log.i(TAG, "no_stylus_evdev_device_found")
                running.set(false)
                return
            }

            while (running.get() && retries <= 5) {
                if (!AirCommandSuppressor.hasShizukuPermission()) {
                    Log.w(TAG, "shizuku_permission_lost")
                    break
                }
                stateMachine.reset()
                val proc = spawnShizukuProcess("echo PID=\$\$; exec getevent -l ${device.path}")
                if (proc == null) {
                    Log.w(TAG, "spawn_failed path=${device.path}")
                    break
                }
                activeProc.set(proc)
                boundDevicePath = device.path
                Log.i(TAG, "bound path=${device.path} name=${device.name}")

                try {
                    BufferedReader(InputStreamReader(proc.inputStream)).use { br ->
                        var line: String? = null
                        while (running.get() && br.readLine().also { line = it } != null) {
                            val l = line ?: continue
                            if (l.startsWith("PID=")) {
                                val parsedPid = l.removePrefix("PID=").trim().toIntOrNull() ?: -1
                                if (parsedPid > 0) {
                                    activeRemotePid.set(parsedPid)
                                }
                                continue
                            }
                            val profile = InkSettings.getSpenSwitchGesture(appCtx)
                            val triggered = stateMachine.onLine(
                                rawLine = l,
                                nowMs = SystemClock.uptimeMillis(),
                                profile = profile
                            )
                            if (triggered) {
                                Log.i(TAG, "hover_double_click_trigger path=${device.path} profile=${profile.id}")
                                runCatching { onToggle() }
                            }
                        }
                    }
                } catch (e: Throwable) {
                    if (running.get()) {
                        Log.w(TAG, "stream_interrupted err=${e.javaClass.simpleName}:${e.message}")
                    }
                } finally {
                    activeProc.compareAndSet(proc, null)
                    val leftoverPid = activeRemotePid.getAndSet(-1)
                    runCatching { proc.destroyForcibly() }
                    if (leftoverPid > 0) {
                        runCatching {
                            spawnShizukuProcess("kill -9 $leftoverPid 2>/dev/null || true")?.waitFor()
                        }
                    }
                }

                if (!running.get()) break
                retries++
                val backoffMs = (retries * 600L).coerceAtMost(3000L)
                Log.w(TAG, "stream_ended_retrying attempt=$retries backoffMs=$backoffMs")
                runCatching { Thread.sleep(backoffMs) }
            }
        } finally {
            boundDevicePath = null
            running.set(false)
        }
    }

    private fun discoverViaShizuku(): DiscoveredDevice? {
        val proc = spawnShizukuProcess("getevent -pl") ?: return null
        return try {
            val out = StringBuilder()
            val reader = Thread {
                runCatching {
                    BufferedReader(InputStreamReader(proc.inputStream)).use { br ->
                        var line: String? = null
                        while (br.readLine().also { line = it } != null) {
                            out.append(line).append('\n')
                        }
                    }
                }
            }
            reader.isDaemon = true
            reader.start()
            val waiter = Thread { runCatching { proc.waitFor() } }
            waiter.isDaemon = true
            waiter.start()
            waiter.join(2500L)
            if (waiter.isAlive) runCatching { proc.destroyForcibly() }
            reader.join(400L)
            discoverStylusEventDevice(out.toString())
        } catch (t: Throwable) {
            Log.w(TAG, "discover_err ${t.javaClass.simpleName}:${t.message}")
            null
        }
    }

    private fun spawnShizukuProcess(cmd: String): Process? {
        return try {
            val method = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            )
            method.isAccessible = true
            method.invoke(null, arrayOf("sh", "-c", cmd), null, null) as Process
        } catch (t: Throwable) {
            Log.w(TAG, "spawn_err cmd=$cmd err=${t.javaClass.simpleName}:${t.message}")
            null
        }
    }
}
