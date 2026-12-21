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
import java.net.HttpURLConnection
import java.net.URL

/**
 * Zero-dependency DualPlane InkBeam v1 HTTP client (v12.3.0).
 *
 * Beams screenshots & photos across Galaxy M56 5G, Tab S9 FE+, and Windows PC in <250ms
 * with zero idle background polling. Cascades:
 *   1. Custom configured Beam URL (if set in InkSettings)
 *   2. Cached last-working base URL
 *   3. http://127.0.0.1:18802 (ADB reverse tunnel, <25ms)
 *   4. http://192.168.0.7:18802 (Local Wi-Fi LAN, <40ms)
 *   5. http://100.83.134.51:18802 (Tailscale mesh, works anywhere on 5G)
 */
object InkBeamClient {

    data class BeamMeta(
        val id: String,
        val ts: Long,
        val device: String,
        val mime: String,
        val size: Int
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
        if (custom.isNotBlank()) out.add(custom.trimEnd('/'))
        lastWorkingBase?.let { out.add(it) }
        out.addAll(DEFAULT_BASES)
        return out.toList()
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

    fun pushBytes(
        context: Context,
        bytes: ByteArray,
        mime: String = "image/jpeg",
        deviceName: String = deviceLabel()
    ): BeamMeta? {
        if (bytes.isEmpty()) return null
        for (base in candidateBases(context)) {
            val result = runCatching {
                val conn = (URL("$base/inkglass/beam/push").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 900
                    readTimeout = 4500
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
                        parseMetaJson(body) ?: BeamMeta(
                            id = System.currentTimeMillis().toString(),
                            ts = System.currentTimeMillis(),
                            device = deviceName,
                            mime = mime,
                            size = bytes.size
                        )
                    } else null
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
            if (result != null) {
                lastWorkingBase = base
                return result
            }
        }
        return null
    }

    fun fetchMeta(context: Context): BeamMeta? {
        for (base in candidateBases(context)) {
            val meta = runCatching {
                val conn = (URL("$base/inkglass/beam/meta").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 750
                    readTimeout = 1500
                }
                try {
                    if (conn.responseCode in 200..299) {
                        val body = conn.inputStream.bufferedReader().use { it.readText() }
                        val obj = JSONObject(body)
                        if (!obj.optBoolean("has_image", false)) {
                            lastWorkingBase = base
                            return@runCatching BeamMeta("", 0L, "", "", 0)
                        }
                        parseMetaJson(body)?.also { lastWorkingBase = base }
                    } else null
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
            if (meta != null) {
                return if (meta.id.isEmpty()) null else meta
            }
        }
        return null
    }

    fun fetchLatestBitmap(context: Context): Pair<BeamMeta, Bitmap>? {
        for (base in candidateBases(context)) {
            val res = runCatching {
                val conn = (URL("$base/inkglass/beam/latest").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 900
                    readTimeout = 4500
                }
                try {
                    if (conn.responseCode in 200..299) {
                        val id = conn.getHeaderField("X-Beam-Id").orEmpty().ifBlank { System.currentTimeMillis().toString() }
                        val device = conn.getHeaderField("X-Beam-Device").orEmpty().ifBlank { "Peer Device" }
                        val ts = conn.getHeaderField("X-Beam-Ts")?.toLongOrNull() ?: System.currentTimeMillis()
                        val mime = conn.contentType ?: "image/jpeg"
                        val raw = conn.inputStream.use { it.readBytes() }
                        if (raw.isEmpty()) return@runCatching null
                        val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size) ?: return@runCatching null
                        runCatching {
                            File(context.applicationContext.filesDir, "last_beamed_photo.jpg").writeBytes(raw)
                        }
                        lastWorkingBase = base
                        BeamMeta(id = id, ts = ts, device = device, mime = mime, size = raw.size) to bmp
                    } else null
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
            if (res != null) return res
        }
        return null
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
