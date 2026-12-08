package com.aivision.core.pipeline

import com.aivision.core.interaction.PairState
import com.aivision.core.model.Activity
import com.aivision.core.model.Box
import com.aivision.core.model.Category
import com.aivision.core.model.Direction
import com.aivision.core.model.MovementState
import com.aivision.core.model.TrackGroup
import com.aivision.core.motion.CameraMotion
import com.aivision.core.motion.TrackKey

data class ObjectObservation(
    val group: TrackGroup,
    val number: Int,
    val category: Category,
    val score: Float,
    /** Normalised 0..1 relative to the upright video frame, so it maps onto any output size. */
    val box: Box,
    val state: MovementState,
    val direction: Direction,
    /** Relative displacement in object sizes per second; not a physical speed. */
    val speed: Float,
    val activity: Activity = Activity.UNKNOWN,
    val upperBodyVisible: Boolean? = null,
    val lowerBodyVisible: Boolean? = null,
    /** Packed skeleton, see [PoseCodec]. */
    val pose: ByteArray? = null
) {
    val key get() = TrackKey(group, number)

    fun label(): String = "${if (group == TrackGroup.PERSON) "PERSON" else category.display.uppercase()} #${"%03d".format(number)}"
}

data class FrameResult(
    val frameIndex: Int,
    val timeMs: Long,
    val objects: List<ObjectObservation>,
    val pairs: List<PairState> = emptyList(),
    val motion: CameraMotion = CameraMotion.NONE
)
