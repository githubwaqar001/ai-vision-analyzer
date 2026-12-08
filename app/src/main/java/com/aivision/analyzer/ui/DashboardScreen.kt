package com.aivision.analyzer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import com.aivision.analyzer.app
import com.aivision.analyzer.data.ReportEntity
import com.aivision.analyzer.report.ReportFormat
import com.aivision.core.model.Category
import com.aivision.core.model.TrackGroup
import com.aivision.core.report.ReportData
import com.aivision.core.report.ReportTables.clock
import com.aivision.core.stats.TrackSummary
import kotlinx.coroutines.launch
import java.io.File

private val TABS = listOf("People", "Vehicles", "Movement", "Interactions", "Video statistics")

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DashboardScreen(nav: NavHostController, analysisId: Long, onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.app
    val interactions by remember { app.repository.dao.interactions(analysisId) }.collectAsStateWithLifecycle(emptyList())
    var data by remember { mutableStateOf<ReportData?>(null) }
    var tab by rememberSaveable { mutableIntStateOf(0) }

    LaunchedEffect(analysisId) { data = runCatching { app.reports.data(analysisId) }.getOrNull() }

    Screen("Dashboard", onBack) { padding ->
        val d = data
        if (d == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return@Screen
        }
        val s = d.summary
        ScrollingBody(padding) {
            Text(d.videoName, style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Stat("People", "${s.people}")
                Stat("Vehicle tracks", "${s.vehicles}")
                Stat("Cars", "${s.byCategory[Category.CAR] ?: 0}")
                Stat("Motorcycles", "${s.byCategory[Category.MOTORCYCLE] ?: 0}")
                Stat("Buses", "${s.byCategory[Category.BUS] ?: 0}")
                Stat("Trucks", "${s.byCategory[Category.TRUCK] ?: 0}")
                Stat("Moving", "${s.moved}")
                Stat("Stationary", "${s.stationary}")
                Stat("Avg confidence", "${(s.averageConfidence * 100).toInt()}%")
                Stat("Processing time", clock(d.processingTimeMs))
                Stat("Frames processed", "${d.framesAnalysed}")
            }
            ScrollableTabRow(selectedTabIndex = tab, edgePadding = 0.dp) {
                TABS.forEachIndexed { i, title -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(title) }) }
            }
            val people = d.tracks.filter { it.key.group == TrackGroup.PERSON }
            val vehicles = d.tracks.filter { it.key.group == TrackGroup.VEHICLE }
            when (tab) {
                0 -> {
                    SectionCard("People") {
                        InfoRow("Unique tracks", "${s.people}")
                        InfoRow("Most visible at once", "${s.maxPeopleAtOnce}")
                        InfoRow("Upper body seen", "${people.count { it.upperBodySeen }}")
                        InfoRow("Lower body seen", "${people.count { it.lowerBodySeen }}")
                        Text(
                            "A person who leaves the picture and comes back is counted again, because the app does not identify anyone.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    TrackList(people)
                }
                1 -> {
                    SectionCard("Vehicle categories") {
                        val counts = Category.entries.filter { it != Category.PERSON }.associateWith { s.byCategory[it] ?: 0 }
                            .filterValues { it > 0 }
                        if (counts.isEmpty()) Text("No vehicles.")
                        counts.forEach { (c, n) -> Bar(c.display, n, s.vehicles) }
                        InfoRow("Heavy vehicles (bus + truck)", "${s.heavyVehicles}")
                        InfoRow("Most visible at once", "${s.maxVehiclesAtOnce}")
                    }
                    TrackList(vehicles)
                }
                2 -> {
                    SectionCard("Movement") {
                        val total = s.people + s.vehicles
                        Bar("Moved", s.moved, total)
                        Bar("Stayed stationary", s.stationary, total)
                        Bar("Uncertain", s.uncertain, total)
                        InfoRow("Frames with unknown camera motion", "${s.unreliableCameraFrames}")
                    }
                    SectionCard("Main directions") {
                        val directions = d.tracks.groupingBy { it.mainDirection.display }.eachCount().filterKeys { it != "-" }
                        if (directions.isEmpty()) Text("No direction recorded.")
                        directions.entries.sortedByDescending { it.value }.forEach { Bar(it.key, it.value, d.tracks.size) }
                        Text("Directions are as seen in the picture. Physical speed is not measured.", style = MaterialTheme.typography.bodySmall)
                    }
                }
                3 -> {
                    Text("Based only on distance and motion. Nothing here identifies anyone or describes a relationship.", style = MaterialTheme.typography.bodySmall)
                    if (interactions.isEmpty()) Text("No interactions detected.")
                    interactions.forEach { InteractionCard(it) }
                }
                else -> SectionCard("Video statistics") {
                    InfoRow("Resolution", d.resolution)
                    InfoRow("Duration", clock(d.videoDurationMs))
                    InfoRow("Status", d.status)
                    InfoRow("Model", d.model)
                    InfoRow("Settings", d.settings)
                    InfoRow("Frames decoded", "${d.framesDecoded}")
                    InfoRow("Frames analysed", "${d.framesAnalysed}")
                    InfoRow("Skipped by speed setting", "${d.framesSkippedBySetting}")
                    InfoRow("Frames failed", "${d.framesFailed}")
                    InfoRow("Processing duration", clock(d.processingTimeMs))
                    if (d.processingTimeMs > 0) InfoRow("Average speed", "%.1f frames/s".format(d.framesAnalysed * 1000f / d.processingTimeMs))
                    InfoRow("Detections", "${s.observations}")
                    InfoRow("Short tracks not counted", "${s.shortTracksIgnored}")
                }
            }
            ReportButtons(analysisId)
            OutlinedButton(onClick = { nav.navigate(Routes.player(analysisId)) }, Modifier.fillMaxWidth()) { Text("Open video") }
        }
    }
}

