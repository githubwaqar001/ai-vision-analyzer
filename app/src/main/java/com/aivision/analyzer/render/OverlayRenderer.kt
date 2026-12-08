package com.aivision.analyzer.render

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import com.aivision.analyzer.data.LabelPosition
import com.aivision.analyzer.data.OverlayStyle
import com.aivision.core.interaction.InteractionType
import com.aivision.core.model.Category
import com.aivision.core.model.Direction
import com.aivision.core.model.MovementState
import com.aivision.core.model.TrackGroup
import com.aivision.core.motion.TrackKey
import com.aivision.core.pipeline.FrameResult
import com.aivision.core.pipeline.FrameTimeline
import com.aivision.core.pipeline.ObjectObservation
import com.aivision.core.pipeline.PoseCodec
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

data class DetectionFilter(
    val hidden: Set<Category> = emptySet(),
    val movingOnly: Boolean = false
) {
    fun accepts(o: ObjectObservation, minConfidence: Float): Boolean =
        o.category !in hidden && o.score >= minConfidence && (!movingOnly || o.state == MovementState.MOVING)
}

/** A pair the user marked with a heart, and when it applies. */
data class HeartPair(val first: Int, val second: Int, val startMs: Long, val endMs: Long)

/**
 * The single drawing routine for playback, live camera, previews and MP4 export. Boxes are normalised, so
 * drawing into [area] (the exact rectangle covered by the video) keeps them aligned at any size.
 */
