package com.aivision.analyzer.ai

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.BitmapFactory
import android.util.Log
import com.aivision.core.detect.Detector
import com.aivision.core.detect.OnnxDetector
import com.aivision.core.model.Detection
import com.aivision.core.model.RgbFrame
import com.aivision.core.motion.CameraMotionEstimator
import com.aivision.core.pose.MoveNetPose
import com.aivision.core.pose.PoseEstimator
import org.opencv.android.OpenCVLoader

enum class Acceleration(val display: String) { AUTO("Automatic"), CPU("CPU"), NNAPI("NNAPI (GPU/NPU)") }

data class Benchmark(val cpuMs: Long, val nnapiMs: Long?, val chosen: Acceleration, val note: String)

class LoadedDetector(val detector: Detector, val inputSize: Int, val acceleration: Acceleration)

class InferenceFactory(private val context: Context, private val registry: ModelRegistry) {
    private val environment: OrtEnvironment get() = OrtEnvironment.getEnvironment()
    private val choices = context.getSharedPreferences("acceleration", Context.MODE_PRIVATE)

    fun detector(model: ModelInfo, inputSize: Int, requested: Acceleration): LoadedDetector {
        val size = if (model.fixedInput > 0) model.fixedInput else inputSize
        val wanted = if (requested == Acceleration.AUTO) automatic(model, size) else requested
        if (wanted == Acceleration.NNAPI) {
            try {
                val primary = create(model, size, nnapi = true)
                return LoadedDetector(FallbackDetector(primary) { create(model, size, nnapi = false) }, primary.inputSize, wanted)
            } catch (e: Exception) {
                Log.w(TAG, "NNAPI unavailable, using CPU", e)
            }
        }
        val cpu = create(model, size, nnapi = false)
        return LoadedDetector(cpu, cpu.inputSize, Acceleration.CPU)
    }

    fun pose(): PoseEstimator = MoveNetPose(environment, registry.posePath(), options(false))

    fun motion(): CameraMotionEstimator {
        check(OpenCVLoader.initLocal()) { "OpenCV could not be loaded on this device." }
        return CameraMotionEstimator()
    }

    private fun create(model: ModelInfo, size: Int, nnapi: Boolean) =
        OnnxDetector(environment, registry.path(model), model.labels, size, options(nnapi))

    private fun automatic(model: ModelInfo, size: Int): Acceleration {
        val saved = choices.getString("${model.id}@$size", null)
        return Acceleration.entries.firstOrNull { it.name == saved } ?: benchmark(model, size).chosen
    }

    /**
     * Times CPU against NNAPI on a real picture. NNAPI drivers vary a lot, so it is only chosen when it is
     * clearly faster and finds the same objects as the CPU.
     */
    fun benchmark(model: ModelInfo, size: Int): Benchmark {
        val picture = selfCheckFrame()
        fun measure(nnapi: Boolean): Pair<Long, List<Detection>> = create(model, size, nnapi).use { d ->
            var found = d.detect(picture, 0.4f)
            val start = System.nanoTime()
            repeat(3) { found = d.detect(picture, 0.4f) }
            (System.nanoTime() - start) / 3_000_000 to found
        }
        val (cpuMs, expected) = measure(false)
        var nnapiMs: Long? = null
        var chosen = Acceleration.CPU
        var note = "CPU selected."
        try {
            val (ms, found) = measure(true)
            nnapiMs = ms
            val agrees = found.size == expected.size && expected.all { e -> found.any { it.box.iou(e.box) > 0.7f } }
            if (!agrees) note = "NNAPI gave different results on this phone, so CPU is used."
            else if (ms < cpuMs * 0.85) {
                chosen = Acceleration.NNAPI
                note = "NNAPI is faster and agrees with the CPU."
            } else note = "NNAPI is not faster here, so CPU is used."
        } catch (e: Exception) {
            Log.w(TAG, "NNAPI benchmark failed", e)
            note = "NNAPI is not supported for this model on this phone."
        }
        choices.edit().putString("${model.id}@$size", chosen.name).apply()
        return Benchmark(cpuMs, nnapiMs, chosen, note)
    }

    private fun selfCheckFrame(): RgbFrame {
        val bitmap = context.assets.open("models/selfcheck.jpg").use { BitmapFactory.decodeStream(it) }
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return RgbFrame(bitmap.width, bitmap.height, pixels).also { bitmap.recycle() }
    }

    /** Drops to the CPU for good if the accelerator fails part way through a video. */
    private class FallbackDetector(private var active: Detector, private val fallback: () -> Detector) : Detector {
        private var fellBack = false

        override fun detect(frame: RgbFrame, minScore: Float): List<Detection> = try {
            active.detect(frame, minScore)
        } catch (e: Exception) {
            if (fellBack) throw e
            Log.w(TAG, "Accelerated inference failed, switching to CPU", e)
            active.close()
            active = fallback()
            fellBack = true
            active.detect(frame, minScore)
        }

        override fun close() = active.close()
    }

    companion object {
        private const val TAG = "Inference"

        private fun options(nnapi: Boolean): OrtSession.SessionOptions = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            // The detector and pose models take turns; threads that busy-wait would slow each other and heat the phone.
            addConfigEntry("session.intra_op.allow_spinning", "0")
            if (nnapi) addNnapi()
        }

        /** Throws if the file is not a model this app can run with the given labels. */
        fun verify(path: String, labels: List<String>) {
            OnnxDetector(OrtEnvironment.getEnvironment(), path, labels, 640, options(false)).use {
                val blank = RgbFrame(64, 64, IntArray(64 * 64))
                it.detect(blank, 0.5f)
            }
        }
    }
}
