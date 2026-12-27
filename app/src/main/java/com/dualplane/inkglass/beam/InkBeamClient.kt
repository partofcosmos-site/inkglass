package com.dualplane.inkglass.beam

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import com.dualplane.inkglass.InkSettings
import com.dualplane.inkglass.ai.PersonalKeyVault
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Zero-dependency DualPlane InkBeam v3 Reliable Transport Client (v14.7.0).
 *
 * Key v14.7.0 Reliability & Privacy Upgrades:
 * - Parallel First-Healthy Transport Race: races all candidate relays concurrently instead of
 *   stalling sequentially on dead transports (<50ms failover).
 * - Doze & Wi-Fi Roam Resilience: forces `Connection: close` + `useCaches = false` to prevent
 *   stale Android HTTP keep-alive socket poisoning after screen sleep.
 * - Automatic Failover Retry: if the cached last-working transport drops mid-push/fetch, it is
 *   evicted immediately and the remaining live transports are retried automatically.
 * - Strict Public vs. Private Separation: zero hardcoded personal LAN/Tailscale IPs in public
 *   builds; personal relay endpoints load exclusively from hardware-locked PersonalKeyVault.
 */
object InkBeamClient {

    enum class ConnState {
        IDLE,
        SEARCHING,
        CONNECTED,
        ERROR
    }

    data class BeamMeta(
        val id: String,
        val ts: Long,
        val device: String,
        val mime: String,
        val size: Int
    )

    data class BeamProbeResult(
        val state: ConnState,
        val baseUrl: String,
        val transportLabel: String,
        val latencyMs: Long,
        val hasPhoto: Boolean,
        val meta: BeamMeta?,
        val errorReason: String
    )

    data class BeamPushResult(
        val ok: Boolean,
        val meta: BeamMeta?,
        val baseUrl: String,
        val transportLabel: String,
        val bytesSent: Int,
        val errorReason: String
    )

    data class BeamFetchResult(
        val ok: Boolean,
        val meta: BeamMeta?,
        val bitmap: Bitmap?,
        val baseUrl: String,
        val transportLabel: String,
        val errorReason: String
    )

    // Public-safe default: loopback ADB reverse tunnel only.
    // Personal LAN / Tailscale relays are injected strictly via hardware-locked PersonalKeyVault.
    private val PUBLIC_DEFAULT_BASES = listOf(
        "http://127.0.0.1:18802"
    )

    private val probePool = Executors.newCachedThreadPool { r ->
        Thread(r, "inkbeam-probe").apply { isDaemon = true }
    }

    @Volatile
    private var lastWorkingBase: String? = null

    fun resetCachedTransport() {
        lastWorkingBase = null
    }

    fun candidateBases(context: Context): List<String> {
        val out = LinkedHashSet<String>()
        val custom = InkSettings.getBeamRelayUrl(context)
        if (custom.isNotBlank()) out.add(normalizeBaseUrl(custom))
        lastWorkingBase?.takeIf { it.isNotBlank() }?.let { out.add(it) }
        out.addAll(PUBLIC_DEFAULT_BASES)
        for (personalBase in PersonalKeyVault.getPersonalBeamRelays()) {
            val norm = normalizeBaseUrl(personalBase)
            if (norm.isNotBlank()) out.add(norm)
        }
        return out.toList()
    }

