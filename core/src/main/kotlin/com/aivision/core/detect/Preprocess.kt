package com.aivision.core.detect

import com.aivision.core.model.RgbFrame
import java.nio.FloatBuffer
import kotlin.math.min
import kotlin.math.roundToInt

/** How a frame was placed inside the square network input. */
data class Letterbox(val scale: Float, val padX: Float, val padY: Float)

object Preprocess {
    /**
     * Bilinear letterbox into a planar CHW float buffer.
     *
     * @param bgr YOLOX release weights expect BGR 0..255; YOLOv8/11 exports expect RGB 0..1.
     * @param centre YOLOX pads bottom/right only; YOLOv8/11 centres the image.
     */
    fun letterbox(frame: RgbFrame, size: Int, bgr: Boolean, divisor: Float, centre: Boolean, out: FloatBuffer): Letterbox {
        val scale = min(size.toFloat() / frame.width, size.toFloat() / frame.height)
        val nw = (frame.width * scale).roundToInt().coerceIn(1, size)
        val nh = (frame.height * scale).roundToInt().coerceIn(1, size)
        val padX = if (centre) (size - nw) / 2 else 0
        val padY = if (centre) (size - nh) / 2 else 0
        val plane = size * size
        val data = FloatArray(plane * 3)
        data.fill(114f / divisor)

        val x0 = IntArray(nw)
        val x1 = IntArray(nw)
        val wx = FloatArray(nw)
        for (x in 0 until nw) {
            val sx = ((x + 0.5f) * frame.width / nw - 0.5f).coerceIn(0f, frame.width - 1f)
            x0[x] = sx.toInt()
            x1[x] = min(x0[x] + 1, frame.width - 1)
            wx[x] = sx - x0[x]
        }
        val px = frame.argb
        for (y in 0 until nh) {
            val sy = ((y + 0.5f) * frame.height / nh - 0.5f).coerceIn(0f, frame.height - 1f)
            val y0 = sy.toInt()
            val y1 = min(y0 + 1, frame.height - 1)
            val wy = sy - y0
            val r0 = y0 * frame.width
            val r1 = y1 * frame.width
            var o = (y + padY) * size + padX
            for (x in 0 until nw) {
                val a = px[r0 + x0[x]]
                val b = px[r0 + x1[x]]
                val c = px[r1 + x0[x]]
                val d = px[r1 + x1[x]]
                val w = wx[x]
                val wa = (1 - w) * (1 - wy)
                val wb = w * (1 - wy)
                val wc = (1 - w) * wy
                val wd = w * wy
                val r = (a shr 16 and 255) * wa + (b shr 16 and 255) * wb + (c shr 16 and 255) * wc + (d shr 16 and 255) * wd
                val g = (a shr 8 and 255) * wa + (b shr 8 and 255) * wb + (c shr 8 and 255) * wc + (d shr 8 and 255) * wd
                val bl = (a and 255) * wa + (b and 255) * wb + (c and 255) * wc + (d and 255) * wd
                data[o] = (if (bgr) bl else r) / divisor
                data[plane + o] = g / divisor
                data[2 * plane + o] = (if (bgr) r else bl) / divisor
                o++
            }
        }
        out.clear()
        out.put(data)
        out.rewind()
        return Letterbox(scale, padX.toFloat(), padY.toFloat())
    }
}
