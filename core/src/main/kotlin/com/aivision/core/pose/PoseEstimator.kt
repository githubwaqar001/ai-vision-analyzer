package com.aivision.core.pose

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.aivision.core.model.Box
import com.aivision.core.model.RgbFrame
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max

/** 17 COCO keypoints packed as x, y, score triples in frame pixel coordinates. */
class Pose(val data: FloatArray) {
    fun x(i: Int) = data[i * 3]
    fun y(i: Int) = data[i * 3 + 1]
    fun score(i: Int) = data[i * 3 + 2]
}

interface PoseEstimator : AutoCloseable {
    fun estimate(frame: RgbFrame, person: Box): Pose
    override fun close() {}
}

/** MoveNet SinglePose Lightning: 192x192 RGB int32 input, one person per crop. */
class MoveNetPose(
    private val environment: OrtEnvironment,
    modelPath: String,
    options: OrtSession.SessionOptions
) : PoseEstimator {
    private val size = 192
    private val session = environment.createSession(modelPath, options)
    private val inputName = session.inputNames.first()
    private val input = ByteBuffer.allocateDirect(size * size * 3 * 4).order(ByteOrder.nativeOrder()).asIntBuffer()

    override fun estimate(frame: RgbFrame, person: Box): Pose {
        val side = max(person.width, person.height) * 1.2f
        val left = person.cx - side / 2
        val top = person.cy - side / 2
        val pixels = IntArray(size * size * 3)
        var o = 0
        for (y in 0 until size) {
            val sy = (top + (y + 0.5f) * side / size).toInt()
            for (x in 0 until size) {
                val sx = (left + (x + 0.5f) * side / size).toInt()
                if (sx >= 0 && sy >= 0 && sx < frame.width && sy < frame.height) {
                    val p = frame.argb[sy * frame.width + sx]
                    pixels[o] = p shr 16 and 255
                    pixels[o + 1] = p shr 8 and 255
                    pixels[o + 2] = p and 255
                }
                o += 3
            }
        }
        input.clear()
        input.put(pixels)
        input.rewind()
        OnnxTensor.createTensor(environment, input, longArrayOf(1, size.toLong(), size.toLong(), 3)).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { results ->
                val out = (results.get(0) as OnnxTensor).floatBuffer
                val data = FloatArray(51)
                for (k in 0 until 17) {
                    data[k * 3] = left + out.get(k * 3 + 1) * side
                    data[k * 3 + 1] = top + out.get(k * 3) * side
                    data[k * 3 + 2] = out.get(k * 3 + 2)
                }
                return Pose(data)
            }
        }
    }

    override fun close() = session.close()
}
