package com.aivision.core.pose

import com.aivision.core.model.Activity
import com.aivision.core.model.MovementState
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/** What a pose says about a person. Null means "could not tell". */
data class PoseCues(val upperBodyVisible: Boolean, val lowerBodyVisible: Boolean, val sitting: Boolean?)

object ActivityClassifier {
    private const val MIN_SCORE = 0.3f
    private const val RUN_HEIGHTS_PER_SECOND = 1.4f

    fun cues(pose: Pose): PoseCues {
        fun ok(i: Int) = pose.score(i) >= MIN_SCORE
        val upper = (ok(5) || ok(6)) && (0..10).count { ok(it) } >= 3
        val lower = (ok(11) || ok(12)) && (13..16).any { ok(it) }

        var sittingVotes = 0
        var straightVotes = 0
        for ((shoulder, hip, knee) in listOf(Triple(5, 11, 13), Triple(6, 12, 14))) {
            if (!ok(shoulder) || !ok(hip) || !ok(knee)) continue
            val torso = hypot(pose.x(shoulder) - pose.x(hip), pose.y(shoulder) - pose.y(hip))
            if (torso < 4f) continue
            val dx = abs(pose.x(knee) - pose.x(hip))
            val dy = pose.y(knee) - pose.y(hip)
            val thighFromVertical = Math.toDegrees(atan2(dx, dy).toDouble())
            if (thighFromVertical > 55 || dy < torso * 0.35f) sittingVotes++ else if (thighFromVertical < 30) straightVotes++
        }
        val sitting = when {
            sittingVotes > 0 && straightVotes == 0 -> true
            straightVotes > 0 && sittingVotes == 0 -> false
            else -> null
        }
        return PoseCues(upper, lower, sitting)
    }

    /**
     * @param heightsPerSecond sideways/vertical speed measured in the person's own box heights.
     * Walking toward the camera barely moves the box centre, so that case stays UNKNOWN.
     */
    fun classify(state: MovementState, heightsPerSecond: Float, cues: PoseCues?): Activity = when (state) {
        MovementState.MOVING -> when {
            heightsPerSecond >= RUN_HEIGHTS_PER_SECOND -> Activity.RUNNING
            heightsPerSecond >= 0.12f -> Activity.WALKING
            else -> Activity.UNKNOWN
        }
        MovementState.STATIONARY, MovementState.STOPPED -> when (cues?.sitting) {
            true -> Activity.SITTING
            false -> Activity.STANDING
            null -> Activity.UNKNOWN
        }
        MovementState.UNCERTAIN -> Activity.UNKNOWN
    }
}
