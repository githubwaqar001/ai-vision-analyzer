package com.aivision.analyzer.ui

import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aivision.analyzer.app
import com.aivision.analyzer.data.ColorScheme
import com.aivision.analyzer.data.LabelPosition
import com.aivision.analyzer.data.OverlayStyle
import com.aivision.analyzer.data.ThemeMode
import com.aivision.analyzer.render.OverlayRenderer
import com.aivision.core.model.Box as ObjectBox
import com.aivision.core.model.Category
import com.aivision.core.model.Direction
import com.aivision.core.model.MovementState
import com.aivision.core.model.TrackGroup
import com.aivision.core.pipeline.FrameResult
import com.aivision.core.pipeline.ObjectObservation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val PALETTE = listOf(
    0xFF2196F3, 0xFF43A047, 0xFFFDD835, 0xFFFB8C00, 0xFF8E24AA, 0xFFE53935, 0xFF00ACC1, 0xFFE91E63, 0xFFFFFFFF
).map { it.toInt() }

/** Illustration only, used to preview the appearance settings. */
private val SAMPLE = FrameResult(
    0, 0, listOf(
        ObjectObservation(TrackGroup.PERSON, 1, Category.PERSON, 0.91f, ObjectBox(0.08f, 0.22f, 0.24f, 0.92f), MovementState.MOVING, Direction.RIGHT, 0.8f),
        ObjectObservation(TrackGroup.VEHICLE, 1, Category.CAR, 0.84f, ObjectBox(0.42f, 0.42f, 0.93f, 0.84f), MovementState.STATIONARY, Direction.NONE, 0f)
    )
)

@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.app
    val settings by app.settings.settings.collectAsStateWithLifecycle()
    var storage by remember { mutableLongStateOf(0L) }
    var confirm by remember { mutableStateOf(false) }
    var refresh by remember { mutableLongStateOf(0L) }

    LaunchedEffect(refresh) {
        storage = withContext(Dispatchers.IO) {
            listOf(app.videosDir, app.reportsDir, File(context.cacheDir, "exports"))
                .sumOf { dir -> dir.walkTopDown().filter { it.isFile }.sumOf { it.length() } }
        }
    }

    Screen("Application settings", onBack) { padding ->
        ScrollingBody(padding) {
            SectionCard("Theme") {
                Choices(ThemeMode.entries, settings.theme, { it.display }) { mode -> app.settings.update { it.copy(theme = mode) } }
            }
            StyleControls()
            SectionCard("Storage") {
                InfoRow("Videos, reports and exports", fileSize(storage))
                OutlinedButton(onClick = { confirm = true }) { Text("Delete all videos, results and reports") }
            }
            SectionCard("Privacy") {
                Text(
                    "Videos are processed on this phone and are never uploaded. The internet is used only if you ask to " +
                        "download an extra model. There is no face recognition, no identification and no guessing of " +
                        "gender or relationships. Camera and microphone are requested only when you use them."
                )
            }
            SectionCard("Credits") {
                Text(
                    "YOLOX (Megvii, Apache-2.0), MoveNet (Google, Apache-2.0), ONNX Runtime (MIT), OpenCV (Apache-2.0), " +
                        "ByteTrack method (Zhang et al.). Self-check picture from Intel's sample-videos (CC BY 4.0).",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
    if (confirm) ConfirmDialog(
        "Delete everything?", "All imported videos, results and reports in this app will be removed.", "Delete all",
        { confirm = false }
    ) {
        if (app.controller.busy) toast(context, "Cancel the running analysis first.")
        else app.scope.launch {
            app.repository.deleteEverything()
            File(context.cacheDir, "exports").deleteRecursively()
            refresh++
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StyleControls() {
    val app = LocalContext.current.app
    val settings by app.settings.settings.collectAsStateWithLifecycle()
    val style = settings.style
    fun set(change: (OverlayStyle) -> OverlayStyle) = app.settings.update { it.copy(style = change(it.style)) }
    val renderer = remember { OverlayRenderer() }
    var editing by remember { mutableStateOf<Category?>(null) }

    SectionCard("Boxes and labels") {
        Canvas(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color(0xFF37474F))) {
            drawIntoCanvas { renderer.draw(it.nativeCanvas, RectF(0f, 0f, size.width, size.height), SAMPLE, style) }
        }
        Text("Box thickness")
        Slider(style.thickness, { v -> set { it.copy(thickness = v) } }, valueRange = 1f..8f)
        Text("Font size")
        Slider(style.fontScale, { v -> set { it.copy(fontScale = v) } }, valueRange = 0.7f..2f)
        Text("Label position")
        Choices(LabelPosition.entries, style.labelPosition, { it.display }) { v -> set { it.copy(labelPosition = v) } }
        Text("Colour scheme")
        Choices(ColorScheme.entries, style.scheme, { it.display }) { v -> set { it.copy(scheme = v, colours = emptyMap()) } }
        Text("Colour per category (tap to change)")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(Category.PERSON, Category.CAR, Category.MOTORCYCLE, Category.BUS, Category.TRUCK, Category.BICYCLE).forEach { c ->
                TextButton(onClick = { editing = if (editing == c) null else c }) {
                    Box(Modifier.size(16.dp).clip(CircleShape).background(Color(style.colourOf(c))))
                    Text("  ${c.display}")
                }
            }
        }
        editing?.let { category ->
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                PALETTE.forEach { colour ->
                    Box(
                        Modifier.size(36.dp).clip(CircleShape).background(Color(colour))
                            .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                            .clickable { set { it.copy(colours = it.colours + (category to colour)) }; editing = null }
                    )
                }
            }
        }
        Text("Hide detections below ${(style.minConfidence * 100).toInt()}% confidence")
        Slider(style.minConfidence, { v -> set { it.copy(minConfidence = v) } }, valueRange = 0f..0.9f)
        SwitchRow("Tracking IDs", style.showIds) { v -> set { it.copy(showIds = v) } }
        SwitchRow("Confidence", style.showConfidence) { v -> set { it.copy(showConfidence = v) } }
        SwitchRow("Movement status", style.showMovement) { v -> set { it.copy(showMovement = v) } }
        SwitchRow("Grey for stationary objects", style.greyStationary) { v -> set { it.copy(greyStationary = v) } }
        SwitchRow("Movement trails", style.showTrails) { v -> set { it.copy(showTrails = v) } }
        if (style.showTrails) {
            Text("Trail length: %.0f s".format(style.trailSeconds))
            Slider(style.trailSeconds, { v -> set { it.copy(trailSeconds = v) } }, valueRange = 1f..8f)
        }
        SwitchRow("Skeletons", style.showSkeleton, "Needs pose estimation") { v -> set { it.copy(showSkeleton = v) } }
        SwitchRow("Interaction labels", style.showInteractions) { v -> set { it.copy(showInteractions = v) } }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StyleSheet(onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) { StyleControls() }
    }
}
