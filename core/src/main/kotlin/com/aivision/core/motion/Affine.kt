package com.aivision.core.motion

import kotlin.math.hypot

/** 2x3 transform mapping a point in the previous frame to the current frame. */
data class Affine(val a: Float, val b: Float, val tx: Float, val c: Float, val d: Float, val ty: Float) {
    fun x(px: Float, py: Float) = a * px + b * py + tx
    fun y(px: Float, py: Float) = c * px + d * py + ty
    val scale get() = hypot(a, c)

    companion object {
        val IDENTITY = Affine(1f, 0f, 0f, 0f, 1f, 0f)
    }
}

/** @property reliable false when the background could not be matched, so motion is unknown. */
data class CameraMotion(val transform: Affine, val reliable: Boolean) {
    companion object {
        val NONE = CameraMotion(Affine.IDENTITY, true)
    }
}
