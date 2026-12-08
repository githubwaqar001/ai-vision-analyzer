package com.aivision.core.pipeline

import com.aivision.core.model.Box
import com.aivision.core.motion.TrackKey

/**
 * Looks up what to draw at any media time. Used by both playback and MP4 export so the two always agree.
 * Between two analysed frames, boxes are linearly interpolated.
 */
class FrameTimeline(val frames: List<FrameResult>) {
    private val times = LongArray(frames.size) { frames[it].timeMs }

    /** Longest hole that is still bridged; anything bigger was not analysed and gets no boxes. */
    private val maxGapMs: Long = run {
        if (times.size < 2) return@run 100L
        val gaps = LongArray(times.size - 1) { times[it + 1] - times[it] }.also { it.sort() }
        maxOf(100L, gaps[gaps.size / 2] * 3 / 2 + 5)
    }

    private val trails = HashMap<TrackKey, ArrayList<Pair<Long, Pair<Float, Float>>>>().also { map ->
        for (f in frames) for (o in f.objects) {
            map.getOrPut(o.key) { ArrayList() }.add(f.timeMs to (o.box.cx to o.box.y2))
        }
    }

    /** Index of the last frame at or before [timeMs], or -1. */
    fun indexAt(timeMs: Long): Int {
        var lo = 0
        var hi = times.size - 1
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (times[mid] <= timeMs + TOLERANCE_MS) {
                found = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return found
    }

    fun at(timeMs: Long): FrameResult? {
        val i = indexAt(timeMs)
        if (i < 0) return null
        val current = frames[i]
        val past = timeMs - current.timeMs
        if (past > maxGapMs) return null
        val next = frames.getOrNull(i + 1)
        if (past <= TOLERANCE_MS || next == null || next.timeMs - current.timeMs > maxGapMs) return current
        val f = (past.toFloat() / (next.timeMs - current.timeMs)).coerceIn(0f, 1f)
        val upcoming = next.objects.associateBy { it.key }
        return current.copy(objects = current.objects.map { o ->
            val n = upcoming[o.key] ?: return@map o
            o.copy(
                box = Box(
                    o.box.x1 + (n.box.x1 - o.box.x1) * f, o.box.y1 + (n.box.y1 - o.box.y1) * f,
                    o.box.x2 + (n.box.x2 - o.box.x2) * f, o.box.y2 + (n.box.y2 - o.box.y2) * f
                )
            )
        })
    }

    /** Normalised foot points of a track over the [durationMs] before [timeMs]. */
    fun trail(key: TrackKey, timeMs: Long, durationMs: Long): List<Pair<Float, Float>> {
        val all = trails[key] ?: return emptyList()
        return all.filter { it.first <= timeMs + TOLERANCE_MS && it.first >= timeMs - durationMs }.map { it.second }
    }

    private companion object {
        const val TOLERANCE_MS = 4L
    }
}
