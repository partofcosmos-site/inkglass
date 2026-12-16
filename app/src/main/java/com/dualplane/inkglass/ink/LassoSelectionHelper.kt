package com.dualplane.inkglass.ink

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import androidx.core.content.FileProvider
import java.io.File
import kotlin.math.ceil
import kotlin.math.max

/**
 * Samsung-Notes-grade Freehand Lasso Selection geometry & System Clipboard PNG bridge.
 */
object LassoSelectionHelper {

    fun pointInPolygon(x: Float, y: Float, poly: List<Pair<Float, Float>>): Boolean {
        val n = poly.size
        if (n < 3) return false
        var inside = false
        var j = n - 1
        for (i in 0 until n) {
            val (xi, yi) = poly[i]
            val (xj, yj) = poly[j]
            val denom = (yj - yi).let { if (it == 0f) 1e-6f else it }
            val intersect = ((yi > y) != (yj > y)) && (x < (xj - xi) * (y - yi) / denom + xi)
            if (intersect) inside = !inside
            j = i
        }
        return inside
    }

    fun findStrokesInLasso(strokes: List<InkStroke>, lassoPoly: List<Pair<Float, Float>>): Set<Long> {
        if (lassoPoly.size < 3 || strokes.isEmpty()) return emptySet()
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for ((px, py) in lassoPoly) {
            if (px < minX) minX = px
            if (px > maxX) maxX = px
            if (py < minY) minY = py
            if (py > maxY) maxY = py
        }
        val polyRect = RectF(minX, minY, maxX, maxY)
        val selected = LinkedHashSet<Long>()
        for (s in strokes) {
            if (s.snapped is SnappedGeometry.SpotlightRect) continue
            if (!RectF.intersects(s.bounds, polyRect)) continue
            if (s.points.isNotEmpty()) {
                val step = max(1, s.points.size / 42)
                var hit = false
                var i = 0
                while (i < s.points.size) {
                    val pt = s.points[i]
                    if (pointInPolygon(pt.x, pt.y, lassoPoly)) {
                        hit = true
                        break
                    }
                    i += step
                }
                if (hit) selected.add(s.id)
            } else if (pointInPolygon(s.bounds.centerX(), s.bounds.centerY(), lassoPoly)) {
                selected.add(s.id)
            }
        }
        return selected
    }

    fun unionBounds(strokes: List<InkStroke>): RectF? {
        if (strokes.isEmpty()) return null
        val r = RectF(strokes.first().bounds)
        for (i in 1 until strokes.size) r.union(strokes[i].bounds)
        return r
    }

    /**
     * Renders selected strokes tightly cropped onto a transparent ARGB_8888 PNG and puts it on
     * Android's system ClipboardManager so you can paste straight into Samsung Notes, WhatsApp, or Docs!
     */
    fun copySelectionPngToSystemClipboard(
        context: Context,
        canvasView: InkCanvasView,
        selected: List<InkStroke>
    ): Boolean = runCatching {
        val b = unionBounds(selected) ?: return@runCatching false
        val pad = 28f
        val w = ceil(b.width() + pad * 2f).toInt().coerceIn(32, 2400)
        val h = ceil(b.height() + pad * 2f).toInt().coerceIn(32, 2400)
        val shifted = selected.map { it.translated(-b.left + pad, -b.top + pad, freshId = false) }

        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.TRANSPARENT)
        canvasView.renderStrokesToCanvas(c, shifted)

        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "inkglass_lasso_${System.currentTimeMillis()}.png")
        file.outputStream().use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
        bmp.recycle()

        // Retain last 6 clipboard PNGs to keep cache tiny
        dir.listFiles()?.filter { it.name.startsWith("inkglass_lasso_") }
            ?.sortedByDescending { it.lastModified() }
            ?.drop(6)
            ?.forEach { it.delete() }

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newUri(context.contentResolver, "InkGlass Selection", uri))
        true
    }.getOrDefault(false)
}
