package com.aivision.core.video

import com.aivision.core.model.RgbFrame
import kotlin.math.max
import kotlin.math.roundToInt

class YuvPlane(val data: ByteArray, val rowStride: Int, val pixelStride: Int)

/** Converts a decoder's YUV 4:2:0 output into an upright, downscaled RGB frame. */
object YuvConverter {
    fun convert(
        y: YuvPlane, u: YuvPlane, v: YuvPlane,
        cropLeft: Int, cropTop: Int, width: Int, height: Int,
        rotationDegrees: Int, maxLongSide: Int,
        bt709: Boolean = false, fullRange: Boolean = false,
        reuse: IntArray? = null
    ): RgbFrame {
        val rotation = ((rotationDegrees % 360) + 360) % 360
        val swap = rotation == 90 || rotation == 270
        val uprightW = if (swap) height else width
        val uprightH = if (swap) width else height
        val scale = minOf(1f, maxLongSide.toFloat() / max(uprightW, uprightH))
        val outW = max(1, (uprightW * scale).roundToInt())
        val outH = max(1, (uprightH * scale).roundToInt())
        val pixels = reuse?.takeIf { it.size >= outW * outH } ?: IntArray(outW * outH)
        val stepX = uprightW.toFloat() / outW
        val stepY = uprightH.toFloat() / outH
        // Average a second luma sample when shrinking a lot, to limit aliasing.
        val tap = if (stepX >= 1.8f) (stepX / 2).toInt() else 0

        val cy = if (fullRange) 256 else 298
        val offset = if (fullRange) 0 else 16
        val rv = if (bt709) (if (fullRange) 403 else 459) else (if (fullRange) 359 else 409)
        val gu = if (bt709) (if (fullRange) 48 else 55) else (if (fullRange) 88 else 100)
        val gv = if (bt709) (if (fullRange) 120 else 136) else (if (fullRange) 183 else 208)
        val bu = if (bt709) (if (fullRange) 475 else 541) else (if (fullRange) 454 else 516)

        var o = 0
        for (oy in 0 until outH) {
            val py = ((oy + 0.5f) * stepY).toInt().coerceAtMost(uprightH - 1)
            for (ox in 0 until outW) {
                val px = ((ox + 0.5f) * stepX).toInt().coerceAtMost(uprightW - 1)
                val sx: Int
                val sy: Int
                when (rotation) {
                    90 -> { sx = py; sy = height - 1 - px }
                    180 -> { sx = width - 1 - px; sy = height - 1 - py }
                    270 -> { sx = width - 1 - py; sy = px }
                    else -> { sx = px; sy = py }
                }
                val x = sx + cropLeft
                val line = sy + cropTop
                var luma = y.data[line * y.rowStride + x * y.pixelStride].toInt() and 255
                if (tap > 0) {
                    val x2 = minOf(x + tap, cropLeft + width - 1)
                    val line2 = minOf(line + tap, cropTop + height - 1)
                    luma = (luma + (y.data[line2 * y.rowStride + x2 * y.pixelStride].toInt() and 255)) shr 1
                }
                val cx = x shr 1
                val cl = line shr 1
                val cb = (u.data[cl * u.rowStride + cx * u.pixelStride].toInt() and 255) - 128
                val cr = (v.data[cl * v.rowStride + cx * v.pixelStride].toInt() and 255) - 128
                val l = (luma - offset) * cy + 128
                val r = ((l + rv * cr) shr 8).coerceIn(0, 255)
                val g = ((l - gu * cb - gv * cr) shr 8).coerceIn(0, 255)
                val b = ((l + bu * cb) shr 8).coerceIn(0, 255)
                pixels[o++] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return RgbFrame(outW, outH, pixels)
    }
}
