package com.dualplane.inkglass.ink

import android.graphics.Path
import android.graphics.RectF
import java.util.concurrent.atomic.AtomicLong

enum class BrushType {
    PEN,
    FOUNTAIN,
    HIGHLIGHTER,
    ARROW,
    LASER,
    SPOTLIGHT,
    REDACT,
    CALLOUT,
    LASSO,
    ERASER
}

data class StrokePoint(
    val x: Float,
    val y: Float,
    val pressure: Float,
    val timestampNs: Long,
    val velocityPxPerSec: Float = 0f
)

sealed class SnappedGeometry {
    data class Line(val x1: Float, val y1: Float, val x2: Float, val y2: Float) : SnappedGeometry()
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
    data class Circle(val cx: Float, val cy: Float, val radius: Float) : SnappedGeometry()
    data class Rectangle(val left: Float, val top: Float, val right: Float, val bottom: Float) : SnappedGeometry()
    data class SpotlightRect(val left: Float, val top: Float, val right: Float, val bottom: Float) : SnappedGeometry()
    data class RedactRect(val left: Float, val top: Float, val right: Float, val bottom: Float) : SnappedGeometry()
    data class CalloutBadge(
        val cx: Float,
        val cy: Float,
        val number: Int,
        val targetX: Float = cx,
        val targetY: Float = cy,
        val hasLeader: Boolean = false
    ) : SnappedGeometry()

    fun translated(dx: Float, dy: Float): SnappedGeometry = when (this) {
        is Line -> copy(x1 = x1 + dx, y1 = y1 + dy, x2 = x2 + dx, y2 = y2 + dy)
        is Arrow -> copy(
            x1 = x1 + dx, y1 = y1 + dy, x2 = x2 + dx, y2 = y2 + dy,
            wing1X = wing1X + dx, wing1Y = wing1Y + dy, wing2X = wing2X + dx, wing2Y = wing2Y + dy
        )
        is Circle -> copy(cx = cx + dx, cy = cy + dy)
        is Rectangle -> copy(left = left + dx, top = top + dy, right = right + dx, bottom = bottom + dy)
        is SpotlightRect -> copy(left = left + dx, top = top + dy, right = right + dx, bottom = bottom + dy)
        is RedactRect -> copy(left = left + dx, top = top + dy, right = right + dx, bottom = bottom + dy)
        is CalloutBadge -> copy(cx = cx + dx, cy = cy + dy, targetX = targetX + dx, targetY = targetY + dy)
    }

    fun scaled(px: Float, py: Float, s: Float): SnappedGeometry = when (this) {
        is Line -> copy(
            x1 = px + (x1 - px) * s, y1 = py + (y1 - py) * s,
            x2 = px + (x2 - px) * s, y2 = py + (y2 - py) * s
        )
        is Arrow -> copy(
            x1 = px + (x1 - px) * s, y1 = py + (y1 - py) * s,
            x2 = px + (x2 - px) * s, y2 = py + (y2 - py) * s,
            wing1X = px + (wing1X - px) * s, wing1Y = py + (wing1Y - py) * s,
            wing2X = px + (wing2X - px) * s, wing2Y = py + (wing2Y - py) * s
        )
        is Circle -> copy(cx = px + (cx - px) * s, cy = py + (cy - py) * s, radius = (radius * s).coerceAtLeast(4f))
        is Rectangle -> copy(
            left = px + (left - px) * s, top = py + (top - py) * s,
            right = px + (right - px) * s, bottom = py + (bottom - py) * s
        )
        is SpotlightRect -> copy(
            left = px + (left - px) * s, top = py + (top - py) * s,
            right = px + (right - px) * s, bottom = py + (bottom - py) * s
        )
        is RedactRect -> copy(
            left = px + (left - px) * s, top = py + (top - py) * s,
            right = px + (right - px) * s, bottom = py + (bottom - py) * s
        )
        is CalloutBadge -> copy(
            cx = px + (cx - px) * s, cy = py + (cy - py) * s,
            targetX = px + (targetX - px) * s, targetY = py + (targetY - py) * s
        )
    }
}

