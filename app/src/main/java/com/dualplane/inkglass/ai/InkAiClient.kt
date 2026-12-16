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
 * Supports:
 * 1. Custom Cloudflare Worker failover proxy (e.g. Gemini -> @cf/google/gemma-4-26b-a4b-it)
 * 2. Direct Gemini Free-Tier REST cascade: gemini-3.8-flash -> gemini-3.5-flash-lite -> gemini-2.5-flash
 */
object InkAiClient {

    private val executor = Executors.newSingleThreadExecutor()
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
        "Give a crisp, accurate, step-by-step solution or explanation. Use clean Unicode math symbols " +
        "(√, π, ∫, ∑, ≤, ≥, ≠, ±, ×, ÷, ², ³, θ, Δ, →) so it reads cleanly in a compact overlay card. " +
        "Lead directly with the final answer or core insight, then concise steps."

    data class StreamHandle(@Volatile var cancelled: Boolean = false) {
        fun cancel() { cancelled = true }
    }

    fun downscaleAndEncodeJpeg(bitmap: Bitmap, maxEdge: Int = 1280, quality: Int = 82): String {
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

    fun formatReadableMath(raw: String): String {
        return raw
            .replace("$$", "")
            .replace("$", "")
            .replace("\\times", "×")
            .replace("\\cdot", "·")
            .replace("\\div", "÷")
            .replace("\\pm", "±")
            .replace("\\le", "≤")
            .replace("\\ge", "≥")
            .replace("\\ne", "≠")
            .replace("\\approx", "≈")
            .replace("\\infty", "∞")
            .replace("\\pi", "π")
            .replace("\\theta", "θ")
            .replace("\\alpha", "α")
            .replace("\\beta", "β")
            .replace("\\gamma", "γ")
            .replace("\\delta", "δ")
            .replace("\\Delta", "Δ")
            .replace("\\lambda", "λ")
            .replace("\\mu", "μ")
            .replace("\\sigma", "σ")
            .replace("\\omega", "ω")
            .replace("\\Omega", "Ω")
            .replace("\\int", "∫")
            .replace("\\sum", "∑")
            .replace("\\sqrt", "√")
            .replace("\\rightarrow", "→")
            .replace("\\to", "→")
            .replace("\\Rightarrow", "⇒")
            .replace("^2", "²")
            .replace("^3", "³")
            .replace("**", "")
    }

    fun solveAsync(
        context: Context,
        compositeBitmap: Bitmap,
        userPrompt: String,
        onDelta: (delta: String, fullText: String) -> Unit,
        onComplete: (fullText: String, modelUsed: String) -> Unit,
        onError: (message: String) -> Unit
    ): StreamHandle {
        val handle = StreamHandle()
        val workerUrl = InkSettings.getAiWorkerUrl(context).ifBlank { PersonalKeyVault.getPersonalWorkerUrl() }
        val userKey = InkSettings.getAiGeminiKey(context)
        val keyChain = buildList {
            if (userKey.isNotBlank()) add(userKey)
            for (k in PersonalKeyVault.getKeys()) {
                if (k !in this) add(k)
            }
        }

        if (workerUrl.isBlank() && keyChain.isEmpty()) {
            mainHandler.post {
                onError("No AI key or Worker URL set yet. Open InkGlass Setup to paste a free Gemini API key or Cloudflare Worker URL.")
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
                            lastErr = "$model (slot ${slotIdx + 1}/${keyChain.size}): ${redactSecrets(err)}"
                            // If model itself is 404/not found, skip remaining keys and move to next model
                            if (err.startsWith("HTTP 404")) break
                        }
                    }
                    mainHandler.post { onError(redactSecrets(lastErr)) }
                } else {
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
        return try {
            val conn = (URL(workerUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 12_000
                readTimeout = 45_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "text/event-stream")
                if (bearerOrKey.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer $bearerOrKey")
                }
            }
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
                            val snap = formatReadableMath(full.toString())
                            mainHandler.post { onDelta(chunk, snap) }
                        }
                    }
                } else {
                    val body = reader.readText()
                    val text = extractTextChunk(body).ifEmpty { body }
                    full.append(text)
                }
            }
            conn.disconnect()
            if (!handle.cancelled) {
                val finalSnap = formatReadableMath(full.toString().trim())
                mainHandler.post { onComplete(finalSnap, modelUsed) }
            }
            true
        } catch (_: Throwable) {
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
        return try {
            val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$model:streamGenerateContent?alt=sse&key=$apiKey"
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 12_000
                readTimeout = 45_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }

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
                    put("maxOutputTokens", 1024)
                })
            }

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }

            val code = conn.responseCode
            if (code !in 200..299) {
                val errBody = runCatching {
                    conn.errorStream?.bufferedReader()?.readText()?.take(180)
                }.getOrNull().orEmpty()
                conn.disconnect()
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
                        val snap = formatReadableMath(full.toString())
                        mainHandler.post { onDelta(chunk, snap) }
                    }
                }
            }
            conn.disconnect()
            if (!handle.cancelled) {
                val finalSnap = formatReadableMath(full.toString().trim())
                mainHandler.post { onComplete(finalSnap, model) }
            }
            null
        } catch (t: Throwable) {
            t.message ?: "Network error"
        }
    }

    internal fun extractTextChunk(jsonStr: String): String {
        return try {
            val obj = JSONObject(jsonStr)
            // Gemini format
            val candidates = obj.optJSONArray("candidates")
            if (candidates != null && candidates.length() > 0) {
                val parts = candidates.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
                if (parts != null) {
                    val sb = StringBuilder()
                    for (i in 0 until parts.length()) {
                        sb.append(parts.optJSONObject(i)?.optString("text", "").orEmpty())
                    }
                    if (sb.isNotEmpty()) return sb.toString()
                }
            }
            // OpenAI / Cloudflare Workers AI format
            val choices = obj.optJSONArray("choices")
            if (choices != null && choices.length() > 0) {
                val c0 = choices.optJSONObject(0)
                val delta = c0?.optJSONObject("delta")?.optString("content", "").orEmpty()
                if (delta.isNotEmpty()) return delta
                val msg = c0?.optJSONObject("message")?.optString("content", "").orEmpty()
                if (msg.isNotEmpty()) return msg
            }
            // Simple { "text": "..." } or { "response": "..." }
            obj.optString("text", "").ifEmpty { obj.optString("response", "") }
        } catch (_: Throwable) {
            ""
        }
    }
}
