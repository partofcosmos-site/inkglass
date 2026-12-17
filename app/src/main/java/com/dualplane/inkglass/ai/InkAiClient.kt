package com.dualplane.inkglass.ai

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Base64
import com.dualplane.inkglass.InkSettings
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Stateless HTTP/2 + SSE Circle-to-Solve AI client (Zero WebSockets, Zero SDK bloat).
 *
 * v6.7.0:
 * - Removed deprecated gemini-2.5-flash (HTTP 404) from cascade; active Gemini 3 cascade
 * - Stronger anti-LaTeX-slop SYSTEM_PROMPT + raw streaming passthrough to MathMarkdownFormatter
 * - Instant cancellation via HttpURLConnection.disconnect() on cached thread pool
 * - Thinking-part filtering + maxOutputTokens=4096 + empty-response failover
 * - Multi-key round-robin across PersonalKeyVault + user key
 */
object InkAiClient {

    private val executor = Executors.newCachedThreadPool()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val keyCursor = AtomicInteger(0)

    private val GEMINI_CASCADE = listOf(
        "gemini-3-flash-preview",
        "gemini-3.1-flash-lite",
        "gemini-3.5-flash-lite",
        "gemini-flash-latest"
    )

    private fun redactSecrets(msg: String): String =
        msg.replace(Regex("(key=)[^&\\s]+", RegexOption.IGNORE_CASE), "$1[REDACTED]")

    private const val SYSTEM_PROMPT =
        "You are InkGlass STEM AI. The user circled, highlighted, or handwrote on their Android screen. " +
        "Lead immediately with the exact final answer or core insight, then crisp step-by-step reasoning. " +
        "IMPORTANT FORMATTING RULE: Unless the user explicitly asks for LaTeX, NEVER output raw LaTeX commands " +
        "(\\frac, \\left, \\right, \\mathbf, \\text, \\, ) or $ / $$ delimiters. Instead, write clean plain Unicode math " +
        "(e.g. x\u00B3/3, \u221A(x + 1), \u222B\u2080\u00B3 x\u00B2 dx = 9, \u03C0, \u2264, \u2265, \u2260, \u00D7, \u00F7, \u00B1, \u03B8, \u0394, \u2192) " +
        "and concise bullet/numbered steps with **bold** for key results so it renders cleanly in a compact overlay card."

    class StreamHandle {
        @Volatile var cancelled: Boolean = false
        @Volatile internal var activeConn: HttpURLConnection? = null

        fun cancel() {
            cancelled = true
            val conn = activeConn
            activeConn = null
            if (conn != null) {
                executor.execute { runCatching { conn.disconnect() } }
            }
        }
    }

