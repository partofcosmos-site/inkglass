package com.dualplane.inkglass.ai

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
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
 * v12.4.0 Architecture:
 * - Direct Google AI Studio SSE first (using user-configured API key), with optional
 *   local loopback (127.0.0.1:20128) / custom worker / custom gateway fallback.
 * - Selectable 7-model AI Brain roster (G4 Neon default, G4 Hydro, G4 Carbon, Best Vision,
 *   Best Code, Pro Reason, and Direct API for PC-off 5G use).
 * - Emergency Direct Google AI Studio fallback when OmniRoute is unreachable.
 */
object InkAiClient {

    enum class BrainTier(
        val label: String,
        val subtitle: String,
        val accentColor: Int,
        val thinkingBudget: Int,
        val maxOutputTokens: Int,
        val gatewayModels: List<String>,
        val fallbackModels: List<String>,
        val directOnly: Boolean = false,
        val useGoogleSearch: Boolean = false
    ) {
        FAST(
            label = "Fast",
            subtitle = "Instant vision answers (~1s)",
            accentColor = 0xFFA1A1AA.toInt(),
            thinkingBudget = 0,
            maxOutputTokens = 4096,
            gatewayModels = listOf(
                "openrouter/google/gemini-3.8-flash",
                "openrouter/google/gemini-4-hydrogen",
                "openrouter/google/gemini-4-neon"
            ),
            fallbackModels = listOf(
                "gemini-3.5-flash-lite",
                "gemini-3.1-flash-lite",
                "gemini-flash-lite-latest",
                "gemini-3.8-flash"
            )
        ),
        BALANCED(
            label = "Balanced",
            subtitle = "Default vision & reasoning",
            accentColor = 0xFFF4F4F5.toInt(),
            thinkingBudget = 2048,
            maxOutputTokens = 6144,
            gatewayModels = listOf(
                "openrouter/google/gemini-4-neon",
                "openrouter/google/gemini-3.8-flash",
                "openrouter/google/gemini-4-hydrogen"
            ),
            fallbackModels = listOf(
                "gemini-3.5-flash-lite",
                "gemini-3.1-flash-lite",
                "gemini-3.8-flash",
                "gemini-flash-lite-latest"
            )
        ),
        DEEP(
            label = "Deep Work",
            subtitle = "First-principles derivation & self-check",
            accentColor = 0xFFE4E4E7.toInt(),
            thinkingBudget = 8192,
            maxOutputTokens = 8192,
            gatewayModels = listOf(
                "openrouter/google/gemini-4-neon",
                "openrouter/google/gemini-4-carbon",
                "openrouter/google/gemini-3.8-flash"
            ),
            fallbackModels = listOf(
                "gemini-3.8-flash",
                "gemini-3.5-flash-lite",
                "gemini-3.1-flash-lite",
                "gemini-flash-lite-latest"
            )
        ),
        RESEARCH(
            label = "Deep Research",
            subtitle = "Live Google Search grounding & citations",
            accentColor = 0xFF22C55E.toInt(),
            thinkingBudget = 4096,
            maxOutputTokens = 8192,
            gatewayModels = listOf(
                "openrouter/google/gemini-4-neon",
                "openrouter/google/gemini-3.8-flash"
            ),
            fallbackModels = listOf(
                "gemini-3.5-flash-lite",
                "gemini-3.8-flash",
                "gemini-3.1-flash-lite",
                "gemini-flash-lite-latest"
            ),
            directOnly = false,
            useGoogleSearch = true
        );

        fun next(): BrainTier {
            val all = entries
            return all[(ordinal + 1) % all.size]
        }

        companion object {
            fun fromName(name: String): BrainTier = when (name.uppercase()) {
                "FAST", "DIRECT" -> FAST
                "DEEP", "REASONING" -> DEEP
                "RESEARCH" -> RESEARCH
                else -> BALANCED
            }
        }
    }

    private val LOCAL_OMNIROUTE_CANDIDATES = listOf(
        "http://127.0.0.1:20128/v1/chat/completions"
    )

    @Volatile
    private var lastWorkingGatewayUrl: String? = null

    private val executor = Executors.newCachedThreadPool()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val keyCursor = AtomicInteger(0)

