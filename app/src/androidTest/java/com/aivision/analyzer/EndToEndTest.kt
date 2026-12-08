package com.aivision.analyzer

import android.Manifest
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.aivision.analyzer.data.AnalysisEntity
import com.aivision.analyzer.data.Status
import com.aivision.analyzer.processing.AnalysisService
import com.aivision.analyzer.render.DetectionFilter
import com.aivision.analyzer.video.AnnotatedExporter
import com.aivision.analyzer.video.ExportRequest
import com.aivision.analyzer.video.ExportResolution
import com.aivision.core.model.TrackGroup
import com.aivision.core.pipeline.FrameTimeline
import com.aivision.core.stats.Statistics
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import java.util.regex.Pattern

/**
 * Drives the real app on a device: real video decoding, real model inference, real database, real export.
 * Screenshots, exported frames and reports are left in files/results for inspection.
 * The test video is 6.5 s (78 frames) of two people walking, from intel-iot-devkit/sample-videos (CC BY 4.0).
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class EndToEndTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val app get() = context.app
    private val device = UiDevice.getInstance(instrumentation)
    private val results = File(context.filesDir, "results").apply { mkdirs() }

    @Before
    fun permissions() {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= 33) {
            automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        device.wakeUp()
        device.executeShellCommand("wm dismiss-keyguard")
    }

    /** Marks progress in the log, so that a stall can be located. */
    private fun step(what: String) {
        Log.i("E2E", what)
    }

    private fun screenshot(name: String) {
        step("screenshot $name")
        SystemClock.sleep(700)
        val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: return
        File(results, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    private fun find(selector: BySelector, timeoutMs: Long = 20_000): UiObject2 {
        val found = device.wait(Until.findObject(selector), timeoutMs)
        if (found == null) {
            screenshot("failure")
            device.dumpWindowHierarchy(File(results, "failure.xml"))
        }
        assertNotNull("Not on screen: $selector", found)
        return found!!
    }

    private fun tap(text: String) {
        step("tap $text")
        find(By.text(text)).click()
    }

    /** Swipes the current screen upwards until the wanted element is visible. */
    private fun scrollTo(selector: BySelector): UiObject2 {
        repeat(14) {
            device.findObject(selector)?.let { return it }
            val x = device.displayWidth / 2
            device.swipe(x, device.displayHeight * 3 / 4, x, device.displayHeight * 2 / 5, 40)
            device.waitForIdle()
        }
        return find(selector)
    }

    private fun scrollTo(text: String) = scrollTo(By.text(text))

    private fun importVideo(): Long = runBlocking {
        val source = File(context.cacheDir, "walking.mp4")
        instrumentation.context.assets.open("walking.mp4").use { input -> source.outputStream().use { input.copyTo(it) } }
        app.importer.import(Uri.fromFile(source)) {}
    }

    private fun newAnalysis(videoId: Long): Long = runBlocking {
        app.repository.dao.insertAnalysis(
            AnalysisEntity(
                videoId = videoId, modelVersion = "test", analysisDate = System.currentTimeMillis(),
                modelId = "yolox_tiny_int8", inputSize = 416, confidence = 0.4f, frameStride = 1,
                startMs = 0, endMs = 0, pose = true, cameraCompensation = true, acceleration = "CPU"
            )
        )
    }

    private fun waitFor(what: String, timeoutMs: Long = 240_000, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (!condition()) {
            assertTrue("Timed out waiting for $what", SystemClock.elapsedRealtime() < end)
            SystemClock.sleep(40)
        }
    }

    private fun videoFrames(file: File): Pair<Int, MediaFormat> {
        val extractor = MediaExtractor()
        extractor.setDataSource(file.path)
        val track = (0 until extractor.trackCount).first {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("video/")
        }
        val format = extractor.getTrackFormat(track)
        extractor.selectTrack(track)
        var count = 0
        while (extractor.sampleTime >= 0) {
            count++
            if (!extractor.advance()) break
        }
        extractor.release()
        return count to format
    }

    @Test
    fun a_userJourney() {
        val videoId = importVideo()
        ActivityScenario.launch(MainActivity::class.java).use {
            find(By.text("Start New Analysis"))
            screenshot("01-home")
            tap("Previous Analyses")
            tap("Analyse")
            find(By.text("Analysis settings"))
            screenshot("02-setup")
            scrollTo("Start analysis").click()
            find(By.text("Open results"), 300_000)
            screenshot("03-processing-finished")

            val analysis = runBlocking { app.repository.dao.analysesOfVideo(videoId).single() }
            assertEquals(analysis.lastError, Status.COMPLETED, analysis.status)
            assertEquals("every frame must be decoded", 78, analysis.framesDecoded)
            assertEquals(78, analysis.framesProcessed)
            assertEquals(0, analysis.framesFailed)
            val frames = runBlocking { app.repository.frames(analysis.analysisId) }
            val tracks = Statistics.tracks(frames)
            val summary = Statistics.summary(frames, Statistics.counted(tracks, frames.size))
            File(results, "summary.txt").writeText(
                "sdk=${Build.VERSION.SDK_INT}\nprocessingMs=${analysis.processingTime}\n$summary\n" +
                    tracks.joinToString("\n") { t -> "${t.label()} frames=${t.observations} ${t.mobility} ${t.activities}" } + "\n" +
                    runBlocking { app.repository.dao.interactionList(analysis.analysisId) }.joinToString("\n")
            )
            assertTrue("two people walk through the clip, found ${summary.people}", summary.people in 2..3)
            assertTrue(frames.count { f -> f.objects.count { o -> o.group == TrackGroup.PERSON } == 2 } > 30)

            tap("Open results")
            find(By.textContains("In this frame"))
            // Move to the middle of the clip so that people are on screen, then tap the first of them.
            val next = find(By.desc("Next analysed frame"))
            repeat(30) { next.click() }
            screenshot("04-player")

            find(By.desc("Box appearance")).click()
            find(By.text("Boxes and labels"))
            screenshot("05-box-settings")
            device.pressBack()

            find(By.desc("Dashboard")).click()
            find(By.text("Vehicle tracks"))
            screenshot("06-dashboard")
            for (tab in listOf("Vehicles", "Movement", "Interactions")) {
                scrollTo(tab).click()
                screenshot("07-tab-$tab")
            }
            for ((format, extension) in listOf("PDF" to "pdf", "CSV" to "csv", "Excel (XLSX)" to "xlsx")) {
                scrollTo(format).click()
                scrollTo(By.text(Pattern.compile("Created .*\\.$extension")))
            }
            screenshot("08-report-created")
            device.pressBack()

            find(By.desc("Export video")).click()
            tap("Export")
            find(By.textStartsWith("Done:"), 300_000)
            screenshot("09-export-done")
            tap("Close")
        }
        app.reportsDir.listFiles().orEmpty().forEach { it.copyTo(File(results, "report-${it.name}"), overwrite = true) }
        assertEquals(3, app.reportsDir.listFiles()!!.size)

        // The exported video keeps every frame and the picture size.
        val exported = File(context.cacheDir, "exports").listFiles()!!.single()
        val (count, format) = videoFrames(exported)
        assertEquals(78, count)
        assertEquals(640, format.getInteger(MediaFormat.KEY_WIDTH))
        assertEquals(360, format.getInteger(MediaFormat.KEY_HEIGHT))
        saveFrame(exported, 3_000_000, "10-exported-frame")
    }

    private fun saveFrame(video: File, timeUs: Long, name: String) {
        val retriever = MediaMetadataRetriever()
        retriever.setDataSource(video.path)
        val bitmap = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)!!
        File(results, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 90, it) }
        retriever.release()
    }

    @Test
    fun b_pauseCancelAndResume() {
        val videoId = importVideo()
        val id = newAnalysis(videoId)
        fun stored() = runBlocking { app.repository.dao.analysis(id)!! }
        ActivityScenario.launch(MainActivity::class.java).use {
            assertTrue(AnalysisService.start(context, id))
            waitFor("first frames") { (app.controller.state.value?.analysed ?: 0) >= 8 }
            app.controller.pause()
            waitFor("pause") { stored().status == Status.PAUSED }
            val atPause = stored().framesProcessed
            SystemClock.sleep(1500)
            assertEquals("nothing is processed while paused", atPause, stored().framesProcessed)
            app.controller.cancel()
            waitFor("cancel") { stored().status == Status.CANCELLED }
            assertTrue(stored().framesProcessed in atPause until 78)

            waitFor("service to finish") { !app.controller.busy }
            SystemClock.sleep(500)
            assertTrue(AnalysisService.start(context, id))
            waitFor("completion") { stored().status == Status.COMPLETED }
        }
        val frames = runBlocking { app.repository.frames(id) }
        assertEquals("no frame lost or repeated after resuming", (0 until 78).toList(), frames.map { it.frameIndex })

        // A smaller export of the same results, called directly.
        val video = runBlocking { app.repository.dao.video(videoId)!! }
        val output = File(context.cacheDir, "direct.mp4")
        runBlocking {
            AnnotatedExporter.export(
                context,
                ExportRequest(
                    File(video.filePath), output, video.width, video.height, ExportResolution.HD, 1000, 4000,
                    FrameTimeline(frames), app.settings.settings.value.style.copy(showTrails = true), DetectionFilter(), emptyList()
                )
            ) {}
        }
        val (count, format) = videoFrames(output)
        assertTrue("3 s at 12 fps, got $count frames", count in 35..38)
        assertEquals(1280, format.getInteger(MediaFormat.KEY_WIDTH))
        assertEquals(720, format.getInteger(MediaFormat.KEY_HEIGHT))
        saveFrame(output, 1_500_000, "11-exported-section-720p")
    }

    @Test
    fun c_cameraRecordingAndOtherScreens() {
        ActivityScenario.launch(MainActivity::class.java).use {
            tap("AI Model Settings")
            find(By.text("What the built-in models can detect"))
            scrollTo("Benchmark").click()
            find(By.textContains("ms/frame"), 120_000)
            screenshot("12-models")
            device.pressBack()

            tap("Application Settings")
            find(By.text("Boxes and labels"))
            screenshot("13-settings")
            device.pressBack()

            tap("Reports")
            screenshot("14-reports")
            device.pressBack()

            // The camera of the Android 9 emulator image crashes the emulator itself ("Unknown format: 0x18"),
            // so the camera is only exercised on newer images.
            if (Build.VERSION.SDK_INT >= 29) camera()
        }
    }

    private fun camera() {
        tap("Live Camera Detection")
        // The picture updates constantly, so give it time instead of waiting for an idle screen.
        SystemClock.sleep(15_000)
        screenshot("15-live")
        tap("Record")
        tap("Start recording")
        SystemClock.sleep(4_000)
        screenshot("16-recording")
        tap("Stop and analyse")
        find(By.text("Analysis settings"), 30_000)
        screenshot("17-recorded")
    }
}