data class InkStroke(
    val id: Long = nextId.incrementAndGet(),
    val brush: BrushType,
    val color: Int,
    val baseWidth: Float,
    val opacity: Float = 1.0f,
    val points: List<StrokePoint>,
    val snapped: SnappedGeometry? = null,
    val createdAtMs: Long = 0L,
    val ephemeralFadeMs: Long = 0L,
    val bounds: RectF = computeBounds(points, snapped, baseWidth * 1.4f + 6f),
    @Transient val cachedRibbonPath: Path? = null
) {
    fun estimatedBytes(): Int = 128 + points.size * 32

    fun translated(dx: Float, dy: Float, freshId: Boolean = false): InkStroke {
        val newPts = points.map { it.copy(x = it.x + dx, y = it.y + dy) }
        val newSnapped = snapped?.translated(dx, dy)
        val newRibbon = if (newSnapped == null && (brush == BrushType.PEN || brush == BrushType.FOUNTAIN)) {
            LiquidInkBuilder.buildRibbonPath(newPts, baseWidth, brush == BrushType.FOUNTAIN, Path())
        } else null
        return copy(
            id = if (freshId) nextId.incrementAndGet() else id,
            points = newPts,
            snapped = newSnapped,
            bounds = computeBounds(newPts, newSnapped, baseWidth * 1.4f + 6f),
            cachedRibbonPath = newRibbon
        )
    }

    fun scaled(pivotX: Float, pivotY: Float, scale: Float, freshId: Boolean = false): InkStroke {
        val s = scale.coerceIn(0.25f, 4.0f)
        val newPts = points.map {
            it.copy(
                x = pivotX + (it.x - pivotX) * s,
                y = pivotY + (it.y - pivotY) * s
            )
        }
        val newSnapped = snapped?.scaled(pivotX, pivotY, s)
        val newWidth = (baseWidth * s).coerceIn(1.5f, 72f)
        val newRibbon = if (newSnapped == null && (brush == BrushType.PEN || brush == BrushType.FOUNTAIN)) {
            LiquidInkBuilder.buildRibbonPath(newPts, newWidth, brush == BrushType.FOUNTAIN, Path())
        } else null
        return copy(
            id = if (freshId) nextId.incrementAndGet() else id,
            baseWidth = newWidth,
            points = newPts,
            snapped = newSnapped,
            bounds = computeBounds(newPts, newSnapped, newWidth * 1.4f + 6f),
            cachedRibbonPath = newRibbon
        )
    }

    companion object {
        private val nextId = AtomicLong(1L)
        fun allocateId(): Long = nextId.incrementAndGet()

        fun computeBounds(points: List<StrokePoint>, snapped: SnappedGeometry?, pad: Float): RectF {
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
            for (p in points) include(p.x, p.y)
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
                is SnappedGeometry.SpotlightRect -> {
                    include(snapped.left, snapped.top)
                    include(snapped.right, snapped.bottom)
                }
                is SnappedGeometry.RedactRect -> {
                    include(snapped.left, snapped.top)
                    include(snapped.right, snapped.bottom)
                }
                is SnappedGeometry.CalloutBadge -> {
                    val r = 42f
                    include(snapped.cx - r, snapped.cy - r)
                    include(snapped.cx + r, snapped.cy + r)
                    if (snapped.hasLeader) {
                        include(snapped.targetX, snapped.targetY)
                    }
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
    data class AddStrokes(val added: List<InkStroke>) : UndoCommand() {
        override fun estimatedBytes() = added.sumOf { it.estimatedBytes() }
    }
    data class RemoveStrokes(val removed: List<InkStroke>) : UndoCommand() {
        override fun estimatedBytes() = removed.sumOf { it.estimatedBytes() }
    }
    data class ReplaceStrokes(val before: List<InkStroke>, val after: List<InkStroke>) : UndoCommand() {
        override fun estimatedBytes() = before.sumOf { it.estimatedBytes() } + after.sumOf { it.estimatedBytes() }
    }
    data class ClearAll(val previous: List<InkStroke>) : UndoCommand() {
        override fun estimatedBytes() = previous.sumOf { it.estimatedBytes() }
    }
}
