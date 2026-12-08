package com.aivision.core

import com.aivision.core.interaction.InteractionType
import com.aivision.core.model.Category
import com.aivision.core.model.MovementState
import com.aivision.core.model.RgbFrame
import com.aivision.core.model.TrackGroup
import com.aivision.core.motion.CameraMotionEstimator
import com.aivision.core.pipeline.AnalysisPipeline
import com.aivision.core.pipeline.FrameResult
import com.aivision.core.report.CsvWriter
import com.aivision.core.report.ReportData
import com.aivision.core.report.ReportInteraction
import com.aivision.core.report.ReportTables
import com.aivision.core.report.XlsxWriter
import com.aivision.core.stats.Mobility
import com.aivision.core.stats.Statistics
import nu.pattern.OpenCV
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

/** End-to-end checks with the real bundled models on real footage. */
class EngineTest {
    companion object {
        @BeforeClass
        @JvmStatic
        fun native() = OpenCV.loadLocally()
    }

    @Test
    fun detectorMatchesPythonReference() {
        val frame = TestSupport.load(File(TestSupport.data, "walking/frame_030.jpg"))
        val reference = File(TestSupport.data, "reference.txt").readLines().map { it.split(" ") }
        for (model in listOf("yolox_tiny_int8", "yolox_nano")) {
            val found = TestSupport.detector(model).use { it.detect(frame, 0.4f) }
            val expected = reference.filter { it[0] == model }
            assertEquals(model, expected.size, found.size)
            for (row in expected) {
                val best = found.minByOrNull { abs(it.box.x1 - row[3].toFloat()) }!!
                assertEquals(Category.PERSON, best.category)
                assertEquals(row[2].toFloat(), best.score, 0.08f)
                for ((i, v) in listOf(best.box.x1, best.box.y1, best.box.x2, best.box.y2).withIndex()) {
                    assertEquals("$model coordinate $i", row[3 + i].toFloat(), v, 6f)
                }
            }
        }
    }

    @Test
    fun inferenceSizeIsConfigurable() {
        val frame = TestSupport.load(File(TestSupport.data, "walking/frame_030.jpg"))
        for (size in listOf(320, 416, 640)) {
            TestSupport.detector("yolox_tiny_int8", size).use { d ->
                assertEquals(size, d.inputSize)
                assertEquals("size $size", 2, d.detect(frame, 0.4f).size)
            }
        }
    }

    private fun analyseClip(): Pair<List<FrameResult>, List<com.aivision.core.interaction.InteractionEpisode>> {
        TestSupport.detector("yolox_tiny_int8").use { detector ->
            TestSupport.pose().use { pose ->
                val pipeline = AnalysisPipeline(detector, CameraMotionEstimator(), pose)
                val started = System.nanoTime()
                val frames = TestSupport.walkingFrames().mapIndexed { i, f ->
                    pipeline.process(TestSupport.load(f), i, i * 1000L / 12)
                }
                println("analysed ${frames.size} frames in ${(System.nanoTime() - started) / 1_000_000} ms")
                return frames to pipeline.finish()
            }
        }
    }

    @Test
    fun twoPeopleWalkingTogetherOnRealFootage() {
        val (frames, interactions) = analyseClip()
        val tracks = Statistics.tracks(frames)
        val summary = Statistics.summary(frames, tracks)
        tracks.forEach {
            println("${it.label()} frames ${it.firstFrame}-${it.lastFrame} ${it.mobility} ${it.mainDirection} ${it.activities}")
        }
        interactions.forEach { println("${it.first}+${it.second} ${it.type} ${it.startMs}-${it.endMs} ${it.confidence}") }
        println("camera-unknown frames ${summary.unreliableCameraFrames}")
        assertEquals(2, summary.people)
        assertEquals(0, summary.vehicles)
        assertTrue(Statistics.counted(tracks, frames.size).all { it.mobility == Mobility.MOVED })
        assertTrue(interactions.any { it.type == InteractionType.WALKING_TOGETHER || it.type == InteractionType.REMAINING_NEAR })

        val tables = ReportTables.build(
            ReportData(
                "=walking, \"clip\".mp4", "640x360", 6500, "2026-12-08 22:00", 4000, "Completed", "YOLOX-Tiny int8",
                "416 px, confidence 40%", frames.size, frames.size, 0, 0, summary, tracks,
                interactions.map { ReportInteraction(it.first, it.second, it.type, it.confidence, it.startMs, it.endMs, false, "<a & b>") }
            )
        )
        val out = File("build/test-reports-out").apply { mkdirs() }
        File(out, "report.xlsx").outputStream().use { XlsxWriter.write(tables, it) }
        File(out, "report.csv").bufferedWriter().use { CsvWriter.write(tables, it) }
        assertTrue(File(out, "report.csv").readText().contains("\"'=walking, \"\"clip\"\".mp4\""))
    }

    @Test
    fun resumedAnalysisKeepsTheSameIds() {
        val files = TestSupport.walkingFrames()
        TestSupport.detector("yolox_tiny_int8").use { detector ->
            val full = AnalysisPipeline(detector, CameraMotionEstimator(), null)
            val all = files.mapIndexed { i, f -> full.process(TestSupport.load(f), i, i * 1000L / 12) }
            val cut = 36
            val resumed = AnalysisPipeline(detector, CameraMotionEstimator(), null)
            resumed.restore(all.subList(0, cut), 640, 360)
            val after = (cut until files.size).map { resumed.process(TestSupport.load(files[it]), it, it * 1000L / 12) }
            val expected = all.subList(cut, files.size).flatMap { f -> f.objects.map { f.frameIndex to it.number } }.toSet()
            val actual = after.flatMap { f -> f.objects.map { f.frameIndex to it.number } }.toSet()
            val overlap = expected.intersect(actual).size.toFloat() / expected.size
            println("resume agreement $overlap")
            assertTrue(overlap > 0.95f)
        }
    }

    /** A real frame viewed through a shaking, panning window: nobody in it actually moves. */
    @Test
    fun cameraShakeAloneIsNotMovement() {
        val source = TestSupport.load(File(TestSupport.data, "walking/frame_030.jpg"))
        val w = 480
        val h = 310
        // hand-held pan to the right with a fast shake on top
        fun view(i: Int): RgbFrame {
            val dx = (10 + i * 2.8 + 5 * sin(i * 1.7)).roundToInt().coerceIn(0, source.width - w)
            val dy = (25 + 9 * sin(i * 2.3) + 10 * sin(i / 6.0)).roundToInt().coerceIn(0, source.height - h)
            val pixels = IntArray(w * h)
            for (y in 0 until h) System.arraycopy(source.argb, (y + dy) * source.width + dx, pixels, y * w, w)
            return RgbFrame(w, h, pixels)
        }

        fun movingShare(compensate: Boolean): Float = TestSupport.detector("yolox_tiny_int8").use { detector ->
            val pipeline = AnalysisPipeline(detector, if (compensate) CameraMotionEstimator() else null, null)
            val objects = (0 until 48).flatMap { pipeline.process(view(it), it, it * 83L).objects }
                .filter { it.group == TrackGroup.PERSON }
            assertTrue(objects.size > 60)
            objects.count { it.state == MovementState.MOVING }.toFloat() / objects.size
        }

        val without = movingShare(false)
        val with = movingShare(true)
        println("share of observations marked moving: without compensation $without, with $with")
        assertTrue(with < 0.05f)
        assertTrue("the control must actually be fooled by the pan", without > 0.5f)
    }
}
