package com.dualplane.inkglass.beam

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import com.dualplane.inkglass.InkSettings
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException

/**
 * Zero-dependency DualPlane InkBeam v2 HTTP client (v14.5.1).
 *
 * Beams screenshots & photos across Galaxy M56 5G, Tab S9 FE+, and Windows PC in <250ms
 * with transparent multi-transport fallback and human-readable diagnostics:
 *   1. User-configured Custom Relay URL (InkSettings)
 *   2. Cached last-working base URL
 *   3. http://127.0.0.1:18802 (ADB reverse tunnel, <25ms)
 *   4. http://192.168.0.7:18802 (Local Wi-Fi LAN PC Relay)
 *   5. http://100.83.134.51:18802 (Tailscale Mesh PC Relay)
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

    private val DEFAULT_BASES = listOf(
        "http://127.0.0.1:18802",
        "http://192.168.0.7:18802",
        "http://100.83.134.51:18802"
    )

    @Volatile
    private var lastWorkingBase: String? = null

    fun candidateBases(context: Context): List<String> {
        val out = LinkedHashSet<String>()
        val custom = InkSettings.getBeamRelayUrl(context)
        if (custom.isNotBlank()) out.add(normalizeBaseUrl(custom))
        lastWorkingBase?.let { out.add(it) }
        out.addAll(DEFAULT_BASES)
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

    fun probeStatus(context: Context): BeamProbeResult {
        var lastErr = "Relay offline on ADB / LAN / Tailscale"
        var lastBase = ""
        for (base in candidateBases(context)) {
            lastBase = base
            val t0 = System.currentTimeMillis()
            try {
                val conn = (URL("$base/inkglass/beam/meta").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 950
                    readTimeout = 1800
                }
                try {
                    val code = conn.responseCode
                    val dt = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                    if (code in 200..299) {
                        val body = conn.inputStream.bufferedReader().use { it.readText() }
                        val obj = JSONObject(body)
                        lastWorkingBase = base
                        val hasImg = obj.optBoolean("has_image", false)
                        val meta = if (hasImg) parseMetaJson(body) else null
                        return BeamProbeResult(
                            state = ConnState.CONNECTED,
                            baseUrl = base,
                            transportLabel = transportNameFor(base),
                            latencyMs = dt,
                            hasPhoto = hasImg && meta != null,
                            meta = meta,
                            errorReason = ""
                        )
                    } else {
                        lastErr = "HTTP $code from ${transportNameFor(base)}"
                    }
                } finally {
                    conn.disconnect()
                }
            } catch (t: Throwable) {
                lastErr = "${transportNameFor(base)}: ${classifyError(t)}"
            }
        }
        return BeamProbeResult(
            state = ConnState.ERROR,
            baseUrl = lastBase,
            transportLabel = if (lastBase.isNotBlank()) transportNameFor(lastBase) else "Offline",
            latencyMs = 0L,
            hasPhoto = false,
            meta = null,
            errorReason = lastErr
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
        var lastErr = "Relay offline on ADB / LAN / Tailscale"
        for (base in candidateBases(context)) {
            try {
                val conn = (URL("$base/inkglass/beam/push").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 1200
                    readTimeout = 5000
                    doOutput = true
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
                        lastErr = "HTTP $code from ${transportNameFor(base)}"
                    }
                } finally {
                    conn.disconnect()
                }
            } catch (t: Throwable) {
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
        var lastErr = "Relay offline on ADB / LAN / Tailscale"
        for (base in candidateBases(context)) {
            try {
                val conn = (URL("$base/inkglass/beam/latest").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 1200
                    readTimeout = 5000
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
                        lastErr = "HTTP $code from ${transportNameFor(base)}"
                    }
                } finally {
                    conn.disconnect()
                }
            } catch (t: Throwable) {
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