    private fun redactSecrets(msg: String): String =
        msg
            .replace(Regex("(key=)[^&\\s]+", RegexOption.IGNORE_CASE), "$1[REDACTED]")
            .replace(Regex("(Bearer\\s+)[A-Za-z0-9_\\-.]+", RegexOption.IGNORE_CASE), "$1[REDACTED]")

    private fun resolveGatewayCandidates(configuredUrl: String): List<String> {
        val out = LinkedHashSet<String>()
        lastWorkingGatewayUrl?.takeIf { it.isNotBlank() }?.let { out.add(it) }
        out.addAll(LOCAL_OMNIROUTE_CANDIDATES)
        configuredUrl.trim().takeIf { it.isNotBlank() }?.let { out.add(it) }
        return out.toList()
    }

    internal fun buildSystemPrompt(tier: BrainTier, modePipeline: AiModePipeline? = null): String {
        val modeBlock = if (modePipeline != null) {
            "\n" + modePipeline.systemDirective + "\n"
        } else {
            ""
        }
        val rigor = when (tier) {
            BrainTier.DEEP ->
                "Work from first principles. Derive every step cleanly, verify signs, units, dimensional consistency, and boundary/edge cases before writing the final result, and note any hidden assumption or trap. "
            BrainTier.RESEARCH ->
                "Use live Google Search grounding to verify facts, numbers, dates, papers, or technical claims visible on screen. Distinguish confirmed facts from unverified claims and cite exact figures cleanly. "
            BrainTier.BALANCED ->
                "Double-check every algebraic sign, unit, edge case, and calculation before outputting your final answer. "
            BrainTier.FAST ->
                "Be ultra-crisp, accurate, and direct. "
        }
        return "You are InkGlass AI, a precision visual assistant overlaid on the user's Android screen. " +
            "Examine ONLY what is actually visible, circled, underlined, or handwritten in the screenshot. " +
            "NEVER hallucinate a problem if none is visible — address the exact text, equation, code, diagram, or UI on screen. " +
            "Zero filler openers, zero sycophancy, zero generic disclaimers. " +
            rigor +
            modeBlock +
            "Lead immediately with the direct answer or core takeaway. " +
            "Format math with clean LaTeX (\$...\$ inline, \$\$...\$\$ display) and Markdown (**bold**, bullets, compact tables) for KaTeX."
    }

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

