package com.aivision.analyzer.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aivision.analyzer.ai.ModelInfo
import com.aivision.analyzer.ai.ModelSource
import com.aivision.analyzer.app
import com.aivision.core.model.Category
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun ModelsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.app
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    val models = remember(revision) { app.models.all() }
    val settings by app.settings.settings.collectAsStateWithLifecycle()

    var pickedModel by remember { mutableStateOf<android.net.Uri?>(null) }
    val labelsPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { labels ->
        val model = pickedModel
        if (labels != null && model != null) scope.launch {
            runCatching { withContext(Dispatchers.IO) { app.models.import(model, labels, "Custom model") } }
                .onSuccess { toast(context, "Model imported") }
                .onFailure { toast(context, "Not imported: ${it.message}") }
            revision++
        }
    }
    val modelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            pickedModel = uri
            toast(context, "Now choose the labels file (one class name per line)")
            labelsPicker.launch(arrayOf("text/*"))
        }
    }

    Screen("AI model settings", onBack) { padding ->
        ScrollingBody(padding) {
            SectionCard("What the built-in models can detect") {
                Text("Person, bicycle, car, motorcycle, bus, truck, and (as other vehicle) train and boat.")
                Text(
                    "Van, rickshaw and auto-rickshaw are not classes in these models. They may be reported as car, " +
                        "truck or motorcycle, or missed. To detect them, import a model trained on those classes.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            models.forEach { model ->
                ModelCard(model, selected = model.id == settings.defaults.modelId, onChanged = { revision++ })
            }
            SectionCard("Import a model") {
                Text("A YOLOX or YOLOv8/YOLO11 ONNX file with square input, plus a labels text file.")
                OutlinedButton(onClick = { modelPicker.launch(arrayOf("*/*")) }) { Text("Choose model file…") }
            }
            SectionCard("Processing profiles") {
                InfoRow("Fast", "YOLOX-Nano, 320 px, every 2nd frame")
                InfoRow("Balanced", "YOLOX-Tiny int8, 416 px, every frame")
                InfoRow("Accurate", "YOLOX-S, 640 px, every frame")
                Text("Choose a profile when starting an analysis.", style = MaterialTheme.typography.bodySmall)
            }
            SectionCard("Updates") {
                Text("Bundled models are updated with the app. There is no automatic model download.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun ModelCard(model: ModelInfo, selected: Boolean, onChanged: () -> Unit) {
    val context = LocalContext.current
    val app = context.app
    val scope = rememberCoroutineScope()
    val installed = app.models.isInstalled(model)
    var downloading by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var benchmark by remember { mutableStateOf<String?>(null) }
    var consent by remember { mutableStateOf(false) }

    SectionCard(model.name + if (selected) "  ✓ default" else "") {
        Text(model.description)
        InfoRow("Version", model.version)
        InfoRow("Size", fileSize(model.sizeBytes))
        InfoRow("Input", if (model.fixedInput > 0) "${model.fixedInput} px" else "320 to 640 px")
        InfoRow("Licence", model.license)
        InfoRow("Categories", model.categories.joinToString { it.display })
        val missing = listOf(Category.VAN, Category.RICKSHAW, Category.AUTO_RICKSHAW).filter { it !in model.categories }
        if (missing.isNotEmpty()) InfoRow("Not supported", missing.joinToString { it.display })
        InfoRow("Status", if (installed) "Installed" else "Not downloaded")
        benchmark?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (downloading) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!installed) {
                Button(enabled = !downloading, onClick = { consent = true }) { Text("Download") }
            } else {
                OutlinedButton(onClick = {
                    app.settings.update { it.copy(defaults = it.defaults.copy(modelId = model.id, inputSize = model.defaultInput)) }
                }) { Text("Use by default") }
                TextButton(onClick = {
                    benchmark = "Measuring…"
                    scope.launch {
                        benchmark = runCatching {
                            withContext(Dispatchers.Default) { app.inference.benchmark(model, model.defaultInput) }
                        }.fold(
                            { "CPU ${it.cpuMs} ms/frame" + (it.nnapiMs?.let { n -> ", NNAPI $n ms/frame" } ?: "") + ". ${it.note}" },
                            { "Benchmark failed: ${it.message}" }
                        )
                    }
                }) { Text("Benchmark") }
                if (model.source != ModelSource.BUNDLED) TextButton(onClick = { app.models.delete(model); onChanged() }) { Text("Delete") }
            }
        }
    }
    if (consent) ConfirmDialog(
        "Download ${model.name}?",
        "This uses the internet to fetch ${fileSize(model.sizeBytes)} from github.com. Nothing from your phone is sent.",
        "Download", { consent = false }
    ) {
        downloading = true
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { app.models.download(model) { progress = it } } }
                .onFailure { toast(context, "Download failed: ${it.message}") }
            downloading = false
            onChanged()
        }
    }
}
