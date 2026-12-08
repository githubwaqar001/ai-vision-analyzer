package com.aivision.analyzer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.aivision.analyzer.app
import com.aivision.analyzer.data.Status
import com.aivision.analyzer.render.DetectionFilter
import com.aivision.analyzer.render.HeartPair
import com.aivision.analyzer.video.AnnotatedExporter
import com.aivision.analyzer.video.ExportRequest
import com.aivision.analyzer.video.ExportResolution
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun ExportDialog(data: LoadedAnalysis, filter: DetectionFilter, hearts: List<HeartPair>, onClose: () -> Unit) {
    val context = LocalContext.current
    val app = context.app
    val scope = rememberCoroutineScope()
    var resolution by remember { mutableStateOf(ExportResolution.ORIGINAL) }
    var trails by remember { mutableStateOf(app.settings.settings.value.style.showTrails) }
    var job by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    var result by remember { mutableStateOf<File?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    val save = rememberFileSaver("video/mp4")
    val name = "${data.video.filename.substringBeforeLast('.')}-annotated.mp4"

    val view = LocalView.current
    DisposableEffect(job) {
        view.keepScreenOn = job != null
        onDispose { view.keepScreenOn = false }
    }

    fun start() {
        failure = null
        progress = 0f
        job = scope.launch {
            try {
                val folder = File(context.cacheDir, "exports").apply { mkdirs() }
                folder.listFiles()?.forEach { it.delete() }
                val output = File(folder, "annotated-${System.currentTimeMillis()}.mp4")
                val style = app.settings.settings.value.style.copy(showTrails = trails)
                val partial = data.analysis.status != Status.COMPLETED
                AnnotatedExporter.export(
                    context,
                    ExportRequest(
                        source = File(data.video.filePath),
                        output = output,
                        width = data.video.width,
                        height = data.video.height,
                        resolution = resolution,
                        startMs = data.analysis.startMs,
                        endMs = if (partial) data.timeline.frames.last().timeMs else data.analysis.endMs,
                        timeline = data.timeline,
                        style = style,
                        filter = filter,
                        hearts = hearts
                    )
                ) { progress = it }
                result = output
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = e.message ?: "Export failed"
            } finally {
                job = null
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (job == null) onClose() },
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text("Export annotated MP4") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val file = result
                when {
                    file != null -> {
                        Text("Done: ${fileSize(file.length())}. The original video is unchanged.")
                        Button(onClick = { save(file, name) }, Modifier.fillMaxWidth()) { Text("Save to phone…") }
                        if (canSaveToGallery) OutlinedButton(
                            onClick = {
                                scope.launch {
                                    runCatching { saveToGallery(context, file, name) }
                                        .onSuccess { toast(context, "Saved to Movies/AI Vision Analyzer") }
                                        .onFailure { toast(context, "Could not save: ${it.message}") }
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Add to gallery") }
                        OutlinedButton(onClick = { shareFile(context, file, "video/mp4") }, Modifier.fillMaxWidth()) { Text("Share") }
                    }
                    job != null -> {
                        Text("Encoding… ${(progress * 100).toInt()}%")
                        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                        Text("Keep the app open until this finishes.")
                    }
                    data.timeline.frames.isEmpty() -> Text("There are no analysed frames to export.")
                    else -> {
                        Text("Resolution")
                        Choices(ExportResolution.entries, resolution, { it.display }) { resolution = it }
                        SwitchRow("Movement trails", trails) { trails = it }
                        Text("Includes boxes, labels, IDs, movement and your decorative annotations, using the current filters. Frame rate and sound are kept.")
                        failure?.let { Text(it, color = androidx.compose.material3.MaterialTheme.colorScheme.error) }
                    }
                }
            }
        },
        confirmButton = {
            if (job == null && result == null && data.timeline.frames.isNotEmpty()) {
                TextButton(onClick = ::start) { Text("Export") }
            }
        },
        dismissButton = {
            TextButton(onClick = { job?.cancel(); onClose() }) { Text(if (job != null) "Cancel" else "Close") }
        }
    )
}
