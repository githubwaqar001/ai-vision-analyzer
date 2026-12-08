package com.aivision.core.track

import com.aivision.core.model.Box
import com.aivision.core.model.Category
import com.aivision.core.model.Detection
import com.aivision.core.model.TrackGroup
import kotlin.math.min

/** A confirmed track that was matched to a detection in the current frame. */
data class TrackedDetection(
    val group: TrackGroup,
    /** Display number, unique within its group: PERSON #001, CAR #001... */
    val number: Int,
    val category: Category,
    /** The detector's own box for this frame, not a smoothed or predicted one. */
    val box: Box,
    val score: Float
)

data class TrackerConfig(
    /** Detections at or above this start the first association pass. */
    val highScore: Float = 0.4f,
    /** Weaker detections can only extend an existing track (this is the ByteTrack idea). */
    val lowScore: Float = 0.1f,
    val newTrackScore: Float = 0.5f,
    /** How long an unmatched track is remembered through occlusion. */
    val maxLostMs: Long = 2000
)

/** ByteTrack multi-object tracker (Zhang et al., 2022) over people and vehicles. */
class ByteTracker(private val config: TrackerConfig = TrackerConfig()) {
    private enum class State { TENTATIVE, TRACKED, LOST }

    private class Track(detection: Detection, var timeMs: Long) {
        val matchGroup = detection.category.matchGroup
        val group = detection.category.group
        var number = 0
        var state = State.TENTATIVE
        val filter = KalmanBoxFilter(detection.box)
        var lastSeenMs = timeMs
        var detection = detection
        val votes = HashMap<Category, Float>().apply { put(detection.category, detection.score) }
        val category: Category get() = votes.maxByOrNull { it.value }!!.key

        fun predict(now: Long) {
            filter.predict((now - timeMs) * 0.03, state != State.TRACKED)
            timeMs = now
        }

        fun hit(d: Detection, now: Long) {
            filter.update(d.box)
            detection = d
            lastSeenMs = now
            votes[d.category] = (votes[d.category] ?: 0f) + d.score
        }
    }

    private val tracks = ArrayList<Track>()
    private val nextNumber = HashMap<TrackGroup, Int>()
    private var started = false
    private var previousMs = 0L

    fun update(detections: List<Detection>, timeMs: Long): List<TrackedDetection> {
        // With skipped frames objects travel further between observations, so widen the overlap test.
        val gapFrames = if (started) (timeMs - previousMs) * 0.03f else 1f
        val buffer = min(0.5f, ((gapFrames - 1.2f) * 0.1f).coerceAtLeast(0f))
        previousMs = timeMs

        tracks.forEach { it.predict(timeMs) }
        tracks.removeAll { it.state == State.LOST && timeMs - it.lastSeenMs > config.maxLostMs }

        val high = detections.filter { it.score >= config.highScore }.toMutableList()
        val low = detections.filter { it.score >= config.lowScore && it.score < config.highScore }.toMutableList()

        fun associate(candidates: List<Track>, pool: MutableList<Detection>, maxCost: Float, fuse: Boolean): List<Track> {
            val matches = Assignment.solve(candidates.size, pool.size, maxCost) { i, j ->
                val t = candidates[i]
                val d = pool[j]
                if (t.matchGroup != d.category.matchGroup) {
                    Float.MAX_VALUE
                } else {
                    val iou = t.filter.box().expand(buffer).iou(d.box.expand(buffer))
                    1f - if (fuse) iou * (0.5f + 0.5f * d.score) else iou
                }
            }
            val usedDetections = matches.map { pool[it.second] }
            val matched = matches.map { (i, j) ->
                val track = candidates[i]
                track.hit(pool[j], timeMs)
                if (track.state == State.TENTATIVE) confirm(track)
                track.state = State.TRACKED
                track
            }
            usedDetections.forEach { used -> pool.removeAll { it === used } }
            return matched
        }

        val confirmed = tracks.filter { it.state != State.TENTATIVE }
        val tentative = tracks.filter { it.state == State.TENTATIVE }

        // Pass 1: strong detections against all confirmed tracks, including lost ones.
        val first = associate(confirmed, high, 0.85f, true).toHashSet()
        // Pass 2: weak detections against tracks that were visible a moment ago.
        val remaining = confirmed.filter { it !in first && it.state == State.TRACKED }
        val second = associate(remaining, low, 0.6f, false).toHashSet()
        remaining.filter { it !in second }.forEach { it.state = State.LOST }
        // New candidates must be seen twice before they get a number.
        val promoted = associate(tentative, high, 0.8f, true).toHashSet()
        tracks.removeAll(tentative.filter { it !in promoted }.toHashSet())

        for (d in high) {
            if (d.score < config.newTrackScore) continue
            val track = Track(d, timeMs)
            if (!started) {
                confirm(track)
                track.state = State.TRACKED
            }
            tracks.add(track)
        }
        started = true
        removeDuplicates()

        return tracks.filter { it.state == State.TRACKED && it.lastSeenMs == timeMs }
            .map { TrackedDetection(it.group, it.number, it.category, it.detection.box, it.detection.score) }
            .sortedWith(compareBy({ it.group }, { it.number }))
    }

    private fun confirm(track: Track) {
        val n = nextNumber[track.group] ?: 1
        track.number = n
        nextNumber[track.group] = n + 1
    }

    private fun removeDuplicates() {
        val visible = tracks.filter { it.state == State.TRACKED }
        val lost = tracks.filter { it.state == State.LOST }
        val drop = HashSet<Track>()
        for (a in visible) for (b in lost) {
            if (a.matchGroup == b.matchGroup && a.filter.box().iou(b.filter.box()) > 0.85f) {
                drop.add(if (a.number < b.number) b else a)
            }
        }
        tracks.removeAll(drop)
    }

    /**
     * Rebuilds tracker state from previously saved frames so an interrupted analysis continues with the
     * same numbers. [highestPerson] and [highestVehicle] are the largest numbers ever issued.
     */
    fun restore(history: List<Pair<Long, List<TrackedDetection>>>, highestPerson: Int, highestVehicle: Int) {
        tracks.clear()
        for ((timeMs, objects) in history) {
            tracks.forEach { it.predict(timeMs) }
            for (o in objects) {
                val detection = Detection(o.box, o.category, o.score)
                val existing = tracks.firstOrNull { it.group == o.group && it.number == o.number }
                if (existing != null) {
                    existing.hit(detection, timeMs)
                    existing.state = State.TRACKED
                } else {
                    tracks.add(Track(detection, timeMs).also {
                        it.number = o.number
                        it.state = State.TRACKED
                    })
                }
            }
            tracks.filter { it.lastSeenMs != timeMs }.forEach { it.state = State.LOST }
            previousMs = timeMs
        }
        nextNumber[TrackGroup.PERSON] = highestPerson + 1
        nextNumber[TrackGroup.VEHICLE] = highestVehicle + 1
        started = history.isNotEmpty() || highestPerson > 0 || highestVehicle > 0
    }
}
