package com.aivision.core.pipeline

import com.aivision.core.detect.Detector
import com.aivision.core.interaction.InteractionAnalyzer
import com.aivision.core.interaction.InteractionEpisode
import com.aivision.core.interaction.PersonSample
import com.aivision.core.model.Activity
import com.aivision.core.model.Box
import com.aivision.core.model.Category
import com.aivision.core.model.MovementState
import com.aivision.core.model.RgbFrame
import com.aivision.core.model.TrackGroup
import com.aivision.core.motion.CameraMotion
import com.aivision.core.motion.MotionEstimator
import com.aivision.core.motion.Movement
import com.aivision.core.motion.MovementAnalyzer
import com.aivision.core.motion.TrackKey
import com.aivision.core.pose.ActivityClassifier
import com.aivision.core.pose.PoseCues
import com.aivision.core.pose.PoseEstimator
import com.aivision.core.track.ByteTracker
import com.aivision.core.track.TrackedDetection
import com.aivision.core.track.TrackerConfig
import kotlin.math.max

data class PipelineConfig(
    val confidence: Float = 0.4f,
    val maxLostMs: Long = 2000,
    val maxPosesPerFrame: Int = 4,
    val poseIntervalMs: Long = 400
)

/**
 * Detection, tracking, movement, pose and interaction for a stream of frames of one size. Frames must be
 * supplied in time order. Not thread safe.
 */
