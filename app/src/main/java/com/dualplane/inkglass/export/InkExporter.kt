package com.dualplane.inkglass.export

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.dualplane.inkglass.ink.BrushType
import com.dualplane.inkglass.ink.InkCanvasView
import com.dualplane.inkglass.ink.InkStroke
import com.dualplane.inkglass.ink.SnappedGeometry
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

data class ExportResult(
    val ok: Boolean,
    val title: String,
    val subtitle: String,
    val contentUri: Uri? = null,
    val mimeType: String = "image/png",
    val thumbnail: Bitmap? = null,
    val width: Int = 0,
    val height: Int = 0,
    val errorMessage: String? = null
)

object InkExporter {
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    private fun timestamp(): String =
        SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    fun computeTightBounds(strokes: List<InkStroke>, canvasW: Int, canvasH: Int, paddingPx: Float = 28f): RectF? {
        if (strokes.isEmpty()) return null
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (s in strokes) {
            val b = s.bounds
            if (b.isEmpty) continue
            if (b.left < minX) minX = b.left
            if (b.top < minY) minY = b.top
            if (b.right > maxX) maxX = b.right
            if (b.bottom > maxY) maxY = b.bottom
        }
        if (minX == Float.MAX_VALUE) return null
        val l = max(0f, floor(minX - paddingPx))
        val t = max(0f, floor(minY - paddingPx))
        val r = min(canvasW.toFloat(), ceil(maxX + paddingPx))
        val b = min(canvasH.toFloat(), ceil(maxY + paddingPx))
        if (r - l < 8f || b - t < 8f) return null
        return RectF(l, t, r, b)
    }

    fun exportTransparentPngAsync(
        context: Context,
        canvasView: InkCanvasView,
        copyToClipboard: Boolean = true,
        onComplete: ((ExportResult) -> Unit)? = null
    ) {
        val appCtx = context.applicationContext
        val w = canvasView.width.coerceAtLeast(1)
        val h = canvasView.height.coerceAtLeast(1)
        val snapshot = canvasView.getStrokesSnapshot()

        ioExecutor.execute {
            val result = runCatching {
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val c = Canvas(bmp)
                c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                canvasView.renderStrokesToCanvas(c, snapshot)
                if (snapshot.isEmpty()) error("Page is blank — write something first")
                val fileName = "InkGlass_Transparent_${timestamp()}.png"
                val uri = saveBitmapToGallery(appCtx, bmp, fileName)
                val copied = if (copyToClipboard) runCatching { copyBitmapToClipboard(appCtx, bmp, fileName); true }.getOrDefault(false) else false
                val thumb = makeThumbnail(bmp)
                bmp.recycle()
                ExportResult(
                    ok = true,
                    title = "Saved Transparent PNG",
                    subtitle = "${w}x${h}${if (copied) " \u2022 Copied" else ""} \u2022 Pictures/InkGlass",
                    contentUri = uri,
                    mimeType = "image/png",
                    thumbnail = thumb,
                    width = w,
                    height = h
                )
            }.getOrElse { err ->
                ExportResult(false, "Save failed", err.message ?: "Unknown error", errorMessage = err.message)
            }
            mainHandler.post { onComplete?.invoke(result) }
        }
    }

