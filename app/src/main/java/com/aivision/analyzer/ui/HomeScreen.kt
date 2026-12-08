package com.aivision.analyzer.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import com.aivision.analyzer.app
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private enum class Chooser { NONE, NEW, IMPORT }

@Composable
fun HomeScreen(nav: NavHostController) {
    val context = LocalContext.current
    val app = context.app
    val scope = rememberCoroutineScope()
    var chooser by rememberSaveable { mutableStateOf(Chooser.NONE) }
    var importing by remember { mutableStateOf<Job?>(null) }
    var importProgress by remember { mutableFloatStateOf(0f) }
    val processing by app.controller.state.collectAsStateWithLifecycle()

    fun import(uri: android.net.Uri?) {
        if (uri == null) return
        importProgress = 0f
        importing = scope.launch {
            try {
                val id = app.importer.import(uri) { importProgress = it }
                nav.navigate(Routes.setup(id))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast(context, "Could not import: ${e.message}")
            } finally {
                importing = null
            }
        }
    }

    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia(), ::import)
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), ::import)
    val pickGallery = { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) }
    val pickFile = {
        files.launch(arrayOf("video/*", "video/x-matroska", "video/avi", "video/x-msvideo", "video/quicktime"))
    }

    Screen("AI Vision Analyzer", onBack = null) { padding ->
        ScrollingBody(padding) {
            Text(
                "People and vehicle detection that runs on this phone. Videos are not uploaded anywhere.",
                style = MaterialTheme.typography.bodyMedium
            )
            val running = processing
            if (running != null && running.active) {
                Card(
                    Modifier.fillMaxWidth().clickable { nav.navigate(Routes.processing(running.analysisId)) },
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Analysis in progress · ${(running.progress * 100).toInt()}% · tap to view")
                        LinearProgressIndicator(progress = { running.progress }, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
            Button(onClick = { chooser = Chooser.NEW }, modifier = Modifier.fillMaxWidth().height(64.dp)) {
                Icon(Icons.Default.PlayArrow, null)
                Spacer(Modifier.width(8.dp))
                Text("Start New Analysis", style = MaterialTheme.typography.titleMedium)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Tile(Icons.Default.Videocam, "Live Camera Detection", Modifier.weight(1f)) { nav.navigate(Routes.camera(false)) }
                Tile(Icons.Default.FileUpload, "Import Video", Modifier.weight(1f)) { chooser = Chooser.IMPORT }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Tile(Icons.Default.History, "Previous Analyses", Modifier.weight(1f)) { nav.navigate(Routes.HISTORY) }
                Tile(Icons.Default.Assessment, "Reports", Modifier.weight(1f)) { nav.navigate(Routes.REPORTS) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Tile(Icons.Default.Memory, "AI Model Settings", Modifier.weight(1f)) { nav.navigate(Routes.MODELS) }
                Tile(Icons.Default.Settings, "Application Settings", Modifier.weight(1f)) { nav.navigate(Routes.SETTINGS) }
            }
        }
    }

    if (chooser != Chooser.NONE) {
        AlertDialog(
            onDismissRequest = { chooser = Chooser.NONE },
            title = { Text(if (chooser == Chooser.NEW) "New analysis" else "Import video") },
            text = {
                Column {
                    fun option(action: () -> Unit): () -> Unit = { chooser = Chooser.NONE; action() }
                    ListItem(
                        headlineContent = { Text("From gallery") },
                        modifier = Modifier.clickable(onClick = option(pickGallery))
                    )
                    ListItem(
                        headlineContent = { Text("Browse files") },
                        supportingContent = { Text("MP4, MOV, MKV, AVI (if this phone can decode it)") },
                        modifier = Modifier.clickable(onClick = option(pickFile))
                    )
                    if (chooser == Chooser.NEW) {
                        ListItem(
                            headlineContent = { Text("Record with camera") },
                            modifier = Modifier.clickable(onClick = option { nav.navigate(Routes.camera(true)) })
                        )
                        ListItem(
                            headlineContent = { Text("Live camera detection") },
                            modifier = Modifier.clickable(onClick = option { nav.navigate(Routes.camera(false)) })
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { chooser = Chooser.NONE }) { Text("Close") } }
        )
    }

    importing?.let { job ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Copying video") },
            text = { LinearProgressIndicator(progress = { importProgress }, modifier = Modifier.fillMaxWidth()) },
            confirmButton = { TextButton(onClick = { job.cancel() }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun Tile(icon: ImageVector, title: String, modifier: Modifier, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = modifier.height(116.dp)) {
        Column(
            Modifier.fillMaxWidth().padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(icon, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.primary)
            Text(title, style = MaterialTheme.typography.labelLarge, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}
