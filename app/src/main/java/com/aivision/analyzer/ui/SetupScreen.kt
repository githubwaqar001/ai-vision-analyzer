package com.aivision.analyzer.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.navigation.NavHostController
import com.aivision.analyzer.ai.Acceleration
import com.aivision.analyzer.app
import com.aivision.analyzer.data.AnalysisDefaults
import com.aivision.analyzer.data.AnalysisEntity
import com.aivision.analyzer.data.VideoEntity
import com.aivision.analyzer.processing.AnalysisService
import com.aivision.analyzer.video.VideoProbe
import com.aivision.core.report.ReportTables
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class Profile(val name: String, val modelId: String, val inputSize: Int, val stride: Int)

private val PROFILES = listOf(
    Profile("Fast", "yolox_nano", 320, 2),
    Profile("Balanced", "yolox_tiny_int8", 416, 1),
    Profile("Accurate", "yolox_s", 640, 1)
)

@Composable
fun SetupScreen(nav: NavHostController, videoId: Long, onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.app
    val scope = rememberCoroutineScope()
    var video by remember { mutableStateOf<VideoEntity?>(null) }
    var thumbnail by remember { mutableStateOf<Bitmap?>(null) }
    var options by remember { mutableStateOf(app.settings.settings.value.defaults) }
    var section by remember { mutableStateOf(0f..1f) }
    val models = remember { app.models.installed() }

    LaunchedEffect(videoId) {
        video = app.repository.dao.video(videoId)
        thumbnail = withContext(Dispatchers.IO) { video?.let { VideoProbe.thumbnail(it.filePath) } }
    }
    // Starting is allowed even if notifications are refused; Android then just hides the progress notice.
    var startAfterPermission by remember { mutableStateOf<(() -> Unit)?>(null) }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        startAfterPermission?.invoke()
    }

    Screen("Analysis settings", onBack) { padding ->
        ScrollingBody(padding) {
            val v = video ?: return@ScrollingBody
            thumbnail?.let {
                Image(it.asImageBitmap(), "First frame", Modifier.fillMaxWidth().height(200.dp))
            }
            SectionCard(v.filename) {
                InfoRow("Duration", ReportTables.clock(v.duration))
                InfoRow("Resolution", v.resolution)
                InfoRow("Frame rate", "%.1f fps".format(v.frameRate))
            }

            val startMs = (section.start * v.duration).toLong()
            val endMs = (section.endInclusive * v.duration).toLong()
            SectionCard("Section to analyse") {
                RangeSlider(value = section, onValueChange = { section = it })
                val frames = ((endMs - startMs) / 1000f * v.frameRate).toInt()
                Text(
                    "${ReportTables.clock(startMs)} to ${ReportTables.clock(endMs)} · about $frames frames, " +
                        "${frames / options.frameStride} analysed"
                )
            }
            SectionCard("Processing profile") {
                Choices(
                    PROFILES,
                    PROFILES.firstOrNull {
                        it.modelId == options.modelId && it.inputSize == options.inputSize && it.stride == options.frameStride
                    },
                    { p -> p?.name ?: "" }
                ) { p ->
                    if (p == null) return@Choices
                    if (models.none { it.id == p.modelId }) {
                        toast(context, "Download YOLOX-S in AI Model Settings to use this profile.")
                    } else {
                        options = options.copy(modelId = p.modelId, inputSize = p.inputSize, frameStride = p.stride)
                    }
                }
            }
            SectionCard("Processing speed") {
                Choices(listOf(1, 2, 3, 5), options.frameStride, { if (it == 1) "Every frame" else "1 frame in $it" }) {
                    options = options.copy(frameStride = it)
                }
                if (options.frameStride > 1) Text(
                    "Skipped frames are counted in the report. Fast objects are tracked less reliably.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            val model = models.firstOrNull { it.id == options.modelId } ?: models.first { it.id == "yolox_tiny_int8" }
            SectionCard("AI model") {
                Choices(models, model, { it.name }) { options = options.copy(modelId = it.id, inputSize = it.defaultInput) }
                Text("Inference resolution")
                if (model.fixedInput > 0) Text("This model always uses ${model.fixedInput} px.")
                else Choices(listOf(320, 416, 512, 640), options.inputSize, { "$it px" }) { options = options.copy(inputSize = it) }
                Text("Confidence threshold: ${(options.confidence * 100).toInt()}%")
                Slider(options.confidence, { options = options.copy(confidence = it) }, valueRange = 0.15f..0.8f)
                Text("Hardware")
                Choices(Acceleration.entries, Acceleration.valueOf(options.acceleration), { it.display }) {
                    options = options.copy(acceleration = it.name)
                }
            }
            SectionCard("Analysis options") {
                SwitchRow("Camera shake compensation", options.cameraCompensation, "So a hand-held camera is not read as movement") {
                    options = options.copy(cameraCompensation = it)
                }
                SwitchRow("Pose estimation", options.pose, "Body visibility, skeleton, sitting/standing. Slower.") {
                    options = options.copy(pose = it)
                }
            }

            fun start() = scope.launch {
                if (app.controller.busy) {
                    toast(context, "Another analysis is still running.")
                    return@launch
                }
                val chosen: AnalysisDefaults = options.copy(
                    modelId = model.id, inputSize = if (model.fixedInput > 0) model.fixedInput else options.inputSize
                )
                app.settings.update { it.copy(defaults = chosen) }
                val id = app.repository.dao.insertAnalysis(
                    AnalysisEntity(
                        videoId = v.videoId,
                        modelVersion = "${model.name}, ${model.version}",
                        analysisDate = System.currentTimeMillis(),
                        modelId = model.id,
                        inputSize = chosen.inputSize,
                        confidence = chosen.confidence,
                        frameStride = chosen.frameStride,
                        startMs = if (section.start <= 0f) 0 else startMs,
                        endMs = if (section.endInclusive >= 1f) 0 else endMs,
                        pose = chosen.pose,
                        cameraCompensation = chosen.cameraCompensation,
                        acceleration = chosen.acceleration
                    )
                )
                if (AnalysisService.start(context, id)) nav.replaceWith(Routes.processing(id))
            }

            Button(
                onClick = {
                    val needsAsk = Build.VERSION.SDK_INT >= 33 &&
                        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                        PackageManager.PERMISSION_GRANTED
                    if (needsAsk) {
                        startAfterPermission = { start() }
                        notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else start()
                },
                enabled = endMs - startMs > 200 || v.duration == 0L,
                modifier = Modifier.fillMaxWidth().height(56.dp)
            ) { Text("Start analysis") }
        }
    }
}