    fun exportTightCutoutPngAsync(
        context: Context,
        canvasView: InkCanvasView,
        backgroundBitmap: Bitmap? = null,
        copyToClipboard: Boolean = true,
        onComplete: ((ExportResult) -> Unit)? = null
    ) {
        val appCtx = context.applicationContext
        val w = canvasView.width.coerceAtLeast(1)
        val h = canvasView.height.coerceAtLeast(1)
        val snapshot = canvasView.getStrokesSnapshot()
        val bgCopy = backgroundBitmap?.let { runCatching { it.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull() }

        ioExecutor.execute {
            val result = runCatching {
                val crop = computeTightBounds(snapshot, w, h, paddingPx = 32f)
                    ?: error("Draw at least one stroke to export a tight cutout")
                val cw = (crop.width()).toInt().coerceAtLeast(8)
                val ch = (crop.height()).toInt().coerceAtLeast(8)
                val outBmp = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888)
                val c = Canvas(outBmp)
                if (bgCopy != null) {
                    val srcRect = android.graphics.Rect(
                        crop.left.toInt().coerceIn(0, bgCopy.width - 1),
                        crop.top.toInt().coerceIn(0, bgCopy.height - 1),
                        crop.right.toInt().coerceIn(1, bgCopy.width),
                        crop.bottom.toInt().coerceIn(1, bgCopy.height)
                    )
                    val dstRect = android.graphics.Rect(0, 0, cw, ch)
                    c.drawBitmap(bgCopy, srcRect, dstRect, null)
                } else {
                    c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                }
                c.save()
                c.translate(-crop.left, -crop.top)
                canvasView.renderStrokesToCanvas(c, snapshot)
                c.restore()
                bgCopy?.recycle()

                val label = if (bgCopy != null) "CutoutShot" else "Cutout"
                val fileName = "InkGlass_${label}_${timestamp()}.png"
                val uri = saveBitmapToGallery(appCtx, outBmp, fileName)
                val copied = if (copyToClipboard) runCatching { copyBitmapToClipboard(appCtx, outBmp, fileName); true }.getOrDefault(false) else false
                val thumb = makeThumbnail(outBmp)
                outBmp.recycle()
                ExportResult(
                    ok = true,
                    title = if (bgCopy != null) "Saved Cropped Shot" else "Saved Ink Cutout",
                    subtitle = "${cw}x${ch}${if (copied) " \u2022 Copied" else ""} \u2022 Pictures/InkGlass",
                    contentUri = uri,
                    mimeType = "image/png",
                    thumbnail = thumb,
                    width = cw,
                    height = ch
                )
            }.getOrElse { err ->
                bgCopy?.recycle()
                ExportResult(false, "Cutout failed", err.message ?: "Draw strokes first", errorMessage = err.message)
            }
            mainHandler.post { onComplete?.invoke(result) }
        }
    }

    fun exportCompositeAsync(
        context: Context,
        backgroundBitmap: Bitmap,
        canvasView: InkCanvasView,
        copyToClipboard: Boolean = true,
        onComplete: ((ExportResult) -> Unit)? = null
    ) {
        val appCtx = context.applicationContext
        val snapshot = canvasView.getStrokesSnapshot()
        val w = backgroundBitmap.width
        val h = backgroundBitmap.height

        ioExecutor.execute {
            val result = runCatching {
                val c = Canvas(backgroundBitmap)
                canvasView.renderStrokesToCanvas(c, snapshot)
                val fileName = "InkGlass_Composite_${timestamp()}.png"
                val uri = saveBitmapToGallery(appCtx, backgroundBitmap, fileName)
                val copied = if (copyToClipboard) runCatching { copyBitmapToClipboard(appCtx, backgroundBitmap, fileName); true }.getOrDefault(false) else false
                val thumb = makeThumbnail(backgroundBitmap)
                backgroundBitmap.recycle()
                ExportResult(
                    ok = true,
                    title = "Saved Composite Shot",
                    subtitle = "${w}x${h}${if (copied) " \u2022 Copied" else ""} \u2022 Pictures/InkGlass",
                    contentUri = uri,
                    mimeType = "image/png",
                    thumbnail = thumb,
                    width = w,
                    height = h
                )
            }.getOrElse { err ->
                runCatching { backgroundBitmap.recycle() }
                ExportResult(false, "Composite save failed", err.message ?: "Unknown error", errorMessage = err.message)
            }
            mainHandler.post { onComplete?.invoke(result) }
        }
    }

