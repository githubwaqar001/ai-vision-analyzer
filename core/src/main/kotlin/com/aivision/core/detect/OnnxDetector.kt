package com.aivision.core.detect

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import com.aivision.core.model.Detection
import com.aivision.core.model.RgbFrame
import java.nio.ByteBuffer
import java.nio.ByteOrder

interface Detector : AutoCloseable {
    fun detect(frame: RgbFrame, minScore: Float): List<Detection>
    override fun close() {}
}

/** YOLO inference through ONNX Runtime. The same class runs on Android and in desktop tests. */
class OnnxDetector(
    private val environment: OrtEnvironment,
    modelPath: String,
    private val labels: List<String>,
    requestedSize: Int,
    options: OrtSession.SessionOptions
) : Detector {
    private val session: OrtSession = environment.createSession(modelPath, options)
    private val inputName = session.inputNames.first()

    /** Fixed-size models ignore the requested size. */
    val inputSize: Int = run {
        val shape = (session.inputInfo.getValue(inputName).info as TensorInfo).shape
        val fixed = shape.getOrElse(2) { -1L }
        if (fixed > 0) fixed.toInt() else (requestedSize / 32).coerceAtLeast(5) * 32
    }

    private val input = ByteBuffer.allocateDirect(inputSize * inputSize * 3 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    // Dynamic dimensions are reported as -1; the class-sized dimension is always fixed.
    private val declaredLayout: YoloLayout =
        YoloDecoder.layoutFor((session.outputInfo.values.first().info as TensorInfo).shape, labels.size)

    override fun detect(frame: RgbFrame, minScore: Float): List<Detection> {
        // The input encoding differs between the two model families.
        val yolox = declaredLayout == YoloLayout.YOLOX
        val letterbox = Preprocess.letterbox(
            frame, inputSize, bgr = yolox, divisor = if (yolox) 1f else 255f, centre = !yolox, out = input
        )
        val shape = longArrayOf(1, 3, inputSize.toLong(), inputSize.toLong())
        OnnxTensor.createTensor(environment, input, shape).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { results ->
                val output = results.get(0) as OnnxTensor
                return YoloDecoder.decode(
                    output.floatBuffer, output.info.shape, declaredLayout, inputSize, letterbox, labels,
                    frame.width, frame.height, minScore
                )
            }
        }
    }

    override fun close() = session.close()
}
