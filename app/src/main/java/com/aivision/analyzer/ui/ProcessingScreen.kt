package com.aivision.analyzer.ui

import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import com.aivision.analyzer.app
import com.aivision.analyzer.data.AnalysisEntity
import com.aivision.analyzer.data.Status
import com.aivision.analyzer.processing.AnalysisService
import com.aivision.analyzer.render.OverlayRenderer
import com.aivision.core.report.ReportTables

@Composable
fun ProcessingScreen(nav: NavHostController, analysisId: Long, onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.app
    val live by app.controller.state.collectAsStateWithLifecycle()
    val state = live?.takeIf { it.analysisId == analysisId }
    var stored by remember { mutableStateOf<AnalysisEntity?>(null) }
    var confirmCancel by remember { mutableStateOf(false) }
    val renderer = remember { OverlayRenderer() }
    val style = app.settings.settings.collectAsStateWithLifecycle().value.style

    LaunchedEffect(analysisId, state?.status) { stored = app.repository.dao.analysis(analysisId) }

    // Keep the screen awake while somebody is watching progress.
    val view = LocalView.current
    androidx.compose.runtime.DisposableEffect(state?.active) {
        view.keepScreenOn = state?.active == true
        onDispose { view.keepScreenOn = false }
    }

    Screen("Processing", onBack) { padding ->
        ScrollingBody(padding) {
            val status = state?.status ?: stored?.status ?: return@ScrollingBody
            val bitmap = state?.preview
            if (bitmap != null) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    val ratio = bitmap.width.toFloat() / bitmap.height
                    val size = if (ratio >= 1f) Modifier.fillMaxWidth() else Modifier.height(380.dp)
                    Canvas(size.aspectRatio(ratio, ratio < 1f).background(Color.Black)) {
                        drawImage(bitmap.asImageBitmap(), dstSize = IntSize(this.size.width.toInt(), this.size.height.toInt()))
                        state.previewFrame?.let { frame ->
                            drawIntoCanvas {
                                renderer.draw(it.nativeCanvas, RectF(0f, 0f, this.size.width, this.size.height), frame, style)
                            }
                        }
                    }
                }
            }
            Text(state?.message ?: status.lowercase().replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.titleMedium)
            val progress = state?.progress ?: if (status == Status.COMPLETED) 1f else 0f
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().height(8.dp))
            Text("${(progress * 100).toInt()}%")
            state?.thermal?.let { Text(it, color = MaterialTheme.colorScheme.error) }

            SectionCard("Progress") {
                InfoRow("Frames decoded", "${state?.decoded ?: stored?.framesDecoded ?: 0}")
                InfoRow("Frames analysed", "${state?.analysed ?: stored?.framesProcessed ?: 0}")
                InfoRow("Skipped by speed setting", "${state?.skipped ?: stored?.framesSkipped ?: 0}")
                InfoRow("Failed", "${state?.failed ?: stored?.framesFailed ?: 0}")
                if (state?.active == true) {
                    InfoRow("Speed", "%.1f frames/s".format(state.framesPerSecond))
                    InfoRow("Time remaining", if (state.remainingMs < 0) "estimating…" else ReportTables.clock(state.remainingMs))
                }
            }
            stored?.lastError?.let { Text(it, color = MaterialTheme.colorScheme.error) }

            if (state?.active == true) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (state.status == Status.PAUSED) {
                        Button(onClick = { app.controller.resume() }, Modifier.weight(1f)) { Text("Resume") }
                    } else {
                        Button(onClick = { app.controller.pause() }, Modifier.weight(1f)) { Text("Pause") }
                    }
                    OutlinedButton(onClick = { confirmCancel = true }, Modifier.weight(1f)) { Text("Cancel") }
                }
                Text("You can leave this screen; processing continues with a notification.", style = MaterialTheme.typography.bodySmall)
            } else {
                if ((stored?.framesProcessed ?: 0) > 0) {
                    Button(onClick = { nav.replaceWith(Routes.player(analysisId)) }, Modifier.fillMaxWidth()) { Text("Open results") }
                }
                if (status in Status.resumable) {
                    OutlinedButton(
                        onClick = { if (!AnalysisService.start(context, analysisId)) toast(context, "Another analysis is running.") },
                        Modifier.fillMaxWidth()
                    ) { Text("Resume processing") }
                }
            }
        }
    }
    if (confirmCancel) ConfirmDialog(
        "Cancel analysis?", "Results for the frames processed so far are kept.", "Cancel analysis",
        { confirmCancel = false }
    ) { app.controller.cancel() }
}