    fun downscaleAndEncodeJpeg(bitmap: Bitmap, maxEdge: Int = 1600, quality: Int = 88): String {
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

    /**
     * Zero-token live connection check for Public & Personal setups.
     * Pings Google AI Studio (/v1beta/models) or custom Cloudflare Worker (GET /)
     * and returns exact status + latency on the main thread.
     */
    fun testConnectionAsync(
        context: Context,
        apiKeyOverride: String = "",
        workerUrlOverride: String = "",
        onResult: (ok: Boolean, latencyMs: Long, detail: String) -> Unit
    ) {
        val key = apiKeyOverride.trim().ifBlank { InkSettings.getAiGeminiKey(context).trim() }
            .ifBlank { PersonalKeyVault.getKeys().firstOrNull().orEmpty() }
        val worker = workerUrlOverride.trim().ifBlank { InkSettings.getAiWorkerUrl(context).trim() }
            .ifBlank { PersonalKeyVault.getPersonalWorkerUrl() }
        if (key.isBlank() && worker.isBlank()) {
            mainHandler.post {
                onResult(false, 0L, "Add a free Gemini API key or Worker URL first")
            }
            return
        }
        executor.execute {
            val t0 = System.currentTimeMillis()
            if (key.isNotBlank()) {
                var conn: HttpURLConnection? = null
                try {
                    val url = URL("https://generativelanguage.googleapis.com/v1beta/models?pageSize=1&key=$key")
                    conn = (url.openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 6000
                        readTimeout = 6000
                        useCaches = false
                        setRequestProperty("Connection", "close")
                    }
                    val code = conn.responseCode
                    val dt = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                    if (code in 200..299) {
                        mainHandler.post { onResult(true, dt, "Connected · Gemini AI Studio (${dt}ms)") }
                        return@execute
                    } else if (worker.isBlank()) {
                        val hint = when (code) {
                            400, 403 -> "Invalid or restricted Gemini API key (HTTP $code)"
                            429 -> "Gemini key rate-limited (HTTP 429)"
                            else -> "Gemini API returned HTTP $code"
                        }
                        mainHandler.post { onResult(false, dt, hint) }
                        return@execute
                    }
                } catch (t: Throwable) {
                    if (worker.isBlank()) {
                        val dt = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                        mainHandler.post { onResult(false, dt, redactSecrets(t.message ?: "Network error")) }
                        return@execute
                    }
                } finally {
                    runCatching { conn?.disconnect() }
                }
            }
            if (worker.isNotBlank()) {
                var conn: HttpURLConnection? = null
                val t1 = System.currentTimeMillis()
                try {
                    val norm = if (worker.startsWith("http://", true) || worker.startsWith("https://", true)) worker else "https://$worker"
                    conn = (URL(norm).openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 6000
                        readTimeout = 6000
                        useCaches = false
                        setRequestProperty("Connection", "close")
                    }
                    val code = conn.responseCode
                    val dt = (System.currentTimeMillis() - t1).coerceAtLeast(1L)
                    if (code in 200..299) {
                        mainHandler.post { onResult(true, dt, "Connected · Worker Relay (${dt}ms)") }
                    } else {
                        mainHandler.post { onResult(false, dt, "Worker returned HTTP $code") }
                    }
                } catch (t: Throwable) {
                    val dt = (System.currentTimeMillis() - t1).coerceAtLeast(1L)
                    mainHandler.post { onResult(false, dt, redactSecrets(t.message ?: "Worker unreachable")) }
                } finally {
                    runCatching { conn?.disconnect() }
                }
            }
        }
    }

    fun formatReadableMath(raw: String): String =
        MathMarkdownFormatter.toReadablePlainText(raw, preserveRawLatex = false)

    fun solveAsync(
        context: Context,
        compositeBitmap: Bitmap,
        userPrompt: String,
        tier: BrainTier = BrainTier.BALANCED,
        modePipeline: AiModePipeline? = null,
        history: List<Pair<String, String>> = emptyList(),
        onThinking: ((status: String) -> Unit)? = null,
        onDelta: (delta: String, fullRawText: String) -> Unit,
        onComplete: (fullRawText: String, modelUsed: String) -> Unit,
        onError: (message: String) -> Unit
    ): StreamHandle {
        val handle = StreamHandle()
        val gatewayUrl = PersonalKeyVault.getPersonalGatewayUrl()
        val gatewayToken = PersonalKeyVault.getPersonalGatewayToken()
        val workerUrl = InkSettings.getAiWorkerUrl(context).ifBlank { PersonalKeyVault.getPersonalWorkerUrl() }
        val userKey = InkSettings.getAiGeminiKey(context).trim()
        val keyChain = buildList {
            if (userKey.isNotBlank()) add(userKey)
            for (k in PersonalKeyVault.getKeys()) {
                if (k !in this) add(k)
            }
        }

        if (gatewayToken.isBlank() && workerUrl.isBlank() && keyChain.isEmpty()) {
            mainHandler.post {
                onError("No AI gateway or key configured. Tap ✦ AI Picker -> Gemini App or open InkGlass Setup.")
            }
            return handle
        }

        val bitmapCopy = runCatching { compositeBitmap.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
        if (bitmapCopy == null) {
            mainHandler.post { onError("Could not capture image for AI.") }
            return handle
        }

        val systemPrompt = buildSystemPrompt(tier, modePipeline)

        executor.execute {
            try {
                val b64Jpeg = downscaleAndEncodeJpeg(bitmapCopy)
                bitmapCopy.recycle()
                if (handle.cancelled) return@execute

                var lastErr = "AI request failed"

                // TIER 1: Direct Google AI Studio SSE (live-verified 1.2s-1.7s vision TTFT across 4 rotating keys)
                if (keyChain.isNotEmpty() && !handle.cancelled) {
                    val startIdx = (keyCursor.getAndIncrement() and 0x7FFFFFFF) % keyChain.size
                    for (model in tier.fallbackModels) {
                        for (attempt in keyChain.indices) {
                            if (handle.cancelled) return@execute
                            val slotIdx = (startIdx + attempt) % keyChain.size
                            val err = streamViaGeminiDirect(
                                apiKey = keyChain[slotIdx],
                                model = model,
                                systemPrompt = systemPrompt,
                                tier = tier,
                                b64Jpeg = b64Jpeg,
                                prompt = userPrompt,
                                history = history,
                                handle = handle,
                                onThinking = onThinking,
                                onDelta = onDelta,
                                onComplete = onComplete
                            )
                            if (err == null || handle.cancelled) return@execute
                            lastErr = "$model (key ${slotIdx + 1}/${keyChain.size}): ${redactSecrets(err)}"
                            Log.w("InkAi", "Direct failed: $lastErr")
                            if (err.startsWith("HTTP 404") || err.startsWith("HTTP 400") || err.contains("timed out", ignoreCase = true)) break
                        }
                    }
                }

                // TIER 2: Custom Worker Relay (if configured)
                if (!tier.directOnly && workerUrl.isNotBlank() && !handle.cancelled) {
                    val ok = streamViaWorker(workerUrl, keyChain.firstOrNull().orEmpty(), systemPrompt, b64Jpeg, userPrompt, handle, onDelta, onComplete)
                    if (ok || handle.cancelled) return@execute
                }

                // TIER 3: Multi-hop OmniRoute Gateway Fallback (8s fast timeout so vision never hangs)
                if (!tier.directOnly && gatewayToken.isNotBlank() && tier.gatewayModels.isNotEmpty() && !handle.cancelled) {
                    val candidates = resolveGatewayCandidates(gatewayUrl)
                    outer@ for (endpoint in candidates) {
                        if (handle.cancelled) return@execute
                        for (model in tier.gatewayModels) {
                            if (handle.cancelled) return@execute
                            val err = streamViaOpenAiGateway(
                                gatewayUrl = endpoint,
                                bearerToken = gatewayToken,
                                model = model,
                                systemPrompt = systemPrompt,
                                maxTokens = tier.maxOutputTokens,
                                b64Jpeg = b64Jpeg,
                                prompt = userPrompt,
                                handle = handle,
                                onDelta = onDelta,
                                onComplete = { txt, mdl ->
                                    lastWorkingGatewayUrl = endpoint
                                    onComplete(txt, mdl)
                                }
                            )
                            if (err == null || handle.cancelled) return@execute
                            lastErr = "OmniRoute/$model: ${redactSecrets(err)}"
                            Log.w("InkAi", "Gateway failed ($endpoint): $lastErr")
                            if (err.contains("Unable to resolve", ignoreCase = true) ||
                                err.contains("ConnectException", ignoreCase = true) ||
                                err.contains("Failed to connect", ignoreCase = true) ||
                                err.contains("timed out", ignoreCase = true) ||
                                err.startsWith("HTTP 401")
                            ) {
                                continue@outer
                            }
                        }
                    }
                }

                if (!handle.cancelled) {
                    mainHandler.post { onError(redactSecrets(lastErr)) }
                }
            } catch (t: Throwable) {
                if (!handle.cancelled) {
                    mainHandler.post { onError(redactSecrets(t.message ?: "AI request failed")) }
                }
            }
        }
        return handle
    }

    private fun streamViaOpenAiGateway(
        gatewayUrl: String,
        bearerToken: String,
        model: String,
        systemPrompt: String,
        maxTokens: Int,
        b64Jpeg: String,
        prompt: String,
        handle: StreamHandle,
        onDelta: (String, String) -> Unit,
        onComplete: (String, String) -> Unit
    ): String? {
        var conn: HttpURLConnection? = null
        return try {
            val isLocalHop = gatewayUrl.startsWith("http://127.0.0.1") ||
                gatewayUrl.startsWith("http://192.168.") ||
                gatewayUrl.startsWith("http://100.")
            conn = (URL(gatewayUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = if (isLocalHop) 2_200 else 2_800
                readTimeout = 8_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "text/event-stream")
                setRequestProperty("Authorization", "Bearer $bearerToken")
            }
            handle.activeConn = conn

            val userContent = JSONArray().apply {
                put(JSONObject().apply {
                    put("type", "image_url")
                    put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$b64Jpeg"))
                })
                put(JSONObject().apply {
                    put("type", "text")
                    put("text", prompt)
                })
            }

            val body = JSONObject().apply {
                put("model", model)
                put("stream", true)
                put("temperature", 0.2)
                put("max_tokens", maxTokens)
                put("messages", JSONArray().apply {
                    put(JSONObject().put("role", "system").put("content", systemPrompt))
                    put(JSONObject().put("role", "user").put("content", userContent))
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
            var actualModel = model.removePrefix("openrouter/google/").removePrefix("openrouter/")
            val contentType = conn.contentType.orEmpty()
            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                if (contentType.contains("text/event-stream", ignoreCase = true)) {
                    var line: String?
                    while (reader.readLine().also { line = it } != null && !handle.cancelled) {
                        val trimmed = line!!.trim()
                        if (!trimmed.startsWith("data:")) continue
                        val data = trimmed.removePrefix("data:").trim()
                        if (data.isEmpty() || data == "[DONE]") continue
                        val reportedModel = extractModelName(data)
                        if (reportedModel.isNotEmpty() && !reportedModel.equals("keepalive", ignoreCase = true)) {
                            actualModel = reportedModel.removePrefix("google/").removePrefix("openrouter/google/")
                        }
                        val chunk = extractTextChunk(data)
                        if (chunk.isNotEmpty()) {
                            full.append(chunk)
                            val snap = full.toString()
                            mainHandler.post { if (!handle.cancelled) onDelta(chunk, snap) }
                        }
                    }
                } else {
                    val rawBody = reader.readText()
                    val reportedModel = extractModelName(rawBody)
                    if (reportedModel.isNotEmpty()) {
                        actualModel = reportedModel.removePrefix("google/").removePrefix("openrouter/google/")
                    }
                    val text = extractTextChunk(rawBody)
                    if (text.isNotEmpty()) full.append(text)
                }
            }
            conn.disconnect()
            handle.activeConn = null
            if (!handle.cancelled) {
                val finalSnap = full.toString().trim()
                if (finalSnap.isEmpty()) {
                    return "Empty response from $model"
                }
                val hopTag = when {
                    gatewayUrl.contains("127.0.0.1") -> "USB/ADB"
                    gatewayUrl.contains("192.168.") -> "LAN"
                    gatewayUrl.contains("100.") -> "TS"
                    else -> "Funnel"
                }
                mainHandler.post { if (!handle.cancelled) onComplete(finalSnap, "$actualModel ($hopTag)") }
            }
            null
        } catch (t: Throwable) {
            runCatching { conn?.disconnect() }
            handle.activeConn = null
            if (handle.cancelled) null else (t.message ?: t.javaClass.simpleName)
        }
    }

    private fun streamViaWorker(
        workerUrl: String,
        bearerOrKey: String,
        systemPrompt: String,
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
                connectTimeout = 6_000
                readTimeout = 18_000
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
                put("system", systemPrompt)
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
        systemPrompt: String,
        tier: BrainTier,
        b64Jpeg: String,
        prompt: String,
        history: List<Pair<String, String>>,
        handle: StreamHandle,
        onThinking: ((String) -> Unit)?,
        onDelta: (String, String) -> Unit,
        onComplete: (String, String) -> Unit
    ): String? {
        var conn: HttpURLConnection? = null
        return try {
            val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$model:streamGenerateContent?alt=sse&key=$apiKey"
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8_000
                readTimeout = 45_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            handle.activeConn = conn

            val contentsArr = JSONArray()
            if (history.isEmpty()) {
                contentsArr.put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().apply {
                        put(JSONObject().put("inlineData", JSONObject().apply {
                            put("mimeType", "image/jpeg")
                            put("data", b64Jpeg)
                        }))
                        put(JSONObject().put("text", prompt))
                    })
                })
            } else {
                history.takeLast(4).forEachIndexed { idx, (uMsg, mMsg) ->
                    contentsArr.put(JSONObject().apply {
                        put("role", "user")
                        put("parts", JSONArray().apply {
                            if (idx == 0) {
                                put(JSONObject().put("inlineData", JSONObject().apply {
                                    put("mimeType", "image/jpeg")
                                    put("data", b64Jpeg)
                                }))
                            }
                            put(JSONObject().put("text", uMsg))
                        })
                    })
                    contentsArr.put(JSONObject().apply {
                        put("role", "model")
                        put("parts", JSONArray().put(JSONObject().put("text", mMsg.take(2400))))
                    })
                }
                contentsArr.put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                })
            }

            val body = JSONObject().apply {
                put("systemInstruction", JSONObject().apply {
                    put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
                })
                put("contents", contentsArr)
                if (tier.useGoogleSearch && !model.contains("lite")) {
                    put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
                }
                put("generationConfig", JSONObject().apply {
                    put("temperature", if (tier == BrainTier.DEEP || tier == BrainTier.RESEARCH) 0.15 else 0.2)
                    put("maxOutputTokens", tier.maxOutputTokens)
                    if (tier.thinkingBudget > 0 && !model.contains("lite")) {
                        put("thinkingConfig", JSONObject().apply {
                            put("thinkingBudget", tier.thinkingBudget)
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
            val sources = LinkedHashMap<String, String>()
            var notifiedThinking = false
            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                var line: String?
                while (reader.readLine().also { line = it } != null && !handle.cancelled) {
                    val trimmed = line!!.trim()
                    if (!trimmed.startsWith("data:")) continue
                    val data = trimmed.removePrefix("data:").trim()
                    if (data.isEmpty() || data == "[DONE]") continue

                    runCatching {
                        val obj = JSONObject(data)
                        val c0 = obj.optJSONArray("candidates")?.optJSONObject(0)
                        val parts = c0?.optJSONObject("content")?.optJSONArray("parts")
                        if (!notifiedThinking && parts != null) {
                            for (i in 0 until parts.length()) {
                                if (parts.optJSONObject(i)?.optBoolean("thought", false) == true) {
                                    notifiedThinking = true
                                    val msg = if (tier.useGoogleSearch) "Searching & reasoning\u2026" else "Reasoning\u2026"
                                    mainHandler.post { if (!handle.cancelled) onThinking?.invoke(msg) }
                                    break
                                }
                            }
                        }
                        val gm = c0?.optJSONObject("groundingMetadata")
                        val chunks = gm?.optJSONArray("groundingChunks")
                        if (chunks != null) {
                            for (i in 0 until chunks.length()) {
                                val web = chunks.optJSONObject(i)?.optJSONObject("web") ?: continue
                                val uri = web.optString("uri", "").trim()
                                val title = web.optString("title", "").trim().ifBlank { uri }
                                if (uri.isNotEmpty() && !sources.containsKey(uri)) {
                                    sources[uri] = title
                                }
                            }
                        }
                    }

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
                var finalSnap = full.toString().trim()
                if (finalSnap.isEmpty()) {
                    return "Empty response from $model"
                }
                if (sources.isNotEmpty()) {
                    val srcBlock = buildString {
                        append("\n\n### Sources\n")
                        sources.entries.take(6).forEachIndexed { idx, (uri, title) ->
                            append("${idx + 1}. [$title]($uri)\n")
                        }
                    }
                    finalSnap += srcBlock
                }
                val suffix = if (sources.isNotEmpty()) " \u00B7 ${sources.size} sources" else ""
                mainHandler.post { if (!handle.cancelled) onComplete(finalSnap, "Direct \u00B7 $model$suffix") }
            }
            null
        } catch (t: Throwable) {
            runCatching { conn?.disconnect() }
            handle.activeConn = null
            if (handle.cancelled) null else (t.message ?: "Network error")
        }
    }

    private fun extractModelName(jsonStr: String): String {
        return try {
            JSONObject(jsonStr).optString("model", "").trim()
        } catch (_: Throwable) {
            ""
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
                val deltaObj = c0?.optJSONObject("delta")
                if (deltaObj != null && !deltaObj.isNull("content")) {
                    val delta = deltaObj.optString("content", "")
                    if (delta.isNotEmpty()) return delta
                }
                val msgObj = c0?.optJSONObject("message")
                if (msgObj != null && !msgObj.isNull("content")) {
                    val msg = msgObj.optString("content", "")
                    if (msg.isNotEmpty()) return msg
                }
            }
            obj.optString("text", "").ifEmpty { obj.optString("response", "") }
        } catch (_: Throwable) {
            ""
        }
    }
}
