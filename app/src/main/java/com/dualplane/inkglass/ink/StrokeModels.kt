package com.dualplane.inkglass.ink

import android.graphics.Path
import android.graphics.RectF
import java.util.UUID

enum class BrushType {
    PEN,
    FOUNTAIN,
    HIGHLIGHTER,
    ARROW,
    LASER,
    ERASER
}

data class StrokePoint(
    val x: Float,
    val y: Float,
    val pressure: Float,
    val timestampNs: Long
)

sealed class SnappedGeometry {
    data class Line(
        val x1: Float,
        val y1: Float,
        val x2: Float,
        val y2: Float
    ) : SnappedGeometry()

    data class Arrow(
        val x1: Float,
        val y1: Float,
        val x2: Float,
        val y2: Float,
        val wing1X: Float,
        val wing1Y: Float,
        val wing2X: Float,
        val wing2Y: Float
    ) : SnappedGeometry()

    data class Circle(
        val cx: Float,
        val cy: Float,
        val radius: Float
    ) : SnappedGeometry()

    data class Rectangle(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float
    ) : SnappedGeometry()
}

data class InkStroke(
    val id: String = UUID.randomUUID().toString(),
    val brush: BrushType,
    val color: Int = 0xFF38BDF8.toInt(),
    val baseWidth: Float = 7f,
    val opacity: Float = 1.0f,
    val points: List<StrokePoint>,
    val snapped: SnappedGeometry? = null,
    val bounds: RectF = computeBounds(points, baseWidth, snapped)
) {
    /** Lazily cached closed filled ribbon Path (main thread) — eliminates per-frame tessellation. */
    @Transient
    var cachedPath: Path? = null

    fun estimatedBytes(): Int = 128 + points.size * 24

    companion object {
        fun computeBounds(pts: List<StrokePoint>, pad: Float, snapped: SnappedGeometry? = null): RectF {
            var minX = Float.MAX_VALUE
            var minY = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE
            var maxY = -Float.MAX_VALUE
            fun include(x: Float, y: Float) {
                if (x < minX) minX = x
                if (y < minY) minY = y
                if (x > maxX) maxX = x
                if (y > maxY) maxY = y
            }
            for (p in pts) include(p.x, p.y)
            when (snapped) {
                is SnappedGeometry.Line -> {
                    include(snapped.x1, snapped.y1)
                    include(snapped.x2, snapped.y2)
                }
                is SnappedGeometry.Arrow -> {
                    include(snapped.x1, snapped.y1)
                    include(snapped.x2, snapped.y2)
                    include(snapped.wing1X, snapped.wing1Y)
                    include(snapped.wing2X, snapped.wing2Y)
                }
                is SnappedGeometry.Circle -> {
                    include(snapped.cx - snapped.radius, snapped.cy - snapped.radius)
                    include(snapped.cx + snapped.radius, snapped.cy + snapped.radius)
                }
                is SnappedGeometry.Rectangle -> {
                    include(snapped.left, snapped.top)
                    include(snapped.right, snapped.bottom)
                }
                null -> Unit
            }
            if (minX == Float.MAX_VALUE) return RectF()
            val p = pad.coerceAtLeast(4f)
            return RectF(minX - p, minY - p, maxX + p, maxY + p)
        }
    }
}

sealed class UndoCommand {
    abstract fun estimatedBytes(): Int
    data class AddStroke(val stroke: InkStroke) : UndoCommand() {
        override fun estimatedBytes() = stroke.estimatedBytes()
    }
    data class RemoveStrokes(val removed: List<InkStroke>) : UndoCommand() {
        override fun estimatedBytes() = removed.sumOf { it.estimatedBytes() }
    }
    data class ClearAll(val previous: List<InkStroke>) : UndoCommand() {
        override fun estimatedBytes() = previous.sumOf { it.estimatedBytes() }
    }
}
