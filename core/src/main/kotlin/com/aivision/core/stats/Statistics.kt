package com.aivision.core.stats

import com.aivision.core.model.Activity
import com.aivision.core.model.Box
import com.aivision.core.model.Category
import com.aivision.core.model.Direction
import com.aivision.core.model.MovementState
import com.aivision.core.model.TrackGroup
import com.aivision.core.motion.TrackKey
import com.aivision.core.pipeline.FrameResult
import com.aivision.core.pipeline.ObjectObservation

data class MovementSegment(val state: MovementState, val direction: Direction, val startMs: Long, val endMs: Long)

/** A track counts as moving if it ever moved; otherwise stationary if that was ever established. */
enum class Mobility(val display: String) { MOVED("Moved"), STATIONARY("Stationary"), UNCERTAIN("Uncertain") }

data class TrackSummary(
    val key: TrackKey,
    val category: Category,
    val firstFrame: Int,
    val lastFrame: Int,
    val firstMs: Long,
    val lastMs: Long,
    val observations: Int,
    val averageConfidence: Float,
    val maxConfidence: Float,
    val mobility: Mobility,
    val mainDirection: Direction,
    val segments: List<MovementSegment>,
    val activities: Map<Activity, Int>,
    val upperBodySeen: Boolean,
    val lowerBodySeen: Boolean,
    val enteredAtEdge: Boolean,
    val leftAtEdge: Boolean,
    /** Total path of the box centre in frame widths (includes camera movement). */
    val relativePath: Float
) {
    fun label() = "${if (key.group == TrackGroup.PERSON) "PERSON" else category.display.uppercase()} #${"%03d".format(key.number)}"
}

data class Summary(
    val people: Int,
    val vehicles: Int,
    val byCategory: Map<Category, Int>,
    val heavyVehicles: Int,
    val moved: Int,
    val stationary: Int,
    val uncertain: Int,
    val averageConfidence: Float,
    val confidenceByCategory: Map<Category, Float>,
    val observations: Int,
    val maxPeopleAtOnce: Int,
    val maxVehiclesAtOnce: Int,
    /** Very short tracks, left out of the counts as probable noise. */
    val shortTracksIgnored: Int,
    val unreliableCameraFrames: Int
)

object Statistics {
    const val MIN_OBSERVATIONS = 3

    fun tracks(frames: List<FrameResult>): List<TrackSummary> {
        val grouped = LinkedHashMap<TrackKey, ArrayList<Pair<FrameResult, ObjectObservation>>>()
        for (f in frames) for (o in f.objects) grouped.getOrPut(o.key) { ArrayList() }.add(f to o)
        val lastFrameIndex = frames.lastOrNull()?.frameIndex ?: 0
        return grouped.map { (key, list) -> summarise(key, list, lastFrameIndex) }
            .sortedWith(compareBy({ it.key.group }, { it.key.number }))
    }

    private fun summarise(key: TrackKey, list: List<Pair<FrameResult, ObjectObservation>>, lastFrameIndex: Int): TrackSummary {
        val category = list.groupBy { it.second.category }
            .maxByOrNull { entry -> entry.value.sumOf { it.second.score.toDouble() } }!!.key
        val segments = ArrayList<MovementSegment>()
        val directions = HashMap<Direction, Int>()
        val activities = HashMap<Activity, Int>()
        var path = 0f
        var previous: Box? = null
        for ((frame, o) in list) {
            val last = segments.lastOrNull()
            if (last != null && last.state == o.state && last.direction == o.direction) {
                segments[segments.size - 1] = last.copy(endMs = frame.timeMs)
            } else {
                segments.add(MovementSegment(o.state, o.direction, frame.timeMs, frame.timeMs))
            }
            if (o.direction != Direction.NONE) directions[o.direction] = (directions[o.direction] ?: 0) + 1
            if (o.activity != Activity.UNKNOWN) activities[o.activity] = (activities[o.activity] ?: 0) + 1
            previous?.let { path += kotlin.math.hypot(o.box.cx - it.cx, o.box.cy - it.cy) }
            previous = o.box
        }
        val states = list.map { it.second.state }
        val mobility = when {
            states.any { it == MovementState.MOVING } -> Mobility.MOVED
            states.any { it == MovementState.STATIONARY } -> Mobility.STATIONARY
            else -> Mobility.UNCERTAIN
        }
        fun atEdge(b: Box) = b.x1 <= 0.02f || b.y1 <= 0.02f || b.x2 >= 0.98f || b.y2 >= 0.98f
        val first = list.first().first
        val last = list.last().first
        return TrackSummary(
            key = key,
            category = category,
            firstFrame = first.frameIndex,
            lastFrame = last.frameIndex,
            firstMs = first.timeMs,
            lastMs = last.timeMs,
            observations = list.size,
            averageConfidence = list.map { it.second.score }.average().toFloat(),
            maxConfidence = list.maxOf { it.second.score },
            mobility = mobility,
            mainDirection = directions.maxByOrNull { it.value }?.key ?: Direction.NONE,
            segments = segments,
            activities = activities,
            upperBodySeen = list.any { it.second.upperBodyVisible == true },
            lowerBodySeen = list.any { it.second.lowerBodyVisible == true },
            enteredAtEdge = first.frameIndex > 0 && atEdge(list.first().second.box),
            leftAtEdge = last.frameIndex < lastFrameIndex && atEdge(list.last().second.box),
            relativePath = path
        )
    }

    /** Tracks that are counted. Very short recordings keep everything. */
    fun counted(tracks: List<TrackSummary>, frameCount: Int): List<TrackSummary> {
        val minimum = minOf(MIN_OBSERVATIONS, maxOf(1, frameCount))
        return tracks.filter { it.observations >= minimum }
    }

    fun summary(frames: List<FrameResult>, all: List<TrackSummary> = tracks(frames)): Summary {
        val tracks = counted(all, frames.size)
        val observations = frames.flatMap { it.objects }
        return Summary(
            people = tracks.count { it.key.group == TrackGroup.PERSON },
            vehicles = tracks.count { it.key.group == TrackGroup.VEHICLE },
            byCategory = tracks.groupingBy { it.category }.eachCount(),
            heavyVehicles = tracks.count { it.category.isHeavy },
            moved = tracks.count { it.mobility == Mobility.MOVED },
            stationary = tracks.count { it.mobility == Mobility.STATIONARY },
            uncertain = tracks.count { it.mobility == Mobility.UNCERTAIN },
            averageConfidence = if (observations.isEmpty()) 0f else observations.map { it.score }.average().toFloat(),
            confidenceByCategory = observations.groupBy { it.category }
                .mapValues { entry -> entry.value.map { it.score }.average().toFloat() },
            observations = observations.size,
            maxPeopleAtOnce = frames.maxOfOrNull { f -> f.objects.count { it.group == TrackGroup.PERSON } } ?: 0,
            maxVehiclesAtOnce = frames.maxOfOrNull { f -> f.objects.count { it.group == TrackGroup.VEHICLE } } ?: 0,
            shortTracksIgnored = all.size - tracks.size,
            unreliableCameraFrames = frames.count { !it.motion.reliable }
        )
    }
}
