package com.aivision.analyzer.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import com.aivision.analyzer.ai.Acceleration
import com.aivision.analyzer.app
import com.aivision.analyzer.render.OverlayRenderer
import com.aivision.core.detect.Detector
import com.aivision.core.model.RgbFrame
import com.aivision.core.model.TrackGroup
import com.aivision.core.motion.MotionEstimator
import com.aivision.core.motion.TrackKey
import com.aivision.core.pipeline.AnalysisPipeline
import com.aivision.core.pipeline.FrameResult
import com.aivision.core.pipeline.PipelineConfig
import com.aivision.core.report.ReportTables
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

private const val TAG = "LiveDetection"

private fun granted(context: Context, permission: String) =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

@Composable
fun CameraScreen(nav: NavHostController, startRecording: Boolean, onBack: () -> Unit) {
    val context = LocalContext.current
    var record by rememberSaveable { mutableStateOf(startRecording) }
    var allowed by remember { mutableStateOf(granted(context, Manifest.permission.CAMERA)) }
    var asked by rememberSaveable { mutableStateOf(false) }
    var recordingNow by remember { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = it
        asked = true
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { allowed = granted(context, Manifest.permission.CAMERA) }

    Screen(if (record) "Record video" else "Live detection", onBack) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Box(Modifier.padding(horizontal = 12.dp)) {
                Choices(listOf(false, true), record, { if (it) "Record" else "Live detection" }, enabled = !recordingNow) {
                    record = it
                }
            }
            if (!allowed) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("The camera is needed only for this screen. Nothing is uploaded.")
                    Button(onClick = { request.launch(Manifest.permission.CAMERA) }) { Text("Allow camera") }
                    if (asked) OutlinedButton(onClick = {
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                        )
                    }) { Text("Open app settings") }
                }
            } else if (record) {
                Recorder(nav, onRecording = { recordingNow = it })
            } else {
                Live()
            }
        }
    }
}

private fun resolution() = ResolutionSelector.Builder()
    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
    .build()

/** Keeps capture use cases turned the same way as the screen, since the activity is not recreated on rotation. */
@Composable
private fun FollowDisplayRotation(apply: (Int) -> Unit) {
    val view = LocalView.current
    DisposableEffect(view, apply) {
        val manager = view.context.getSystemService(DisplayManager::class.java)
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                view.display?.let { apply(it.rotation) }
            }
        }
        manager.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        onDispose { manager.unregisterDisplayListener(listener) }
    }
}

private class LiveState(
    val frame: FrameResult? = null,
    val width: Int = 3,
    val height: Int = 4,
    val millis: Long = 0,
    val framesPerSecond: Float = 0f,
    val people: Int = 0,
    val vehicles: Int = 0,
    val message: String? = "Loading model…"
)

/** Converts the camera's RGBA buffer to an upright frame. */
private fun upright(image: ImageProxy): RgbFrame {
    val width = image.width
    val height = image.height
    val plane = image.planes[0]
    val buffer = plane.buffer
    val row = ByteArray(plane.rowStride)
    val pixels = IntArray(width * height)
    val degrees = image.imageInfo.rotationDegrees
    val turned = degrees == 90 || degrees == 270
    val outWidth = if (turned) height else width
    for (y in 0 until height) {
        buffer.position(y * plane.rowStride)
        buffer.get(row, 0, minOf(plane.rowStride, buffer.remaining()))
        for (x in 0 until width) {
            val i = x * 4
            val argb = (0xFF shl 24) or ((row[i].toInt() and 0xFF) shl 16) or
                ((row[i + 1].toInt() and 0xFF) shl 8) or (row[i + 2].toInt() and 0xFF)
            val target = when (degrees) {
                90 -> x * outWidth + (height - 1 - y)
                180 -> (height - 1 - y) * outWidth + (width - 1 - x)
                270 -> (width - 1 - x) * outWidth + y
                else -> y * outWidth + x
            }
            pixels[target] = argb
        }
    }
    return RgbFrame(outWidth, if (turned) width else height, pixels)
}

