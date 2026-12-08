package com.aivision.core.pipeline

import com.aivision.core.model.Box
import com.aivision.core.pose.Pose
import kotlin.math.roundToInt

/**
 * Stores 17 keypoints in 51 bytes, relative to the person box (with a margin), so a skeleton estimated a few
 * frames ago still follows the person.
 */
object PoseCodec {
    private const val MARGIN = 0.25f

    fun encode(pose: Pose, box: Box): ByteArray {
        val out = ByteArray(51)
        val area = box.expand(MARGIN)
        for (i in 0 until 17) {
            val u = ((pose.x(i) - area.x1) / area.width).coerceIn(0f, 1f)
            val v = ((pose.y(i) - area.y1) / area.height).coerceIn(0f, 1f)
            out[i * 3] = (u * 255).roundToInt().toByte()
            out[i * 3 + 1] = (v * 255).roundToInt().toByte()
            out[i * 3 + 2] = (pose.score(i).coerceIn(0f, 1f) * 255).roundToInt().toByte()
        }
        return out
    }

    /** @return x, y, score triples in the coordinate system of [box]. */
    fun decode(data: ByteArray, box: Box): FloatArray {
        val area = box.expand(MARGIN)
        val out = FloatArray(51)
        for (i in 0 until 17) {
            out[i * 3] = area.x1 + (data[i * 3].toInt() and 255) / 255f * area.width
            out[i * 3 + 1] = area.y1 + (data[i * 3 + 1].toInt() and 255) / 255f * area.height
            out[i * 3 + 2] = (data[i * 3 + 2].toInt() and 255) / 255f
        }
        return out
    }

    val BONES = listOf(
        5 to 6, 5 to 7, 7 to 9, 6 to 8, 8 to 10, 5 to 11, 6 to 12, 11 to 12,
        11 to 13, 13 to 15, 12 to 14, 14 to 16, 0 to 5, 0 to 6
    )
}
