package com.aivision.core.detect

import com.aivision.core.model.Box
import com.aivision.core.model.Category
import com.aivision.core.model.Detection
import java.nio.FloatBuffer
import kotlin.math.exp

enum class YoloLayout {
    /** [1, anchors, 5 + classes], box offsets relative to a grid, objectness already sigmoid. */
    YOLOX,

    /** [1, 4 + classes, anchors], box in input pixels (Ultralytics YOLOv8 / YOLO11 export). */
    YOLOV8
}

object YoloDecoder {
    fun layoutFor(shape: LongArray, classCount: Int): YoloLayout {
        require(shape.size == 3) { "Unsupported model output rank ${shape.size}" }
        return when {
            shape[2] == classCount + 5L -> YoloLayout.YOLOX
            shape[1] == classCount + 4L -> YoloLayout.YOLOV8
            else -> throw IllegalArgumentException(
                "Model output ${shape.joinToString("x")} does not match $classCount labels. " +
                    "Check that the labels file lists every class the model was trained on."
            )
        }
    }

    fun decode(
        out: FloatBuffer,
        shape: LongArray,
        layout: YoloLayout,
        inputSize: Int,
        letterbox: Letterbox,
        labels: List<String>,
        frameWidth: Int,
        frameHeight: Int,
        minScore: Float
    ): List<Detection> {
        val categories = Array(labels.size) { Category.fromLabel(labels[it]) }
        val result = ArrayList<Detection>()

        fun add(cx: Float, cy: Float, w: Float, h: Float, cls: Int, score: Float) {
            val category = categories[cls] ?: return
            val x1 = ((cx - w / 2 - letterbox.padX) / letterbox.scale).coerceIn(0f, frameWidth.toFloat())
            val y1 = ((cy - h / 2 - letterbox.padY) / letterbox.scale).coerceIn(0f, frameHeight.toFloat())
            val x2 = ((cx + w / 2 - letterbox.padX) / letterbox.scale).coerceIn(0f, frameWidth.toFloat())
            val y2 = ((cy + h / 2 - letterbox.padY) / letterbox.scale).coerceIn(0f, frameHeight.toFloat())
            if (x2 - x1 < 2f || y2 - y1 < 2f) return
            result.add(Detection(Box(x1, y1, x2, y2), category, score))
        }

        if (layout == YoloLayout.YOLOX) {
            val stride = shape[2].toInt()
            val anchors = shape[1].toInt()
            var index = 0
            for (s in intArrayOf(8, 16, 32)) {
                val cells = inputSize / s
                for (gy in 0 until cells) for (gx in 0 until cells) {
                    if (index >= anchors) break
                    val base = index * stride
                    index++
                    val obj = out.get(base + 4)
                    if (obj < minScore) continue
                    var best = 0
                    var bestScore = 0f
                    for (c in labels.indices) {
                        val v = out.get(base + 5 + c)
                        if (v > bestScore) {
                            bestScore = v
                            best = c
                        }
                    }
                    val score = obj * bestScore
                    if (score < minScore) continue
                    add(
                        (out.get(base) + gx) * s, (out.get(base + 1) + gy) * s,
                        exp(out.get(base + 2)) * s, exp(out.get(base + 3)) * s, best, score
                    )
                }
            }
            check(index == anchors) { "Model has $anchors anchors but input size $inputSize implies $index" }
        } else {
            val anchors = shape[2].toInt()
            for (i in 0 until anchors) {
                var best = 0
                var bestScore = 0f
                for (c in labels.indices) {
                    val v = out.get((4 + c) * anchors + i)
                    if (v > bestScore) {
                        bestScore = v
                        best = c
                    }
                }
                if (bestScore < minScore) continue
                add(out.get(i), out.get(anchors + i), out.get(2 * anchors + i), out.get(3 * anchors + i), best, bestScore)
            }
        }
        return Nms.apply(result)
    }
}
