package com.dualplane.inkglass.ink

import android.content.Context
import android.graphics.Path
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * Lightweight zero-dependency vector persistence & per-app multi-page sheet store (v10.0.0).
 * Persists editable InkStroke vectors AND explicit page counts (so blank pages & page deletions
 * survive app restarts cleanly) as compact JSON in app-private filesDir.
 */
object InkSheetStore {
    const val GLOBAL_SHEET = "__global__"
    private const val FILE_NAME = "ink_sheets_v4.json"
    private const val MAX_SHEETS = 100
    private val io = Executors.newSingleThreadExecutor()

    data class LoadedNotebook(
        val sheets: MutableMap<String, MutableList<InkStroke>>,
        val pageCounts: MutableMap<String, Int>
    )

    fun saveSheetsAsync(
        context: Context,
        sheets: Map<String, List<InkStroke>>,
        pageCounts: Map<String, Int> = emptyMap()
    ) {
        val appCtx = context.applicationContext
        val snapshot = sheets.entries
            .filter { it.value.any { s -> s.ephemeralFadeMs <= 0L } }
            .take(MAX_SHEETS)
            .associate { (k, v) -> k to v.filter { it.ephemeralFadeMs <= 0L } }
        val countsSnap = HashMap(pageCounts)
        io.execute {
            runCatching {
                val json = serializeSheets(snapshot, countsSnap)
                val out = File(appCtx.filesDir, FILE_NAME)
                val tmp = File(appCtx.filesDir, "$FILE_NAME.tmp")
                tmp.writeText(json, Charsets.UTF_8)
                if (!tmp.renameTo(out)) {
                    out.writeText(json, Charsets.UTF_8)
                    tmp.delete()
                }
            }
        }
    }

    fun loadSheetsSync(context: Context): MutableMap<String, MutableList<InkStroke>> {
        return loadNotebookSync(context).sheets
    }

    fun loadNotebookSync(context: Context): LoadedNotebook {
        return runCatching {
            val f = File(context.applicationContext.filesDir, FILE_NAME)
            if (!f.exists() || f.length() <= 0L) return LoadedNotebook(mutableMapOf(), mutableMapOf())
            deserializeNotebook(f.readText(Charsets.UTF_8))
        }.getOrElse { LoadedNotebook(mutableMapOf(), mutableMapOf()) }
    }

    fun serializeSheets(
        sheets: Map<String, List<InkStroke>>,
        pageCounts: Map<String, Int> = emptyMap()
    ): String {
        val root = JSONObject()
        val mapObj = JSONObject()
        for ((key, list) in sheets) {
            val arr = JSONArray()
            for (s in list) {
                if (s.ephemeralFadeMs > 0L) continue
                val o = JSONObject()
                o.put("b", s.brush.name)
                o.put("c", s.color)
                o.put("w", s.baseWidth.toDouble())
                o.put("o", s.opacity.toDouble())
                val pts = JSONArray()
                val step = if (s.points.size > 400) 2 else 1
                var i = 0
                while (i < s.points.size) {
                    val p = s.points[i]
                    pts.put(JSONArray().put(p.x.toDouble()).put(p.y.toDouble()).put(p.pressure.toDouble()))
                    i += step
                }
                if (step > 1 && s.points.isNotEmpty()) {
                    val last = s.points.last()
                    pts.put(JSONArray().put(last.x.toDouble()).put(last.y.toDouble()).put(last.pressure.toDouble()))
                }
                o.put("p", pts)
                s.snapped?.let { g ->
                    val go = JSONObject()
                    when (g) {
                        is SnappedGeometry.Line -> {
                            go.put("t", "line")
                            go.put("x1", g.x1.toDouble()); go.put("y1", g.y1.toDouble())
                            go.put("x2", g.x2.toDouble()); go.put("y2", g.y2.toDouble())
                        }
                        is SnappedGeometry.Arrow -> {
                            go.put("t", "arrow")
                            go.put("x1", g.x1.toDouble()); go.put("y1", g.y1.toDouble())
                            go.put("x2", g.x2.toDouble()); go.put("y2", g.y2.toDouble())
                            go.put("w1x", g.wing1X.toDouble()); go.put("w1y", g.wing1Y.toDouble())
                            go.put("w2x", g.wing2X.toDouble()); go.put("w2y", g.wing2Y.toDouble())
                        }
                        is SnappedGeometry.Circle -> {
                            go.put("t", "circle")
                            go.put("cx", g.cx.toDouble()); go.put("cy", g.cy.toDouble()); go.put("r", g.radius.toDouble())
                        }
                        is SnappedGeometry.Rectangle -> {
                            go.put("t", "rect")
                            go.put("l", g.left.toDouble()); go.put("top", g.top.toDouble())
                            go.put("r", g.right.toDouble()); go.put("b", g.bottom.toDouble())
                        }
                        is SnappedGeometry.SpotlightRect -> {
                            go.put("t", "spotlight")
                            go.put("l", g.left.toDouble()); go.put("top", g.top.toDouble())
                            go.put("r", g.right.toDouble()); go.put("b", g.bottom.toDouble())
                        }
                        is SnappedGeometry.RedactRect -> {
                            go.put("t", "redact")
                            go.put("l", g.left.toDouble()); go.put("top", g.top.toDouble())
                            go.put("r", g.right.toDouble()); go.put("b", g.bottom.toDouble())
                        }
                        is SnappedGeometry.CalloutBadge -> {
                            go.put("t", "callout")
                            go.put("cx", g.cx.toDouble()); go.put("cy", g.cy.toDouble())
                            go.put("n", g.number)
                            go.put("tx", g.targetX.toDouble()); go.put("ty", g.targetY.toDouble())
                            go.put("hl", g.hasLeader)
                        }
                    }
                    o.put("g", go)
                }
                arr.put(o)
            }
            if (arr.length() > 0) mapObj.put(key, arr)
        }
        val countsObj = JSONObject()
        for ((scope, cnt) in pageCounts) {
            if (cnt >= 1) countsObj.put(scope, cnt)
        }
        root.put("v", 5)
        root.put("sheets", mapObj)
        root.put("pageCounts", countsObj)
        return root.toString()
    }