@Composable
private fun Live() {
    val context = LocalContext.current
    val app = context.app
    val owner = LocalLifecycleOwner.current
    val style = app.settings.settings.collectAsStateWithLifecycle().value.style
    var fast by rememberSaveable { mutableStateOf(false) }
    var state by remember { mutableStateOf(LiveState()) }
    val renderer = remember { OverlayRenderer() }
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FIT_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    val analysis = remember {
        ImageAnalysis.Builder()
            .setResolutionSelector(resolution())
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .build()
    }
    val view = LocalView.current
    FollowDisplayRotation(remember(analysis) { { rotation: Int -> analysis.targetRotation = rotation } })

    DisposableEffect(fast, owner) {
        view.keepScreenOn = true
        state = LiveState()
        val executor = Executors.newSingleThreadExecutor()
        val seen = HashMap<TrackKey, Int>()
        var detector: Detector? = null
        var motion: MotionEstimator? = null
        var pipeline: AnalysisPipeline? = null
        var config = PipelineConfig()
        var compensate = false

        // The pipeline assumes one frame size, so it is rebuilt after the phone is turned.
        fun rebuild() {
            motion?.close()
            motion = if (compensate) app.inference.motion() else null
            pipeline = detector?.let { AnalysisPipeline(it, motion, null, config) }
            seen.clear()
        }

        executor.execute {
            runCatching {
                val defaults = app.settings.settings.value.defaults
                val model = app.models.find(if (fast) "yolox_nano" else defaults.modelId)
                    ?.takeIf { app.models.isInstalled(it) } ?: app.models.find("yolox_tiny_int8")!!
                detector = app.inference.detector(model, if (fast) 320 else 416, Acceleration.valueOf(defaults.acceleration)).detector
                compensate = defaults.cameraCompensation
                config = PipelineConfig(confidence = defaults.confidence)
                rebuild()
            }.onFailure {
                Log.e(TAG, "Live detection could not start", it)
                state = LiveState(message = "Detection could not start: ${it.message}")
            }
        }

        var index = 0
        var last = 0L
        var rate = 0f
        var size = 0 to 0
        analysis.setAnalyzer(executor) { image ->
            image.use {
                if (pipeline == null) return@use
                runCatching {
                    val frame = upright(image)
                    if (size != 0 to 0 && size != frame.width to frame.height) rebuild()
                    size = frame.width to frame.height
                    val started = System.nanoTime()
                    val now = image.imageInfo.timestamp / 1_000_000
                    val result = pipeline!!.process(frame, index++, now)
                    val millis = (System.nanoTime() - started) / 1_000_000
                    if (index == 1) Log.i(TAG, "First live frame processed in $millis ms")
                    if (last != 0L && now > last) rate = if (rate == 0f) 1000f / (now - last) else rate * 0.8f + 200f / (now - last)
                    last = now
                    result.objects.forEach { o -> seen.merge(o.key, 1, Int::plus) }
                    val counted = seen.filterValues { it >= 3 }.keys
                    state = LiveState(
                        result, frame.width, frame.height, millis, rate,
                        counted.count { it.group == TrackGroup.PERSON }, counted.count { it.group == TrackGroup.VEHICLE }, null
                    )
                }.onFailure {
                    Log.e(TAG, "Live detection error", it)
                    state = LiveState(message = "Detection error: ${it.message}")
                }
            }
        }

        val future = ProcessCameraProvider.getInstance(context)
        var disposed = false
        future.addListener({
            if (disposed) return@addListener
            runCatching {
                val provider = future.get()
                val preview = Preview.Builder().setResolutionSelector(resolution()).build()
                preview.surfaceProvider = previewView.surfaceProvider
                view.display?.let { analysis.targetRotation = it.rotation }
                provider.unbindAll()
                provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            }.onFailure { state = LiveState(message = "Camera unavailable: ${it.message}") }
        }, ContextCompat.getMainExecutor(context))

        onDispose {
            disposed = true
            view.keepScreenOn = false
            analysis.clearAnalyzer()
            if (future.isDone) runCatching { future.get().unbindAll() }
            // Close on the analysis thread so nothing is released while a frame is being processed.
            executor.execute {
                detector?.close()
                motion?.close()
            }
            executor.shutdown()
        }
    }

    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth().background(Color.Black)) {
            AndroidView({ previewView }, Modifier.fillMaxSize())
            Canvas(Modifier.fillMaxSize()) {
                val frame = state.frame ?: return@Canvas
                val scale = minOf(size.width / state.width, size.height / state.height)
                val w = state.width * scale
                val h = state.height * scale
                val area = RectF((size.width - w) / 2, (size.height - h) / 2, (size.width + w) / 2, (size.height + h) / 2)
                drawIntoCanvas { renderer.draw(it.nativeCanvas, area, frame, style) }
            }
            state.message?.let { Text(it, color = Color.White, modifier = Modifier.align(Alignment.Center).padding(24.dp)) }
        }
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val now = state.frame?.objects.orEmpty()
            Text(
                "In view: ${now.count { it.group == TrackGroup.PERSON }} people, ${now.count { it.group == TrackGroup.VEHICLE }} vehicles",
                style = MaterialTheme.typography.titleMedium
            )
            Text("Tracks since start: ${state.people} people, ${state.vehicles} vehicles")
            Text("%.1f frames/s · %d ms per frame".format(state.framesPerSecond, state.millis), style = MaterialTheme.typography.bodySmall)
            Choices(listOf(true, false), fast, { if (it) "Fast" else "Accurate" }) { fast = it }
            Text("Live detection is not saved. Use Record to keep and analyse a video.", style = MaterialTheme.typography.bodySmall)
        }
    }
}

private data class Resolution(val label: String, val quality: Quality)

private val RESOLUTIONS = listOf(
    Resolution("480p", Quality.SD), Resolution("720p", Quality.HD), Resolution("1080p", Quality.FHD)
)
private val DURATIONS = listOf(15, 30, 60, 300, 0)

