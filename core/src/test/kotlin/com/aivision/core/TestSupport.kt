package com.aivision.core

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.aivision.core.detect.OnnxDetector
import com.aivision.core.model.RgbFrame
import com.aivision.core.pose.MoveNetPose
import java.io.File
import javax.imageio.ImageIO

object TestSupport {
    val models = File(System.getProperty("models.dir"))
    val data = File(System.getProperty("testdata.dir"))

    val coco = listOf(
        "person", "bicycle", "car", "motorcycle", "airplane", "bus", "train", "truck", "boat"
    ) + List(71) { "other$it" }

    fun detector(name: String, size: Int = 416) = OnnxDetector(
        OrtEnvironment.getEnvironment(), File(models, "$name.onnx").path, coco, size, OrtSession.SessionOptions()
    )

    fun pose() = MoveNetPose(
        OrtEnvironment.getEnvironment(), File(models, "movenet_lightning.onnx").path, OrtSession.SessionOptions()
    )

    fun load(file: File): RgbFrame {
        val image = ImageIO.read(file)
        val pixels = image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
        return RgbFrame(image.width, image.height, pixels)
    }

    fun walkingFrames() = File(data, "walking").listFiles { f -> f.name.endsWith(".jpg") }!!.sorted()
}
