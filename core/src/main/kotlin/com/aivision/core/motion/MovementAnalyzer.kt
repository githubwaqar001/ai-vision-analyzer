package com.aivision.core.motion

import com.aivision.core.model.Box
import com.aivision.core.model.Direction
import com.aivision.core.model.MovementState
import com.aivision.core.model.TrackGroup
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class TrackKey(val group: TrackGroup, val number: Int)

data class Movement(
    val state: MovementState,
    val direction: Direction,
    /** Displacement per second in units of the object's own size (not a physical speed). */
    val speed: Float,
    /** Same displacement in units of the box height, used for walking/running. */
    val heightSpeed: Float,
    /** Camera-compensated velocity in frame pixels per second. */
    val vx: Float,
    val vy: Float
) {
    companion object {
        val UNKNOWN = Movement(MovementState.UNCERTAIN, Direction.NONE, 0f, 0f, 0f, 0f)
    }
}

/** Classifies movement from each track's recent, camera-compensated history. */
class MovementAnalyzer(private val frameWidth: Int, private val frameHeight: Int) {
    private class Sample(val timeMs: Long, var x: Float, var y: Float, var w: Float, var h: Float, val truncated: Boolean)

    private class Memory {
        val samples = ArrayDeque<Sample>()
        var everMoved = false
        var lastMovingMs = 0L
        var observedSince = -1L
        var last = Movement.UNKNOWN
    }

    private val memory = HashMap<TrackKey, Memory>()
    private val minDisplacement = 0.004f * hypot(frameWidth.toFloat(), frameHeight.toFloat())

    /** Moves every stored position into the current frame's coordinates. Call once per frame. */
    fun applyCameraMotion(motion: CameraMotion) {
        val t = motion.transform
        if (t == Affine.IDENTITY) return
        val scale = t.scale
        for (m in memory.values) for (s in m.samples) {
            val x = t.x(s.x, s.y)
            s.y = t.y(s.x, s.y)
            s.x = x
            s.w *= scale
            s.h *= scale
        }
    }

    fun update(key: TrackKey, box: Box, timeMs: Long, cameraReliable: Boolean): Movement {
        val m = memory.getOrPut(key) { Memory() }
        // After a long gap (occlusion) old positions say nothing about current motion.
        if (m.samples.isNotEmpty() && timeMs - m.samples.last().timeMs > GAP_MS) m.samples.clear()
        // Unknown camera motion would make history incomparable, so start the window again.
        if (!cameraReliable) m.samples.clear()
        if (m.observedSince < 0) m.observedSince = timeMs

        val edgeX = frameWidth * 0.01f
        val edgeY = frameHeight * 0.01f
        val truncated = box.x1 <= edgeX || box.y1 <= edgeY || box.x2 >= frameWidth - edgeX || box.y2 >= frameHeight - edgeY
        m.samples.addLast(Sample(timeMs, box.cx, box.cy, box.width, box.height, truncated))
        while (m.samples.size > 2 && timeMs - m.samples.first().timeMs > WINDOW_MS) m.samples.removeFirst()

        val first = m.samples.first()
        if (timeMs - first.timeMs < DECIDE_MS) {
            // Too little evidence: keep the previous answer if there is one.
            return if (cameraReliable) m.last else m.last.copy(state = MovementState.UNCERTAIN, direction = Direction.NONE)
        }

        val start = average(m.samples.filter { it.timeMs - first.timeMs <= SMOOTH_MS })
        val end = average(m.samples.filter { timeMs - it.timeMs <= SMOOTH_MS })
        val dt = ((end.time - start.time) / 1000f).coerceAtLeast(0.2f)
        val dx = end.x - start.x
        val dy = end.y - start.y
        val distance = hypot(dx, dy)
        val size = sqrt(end.w * end.h).coerceAtLeast(1f)
        val speed = distance / size / dt
        val wasMoving = m.last.state == MovementState.MOVING
        val lateral = speed > (if (wasMoving) 0.10f else 0.18f) &&
            distance > minDisplacement * (if (wasMoving) 0.5f else 1f)
        val clipped = m.samples.any { it.truncated }
        val scaleRate = ln(end.h.coerceAtLeast(1f) / start.h.coerceAtLeast(1f)) / dt
        val radial = !clipped && abs(scaleRate) > (if (wasMoving) 0.10f else 0.15f) && abs(end.h - start.h) > minDisplacement

        val state: MovementState
        var direction = Direction.NONE
        if (lateral || radial) {
            state = MovementState.MOVING
            m.everMoved = true
            m.lastMovingMs = timeMs
            direction = if (radial && abs(scaleRate) * 1.2f > speed) {
                if (scaleRate > 0) Direction.APPROACHING else Direction.RECEDING
            } else {
                compass(dx, dy)
            }
        } else if (m.everMoved && timeMs - m.lastMovingMs < STOPPED_MS) {
            state = MovementState.STOPPED
        } else if (timeMs - first.timeMs >= STATIONARY_MS) {
            state = MovementState.STATIONARY
        } else {
            state = if (m.last.state == MovementState.UNCERTAIN) MovementState.UNCERTAIN else m.last.state
        }
        val result = Movement(state, direction, speed, distance / end.h.coerceAtLeast(1f) / dt, dx / dt, dy / dt)
        m.last = result
        return result
    }

    private class Mean(val time: Float, val x: Float, val y: Float, val w: Float, val h: Float)

    private fun average(list: List<Sample>): Mean {
        val origin = list.first().timeMs
        var t = 0f
        var x = 0f
        var y = 0f
        var w = 0f
        var h = 0f
        for (s in list) {
            t += s.timeMs - origin
            x += s.x
            y += s.y
            w += s.w
            h += s.h
        }
        val n = list.size
        return Mean(origin + t / n, x / n, y / n, w / n, h / n)
    }

    private fun compass(dx: Float, dy: Float): Direction {
        val degrees = Math.toDegrees(atan2(-dy.toDouble(), dx.toDouble()))
        val sector = ((degrees + 360) % 360 / 45).roundToInt() % 8
        return COMPASS[sector]
    }

    private companion object {
        const val WINDOW_MS = 1200L
        const val DECIDE_MS = 500L
        const val SMOOTH_MS = 250L
        const val STATIONARY_MS = 900L
        const val STOPPED_MS = 5000L
        const val GAP_MS = 1000L
        val COMPASS = arrayOf(
            Direction.RIGHT, Direction.UP_RIGHT, Direction.UP, Direction.UP_LEFT,
            Direction.LEFT, Direction.DOWN_LEFT, Direction.DOWN, Direction.DOWN_RIGHT
        )
    }
}