    fun deserializeSheets(raw: String): MutableMap<String, MutableList<InkStroke>> {
        return deserializeNotebook(raw).sheets
    }

    fun deserializeNotebook(raw: String): LoadedNotebook {
        val out = mutableMapOf<String, MutableList<InkStroke>>()
        val counts = mutableMapOf<String, Int>()
        val root = JSONObject(raw)
        root.optJSONObject("pageCounts")?.let { pcObj ->
            val pKeys = pcObj.keys()
            while (pKeys.hasNext()) {
                val scope = pKeys.next()
                val cnt = pcObj.optInt(scope, 1).coerceAtLeast(1)
                counts[scope] = cnt
            }
        }
        val mapObj = root.optJSONObject("sheets") ?: return LoadedNotebook(out, counts)
        val keys = mapObj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val arr = mapObj.optJSONArray(key) ?: continue
            val list = mutableListOf<InkStroke>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val brush = runCatching { BrushType.valueOf(o.optString("b", "PEN")) }.getOrDefault(BrushType.PEN)
                val color = o.optInt("c", 0xFFFFFFFF.toInt())
                val width = o.optDouble("w", 7.0).toFloat()
                val opacity = o.optDouble("o", 1.0).toFloat()
                val ptsArr = o.optJSONArray("p") ?: JSONArray()
                val pts = ArrayList<StrokePoint>(ptsArr.length())
                for (j in 0 until ptsArr.length()) {
                    val pa = ptsArr.optJSONArray(j) ?: continue
                    pts.add(
                        StrokePoint(
                            x = pa.optDouble(0, 0.0).toFloat(),
                            y = pa.optDouble(1, 0.0).toFloat(),
                            pressure = pa.optDouble(2, 0.5).toFloat(),
                            timestampNs = j * 8_000_000L
                        )
                    )
                }
                val go = o.optJSONObject("g")
                val snapped: SnappedGeometry? = when (go?.optString("t")) {
                    "line" -> SnappedGeometry.Line(
                        go.optDouble("x1").toFloat(), go.optDouble("y1").toFloat(),
                        go.optDouble("x2").toFloat(), go.optDouble("y2").toFloat()
                    )
                    "arrow" -> SnappedGeometry.Arrow(
                        go.optDouble("x1").toFloat(), go.optDouble("y1").toFloat(),
                        go.optDouble("x2").toFloat(), go.optDouble("y2").toFloat(),
                        go.optDouble("w1x").toFloat(), go.optDouble("w1y").toFloat(),
                        go.optDouble("w2x").toFloat(), go.optDouble("w2y").toFloat()
                    )
                    "circle" -> SnappedGeometry.Circle(
                        go.optDouble("cx").toFloat(), go.optDouble("cy").toFloat(),
                        go.optDouble("r").toFloat()
                    )
                    "rect" -> SnappedGeometry.Rectangle(
                        go.optDouble("l").toFloat(), go.optDouble("top").toFloat(),
                        go.optDouble("r").toFloat(), go.optDouble("b").toFloat()
                    )
                    "spotlight" -> SnappedGeometry.SpotlightRect(
                        go.optDouble("l").toFloat(), go.optDouble("top").toFloat(),
                        go.optDouble("r").toFloat(), go.optDouble("b").toFloat()
                    )
                    "redact" -> SnappedGeometry.RedactRect(
                        go.optDouble("l").toFloat(), go.optDouble("top").toFloat(),
                        go.optDouble("r").toFloat(), go.optDouble("b").toFloat()
                    )
                    "callout" -> SnappedGeometry.CalloutBadge(
                        go.optDouble("cx").toFloat(), go.optDouble("cy").toFloat(),
                        go.optInt("n", 1),
                        go.optDouble("tx").toFloat(), go.optDouble("ty").toFloat(),
                        go.optBoolean("hl", false)
                    )
                    else -> null
                }
                val ribbon = if (snapped == null && (brush == BrushType.PEN || brush == BrushType.FOUNTAIN) && pts.isNotEmpty()) {
                    LiquidInkBuilder.buildRibbonPath(pts, width, brush == BrushType.FOUNTAIN, Path())
                } else null
                list.add(
                    InkStroke(
                        brush = brush,
                        color = color,
                        baseWidth = width,
                        opacity = opacity,
                        points = pts,
                        snapped = snapped,
                        cachedRibbonPath = ribbon
                    )
                )
            }
            if (list.isNotEmpty()) out[key] = list
        }
        return LoadedNotebook(out, counts)
    }
}