class AnalysisPipeline(
    private val detector: Detector,
    private val motionEstimator: MotionEstimator?,
    private val poseEstimator: PoseEstimator?,
    private val config: PipelineConfig = PipelineConfig()
) {
    private val tracker = ByteTracker(
        TrackerConfig(
            highScore = config.confidence,
            lowScore = minOf(0.1f, config.confidence),
            newTrackScore = minOf(0.9f, config.confidence + 0.05f),
            maxLostMs = config.maxLostMs
        )
    )
    private var movement: MovementAnalyzer? = null
    private val interactions = InteractionAnalyzer()
    private var previousBoxes: List<Box> = emptyList()

    private class PoseMemory(var timeMs: Long, var cues: PoseCues, var packed: ByteArray)

    private val poses = HashMap<TrackKey, PoseMemory>()

    /** The two-wheeler is often missed for a few frames, so "riding" is remembered briefly. */
    private val lastRiding = HashMap<TrackKey, Long>()

    fun process(frame: RgbFrame, frameIndex: Int, timeMs: Long): FrameResult {
        val motion = motionEstimator?.estimate(frame, previousBoxes) ?: CameraMotion.NONE
        val detections = detector.detect(frame, minOf(0.1f, config.confidence))
        val tracked = tracker.update(detections, timeMs)
        previousBoxes = detections.filter { it.score >= config.confidence }.map { it.box }

        val analyzer = movement ?: MovementAnalyzer(frame.width, frame.height).also { movement = it }
        analyzer.applyCameraMotion(motion)
        val movements = tracked.map { analyzer.update(TrackKey(it.group, it.number), it.box, timeMs, motion.reliable) }
        updatePoses(frame, tracked, timeMs)

        val objects = tracked.mapIndexed { i, t ->
            val m = movements[i]
            val pose = poses[TrackKey(t.group, t.number)]?.takeIf { timeMs - it.timeMs <= 1500 }
            val key = TrackKey(t.group, t.number)
            if (t.group == TrackGroup.PERSON && tracked.any { isRiding(t.box, it) }) lastRiding[key] = timeMs
            val riding = lastRiding[key]?.let { timeMs - it <= 1000 } == true
            ObjectObservation(
                group = t.group,
                number = t.number,
                category = t.category,
                score = t.score,
                box = t.box.scale(1f / frame.width, 1f / frame.height),
                state = m.state,
                direction = m.direction,
                speed = m.speed,
                activity = when {
                    t.group != TrackGroup.PERSON -> Activity.UNKNOWN
                    // a rider would otherwise be called "running"
                    riding ->
                        if (m.state == MovementState.MOVING) Activity.RIDING else Activity.UNKNOWN
                    else -> ActivityClassifier.classify(m.state, m.heightSpeed, pose?.cues)
                },
                upperBodyVisible = pose?.cues?.upperBodyVisible,
                lowerBodyVisible = pose?.cues?.lowerBodyVisible,
                pose = pose?.packed
            )
        }
        val people = tracked.indices.filter { tracked[it].group == TrackGroup.PERSON }
            .map { PersonSample(tracked[it].number, tracked[it].box, movements[it]) }
        return FrameResult(frameIndex, timeMs, objects, interactions.update(people, timeMs), motion)
    }

    /** True when the person's lower body sits on this bicycle or motorcycle. */
    private fun isRiding(person: Box, vehicle: TrackedDetection): Boolean {
        if (vehicle.category != Category.BICYCLE && vehicle.category != Category.MOTORCYCLE) return false
        val v = vehicle.box
        val overlapX = minOf(person.x2, v.x2) - maxOf(person.x1, v.x1)
        return overlapX > person.width * 0.5f &&
            v.y1 > person.y1 + person.height * 0.2f && v.y1 < person.y2 &&
            person.y2 <= v.y2 + person.height * 0.1f
    }

    private fun updatePoses(frame: RgbFrame, tracked: List<TrackedDetection>, timeMs: Long) {
        val estimator = poseEstimator ?: return
        val minHeight = max(48f, frame.height * 0.08f)
        tracked.asSequence()
            .filter { it.group == TrackGroup.PERSON && it.box.height >= minHeight }
            .map { it to TrackKey(it.group, it.number) }
            .filter { (_, key) -> poses[key]?.let { timeMs - it.timeMs >= config.poseIntervalMs } ?: true }
            .sortedBy { (_, key) -> poses[key]?.timeMs ?: -1L }
            .take(config.maxPosesPerFrame)
            .toList()
            .forEach { (t, key) ->
                val pose = estimator.estimate(frame, t.box)
                poses[key] = PoseMemory(timeMs, ActivityClassifier.cues(pose), PoseCodec.encode(pose, t.box))
            }
    }

    /**
     * Replays frames saved by an interrupted run so numbering, movement and interactions continue.
     * @param width size of the frames that [process] will receive.
     */
    fun restore(saved: List<FrameResult>, width: Int, height: Int) {
        if (saved.isEmpty()) return
        val analyzer = MovementAnalyzer(width, height).also { movement = it }
        var highestPerson = 0
        var highestVehicle = 0
        for (frame in saved) {
            analyzer.applyCameraMotion(frame.motion)
            val people = ArrayList<PersonSample>()
            for (o in frame.objects) {
                val box = o.box.scale(width.toFloat(), height.toFloat())
                val m: Movement = analyzer.update(o.key, box, frame.timeMs, frame.motion.reliable)
                if (o.group == TrackGroup.PERSON) {
                    people.add(PersonSample(o.number, box, m))
                    highestPerson = max(highestPerson, o.number)
                } else {
                    highestVehicle = max(highestVehicle, o.number)
                }
            }
            interactions.update(people, frame.timeMs)
        }
        val lastTime = saved.last().timeMs
        val recent = saved.filter { lastTime - it.timeMs <= config.maxLostMs }.map { frame ->
            frame.timeMs to frame.objects.map {
                TrackedDetection(it.group, it.number, it.category, it.box.scale(width.toFloat(), height.toFloat()), it.score)
            }
        }
        tracker.restore(recent, highestPerson, highestVehicle)
        previousBoxes = saved.last().objects.map { it.box.scale(width.toFloat(), height.toFloat()) }
    }

    /** Interaction episodes for everything processed. Call once, after the last frame. */
    fun finish(): List<InteractionEpisode> = interactions.finish()
}
