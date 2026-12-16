package com.dualplane.inkglass.export

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.pdf.PdfDocument
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.dualplane.inkglass.ink.InkCanvasView
import com.dualplane.inkglass.ink.InkStroke
import com.dualplane.inkglass.ink.SnappedGeometry
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Zero-MediaProjection asynchronous export pipeline (InkGlass v3.0.0):
 * 1. Strokes-only transparent PNG (MediaStore + Clipboard, works on FLAG_SECURE & during Screen Recorder)
 * 2. Scalable Vector SVG (with opacity & crisp Arrow/Circle/Rect geometry) & PDF
 * 3. Composite Screenshot (clean underlying HardwareBuffer Bitmap + single-pass vector ink)
 */
object InkExporter {

    private val ioExecutor by lazy { Executors.newSingleThreadExecutor() }
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    private fun timestamp(): String =
        SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    fun exportTransparentPngAsync(
        context: Context,
        canvasView: InkCanvasView,
        copyToClipboard: Boolean = true,
        onComplete: ((Boolean) -> Unit)? = null
    ) {
        val appCtx = context.applicationContext
        val w = canvasView.width.coerceAtLeast(1)
        val h = canvasView.height.coerceAtLeast(1)
        val snapshot = canvasView.getStrokesSnapshot()

        ioExecutor.execute {
            val ok = runCatching {
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val c = Canvas(bmp)
                c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                canvasView.renderStrokesToCanvas(c, snapshot)

                val name = "InkGlass_Transparent_${timestamp()}.png"
                saveBitmapToGallery(appCtx, bmp, name)
                if (copyToClipboard) copyBitmapToClipboard(appCtx, bmp, name)
                bmp.recycle()
            }.isSuccess
            mainHandler.post { onComplete?.invoke(ok) }
        }
    }

    fun exportCompositePngAsync(
        context: Context,
        mutableBackground: Bitmap,
        canvasView: InkCanvasView,
        onComplete: ((Boolean) -> Unit)? = null
    ) {
        val appCtx = context.applicationContext
        val loc = IntArray(2)
        canvasView.getLocationOnScreen(loc)
        val snapshot = canvasView.getStrokesSnapshot()

        ioExecutor.execute {
            val ok = runCatching {
                val c = Canvas(mutableBackground)
                c.save()
                c.translate(loc[0].toFloat(), loc[1].toFloat())
                canvasView.renderStrokesToCanvas(c, snapshot)
                c.restore()

                val name = "InkGlass_Composite_${timestamp()}.png"
                saveBitmapToGallery(appCtx, mutableBackground, name)
                copyBitmapToClipboard(appCtx, mutableBackground, name)
                mutableBackground.recycle()
            }.isSuccess
            mainHandler.post { onComplete?.invoke(ok) }
        }
    }

    fun buildSvgString(w: Int, h: Int, strokes: List<InkStroke>): String {
        val sb = StringBuilder(4096)
        sb.append("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 $w $h\">\n")
        for (s in strokes) {
            val hex = String.format(Locale.US, "#%06X", 0xFFFFFF and s.color)
            val opacity = String.format(Locale.US, "%.2f", s.opacity.coerceIn(0.05f, 1.0f))
            when (val g = s.snapped) {
                is SnappedGeometry.Arrow -> {
                    sb.append(
                        String.format(
                            Locale.US,
                            "  <path fill=\"none\" stroke=\"%s\" stroke-opacity=\"%s\" stroke-width=\"%.2f\" stroke-linecap=\"round\" stroke-linejoin=\"round\" d=\"M %.2f %.2f L %.2f %.2f M %.2f %.2f L %.2f %.2f L %.2f %.2f\" />\n",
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
                            "  <circle fill=\"none\" stroke=\"%s\" stroke-opacity=\"%s\" stroke-width=\"%.2f\" cx=\"%.2f\" cy=\"%.2f\" r=\"%.2f\" />\n",
                            hex, opacity, s.baseWidth, g.cx, g.cy, g.radius
                        )
                    )
                }
                is SnappedGeometry.Rectangle -> {
                    sb.append(
                        String.format(
                            Locale.US,
                            "  <rect fill=\"none\" stroke=\"%s\" stroke-opacity=\"%s\" stroke-width=\"%.2f\" x=\"%.2f\" y=\"%.2f\" width=\"%.2f\" height=\"%.2f\" />\n",
                            hex, opacity, s.baseWidth, g.left, g.top, g.right - g.left, g.bottom - g.top
                        )
                    )
                }
                else -> {
                    if (s.points.size < 2) continue
                    sb.append("  <path fill=\"none\" stroke=\"$hex\" stroke-opacity=\"$opacity\" stroke-width=\"${s.baseWidth}\" stroke-linecap=\"round\" stroke-linejoin=\"round\" d=\"")
                    sb.append(String.format(Locale.US, "M %.2f %.2f", s.points[0].x, s.points[0].y))
                    for (i in 1 until s.points.size) {
                        sb.append(String.format(Locale.US, " L %.2f %.2f", s.points[i].x, s.points[i].y))
                    }
                    sb.append("\" />\n")
                }
            }
        }
        sb.append("</svg>\n")
        return sb.toString()
    }

    fun exportSvgAsync(
        context: Context,
        canvasView: InkCanvasView,
        onComplete: ((Boolean) -> Unit)? = null
    ) {
        val appCtx = context.applicationContext
        val w = canvasView.width.coerceAtLeast(1)
        val h = canvasView.height.coerceAtLeast(1)
        val strokes = canvasView.getStrokesSnapshot()

        ioExecutor.execute {
            val ok = runCatching {
                val svg = buildSvgString(w, h, strokes)
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, "InkGlass_${timestamp()}.svg")
                    put(MediaStore.Downloads.MIME_TYPE, "image/svg+xml")
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/InkGlass")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = appCtx.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("MediaStore insert failed")
                resolver.openOutputStream(uri)?.use { it.write(svg.toByteArray(Charsets.UTF_8)) }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            }.isSuccess
            mainHandler.post { onComplete?.invoke(ok) }
        }
    }

    fun exportPdfAsync(
        context: Context,
        canvasView: InkCanvasView,
        onComplete: ((Boolean) -> Unit)? = null
    ) {
        val appCtx = context.applicationContext
        val w = canvasView.width.coerceAtLeast(1)
        val h = canvasView.height.coerceAtLeast(1)
        val snapshot = canvasView.getStrokesSnapshot()

        ioExecutor.execute {
            val ok = runCatching {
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
                resolver.openOutputStream(uri)?.use { pdf.writeTo(it) }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                pdf.close()
            }.isSuccess
            mainHandler.post { onComplete?.invoke(ok) }
        }
    }

    private fun saveBitmapToGallery(context: Context, bmp: Bitmap, fileName: String) {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/InkGlass")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return
        try {
            resolver.openOutputStream(uri)?.use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (t: Throwable) {
            resolver.delete(uri, null, null)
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
            val clip = ClipData.newUri(context.contentResolver, "InkGlass", uri)
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(clip)
        }
    }
}
