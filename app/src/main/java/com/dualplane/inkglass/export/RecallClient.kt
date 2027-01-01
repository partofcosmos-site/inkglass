package com.dualplane.inkglass.export

import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors

data class RecallStatus(
    val online: Boolean,
    val running: Boolean = false,
    val finalizedSegments: Int = 0,
    val coverageSec: Int = 0,
    val diskMb: Double = 0.0,
    val error: String? = null
)

data class RecallExportResult(
    val ok: Boolean,
    val path: String? = null,
    val durationSec: Double = 0.0,
    val sizeBytes: Long = 0L,
    val error: String? = null
)

/**
 * Zero-dependency localhost TCP client for the on-device 10-Min Phone Recall daemon
 * (127.0.0.1:18781). Silently hides on devices that do not run the daemon.
 */
object RecallClient {
    private const val HOST = "127.0.0.1"
    private const val PORT = 18781
    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "inkglass-recall-io").apply { isDaemon = true }
    }
    private val main = Handler(Looper.getMainLooper())

    internal fun parseStatusJson(raw: String): RecallStatus {
        val j = JSONObject(raw)
        val ok = j.optBoolean("ok", false)
        val running = j.optBoolean("running", false)
        val segs = j.optInt("finalized_count", 0)
        val bytes = j.optLong("total_ring_bytes", 0L)
        return RecallStatus(
            online = ok,
            running = running,
            finalizedSegments = segs,
            coverageSec = segs * 30,
            diskMb = bytes / (1024.0 * 1024.0),
            error = j.optString("error").ifBlank { null }
        )
    }

    internal fun parseExportJson(raw: String): RecallExportResult {
        val j = JSONObject(raw)
        val ok = j.optBoolean("ok", false)
        return RecallExportResult(
            ok = ok,
            path = j.optString("path").ifBlank { null },
            durationSec = j.optDouble("duration_sec", 0.0),
            sizeBytes = j.optLong("size_bytes", 0L),
            error = j.optString("error").ifBlank { null }
        )
    }

    private fun sendCommandSync(cmd: String, connectTimeoutMs: Int, readTimeoutMs: Int): String {
        Socket().use { sock ->
            sock.connect(InetSocketAddress(HOST, PORT), connectTimeoutMs)
            sock.soTimeout = readTimeoutMs
            val out = sock.getOutputStream()
            out.write((cmd.trim() + "\n").toByteArray(Charsets.UTF_8))
            out.flush()
            val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
            return reader.readLine() ?: throw IllegalStateException("Empty reply from recall daemon")
        }
    }

    fun checkStatusAsync(onResult: (RecallStatus) -> Unit) {
        io.execute {
            val st = runCatching {
                parseStatusJson(sendCommandSync("STATUS", connectTimeoutMs = 350, readTimeoutMs = 1200))
            }.getOrElse { RecallStatus(online = false, error = it.message) }
            main.post { onResult(st) }
        }
    }

    fun exportAndOpenAsync(
        context: Context,
        seconds: Int,
        onResult: (RecallExportResult) -> Unit
    ) {
        val appCtx = context.applicationContext
        val clamped = seconds.coerceIn(10, 600)
        io.execute {
            val res = runCatching {
                parseExportJson(sendCommandSync("EXPORT $clamped", connectTimeoutMs = 800, readTimeoutMs = 12_000))
            }.getOrElse { RecallExportResult(ok = false, error = it.message ?: "Export failed") }

            if (res.ok && !res.path.isNullOrBlank()) {
                MediaScannerConnection.scanFile(
                    appCtx,
                    arrayOf(res.path),
                    arrayOf("video/mp4")
                ) { _, uri ->
                    main.post {
                        if (uri != null) {
                            openVideoUri(appCtx, uri)
                        }
                        onResult(res)
                    }
                }
            } else {
                main.post { onResult(res) }
            }
        }
    }

    private fun openVideoUri(context: Context, uri: Uri) {
        runCatching {
            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "video/mp4")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(viewIntent)
        }
    }
}