    fun buildSvgString(width: Int, height: Int, strokes: List<InkStroke>): String {
        val sb = StringBuilder()
        sb.append(
            """<svg xmlns="http://www.w3.org/2000/svg" width="$width" height="$height" viewBox="0 0 $width $height">"""
        ).append('\n')

        val spotlights = strokes.mapNotNull { it.snapped as? SnappedGeometry.SpotlightRect }
        if (spotlights.isNotEmpty()) {
            sb.append("""  <defs><mask id="spotMask"><rect width="$width" height="$height" fill="white"/>""")
            for (sp in spotlights) {
                sb.append(
                    String.format(
                        Locale.US,
                        """<rect x="%.2f" y="%.2f" width="%.2f" height="%.2f" rx="14" fill="black"/>""",
                        sp.left, sp.top, sp.right - sp.left, sp.bottom - sp.top
                    )
                )
            }
            sb.append("""</mask></defs>""").append('\n')
            sb.append("""  <rect width="$width" height="$height" fill="#050810" fill-opacity="0.68" mask="url(#spotMask)"/>""").append('\n')
        }

        for (s in strokes) {
            val hex = String.format(Locale.US, "#%06X", 0xFFFFFF and s.color)
            val opacity = s.opacity.coerceIn(0.05f, 1.0f)
            when (val g = s.snapped) {
                is SnappedGeometry.Line -> {
                    sb.append(
                        String.format(
                            Locale.US,
                            """  <line x1="%.2f" y1="%.2f" x2="%.2f" y2="%.2f" stroke="%s" stroke-opacity="%.2f" stroke-width="%.2f" stroke-linecap="round"/>%n""",
                            g.x1, g.y1, g.x2, g.y2, hex, opacity, s.baseWidth
                        )
                    )
                }
                is SnappedGeometry.Arrow -> {
                    sb.append(
                        String.format(
                            Locale.US,
                            """  <g stroke="%s" stroke-opacity="%.2f" stroke-width="%.2f" stroke-linecap="round" stroke-linejoin="round" fill="none"><line x1="%.2f" y1="%.2f" x2="%.2f" y2="%.2f"/><polyline points="%.2f,%.2f %.2f,%.2f %.2f,%.2f"/></g>%n""",
                            hex, opacity, s.baseWidth,
                            g.x1, g.y1, g.x2, g.y2,
                            g.wing1X, g.wing1Y, g.x2, g.y2, g.wing2X, g.wing2Y
                        )
                    )
                }
                is SnappedGeometry.Circle -> {
                    sb.append(
                        String.format(
                            Locale.US,
                            """  <circle cx="%.2f" cy="%.2f" r="%.2f" fill="none" stroke="%s" stroke-opacity="%.2f" stroke-width="%.2f"/>%n""",
                            g.cx, g.cy, g.radius, hex, opacity, s.baseWidth
                        )
                    )
                }
                is SnappedGeometry.Rectangle -> {
                    sb.append(
                        String.format(
                            Locale.US,
                            """  <rect x="%.2f" y="%.2f" width="%.2f" height="%.2f" fill="none" stroke="%s" stroke-opacity="%.2f" stroke-width="%.2f"/>%n""",
                            g.left, g.top, g.right - g.left, g.bottom - g.top, hex, opacity, s.baseWidth
                        )
                    )
                }
                is SnappedGeometry.SpotlightRect -> {
                    sb.append(
                        String.format(
                            Locale.US,
                            """  <rect x="%.2f" y="%.2f" width="%.2f" height="%.2f" rx="14" fill="none" stroke="#38BDF8" stroke-width="3"/>%n""",
                            g.left, g.top, g.right - g.left, g.bottom - g.top
                        )
                    )
                }
                is SnappedGeometry.RedactRect -> {
                    sb.append(
                        String.format(
                            Locale.US,
                            """  <rect x="%.2f" y="%.2f" width="%.2f" height="%.2f" rx="8" fill="#0B1120" stroke="#334155" stroke-width="2"/>%n""",
                            g.left, g.top, g.right - g.left, g.bottom - g.top
                        )
                    )
                }
                is SnappedGeometry.CalloutBadge -> {
                    if (g.hasLeader) {
                        sb.append(
                            String.format(
                                Locale.US,
                                """  <line x1="%.2f" y1="%.2f" x2="%.2f" y2="%.2f" stroke="%s" stroke-width="4" stroke-linecap="round"/>%n""",
                                g.cx, g.cy, g.targetX, g.targetY, hex
                            )
                        )
                    }
                    sb.append(
                        String.format(
                            Locale.US,
                            """  <circle cx="%.2f" cy="%.2f" r="24" fill="%s" stroke="#FFFFFF" stroke-width="3"/><text x="%.2f" y="%.2f" fill="#040812" font-size="22" font-weight="bold" text-anchor="middle" dominant-baseline="central">%d</text>%n""",
                            g.cx, g.cy, hex, g.cx, g.cy, g.number
                        )
                    )
                }
                null -> {
                    if (s.points.isEmpty()) continue
                    val d = StringBuilder()
                    val p0 = s.points[0]
                    d.append(String.format(Locale.US, "M %.2f %.2f", p0.x, p0.y))
                    for (i in 1 until s.points.size) {
                        val p = s.points[i]
                        d.append(String.format(Locale.US, " L %.2f %.2f", p.x, p.y))
                    }
                    sb.append(
                        String.format(
                            Locale.US,
                            """  <path d="%s" fill="none" stroke="%s" stroke-opacity="%.2f" stroke-width="%.2f" stroke-linecap="round" stroke-linejoin="round"/>%n""",
                            d.toString(), hex, opacity, s.baseWidth
                        )
                    )
                }
            }
        }
        sb.append("</svg>\n")
        return sb.toString()
    }