    fun downscaleAndEncodeJpeg(bitmap: Bitmap, maxEdge: Int = 1600, quality: Int = 84): String {
        val w = bitmap.width
        val h = bitmap.height
        val longest = max(w, h)
        val scaled = if (longest > maxEdge && longest > 0) {
            val ratio = maxEdge.toFloat() / longest.toFloat()
            Bitmap.createScaledBitmap(
                bitmap,
                (w * ratio).roundToInt().coerceAtLeast(1),
                (h * ratio).roundToInt().coerceAtLeast(1),
                true
            )
        } else {
            bitmap
        }
        val baos = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, baos)
        if (scaled !== bitmap) scaled.recycle()
        return Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
    }

    fun formatReadableMath(raw: String): String =
        MathMarkdownFormatter.toReadablePlainText(raw, preserveRawLatex = false)

    fun solveAsync(
        context: Context,
        compositeBitmap: Bitmap,
        userPrompt: String,
        onDelta: (delta: String, fullRawText: String) -> Unit,
        onComplete: (fullRawText: String, modelUsed: String) -> Unit,
        onError: (message: String) -> Unit
    ): StreamHandle {
        val handle = StreamHandle()
        val workerUrl = InkSettings.getAiWorkerUrl(context).ifBlank { PersonalKeyVault.getPersonalWorkerUrl() }
        val userKey = InkSettings.getAiGeminiKey(context).trim()
        val keyChain = buildList {
            if (userKey.isNotBlank()) add(userKey)
            for (k in PersonalKeyVault.getKeys()) {
                if (k !in this) add(k)
            }
        }

        if (workerUrl.isBlank() && keyChain.isEmpty()) {
            mainHandler.post {
                onError("No AI key or Worker URL configured. Open InkGlass Setup to add a Gemini API key or Worker URL.")
            }
            return handle
        }

        val bitmapCopy = runCatching { compositeBitmap.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
        if (bitmapCopy == null) {
            mainHandler.post { onError("Could not capture image for AI.") }
            return handle
        }

        executor.execute {
            try {
                val b64Jpeg = downscaleAndEncodeJpeg(bitmapCopy)
                bitmapCopy.recycle()
                if (handle.cancelled) return@execute

                if (workerUrl.isNotBlank()) {
                    val ok = streamViaWorker(workerUrl, keyChain.firstOrNull().orEmpty(), b64Jpeg, userPrompt, handle, onDelta, onComplete)
                    if (ok || handle.cancelled) return@execute
                }

                if (keyChain.isNotEmpty()) {
                    var lastErr = "Gemini request failed"
                    val startIdx = (keyCursor.getAndIncrement() and 0x7FFFFFFF) % keyChain.size
                    for (model in GEMINI_CASCADE) {
                        for (attempt in keyChain.indices) {
                            if (handle.cancelled) return@execute
                            val slotIdx = (startIdx + attempt) % keyChain.size
                            val err = streamViaGeminiDirect(keyChain[slotIdx], model, b64Jpeg, userPrompt, handle, onDelta, onComplete)
                            if (err == null) return@execute
                            if (handle.cancelled) return@execute
                            lastErr = "$model (key ${slotIdx + 1}/${keyChain.size}): ${redactSecrets(err)}"
                            if (err.startsWith("HTTP 404")) break
                        }
                    }
                    if (!handle.cancelled) {
                        mainHandler.post { onError(redactSecrets(lastErr)) }
                    }
                } else if (!handle.cancelled) {
                    mainHandler.post { onError("Worker endpoint unreachable and no fallback Gemini key set.") }
                }
            } catch (t: Throwable) {
                if (!handle.cancelled) {
                    mainHandler.post { onError(redactSecrets(t.message ?: "AI request failed")) }
                }
            }
        }
        return handle
    }

    private fun streamViaWorker(
        workerUrl: String,
        bearerOrKey: String,
        b64Jpeg: String,
        prompt: String,
        handle: StreamHandle,
        onDelta: (String, String) -> Unit,
        onComplete: (String, String) -> Unit
    ): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(workerUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10_000
                readTimeout = 30_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "text/event-stream")
                if (bearerOrKey.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer $bearerOrKey")
                }
            }
            handle.activeConn = conn
            val payload = JSONObject().apply {
                put("prompt", prompt)
                put("system", SYSTEM_PROMPT)
                put("image_base64", b64Jpeg)
                put("mime_type", "image/jpeg")
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }

            val code = conn.responseCode
            if (code !in 200..299) {
                conn.disconnect()
                handle.activeConn = null
                return false
            }

            val full = StringBuilder()
            val modelUsed = conn.getHeaderField("X-InkGlass-Model") ?: "Cloudflare AI Worker"
            val contentType = conn.contentType.orEmpty()
            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                if (contentType.contains("text/event-stream", ignoreCase = true)) {
                    var line: String?
                    while (reader.readLine().also { line = it } != null && !handle.cancelled) {
                        val trimmed = line!!.trim()
                        if (!trimmed.startsWith("data:")) continue
                        val data = trimmed.removePrefix("data:").trim()
                        if (data == "[DONE]" || data.isEmpty()) continue
                        val chunk = extractTextChunk(data)
                        if (chunk.isNotEmpty()) {
                            full.append(chunk)
                            val snap = full.toString()
                            mainHandler.post { if (!handle.cancelled) onDelta(chunk, snap) }
                        }
                    }
                } else {
                    val body = reader.readText()
                    val text = extractTextChunk(body).ifEmpty { body }
                    full.append(text)
                }
            }
            conn.disconnect()
            handle.activeConn = null
            if (!handle.cancelled) {
                val finalSnap = full.toString().trim()
                if (finalSnap.isEmpty()) return false
                mainHandler.post { if (!handle.cancelled) onComplete(finalSnap, modelUsed) }
            }
            true
        } catch (_: Throwable) {
            runCatching { conn?.disconnect() }
            handle.activeConn = null
            false
        }
    }

    private fun streamViaGeminiDirect(
        apiKey: String,
        model: String,
        b64Jpeg: String,
        prompt: String,
        handle: StreamHandle,
        onDelta: (String, String) -> Unit,
        onComplete: (String, String) -> Unit
    ): String? {
        var conn: HttpURLConnection? = null
        return try {
            val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$model:streamGenerateContent?alt=sse&key=$apiKey"
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10_000
                readTimeout = 30_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            handle.activeConn = conn

            val body = JSONObject().apply {
                put("systemInstruction", JSONObject().apply {
                    put("parts", JSONArray().put(JSONObject().put("text", SYSTEM_PROMPT)))
                })
                put("contents", JSONArray().put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().apply {
                        put(JSONObject().put("inlineData", JSONObject().apply {
                            put("mimeType", "image/jpeg")
                            put("data", b64Jpeg)
                        }))
                        put(JSONObject().put("text", prompt))
                    })
                }))
                put("generationConfig", JSONObject().apply {
                    put("temperature", 0.2)
                    put("maxOutputTokens", 4096)
                    if (model.contains("gemini-3")) {
                        put("thinkingConfig", JSONObject().apply {
                            put("thinkingBudget", 512)
                        })
                    }
                })
            }

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }

            val code = conn.responseCode
            if (code !in 200..299) {
                val errBody = runCatching {
                    conn.errorStream?.bufferedReader()?.readText()?.take(180)
                }.getOrNull().orEmpty()
                conn.disconnect()
                handle.activeConn = null
                return "HTTP $code ${errBody.replace('\n', ' ')}"
            }

            val full = StringBuilder()
            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                var line: String?
                while (reader.readLine().also { line = it } != null && !handle.cancelled) {
                    val trimmed = line!!.trim()
                    if (!trimmed.startsWith("data:")) continue
                    val data = trimmed.removePrefix("data:").trim()
                    if (data.isEmpty() || data == "[DONE]") continue
                    val chunk = extractTextChunk(data)
                    if (chunk.isNotEmpty()) {
                        full.append(chunk)
                        val snap = full.toString()
                        mainHandler.post { if (!handle.cancelled) onDelta(chunk, snap) }
                    }
                }
            }
            conn.disconnect()
            handle.activeConn = null
            if (!handle.cancelled) {
                val finalSnap = full.toString().trim()
                if (finalSnap.isEmpty()) {
                    return "Empty response from $model"
                }
                mainHandler.post { if (!handle.cancelled) onComplete(finalSnap, model) }
            }
            null
        } catch (t: Throwable) {
            runCatching { conn?.disconnect() }
            handle.activeConn = null
            if (handle.cancelled) null else (t.message ?: "Network error")
        }
    }

    internal fun extractTextChunk(jsonStr: String): String {
        return try {
            val obj = JSONObject(jsonStr)
            val candidates = obj.optJSONArray("candidates")
            if (candidates != null && candidates.length() > 0) {
                val parts = candidates.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
                if (parts != null) {
                    val sb = StringBuilder()
                    for (i in 0 until parts.length()) {
                        val part = parts.optJSONObject(i) ?: continue
                        if (part.optBoolean("thought", false)) continue
                        sb.append(part.optString("text", ""))
                    }
                    if (sb.isNotEmpty()) return sb.toString()
                }
            }
            val choices = obj.optJSONArray("choices")
            if (choices != null && choices.length() > 0) {
                val c0 = choices.optJSONObject(0)
                val delta = c0?.optJSONObject("delta")?.optString("content", "").orEmpty()
                if (delta.isNotEmpty()) return delta
                val msg = c0?.optJSONObject("message")?.optString("content", "").orEmpty()
                if (msg.isNotEmpty()) return msg
            }
            obj.optString("text", "").ifEmpty { obj.optString("response", "") }
        } catch (_: Throwable) {
            ""
        }
    }
}
