package com.aivision.core.motion

import com.aivision.core.model.Box
import com.aivision.core.model.RgbFrame
import org.opencv.calib3d.Calib3d
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.MatOfFloat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.video.Video
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

interface MotionEstimator : AutoCloseable {
    /** @param objects boxes found in the previous frame; they are excluded from background matching. */
    fun estimate(frame: RgbFrame, objects: List<Box>): CameraMotion
    override fun close() {}
}

/**
 * Global (camera) motion from sparse optical flow on the background, so that hand shake and panning are not
 * reported as object movement. The OpenCV native library must be loaded before construction.
 */
class CameraMotionEstimator(private val workWidth: Int = 320) : MotionEstimator {
    private var previous: Mat? = null

    override fun estimate(frame: RgbFrame, objects: List<Box>): CameraMotion {
        val current = gray(frame)
        val last = previous
        previous = current
        if (last == null) return CameraMotion.NONE
        try {
            if (last.size() != current.size()) return CameraMotion(Affine.IDENTITY, false)
            val scale = current.cols().toFloat() / frame.width
            return flow(last, current, objects, scale)
                ?: if (objects.isNotEmpty()) flow(last, current, emptyList(), scale) ?: UNKNOWN else UNKNOWN
        } finally {
            last.release()
        }
    }

    private fun flow(from: Mat, to: Mat, objects: List<Box>, scale: Float): CameraMotion? {
        val mask = Mat(from.size(), CvType.CV_8UC1, Scalar(255.0))
        for (b in objects) {
            Imgproc.rectangle(
                mask, Point((b.x1 * scale).toDouble(), (b.y1 * scale).toDouble()),
                Point((b.x2 * scale).toDouble(), (b.y2 * scale).toDouble()), Scalar(0.0), -1
            )
        }
        val corners = MatOfPoint()
        val p0 = MatOfPoint2f()
        val p1 = MatOfPoint2f()
        val back = MatOfPoint2f()
        val status = MatOfByte()
        val backStatus = MatOfByte()
        val error = MatOfFloat()
        val inliers = Mat()
        var good0: MatOfPoint2f? = null
        var good1: MatOfPoint2f? = null
        var matrix: Mat? = null
        try {
            Imgproc.goodFeaturesToTrack(from, corners, 200, 0.01, 6.0, mask)
            if (corners.rows() < MIN_POINTS) return null
            val start = corners.toArray()
            p0.fromArray(*start)
            val window = Size(15.0, 15.0)
            Video.calcOpticalFlowPyrLK(from, to, p0, p1, status, error, window, 3)
            // Forward-backward check removes points that slid along edges or were covered up.
            Video.calcOpticalFlowPyrLK(to, from, p1, back, backStatus, error, window, 3)
            val moved = p1.toArray()
            val returned = back.toArray()
            val ok = status.toArray()
            val okBack = backStatus.toArray()
            val a = ArrayList<Point>()
            val b = ArrayList<Point>()
            for (i in start.indices) {
                if (ok[i].toInt() != 1 || okBack[i].toInt() != 1) continue
                if (hypot(start[i].x - returned[i].x, start[i].y - returned[i].y) > 1.0) continue
                a.add(start[i])
                b.add(moved[i])
            }
            if (a.size < MIN_POINTS) return null
            good0 = MatOfPoint2f(*a.toTypedArray())
            good1 = MatOfPoint2f(*b.toTypedArray())
            matrix = Calib3d.estimateAffinePartial2D(good0, good1, inliers, Calib3d.RANSAC, 2.0)
            if (matrix == null || matrix.empty()) return null
            val ratio = Core.countNonZero(inliers).toFloat() / a.size
            if (ratio < 0.4f) return null
            val m = DoubleArray(6)
            for (r in 0 until 2) for (c in 0 until 3) m[r * 3 + c] = matrix.get(r, c)[0]
            var t = Affine(m[0].toFloat(), m[1].toFloat(), m[2].toFloat(), m[3].toFloat(), m[4].toFloat(), m[5].toFloat())
            // Ignore sub-pixel noise so a tripod shot does not slowly drift.
            if (abs(t.tx) < 0.15f && abs(t.ty) < 0.15f && abs(t.a - 1) < 0.001f && abs(t.b) < 0.001f) t = Affine.IDENTITY
            return CameraMotion(t.copy(tx = t.tx / scale, ty = t.ty / scale), true)
        } finally {
            listOf(mask, corners, p0, p1, back, status, backStatus, error, inliers).forEach { it.release() }
            good0?.release()
            good1?.release()
            matrix?.release()
        }
    }

    /** Area-averaged greyscale at the working width. */
    private fun gray(frame: RgbFrame): Mat {
        val w = min(workWidth, frame.width)
        val h = max(1, frame.height * w / frame.width)
        val data = ByteArray(w * h)
        val step = frame.width.toFloat() / w
        val taps = max(1, step.toInt())
        for (y in 0 until h) for (x in 0 until w) {
            var sum = 0
            for (ty in 0 until taps) for (tx in 0 until taps) {
                val sx = min(frame.width - 1, (x * step).toInt() + tx)
                val sy = min(frame.height - 1, (y * step).toInt() + ty)
                val p = frame.argb[sy * frame.width + sx]
                sum += ((p shr 16 and 255) * 77 + (p shr 8 and 255) * 150 + (p and 255) * 29) shr 8
            }
            data[y * w + x] = (sum / (taps * taps)).toByte()
        }
        return Mat(h, w, CvType.CV_8UC1).also { it.put(0, 0, data) }
    }

    override fun close() {
        previous?.release()
        previous = null
    }

    private companion object {
        const val MIN_POINTS = 12
        val UNKNOWN = CameraMotion(Affine.IDENTITY, false)
    }
}