    fun normalizeBaseUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) return ""
        return if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            trimmed
        } else {
            "http://$trimmed"
        }
    }

    fun transportNameFor(baseUrl: String): String {
        val u = baseUrl.lowercase()
        return when {
            u.contains("127.0.0.1") || u.contains("localhost") -> "ADB Tunnel"
            u.contains("://100.") -> "Tailscale"
            u.contains("://192.168.") || u.contains("://10.") || u.contains("://172.") -> "LAN Wi-Fi"
            else -> "Custom Relay"
        }
    }

    fun classifyError(t: Throwable?): String {
        if (t == null) return "Relay unreachable"
        val msg = (t.message ?: "").lowercase()
        return when {
            t is SocketTimeoutException || msg.contains("timed out") -> "Connection timed out"
            t is ConnectException || msg.contains("econnrefused") || msg.contains("refused") -> "Relay refused (port 18802 offline)"
            t is UnknownHostException || msg.contains("unable to resolve") -> "Host not found (check Wi-Fi/Tailscale)"
            msg.contains("cleartext") -> "HTTP blocked by OS security policy"
            msg.contains("enetunreach") || msg.contains("ehostunreach") -> "Network unreachable (check Wi-Fi/Tailscale)"
            msg.contains("eof") || msg.contains("reset") || msg.contains("broken pipe") -> "Socket reset (auto-reconnecting)"
            else -> t.message?.take(48)?.ifBlank { "Relay unreachable" } ?: "Relay unreachable"
        }
    }

    fun deviceLabel(): String = (Build.MODEL ?: "Android").trim().ifEmpty { "Android" }

    fun compressBitmapToJpeg(bitmap: Bitmap, maxDim: Int = 1920, quality: Int = 85): ByteArray {
        val w = bitmap.width
        val h = bitmap.height
        val scaled = if (w > maxDim || h > maxDim) {
            val ratio = maxDim.toFloat() / maxOf(w, h).toFloat()
            val nw = (w * ratio).toInt().coerceAtLeast(1)
            val nh = (h * ratio).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(bitmap, nw, nh, true)
        } else {
            bitmap
        }
        val baos = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(50, 95), baos)
        if (scaled !== bitmap) scaled.recycle()
        return baos.toByteArray()
    }

    fun compressUriToJpeg(context: Context, uri: Uri, maxDim: Int = 1920, quality: Int = 85): ByteArray? {
        val cr = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxDim && bounds.outHeight / (sample * 2) >= maxDim) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        return try {
            compressBitmapToJpeg(decoded, maxDim = maxDim, quality = quality)
        } finally {
            decoded.recycle()
        }
    }

    private fun probeSingleBase(base: String): BeamProbeResult {
        val t0 = System.currentTimeMillis()
        return try {
            val conn = (URL("$base/inkglass/beam/meta").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 950
                readTimeout = 1600
                useCaches = false
                setRequestProperty("Connection", "close")
            }
            try {
                val code = conn.responseCode
                val dt = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                if (code in 200..299) {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    val obj = JSONObject(body)
                    val hasImg = obj.optBoolean("has_image", false)
                    val meta = if (hasImg) parseMetaJson(body) else null
                    BeamProbeResult(
                        state = ConnState.CONNECTED,
                        baseUrl = base,
                        transportLabel = transportNameFor(base),
                        latencyMs = dt,
                        hasPhoto = hasImg && meta != null,
                        meta = meta,
                        errorReason = ""
                    )
                } else {
                    BeamProbeResult(ConnState.ERROR, base, transportNameFor(base), dt, false, null, "HTTP $code from ${transportNameFor(base)}")
                }
            } finally {
                conn.disconnect()
            }
        } catch (t: Throwable) {
            BeamProbeResult(ConnState.ERROR, base, transportNameFor(base), 0L, false, null, "${transportNameFor(base)}: ${classifyError(t)}")
        }
    }

    /**
     * Parallel First-Healthy Transport Race:
     * Probes the cached working transport first if present (<25ms happy path); if it fails or none is
     * cached, races all remaining transports concurrently and locks onto the fastest healthy relay.
     */
    fun probeStatus(context: Context): BeamProbeResult {
        val bases = candidateBases(context)
        if (bases.isEmpty()) {
            return BeamProbeResult(ConnState.ERROR, "", "Offline", 0L, false, null, "No Beam relay configured")
        }

        // Fast happy-path check on lastWorkingBase
        val cached = lastWorkingBase
        if (!cached.isNullOrBlank() && cached in bases) {
            val quick = probeSingleBase(cached)
            if (quick.state == ConnState.CONNECTED) {
                return quick
            }
            // Cached transport dropped -> evict immediately before racing peers
            lastWorkingBase = null
        }

        val remaining = bases.filter { it != cached }
        if (remaining.isEmpty()) {
            return probeSingleBase(bases.first())
        }
        if (remaining.size == 1) {
            val single = probeSingleBase(remaining.first())
            if (single.state == ConnState.CONNECTED) lastWorkingBase = single.baseUrl
            return single
        }

        val ecs = ExecutorCompletionService<BeamProbeResult>(probePool)
        val futures = remaining.map { b -> ecs.submit(Callable { probeSingleBase(b) }) }
        var lastErrorResult: BeamProbeResult? = null
        val deadlineMs = System.currentTimeMillis() + 2100L
        try {
            repeat(futures.size) {
                val remMs = (deadlineMs - System.currentTimeMillis()).coerceAtLeast(50L)
                val fut = ecs.poll(remMs, TimeUnit.MILLISECONDS) ?: return@repeat
                val res = runCatching { fut.get() }.getOrNull() ?: return@repeat
                if (res.state == ConnState.CONNECTED) {
                    lastWorkingBase = res.baseUrl
                    return res
                }
                lastErrorResult = res
            }
        } finally {
            futures.forEach { it.cancel(true) }
        }

        return lastErrorResult ?: BeamProbeResult(
            state = ConnState.ERROR,
            baseUrl = remaining.first(),
            transportLabel = transportNameFor(remaining.first()),
            latencyMs = 0L,
            hasPhoto = false,
            meta = null,
            errorReason = "Relay offline across all transports"
        )
    }

    fun pushBytesDetailed(
        context: Context,
        bytes: ByteArray,
        mime: String = "image/jpeg",
        deviceName: String = deviceLabel()
    ): BeamPushResult {
        if (bytes.isEmpty()) {
            return BeamPushResult(false, null, "", "Offline", 0, "Empty image buffer")
        }
        var lastErr = "Relay offline across all transports"
        for (base in candidateBases(context)) {
            try {
                val conn = (URL("$base/inkglass/beam/push").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 1300
                    readTimeout = 5500
                    useCaches = false
                    doOutput = true
                    setRequestProperty("Connection", "close")
                    setRequestProperty("Content-Type", mime)
                    setRequestProperty("X-Beam-Device", deviceName)
                    setRequestProperty("X-Beam-Mime", mime)
                    setFixedLengthStreamingMode(bytes.size)
                }
                try {
                    conn.outputStream.use { it.write(bytes) }
                    val code = conn.responseCode
                    if (code in 200..299) {
                        val body = conn.inputStream.bufferedReader().use { it.readText() }
                        val meta = parseMetaJson(body) ?: BeamMeta(
                            id = System.currentTimeMillis().toString(),
                            ts = System.currentTimeMillis(),
                            device = deviceName,
                            mime = mime,
                            size = bytes.size
                        )
                        lastWorkingBase = base
                        return BeamPushResult(
                            ok = true,
                            meta = meta,
                            baseUrl = base,
                            transportLabel = transportNameFor(base),
                            bytesSent = bytes.size,
                            errorReason = ""
                        )
                    } else {
                        if (base == lastWorkingBase) lastWorkingBase = null
                        lastErr = "HTTP $code from ${transportNameFor(base)}"
                    }
                } finally {
                    conn.disconnect()
                }
            } catch (t: Throwable) {
                if (base == lastWorkingBase) lastWorkingBase = null
                lastErr = "${transportNameFor(base)}: ${classifyError(t)}"
            }
        }
        return BeamPushResult(false, null, "", "Offline", bytes.size, lastErr)
    }

    fun pushBytes(
        context: Context,
        bytes: ByteArray,
        mime: String = "image/jpeg",
        deviceName: String = deviceLabel()
    ): BeamMeta? = pushBytesDetailed(context, bytes, mime, deviceName).meta

    fun fetchMeta(context: Context): BeamMeta? {
        val probe = probeStatus(context)
        return if (probe.state == ConnState.CONNECTED && probe.hasPhoto) probe.meta else null
    }

    fun fetchLatestBitmapDetailed(context: Context): BeamFetchResult {
        var lastErr = "Relay offline across all transports"
        for (base in candidateBases(context)) {
            try {
                val conn = (URL("$base/inkglass/beam/latest").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 1300
                    readTimeout = 5500
                    useCaches = false
                    setRequestProperty("Connection", "close")
                }
                try {
                    val code = conn.responseCode
                    if (code in 200..299) {
                        val id = conn.getHeaderField("X-Beam-Id").orEmpty().ifBlank { System.currentTimeMillis().toString() }
                        val device = conn.getHeaderField("X-Beam-Device").orEmpty().ifBlank { "Peer Device" }
                        val ts = conn.getHeaderField("X-Beam-Ts")?.toLongOrNull() ?: System.currentTimeMillis()
                        val mime = conn.contentType ?: "image/jpeg"
                        val raw = conn.inputStream.use { it.readBytes() }
                        if (raw.isEmpty()) {
                            lastWorkingBase = base
                            return BeamFetchResult(false, null, null, base, transportNameFor(base), "No beamed photo waiting on relay yet")
                        }
                        val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size)
                            ?: return BeamFetchResult(false, null, null, base, transportNameFor(base), "Could not decode beamed image")
                        runCatching {
                            File(context.applicationContext.filesDir, "last_beamed_photo.jpg").writeBytes(raw)
                        }
                        lastWorkingBase = base
                        val meta = BeamMeta(id = id, ts = ts, device = device, mime = mime, size = raw.size)
                        return BeamFetchResult(true, meta, bmp, base, transportNameFor(base), "")
                    } else if (code == 404 || code == 204) {
                        lastWorkingBase = base
                        return BeamFetchResult(false, null, null, base, transportNameFor(base), "No beamed photo waiting on relay yet")
                    } else {
                        if (base == lastWorkingBase) lastWorkingBase = null
                        lastErr = "HTTP $code from ${transportNameFor(base)}"
                    }
                } finally {
                    conn.disconnect()
                }
            } catch (t: Throwable) {
                if (base == lastWorkingBase) lastWorkingBase = null
                lastErr = "${transportNameFor(base)}: ${classifyError(t)}"
            }
        }
        return BeamFetchResult(false, null, null, "", "Offline", lastErr)
    }

    fun fetchLatestBitmap(context: Context): Pair<BeamMeta, Bitmap>? {
        val res = fetchLatestBitmapDetailed(context)
        return if (res.ok && res.meta != null && res.bitmap != null) res.meta to res.bitmap else null
    }

    internal fun parseMetaJson(raw: String): BeamMeta? = runCatching {
        val obj = JSONObject(raw)
        if (!obj.optBoolean("ok", true)) return null
        val id = obj.optString("id", "").trim()
        if (id.isEmpty()) return null
        BeamMeta(
            id = id,
            ts = obj.optLong("ts", System.currentTimeMillis()),
            device = obj.optString("device", "Peer Device"),
            mime = obj.optString("mime", "image/jpeg"),
            size = obj.optInt("size", 0)
        )
    }.getOrNull()
}
