package com.aivision.analyzer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import com.aivision.analyzer.app
import com.aivision.analyzer.data.AnalysisWithVideo
import com.aivision.analyzer.data.ReportWithName
import com.aivision.analyzer.data.Status
import com.aivision.analyzer.data.VideoEntity
import com.aivision.analyzer.processing.AnalysisService
import com.aivision.analyzer.report.ReportFormat
import com.aivision.core.report.ReportTables.clock
import kotlinx.coroutines.launch
import java.io.File
import java.text.DateFormat
import java.util.Date

private fun date(ms: Long): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ms))

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HistoryScreen(nav: NavHostController, onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.app
    val scope = rememberCoroutineScope()
    val items by remember { app.repository.dao.analyses() }.collectAsStateWithLifecycle(null)
    var deleting by remember { mutableStateOf<Pair<AnalysisWithVideo, Boolean>?>(null) }
    val unanalysed by remember { app.repository.dao.unanalysedVideos() }.collectAsStateWithLifecycle(emptyList())
    var removing by remember { mutableStateOf<VideoEntity?>(null) }
    val save = rememberFileSaver("video/*")

    Screen("Previous analyses", onBack) { padding ->
        ScrollingBody(padding) {
            val list = items ?: return@ScrollingBody
            if (list.isEmpty()) Text("Nothing analysed yet.")
            unanalysed.forEach { video ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(video.filename, style = MaterialTheme.typography.titleMedium)
                        Text("Not analysed yet · ${video.resolution} · ${clock(video.duration)}")
                        FlowRow {
                            TextButton(onClick = { nav.navigate(Routes.setup(video.videoId)) }) { Text("Analyse") }
                            TextButton(onClick = { save(File(video.filePath), video.filename) }) { Text("Save original") }
                            TextButton(onClick = { removing = video }) { Text("Delete video") }
                        }
                    }
                }
            }
            list.forEach { item ->
                val a = item.analysis
                val running = app.controller.state.value?.let { it.analysisId == a.analysisId && it.active } == true
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(item.filename, style = MaterialTheme.typography.titleMedium)
                        Text("${date(a.analysisDate)} · ${a.status.lowercase()}")
                        Text("${item.resolution} · ${clock(item.duration)} · ${a.framesProcessed} frames analysed")
                        a.lastError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        FlowRow {
                            if (running) {
                                TextButton(onClick = { nav.navigate(Routes.processing(a.analysisId)) }) { Text("View progress") }
                            } else {
                                if (a.framesProcessed > 0) {
                                    TextButton(onClick = { nav.navigate(Routes.player(a.analysisId)) }) { Text("Open") }
                                    TextButton(onClick = { nav.navigate(Routes.dashboard(a.analysisId)) }) { Text("Dashboard") }
                                }
                                if (a.status in Status.resumable) {
                                    TextButton(onClick = {
                                        if (AnalysisService.start(context, a.analysisId)) nav.navigate(Routes.processing(a.analysisId))
                                        else toast(context, "Another analysis is running.")
                                    }) { Text("Resume") }
                                }
                                TextButton(onClick = { nav.navigate(Routes.setup(a.videoId)) }) { Text("Analyse again") }
                                TextButton(onClick = {
                                    scope.launch {
                                        app.repository.dao.video(a.videoId)?.let { save(File(it.filePath), it.filename) }
                                    }
                                }) { Text("Save original") }
                                TextButton(onClick = { deleting = item to false }) { Text("Delete results") }
                                TextButton(onClick = { deleting = item to true }) { Text("Delete video") }
                            }
                        }
                    }
                }
            }
        }
    }
    removing?.let { video ->
        ConfirmDialog(
            "Delete video?", "Removes the app's copy of ${video.filename}. The file in your gallery is not touched.",
            "Delete", { removing = null }
        ) { app.scope.launch { app.repository.deleteVideo(video.videoId) } }
    }
    deleting?.let { (item, wholeVideo) ->
        ConfirmDialog(
            if (wholeVideo) "Delete video?" else "Delete results?",
            if (wholeVideo) "Removes the app's copy of ${item.filename} with all its results and reports. The file in your gallery is not touched."
            else "Removes these results and their reports. The video is kept.",
            "Delete", { deleting = null }
        ) {
            app.scope.launch {
                if (wholeVideo) app.repository.deleteVideo(item.analysis.videoId)
                else app.repository.deleteAnalysis(item.analysis.analysisId)
            }
        }
    }
}

@Composable
fun ReportsScreen(onBack: () -> Unit) {
    val app = LocalContext.current.app
    val reports by remember { app.repository.dao.reports() }.collectAsStateWithLifecycle(null)
    Screen("Reports", onBack) { padding ->
        ScrollingBody(padding) {
            val list = reports ?: return@ScrollingBody
            if (list.isEmpty()) Text("No reports yet. Create one from an analysis dashboard.")
            list.forEach { ReportCard(it) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReportCard(item: ReportWithName) {
    val context = LocalContext.current
    val app = context.app
    var confirm by remember { mutableStateOf(false) }
    val format = ReportFormat.valueOf(item.report.exportFormat)
    val file = File(item.report.reportPath)
    val save = rememberFileSaver(format.mime)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Text(item.filename, style = MaterialTheme.typography.titleMedium)
            Text("${format.display} · ${date(item.report.creationDate)} · ${fileSize(file.length())}")
            FlowRow {
                TextButton(onClick = { shareFile(context, file, format.mime, view = true) }) { Text("Open") }
                TextButton(onClick = { save(file, file.name) }) { Text("Save") }
                TextButton(onClick = { shareFile(context, file, format.mime) }) { Text("Share") }
                TextButton(onClick = { confirm = true }) { Text("Delete") }
            }
        }
    }
    if (confirm) ConfirmDialog("Delete report?", file.name, "Delete", { confirm = false }) {
        app.scope.launch { app.repository.deleteReport(item.report) }
    }
}