class OverlayRenderer {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }
    private val path = Path()

    fun draw(
        canvas: Canvas,
        area: RectF,
        frame: FrameResult,
        style: OverlayStyle,
        filter: DetectionFilter = DetectionFilter(),
        timeline: FrameTimeline? = null,
        selected: TrackKey? = null,
        hearts: List<HeartPair> = emptyList()
    ) {
        val shortSide = min(area.width(), area.height())
        val stroke = max(1f, style.thickness * shortSide / 720f)
        text.textSize = max(8f, shortSide * 0.028f * style.fontScale)
        val visible = frame.objects.filter { filter.accepts(it, style.minConfidence) }

        if (style.showTrails && timeline != null) {
            for (o in visible) {
                val points = timeline.trail(o.key, frame.timeMs, (style.trailSeconds * 1000).toLong())
                if (points.size < 2) continue
                path.reset()
                points.forEachIndexed { i, (x, y) ->
                    val px = area.left + x * area.width()
                    val py = area.top + y * area.height()
                    if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                }
                line.color = colourOf(o, style)
                line.alpha = 180
                line.strokeWidth = stroke * 0.8f
                canvas.drawPath(path, line)
            }
        }

        for (o in visible) {
            val rect = rect(o, area)
            val colour = colourOf(o, style)
            line.color = colour
            line.strokeWidth = if (o.key == selected) stroke * 2.2f else stroke
            canvas.drawRect(rect, line)
            if (o.key == selected) {
                fill.color = colour
                fill.alpha = 45
                canvas.drawRect(rect, fill)
            }
            if (style.showSkeleton) skeleton(canvas, o, area, colour, stroke)
            label(canvas, rect, area, labelLines(o, style), colour, style.labelPosition)
        }

        if (style.showInteractions) interactions(canvas, area, frame, visible, stroke)
        for (heart in hearts) {
            if (frame.timeMs < heart.startMs || frame.timeMs > heart.endMs) continue
            val a = visible.firstOrNull { it.group == TrackGroup.PERSON && it.number == heart.first } ?: continue
            val b = visible.firstOrNull { it.group == TrackGroup.PERSON && it.number == heart.second } ?: continue
            val size = shortSide * 0.05f
            val x = area.left + (a.box.cx + b.box.cx) / 2 * area.width()
            val top = area.top + min(a.box.y1, b.box.y1) * area.height()
            val bob = sin(frame.timeMs / 300.0).toFloat() * size * 0.2f
            heart(canvas, x, max(area.top + size, top - size * 1.4f) + bob, size)
        }
    }

    fun labelLines(o: ObjectObservation, style: OverlayStyle): List<String> {
        val name = if (o.group == TrackGroup.PERSON) "PERSON" else o.category.display.uppercase()
        val first = StringBuilder(name)
        if (style.showIds) first.append(" #").append("%03d".format(o.number))
        if (style.showConfidence) first.append("  ").append((o.score * 100).toInt()).append('%')
        if (!style.showMovement) return listOf(first.toString())
        val state = when (o.state) {
            MovementState.MOVING -> "MOVING"
            MovementState.STATIONARY -> "STATIONARY"
            MovementState.STOPPED -> "STOPPED"
            MovementState.UNCERTAIN -> "UNCERTAIN"
        }
        val arrow = when (o.direction) {
            Direction.NONE -> ""
            Direction.LEFT -> " ←"
            Direction.RIGHT -> " →"
            Direction.UP -> " ↑"
            Direction.DOWN -> " ↓"
            Direction.UP_LEFT -> " ↖"
            Direction.UP_RIGHT -> " ↗"
            Direction.DOWN_LEFT -> " ↙"
            Direction.DOWN_RIGHT -> " ↘"
            Direction.APPROACHING -> " CLOSER"
            Direction.RECEDING -> " AWAY"
        }
        return listOf(first.toString(), state + arrow)
    }

    private fun colourOf(o: ObjectObservation, style: OverlayStyle): Int =
        if (style.greyStationary && o.state == MovementState.STATIONARY) 0xFF9E9E9E.toInt() else style.colourOf(o.category)

    private fun rect(o: ObjectObservation, area: RectF) = RectF(
        area.left + o.box.x1 * area.width(), area.top + o.box.y1 * area.height(),
        area.left + o.box.x2 * area.width(), area.top + o.box.y2 * area.height()
    )

    private fun label(canvas: Canvas, box: RectF, area: RectF, lines: List<String>, colour: Int, position: LabelPosition) {
        val metrics = text.fontMetrics
        val lineHeight = metrics.descent - metrics.ascent
        val pad = text.textSize * 0.2f
        val width = lines.maxOf { text.measureText(it) } + pad * 2
        val height = lineHeight * lines.size + pad
        var top = when (position) {
            LabelPosition.TOP -> box.top - height
            LabelPosition.BOTTOM -> box.bottom
            LabelPosition.INSIDE -> box.top
        }
        // keep the label on screen
        if (top < area.top) top = box.top
        if (top + height > area.bottom) top = box.bottom - height
        val left = box.left.coerceIn(area.left, max(area.left, area.right - width))
        fill.color = colour
        fill.alpha = 215
        canvas.drawRect(left, top, left + width, top + height, fill)
        text.color = if (luminance(colour) > 0.55f) Color.BLACK else Color.WHITE
        lines.forEachIndexed { i, s -> canvas.drawText(s, left + pad, top + pad / 2 - metrics.ascent + i * lineHeight, text) }
    }

    private fun luminance(c: Int) = (0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)) / 255f

    private fun skeleton(canvas: Canvas, o: ObjectObservation, area: RectF, colour: Int, stroke: Float) {
        val data = o.pose ?: return
        val points = PoseCodec.decode(data, o.box)
        fun x(i: Int) = area.left + points[i * 3] * area.width()
        fun y(i: Int) = area.top + points[i * 3 + 1] * area.height()
        line.color = colour
        line.strokeWidth = stroke * 0.7f
        for ((a, b) in PoseCodec.BONES) {
            if (points[a * 3 + 2] >= 0.3f && points[b * 3 + 2] >= 0.3f) canvas.drawLine(x(a), y(a), x(b), y(b), line)
        }
        fill.color = Color.WHITE
        for (i in 0 until 17) if (points[i * 3 + 2] >= 0.3f) canvas.drawCircle(x(i), y(i), stroke * 0.8f, fill)
    }

    private fun interactions(canvas: Canvas, area: RectF, frame: FrameResult, visible: List<ObjectObservation>, stroke: Float) {
        val people = visible.filter { it.group == TrackGroup.PERSON }.associateBy { it.number }
        val saved = text.textSize
        text.textSize = saved * 0.85f
        for (pair in frame.pairs) {
            val a = people[pair.first] ?: continue
            val b = people[pair.second] ?: continue
            val ax = area.left + a.box.cx * area.width()
            val ay = area.top + a.box.cy * area.height()
            val bx = area.left + b.box.cx * area.width()
            val by = area.top + b.box.cy * area.height()
            line.color = Color.WHITE
            line.alpha = 200
            line.strokeWidth = stroke * 0.6f
            canvas.drawLine(ax, ay, bx, by, line)
            val movement = when (pair.type) {
                InteractionType.WALKING_TOGETHER -> "TOGETHER"
                InteractionType.STANDING_TOGETHER -> "STANDING"
                InteractionType.APPROACHING -> "APPROACHING"
                InteractionType.SAME_DIRECTION -> "SAME DIRECTION"
                else -> "NEARBY"
            }
            val lines = listOf(
                "#%03d + #%03d".format(pair.first, pair.second),
                "PROXIMITY: ${pair.proximity.name}",
                "MOVEMENT: $movement",
                "INTERACTION: POSSIBLE"
            )
            val below = max(a.box.y2, b.box.y2) * area.height() + area.top
            val mid = (ax + bx) / 2
            val width = lines.maxOf { text.measureText(it) }
            label(canvas, RectF(mid - width / 2, below, mid + width / 2, below), area, lines, 0xFF263238.toInt(), LabelPosition.BOTTOM)
        }
        text.textSize = saved
    }

    private fun heart(canvas: Canvas, x: Float, y: Float, size: Float) {
        path.reset()
        path.moveTo(x, y + size * 0.55f)
        path.cubicTo(x - size, y - size * 0.1f, x - size * 0.5f, y - size * 0.8f, x, y - size * 0.25f)
        path.cubicTo(x + size * 0.5f, y - size * 0.8f, x + size, y - size * 0.1f, x, y + size * 0.55f)
        path.close()
        fill.color = 0xFFE91E63.toInt()
        canvas.drawPath(path, fill)
        line.color = Color.WHITE
        line.strokeWidth = size * 0.08f
        canvas.drawPath(path, line)
    }
}
