package com.aivision.core.interaction

import com.aivision.core.model.Box
import com.aivision.core.model.MovementState
import com.aivision.core.motion.Movement
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Geometric descriptions only. Nothing here says who people are or how they are related. */
enum class InteractionType(val display: String, val minDurationMs: Long) {
    WALKING_TOGETHER("Walking together", 1500),
    STANDING_TOGETHER("Standing close", 1500),
    APPROACHING("Approaching each other", 800),
    SAME_DIRECTION("Moving in the same direction", 1500),
    REMAINING_NEAR("Remaining near", 3000),
    REPEATED_PROXIMITY("Repeated proximity", 0),
    MANUAL("Marked by user", 0)
}

enum class Proximity { HIGH, MEDIUM, LOW }

data class PairState(val first: Int, val second: Int, val proximity: Proximity, val type: InteractionType)

data class InteractionEpisode(
    val first: Int,
    val second: Int,
    val type: InteractionType,
    val confidence: Float,
    val startMs: Long,
    val endMs: Long
)

data class PersonSample(val number: Int, val box: Box, val movement: Movement)

class InteractionAnalyzer {
    private class Run(val startMs: Long) {
        var lastMs = startMs
        var hits = 0
        var total = 0
    }

    private class Memory {
        val runs = HashMap<InteractionType, Run>()
        val distances = ArrayDeque<Pair<Long, Float>>()
        val nearSpans = ArrayList<LongArray>()
    }

    private val pairs = HashMap<Pair<Int, Int>, Memory>()
    private val episodes = ArrayList<InteractionEpisode>()

    fun update(people: List<PersonSample>, timeMs: Long): List<PairState> {
        val active = ArrayList<PairState>()
        val seen = HashSet<Pair<Int, Int>>()
        val sorted = people.sortedBy { it.number }
        for (i in sorted.indices) for (j in i + 1 until sorted.size) {
            val a = sorted[i]
            val b = sorted[j]
            // Very different box heights mean different distances from the camera: not really near.
            val ratio = min(a.box.height, b.box.height) / max(a.box.height, b.box.height).coerceAtLeast(1f)
            if (ratio < 0.65f) continue
            val meanHeight = (a.box.height + b.box.height) / 2
            val distance = hypot(a.box.cx - b.box.cx, a.box.y2 - b.box.y2) / meanHeight.coerceAtLeast(1f)
            val key = a.number to b.number
            if (distance > 4f && key !in pairs) continue
            val memory = pairs.getOrPut(key) { Memory() }
            seen.add(key)

            memory.distances.addLast(timeMs to distance)
            while (memory.distances.size > 2 && timeMs - memory.distances.first().first > 1200) memory.distances.removeFirst()
            val (oldTime, oldDistance) = memory.distances.first()
            val closing = if (timeMs - oldTime >= 600) (oldDistance - distance) * 1000f / (timeMs - oldTime) else 0f

            val satisfied = conditions(a.movement, b.movement, distance, closing)
            for (type in satisfied) {
                val run = memory.runs.getOrPut(type) { Run(timeMs) }
                run.lastMs = timeMs
                run.hits++
            }
            memory.runs.values.forEach { it.total++ }

            val shown = satisfied.filter { timeMs - memory.runs.getValue(it).startMs >= it.minDurationMs }
                .minByOrNull { it.ordinal }
            if (shown != null) active.add(PairState(a.number, b.number, proximity(distance), shown))
        }
        for ((key, memory) in pairs) {
            val iterator = memory.runs.entries.iterator()
            while (iterator.hasNext()) {
                val (type, run) = iterator.next()
                if (timeMs - run.lastMs > GAP_MS) {
                    close(key, memory, type, run)
                    iterator.remove()
                }
            }
            if (key !in seen) memory.distances.clear()
        }
        return active
    }

    private fun conditions(a: Movement, b: Movement, distance: Float, closing: Float): List<InteractionType> {
        val result = ArrayList<InteractionType>()
        val aMoving = a.state == MovementState.MOVING
        val bMoving = b.state == MovementState.MOVING
        val still = setOf(MovementState.STATIONARY, MovementState.STOPPED)
        val speedA = hypot(a.vx, a.vy)
        val speedB = hypot(b.vx, b.vy)
        val cosine = if (speedA > 0 && speedB > 0) (a.vx * b.vx + a.vy * b.vy) / (speedA * speedB) else 0f
        val similarSpeed = min(speedA, speedB) / max(speedA, speedB).coerceAtLeast(1e-3f) > 0.5f
        if (distance < NEAR && aMoving && bMoving && cosine > 0.8f && similarSpeed) result.add(InteractionType.WALKING_TOGETHER)
        if (distance < CLOSE && a.state in still && b.state in still) result.add(InteractionType.STANDING_TOGETHER)
        if (closing > 0.3f && distance < 4f) result.add(InteractionType.APPROACHING)
        if (distance >= NEAR && distance < 4f && aMoving && bMoving && cosine > 0.85f && similarSpeed) {
            result.add(InteractionType.SAME_DIRECTION)
        }
        if (distance < NEAR) result.add(InteractionType.REMAINING_NEAR)
        return result
    }

    private fun proximity(distance: Float) = when {
        distance < CLOSE -> Proximity.HIGH
        distance < NEAR -> Proximity.MEDIUM
        else -> Proximity.LOW
    }

    private fun close(key: Pair<Int, Int>, memory: Memory, type: InteractionType, run: Run) {
        val duration = run.lastMs - run.startMs
        if (type == InteractionType.REMAINING_NEAR && duration >= 800) {
            val previous = memory.nearSpans.lastOrNull()
            if (previous != null && run.startMs - previous[1] < 2000) previous[1] = run.lastMs
            else memory.nearSpans.add(longArrayOf(run.startMs, run.lastMs))
        }
        if (duration < type.minDurationMs || run.total == 0) return
        val consistency = run.hits.toFloat() / run.total
        val longevity = min(1f, duration / 6000f)
        episodes.add(InteractionEpisode(key.first, key.second, type, consistency * (0.5f + 0.5f * longevity), run.startMs, run.lastMs))
    }

    /** Closes everything still open and returns all episodes in time order. Call once. */
    fun finish(): List<InteractionEpisode> {
        for ((key, memory) in pairs) {
            for ((type, run) in memory.runs) close(key, memory, type, run)
            memory.runs.clear()
            if (memory.nearSpans.size >= 2) {
                episodes.add(
                    InteractionEpisode(
                        key.first, key.second, InteractionType.REPEATED_PROXIMITY,
                        min(1f, 0.3f + 0.2f * memory.nearSpans.size),
                        memory.nearSpans.first()[0], memory.nearSpans.last()[1]
                    )
                )
            }
        }
        pairs.clear()
        return episodes.sortedWith(compareBy({ it.startMs }, { it.first }, { it.second }, { it.type }))
    }

    private companion object {
        const val CLOSE = 0.7f
        const val NEAR = 1.3f
        const val GAP_MS = 700L
    }
}