@SuppressLint("MissingPermission")
@Composable
private fun Recorder(nav: NavHostController, onRecording: (Boolean) -> Unit) {
    val context = LocalContext.current
    val app = context.app
    val owner = LocalLifecycleOwner.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    var quality by rememberSaveable { mutableStateOf("720p") }
    var seconds by rememberSaveable { mutableStateOf(0) }
    var sound by rememberSaveable { mutableStateOf(false) }
    var recording by remember { mutableStateOf<Recording?>(null) }
    var paused by remember { mutableStateOf(false) }
    var elapsed by remember { mutableLongStateOf(0L) }
    var problem by remember { mutableStateOf<String?>(null) }
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { sound = it }
    val previewView = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FIT_CENTER } }

    val capture = remember(quality) {
        val wanted = RESOLUTIONS.first { it.label == quality }.quality
        VideoCapture.withOutput(
            androidx.camera.video.Recorder.Builder()
                .setQualitySelector(QualitySelector.from(wanted, FallbackStrategy.higherQualityOrLowerThan(wanted)))
                .build()
        )
    }
    FollowDisplayRotation(remember(capture) {
        { rotation: Int -> if (recording == null) capture.targetRotation = rotation }
    })

    DisposableEffect(capture, owner) {
        val future = ProcessCameraProvider.getInstance(context)
        var disposed = false
        future.addListener({
            if (disposed) return@addListener
            runCatching {
                val provider = future.get()
                val preview = Preview.Builder().build()
                preview.surfaceProvider = previewView.surfaceProvider
                view.display?.let { capture.targetRotation = it.rotation }
                provider.unbindAll()
                provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture)
            }.onFailure { problem = "Camera unavailable: ${it.message}" }
        }, ContextCompat.getMainExecutor(context))
        onDispose {
            disposed = true
            if (future.isDone) runCatching { future.get().unbindAll() }
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            recording?.stop()
            view.keepScreenOn = false
            (context as? Activity)?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    fun start() {
        problem = null
        val name = "recording-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())}.mp4"
        val file = app.importer.newFile(name)
        val options = FileOutputOptions.Builder(file).apply { if (seconds > 0) setDurationLimitMillis(seconds * 1000L) }.build()
        var pending = capture.output.prepareRecording(context, options)
        if (sound && granted(context, Manifest.permission.RECORD_AUDIO)) pending = pending.withAudioEnabled()
        (context as? Activity)?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
        view.keepScreenOn = true
        elapsed = 0
        paused = false
        onRecording(true)
        recording = pending.start(ContextCompat.getMainExecutor(context)) { event ->
            elapsed = event.recordingStats.recordedDurationNanos / 1_000_000
            when (event) {
                is VideoRecordEvent.Pause -> paused = true
                is VideoRecordEvent.Resume -> paused = false
                is VideoRecordEvent.Finalize -> {
                    recording = null
                    onRecording(false)
                    view.keepScreenOn = false
                    (context as? Activity)?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                    // Several "errors" (time limit, app sent to background) still leave a good file.
                    val usable = file.length() > 0 && event.recordingStats.recordedDurationNanos > 0
                    app.scope.launch {
                        val id = if (usable) runCatching { app.importer.register(file, name) }.getOrNull() else null
                        if (id == null) file.delete()
                        scope.launch {
                            if (id == null) problem = "Recording failed (code ${event.error})."
                            else if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                                nav.replaceWith(Routes.setup(id))
                            }
                        }
                    }
                }
                else -> Unit
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth().background(Color.Black)) {
            AndroidView({ previewView }, Modifier.fillMaxSize())
            if (recording != null) Text(
                (if (paused) "PAUSED " else "● REC ") + ReportTables.clock(elapsed),
                color = Color.White,
                modifier = Modifier.align(Alignment.TopCenter).padding(8.dp)
                    .background(Color(0xAAB00020)).padding(horizontal = 10.dp, vertical = 4.dp)
            )
        }
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val active = recording
            if (active == null) {
                Choices(RESOLUTIONS.map { it.label }, quality, { it }) { quality = it }
                Choices(DURATIONS, seconds, { if (it == 0) "No limit" else if (it < 60) "$it s" else "${it / 60} min" }) { seconds = it }
                SwitchRow("Record sound", sound) { on ->
                    if (on && !granted(context, Manifest.permission.RECORD_AUDIO)) microphone.launch(Manifest.permission.RECORD_AUDIO)
                    else sound = on
                }
                Button(onClick = ::start, Modifier.fillMaxWidth()) { Text("Start recording") }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick = { if (paused) active.resume() else active.pause() }, Modifier.weight(1f)) {
                        Text(if (paused) "Resume" else "Pause")
                    }
                    Button(onClick = { active.stop() }, Modifier.weight(1f)) { Text("Stop and analyse") }
                }
            }
            problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}