@Composable
private fun Stat(label: String, value: String) {
    Card(Modifier.width(108.dp)) {
        Column(Modifier.padding(10.dp)) {
            Text(value, style = MaterialTheme.typography.titleLarge, maxLines = 1)
            Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 2)
        }
    }
}

@Composable
private fun Bar(label: String, value: Int, total: Int) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(120.dp))
        Box(Modifier.weight(1f).height(12.dp).background(MaterialTheme.colorScheme.surfaceVariant)) {
            Box(
                Modifier.fillMaxWidth(if (total > 0) (value.toFloat() / total).coerceIn(0f, 1f) else 0f)
                    .height(12.dp).background(MaterialTheme.colorScheme.primary)
            )
        }
        Text("  $value", Modifier.width(44.dp))
    }
}

@Composable
private fun TrackList(tracks: List<TrackSummary>) {
    tracks.take(100).forEach { t ->
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text(t.label(), style = MaterialTheme.typography.titleSmall)
                Text("${clock(t.firstMs)} to ${clock(t.lastMs)} · ${t.mobility.display} · ${(t.averageConfidence * 100).toInt()}%")
                if (t.activities.isNotEmpty()) Text(t.activities.keys.joinToString { it.display })
            }
        }
    }
    if (tracks.size > 100) Text("${tracks.size - 100} more tracks are listed in the reports.")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReportButtons(analysisId: Long) {
    val context = LocalContext.current
    val app = context.app
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var created by remember { mutableStateOf<Pair<ReportEntity, ReportFormat>?>(null) }
    SectionCard("Create report") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ReportFormat.entries.forEach { format ->
                Button(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        runCatching { app.reports.create(analysisId, format) }
                            .onSuccess { created = it to format }
                            .onFailure { toast(context, "Report failed: ${it.message}") }
                        busy = false
                    }
                }) { Text(format.display) }
            }
        }
        created?.let { (report, format) ->
            val file = File(report.reportPath)
            val save = rememberFileSaver(format.mime)
            Text("Created ${file.name}")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { shareFile(context, file, format.mime, view = true) }) { Text("Open") }
                OutlinedButton(onClick = { save(file, file.name) }) { Text("Save") }
                OutlinedButton(onClick = { shareFile(context, file, format.mime) }) { Text("Share") }
            }
        }
    }
}