    fun exportSvgAsync(
        context: Context,
        canvasView: InkCanvasView,
        onComplete: ((ExportResult) -> Unit)? = null
    ) {
        val appCtx = context.applicationContext
        val w = canvasView.width.coerceAtLeast(1)
        val h = canvasView.height.coerceAtLeast(1)
        val snapshot = canvasView.getStrokesSnapshot()

        ioExecutor.execute {
            val result = runCatching {
                val svg = buildSvgString(w, h, snapshot)
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, "InkGlass_${timestamp()}.svg")
                    put(MediaStore.Downloads.MIME_TYPE, "image/svg+xml")
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/InkGlass")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = appCtx.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("MediaStore insert failed")
                resolver.openOutputStream(uri)?.use { it.write(svg.toByteArray(Charsets.UTF_8)) } ?: error("OutputStream null")
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                ExportResult(true, "Saved Vector SVG", "Downloads/InkGlass ? ${snapshot.size} strokes", uri, "image/svg+xml", null, w, h)
            }.getOrElse { err ->
                ExportResult(false, "SVG export failed", err.message ?: "Unknown error", errorMessage = err.message)
            }
            mainHandler.post { onComplete?.invoke(result) }
        }
    }

    fun exportPdfAsync(
        context: Context,
        canvasView: InkCanvasView,
        onComplete: ((ExportResult) -> Unit)? = null
    ) {
        val appCtx = context.applicationContext
        val w = canvasView.width.coerceAtLeast(1)
        val h = canvasView.height.coerceAtLeast(1)
        val snapshot = canvasView.getStrokesSnapshot()

        ioExecutor.execute {
            val result = runCatching {
                val pdf = PdfDocument()
                val page = pdf.startPage(PdfDocument.PageInfo.Builder(w, h, 1).create())
                canvasView.renderStrokesToCanvas(page.canvas, snapshot)
                pdf.finishPage(page)

                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, "InkGlass_${timestamp()}.pdf")
                    put(MediaStore.Downloads.MIME_TYPE, "application/pdf")
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/InkGlass")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = appCtx.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("MediaStore insert failed")
                resolver.openOutputStream(uri)?.use { pdf.writeTo(it) } ?: error("OutputStream null")
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                pdf.close()
                ExportResult(true, "Saved Vector PDF", "Downloads/InkGlass ? ${w}x${h}", uri, "application/pdf", null, w, h)
            }.getOrElse { err ->
                ExportResult(false, "PDF export failed", err.message ?: "Unknown error", errorMessage = err.message)
            }
            mainHandler.post { onComplete?.invoke(result) }
        }
    }

    fun shareUri(context: Context, uri: Uri, mimeType: String = "image/png") {
        runCatching {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(intent, "Share InkGlass").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
        }
    }

    private const val SAMSUNG_NOTES_PKG = "com.samsung.android.app.notes"
    private const val SAMSUNG_NOTES_PICKER = "com.samsung.android.app.notes.memolist.MemoPickerActivity"

    fun isSamsungNotesInstalled(context: Context): Boolean = runCatching {
        context.packageManager.getPackageInfo(SAMSUNG_NOTES_PKG, 0)
        true
    }.getOrDefault(false)

    /**
     * Opens Samsung Notes' native "Add to existing note" picker (MemoPickerActivity) directly
     * for an image or PDF URI, falling back to Android's standard share sheet on other devices.
     */
    fun sendToSamsungNotes(context: Context, uri: Uri, mimeType: String = "image/png") {
        val launched = runCatching {
            val intent = Intent(Intent.ACTION_SEND).apply {
                component = ComponentName(SAMSUNG_NOTES_PKG, SAMSUNG_NOTES_PICKER)
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
        if (!launched) {
            shareUri(context, uri, mimeType)
        }
    }

    fun openUri(context: Context, uri: Uri, mimeType: String = "image/png") {
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mimeType)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
        }
    }

    private fun makeThumbnail(bmp: Bitmap): Bitmap? = runCatching {
        val maxDim = 160
        val scale = min(maxDim.toFloat() / bmp.width.coerceAtLeast(1), maxDim.toFloat() / bmp.height.coerceAtLeast(1)).coerceAtMost(1f)
        val tw = (bmp.width * scale).toInt().coerceAtLeast(1)
        val th = (bmp.height * scale).toInt().coerceAtLeast(1)
        Bitmap.createScaledBitmap(bmp, tw, th, true)
    }.getOrNull()

    private fun saveBitmapToGallery(context: Context, bmp: Bitmap, fileName: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/InkGlass")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("MediaStore gallery insert returned null")
        try {
            val out = resolver.openOutputStream(uri) ?: error("Could not open gallery output stream")
            out.use {
                if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, it)) {
                    error("PNG compression failed")
                }
            }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            return uri
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
    }

    private fun copyBitmapToClipboard(context: Context, bmp: Bitmap, fileName: String) {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(4)?.forEach { it.delete() }
        val file = File(dir, fileName)
        FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        mainHandler.post {
            runCatching {
                val clip = ClipData.newUri(context.contentResolver, "InkGlass", uri)
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(clip)
            }
        }
    }

    fun exportAllPagesPdfAsync(
        context: Context,
        canvasView: InkCanvasView,
        pages: List<List<InkStroke>>,
        onComplete: ((ExportResult) -> Unit)? = null
    ) {
        val appCtx = context.applicationContext
        val w = canvasView.width.coerceAtLeast(720)
        val h = canvasView.height.coerceAtLeast(1280)
        val nonEmptyPages = pages.filter { it.isNotEmpty() }

        ioExecutor.execute {
            val result = runCatching {
                if (nonEmptyPages.isEmpty()) error("All pages are blank — write something first")
                val doc = PdfDocument()
                try {
                    nonEmptyPages.forEachIndexed { idx, strokes ->
                        val pageInfo = PdfDocument.PageInfo.Builder(w, h, idx + 1).create()
                        val page = doc.startPage(pageInfo)
                        page.canvas.drawColor(Color.parseColor("#0B1120"))
                        canvasView.renderStrokesToCanvas(page.canvas, strokes)
                        doc.finishPage(page)
                    }
                    val fileName = "InkGlass_Notebook_${nonEmptyPages.size}p_${timestamp()}.pdf"
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                        put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOCUMENTS + "/InkGlass")
                    }
                    val uri = appCtx.contentResolver.insert(MediaStore.Files.getContentUri("external"), values)
                        ?: error("Could not create PDF in Documents/InkGlass")
                    appCtx.contentResolver.openOutputStream(uri)?.use { out -> doc.writeTo(out) }
                        ?: error("Could not open PDF stream")
                    ExportResult(
                        ok = true,
                        title = "Saved ${nonEmptyPages.size}-Page PDF",
                        subtitle = "${nonEmptyPages.size} pages \u2022 Documents/InkGlass",
                        contentUri = uri,
                        mimeType = "application/pdf",
                        width = w,
                        height = h
                    )
                } finally {
                    doc.close()
                }
            }.getOrElse { err ->
                ExportResult(false, "PDF export failed", err.message ?: "Unknown error", errorMessage = err.message)
            }
            mainHandler.post { onComplete?.invoke(result) }
        }
    }
}